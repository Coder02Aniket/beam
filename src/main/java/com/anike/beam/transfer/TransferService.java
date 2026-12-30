package com.anike.beam.transfer;

import com.anike.beam.config.AppProperties;
import com.anike.beam.device.Device;
import com.anike.beam.device.DeviceRegistry;
import com.anike.beam.storage.FileStorage;
import com.anike.beam.web.ApiException;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

/**
 * Stores relay transfers, enforces access rules and pushes delivery events.
 * Files are streamed to storage, never loaded into memory. A file transfer can
 * carry several files; each one is stored and downloaded separately while the
 * recipient's delivery status flips once every file has been fetched.
 */
@Service
public class TransferService {

    private static final Logger log = LoggerFactory.getLogger(TransferService.class);
    private static final int MAX_FILENAME_LENGTH = 180;
    private static final String LEGACY_FILE_ID = "legacy";

    private final TransferRepository transfers;
    private final TransferFileRepository files;
    private final TransferRecipientRepository recipients;
    private final TransferDownloadRepository downloads;
    private final DeviceRegistry registry;
    private final FileStorage storage;
    private final TransferNotifier notifier;
    private final AppProperties properties;
    private final Clock clock;
    private final TransactionTemplate tx;

    public TransferService(
            TransferRepository transfers,
            TransferFileRepository files,
            TransferRecipientRepository recipients,
            TransferDownloadRepository downloads,
            DeviceRegistry registry,
            FileStorage storage,
            TransferNotifier notifier,
            AppProperties properties,
            Clock clock,
            PlatformTransactionManager transactionManager) {
        this.transfers = transfers;
        this.files = files;
        this.recipients = recipients;
        this.downloads = downloads;
        this.registry = registry;
        this.storage = storage;
        this.notifier = notifier;
        this.properties = properties;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactionManager);
    }

    // ------------------------------------------------------------------ create

    public TransferDto create(
            String senderDeviceId,
            TransferType type,
            String text,
            List<MultipartFile> rawFiles,
            List<String> rawRecipientIds) {
        requireDevice(senderDeviceId);
        if (type == null) {
            throw ApiException.badRequest("INVALID_TYPE", "Choose text or a file to send.");
        }
        List<String> targets = resolveTargets(senderDeviceId, rawRecipientIds, Set.of());

        String textContent = null;
        List<PendingFile> pendingFiles = List.of();

        if (type == TransferType.TEXT) {
            textContent = validateText(text);
        } else {
            pendingFiles = storeFiles(validateFiles(rawFiles));
        }

        final String storedText = textContent;
        final List<PendingFile> storedFiles = pendingFiles;
        try {
            Persisted persisted = tx.execute(status -> persistTransfer(
                    senderDeviceId, type, storedText, storedFiles, targets));
            Objects.requireNonNull(persisted, "persist result");
            notifyInitialIncoming(persisted);
            return toSenderDto(persisted.transfer(), persisted.rows(), persisted.files());
        } catch (RuntimeException e) {
            deleteStored(storedFiles);
            throw e;
        }
    }

    private Persisted persistTransfer(
            String senderDeviceId,
            TransferType type,
            String textContent,
            List<PendingFile> storedFiles,
            List<String> targets) {
        Instant now = clock.instant();
        Instant expiresAt = now.plus(properties.getTransfer().getTtl());
        String transferId = UUID.randomUUID().toString();
        PendingFile first = storedFiles.isEmpty() ? null : storedFiles.get(0);
        Transfer transfer = new Transfer(
                transferId,
                senderDeviceId,
                type,
                textContent,
                first == null ? null : first.fileName(),
                first == null ? null : first.storageKey(),
                first == null ? null : first.sizeBytes(),
                first == null ? null : first.contentType(),
                now,
                expiresAt);
        transfers.save(transfer);

        List<TransferFile> fileRows = new ArrayList<>();
        for (int index = 0; index < storedFiles.size(); index++) {
            PendingFile pending = storedFiles.get(index);
            fileRows.add(new TransferFile(
                    UUID.randomUUID().toString(),
                    transferId,
                    index,
                    pending.fileName(),
                    pending.storageKey(),
                    pending.sizeBytes(),
                    pending.contentType()));
        }
        if (!fileRows.isEmpty()) {
            files.saveAll(fileRows);
        }

        List<TransferRecipient> rows = new ArrayList<>();
        for (String target : targets) {
            RecipientStatus initial = isOnline(target) ? RecipientStatus.NOTIFIED : RecipientStatus.PENDING;
            rows.add(new TransferRecipient(transferId, target, Transport.RELAY, initial, now));
        }
        recipients.saveAll(rows);
        return new Persisted(transfer, rows, fileRows);
    }

    private void notifyInitialIncoming(Persisted persisted) {
        for (TransferRecipient row : persisted.rows()) {
            if (row.getStatus() == RecipientStatus.NOTIFIED) {
                notifier.sendIncoming(
                        row.getDeviceId(),
                        toRecipientDto(persisted.transfer(), row, persisted.files()));
            }
        }
    }

    // ------------------------------------------------------------ relay fallback

    /**
     * Adds relay recipients to an existing transfer. Used when a nearby direct
     * (WebRTC) attempt fails after the relay upload already exists, so the
     * sender never has to upload the same files twice. Idempotent per device.
     */
    public synchronized TransferDto addRecipients(String senderDeviceId, String transferId, List<String> rawDeviceIds) {
        Instant now = clock.instant();
        AddResult result = tx.execute(status -> {
            Transfer transfer = transfers.findById(transferId)
                    .orElseThrow(() -> ApiException.notFound("TRANSFER_NOT_FOUND", "That transfer no longer exists."));
            if (!transfer.getSenderDeviceId().equals(senderDeviceId)) {
                throw ApiException.forbidden("Only the sender can add recipients.");
            }
            if (transfer.isExpired(now)) {
                throw ApiException.gone("TRANSFER_EXPIRED", "This transfer has expired.");
            }
            List<TransferFile> transferFiles = filesFor(transfer);
            List<TransferRecipient> rows = new ArrayList<>(recipients.findByTransferId(transferId));
            Set<String> existing = new LinkedHashSet<>();
            for (TransferRecipient row : rows) {
                existing.add(row.getDeviceId());
            }
            List<String> targets = resolveTargets(senderDeviceId, rawDeviceIds, existing);
            if (targets.isEmpty()) {
                return new AddResult(transfer, rows, List.of(), transferFiles);
            }
            if (rows.size() + targets.size() > properties.getTransfer().getMaxTargets()) {
                throw ApiException.badRequest("TOO_MANY_RECIPIENTS",
                        "A transfer can go to at most " + properties.getTransfer().getMaxTargets() + " devices.");
            }
            List<TransferRecipient> added = new ArrayList<>();
            for (String target : targets) {
                RecipientStatus initial = isOnline(target) ? RecipientStatus.NOTIFIED : RecipientStatus.PENDING;
                TransferRecipient row = new TransferRecipient(transferId, target, Transport.RELAY, initial, now);
                added.add(row);
                rows.add(row);
            }
            recipients.saveAll(added);
            return new AddResult(transfer, rows, added, transferFiles);
        });
        Objects.requireNonNull(result, "add result");
        for (TransferRecipient row : result.added()) {
            if (row.getStatus() == RecipientStatus.NOTIFIED) {
                notifier.sendIncoming(
                        row.getDeviceId(),
                        toRecipientDto(result.transfer(), row, result.files()));
            }
        }
        return toSenderDto(result.transfer(), result.rows(), result.files());
    }

    // -------------------------------------------------------------------- read

    public TransferDto get(String viewerDeviceId, String transferId) {
        requireDevice(viewerDeviceId);
        Transfer transfer = findTransfer(transferId);
        if (transfer.isExpired(clock.instant())) {
            throw ApiException.gone("TRANSFER_EXPIRED", "This transfer has expired.");
        }
        List<TransferRecipient> rows = recipients.findByTransferId(transferId);
        List<TransferFile> transferFiles = filesFor(transfer);
        if (transfer.getSenderDeviceId().equals(viewerDeviceId)) {
            return toSenderDto(transfer, rows, transferFiles);
        }
        TransferRecipient own = rows.stream()
                .filter(row -> row.getDeviceId().equals(viewerDeviceId))
                .findFirst()
                .orElseThrow(() -> ApiException.forbidden("You don't have access to that transfer."));
        return toRecipientDto(transfer, own, transferFiles);
    }

    public List<InboxItemDto> inbox(String deviceId) {
        requireDevice(deviceId);
        Instant now = clock.instant();
        List<TransferRecipient> myRows = recipients.findByDeviceId(deviceId);
        List<InboxItemDto> items = new ArrayList<>();
        List<TransferStatusEvent> transitions = new ArrayList<>();

        tx.executeWithoutResult(status -> {
            for (TransferRecipient row : myRows) {
                Transfer transfer = transfers.findById(row.getTransferId()).orElse(null);
                if (transfer == null || transfer.isExpired(now)) {
                    continue;
                }
                if (row.getStatus() == RecipientStatus.PENDING) {
                    row.setStatus(RecipientStatus.NOTIFIED);
                    row.setUpdatedAt(now);
                    recipients.save(row);
                    transitions.add(statusEvent(transfer, row));
                }
                items.add(toInboxItem(transfer, row, filesFor(transfer)));
            }
        });
        // Opening the inbox counts as notification; tell the sender.
        for (TransferStatusEvent event : transitions) {
            notifier.sendStatus(event.senderDeviceId(), event);
        }
        items.sort(Comparator.comparing(InboxItemDto::createdAt).reversed());
        return items;
    }

    // ---------------------------------------------------------------- download

    /**
     * Downloads the first file of a transfer. Kept for single-file clients and
     * legacy transfers.
     */
    public DownloadPayload download(String viewerDeviceId, String transferId) {
        return download(viewerDeviceId, transferId, null);
    }

    public DownloadPayload download(String viewerDeviceId, String transferId, String fileId) {
        requireDevice(viewerDeviceId);
        Transfer transfer = findTransfer(transferId);
        Instant now = clock.instant();
        if (transfer.isExpired(now)) {
            throw ApiException.gone("TRANSFER_EXPIRED", "This transfer has expired.");
        }
        List<TransferRecipient> rows = recipients.findByTransferId(transferId);
        TransferRecipient own = rows.stream()
                .filter(row -> row.getDeviceId().equals(viewerDeviceId))
                .findFirst()
                .orElse(null);
        boolean sender = transfer.getSenderDeviceId().equals(viewerDeviceId);
        if (own == null && !sender) {
            throw ApiException.forbidden("You don't have access to that file.");
        }
        if (transfer.getType() != TransferType.FILE) {
            throw ApiException.badRequest("NOT_A_FILE", "This transfer does not contain a file.");
        }
        List<TransferFile> transferFiles = filesFor(transfer);
        if (transferFiles.isEmpty()) {
            throw ApiException.badRequest("NOT_A_FILE", "This transfer does not contain a file.");
        }
        TransferFile selected = selectFile(transferFiles, fileId);
        if (!storage.exists(selected.getStorageKey())) {
            throw ApiException.gone("FILE_UNAVAILABLE", "The file is no longer available.");
        }
        boolean delivered = false;
        if (own != null) {
            delivered = recordDownload(transfer, own, selected, transferFiles, now);
        }
        return new DownloadPayload(
                selected.getStorageKey(),
                selected.getFileName(),
                selected.getContentType(),
                selected.getSizeBytes() == null ? 0L : selected.getSizeBytes(),
                delivered);
    }

    private static TransferFile selectFile(List<TransferFile> transferFiles, String fileId) {
        if (fileId == null || fileId.isBlank()) {
            return transferFiles.get(0);
        }
        return transferFiles.stream()
                .filter(candidate -> candidate.getId().equals(fileId))
                .findFirst()
                .orElseThrow(() -> ApiException.notFound(
                        "FILE_NOT_FOUND", "That file is not part of this transfer."));
    }

    /**
     * Records a recipient's download of one file and marks their delivery row
     * as DOWNLOADED once every file in the transfer has been fetched.
     */
    private synchronized boolean recordDownload(
            Transfer transfer,
            TransferRecipient row,
            TransferFile file,
            List<TransferFile> allFiles,
            Instant now) {
        if (row.getStatus() == RecipientStatus.DOWNLOADED) {
            return true;
        }
        Boolean completed = tx.execute(status -> {
            TransferRecipient current = recipients.findByTransferIdAndDeviceId(
                    transfer.getId(), row.getDeviceId()).orElse(null);
            if (current == null) {
                return false;
            }
            if (current.getStatus() == RecipientStatus.DOWNLOADED) {
                return true;
            }
            List<TransferDownload> receipts = new ArrayList<>(
                    downloads.findByTransferIdAndDeviceId(transfer.getId(), row.getDeviceId()));
            boolean alreadyRecorded = receipts.stream()
                    .anyMatch(receipt -> receipt.getFileId().equals(file.getId()));
            if (!alreadyRecorded) {
                TransferDownload receipt =
                        new TransferDownload(transfer.getId(), row.getDeviceId(), file.getId(), now);
                downloads.save(receipt);
                receipts.add(receipt);
            }
            Set<String> downloadedFileIds = new HashSet<>();
            for (TransferDownload receipt : receipts) {
                downloadedFileIds.add(receipt.getFileId());
            }
            boolean complete = allFiles.stream()
                    .allMatch(candidate -> downloadedFileIds.contains(candidate.getId()));
            if (!complete) {
                return false;
            }
            current.setStatus(RecipientStatus.DOWNLOADED);
            current.setUpdatedAt(now);
            recipients.save(current);
            row.setStatus(RecipientStatus.DOWNLOADED);
            row.setUpdatedAt(now);
            return true;
        });
        boolean delivered = Boolean.TRUE.equals(completed);
        if (delivered) {
            notifier.sendStatus(transfer.getSenderDeviceId(), statusEvent(transfer, row));
        }
        return delivered;
    }

    /** Explicit acknowledgement, used for relay text after the recipient copies it. */
    public TransferDto ack(String viewerDeviceId, String transferId) {
        requireDevice(viewerDeviceId);
        Transfer transfer = findTransfer(transferId);
        Instant now = clock.instant();
        if (transfer.isExpired(now)) {
            throw ApiException.gone("TRANSFER_EXPIRED", "This transfer has expired.");
        }
        TransferRecipient own = recipients.findByTransferIdAndDeviceId(transferId, viewerDeviceId)
                .orElseThrow(() -> ApiException.forbidden("Only a recipient can acknowledge this transfer."));
        markDownloaded(transfer, own, now);
        return toRecipientDto(transfer, own, filesFor(transfer));
    }

    private void markDownloaded(Transfer transfer, TransferRecipient row, Instant now) {
        if (row.getStatus() == RecipientStatus.DOWNLOADED) {
            return;
        }
        TransferRecipient updated = tx.execute(status -> {
            TransferRecipient current = recipients.findByTransferIdAndDeviceId(transfer.getId(), row.getDeviceId())
                    .orElse(null);
            if (current == null || current.getStatus() == RecipientStatus.DOWNLOADED) {
                return current;
            }
            current.setStatus(RecipientStatus.DOWNLOADED);
            current.setUpdatedAt(now);
            return recipients.save(current);
        });
        if (updated != null) {
            row.setStatus(updated.getStatus());
            row.setUpdatedAt(updated.getUpdatedAt());
            notifier.sendStatus(transfer.getSenderDeviceId(), statusEvent(transfer, updated));
        }
    }

    // ----------------------------------------------------------------- cleanup

    /**
     * Deletes expired transfers, their recipient rows, download receipts and
     * stored files. Status events are emitted first so connected clients can
     * update immediately.
     *
     * @return number of transfers removed
     */
    public int cleanupExpired() {
        Instant now = clock.instant();
        List<Transfer> expired = transfers.findByExpiresAtLessThanEqualOrderByExpiresAtAsc(now);
        int removed = 0;
        for (Transfer candidate : expired) {
            Cleaned cleaned = tx.execute(status -> {
                Transfer transfer = transfers.findById(candidate.getId()).orElse(null);
                if (transfer == null) {
                    return null;
                }
                List<TransferRecipient> rows = recipients.findByTransferId(transfer.getId());
                Set<String> storageKeys = new LinkedHashSet<>();
                if (transfer.getStorageKey() != null) {
                    storageKeys.add(transfer.getStorageKey());
                }
                for (TransferFile file : filesFor(transfer)) {
                    if (file.getStorageKey() != null) {
                        storageKeys.add(file.getStorageKey());
                    }
                }
                downloads.deleteByTransferId(transfer.getId());
                files.deleteByTransferId(transfer.getId());
                recipients.deleteByTransferId(transfer.getId());
                transfers.delete(transfer);
                return new Cleaned(transfer, rows, storageKeys);
            });
            if (cleaned == null) {
                continue;
            }
            removed++;
            for (String storageKey : cleaned.storageKeys()) {
                storage.delete(storageKey);
            }
            for (TransferRecipient row : cleaned.rows()) {
                TransferStatusEvent expiredEvent = new TransferStatusEvent(
                        cleaned.transfer().getId(),
                        cleaned.transfer().getSenderDeviceId(),
                        row.getDeviceId(),
                        row.getTransport(),
                        RecipientStatus.EXPIRED,
                        now);
                notifier.sendStatus(row.getDeviceId(), expiredEvent);
                if (!row.getDeviceId().equals(cleaned.transfer().getSenderDeviceId())) {
                    notifier.sendStatus(cleaned.transfer().getSenderDeviceId(), expiredEvent);
                }
            }
        }
        if (removed > 0) {
            log.info("Expired {} relay transfer(s)", removed);
        }
        return removed;
    }

    // -------------------------------------------------------------- validation

    private String validateText(String text) {
        if (text == null || text.isBlank()) {
            throw ApiException.badRequest("EMPTY_TEXT", "Write something to send.");
        }
        if (text.length() > properties.getTransfer().getMaxTextLength()) {
            throw ApiException.badRequest("TEXT_TOO_LONG",
                    "Text can be at most " + properties.getTransfer().getMaxTextLength() + " characters.");
        }
        return text;
    }

    private List<ValidatedFile> validateFiles(List<MultipartFile> rawFiles) {
        List<MultipartFile> present = rawFiles == null
                ? List.of()
                : rawFiles.stream().filter(Objects::nonNull).toList();
        if (present.isEmpty()) {
            throw ApiException.badRequest("FILE_REQUIRED", "Choose at least one file to send.");
        }
        int maxFiles = properties.getTransfer().getMaxFiles();
        if (present.size() > maxFiles) {
            throw ApiException.badRequest("TOO_MANY_FILES",
                    "You can send up to " + maxFiles + " files at once.");
        }
        long maxFile = properties.getTransfer().getMaxFileSize().toBytes();
        long total = 0;
        List<ValidatedFile> validated = new ArrayList<>();
        for (MultipartFile file : present) {
            if (file.getSize() > maxFile) {
                throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE",
                        "Each file can be at most " + humanSize(maxFile) + ".");
            }
            total += file.getSize();
            validated.add(new ValidatedFile(
                    file,
                    sanitizeFileName(file.getOriginalFilename()),
                    file.getSize(),
                    safeContentType(file.getContentType())));
        }
        long maxTotal = properties.getTransfer().getMaxTotalSize().toBytes();
        if (total > maxTotal) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "TRANSFER_TOO_LARGE",
                    "All files together can be at most " + humanSize(maxTotal) + ".");
        }
        return validated;
    }

    private List<PendingFile> storeFiles(List<ValidatedFile> validated) {
        List<PendingFile> stored = new ArrayList<>();
        try {
            for (ValidatedFile candidate : validated) {
                String storageKey;
                try (InputStream in = candidate.inputStream()) {
                    storageKey = storage.store(in);
                }
                stored.add(new PendingFile(
                        candidate.fileName(), storageKey, candidate.sizeBytes(), candidate.contentType()));
            }
            return stored;
        } catch (IOException e) {
            deleteStored(stored);
            log.error("Could not store uploaded file", e);
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "STORAGE_ERROR",
                    "The file could not be stored. Please try again.");
        }
    }

    private void deleteStored(List<PendingFile> stored) {
        for (PendingFile pending : stored) {
            storage.delete(pending.storageKey());
        }
    }

    private List<String> resolveTargets(String senderDeviceId, List<String> rawIds, Set<String> existing) {
        LinkedHashSet<String> requested = new LinkedHashSet<>();
        if (rawIds != null) {
            for (String raw : rawIds) {
                if (raw == null) {
                    continue;
                }
                for (String piece : raw.split(",")) {
                    String id = piece.trim();
                    if (!id.isEmpty()) {
                        requested.add(id);
                    }
                }
            }
        }
        if (requested.isEmpty()) {
            throw ApiException.badRequest("NO_RECIPIENTS", "Choose at least one device.");
        }
        List<String> targets = new ArrayList<>();
        for (String id : requested) {
            if (id.equals(senderDeviceId)) {
                throw ApiException.badRequest("SELF_TARGET", "You can't send to this device.");
            }
            if (existing.contains(id)) {
                continue;
            }
            if (registry.get(id).isEmpty()) {
                throw ApiException.badRequest("UNKNOWN_RECIPIENT", "One of the selected devices is no longer available.");
            }
            targets.add(id);
        }
        if (targets.size() > properties.getTransfer().getMaxTargets()) {
            throw ApiException.badRequest("TOO_MANY_RECIPIENTS",
                    "A transfer can go to at most " + properties.getTransfer().getMaxTargets() + " devices.");
        }
        return targets;
    }

    static String sanitizeFileName(String raw) {
        if (raw == null) {
            return "file";
        }
        String name = raw.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.replaceAll("[\\p{Cntrl}]", "").trim();
        if (name.isEmpty() || name.equals(".") || name.equals("..")) {
            return "file";
        }
        if (name.length() > MAX_FILENAME_LENGTH) {
            int dot = name.lastIndexOf('.');
            String extension = (dot > 0 && name.length() - dot <= 16) ? name.substring(dot) : "";
            int baseLength = MAX_FILENAME_LENGTH - extension.length();
            name = name.substring(0, Math.max(1, baseLength)) + extension;
        }
        return name;
    }

    static String safeContentType(String raw) {
        if (raw == null || raw.isBlank()) {
            return MediaType.APPLICATION_OCTET_STREAM_VALUE;
        }
        try {
            MediaType parsed = MediaType.parseMediaType(raw.trim());
            String value = parsed.toString();
            if (value.length() <= 255 && (parsed.getType().equals("application")
                    || parsed.getType().equals("text")
                    || parsed.getType().equals("image")
                    || parsed.getType().equals("audio")
                    || parsed.getType().equals("video")
                    || parsed.getType().equals("font")
                    || parsed.getType().equals("multipart"))) {
                return value;
            }
        } catch (InvalidMediaTypeException ignored) {
            // fall through
        }
        return MediaType.APPLICATION_OCTET_STREAM_VALUE;
    }

    private static String humanSize(long bytes) {
        if (bytes >= 1024L * 1024L * 1024L) {
            return (bytes / (1024L * 1024L * 1024L)) + " GB";
        }
        if (bytes >= 1024L * 1024L) {
            return (bytes / (1024L * 1024L)) + " MB";
        }
        if (bytes >= 1024L) {
            return (bytes / 1024L) + " KB";
        }
        return bytes + " bytes";
    }

    // ----------------------------------------------------------------- mapping

    private Transfer findTransfer(String transferId) {
        if (transferId == null || transferId.isBlank()) {
            throw ApiException.notFound("TRANSFER_NOT_FOUND", "That transfer no longer exists.");
        }
        return transfers.findById(transferId)
                .orElseThrow(() -> ApiException.notFound("TRANSFER_NOT_FOUND", "That transfer no longer exists."));
    }

    /**
     * Real file rows for a transfer. Transfers stored before multi-file support
     * have only the legacy columns on {@link Transfer}; they are exposed as a
     * single virtual file so older relay items stay downloadable.
     */
    private List<TransferFile> filesFor(Transfer transfer) {
        if (transfer.getType() != TransferType.FILE) {
            return List.of();
        }
        List<TransferFile> rows = files.findByTransferIdOrderByPositionAsc(transfer.getId());
        if (!rows.isEmpty()) {
            return rows;
        }
        if (transfer.getStorageKey() == null) {
            return List.of();
        }
        return List.of(new TransferFile(
                LEGACY_FILE_ID,
                transfer.getId(),
                0,
                transfer.getFileName() == null || transfer.getFileName().isBlank() ? "file" : transfer.getFileName(),
                transfer.getStorageKey(),
                transfer.getSizeBytes() == null ? 0L : transfer.getSizeBytes(),
                transfer.getContentType() == null ? MediaType.APPLICATION_OCTET_STREAM_VALUE : transfer.getContentType()));
    }

    private void requireDevice(String deviceId) {
        if (registry.get(deviceId).isEmpty()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "DEVICE_UNKNOWN", "This device is no longer registered.");
        }
    }

    private boolean isOnline(String deviceId) {
        return registry.get(deviceId).map(Device::isOnline).orElse(false);
    }

    private String deviceName(String deviceId) {
        return registry.get(deviceId).map(Device::getName).orElse("Removed device");
    }

    private TransferStatusEvent statusEvent(Transfer transfer, TransferRecipient row) {
        return new TransferStatusEvent(
                transfer.getId(),
                transfer.getSenderDeviceId(),
                row.getDeviceId(),
                row.getTransport(),
                row.getStatus(),
                row.getUpdatedAt());
    }

    private static List<TransferFileDto> toFileDtos(List<TransferFile> transferFiles) {
        return transferFiles.stream()
                .map(file -> new TransferFileDto(
                        file.getId(),
                        file.getFileName(),
                        file.getSizeBytes() == null ? 0L : file.getSizeBytes(),
                        file.getContentType()))
                .toList();
    }

    private TransferDto toSenderDto(Transfer transfer, List<TransferRecipient> rows, List<TransferFile> transferFiles) {
        List<RecipientDto> recipientDtos = rows.stream()
                .map(row -> new RecipientDto(
                        row.getDeviceId(), deviceName(row.getDeviceId()), row.getTransport(),
                        row.getStatus(), row.getUpdatedAt()))
                .toList();
        TransferFile first = transferFiles.isEmpty() ? null : transferFiles.get(0);
        return new TransferDto(
                transfer.getId(),
                transfer.getSenderDeviceId(),
                deviceName(transfer.getSenderDeviceId()),
                transfer.getType(),
                transfer.getTextContent(),
                first == null ? null : first.getFileName(),
                first == null ? null : first.getSizeBytes(),
                first == null ? null : first.getContentType(),
                toFileDtos(transferFiles),
                transfer.getCreatedAt(),
                transfer.getExpiresAt(),
                recipientDtos);
    }

    private TransferDto toRecipientDto(Transfer transfer, TransferRecipient own, List<TransferFile> transferFiles) {
        RecipientDto recipient = new RecipientDto(
                own.getDeviceId(), deviceName(own.getDeviceId()), own.getTransport(),
                own.getStatus(), own.getUpdatedAt());
        TransferFile first = transferFiles.isEmpty() ? null : transferFiles.get(0);
        return new TransferDto(
                transfer.getId(),
                transfer.getSenderDeviceId(),
                deviceName(transfer.getSenderDeviceId()),
                transfer.getType(),
                transfer.getTextContent(),
                first == null ? null : first.getFileName(),
                first == null ? null : first.getSizeBytes(),
                first == null ? null : first.getContentType(),
                toFileDtos(transferFiles),
                transfer.getCreatedAt(),
                transfer.getExpiresAt(),
                List.of(recipient));
    }

    private InboxItemDto toInboxItem(Transfer transfer, TransferRecipient row, List<TransferFile> transferFiles) {
        TransferFile first = transferFiles.isEmpty() ? null : transferFiles.get(0);
        return new InboxItemDto(
                transfer.getId(),
                transfer.getSenderDeviceId(),
                deviceName(transfer.getSenderDeviceId()),
                transfer.getType(),
                transfer.getTextContent(),
                first == null ? null : first.getFileName(),
                first == null ? null : first.getSizeBytes(),
                first == null ? null : first.getContentType(),
                toFileDtos(transferFiles),
                transfer.getCreatedAt(),
                transfer.getExpiresAt(),
                row.getTransport(),
                row.getStatus(),
                row.getUpdatedAt());
    }

    private record Persisted(Transfer transfer, List<TransferRecipient> rows, List<TransferFile> files) {
    }

    private record AddResult(
            Transfer transfer,
            List<TransferRecipient> rows,
            List<TransferRecipient> added,
            List<TransferFile> files) {
    }

    private record Cleaned(Transfer transfer, List<TransferRecipient> rows, Set<String> storageKeys) {
    }

    private record ValidatedFile(MultipartFile file, String fileName, long sizeBytes, String contentType) {
        InputStream inputStream() throws IOException {
            return file.getInputStream();
        }
    }

    private record PendingFile(String fileName, String storageKey, long sizeBytes, String contentType) {
    }
}

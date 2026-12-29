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
 * Files are streamed to storage, never loaded into memory.
 */
@Service
public class TransferService {

    private static final Logger log = LoggerFactory.getLogger(TransferService.class);
    private static final int MAX_FILENAME_LENGTH = 180;

    private final TransferRepository transfers;
    private final TransferRecipientRepository recipients;
    private final DeviceRegistry registry;
    private final FileStorage storage;
    private final TransferNotifier notifier;
    private final AppProperties properties;
    private final Clock clock;
    private final TransactionTemplate tx;

    public TransferService(
            TransferRepository transfers,
            TransferRecipientRepository recipients,
            DeviceRegistry registry,
            FileStorage storage,
            TransferNotifier notifier,
            AppProperties properties,
            Clock clock,
            PlatformTransactionManager transactionManager) {
        this.transfers = transfers;
        this.recipients = recipients;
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
            MultipartFile file,
            List<String> rawRecipientIds) {
        requireDevice(senderDeviceId);
        if (type == null) {
            throw ApiException.badRequest("INVALID_TYPE", "Choose text or a file to send.");
        }
        List<String> targets = resolveTargets(senderDeviceId, rawRecipientIds, Set.of());

        String textContent = null;
        String fileName = null;
        String storageKey = null;
        Long sizeBytes = null;
        String contentType = null;

        if (type == TransferType.TEXT) {
            textContent = validateText(text);
        } else {
            FilePayload payload = validateFile(file);
            fileName = payload.fileName();
            sizeBytes = payload.sizeBytes();
            contentType = payload.contentType();
            try (InputStream in = payload.inputStream()) {
                storageKey = storage.store(in);
            } catch (IOException e) {
                log.error("Could not store uploaded file", e);
                throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "STORAGE_ERROR",
                        "The file could not be stored. Please try again.");
            }
        }

        final String storedKey = storageKey;
        final String storedText = textContent;
        final String storedFileName = fileName;
        final Long storedSize = sizeBytes;
        final String storedContentType = contentType;
        try {
            Persisted persisted = tx.execute(status -> persistTransfer(
                    senderDeviceId, type, storedText, storedFileName, storedKey, storedSize, storedContentType, targets));
            Objects.requireNonNull(persisted, "persist result");
            notifyInitialIncoming(persisted);
            return toSenderDto(persisted.transfer(), persisted.rows());
        } catch (RuntimeException e) {
            if (storedKey != null) {
                storage.delete(storedKey);
            }
            throw e;
        }
    }

    private Persisted persistTransfer(
            String senderDeviceId,
            TransferType type,
            String textContent,
            String fileName,
            String storageKey,
            Long sizeBytes,
            String contentType,
            List<String> targets) {
        Instant now = clock.instant();
        Instant expiresAt = now.plus(properties.getTransfer().getTtl());
        Transfer transfer = new Transfer(
                UUID.randomUUID().toString(),
                senderDeviceId,
                type,
                textContent,
                fileName,
                storageKey,
                sizeBytes,
                contentType,
                now,
                expiresAt);
        transfers.save(transfer);

        List<TransferRecipient> rows = new ArrayList<>();
        for (String target : targets) {
            RecipientStatus initial = isOnline(target) ? RecipientStatus.NOTIFIED : RecipientStatus.PENDING;
            rows.add(new TransferRecipient(transfer.getId(), target, Transport.RELAY, initial, now));
        }
        recipients.saveAll(rows);
        return new Persisted(transfer, rows);
    }

    private void notifyInitialIncoming(Persisted persisted) {
        for (TransferRecipient row : persisted.rows()) {
            if (row.getStatus() == RecipientStatus.NOTIFIED) {
                notifier.sendIncoming(row.getDeviceId(), toRecipientDto(persisted.transfer(), row));
            }
        }
    }

    // ------------------------------------------------------------ relay fallback

    /**
     * Adds relay recipients to an existing transfer. Used when a nearby direct
     * (WebRTC) attempt fails after the relay upload already exists, so the
     * sender never has to upload the same file twice. Idempotent per device.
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
            List<TransferRecipient> rows = new ArrayList<>(recipients.findByTransferId(transferId));
            Set<String> existing = new LinkedHashSet<>();
            for (TransferRecipient row : rows) {
                existing.add(row.getDeviceId());
            }
            List<String> targets = resolveTargets(senderDeviceId, rawDeviceIds, existing);
            if (targets.isEmpty()) {
                return new AddResult(transfer, rows, List.of());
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
            return new AddResult(transfer, rows, added);
        });
        Objects.requireNonNull(result, "add result");
        for (TransferRecipient row : result.added()) {
            if (row.getStatus() == RecipientStatus.NOTIFIED) {
                notifier.sendIncoming(row.getDeviceId(), toRecipientDto(result.transfer(), row));
            }
        }
        return toSenderDto(result.transfer(), result.rows());
    }

    // -------------------------------------------------------------------- read

    public TransferDto get(String viewerDeviceId, String transferId) {
        requireDevice(viewerDeviceId);
        Transfer transfer = findTransfer(transferId);
        if (transfer.isExpired(clock.instant())) {
            throw ApiException.gone("TRANSFER_EXPIRED", "This transfer has expired.");
        }
        List<TransferRecipient> rows = recipients.findByTransferId(transferId);
        if (transfer.getSenderDeviceId().equals(viewerDeviceId)) {
            return toSenderDto(transfer, rows);
        }
        TransferRecipient own = rows.stream()
                .filter(row -> row.getDeviceId().equals(viewerDeviceId))
                .findFirst()
                .orElseThrow(() -> ApiException.forbidden("You don't have access to that transfer."));
        return toRecipientDto(transfer, own);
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
                items.add(toInboxItem(transfer, row));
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

    public DownloadPayload download(String viewerDeviceId, String transferId) {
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
        if (transfer.getType() != TransferType.FILE || transfer.getStorageKey() == null) {
            throw ApiException.badRequest("NOT_A_FILE", "This transfer does not contain a file.");
        }
        if (!storage.exists(transfer.getStorageKey())) {
            throw ApiException.gone("FILE_UNAVAILABLE", "The file is no longer available.");
        }
        if (own != null) {
            markDownloaded(transfer, own, now);
        }
        return new DownloadPayload(
                transfer.getStorageKey(),
                transfer.getFileName(),
                transfer.getContentType(),
                transfer.getSizeBytes() == null ? 0L : transfer.getSizeBytes());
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
        return toRecipientDto(transfer, own);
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
     * Deletes expired transfers, their recipient rows and stored files. Status
     * events are emitted first so connected clients can update immediately.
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
                recipients.deleteByTransferId(transfer.getId());
                transfers.delete(transfer);
                return new Cleaned(transfer, rows);
            });
            if (cleaned == null) {
                continue;
            }
            removed++;
            if (cleaned.transfer().getStorageKey() != null) {
                storage.delete(cleaned.transfer().getStorageKey());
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

    private FilePayload validateFile(MultipartFile file) {
        if (file == null) {
            throw ApiException.badRequest("FILE_REQUIRED", "Choose a file to send.");
        }
        long max = properties.getTransfer().getMaxFileSize().toBytes();
        if (file.getSize() > max) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE",
                    "Files can be at most " + humanSize(max) + ".");
        }
        return new FilePayload(file, sanitizeFileName(file.getOriginalFilename()), file.getSize(),
                safeContentType(file.getContentType()));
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

    private TransferDto toSenderDto(Transfer transfer, List<TransferRecipient> rows) {
        List<RecipientDto> recipientDtos = rows.stream()
                .map(row -> new RecipientDto(
                        row.getDeviceId(), deviceName(row.getDeviceId()), row.getTransport(),
                        row.getStatus(), row.getUpdatedAt()))
                .toList();
        return new TransferDto(
                transfer.getId(),
                transfer.getSenderDeviceId(),
                deviceName(transfer.getSenderDeviceId()),
                transfer.getType(),
                transfer.getTextContent(),
                transfer.getFileName(),
                transfer.getSizeBytes(),
                transfer.getContentType(),
                transfer.getCreatedAt(),
                transfer.getExpiresAt(),
                recipientDtos);
    }

    private TransferDto toRecipientDto(Transfer transfer, TransferRecipient own) {
        RecipientDto recipient = new RecipientDto(
                own.getDeviceId(), deviceName(own.getDeviceId()), own.getTransport(),
                own.getStatus(), own.getUpdatedAt());
        return new TransferDto(
                transfer.getId(),
                transfer.getSenderDeviceId(),
                deviceName(transfer.getSenderDeviceId()),
                transfer.getType(),
                transfer.getTextContent(),
                transfer.getFileName(),
                transfer.getSizeBytes(),
                transfer.getContentType(),
                transfer.getCreatedAt(),
                transfer.getExpiresAt(),
                List.of(recipient));
    }

    private InboxItemDto toInboxItem(Transfer transfer, TransferRecipient row) {
        return new InboxItemDto(
                transfer.getId(),
                transfer.getSenderDeviceId(),
                deviceName(transfer.getSenderDeviceId()),
                transfer.getType(),
                transfer.getTextContent(),
                transfer.getFileName(),
                transfer.getSizeBytes(),
                transfer.getContentType(),
                transfer.getCreatedAt(),
                transfer.getExpiresAt(),
                row.getTransport(),
                row.getStatus(),
                row.getUpdatedAt());
    }

    private record Persisted(Transfer transfer, List<TransferRecipient> rows) {
    }

    private record AddResult(Transfer transfer, List<TransferRecipient> rows, List<TransferRecipient> added) {
    }

    private record Cleaned(Transfer transfer, List<TransferRecipient> rows) {
    }

    private record FilePayload(MultipartFile file, String fileName, long sizeBytes, String contentType) {
        InputStream inputStream() throws IOException {
            return file.getInputStream();
        }
    }
}

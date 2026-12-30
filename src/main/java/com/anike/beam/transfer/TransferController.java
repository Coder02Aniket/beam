package com.anike.beam.transfer;

import com.anike.beam.security.AuthDevice;
import com.anike.beam.storage.FileStorage;
import com.anike.beam.web.ApiException;
import jakarta.validation.Valid;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@RestController
@RequestMapping("/api/transfers")
public class TransferController {

    private final TransferService transferService;
    private final FileStorage storage;

    public TransferController(TransferService transferService, FileStorage storage) {
        this.transferService = transferService;
        this.storage = storage;
    }

    /**
     * Creates a relay transfer. Multipart fields: {@code type} (TEXT or FILE),
     * {@code text}, one or more {@code files} parts (the singular legacy
     * {@code file} part is also accepted) and one or more {@code recipientIds}.
     */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<TransferDto> create(
            @AuthenticationPrincipal AuthDevice me,
            @RequestParam String type,
            @RequestParam(required = false) String text,
            @RequestParam(name = "recipientIds", required = false) List<String> recipientIds,
            @RequestPart(name = "files", required = false) List<MultipartFile> files,
            @RequestPart(name = "file", required = false) MultipartFile file) {
        TransferType transferType;
        try {
            transferType = TransferType.valueOf(type.trim().toUpperCase(Locale.ROOT));
        } catch (RuntimeException e) {
            throw ApiException.badRequest("INVALID_TYPE", "Choose text or a file to send.");
        }
        List<MultipartFile> uploads = new ArrayList<>();
        if (files != null) {
            uploads.addAll(files);
        }
        if (file != null) {
            uploads.add(file);
        }
        TransferDto created = transferService.create(me.deviceId(), transferType, text, uploads, recipientIds);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    /** Adds relay recipients to an existing transfer (used for direct-to-relay fallback). */
    @PostMapping("/{id}/recipients")
    public TransferDto addRecipients(
            @AuthenticationPrincipal AuthDevice me,
            @PathVariable String id,
            @Valid @RequestBody AddRecipientsRequest request) {
        return transferService.addRecipients(me.deviceId(), id, request.deviceIds());
    }

    @GetMapping("/{id}")
    public TransferDto get(@AuthenticationPrincipal AuthDevice me, @PathVariable String id) {
        return transferService.get(me.deviceId(), id);
    }

    /** Acknowledges that the recipient has secured a relay item (used for text). */
    @PostMapping("/{id}/ack")
    public TransferDto ack(@AuthenticationPrincipal AuthDevice me, @PathVariable String id) {
        return transferService.ack(me.deviceId(), id);
    }

    /**
     * Streams the first file of a relay transfer. Kept for single-file clients;
     * the multi-file UI uses {@code /files/{fileId}/download}.
     */
    @GetMapping("/{id}/download")
    public ResponseEntity<StreamingResponseBody> download(@AuthenticationPrincipal AuthDevice me, @PathVariable String id) {
        return stream(transferService.download(me.deviceId(), id));
    }

    /**
     * Streams one relay file as an attachment. Access is limited to the sender
     * and listed recipients. Downloads are always served as attachments, with
     * the original filename encoded safely for both ASCII and Unicode clients.
     */
    @GetMapping("/{id}/files/{fileId}/download")
    public ResponseEntity<StreamingResponseBody> downloadFile(
            @AuthenticationPrincipal AuthDevice me,
            @PathVariable String id,
            @PathVariable String fileId) {
        return stream(transferService.download(me.deviceId(), id, fileId));
    }

    private ResponseEntity<StreamingResponseBody> stream(DownloadPayload payload) {
        MediaType mediaType = MediaType.APPLICATION_OCTET_STREAM;
        try {
            mediaType = MediaType.parseMediaType(payload.contentType());
        } catch (RuntimeException ignored) {
            // Stored content types are validated on upload; fall back defensively.
        }
        String filename = payload.fileName() == null || payload.fileName().isBlank() ? "file" : payload.fileName();
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(filename, StandardCharsets.UTF_8)
                .build();
        StreamingResponseBody body = outputStream -> {
            try (InputStream in = storage.open(payload.storageKey())) {
                in.transferTo(outputStream);
                outputStream.flush();
            } catch (IOException e) {
                throw e;
            }
        };
        return ResponseEntity.ok()
                .contentType(mediaType)
                .contentLength(payload.sizeBytes())
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header("X-Content-Type-Options", "nosniff")
                .header("X-Beam-Delivered", Boolean.toString(payload.delivered()))
                .cacheControl(CacheControl.noStore())
                .body(body);
    }
}

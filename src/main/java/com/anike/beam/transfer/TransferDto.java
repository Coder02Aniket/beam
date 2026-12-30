package com.anike.beam.transfer;

import java.time.Instant;
import java.util.List;

/**
 * Transfer view. The sender sees every recipient; a recipient only sees their
 * own delivery row, so recipient lists are never leaked between devices.
 */
public record TransferDto(
        String id,
        String senderDeviceId,
        String senderName,
        TransferType type,
        String textContent,
        String fileName,
        Long sizeBytes,
        String contentType,
        List<TransferFileDto> files,
        Instant createdAt,
        Instant expiresAt,
        List<RecipientDto> recipients) {
}

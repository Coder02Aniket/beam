package com.anike.beam.transfer;

import java.time.Instant;
import java.util.List;

/** One transfer as seen from the receiving device's inbox. */
public record InboxItemDto(
        String transferId,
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
        Transport transport,
        RecipientStatus status,
        Instant updatedAt) {
}

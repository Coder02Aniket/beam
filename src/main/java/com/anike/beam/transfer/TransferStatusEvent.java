package com.anike.beam.transfer;

import java.time.Instant;

/** Pushed to the sender (and affected recipient) whenever a delivery state changes. */
public record TransferStatusEvent(
        String transferId,
        String senderDeviceId,
        String deviceId,
        Transport transport,
        RecipientStatus status,
        Instant updatedAt) {
}

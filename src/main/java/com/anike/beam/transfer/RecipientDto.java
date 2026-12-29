package com.anike.beam.transfer;

import java.time.Instant;

public record RecipientDto(
        String deviceId,
        String deviceName,
        Transport transport,
        RecipientStatus status,
        Instant updatedAt) {
}

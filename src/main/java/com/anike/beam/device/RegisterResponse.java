package com.anike.beam.device;

import java.time.Instant;

public record RegisterResponse(DeviceDto device, String token, Instant expiresAt) {
}

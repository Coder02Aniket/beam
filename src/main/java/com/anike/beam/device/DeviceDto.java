package com.anike.beam.device;

import java.time.Instant;

/**
 * Public device view. It never includes the raw IP or the network group hash;
 * "nearby" is computed server-side relative to the requesting device.
 */
public record DeviceDto(
        String id,
        String name,
        boolean online,
        boolean nearby,
        boolean self,
        Instant lastSeen) {


}

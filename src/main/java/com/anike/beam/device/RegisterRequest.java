package com.anike.beam.device;

import jakarta.validation.constraints.Size;

public record RegisterRequest(
        @Size(max = 32, message = "Device names can be at most 32 characters.")
        String name) {
}

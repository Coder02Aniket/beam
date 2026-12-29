package com.anike.beam.device;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RenameRequest(
        @NotBlank(message = "Give this device a name.")
        @Size(max = 32, message = "Device names can be at most 32 characters.")
        String name) {
}

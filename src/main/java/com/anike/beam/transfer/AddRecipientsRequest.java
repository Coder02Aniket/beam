package com.anike.beam.transfer;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;

public record AddRecipientsRequest(
        @NotEmpty(message = "Choose at least one device.")
        @Size(max = 32, message = "Too many devices in one transfer.")
        List<@NotBlank(message = "Recipient IDs cannot be blank.") String> deviceIds) {
}

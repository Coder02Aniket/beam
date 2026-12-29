package com.anike.beam.signaling;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Signal delivered to the target's {@code /user/queue/signal}. The sender
 * identity is attached by the server, never trusted from the client.
 */
public record ForwardedSignal(
        String type,
        String transferId,
        JsonNode payload,
        String fromDeviceId,
        String fromName) {
}

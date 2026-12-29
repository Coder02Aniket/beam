package com.anike.beam.signaling;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * WebRTC signaling envelope sent by a browser to {@code /app/signal/{target}}.
 * The server never inspects SDP/ICE payloads; it only validates and relays.
 */
public record SignalMessage(String type, String transferId, JsonNode payload) {
}

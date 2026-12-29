package com.anike.beam.signaling;

import com.anike.beam.device.Device;
import com.anike.beam.device.DeviceRegistry;
import com.anike.beam.security.TokenService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

/**
 * Forwards WebRTC offers, answers and ICE candidates between nearby devices.
 * It refuses to relay across network groups, to offline devices, to self, and
 * rejects malformed or oversized payloads.
 */
@Service
public class SignalService {

    private static final Logger log = LoggerFactory.getLogger(SignalService.class);
    private static final Set<String> ALLOWED_TYPES = Set.of("offer", "answer", "ice", "cancel");
    private static final int MAX_TRANSFER_ID_LENGTH = 80;
    private static final int MAX_PAYLOAD_CHARS = 48_000;

    private final DeviceRegistry registry;
    private final TokenService tokenService;
    private final SimpMessagingTemplate messagingTemplate;
    private final ObjectMapper objectMapper;

    public SignalService(
            DeviceRegistry registry,
            TokenService tokenService,
            SimpMessagingTemplate messagingTemplate,
            ObjectMapper objectMapper) {
        this.registry = registry;
        this.tokenService = tokenService;
        this.messagingTemplate = messagingTemplate;
        this.objectMapper = objectMapper;
    }

    public void forward(String fromDeviceId, String targetDeviceId, SignalMessage message) {
        if (message == null) {
            sendError(fromDeviceId, "", "BAD_SIGNAL", "That signal could not be forwarded.");
            return;
        }
        String type = message.type() == null ? "" : message.type().trim().toLowerCase(java.util.Locale.ROOT);
        String transferId = message.transferId() == null ? "" : message.transferId().trim();
        JsonNode payload = message.payload();

        if (!ALLOWED_TYPES.contains(type)
                || transferId.isEmpty()
                || transferId.length() > MAX_TRANSFER_ID_LENGTH
                || payload == null
                || payload.isNull()
                || payload.isMissingNode()
                || payload.toString().length() > MAX_PAYLOAD_CHARS) {
            sendError(fromDeviceId, transferId, "BAD_SIGNAL", "That signal could not be forwarded.");
            return;
        }

        Device sender = registry.get(fromDeviceId).orElse(null);
        if (sender == null) {
            return;
        }
        Device target = registry.get(targetDeviceId).orElse(null);
        if (target == null || target.getId().equals(sender.getId())) {
            if (!"cancel".equals(type)) {
                sendError(fromDeviceId, transferId, "PEER_UNAVAILABLE", "That device is no longer available.");
            }
            return;
        }
        if (!target.isOnline()) {
            if (!"cancel".equals(type)) {
                sendError(fromDeviceId, transferId, "PEER_OFFLINE", "That device went offline.");
            }
            return;
        }
        if (!tokenService.sameNetwork(sender.getNetworkGroupId(), target.getNetworkGroupId())) {
            if (!"cancel".equals(type)) {
                sendError(fromDeviceId, transferId, "NOT_NEARBY", "Direct transfer is only available to nearby devices.");
            }
            return;
        }

        ForwardedSignal forwarded = new ForwardedSignal(type, transferId, payload, sender.getId(), sender.getName());
        try {
            messagingTemplate.convertAndSendToUser(target.getId(), "/queue/signal", forwarded);
        } catch (RuntimeException e) {
            log.warn("Could not forward {} signal to {}: {}", type, target.getId(), e.getMessage());
        }
    }

    private void sendError(String toDeviceId, String transferId, String code, String text) {
        try {
            ObjectNode payload = objectMapper.createObjectNode();
            payload.put("code", code);
            payload.put("message", text);
            ForwardedSignal error = new ForwardedSignal("error", transferId, payload, "server", "Beam");
            messagingTemplate.convertAndSendToUser(toDeviceId, "/queue/signal", error);
        } catch (RuntimeException e) {
            log.warn("Could not deliver signaling error to {}: {}", toDeviceId, e.getMessage());
        }
    }
}

package com.anike.beam.transfer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;

/**
 * Sends user-scoped STOMP messages. Failures are logged and swallowed: a
 * missed push must never roll back a stored transfer, and the inbox REST
 * endpoint remains the source of truth.
 */
@Component
public class TransferNotifier {

    private static final Logger log = LoggerFactory.getLogger(TransferNotifier.class);

    public static final String INCOMING_QUEUE = "/queue/incoming";
    public static final String STATUS_QUEUE = "/queue/status";

    private final SimpMessagingTemplate messagingTemplate;

    public TransferNotifier(SimpMessagingTemplate messagingTemplate) {
        this.messagingTemplate = messagingTemplate;
    }

    public void sendIncoming(String deviceId, TransferDto transfer) {
        try {
            messagingTemplate.convertAndSendToUser(deviceId, INCOMING_QUEUE, transfer);
        } catch (RuntimeException e) {
            log.warn("Could not push incoming transfer {} to {}: {}", transfer.id(), deviceId, e.getMessage());
        }
    }

    public void sendStatus(String deviceId, TransferStatusEvent event) {
        try {
            messagingTemplate.convertAndSendToUser(deviceId, STATUS_QUEUE, event);
        } catch (RuntimeException e) {
            log.warn("Could not push transfer status for {} to {}: {}", event.transferId(), deviceId, e.getMessage());
        }
    }
}

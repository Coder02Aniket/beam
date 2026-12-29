package com.anike.beam.device;

import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionConnectedEvent;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

/**
 * Translates STOMP lifecycle events into device presence transitions.
 * Session ownership is bound during the authenticated CONNECT frame.
 */
@Component
public class WebSocketPresenceListener {

    private final DeviceService deviceService;

    public WebSocketPresenceListener(DeviceService deviceService) {
        this.deviceService = deviceService;
    }

    @EventListener
    public void onConnected(SessionConnectedEvent event) {
        String sessionId = SimpMessageHeaderAccessor.getSessionId(event.getMessage().getHeaders());
        String deviceId = event.getUser() != null ? event.getUser().getName() : null;
        deviceService.sessionConnected(deviceId, sessionId);
    }

    @EventListener
    public void onDisconnected(SessionDisconnectEvent event) {
        deviceService.sessionDisconnected(event.getSessionId());
    }
}

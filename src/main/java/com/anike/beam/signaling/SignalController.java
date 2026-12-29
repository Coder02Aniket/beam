package com.anike.beam.signaling;

import java.security.Principal;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Controller;

@Controller
public class SignalController {

    private final SignalService signalService;

    public SignalController(SignalService signalService) {
        this.signalService = signalService;
    }

    @MessageMapping("/signal/{targetDeviceId}")
    public void signal(
            @DestinationVariable String targetDeviceId,
            @Payload SignalMessage message,
            Principal principal) {
        if (principal == null || principal.getName() == null) {
            return;
        }
        signalService.forward(principal.getName(), targetDeviceId, message);
    }
}

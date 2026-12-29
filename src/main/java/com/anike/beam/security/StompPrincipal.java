package com.anike.beam.security;

import java.security.Principal;

/** Principal attached to a STOMP session after a successful CONNECT. */
public record StompPrincipal(String deviceId) implements Principal {

    @Override
    public String getName() {
        return deviceId;
    }
}

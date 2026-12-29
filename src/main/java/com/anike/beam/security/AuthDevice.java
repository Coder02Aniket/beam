package com.anike.beam.security;

import java.security.Principal;

/**
 * Authenticated device placed in the Spring Security context for REST calls.
 * The principal name is the server-issued device ID.
 */
public record AuthDevice(String deviceId, String name) implements Principal {

    @Override
    public String getName() {
        return deviceId;
    }
}

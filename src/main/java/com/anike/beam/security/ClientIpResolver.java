package com.anike.beam.security;

import com.anike.beam.config.AppProperties;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

/**
 * Determines the client address used for opaque network grouping.
 *
 * <p>By default only the socket peer address is used, because forwarding
 * headers are trivially spoofed. When Beam runs behind a reverse proxy that
 * overwrites {@code X-Forwarded-For}, set
 * {@code app.network.trust-forwarded-headers=true}. Raw addresses are never
 * stored or returned; {@link TokenService#networkGroup(String)} hashes them.
 */
@Component
public class ClientIpResolver {

    private final boolean trustForwardedHeaders;

    public ClientIpResolver(AppProperties properties) {
        this.trustForwardedHeaders = properties.getNetwork().isTrustForwardedHeaders();
    }

    public String resolve(HttpServletRequest request) {
        if (trustForwardedHeaders) {
            String forwardedFor = request.getHeader("X-Forwarded-For");
            if (forwardedFor != null) {
                for (String piece : forwardedFor.split(",")) {
                    String candidate = normalize(piece);
                    if (candidate != null) {
                        return candidate;
                    }
                }
            }
            String realIp = normalize(request.getHeader("X-Real-IP"));
            if (realIp != null) {
                return realIp;
            }
        }
        return request.getRemoteAddr();
    }

    static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.startsWith("[") && value.contains("]")) {
            value = value.substring(1, value.indexOf(']'));
        }
        if (value.isEmpty() || value.length() > 64) {
            return null;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c)) {
                return null;
            }
        }
        return value;
    }
}

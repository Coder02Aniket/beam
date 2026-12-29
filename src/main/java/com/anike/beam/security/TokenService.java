package com.anike.beam.security;

import com.anike.beam.config.AppProperties;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Locale;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Issues and verifies compact HMAC-SHA256 device tokens. Tokens are stateless;
 * the device must still exist in the in-memory registry to authenticate.
 * Also derives opaque network-group IDs from client IPs so raw IPs are never
 * stored or exposed. Devices are grouped by subnet prefix (IPv4 /24 and IPv6
 * /64 by default), not by exact address: two devices on the same Wi-Fi have
 * different addresses but share a subnet.
 */
@Service
public class TokenService {

    private static final Logger log = LoggerFactory.getLogger(TokenService.class);
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder URL_DECODER = Base64.getUrlDecoder();
    private static final String LOOPBACK_GROUP = "local";
    private static final String LAN_PREFIX = "lan:";
    private static final String WAN_PREFIX = "wan:";
    private static final String UNKNOWN_GROUP = "unknown";

    private final byte[] key;
    private final Duration tokenTtl;
    private final Clock clock;
    private final int ipv4PrefixLength;
    private final int ipv6PrefixLength;

    public TokenService(AppProperties properties, Clock clock) {
        this.clock = clock;
        this.tokenTtl = properties.getSecurity().getTokenTtl();
        this.ipv4PrefixLength = validatePrefix(
                "app.network.ipv4-prefix-length", properties.getNetwork().getIpv4PrefixLength(), 32);
        this.ipv6PrefixLength = validatePrefix(
                "app.network.ipv6-prefix-length", properties.getNetwork().getIpv6PrefixLength(), 128);
        String configured = properties.getSecurity().getTokenSecret();
        if (configured == null || configured.isBlank()) {
            this.key = new byte[32];
            new SecureRandom().nextBytes(this.key);
            log.warn("app.security.token-secret is not set; using an ephemeral signing key. "
                    + "Devices will need to re-register after a restart.");
        } else {
            this.key = sha256(configured.getBytes(StandardCharsets.UTF_8));
        }
    }

    public record IssuedToken(String token, Instant expiresAt) {
    }

    public IssuedToken issue(String deviceId) {
        Instant expiresAt = clock.instant().plus(tokenTtl);
        String payload = deviceId + "." + expiresAt.getEpochSecond();
        String signature = URL_ENCODER.encodeToString(hmac(("token:" + payload).getBytes(StandardCharsets.UTF_8)));
        return new IssuedToken(payload + "." + signature, expiresAt);
    }

    public Optional<String> verify(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String[] parts = token.trim().split("\\.", -1);
        if (parts.length != 3 || parts[0].isBlank()) {
            return Optional.empty();
        }
        long expiresEpoch;
        try {
            expiresEpoch = Long.parseLong(parts[1]);
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
        if (expiresEpoch <= clock.instant().getEpochSecond()) {
            return Optional.empty();
        }
        String payload = parts[0] + "." + parts[1];
        String expected = URL_ENCODER.encodeToString(hmac(("token:" + payload).getBytes(StandardCharsets.UTF_8)));
        byte[] provided = parts[2].getBytes(StandardCharsets.UTF_8);
        byte[] expectedBytes = expected.getBytes(StandardCharsets.UTF_8);
        if (provided.length != expectedBytes.length) {
            return Optional.empty();
        }
        try {
            // Compare decoded signatures so alternative base64 encodings cannot cause mismatches.
            byte[] providedDecoded = URL_DECODER.decode(parts[2]);
            byte[] expectedDecoded = URL_DECODER.decode(expected);
            if (!MessageDigest.isEqual(providedDecoded, expectedDecoded)) {
                return Optional.empty();
            }
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        return Optional.of(parts[0]);
    }

    /**
     * Opaque, stable network group for the subnet containing this client, never
     * the raw IP. IPs in the same configured subnet produce the same group.
     * Loopback gets a marker that {@link #sameNetwork} treats as nearby to any
     * private network, because a browser on the server host (localhost) and a
     * phone on that host's Wi-Fi are physically on the same LAN even though
     * their source addresses differ.
     */
    public String networkGroup(String clientIp) {
        String normalized = normalizeIp(clientIp);
        byte[] address = parseAddress(normalized);
        if (address == null) {
            return UNKNOWN_GROUP;
        }
        if (isLoopback(address)) {
            return LOOPBACK_GROUP;
        }
        int prefixLength = address.length == 4 ? ipv4PrefixLength : ipv6PrefixLength;
        String subnet = formatSubnet(mask(address, prefixLength), prefixLength);
        String kind = isPrivate(address) ? LAN_PREFIX : WAN_PREFIX;
        return kind + digestHex("network:" + subnet);
    }

    /**
     * Whether two opaque network groups may attempt a direct transfer.
     * Loopback matches only private-network groups, so a local browser does not
     * treat devices on a public network as nearby.
     */
    public boolean sameNetwork(String firstGroup, String secondGroup) {
        if (firstGroup == null || secondGroup == null
                || UNKNOWN_GROUP.equals(firstGroup) || UNKNOWN_GROUP.equals(secondGroup)) {
            return false;
        }
        if (firstGroup.equals(secondGroup)) {
            return true;
        }
        return (LOOPBACK_GROUP.equals(firstGroup) && secondGroup.startsWith(LAN_PREFIX))
                || (LOOPBACK_GROUP.equals(secondGroup) && firstGroup.startsWith(LAN_PREFIX));
    }

    private String digestHex(String value) {
        byte[] digest = hmac(value.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder(24);
        for (int i = 0; i < 12; i++) {
            hex.append(String.format(Locale.ROOT, "%02x", digest[i]));
        }
        return hex.toString();
    }

    private static int validatePrefix(String property, int value, int max) {
        if (value < 0 || value > max) {
            throw new IllegalArgumentException(property + " must be between 0 and " + max);
        }
        return value;
    }

    private byte[] hmac(byte[] data) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(key, HMAC_ALGORITHM));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 is unavailable", e);
        }
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    static String normalizeIp(String clientIp) {
        if (clientIp == null) {
            return "unknown";
        }
        String ip = clientIp.trim().toLowerCase(Locale.ROOT);
        int comma = ip.indexOf(',');
        if (comma >= 0) {
            ip = ip.substring(0, comma).trim();
        }
        if (ip.startsWith("[")) {
            int close = ip.indexOf(']');
            if (close > 1) {
                ip = ip.substring(1, close);
            }
        }
        int zone = ip.indexOf('%');
        if (zone >= 0) {
            ip = ip.substring(0, zone);
        }
        if (ip.startsWith("::ffff:") && ip.indexOf('.') > 0) {
            ip = ip.substring("::ffff:".length());
        }
        if (ip.isBlank()) {
            return "unknown";
        }
        return ip;
    }

    private static byte[] parseAddress(String ip) {
        if (ip == null || ip.isEmpty() || "unknown".equals(ip)) {
            return null;
        }
        if (ip.indexOf(':') >= 0) {
            byte[] v6 = parseIpv6(ip);
            if (v6 == null) {
                return null;
            }
            if (isIpv4Mapped(v6)) {
                return new byte[] {v6[12], v6[13], v6[14], v6[15]};
            }
            return v6;
        }
        return parseIpv4(ip);
    }

    private static byte[] parseIpv4(String ip) {
        String[] parts = ip.split("\\.", -1);
        if (parts.length != 4) {
            return null;
        }
        byte[] out = new byte[4];
        for (int i = 0; i < 4; i++) {
            String part = parts[i];
            if (part.isEmpty() || part.length() > 3) {
                return null;
            }
            int value = 0;
            for (int j = 0; j < part.length(); j++) {
                char c = part.charAt(j);
                if (c < '0' || c > '9') {
                    return null;
                }
                value = value * 10 + (c - '0');
            }
            if (value > 255) {
                return null;
            }
            out[i] = (byte) value;
        }
        return out;
    }

    private static byte[] parseIpv6(String ip) {
        if (ip.isEmpty()) {
            return null;
        }
        String working = ip;
        int lastColon = working.lastIndexOf(':');
        if (lastColon >= 0 && working.indexOf('.', lastColon) >= 0) {
            byte[] v4 = parseIpv4(working.substring(lastColon + 1));
            if (v4 == null) {
                return null;
            }
            int high = ((v4[0] & 0xff) << 8) | (v4[1] & 0xff);
            int low = ((v4[2] & 0xff) << 8) | (v4[3] & 0xff);
            working = working.substring(0, lastColon + 1)
                    + Integer.toHexString(high) + ":" + Integer.toHexString(low);
        }
        int doubleColon = working.indexOf("::");
        if (doubleColon >= 0 && working.indexOf("::", doubleColon + 1) >= 0) {
            return null;
        }
        String[] head = new String[0];
        String[] tail = new String[0];
        if (doubleColon >= 0) {
            String left = working.substring(0, doubleColon);
            String right = working.substring(doubleColon + 2);
            if (!left.isEmpty()) {
                head = left.split(":", -1);
            }
            if (!right.isEmpty()) {
                tail = right.split(":", -1);
            }
        } else {
            head = working.split(":", -1);
        }
        int groups = head.length + tail.length;
        if (doubleColon < 0 && groups != 8) {
            return null;
        }
        if (doubleColon >= 0 && groups > 7) {
            return null;
        }
        byte[] result = new byte[16];
        int index = 0;
        for (String group : head) {
            int value = parseHexGroup(group);
            if (value < 0) {
                return null;
            }
            result[index++] = (byte) (value >> 8);
            result[index++] = (byte) value;
        }
        for (int i = 0; i < 8 - groups; i++) {
            result[index++] = 0;
            result[index++] = 0;
        }
        for (String group : tail) {
            int value = parseHexGroup(group);
            if (value < 0) {
                return null;
            }
            result[index++] = (byte) (value >> 8);
            result[index++] = (byte) value;
        }
        return index == 16 ? result : null;
    }

    private static int parseHexGroup(String group) {
        if (group == null || group.isEmpty() || group.length() > 4) {
            return -1;
        }
        int value = 0;
        for (int i = 0; i < group.length(); i++) {
            char c = group.charAt(i);
            int digit;
            if (c >= '0' && c <= '9') {
                digit = c - '0';
            } else if (c >= 'a' && c <= 'f') {
                digit = c - 'a' + 10;
            } else {
                return -1;
            }
            value = (value << 4) | digit;
        }
        return value;
    }

    private static boolean isIpv4Mapped(byte[] address) {
        for (int i = 0; i < 10; i++) {
            if (address[i] != 0) {
                return false;
            }
        }
        return address[10] == (byte) 0xff && address[11] == (byte) 0xff;
    }

    private static boolean isLoopback(byte[] address) {
        if (address.length == 4) {
            return (address[0] & 0xff) == 127;
        }
        for (int i = 0; i < 15; i++) {
            if (address[i] != 0) {
                return false;
            }
        }
        return address[15] == 1;
    }

    private static boolean isPrivate(byte[] address) {
        if (address.length == 4) {
            int first = address[0] & 0xff;
            int second = address[1] & 0xff;
            return first == 10
                    || (first == 172 && second >= 16 && second <= 31)
                    || (first == 192 && second == 168)
                    || (first == 169 && second == 254)
                    || (first == 100 && second >= 64 && second <= 127);
        }
        int first = address[0] & 0xff;
        int second = address[1] & 0xff;
        return (first & 0xfe) == 0xfc || (first == 0xfe && (second & 0xc0) == 0x80);
    }

    private static byte[] mask(byte[] address, int prefixLength) {
        byte[] masked = address.clone();
        for (int i = 0; i < masked.length; i++) {
            int bits = prefixLength - i * 8;
            if (bits <= 0) {
                masked[i] = 0;
            } else if (bits < 8) {
                masked[i] = (byte) (masked[i] & (0xff << (8 - bits)));
            }
        }
        return masked;
    }

    private static String formatSubnet(byte[] address, int prefixLength) {
        StringBuilder key = new StringBuilder();
        if (address.length == 4) {
            key.append(address[0] & 0xff).append('.')
                    .append(address[1] & 0xff).append('.')
                    .append(address[2] & 0xff).append('.')
                    .append(address[3] & 0xff);
        } else {
            for (int i = 0; i < 16; i += 2) {
                if (i > 0) {
                    key.append(':');
                }
                key.append(String.format(Locale.ROOT, "%02x%02x", address[i] & 0xff, address[i + 1] & 0xff));
            }
        }
        return key.append('/').append(prefixLength).toString();
    }

    /** Visible for tests. */
    public static byte[] testBytes(byte[] source) {
        return Arrays.copyOf(source, source.length);
    }
}

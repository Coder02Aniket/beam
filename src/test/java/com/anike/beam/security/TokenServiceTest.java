package com.anike.beam.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.anike.beam.config.AppProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class TokenServiceTest {

    private static TokenService service() {
        return service(new AppProperties());
    }

    private static TokenService service(AppProperties properties) {
        properties.getSecurity().setTokenSecret("unit-test-secret");
        return new TokenService(
                properties,
                Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC));
    }

    @Test
    void groupsIpv4BySubnetInsteadOfExactAddress() {
        TokenService tokens = service();

        assertThat(tokens.networkGroup("192.168.1.12"))
                .isEqualTo(tokens.networkGroup("192.168.1.45"));
        assertThat(tokens.networkGroup("10.0.0.5"))
                .isEqualTo(tokens.networkGroup("10.0.0.200"));
        assertThat(tokens.networkGroup("172.16.4.5"))
                .isEqualTo(tokens.networkGroup("172.16.4.99"));

        assertThat(tokens.networkGroup("192.168.1.12"))
                .isNotEqualTo(tokens.networkGroup("192.168.2.12"));
        assertThat(tokens.networkGroup("172.16.4.5"))
                .isNotEqualTo(tokens.networkGroup("172.17.4.5"));
        // IPv4-mapped IPv6 is the same client as the plain IPv4 address.
        assertThat(tokens.networkGroup("::ffff:192.168.1.45"))
                .isEqualTo(tokens.networkGroup("192.168.1.12"));
        // Group IDs never carry the raw address.
        assertThat(tokens.networkGroup("192.168.1.12")).doesNotContain("192.168");
    }

    @Test
    void groupsIpv6By64PrefixAndNormalizesForms() {
        TokenService tokens = service();

        assertThat(tokens.networkGroup("2001:db8:1:2::10"))
                .isEqualTo(tokens.networkGroup("2001:0db8:0001:0002:ffff:eeee:dddd:cccc"));
        assertThat(tokens.networkGroup("2001:db8:1:2::10"))
                .isEqualTo(tokens.networkGroup("[2001:DB8:1:2::20]"));
        assertThat(tokens.networkGroup("2001:db8:1:2::10"))
                .isNotEqualTo(tokens.networkGroup("2001:db8:1:3::10"));
        // Link-local scope suffixes are stripped before grouping.
        assertThat(tokens.networkGroup("fe80::1%eth0"))
                .isEqualTo(tokens.networkGroup("fe80::2"));
    }

    @Test
    void loopbackIsNearbyOnlyToPrivateNetworks() {
        TokenService tokens = service();
        String local = tokens.networkGroup("127.0.0.1");
        String phone = tokens.networkGroup("192.168.1.45");
        String laptop = tokens.networkGroup("192.168.1.20");
        String ula = tokens.networkGroup("fd12:3456:789a:1::20");
        String publicIp = tokens.networkGroup("203.0.113.9");

        assertThat(tokens.networkGroup("127.1.2.3")).isEqualTo(local);
        assertThat(tokens.networkGroup("::1")).isEqualTo(local);
        assertThat(tokens.networkGroup("::ffff:127.0.0.1")).isEqualTo(local);

        assertThat(tokens.sameNetwork(local, phone)).isTrue();
        assertThat(tokens.sameNetwork(phone, local)).isTrue();
        assertThat(tokens.sameNetwork(local, ula)).isTrue();
        assertThat(tokens.sameNetwork(phone, laptop)).isTrue();

        assertThat(tokens.sameNetwork(local, publicIp)).isFalse();
        assertThat(tokens.sameNetwork(phone, tokens.networkGroup("198.51.100.5"))).isFalse();
        assertThat(tokens.sameNetwork("unknown", "unknown")).isFalse();
        assertThat(tokens.sameNetwork(null, phone)).isFalse();
    }

    @Test
    void subnetPrefixLengthsAreConfigurable() {
        AppProperties properties = new AppProperties();
        properties.getNetwork().setIpv4PrefixLength(16);
        TokenService tokens = service(properties);

        assertThat(tokens.networkGroup("10.1.2.3"))
                .isEqualTo(tokens.networkGroup("10.1.99.4"));
        assertThat(tokens.networkGroup("10.1.2.3"))
                .isNotEqualTo(tokens.networkGroup("10.2.2.3"));
    }
}

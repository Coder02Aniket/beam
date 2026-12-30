package com.anike.beam.config;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

@ConfigurationProperties(prefix = "app")
public class AppProperties {

    private final Storage storage = new Storage();
    private final Transfer transfer = new Transfer();
    private final DeviceSettings device = new DeviceSettings();
    private final Security security = new Security();
    private final Webrtc webrtc = new Webrtc();
    private final Network network = new Network();

    public Network getNetwork() {
        return network;
    }

    public Storage getStorage() {
        return storage;
    }

    public Transfer getTransfer() {
        return transfer;
    }

    public DeviceSettings getDevice() {
        return device;
    }

    public Security getSecurity() {
        return security;
    }

    public Webrtc getWebrtc() {
        return webrtc;
    }

    public static class Storage {
        private Path path = Path.of("./data/files");

        public Path getPath() {
            return path;
        }

        public void setPath(Path path) {
            this.path = path;
        }
    }

    public static class Transfer {
        private Duration ttl = Duration.ofHours(24);
        private DataSize maxFileSize = DataSize.ofGigabytes(2);
        private DataSize maxTotalSize = DataSize.ofMegabytes(2050);
        private int maxFiles = 10;
        private int maxTextLength = 200_000;
        private int maxTargets = 32;
        private long cleanupIntervalMs = 300_000;
        private long cleanupInitialDelayMs = 60_000;

        public Duration getTtl() {
            return ttl;
        }

        public void setTtl(Duration ttl) {
            this.ttl = ttl;
        }

        public DataSize getMaxFileSize() {
            return maxFileSize;
        }

        public void setMaxFileSize(DataSize maxFileSize) {
            this.maxFileSize = maxFileSize;
        }

        public DataSize getMaxTotalSize() {
            return maxTotalSize;
        }

        public void setMaxTotalSize(DataSize maxTotalSize) {
            this.maxTotalSize = maxTotalSize;
        }

        public int getMaxFiles() {
            return maxFiles;
        }

        public void setMaxFiles(int maxFiles) {
            this.maxFiles = maxFiles;
        }

        public int getMaxTextLength() {
            return maxTextLength;
        }

        public void setMaxTextLength(int maxTextLength) {
            this.maxTextLength = maxTextLength;
        }

        public int getMaxTargets() {
            return maxTargets;
        }

        public void setMaxTargets(int maxTargets) {
            this.maxTargets = maxTargets;
        }

        public long getCleanupIntervalMs() {
            return cleanupIntervalMs;
        }

        public void setCleanupIntervalMs(long cleanupIntervalMs) {
            this.cleanupIntervalMs = cleanupIntervalMs;
        }

        public long getCleanupInitialDelayMs() {
            return cleanupInitialDelayMs;
        }

        public void setCleanupInitialDelayMs(long cleanupInitialDelayMs) {
            this.cleanupInitialDelayMs = cleanupInitialDelayMs;
        }
    }

    public static class DeviceSettings {
        private Duration offlineRetention = Duration.ofDays(7);
        private long cleanupIntervalMs = 900_000;
        private long cleanupInitialDelayMs = 120_000;

        public Duration getOfflineRetention() {
            return offlineRetention;
        }

        public void setOfflineRetention(Duration offlineRetention) {
            this.offlineRetention = offlineRetention;
        }

        public long getCleanupIntervalMs() {
            return cleanupIntervalMs;
        }

        public void setCleanupIntervalMs(long cleanupIntervalMs) {
            this.cleanupIntervalMs = cleanupIntervalMs;
        }

        public long getCleanupInitialDelayMs() {
            return cleanupInitialDelayMs;
        }

        public void setCleanupInitialDelayMs(long cleanupInitialDelayMs) {
            this.cleanupInitialDelayMs = cleanupInitialDelayMs;
        }
    }

    public static class Security {
        /** Base64 or plain secret. When blank, an ephemeral secret is generated at startup. */
        private String tokenSecret = "";
        private Duration tokenTtl = Duration.ofDays(30);

        public String getTokenSecret() {
            return tokenSecret;
        }

        public void setTokenSecret(String tokenSecret) {
            this.tokenSecret = tokenSecret;
        }

        public Duration getTokenTtl() {
            return tokenTtl;
        }

        public void setTokenTtl(Duration tokenTtl) {
            this.tokenTtl = tokenTtl;
        }
    }

    public static class Network {
        /**
         * Trust X-Forwarded-For / X-Real-IP for network grouping. Only enable
         * behind a reverse proxy that overwrites these headers.
         */
        private boolean trustForwardedHeaders = false;

        /**
         * Subnet prefix used to decide whether two IPv4 clients are on the same
         * network. /24 suits typical home Wi-Fi; widen it for larger LANs.
         */
        private int ipv4PrefixLength = 24;
        private int ipv6PrefixLength = 64;

        public boolean isTrustForwardedHeaders() {
            return trustForwardedHeaders;
        }

        public void setTrustForwardedHeaders(boolean trustForwardedHeaders) {
            this.trustForwardedHeaders = trustForwardedHeaders;
        }

        public int getIpv4PrefixLength() {
            return ipv4PrefixLength;
        }

        public void setIpv4PrefixLength(int ipv4PrefixLength) {
            this.ipv4PrefixLength = ipv4PrefixLength;
        }

        public int getIpv6PrefixLength() {
            return ipv6PrefixLength;
        }

        public void setIpv6PrefixLength(int ipv6PrefixLength) {
            this.ipv6PrefixLength = ipv6PrefixLength;
        }
    }

    public static class Webrtc {
        private long connectTimeoutMs = 3000;
        private int chunkSize = 65536;
        private long maxDirectFileBytes = 1024L * 1024L * 1024L;
        private List<IceServer> iceServers = new ArrayList<>();

        public long getConnectTimeoutMs() {
            return connectTimeoutMs;
        }

        public void setConnectTimeoutMs(long connectTimeoutMs) {
            this.connectTimeoutMs = connectTimeoutMs;
        }

        public int getChunkSize() {
            return chunkSize;
        }

        public void setChunkSize(int chunkSize) {
            this.chunkSize = chunkSize;
        }

        public long getMaxDirectFileBytes() {
            return maxDirectFileBytes;
        }

        public void setMaxDirectFileBytes(long maxDirectFileBytes) {
            this.maxDirectFileBytes = maxDirectFileBytes;
        }

        public List<IceServer> getIceServers() {
            return iceServers;
        }

        public void setIceServers(List<IceServer> iceServers) {
            this.iceServers = iceServers;
        }
    }

    public static class IceServer {
        private List<String> urls = new ArrayList<>();
        private String username;
        private String credential;

        public List<String> getUrls() {
            return urls;
        }

        public void setUrls(List<String> urls) {
            this.urls = urls;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getCredential() {
            return credential;
        }

        public void setCredential(String credential) {
            this.credential = credential;
        }
    }
}

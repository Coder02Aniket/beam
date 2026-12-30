package com.anike.beam.web;

import java.util.List;

/** Client bootstrap for WebRTC direct transfer; never contains any secrets. */
public record IceConfigResponse(
        List<IceServerConfig> iceServers,
        long connectTimeoutMs,
        int chunkSize,
        long maxDirectFileBytes,
        long maxRelayFileBytes,
        long maxTotalFileBytes,
        int maxFilesPerTransfer,
        int maxTextLength,
        int maxTargets) {
}

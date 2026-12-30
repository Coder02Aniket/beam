package com.anike.beam.web;

import com.anike.beam.config.AppProperties;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/config")
public class ConfigController {

    private final AppProperties properties;

    public ConfigController(AppProperties properties) {
        this.properties = properties;
    }

    @GetMapping("/ice")
    public IceConfigResponse iceConfig() {
        AppProperties.Webrtc webrtc = properties.getWebrtc();
        List<IceServerConfig> servers = webrtc.getIceServers().stream()
                .map(server -> new IceServerConfig(server.getUrls(), server.getUsername(), server.getCredential()))
                .toList();
        return new IceConfigResponse(
                servers,
                webrtc.getConnectTimeoutMs(),
                webrtc.getChunkSize(),
                webrtc.getMaxDirectFileBytes(),
                properties.getTransfer().getMaxFileSize().toBytes(),
                properties.getTransfer().getMaxTotalSize().toBytes(),
                properties.getTransfer().getMaxFiles(),
                properties.getTransfer().getMaxTextLength(),
                properties.getTransfer().getMaxTargets());
    }
}

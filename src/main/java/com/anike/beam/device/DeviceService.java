package com.anike.beam.device;

import com.anike.beam.config.AppProperties;
import com.anike.beam.security.TokenService;
import com.anike.beam.web.ApiException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

@Service
public class DeviceService {

    private static final Logger log = LoggerFactory.getLogger(DeviceService.class);

    private static final String[] ADJECTIVES = {
            "Swift", "Amber", "Quiet", "Copper", "Lunar", "Velvet", "Solar", "Mellow",
            "Nimble", "Rustic", "Bright", "Silent", "Brisk", "Golden", "Wandering", "Clever",
            "Cobalt", "Cedar", "Drifting", "Eager", "Frosty", "Gentle", "Hazel", "Indigo"
    };
    private static final String[] NOUNS = {
            "Otter", "Falcon", "Comet", "Wren", "Fox", "Lynx", "Finch", "Badger",
            "Heron", "Puma", "Marmot", "Kestrel", "Moth", "Orca", "Sparrow", "Stag",
            "Tern", "Vole", "Walrus", "Yak", "Gecko", "Ibis", "Jackal", "Koala"
    };

    private final DeviceRegistry registry;
    private final TokenService tokenService;
    private final SimpMessagingTemplate messagingTemplate;
    private final AppProperties properties;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public DeviceService(
            DeviceRegistry registry,
            TokenService tokenService,
            SimpMessagingTemplate messagingTemplate,
            AppProperties properties,
            Clock clock) {
        this.registry = registry;
        this.tokenService = tokenService;
        this.messagingTemplate = messagingTemplate;
        this.properties = properties;
        this.clock = clock;
    }

    public RegisterResponse register(String requestedName, String clientIp) {
        String name;
        if (requestedName == null || requestedName.isBlank()) {
            name = generateUniqueName();
        } else {
            name = cleanAndValidateName(requestedName);
            if (registry.existsByName(name, null)) {
                throw ApiException.conflict("NAME_TAKEN", "That device name is already in use. Try another one.");
            }
        }

        Instant now = clock.instant();
        String id = UUID.randomUUID().toString();
        Device device = new Device(id, name, tokenService.networkGroup(clientIp), now, now);
        registry.add(device);

        TokenService.IssuedToken issued = tokenService.issue(id);
        log.info("Registered device '{}' ({})", name, id);
        broadcastDevicesChanged();
        return new RegisterResponse(toDto(device, device), issued.token(), issued.expiresAt());
    }

    public List<DeviceDto> listDevices(String callerDeviceId) {
        Device caller = registry.get(callerDeviceId)
                .orElseThrow(() -> ApiException.notFound("DEVICE_NOT_FOUND", "This device is no longer registered."));
        List<Device> snapshot = new ArrayList<>(registry.all());
        snapshot.sort(Comparator
                .comparing(Device::isOnline).reversed()
                .thenComparing(device -> !tokenService.sameNetwork(
                        device.getNetworkGroupId(), caller.getNetworkGroupId()))
                .thenComparing(device -> device.getName().toLowerCase(Locale.ROOT)));
        return snapshot.stream().map(device -> toDto(device, caller)).toList();
    }

    public DeviceDto rename(String callerDeviceId, String targetDeviceId, String requestedName) {
        if (!callerDeviceId.equals(targetDeviceId)) {
            throw ApiException.forbidden("You can only rename this device.");
        }
        String name = cleanAndValidateName(requestedName);
        if (registry.existsByName(name, callerDeviceId)) {
            throw ApiException.conflict("NAME_TAKEN", "That device name is already in use. Try another one.");
        }
        if (!registry.rename(callerDeviceId, name)) {
            throw ApiException.notFound("DEVICE_NOT_FOUND", "This device is no longer registered.");
        }
        Device device = registry.get(callerDeviceId).orElseThrow();
        broadcastDevicesChanged();
        return toDto(device, device);
    }

    /** Called when a STOMP session becomes CONNECTED. */
    public void sessionConnected(String deviceId, String sessionId) {
        String owner = deviceId != null ? deviceId : registry.ownerOf(sessionId);
        if (owner == null) {
            return;
        }
        boolean cameOnline = registry.sessionConnected(owner, sessionId);
        if (cameOnline) {
            broadcastDevicesChanged();
        }
    }

    /** Called when a STOMP session disconnects. */
    public void sessionDisconnected(String sessionId) {
        DeviceRegistry.SessionChange change = registry.sessionDisconnected(sessionId);
        if (change != null && change.wentOffline()) {
            broadcastDevicesChanged();
        }
    }

    public int cleanupStaleDevices() {
        Instant cutoff = clock.instant().minus(properties.getDevice().getOfflineRetention());
        List<String> removed = registry.removeStale(cutoff);
        if (!removed.isEmpty()) {
            log.info("Removed {} stale device(s)", removed.size());
            broadcastDevicesChanged();
        }
        return removed.size();
    }

    public void broadcastDevicesChanged() {
        try {
            messagingTemplate.convertAndSend("/topic/devices",
                    Map.of("type", "DEVICES_CHANGED", "at", clock.instant().toString()));
        } catch (RuntimeException e) {
            log.warn("Could not broadcast device list change: {}", e.getMessage());
        }
    }

    private DeviceDto toDto(Device device, Device viewer) {
        boolean self = device.getId().equals(viewer.getId());
        boolean nearby = !self
                && tokenService.sameNetwork(device.getNetworkGroupId(), viewer.getNetworkGroupId());
        return new DeviceDto(device.getId(), device.getName(), device.isOnline(), nearby, self, device.getLastSeen());
    }

    private String generateUniqueName() {
        for (int attempt = 0; attempt < 60; attempt++) {
            String candidate = ADJECTIVES[random.nextInt(ADJECTIVES.length)]
                    + " " + NOUNS[random.nextInt(NOUNS.length)];
            if (!registry.existsByName(candidate, null)) {
                return candidate;
            }
        }
        return "Device " + (100 + random.nextInt(900));
    }

    static String cleanAndValidateName(String raw) {
        if (raw == null) {
            throw ApiException.badRequest("INVALID_NAME", "Give this device a name.");
        }
        String cleaned = raw.replaceAll("\\p{Cntrl}", " ").replaceAll("\\s+", " ").trim();
        if (cleaned.isEmpty()) {
            throw ApiException.badRequest("INVALID_NAME", "Give this device a name.");
        }
        if (cleaned.length() > 32) {
            throw ApiException.badRequest("INVALID_NAME", "Device names can be at most 32 characters.");
        }
        return cleaned;
    }

    public static HttpStatus statusForNewDevice() {
        return HttpStatus.CREATED;
    }
}

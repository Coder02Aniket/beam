package com.anike.beam.device;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * In-memory device presence store. Device records survive reconnects and are
 * only removed after the offline retention window.
 */
@Component
public class DeviceRegistry {

    private final ConcurrentHashMap<String, Device> devices = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> sessionOwners = new ConcurrentHashMap<>();
    private final Clock clock;

    public DeviceRegistry(Clock clock) {
        this.clock = clock;
    }

    public void add(Device device) {
        devices.put(device.getId(), device);
    }

    public Optional<Device> get(String deviceId) {
        return deviceId == null ? Optional.empty() : Optional.ofNullable(devices.get(deviceId));
    }

    public Collection<Device> all() {
        return new ArrayList<>(devices.values());
    }

    public int size() {
        return devices.size();
    }

    public boolean existsByName(String name, String excludeDeviceId) {
        String needle = name.toLowerCase(Locale.ROOT);
        return devices.values().stream().anyMatch(device ->
                !device.getId().equals(excludeDeviceId)
                        && device.getName().toLowerCase(Locale.ROOT).equals(needle));
    }

    public boolean rename(String deviceId, String newName) {
        Device device = devices.get(deviceId);
        if (device == null) {
            return false;
        }
        device.setName(newName);
        return true;
    }

    /** Refreshes lastSeen; returns false when the device no longer exists. */
    public boolean touch(String deviceId) {
        Device device = devices.get(deviceId);
        if (device == null) {
            return false;
        }
        device.setLastSeen(clock.instant());
        return true;
    }

    public void bindSession(String sessionId, String deviceId) {
        if (sessionId != null && deviceId != null) {
            sessionOwners.put(sessionId, deviceId);
        }
    }

    public String ownerOf(String sessionId) {
        return sessionId == null ? null : sessionOwners.get(sessionId);
    }

    /**
     * Associates a STOMP session with its device.
     *
     * @return true when the device transitioned from offline to online
     */
    public boolean sessionConnected(String deviceId, String sessionId) {
        if (deviceId == null || sessionId == null) {
            return false;
        }
        sessionOwners.put(sessionId, deviceId);
        Device device = devices.get(deviceId);
        if (device == null) {
            return false;
        }
        Instant now = clock.instant();
        synchronized (device) {
            boolean wasOnline = device.isOnline();
            device.addSession(sessionId);
            device.setLastSeen(now);
            return !wasOnline && device.isOnline();
        }
    }

    /**
     * Removes a STOMP session.
     *
     * @return null when the session was unknown, otherwise the change details
     */
    public SessionChange sessionDisconnected(String sessionId) {
        if (sessionId == null) {
            return null;
        }
        String deviceId = sessionOwners.remove(sessionId);
        if (deviceId == null) {
            return null;
        }
        Device device = devices.get(deviceId);
        if (device == null) {
            return new SessionChange(deviceId, false);
        }
        Instant now = clock.instant();
        synchronized (device) {
            boolean wasOnline = device.isOnline();
            device.removeSession(sessionId);
            device.setLastSeen(now);
            return new SessionChange(deviceId, wasOnline && !device.isOnline());
        }
    }

    /** Removes offline devices that have not been seen since the cutoff. */
    public List<String> removeStale(Instant cutoff) {
        List<String> removed = new ArrayList<>();
        for (Device device : devices.values()) {
            synchronized (device) {
                if (!device.isOnline() && device.getLastSeen().isBefore(cutoff)) {
                    if (devices.remove(device.getId(), device)) {
                        removed.add(device.getId());
                    }
                }
            }
        }
        return removed;
    }

    public record SessionChange(String deviceId, boolean wentOffline) {
    }

    // Kept for tests that need a deterministic, readable identifier.
    static String newDeviceId() {
        return UUID.randomUUID().toString();
    }
}

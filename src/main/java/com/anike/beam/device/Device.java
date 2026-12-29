package com.anike.beam.device;

import java.time.Instant;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A registered device. Devices are kept in memory for this MVP; a device may
 * have more than one live WebSocket session (for example two tabs).
 */
public class Device {

    private final String id;
    private volatile String name;
    private final String networkGroupId;
    private final Instant createdAt;
    private volatile Instant lastSeen;
    private final Set<String> sessions = ConcurrentHashMap.newKeySet();

    public Device(String id, String name, String networkGroupId, Instant createdAt, Instant lastSeen) {
        this.id = id;
        this.name = name;
        this.networkGroupId = networkGroupId;
        this.createdAt = createdAt;
        this.lastSeen = lastSeen;
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getNetworkGroupId() {
        return networkGroupId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getLastSeen() {
        return lastSeen;
    }

    public void setLastSeen(Instant lastSeen) {
        this.lastSeen = lastSeen;
    }

    public boolean isOnline() {
        return !sessions.isEmpty();
    }

    void addSession(String sessionId) {
        sessions.add(sessionId);
    }

    void removeSession(String sessionId) {
        sessions.remove(sessionId);
    }

    int sessionCount() {
        return sessions.size();
    }
}

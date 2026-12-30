# Beam — Complete Architecture Guide

This document explains every layer of Beam in detail: backend, realtime messaging, WebRTC direct transfers, relay storage, security and privacy, frontend PWA, containerization, CI/CD, and Azure cloud deployment.

---

## 1. High-Level Overview

Beam is a **single-instance, stateful, self-hosted device sharing application**. Any browser that opens Beam registers as a device on a shared board and can dispatch notes or files to one or many other devices at once.

- **Nearby devices** (same network subnet) attempt a **direct peer-to-peer WebRTC DataChannel** transfer first. Payload bytes never touch the server.
- **Remote, offline, oversized (> 1 GB), or failed-direct targets** go through the **HTTP relay**, which stores metadata in H2 and streams file bytes to local disk until expiry.
- **No external infrastructure** (no Redis, Kafka, TURN server, or external database) is required. Presence, STOMP subscriptions, and WebRTC signaling live in JVM memory; relay metadata and files live on local disk.

### Runtime Topology

```mermaid
flowchart TB
    subgraph Clients["User Devices (Browsers / Installed PWAs)"]
        A["Sender Browser\n(React 19 PWA)"]
        B["Nearby Recipient Browser\n(Same Subnet)"]
        C["Remote / Offline Recipient"]
    end

    subgraph Azure["Azure VM (Ubuntu 24.04 · East Asia)"]
        NGX["Nginx Reverse Proxy\nHTTPS :443 / HTTP :80\nTLS via Certbot\nNo upload/download buffering"]
        subgraph Container["Docker Container (beam · UID 10001 · 127.0.0.1:8080)"]
            SB["Spring Boot 3.5 (Java 21)\n• Static PWA assets\n• REST API (/api/**)\n• STOMP over WebSocket (/ws)\n• In-memory DeviceRegistry\n• Scheduled CleanupJobs"]
        end
        subgraph Disk["Persistent Host Storage (/var/lib/beam → /app/data)"]
            H2[("H2 File DB\nbeamdb.mv.db")]
            FS[("Local Relay Files\nfiles/<uuid>")]
        end
        IMDS["Azure IMDS\n169.254.169.254\n(System-Assigned Identity)"]
    end

    ACR["Azure Container Registry\naniketapps.azurecr.io\n(AcrPull RBAC)"]
    STUN["Public STUN Servers\nstun.l.google.com:19302"]

    A <-->|"HTTPS REST + WSS STOMP"| NGX
    B <-->|"HTTPS REST + WSS STOMP"| NGX
    C <-->|"HTTPS REST + WSS STOMP"| NGX
    NGX <-->|"HTTP/1.1 + WS Upgrade\n127.0.0.1:8080"| SB
    SB --> H2
    SB --> FS
    A <-.->|"WebRTC DataChannel\n(direct bytes, bypasses server)"| B
    A -.->|"ICE NAT discovery"| STUN
    B -.->|"ICE NAT discovery"| STUN
    IMDS -.->|"AAD → ACR token exchange"| ACR
    ACR -.->|"docker pull on service start"| Container
```

### Why Single-Instance Stateful?

| Concern | Implementation | Consequence |
| --- | --- | --- |
| Device registry & presence | `ConcurrentHashMap` in JVM memory | Zero DB round-trips for presence; cannot horizontally scale across replicas |
| Real-time pub/sub | Spring `SimpleBroker` (in-memory) | No external broker; all WebSocket clients must hit the same JVM |
| WebRTC signaling | Direct in-memory forwarding via `SimpMessagingTemplate` | Lowest latency; requires both peers on the same instance |
| Relay metadata | Embedded H2 file database (`./data/beamdb`) | Single-writer file lock; PostgreSQL is supported as an env-var swap |
| Relay files | Local filesystem (`./data/files/<uuid>`) | Direct OS-level streaming without object-storage latency or egress fees |

---

## 2. Backend Architecture (Java 21 + Spring Boot 3.5.16)

### 2.1 Application Entrypoint & Shared Beans

- **`BeamApplication`** (`src/main/java/com/anike/beam/BeamApplication.java`)
  - Enables Spring Boot auto-configuration, `@EnableScheduling` (for background cleanup jobs), and `@EnableConfigurationProperties(AppProperties.class)`.
- **`AppConfig`** (`src/main/java/com/anike/beam/config/AppConfig.java`)
  - Provides a single UTC `Clock` bean (`Clock.systemUTC()`) injected everywhere so timestamps, token expiry, transfer TTLs, and tests are deterministic.
  - Provides `webSocketHeartbeatScheduler`: a 1-thread daemon `ThreadPoolTaskScheduler` (`beam-ws-heartbeat-`) dedicated to STOMP heartbeat frames.
- **`AppProperties`** (`src/main/java/com/anike/beam/config/AppProperties.java`)
  - Strongly typed `@ConfigurationProperties(prefix = "app")` covering six groups: `storage`, `transfer`, `device`, `security`, `webrtc`, and `network`.

### 2.2 Package Structure (Feature-Oriented)

```text
com.anike.beam
├── config/      SecurityFilterChain, WebSocket/STOMP config, Origin check, AppProperties, AppConfig
├── security/    HMAC TokenService, Subnet/IP grouping, DeviceAuthenticationFilter, ClientIpResolver, AuthDevice, StompPrincipal
├── device/      Device model, in-memory DeviceRegistry, DeviceService, DeviceController, WebSocketPresenceListener
├── transfer/    JPA Transfer & TransferRecipient entities, repositories, TransferService, TransferController, InboxController, TransferNotifier
├── signaling/   SignalController, SignalService, SignalMessage, ForwardedSignal
├── storage/     FileStorage interface, LocalFileStorage (UUID keys + traversal guards)
├── jobs/        CleanupJobs (@Scheduled expiry & stale device eviction)
└── web/         ConfigController (/api/config/ice), ManifestController, GlobalExceptionHandler, ApiError, ApiException
```

---

### 2.3 Authentication & Token Architecture

Beam intentionally has **no user accounts, passwords, cookies, or HTTP sessions**. Every browser tab/device gets a signed device token on registration.

#### Token Format & Cryptography (`TokenService`)

1. **Signing key derivation**:
   - If `APP_TOKEN_SECRET` (`app.security.token-secret`) is configured, the 32-byte HMAC key is `SHA-256(UTF-8(secret))`.
   - If blank, a 32-byte `SecureRandom` key is generated at startup and a warning is logged (restarts invalidate existing tokens).
2. **Token structure**:
   ```text
   <deviceId>.<expiresEpochSeconds>.<base64urlNoPad(HMAC-SHA256(key, "token:" + deviceId + "." + expiresEpochSeconds))>
   ```
   - Default TTL: **30 days** (`app.security.token-ttl`).
   - Domain separation prefix `"token:"` separates token MACs from network-group MACs (`"network:"`).
3. **Verification**:
   - Splits into exactly 3 parts, checks expiry (`expiresEpoch > now`), recomputes the expected HMAC, Base64-URL decodes both signatures, and compares them in constant time via `MessageDigest.isEqual(...)`.
   - **Important dual check**: a valid cryptographic signature alone is not enough — the `deviceId` must **still exist in `DeviceRegistry`**. After a server restart (empty in-memory registry) or 7-day offline eviction, requests return `401` and the frontend automatically clears its stored session and re-registers.

#### Two Authentication Surfaces

1. **REST API (`DeviceAuthenticationFilter`)**:
   - Runs as a `OncePerRequestFilter` before Spring's `UsernamePasswordAuthenticationFilter`.
   - Adds `Cache-Control: no-store` to every `/api/*` response.
   - Reads `Authorization: Bearer <token>` (case-insensitive prefix).
   - Verifies the token, fetches the `Device` from `DeviceRegistry`, calls `registry.touch(deviceId)` to refresh `lastSeen`, and sets an `AuthDevice(deviceId, name)` principal with `ROLE_DEVICE` in `SecurityContextHolder`.
   - Only `POST /api/devices/register` is unauthenticated under `/api/**`; all other `/api/**` routes require authentication.
2. **STOMP WebSocket (`WebSocketConfig`)**:
   - Intercepts inbound `StompCommand.CONNECT` frames via a `ChannelInterceptor`.
   - Reads the token from native header `Authorization` (stripping optional `Bearer `) or fallback header `token`.
   - Verifies token + `DeviceRegistry` presence; throws `MessagingException` on failure (rejecting the STOMP connection).
   - Attaches `StompPrincipal(deviceId)` to the STOMP session and calls `registry.bindSession(sessionId, deviceId)`.

---

### 2.4 Privacy-Preserving "Nearby" Network Grouping

Beam needs to know whether two devices share a local network (to attempt WebRTC direct transfer) **without ever storing, returning, or logging raw IP addresses**.

#### Step-by-Step Resolution (`ClientIpResolver` → `TokenService.networkGroup`)

1. **IP extraction (`ClientIpResolver`)**:
   - By default (`app.network.trust-forwarded-headers=false`), only `HttpServletRequest.getRemoteAddr()` is used so clients cannot spoof `X-Forwarded-For`.
   - Behind a trusted reverse proxy (Nginx in production sets `proxy_set_header X-Forwarded-For $remote_addr` and `APP_TRUST_FORWARDED_HEADERS=true`), the first valid non-control entry of `X-Forwarded-For` (or fallback `X-Real-IP`) is read.
2. **IP normalization (`TokenService.normalizeIp`)**:
   - Trims, lowercases, takes first comma-separated entry, strips IPv6 brackets `[...]`, strips IPv6 zone IDs `%eth0`, and unwraps IPv4-mapped IPv6 (`::ffff:192.168.1.5` → `192.168.1.5`).
3. **Binary parsing & subnet masking**:
   - Parses IPv4 (4 bytes) or full/compressed IPv6 (16 bytes) without DNS lookups.
   - Masks to configured prefix length: **IPv4 `/24`** (default) or **IPv6 `/64`** (default). Two devices at `192.168.1.12` and `192.168.1.45` both mask to `192.168.1.0/24`.
4. **Classification & keyed hashing**:
   - **Loopback** (`127.0.0.0/8` or `::1`) → `"local"`.
   - **Private / LAN** (`10/8`, `172.16/12`, `192.168/16`, `169.254/16`, CGNAT `100.64/10`, IPv6 ULA `fc00::/7`, link-local `fe80::/10`) → `"lan:" + first 24 hex chars of HMAC-SHA256(key, "network:" + subnet)`.
   - **Public / WAN** (everything else) → `"wan:" + first 24 hex chars of HMAC-SHA256(key, "network:" + subnet)`.
   - **Unparseable** → `"unknown"`.
5. **Matching rule (`TokenService.sameNetwork`)**:
   - Returns `false` if either group is `null` or `"unknown"`.
   - Returns `true` if `firstGroup.equals(secondGroup)`.
   - Returns `true` if one is `"local"` and the other starts with `"lan:"` — so a browser running on the server host (`localhost`) is treated as nearby to devices on the host's private Wi-Fi, **never** to devices on public WAN IPs.
6. The raw IP string is never placed on `Device`, never serialized into any DTO, and never written to the database or logs.

---

### 2.5 Device Registry, Naming & Live Presence

#### In-Memory Data Structures (`DeviceRegistry` & `Device`)

- `devices`: `ConcurrentHashMap<String, Device>`
- `sessionOwners`: `ConcurrentHashMap<String, String>` (`stompSessionId → deviceId`)
- Each `Device` holds:
  - `id` (UUID), `name` (`volatile`), `networkGroupId` (opaque string), `createdAt`, `lastSeen` (`volatile`), and `sessions` (`ConcurrentHashMap.newKeySet()`).
  - `isOnline()` is simply `!sessions.isEmpty()` — so opening two tabs with the same device session keeps the device online until the **last** tab disconnects.

#### Name Generation & Validation (`DeviceService`)

- Random names combine 24 adjectives × 24 nouns = **576 combinations** (e.g., `Quiet Orca`, `Copper Fox`, `Frosty Tern`), retrying up to 60 times for case-insensitive uniqueness before falling back to `Device <100-999>`.
- Custom/renamed names strip control characters, collapse whitespace, enforce `1..32` chars, and enforce case-insensitive uniqueness across registered devices.
- Only the owning device can rename itself (`PATCH /api/devices/{id}` checks `callerDeviceId.equals(targetDeviceId)`).

#### Presence Transitions (`WebSocketPresenceListener` + `DeviceService`)

- `SessionConnectedEvent`: adds `sessionId` to the device's session set under `synchronized (device)`. Only if the device transitioned `offline → online` does it broadcast `{ type: "DEVICES_CHANGED", at: ... }` to `/topic/devices`.
- `SessionDisconnectEvent`: removes `sessionId` from `sessionOwners` and `device.sessions`. Only if the device transitioned `online → offline` does it broadcast `DEVICES_CHANGED`.
- Why broadcast a lightweight invalidation event instead of the full device list? Because the `nearby` and `self` booleans are **viewer-specific**. Each client responds to `DEVICES_CHANGED` by fetching `GET /api/devices`, which returns a viewer-tailored list sorted: **online first → nearby first → alphabetical**.

---

### 2.6 Relay Transfers, Persistence & Local Storage

#### Database Schema (JPA / H2 File DB or Optional PostgreSQL)

Hibernate manages schema updates (`ddl-auto: update`, `open-in-view: false`, UTC JDBC timezone).

**Table `transfers`** (`Transfer.java`):

| Column | Type / Length | Notes |
| --- | --- | --- |
| `id` (PK) | `VARCHAR(64)` | Server-generated UUID |
| `sender_device_id` | `VARCHAR(64)` | Indexed (`idx_transfers_sender`) |
| `type` | `VARCHAR(16)` | `TEXT` or `FILE` |
| `text_content` | `VARCHAR(200000)` | Null for files; max 200,000 chars |
| `file_name` | `VARCHAR(255)` | Legacy mirror of the first file's sanitized name (max 180 chars) |
| `storage_key` | `VARCHAR(80)` | Legacy mirror of the first file's UUID key, kept so pre-multi-file rows stay downloadable |
| `size_bytes` | `BIGINT` | First file's byte length |
| `content_type` | `VARCHAR(255)` | First file's validated MIME type (`application/octet-stream` fallback) |
| `created_at` | `TIMESTAMP` | UTC instant |
| `expires_at` | `TIMESTAMP` | `created_at + app.transfer.ttl` (24h default); indexed (`idx_transfers_expires_at`) |

**Table `transfer_files`** (`TransferFile.java`, one row per attached file, ordered by `position`):

| Column | Type / Length | Notes |
| --- | --- | --- |
| `id` (PK) | `VARCHAR(64)` | Server-generated UUID; used as `fileId` in download URLs |
| `transfer_id` | `VARCHAR(64)` | Indexed (`idx_transfer_files_transfer`) |
| `position` | `INT` | Zero-based order within the transfer |
| `file_name` | `VARCHAR(255)` | Sanitized original filename |
| `storage_key` | `VARCHAR(80)` | Distinct UUID filename on disk for this file |
| `size_bytes` | `BIGINT` | File byte length |
| `content_type` | `VARCHAR(255)` | Validated MIME type |

**Table `transfer_downloads`** (`TransferDownload.java`, composite PK `(transfer_id, device_id, file_id)`):

| Column | Type / Length | Notes |
| --- | --- | --- |
| `transfer_id` (PK) | `VARCHAR(64)` | Indexed (`idx_transfer_downloads_transfer`) |
| `device_id` (PK) | `VARCHAR(64)` | Indexed (`idx_transfer_downloads_device`) |
| `file_id` (PK) | `VARCHAR(64)` | Matches `transfer_files.id`, or `legacy` for pre-multi-file transfers |
| `downloaded_at` | `TIMESTAMP` | When the recipient fetched that file |

A recipient's `transfer_recipients` row flips to `DOWNLOADED` only once `transfer_downloads` covers every file of the transfer. Legacy single-file rows that have no `transfer_files` children are exposed as one synthetic file with id `legacy`, so old inbox items and old `/download` clients keep working without a data migration.

**Table `transfer_recipients`** (`TransferRecipient.java`, composite PK `(transfer_id, device_id)`):

| Column | Type / Length | Notes |
| --- | --- | --- |
| `transfer_id` (PK) | `VARCHAR(64)` | Indexed (`idx_recipients_transfer`) |
| `device_id` (PK) | `VARCHAR(64)` | Indexed (`idx_recipients_device`) |
| `transport` | `VARCHAR(16)` | `RELAY` (direct transfers are never persisted) |
| `status` | `VARCHAR(16)` | `PENDING`, `NOTIFIED`, `DOWNLOADED`, `FAILED`, `EXPIRED` |
| `updated_at` | `TIMESTAMP` | Last state transition timestamp |

#### Relay File Lifecycle & Safety (`TransferService` + `LocalFileStorage` + `TransferController`)

1. **Upload streaming (never buffered in heap)**:
   - Spring multipart config sets `file-size-threshold: 1MB`, `max-file-size: 2GB`, `max-request-size: 2050MB`, and Tomcat `max-swallow-size: -1` (so oversized uploads return clean JSON `413` instead of a connection reset).
   - `TransferController.create()` accepts one or more `files` multipart parts (plus the legacy singular `file` part, and both may be combined) and passes them to `TransferService.create()`.
   - `TransferService.create()` validates recipients (non-empty, not self, registered in `DeviceRegistry`, max 32 targets), then for file transfers: at least one file (`FILE_REQUIRED`), at most `maxFiles` files (`TOO_MANY_FILES`, default 10), each at most `maxFileSize` (`FILE_TOO_LARGE`, 2 GB), and combined size at most `maxTotalSize` (`TRANSFER_TOO_LARGE`, 2050 MB). All files are validated before anything is written to disk.
   - `sanitizeFileName()` strips directory prefixes (`/` and `\`), strips control chars, rejects `.` and `..`, and truncates to 180 chars while preserving extensions up to 16 chars. It is applied to every file.
   - `safeContentType()` only permits top-level types `application`, `text`, `image`, `audio`, `video`, `font`, `multipart` (≤ 255 chars), defaulting to `application/octet-stream`.
   - `LocalFileStorage.store(InputStream)` generates a fresh UUID key per file, validates it against a strict UUID regex + `candidate.getParent().equals(root)` path-traversal check, and streams directly to disk via `Files.copy`. Partial writes are deleted on `IOException`.
   - If storing any file fails, files already written for that request are deleted. Metadata (`transfers` first-file mirror + one `transfer_files` row per file) and recipient rows are saved inside a programmatic `TransactionTemplate`. If DB persistence fails, every stored file is deleted immediately.
2. **Initial status & push notification**:
   - Online recipients start in `NOTIFIED` and receive a push on `/user/{deviceId}/queue/incoming`.
   - Offline recipients start in `PENDING`.
   - `TransferNotifier` logs and swallows STOMP push errors so a missed push never rolls back a saved transfer; `GET /api/inbox` is always the source of truth.
3. **Inbox collection (`GET /api/inbox`)**:
   - Returns all non-expired items for the caller, newest first.
   - Any `PENDING` row automatically transitions to `NOTIFIED` inside a transaction and emits a `TransferStatusEvent` to the sender on `/user/{senderId}/queue/status`.
4. **Download & acknowledgement**:
   - **Files (`GET /api/transfers/{id}/files/{fileId}/download`)**: verifies caller is sender or listed recipient (`403` otherwise), verifies not expired (`410 Gone`), verifies the file belongs to that transfer (`404 FILE_NOT_FOUND`), verifies it exists on disk (`410 FILE_UNAVAILABLE`), records a `transfer_downloads` receipt for the recipient, and only flips the recipient row to `DOWNLOADED` (notifying the sender) when every file of the transfer now has a receipt. Sender downloads never change recipient state.
   - **Legacy alias (`GET /api/transfers/{id}/download`)**: kept for single-file clients; streams the first file of the transfer under the same receipt rules. Both endpoints return `X-Beam-Delivered: true|false` so the client knows whether that download completed the set.
   - Response headers: `Content-Disposition: attachment; filename*=UTF-8''...`, `X-Content-Type-Options: nosniff`, `Cache-Control: no-store`, exact `Content-Length`. The body is streamed with `StreamingResponseBody` (`in.transferTo(outputStream)`).
   - **Security nuance**: `SecurityConfig` permits `DispatcherType.ASYNC` and `DispatcherType.ERROR` because `StreamingResponseBody` runs asynchronously on a Servlet async dispatch after the initial request was already authenticated; re-running auth on the async dispatch would fail after the response is committed.
   - **Notes (`POST /api/transfers/{id}/ack`)**: recipient-only endpoint called when the user copies a relay note; transitions row to `DOWNLOADED` and pushes status to the sender.
   - **DTOs**: `TransferDto` and `InboxItemDto` expose `files: [{ id, fileName, sizeBytes, contentType }]`. The legacy flattened `fileName`, `sizeBytes`, and `contentType` fields are still populated from the first file for older clients.
5. **Direct-to-relay fallback without double upload (`POST /api/transfers/{id}/recipients`)**:
   - `synchronized TransferService.addRecipients()` checks sender ownership, expiry, and `maxTargets` (32 total), deduplicates already-listed recipients (idempotent), appends new `TransferRecipient` rows, and notifies newly added online recipients.
   - This lets a mixed send upload a 2 GB file **once** for remote targets, and if a nearby WebRTC attempt fails 3 seconds later, simply attach that nearby device to the existing relay transfer.

---

### 2.7 WebRTC Signaling Relay (`SignalController` + `SignalService`)

The server acts strictly as a **gated signaling router** for WebRTC negotiation:

- Client sends STOMP message to `/app/signal/{targetDeviceId}` with `{ type, transferId, payload }`.
- `SignalService.forward()` enforces:
  - `type ∈ { "offer", "answer", "ice", "cancel" }`
  - `transferId` non-empty, `≤ 80` chars
  - `payload` non-null JSON, serialized length `≤ 48,000` chars
  - Sender exists, target exists, target ≠ sender (`PEER_UNAVAILABLE`)
  - Target is currently online (`PEER_OFFLINE`)
  - `tokenService.sameNetwork(sender, target)` is `true` (`NOT_NEARBY`)
- On validation/policy failure (except for `cancel`), the server sends a synthetic `ForwardedSignal(type="error", transferId, { code, message }, fromDeviceId="server", fromName="Beam")` back to the sender's `/user/queue/signal`, triggering an immediate fallback to the relay rather than waiting 3 seconds for the WebRTC connect timeout.
- On success, forwards `ForwardedSignal(type, transferId, payload, sender.id, sender.name)` to `/user/{targetId}/queue/signal`.

---

### 2.8 Scheduled Housekeeping (`CleanupJobs`)

| Job | Schedule (Default) | Initial Delay | Action |
| --- | --- | --- | --- |
| `cleanExpiredTransfers()` | Every 5 min (`300000 ms`) | 60 s | Queries `transfers.expires_at <= now`, deletes download receipts, file rows, recipient rows and the transfer row per transaction, deletes every associated disk file, and pushes `EXPIRED` status to each recipient and the sender |
| `cleanStaleDevices()` | Every 15 min (`900000 ms`) | 120 s | Removes offline devices whose `lastSeen < now - 7d` (`offlineRetention`), broadcasts `DEVICES_CHANGED` if any removed |

---

### 2.9 Security Hardening & Error Model

- **`SecurityConfig`**:
  - Stateless (`SessionCreationPolicy.STATELESS`), CSRF disabled (Bearer token auth, no cookies), CORS disabled (same-origin app only), HTTP Basic / Form Login / Logout / RequestCache disabled.
  - **Strict CSP (`APP_CSP`)**:
    - `default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data: blob:; font-src 'self'; connect-src 'self' ws: wss:; media-src 'self' blob:; worker-src 'self'; manifest-src 'self'; object-src 'none'; base-uri 'self'; form-action 'self'; frame-ancestors 'none'`
    - Zero `'unsafe-inline'` scripts or styles — all UI styling uses external CSS classes and native `<progress>` elements.
  - Additional headers: `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer`, `Permissions-Policy: camera=(), microphone=(), geolocation=(), payment=()`, `Cross-Origin-Opener-Policy: same-origin`.
- **`OriginCheckHandshakeInterceptor`**:
  - Inspects `Origin` header on WebSocket HTTP upgrade to `/ws`.
  - Allows same-host browser origins (`normalizeHost(origin) == normalizeHost(Host)`) and loopback dev origins (`localhost`, `127.0.0.1`, `::1`).
  - Allows non-browser clients with no `Origin` header (they still must authenticate on STOMP `CONNECT`).
  - Rejects cross-origin browser upgrades with `403 Forbidden`.
- **`GlobalExceptionHandler`**:
  - Normalizes all expected and unexpected errors to `{ "code": "...", "message": "...", "fieldErrors"?: { ... } }`.
  - Spring's default whitelabel error page, stack traces, and exception messages are disabled in `application.yml`.
- **`ManifestController`**:
  - Explicitly serves `/manifest.webmanifest` as `application/manifest+json;charset=UTF-8` with `Cache-Control: no-cache` because Tomcat does not consistently map `.webmanifest` across all OSes.

---

## 3. Frontend Architecture (React 19 + TypeScript + Vite 7 PWA)

### 3.1 Build & Serving Model

- Vite (`frontend/vite.config.ts`) builds directly into `../src/main/resources/static` (`emptyOutDir: true`).
- Spring Boot serves the compiled SPA, fonts, icons, `sw.js`, and `manifest.webmanifest` from `classpath:/static` on port `8080` with `Cache-Control: no-cache, must-revalidate` and gzip compression enabled.
- During local development, `bun run dev` runs Vite on `:5173` and proxies `/api` (`http://localhost:8080`) and `/ws` (`ws://localhost:8080`, `ws: true`).

### 3.2 Module Responsibilities

```text
frontend/src/
├── main.tsx                 Mounts React app & registers /sw.js
├── App.tsx                  Top-level 4-panel layout, device selection, rename form, Web Share Target parsing
├── model.ts                 Client UI state types (InboxEntry, OutboxEntry, OutboxTarget, Notice, DeliveryState)
├── session.ts               localStorage ('beam.session.v1') load/save/clear + client-side expiry check
├── styles.css               Hand-written warm paper/ink switchboard CSS (light + dark mode, no inline styles)
├── app/
│   └── useBeam.ts           Central state & workflow orchestrator (boot, auth recovery, polling, dispatch, fallback)
├── api/
│   ├── types.ts             TypeScript mirrors of backend DTOs
│   └── client.ts            BeamApi (fetch + XHR upload progress + File System Access streaming download)
├── realtime/
│   └── RealtimeClient.ts    @stomp/stompjs wrapper (/ws, heartbeats, auto-reconnect, topic/queue bindings)
├── webrtc/
│   ├── protocol.ts          DataChannel JSON control frame encoding/parsing + byte chunk range generator
│   └── PeerManager.ts       1 RTCPeerConnection per direct transfer, backpressure, timeouts, Blob assembly
├── lib/
│   ├── delivery.ts          Target partitioning (direct vs relay), status mapping, outbox phase summaries
│   ├── clipboard.ts         Clipboard copy helper
│   ├── format.ts            Human byte sizes & relative timestamps
│   └── id.ts                Client UUID generation
└── components/
    ├── DeviceBoard.tsx      Panel 01: live board with Nearby / Remote / Offline badges & multi-select
    ├── DispatchPanel.tsx    Panel 02: Note / Files mode toggle, multi-file drag-and-drop & accumulated file queue, Ctrl+Enter send
    ├── Outbox.tsx           Panel 03: in-memory sent ledger (last 24 dispatches) with batch summary and per-target badges/progress
    ├── Inbox.tsx            Panel 04: received tray (merged relay + in-tab direct items) with per-file and download-all actions
    ├── ConnectionLamp.tsx   Live / Connecting / Offline indicator
    ├── NoticeBar.tsx        5-second auto-dismissing toast bar
    ├── PanelHeading.tsx     Numbered panel header
    └── icons.tsx            Inline SVG icons
```

### 3.3 Session Bootstrap & Self-Healing (`useBeam.ts`)

1. Loads `localStorage['beam.session.v1']` (discarding it if expired locally). If absent, calls `POST /api/devices/register` and saves `{ deviceId, token, name, expiresAt }`.
2. Fetches `GET /api/devices`, `GET /api/inbox`, and `GET /api/config/ice` in parallel.
3. If any call fails with `401` / `UNAUTHENTICATED` / `DEVICE_UNKNOWN` (e.g., server restarted and wiped in-memory `DeviceRegistry`), automatically clears storage, registers a fresh device, and retries the parallel fetch seamlessly.
4. Constructs `PeerManager` (configured with server-supplied `iceServers`, `chunkSize`, `connectTimeoutMs`, `maxDirectFileBytes`) and starts `RealtimeClient`.
5. **Reconciliation safeguards** so UI never drifts even if a WebSocket event is missed:
   - Refreshes `/api/devices` and `/api/inbox` immediately when STOMP enters `online`, plus a delayed 900 ms device refresh (because the server's `SessionConnectedEvent` fires right after the `CONNECT` frame).
   - Polls `/api/devices` every **20 seconds** and `/api/inbox` every **60 seconds**.
   - Refreshes both immediately on browser `visibilitychange` when returning to the tab.

### 3.4 Mixed Multi-Target Dispatch & Single-Upload Fallback (`useBeam.ts` + `delivery.ts`)

When the user hits **Send**:

Before partitioning, the composer and `dispatch()` validate file batches against server-advertised limits: at least one file, at most `maxFilesPerTransfer` (10), each file at most `maxRelayFileBytes` (2 GB), and combined size at most `maxTotalFileBytes` (2050 MB). The composer accumulates files across multiple picks and drops (deduplicated by name + size + last-modified), shows per-file chips with individual remove buttons, and computes the batch total live.

1. **`partitionTargets()`** splits selected targets into two buckets:
   - **`direct`**: `RTCPeerConnection` & `RTCDataChannel` exist in browser, target is `online`, target is `nearby`, not `self`, and (for files) the combined batch size is `<= maxDirectFileBytes` (1 GB).
   - **`relay`**: everyone else (remote, offline, browser lacks WebRTC, or batch larger than 1 GB and up to 2 GB per file / 2050 MB total).
2. **Concurrent execution**:
   - If `relay` is non-empty, `uploadToRelay(relayIds)` starts immediately (`POST /api/transfers` via `fetch` for text or `XMLHttpRequest` for a single multipart request carrying every file under repeated `files` parts, reporting combined upload progress).
   - Simultaneously, `Promise.all(direct.map(attemptDirect))` starts an independent WebRTC peer connection to each nearby target, sending the entire batch on each channel.
3. **Zero-duplicate-upload fallback**:
   - Collects `failedDirect` (any nearby target whose `PeerManager.send()` resolved `false`).
   - **Case A — a relay transfer already succeeded** (`relayDto != null`): calls `POST /api/transfers/{relayDto.id}/recipients` with `failedIds`. The server attaches those devices to the already-uploaded batch (all files included) without uploading a second time.
   - **Case B — no relay transfer exists yet (direct-only send) or the initial relay upload failed**: performs one relay upload (`POST /api/transfers`) for every target that did not succeed directly, carrying the entire file batch.
4. Outbox tracks up to 24 dispatches in browser memory, showing either the single filename or an "N files" summary with total size and the joined filenames. Delivery states update live as `onprogress`, WebRTC completion, and STOMP `/user/queue/status` events arrive.

### 3.5 WebRTC DataChannel Wire Protocol (`PeerManager.ts` + `protocol.ts`)

- **Isolation**: one fresh `RTCPeerConnection` per `(transferId, targetDeviceId)`. No long-lived idle peer connections to manage or reconnect.
- **Channel config**: `pc.createDataChannel('beam', { ordered: true })`, `binaryType = 'arraybuffer'`.
- **ICE buffering**: incoming `ice` candidates received before `setRemoteDescription` completes are queued in `pendingCandidates` and flushed immediately after `setRemoteDescription`.
- **Frame types**:
  - **JSON string control frames**:
    1. `meta`: `{ kind: "meta", transferId, senderName, type: "TEXT"|"FILE", createdAt, text?, files?: [{ fileName, sizeBytes, contentType? }] }`. The receiver also accepts legacy single-file metadata (`fileName`, `sizeBytes`, `contentType`) and normalizes it to a one-file list.
    2. `file`: `{ kind: "file", transferId, index }` — marks the start of the zero-based file `index`; the binary frames that follow belong to that file. The sender emits one `file` frame per file in order.
    3. `done`: `{ kind: "done", transferId }` (end of stream, after all files)
    4. `ack`: `{ kind: "ack", transferId }` (receiver confirms receipt/Blob creation for every file)
    5. `cancel` / `error`: abort notification
  - **Binary frames** (files only): raw `ArrayBuffer` slices of `chunkSize` (**64 KB** default), concatenated per file index by the receiver and sent back-to-back. Each file's assembled length is checked against its declared `sizeBytes`.
- **Flow control / backpressure (`waitForDrain`)**:
  - Before sending each 64 KB chunk, if `channel.bufferedAmount >= 1 MB` (`HIGH_WATER`), the sender sets `channel.bufferedAmountLowThreshold = 256 KB` (`LOW_WATER`) and awaits the `bufferedamountlow` event. This prevents browser memory spikes on large transfers.
  - Progress is reported as bytes sent across the whole batch divided by combined batch size; the receiver reports bytes received against `metaTotalBytes(meta)`.
- **Timeouts**:
  - Sender connect timeout: `connectTimeoutMs` (**3,000 ms**). On expiry, resolves `false` and sends a STOMP `cancel` signal so the receiver tears down cleanly.
  - Sender post-`done` ack timeout: **30,000 ms**.
  - Receiver overall timeout: `max(10,000 ms, connectTimeoutMs × 4)` (**12,000 ms**).
- **Receiver completion**:
  - Enforces combined `receivedBytes <= maxReceiveBytes` (1 GB); sends `error` frame and aborts if exceeded. Rejects `file` frames with an out-of-range index or metadata with malformed file entries.
  - For each file in the batch, builds `new Blob(chunks[index], { type: contentType })` and `URL.createObjectURL(blob)` in tab memory, verifies the byte count, and hands the list of `{ fileName, sizeBytes, contentType, blobUrl }` to the inbox as a direct item. If assembly fails partway, already-created blob URLs are revoked.
  - Sends `ack`, waits 500 ms for the SCTP frame to flush, then closes channel and peer connection.

### 3.6 Streaming Downloads & PWA Capabilities

- **Streaming file download (`BeamApi.download(transferId, fileId, fileName)`)**:
  - Each relay file has its own "Download" button and its own request to `/api/transfers/{id}/files/{fileId}/download`. Inbox items with several relay files also show "Download all (N)", which loops over the remaining relay files one at a time and updates the received state only when the server reports `X-Beam-Delivered: true` on the last needed file.
  - On Chromium browsers supporting the File System Access API (`window.showSaveFilePicker`), opens the save dialog immediately on click (preserving the user gesture), fetches the file, and pipes `response.body.pipeTo(writable)` straight to disk — handling multi-GB files without buffering the whole file in RAM.
  - If the user cancels the save picker (`AbortError`), returns `{ saved: false }` so the item stays unacknowledged. A picker call blocked on later files in a "Download all" loop falls back to the blob path.
  - On Safari/Firefox/mobile browsers without `showSaveFilePicker`, falls back to `response.blob()` + synthetic `<a download>` click (revoking the object URL after 60 seconds).
  - Direct (WebRTC) multi-file inbox items each expose their own `blobUrl` link; clicking one marks the direct item received.
- **Web Share Target (`manifest.webmanifest` + `App.tsx`)**:
  - Declares `"share_target": { "action": "/", "method": "GET", "params": { "title": "title", "text": "text", "url": "url" } }`.
  - On mount, `App.tsx` reads `title`, `text`, `url` query parameters, joins them into the Note composer, clears the query string with `window.history.replaceState`, and focuses `#dispatch-text`.
- **Service Worker (`frontend/public/sw.js`)**:
  - Pre-caches only the app shell (`/` and `/manifest.webmanifest`) under cache key `beam-v1`.
  - Strictly ignores non-`GET`, cross-origin, `/api/*`, and `/ws` requests — API data and transfers are **never** cached.
  - Uses **network-first** (falling back to cached `/index.html`) for navigations, and **stale-while-revalidate** for static assets.

---

## 4. End-to-End Sequence Flows

### 4.1 Device Boot, Registration & Live Presence

```mermaid
sequenceDiagram
    actor User
    participant UI as Browser PWA (useBeam)
    participant API as Spring Boot REST
    participant WS as Spring STOMP (/ws)
    participant Reg as DeviceRegistry

    User->>UI: Open Beam
    alt No valid session in localStorage
        UI->>API: POST /api/devices/register
        API->>Reg: Store Device(id, generatedName, opaqueNetworkGroup)
        API-->>UI: 201 { device, token, expiresAt }
        UI->>UI: Save beam.session.v1 in localStorage
    end
    par Bootstrap parallel fetch
        UI->>API: GET /api/devices (Bearer token)
        UI->>API: GET /api/inbox (Bearer token)
        UI->>API: GET /api/config/ice (Bearer token)
    end
    UI->>WS: WebSocket Upgrade /ws (Origin checked)
    UI->>WS: STOMP CONNECT (Authorization: Bearer token)
    WS->>Reg: Verify token + bindSession(sessionId, deviceId)
    WS->>Reg: SessionConnectedEvent → mark device online
    WS-->>UI: STOMP CONNECTED + broadcast DEVICES_CHANGED on /topic/devices
    UI->>WS: Subscribe /topic/devices, /user/queue/{incoming,status,signal}
    UI->>API: Refresh GET /api/devices & GET /api/inbox
```

### 4.2 Mixed Multi-Target Send with Direct-to-Relay Fallback

```mermaid
sequenceDiagram
    participant S as Sender Browser
    participant API as Spring Boot REST + H2 + Disk
    participant WS as Spring STOMP
    participant N as Nearby Device (WebRTC fails)
    participant R as Remote Device

    S->>S: partitionTargets() → direct=[N], relay=[R]
    par Relay upload for remote target R
        S->>API: POST /api/transfers (multipart, repeated files parts, recipientIds=[R])
        API->>API: Stream each file to /app/data/files/<uuid> & save TransferFile rows
        API->>WS: Push TransferDto (with files[]) to /user/R/queue/incoming
        API-->>S: 201 TransferDto(id=T1, files=[F1,F2])
    and Direct WebRTC attempt for nearby target N
        S->>WS: /app/signal/N { type: "offer", transferId: D1 }
        WS->>N: /user/N/queue/signal (verified sameNetwork & online)
        Note over S,N: meta.files + file(index) frames + chunks, or timeout/error
        S->>WS: /app/signal/N { type: "cancel", transferId: D1 }
    end
    Note over S: Fallback without re-uploading the batch!
    S->>API: POST /api/transfers/T1/recipients { deviceIds: [N] }
    API->>API: Append recipient row for N on existing transfer T1
    API->>WS: Push TransferDto (same files[]) to /user/N/queue/incoming
    API-->>S: 200 Updated TransferDto(T1)
    loop Each file F1, F2 (or Download all)
        R->>API: GET /api/transfers/T1/files/F1/download (streamed attachment)
        API->>API: Record TransferDownload receipt for R + F1
    end
    Note over API: Last missing file covers all files → mark R DOWNLOADED
    API->>WS: Push DOWNLOADED status to /user/S/queue/status
```

---

## 5. Build, Packaging & CI/CD Architecture

### 5.1 Multi-Stage Docker Image (`Dockerfile`)

| Stage | Base Image | Work Done | Output |
| --- | --- | --- | --- |
| 1. `frontend` | `oven/bun:1.4.5-alpine` | `bun install --frozen-lockfile`, `bun run build` (`tsc --noEmit && vite build`) | Compiled PWA in `/workspace/src/main/resources/static` |
| 2. `backend` | `maven:3.9.9-eclipse-temurin-21` | `mvn dependency:go-offline`, copies `src/` + Stage 1 static files, `mvn -DskipTests package` | Executable Spring Boot fat JAR `/workspace/target/beam-1.0.0.jar` |
| 3. `runtime` | `eclipse-temurin:21-jre-jammy` | Creates system user/group `beam` (`UID/GID 10001`), creates `/app/data/files`, copies JAR, switches to `USER beam` | Small JRE-only image, `VOLUME ["/app/data"]`, `EXPOSE 8080`, `java -XX:MaxRAMPercentage=75 -jar /app/beam.jar` |

`.dockerignore` strips `.git`, Terraform state/tfvars, local `data/`, `target/`, `node_modules`, and host-built `static/` so images always build cleanly and never embed local secrets or data.

### 5.2 GitHub Actions Public Image Publishing (`.github/workflows/publish-ghcr.yml`)

- Triggers on pushes to `main`, `v*` tags, or manual `workflow_dispatch`.
- `VERSION` (starting at `1.00`) is the single source of truth for the release tag; the workflow reads it at run time. `.github/scripts/release.mjs` computes `minor` (`1.00` → `1.01`, `1.99` → `2.00`) or `major` bumps, accepts an optional explicit newer version, and updates the README examples and tag table.
- A manual release dispatch on `main` runs from the repository's own `GITHUB_TOKEN` with `contents: write` and `packages: write`: it commits `chore(release): <version>`, creates tag `v<version>`, pushes the commit and tag atomically, then builds and pushes the image in the same run. No personal access token is needed, and publishing does not depend on the pushed tag triggering a second workflow. `main` pushes and dispatches update the version tag, `latest`, and `sha-<short>`; `v<version>` tag pushes publish `<version>` and `sha-<short>` without moving `latest`.
- Authenticates to `ghcr.io` with the ephemeral built-in `secrets.GITHUB_TOKEN` (`packages: write`).
- Uses QEMU + Docker Buildx to build and push multi-architecture OCI images (`linux/amd64`, `linux/arm64`) to `ghcr.io/coder02aniket/beam`.
- Uses GitHub Actions BuildKit cache (`type=gha,mode=max`).

---

## 6. Azure Cloud Deployment Architecture (`deploy-terrafrom.tf`)

### 6.1 Provisioned Azure Resources (11 Terraform Resources Total)

- **Terraform-generated**: `random_string.suffix` (6-char lowercase resource suffix), `random_password.token_secret` (64-char `APP_TOKEN_SECRET`).
- **Read-only data sources**: `azurerm_client_config.current`, `azurerm_container_registry.beam` (existing ACR `aniketapps` in `rg-khub`; not modified by Terraform).
- **Azure resources created**:
  1. `azurerm_resource_group.beam` (`eastasia`)
  2. `azurerm_virtual_network.beam` (`10.20.0.0/16`) + `azurerm_subnet.vm` (`10.20.1.0/24`)
  3. `azurerm_network_security_group.vm` + subnet association:
     - Inbound TCP `80, 443` from `*` (Nginx HTTP/HTTPS + Let's Encrypt ACME)
     - Inbound TCP `22` only from `var.admin_source_cidr` (your `/32` IP)
  4. `azurerm_public_ip.beam`: static Standard IPv4 with optional free Azure DNS label (`tekina-share.eastasia.cloudapp.azure.com`)
  5. `azurerm_network_interface.beam`
  6. `azurerm_linux_virtual_machine.beam`: Ubuntu 24.04 LTS (`StandardSSD_LRS` 64 GB OS disk, SSH key auth only, password auth disabled, **system-assigned managed identity**, `lifecycle.ignore_changes = [custom_data]` so updates never recreate the stateful VM/disk)
  7. `azurerm_role_assignment.vm_acr_pull`: grants `AcrPull` on the ACR scope to the VM's system-assigned managed identity.

### 6.2 Passwordless ACR Authentication on the VM

No ACR admin password or service principal secret is stored anywhere on the VM:

1. On every `beam.service` start (`ExecStartPre`), `/usr/local/bin/beam-acr-login` requests an Entra ID access token from Azure IMDS (`http://169.254.169.254/metadata/identity/oauth2/token`).
2. Exchanges that token at `https://<acr>/oauth2/exchange` for a short-lived ACR refresh token.
3. Pipes the refresh token into `docker login <acr> --username 00000000-0000-0000-0000-000000000000 --password-stdin`.
4. Retries up to 20 times (15 s apart) to ride out Azure RBAC propagation delay on first boot.

### 6.3 VM Runtime Stack (cloud-init + systemd + Nginx + Certbot)

- **Environment file (`/etc/beam/beam.env`, `root:root`, `0600`)**: holds `PORT=8080`, `APP_TOKEN_SECRET`, `APP_STORAGE_PATH=/app/data/files`, `APP_TRUST_FORWARDED_HEADERS=true`, `APP_TRANSFER_TTL`, `APP_MAX_FILE_SIZE`, subnet prefix lengths, and `SERVER_FORWARD_HEADERS_STRATEGY=framework`.
- **Host persistence (`/var/lib/beam`, `10001:10001`, `0750`)**: bind-mounted to `/app/data`, storing both `/var/lib/beam/beamdb.mv.db` (H2) and `/var/lib/beam/files/` (relay files).
- **Systemd unit (`beam.service`)**:
  - `ExecStartPre`: removes stale container → runs `beam-acr-login` → `docker pull` latest image for the configured tag.
  - `ExecStart`: runs single container bound strictly to `127.0.0.1:8080:8080`, `--pull=never`, `--security-opt no-new-privileges:true`, JSON log rotation (`10m × 3 files`), `Restart=always` (`RestartSec=15`).
- **Nginx (`/etc/nginx/sites-available/beam`) + Certbot**:
  - `client_max_body_size 2050m` to allow 2 GB files plus multipart framing.
  - `proxy_request_buffering off` and `proxy_buffering off` so large uploads/downloads stream straight between client and Spring Boot without filling Nginx's temp disk.
  - `proxy_read_timeout 3600s` / `proxy_send_timeout 3600s` to keep idle WebSocket connections and long transfers open.
  - WebSocket upgrade headers (`Upgrade` + `Connection` map in `/etc/nginx/conf.d/websocket-upgrade.conf`).
  - Overwrites `X-Forwarded-For` and `X-Real-IP` with `$remote_addr` so clients cannot forge their subnet group.
  - Certbot (`python3-certbot-nginx`) provisions Let's Encrypt TLS certificates, configures HTTP→HTTPS redirects, and handles automatic renewal.

---

## 7. Complete Limits, Timeouts & Architectural Tradeoffs

### Limits & Timers Summary

| Parameter | Default Value | Where Enforced |
| --- | --- | --- |
| Max relay file size | `2 GB` per file (`2050 MB` request) | Nginx, Spring multipart, `TransferService`, frontend |
| Max files per transfer | `10` (`APP_MAX_FILES_PER_TRANSFER`) | `TransferService`, frontend composer |
| Max combined relay transfer size | `2050 MB` (`APP_MAX_TOTAL_SIZE`) | `TransferService`, frontend composer, Spring multipart `max-request-size` |
| Max direct WebRTC batch size | `1 GB` combined (`1,073,741,824 B`) | `AppProperties`, `useBeam`, `PeerManager` |
| Max note length | `200,000` characters | `Transfer.textContent`, `TransferService`, frontend |
| Max recipients per send | `32` devices | `TransferService`, frontend |
| Max device name length | `32` characters | `DeviceService`, frontend |
| Max sanitized filename | `180` characters | `TransferService.sanitizeFileName` |
| Max STOMP signaling payload | `48,000` chars | `SignalService` |
| Relay transfer TTL | `24 hours` | `TransferService` + `CleanupJobs` (5 min sweep) |
| Device token TTL | `30 days` | `TokenService` |
| Offline device retention | `7 days` | `DeviceService` + `CleanupJobs` (15 min sweep) |
| WebRTC connect timeout | `3,000 ms` | `PeerManager` (receiver: `12,000 ms`, ack: `30,000 ms`) |
| WebRTC chunk / buffer watermarks | `64 KB` chunk / `1 MB` high / `256 KB` low | `PeerManager` |
| STOMP heartbeats / reconnect | `10 s` in & out / `4 s` reconnect | `WebSocketConfig` + `RealtimeClient` |
| Frontend reconciliation polling | `20 s` devices / `60 s` inbox | `useBeam` |
| Outbox history cap | `24` entries (in tab memory) | `useBeam` |

### Deliberate Tradeoffs (MVP Scope)

- **Single instance only**: no Redis/broker clustering; vertical scaling (e.g., resizing VM between `Standard_B1ms` and `Standard_B2s`) is the scaling path.
- **No TURN server**: uses public Google STUN only; restrictive corporate/symmetric NATs cleanly fall back to the HTTP relay after ≤ 3 seconds.
- **No resumable/chunked HTTP uploads**: uploads are single multipart HTTP requests; large transfers rely on non-buffered streaming through Nginx and Tomcat.
- **No end-to-end encryption at rest**: relay payloads are protected in transit by TLS (and WebRTC DTLS for direct transfers), but stored unencrypted on the self-hosted VM disk until expiry.
- **Ephemeral in-memory UI/presence state**: server restarts clear the live board (clients auto-re-register), and browser reloads clear direct-received Blob URLs and the Sent ledger while preserving relay Inbox items from H2.

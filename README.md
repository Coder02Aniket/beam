# Beam

**One desk for every device. Direct when near, relayed when not.**

Beam is a self-hosted sharing desk for your phones, laptops, and tablets. Open it on each device and every device appears on a live board. Send a note or a batch of files to one device or several at once: nearby devices try a direct WebRTC transfer first, while remote or offline devices get it through the relay when they come back online.

**Live instance:** [tekina-share.eastasia.cloudapp.azure.com](https://tekina-share.eastasia.cloudapp.azure.com)

![Java 21](https://img.shields.io/badge/Java-21-orange?logo=openjdk&logoColor=white)
![Spring Boot 3.5](https://img.shields.io/badge/Spring_Boot-3.5-6DB33F?logo=springboot&logoColor=white)
![React 19](https://img.shields.io/badge/React-19-61DAFB?logo=react&logoColor=black)
![Vite 7](https://img.shields.io/badge/Vite-7-646CFF?logo=vite&logoColor=white)
![PWA ready](https://img.shields.io/badge/PWA-ready-5A0FC8)
![Docker ready](https://img.shields.io/badge/Docker-ready-2496ED?logo=docker&logoColor=white)
[![GHCR public image](https://img.shields.io/badge/GHCR-public_image-2496ED?logo=github&logoColor=white)](https://github.com/Coder02Aniket/beam/pkgs/container/beam)

<p align="center">
  <img src="docs/screenshots/desktop.png" alt="Beam desktop interface with the device board, dispatch panel, sent list, and received tray" width="820">
</p>
<p align="center">
  <img src="docs/screenshots/mobile.png" alt="Beam mobile interface" width="300">
</p>

<details>
<summary>Dark mode screenshots</summary>
<p align="center">
  <img src="docs/screenshots/desktop-dark.png" alt="Beam dark mode on desktop" width="820"><br>
  <img src="docs/screenshots/mobile-dark.png" alt="Beam dark mode on mobile" width="300">
</p>
</details>

## Highlights

- **Live device board.** Devices register without an account, get a generated name (`Quiet Orca`, `Frosty Gecko`), and appear or disappear in real time over STOMP.
- **Multiple files in one dispatch.** Attach up to 10 files at once (add more by dragging or picking again, remove individual files before sending). Notes support up to 200,000 characters; each relay file can be up to 2 GB with a 2050 MB combined limit per transfer.
- **Mixed multi-target sends.** Send to one device or up to 32 at once, combining nearby, remote, and offline targets in a single dispatch. Every file in the batch travels together.
- **Direct when possible, relay when needed.** Devices on the same network try a WebRTC data channel first (up to 1 GB combined per direct dispatch). If the channel does not connect within 3 seconds, the transfer falls back to the relay without uploading twice.
- **Delivery you can see.** The sender gets per-target states: `connecting`, `uploading`, `ready`, `received`, `expired`, or `failed`. A relay file batch is marked received once every file has been downloaded; notes are acknowledged when copied.
- **Nearby without storing IPs.** The server groups clients by subnet prefix (IPv4 `/24`, IPv6 `/64` by default) and hashes the prefix into an opaque key. Raw client IPs are never stored, returned, or logged. Loopback counts as nearby to private-network clients.
- **Installable PWA.** Web app manifest, generated icons, app-shell offline cache, and a share target for title/text/URL shares. Dark mode is built in.
- **One stateful instance.** Presence and signaling live in memory; the H2 database and relay files live on local disk. No Redis, message broker, or external database is required.

## Architecture

```mermaid
flowchart LR
    S["Sender browser"] -->|"REST + STOMP over HTTPS/WSS"| B["Spring Boot · Beam"]
    R["Recipient browser"] <-->|"STOMP signaling / relay"| B
    S -.->|"WebRTC data channel (nearby devices)"| R
    B --> DB["H2 database"]
    B --> FS["Local relay files"]
```

Spring Boot serves the built PWA and the API on one port (`8080`). Presence, STOMP subscriptions, and WebRTC signaling are held in memory. When a direct transfer is not possible, the relay stores the payload on disk and delivers an inbox item over STOMP; files are streamed back only to the sender or a listed recipient.

For a deep dive into every backend service, protocol, frontend module, Docker stage, and Azure component, see [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).

## Stack

| Layer | Choice |
| --- | --- |
| Backend | Java 21, Spring Boot 3.5, Spring MVC, Spring Security, Spring Data JPA |
| Realtime | STOMP over WebSocket with a simple broker and 10-second heartbeats |
| Storage | H2 file database by default (PostgreSQL optional); local-disk relay files |
| Frontend | React 19, TypeScript, Vite 7, hand-written CSS |
| Transfers | WebRTC data channels with an HTTP relay fallback |
| Packaging | Multi-stage Docker image with a non-root runtime user (`10001`) |

## Quick start

### Pull and run from GHCR

The image is public, so no registry login or token is required. Pull it:

```powershell
docker pull ghcr.io/coder02aniket/beam:1.00
```

Run it:

```powershell
docker run --rm --name beam -p 8080:8080 `
  -e APP_TOKEN_SECRET="replace-with-a-long-random-string" `
  -v beam-data:/app/data `
  ghcr.io/coder02aniket/beam:1.00
```

Open <http://localhost:8080>. On macOS or Linux, replace the PowerShell backticks with `\` line continuations.

| Tag | Meaning |
| --- | --- |
| `1.00` | Current release tag; rebuilt on pushes to `main`, advanced by the release workflow |
| `latest` | Newest build from `main` |
| `sha-<short>` | Immutable image for a specific commit |

Images are built for `linux/amd64` and `linux/arm64` by GitHub Actions and published from [`.github/workflows/publish-ghcr.yml`](.github/workflows/publish-ghcr.yml). Browse published versions on the [GHCR package page](https://github.com/Coder02Aniket/beam/pkgs/container/beam).

#### Publishing a new release tag

[`VERSION`](VERSION) is the single source of truth for the GHCR release tag; the workflow reads it at run time, so no workflow edits are needed. Pushes to `main` rebuild that version along with `latest` and `sha-<short>`.

To bump the release tag, open **Actions → Publish container image → Run workflow** on `main`:

- `minor` (default) advances the tag, for example `1.00` → `1.01`; `1.99` rolls over to `2.00`.
- `major` advances the leading number, for example `1.00` → `2.00`.
- `none` republishes the current version.
- An optional explicit `version` such as `1.02` overrides the bump and must be newer than `VERSION`.

The workflow updates `VERSION` and the README examples and tag table, commits `chore(release): <version>`, tags the commit `v<version>`, pushes both to the repository, and builds and pushes the new version tag, `latest`, and `sha-<short>` in the same run. It uses the built-in `GITHUB_TOKEN` with `contents: write`, so no personal access token or extra secret is needed and the pushed tag does not need to trigger a second workflow. If `main` is protected, allow GitHub Actions to push to it or the release commit will be rejected.

A manually pushed `v<version>` tag is also accepted when it points at a commit whose `VERSION` matches the tag; tag pushes publish `<version>` and `sha-<short>` without moving `latest`.

### Build from source with Docker

```powershell
docker build -t beam:local .
docker run --rm --name beam -p 8080:8080 `
  -e APP_TOKEN_SECRET="replace-with-a-long-random-string" `
  -v beam-data:/app/data `
  beam:local
```

Open <http://localhost:8080>. The volume mounted at `/app/data` keeps the H2 database and relay files across restarts for both the published image and a local build. Set `APP_TOKEN_SECRET` to a stable, random value; if it is omitted, Beam generates an ephemeral key on every start and existing device tokens stop working.

### Local development

Requirements: **Java 21** and **Bun 1.4+** (or Node 20+ with npm).

```powershell
cd frontend
bun install
bun run build        # writes the PWA into src/main/resources/static
cd ..

$env:APP_TOKEN_SECRET = "replace-with-a-long-random-string"
.\mvnw.cmd spring-boot:run
```

On macOS or Linux use `./mvnw spring-boot:run`. Open <http://localhost:8080> on the host, and `http://<host-lan-ip>:8080` on other devices. Two devices on the same subnet (for example `192.168.1.12` and `192.168.1.45` on a home Wi-Fi `/24`) count as nearby.

For frontend hot reload:

```powershell
cd frontend
bun run dev          # http://localhost:5173, proxies /api and /ws to :8080
```

To build a runnable jar:

```powershell
.\mvnw.cmd -DskipTests package
java -jar target/beam-1.0.0.jar
```

The Dockerfile rebuilds the frontend and backend in separate stages, so a clean checkout does not need the generated `static` assets to build the image.

## Configuration

Every setting has a development default. Environment variables override `src/main/resources/application.yml`.

| Variable | Default | Meaning |
| --- | --- | --- |
| `PORT` | `8080` | HTTP port |
| `APP_TOKEN_SECRET` | ephemeral per start | HMAC key for device tokens; set a stable value in any real deployment |
| `APP_STORAGE_PATH` | `./data/files` | Relay file directory |
| `APP_TRANSFER_TTL` | `24h` | Relay lifetime after creation |
| `APP_MAX_FILE_SIZE` | `2GB` | Per-file relay upload limit |
| `APP_MAX_TOTAL_SIZE` | `2050MB` | Combined relay upload limit for one file transfer |
| `APP_MAX_FILES_PER_TRANSFER` | `10` | Maximum number of files attached to one dispatch |
| `APP_TRUST_FORWARDED_HEADERS` | `false` | Trust `X-Forwarded-For`; only enable behind a proxy you control |
| `APP_NETWORK_IPV4_PREFIX_LENGTH` | `24` | IPv4 prefix used for nearby detection |
| `APP_NETWORK_IPV6_PREFIX_LENGTH` | `64` | IPv6 prefix used for nearby detection |
| `SPRING_DATASOURCE_URL` | `jdbc:h2:file:./data/beamdb` | JDBC URL |
| `SPRING_DATASOURCE_DRIVER` | `org.h2.Driver` | JDBC driver |
| `SPRING_DATASOURCE_USERNAME` | `sa` | Database user |
| `SPRING_DATASOURCE_PASSWORD` | empty | Database password |

To use PostgreSQL instead of H2, set `SPRING_DATASOURCE_URL` to the PostgreSQL JDBC URL, set `SPRING_DATASOURCE_DRIVER=org.postgresql.Driver`, and provide the username and password. Keep the local `/app/data` volume for relay files either way.

Less common limits (text length, recipient count, WebRTC timeout, chunk size, ICE servers, cleanup intervals, device retention) live under `app.*` in [`application.yml`](src/main/resources/application.yml).

## How a send flows

```text
Sender browser                                   Recipient browser
──────────────                                   ─────────────────
select targets
   │
   ├─ nearby + WebRTC ── offer/answer/ICE ─────►  (server relays signaling only)
   │                         data channel
   │                         note / file bytes ─►  inbox item, memory only
   │
   └─ remote / offline / direct failed
          POST /api/transfers ──► H2 + ./data/files
                                     │
                                     └─ STOMP /user/queue/incoming ─► inbox item
                                        recipient opens, copies, or downloads
                                        POST /ack ──► /user/queue/status ─► sender
```

A direct attempt runs alongside the relay for nearby targets. If it fails, the sender adds that recipient to the existing relay transfer rather than uploading the file again. A direct-only send uploads to the relay once, after the direct attempt fails, so a successful peer-to-peer transfer uses no server storage.

PWA installation, clipboard access, Web Share Target, and reliable WebRTC on real devices require HTTPS. `http://localhost` is treated as a secure context for local development.

## API

All `/api` routes except registration require `Authorization: Bearer <device-token>`.

| Method | Path | Purpose |
| --- | --- | --- |
| POST | `/api/devices/register` | Register a device, optionally with a requested name |
| GET | `/api/devices` | Board snapshot with `online`, `nearby`, and `self` flags |
| PATCH | `/api/devices/{id}` | Rename the current device |
| GET | `/api/inbox` | List relay items addressed to this device |
| POST | `/api/transfers` | Create a text or multipart file transfer; file transfers accept one or more `files` parts (the legacy singular `file` part still works) |
| POST | `/api/transfers/{id}/recipients` | Add recipients to an existing relay transfer |
| GET | `/api/transfers/{id}` | Sender view with per-recipient status and the `files` list |
| POST | `/api/transfers/{id}/ack` | Acknowledge a text item |
| GET | `/api/transfers/{id}/files/{fileId}/download` | Stream one relay file as an attachment |
| GET | `/api/transfers/{id}/download` | Legacy single-file alias that streams the first file |
| GET | `/api/config/ice` | ICE servers and client limits |

STOMP connects to `/ws` with an `Authorization` header on the `CONNECT` frame. Topics: `/topic/devices`, `/user/queue/incoming`, `/user/queue/status`, and `/user/queue/signal`; signaling publishes to `/app/signal/{targetDeviceId}`.

Errors use a stable JSON shape:

```json
{ "code": "TRANSFER_EXPIRED", "message": "This transfer has expired." }
```

## Security model

- Compact HMAC-SHA256 device tokens (`deviceId.expiry.signature`, 30-day TTL). Verification is stateless, but the device must still exist in the in-memory registry.
- Origin-checked WebSocket handshake and same-origin app only; no CORS.
- Strict Content Security Policy without inline scripts or inline styles, `Referrer-Policy: no-referrer`, `frame-ancestors 'none'`, and camera, microphone, geolocation, and payment disabled.
- Only the sender and listed recipients can read a transfer; only the sender can add recipients; only the owning device can rename itself.
- Raw client IPs are never stored or returned. Nearby grouping uses a hash of the subnet prefix; loopback matches private-network groups only.
- Storage keys are generated UUIDs under the configured directory, never user-supplied paths. Filenames are sanitized, and downloads are served as attachments with `X-Content-Type-Options: nosniff` and `Cache-Control: no-store`.
- Relay files and rows are removed when they expire; expired transfers return `410 Gone`.
- The Docker runtime uses a non-root user and runs a single JVM.

## Tests

```powershell
.\mvnw.cmd -B -ntp test          # backend tests: REST, STOMP, tokens, subnet grouping
cd frontend
bun run typecheck
bun run test                     # frontend unit tests
bun run build
```

With a server running on `:8080` and Microsoft Edge installed, the browser smoke test drives two isolated contexts through presence, a direct note, a direct file, a forced direct failure with relay fallback, a relay download, a multi-file relay download-all, and a copy acknowledgement:

```powershell
cd frontend
bun run smoke
```

It writes screenshots to `docs/screenshots` and fails on console errors or horizontal overflow at 390 px and 320 px. Set `BEAM_BASE_URL=http://<host-lan-ip>:8080` to run the same flow from a LAN HTTP origin.

## Deploy

Beam is deliberately a single stateful instance: presence and signaling are in memory, and the H2 database and relay files are on one disk. Do not run multiple replicas against the same deployment.

The included Azure Terraform configuration provisions one Ubuntu VM running the Beam container from Azure Container Registry. The VM uses a system-assigned managed identity with `AcrPull` on the registry, so no registry password is stored on the VM. Nginx fronts the container and Certbot handles HTTPS. Full steps, verification commands, update flow, backups, and cost notes are in [`docs/AZURE-Deployment-Steps.md`](docs/AZURE-Deployment-Steps.md).

For another host, run the Docker image with a persistent `/app/data` volume, put an HTTPS reverse proxy in front of port `8080`, and set a stable `APP_TOKEN_SECRET`.

## Known limits

- Presence and WebRTC signaling are in memory: one server instance, no horizontal scaling.
- No TURN server. Devices behind symmetric NAT or restrictive firewalls fall back to the relay.
- Uploads are single-request per dispatch; there are no resumable or chunked HTTP uploads.
- Recipients download relay files individually or with "Download all" (one saved file at a time); browsers may prompt for each file's save location.
- Direct transfers and their blob URLs live only in the receiving tab, and the browser's sent history is in memory; both clear on reload.
- There is no end-to-end encryption at rest; the relay operator can read stored files.
- The share target accepts title/text/URL over GET; file share targets are not wired up.
- The service worker caches only the app shell, never API responses or transfers.

## Project layout

```text
src/main/java/com/anike/beam/
  config/      application properties, security, WebSocket, origin checks
  device/      registry, naming, presence, board API
  security/    token issuing/verification, auth filter, client IP handling
  transfer/    relay entities, storage-facing service, inbox, notifications
  signaling/   WebRTC offer/answer/ICE forwarding
  storage/     streaming local file store
  jobs/        expiry and stale-device cleanup
  web/         ICE config, errors, manifest
frontend/src/
  api/         typed REST client and DTOs
  app/         useBeam orchestration hook
  components/  board, dispatch, outbox, inbox, chrome
  lib/         delivery state mapping, formatting, clipboard
  realtime/    STOMP client
  webrtc/      peer manager and data-channel protocol
docs/          architecture guide, Azure deployment guide, and screenshots
.github/workflows/   GitHub Actions image publishing to GHCR
deploy-terrafrom.tf   Azure VM, networking, identity, and cloud-init
Dockerfile            multi-stage PWA + Spring Boot image
```

---

Built as a focused alternative to sending links to yourself across chat apps and cloud drives: one small self-hosted desk, direct when it can be, reliable when it cannot.

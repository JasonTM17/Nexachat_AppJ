<p align="center">
  <img src="docs/media/logo/banner.png" alt="NexaChat banner" width="720" />
</p>

# NexaChat

**English** · [Tiếng Việt](README.vi.md)

NexaChat is a self-hosted, real-time messaging and social platform: a Java 21
Android client (XML Views, Material 3, Room offline-first), Web Messenger &
Social SPA (`site/social/`), an Electron Desktop app (`desktop/`), and a React
Admin Console (`admin-web/`) — backed by a Spring Boot modular monolith,
PostgreSQL, and STOMP over WebSocket, with optional Firebase and AI-provider
integrations (both off by default).

[![CI](https://github.com/JasonTM17/Nexachat_AppJ/actions/workflows/ci.yml/badge.svg)](https://github.com/JasonTM17/Nexachat_AppJ/actions/workflows/ci.yml)
[![Latest Release](https://img.shields.io/github/v/release/JasonTM17/Nexachat_AppJ?label=release)](https://github.com/JasonTM17/Nexachat_AppJ/releases/latest)
[![License: MIT](https://img.shields.io/badge/License-MIT-733f68.svg)](LICENSE)

## Interactive Walkthroughs

| Web, Social, Download & Admin Tour | Android Tonal Plum App Showcase |
| :---: | :---: |
| ![NexaChat Web & Admin tour GIF](docs/media/gif/nexachat-web-tour.gif) | ![NexaChat Android app showcase GIF](docs/media/gif/nexachat-android-showcase.gif) |

## Screenshots

### Web Desktop — Dark & Light

| Landing — Dark (`nexachat.io.vn`) | Landing — Light (`nexachat.io.vn`) |
| :---: | :---: |
| ![NexaChat web landing dark](docs/media/screens/web-landing-dark.png) | ![NexaChat web landing light](docs/media/screens/web-landing-light.png) |

| Multi-Platform Download `v1.2.127` — Dark | Multi-Platform Download `v1.2.127` — Light |
| :---: | :---: |
| ![NexaChat multi-platform download dark](docs/media/screens/web-download.png) | ![NexaChat multi-platform download light](docs/media/screens/web-download-light.png) |

| Social & Web Messenger — Dark | Social & Web Messenger — Light |
| :---: | :---: |
| ![NexaChat Social web sign-in dark](docs/media/screens/web-social-auth.png) | ![NexaChat Social web sign-in light](docs/media/screens/web-social-auth-light.png) |

| Staff Admin Console · 6 Languages — Dark | Staff Admin Console · 6 Languages — Light |
| :---: | :---: |
| ![NexaChat Admin Console login dark](docs/media/screens/web-admin-login.png) | ![NexaChat Admin Console login light](docs/media/screens/web-admin-login-light.png) |

### Web Social & Messenger (Logged-In) — Dark & Light

| Social Feed & 24h Notes — Dark | Social Feed & 24h Notes — Light |
| :---: | :---: |
| ![Logged-in Social feed dark](docs/media/screens/web-social-feed-dark.png) | ![Logged-in Social feed light](docs/media/screens/web-social-feed-light.png) |

| Web Messenger Group Chat — Dark | Web Messenger Group Chat — Light |
| :---: | :---: |
| ![Logged-in Web Messenger chat dark](docs/media/screens/web-social-chat-dark.png) | ![Logged-in Web Messenger chat light](docs/media/screens/web-social-chat-light.png) |

| Privacy & Notification Settings — Dark | Privacy & Notification Settings — Light |
| :---: | :---: |
| ![Privacy and notifications settings dark](docs/media/screens/web-social-settings-dark.png) | ![Privacy and notifications settings light](docs/media/screens/web-social-settings-light.png) |

### Mobile Web — Dark & Light

| Landing (Dark) | Download `v1.2.127` (Dark) | Social Sign-in (Dark) | Social Feed (Dark) | Admin (Dark) |
| :---: | :---: | :---: | :---: | :---: |
| ![Mobile landing dark](docs/media/screens/web-mobile-landing-dark.png) | ![Mobile download dark](docs/media/screens/web-mobile-download-dark.png) | ![Mobile social dark](docs/media/screens/web-mobile-social-dark.png) | ![Mobile social feed dark](docs/media/screens/web-mobile-social-feed-dark.png) | ![Mobile admin dark](docs/media/screens/web-mobile-admin-dark.png) |

| Landing (Light) | Download `v1.2.127` (Light) | Social Sign-in (Light) | Social Feed (Light) | Admin (Light) |
| :---: | :---: | :---: | :---: | :---: |
| ![Mobile landing light](docs/media/screens/web-mobile-landing-light.png) | ![Mobile download light](docs/media/screens/web-mobile-download-light.png) | ![Mobile social light](docs/media/screens/web-mobile-social-light.png) | ![Mobile social feed light](docs/media/screens/web-mobile-social-feed-light.png) | ![Mobile admin light](docs/media/screens/web-mobile-admin-light.png) |

### Android App (Material 3 · Tonal Plum) — Dark & Light

| Inbox (dark) | Inbox (light) | Chat (dark) | Chat (light) |
| :---: | :---: | :---: | :---: |
| ![Inbox in dark mode](docs/media/screens/01-inbox-dark.png) | ![Inbox in light mode](docs/media/screens/01-inbox-light.png) | ![Chat in dark mode](docs/media/screens/02-chat-dark.png) | ![Chat in light mode](docs/media/screens/02-chat-light.png) |

| Social Feed (light) | Profile & Theme (light) | Contacts (dark) | Outgoing call (dark) | AI summary (dark) |
| :---: | :---: | :---: | :---: | :---: |
| ![Social feed in light mode](docs/media/screens/07-social-feed-light.png) | ![Profile in light mode](docs/media/screens/04-profile-light.png) | ![Contacts in dark mode](docs/media/screens/03-contacts-dark.png) | ![Outgoing call screen](docs/media/screens/05-call-dark.png) | ![Summary sheet in dark mode](docs/media/screens/06-summary-dark.png) |

## Features

**Messaging**

- Direct and group chats over STOMP/WebSocket with optimistic sends and a durable offline outbox
- Edit, delete and a server-enforced 24 h recall window (group admins may recall beyond the window); reply/quote, forward, emoji reactions, pinned messages
- Delivery and read receipts and presence with reciprocal privacy switches, plus typing indicators
- Conversation-scoped search (PostgreSQL trigram index) and keyset-paged history

**Contacts & groups**

- E.164 phone registration and lookup; contacts with aliases
- Group admin roles, structured mentions and `@all`, hashed invite links with join approvals
- Group polls, shared reminders, private per-user labels, and a member-scoped media/file/link archive

**Bots**

- Built-in `helper_bot` / `dice_bot` slash commands plus owner-managed external bots with one-time credentials, command rosters, exclusive polling or signed webhook delivery, and a Bot API — [docs](docs/architecture/botfather-external-bots.md)
- ADMIN-only bot governance in the console and `/api/v1/admin/bots`: real delivery health, administrative blocks, credential revocation, step-up re-auth and audit trails

**Media**

- Images, files and voice notes (25 MB cap) with BlurHash placeholders
- Client-side compression and GPS scrub; authenticated downloads with HTTP Range support

**Calls**

- 1-to-1 WebRTC voice and video calls, STOMP signaling, localized call log, FCM call invites
- End-to-end encrypted calls (Call E2EE v1): ephemeral per-call P-256 ECDH, AES-256-GCM frame encryption, short authentication string; Web 1:1, Web/WebView group mesh, and Android native 1:1 (FrameCryptor) - [docs](docs/architecture/calls.md#call-e2ee-v1)

**Social feed, 24h notes, short videos & streaks**

- Chat streaks for direct chats plus a daily check-in streak, with opt-in reminder pushes — [docs](docs/architecture/streaks.md)
- A plaintext public feed with posts, images, short videos, comments and emoji reactions — [docs](docs/architecture/public-feed.md)
- 24-hour Notes in Inbox and Social for Everyone or Friends, with private chat replies for mutual contacts — [docs](docs/architecture/notes.md)

**Web Messenger, Desktop & Admin Console**

- Browser-based Social & Messenger (`site/social/`) synced with Android over REST + STOMP 1.2 (with polling fallback)
- Electron 45 Desktop app (`desktop/`) for macOS, Windows, and Linux with hardened preload, origin allowlists, and loopback Google OAuth — [docs](desktop/README.md)
- Staff Admin Console (`admin-web/`, deployed to `/admin/`) for user moderation, alerts, feed/report review, bot governance, keyword rules, audit log, operations, and Social feature flags

**Security & privacy**

- JWT access tokens + rotating refresh tokens with replay detection; BCrypt (cost 10; legacy cost-12 hashes rehash on successful sign-in)
- Email-OTP recovery and self-service account deletion, in-app and on the web
- Optional per-conversation E2EE for direct chats (X25519 + AES-256-GCM; v1 preview, rollout-gated)
- Calls in E2EE conversations require the server-enforced Call E2EE v1 handshake; normal calls upgrade automatically when both ends support it and show a verification code

**AI (consent-gated)**

- Conversation catch-up summaries: built-in extractive engine plus optional OpenAI-compatible or local-model tiers — [docs](docs/architecture/ai-summary.md)
- "Ask this chat": conversation RAG with hybrid retrieval, validated citations and an offline lexical fallback — [docs](docs/architecture/rag.md)
- RAG-grounded message translation with glossary, cache, and consent checks — [docs](docs/architecture/ai-translation.md)

**Offline & sync**

- Room is the only render source; WorkManager drains the outbox; delta sync v2 negotiates per-conversation change cursors
- STOMP is the default realtime transport; an opt-in Firebase RTDB bridge for ephemeral state exists but ships disabled

**Platform**

- Localized in 6 languages (`vi`, `en`, `ja`, `ko`, `zh`, `es`) across Android, Web, Desktop, Admin Console, and email/moderation notices; Material 3 / Tonal Plum light & dark themes
- Java 21 end to end across Android and Server

## Architecture

```mermaid
flowchart LR
    subgraph Clients["Clients"]
        AND["android/ · Java 21<br/>Room v24 · Retrofit · STOMP"]
        WEB["site/social/ · Web SPA<br/>Messenger · Feed · Notes · Shorts"]
        DSK["desktop/ · Electron 45<br/>Loopback OAuth · Hardened Preload"]
        ADM["admin-web/ · React 18 + Vite<br/>Moderation · Alerts · Audit"]
    end

    subgraph Server["server/ — Spring Boot 4 modular monolith"]
        API["REST /api/v1<br/>JWT bearer + rate limits"]
        WSX["STOMP /ws<br/>CONNECT auth · channel authZ"]
        SVC["Services: auth · message · conversation · e2ee<br/>call · summary · rag · feed · notes · admin · …"]
        BRK["SimpleBroker<br/>events published AFTER_COMMIT"]
        API --> SVC
        WSX --> SVC
        SVC --> BRK
    end

    DB[("PostgreSQL 16<br/>Flyway V1-V108 (V21/V23 reserved)")]
    STORE["File storage<br/>local volume, S3-compatible, or Azure Blob"]
    FCM[["Firebase (opt-in)<br/>FCM push · RTDB ephemeral bridge"]]
    LLM[["AI provider (opt-in)<br/>OpenAI-compatible or local model"]]

    AND -- "HTTPS / WSS" --> API
    AND -- "WSS" --> WSX
    WEB -- "HTTPS / WSS" --> API
    WEB -- "WSS" --> WSX
    DSK -. "hosts" .-> WEB
    ADM -- "HTTPS" --> API
    SVC --> DB
    SVC --> STORE
    BRK -. "MESSAGE_* · RECEIPTS · TYPING · PRESENCE" .-> WSX
    SVC -.-> FCM
    SVC -.-> LLM
```

Two transports, one enforcement point: REST `/api/v1` for request/response and
STOMP `/ws` for realtime push both funnel through the same services. The server
commits before it broadcasts, so a received frame always describes a committed
row. Detail: [docs/architecture/system-design.md](docs/architecture/system-design.md)
· [architecture.md](docs/architecture/architecture.md)
· [api-contract.md](docs/architecture/api-contract.md) ·
[websocket-protocol.md](docs/architecture/websocket-protocol.md) ·
[social-api.md](docs/architecture/social-api.md).

### System Design & Architecture Diagrams

Full visual walkthrough with vector SVGs and interactive Mermaid v11 protocol flows: [docs/architecture/system-design.md](docs/architecture/system-design.md).

| 1. End-to-End System Architecture | 2. Realtime Messaging & Sync Flow |
| :---: | :---: |
| [![System Architecture](docs/media/diagrams/01-system-architecture.png)](docs/architecture/system-design.md#1-end-to-end-system-architecture) | [![Realtime Messaging Flow](docs/media/diagrams/02-realtime-messaging-flow.png)](docs/architecture/system-design.md#2-realtime-messaging-sync--notification-flow) |

| 3. E2EE & Call E2EE v1 Architecture | 4. AI Summary, RAG & Translation Pipeline |
| :---: | :---: |
| [![E2EE and Call E2EE v1](docs/media/diagrams/03-e2ee-calls-architecture.png)](docs/architecture/system-design.md#3-e2ee-messaging--call-e2ee-v1-architecture) | [![AI RAG Pipeline](docs/media/diagrams/04-ai-rag-pipeline.png)](docs/architecture/system-design.md#4-ai-summary-rag-ask-this-chat--translation-pipeline) |

| 5. CI/CD, GHCR & Cloud Topology | 6. Core PostgreSQL ER Schema |
| :---: | :---: |
| [![CI/CD and Cloud Topology](docs/media/diagrams/05-cicd-cloud-topology.png)](docs/architecture/system-design.md#5-cicd-github-packages--cloud-production-topology) | [![Core PostgreSQL ER Schema](docs/media/diagrams/06-er-core-schema.png)](docs/architecture/system-design.md#6-core-postgresql-schema-er-diagram) |

## Tech stack

Versions below are verified from `server/pom.xml`, `android/gradle/libs.versions.toml`,
`android/app/build.gradle`, `desktop/package.json` / `desktop/package-lock.json`,
`admin-web/package.json` / `admin-web/package-lock.json`, and
`server/src/main/resources/db/migration/`.

| Layer | Technology |
|---|---|
| **Server (`server/`)** | Java 21, Spring Boot 4.0.11 (Spring Framework 7.0.12, Web MVC, WebSocket/STOMP, Spring Security 7.0.10, Data JPA, Actuator), PostgreSQL 16, Flyway 11.14.1 (`V1-V108`, V21/V23 reserved), jjwt 0.13.0, BCrypt 10, bucket4j 8.10.1, libphonenumber 9.0.45, Maven 3.9+, Testcontainers 1.21.4 |
| **Android (`android/`)** | Java 21, Material 3 1.14.0, XML Views + ViewBinding, Hilt 2.61, Room 2.8.5 (schema v24), Retrofit 3.0.0 + OkHttp 5.5.1 + Moshi 1.15.2, RxJava 3.1.12, WorkManager 2.12.0, Tink 1.24.0, stream-webrtc 1.3.10, Glide 5.0.10, Media3 1.11.1, Gradle 9.9.4 / AGP 9.5.3 |
| **Web & Social (`site/`)** | Zero-dependency static HTML/CSS/JS + vanilla ES module SPA (`site/social/`) with STOMP 1.2 + polling fallback, deployed on Vercel (`nexachat.io.vn`) |
| **Desktop (`desktop/`)** | Electron 45.7.0, `electron-builder` 26.18.0, context-isolated preload, strict origin/permission allowlists, loopback Google OAuth (`macOS` `.dmg`/`.zip`, `Windows` `.exe`, `Linux` `.AppImage`) |
| **Admin Console (`admin-web/`)** | React 18.3, TypeScript 5.9, Vite 7.3.8, React Router 7.18, ESLint 9, Vitest 5.1.2, Playwright 1.66 (compiled bundle served at `nexachat.io.vn/admin/`) |

## Quick start

### Prerequisites

| Tool | Requirement |
|---|---|
| JDK | 21 (`server/pom.xml`, `android/app/build.gradle`) |
| Maven | 3.9+ (system `mvn`; there is no `server/mvnw`) |
| Docker | recent, for PostgreSQL 16 and the app image |
| Android SDK | compileSdk 37, targetSdk 36, minSdk 26 |
| Node.js | ^22.22.2 / ^24.15.0 / >=26 (for `desktop/`, `admin-web/`, `tools/site-tests`, `tools/firebase-rules`) |

### Server

```bash
cp .env.example .env          # set DATABASE_PASSWORD and JWT_SECRET
docker compose up -d db app   # builds the server image on first run
curl http://localhost:8080/actuator/health   # -> {"status":"UP"}
```

The Compose file reads every setting from `.env`; required keys are
`DATABASE_URL`, `DATABASE_USER`, `DATABASE_PASSWORD` and `JWT_SECRET`. All
optional variables (mail, FCM, Firebase, storage, AI providers, retention
jobs) are listed by name in [`.env.example`](.env.example) and explained in
[docs/operations/operations.md](docs/operations/operations.md).

Optional demo data (re-runnable; demo accounts use `password123`):

```bash
docker compose exec -T db psql -U nexachat -d nexachat < demo/seed.sql
```

For development, run the database in Compose and the app on the host:

```bash
docker compose up -d db          # PostgreSQL on localhost:5433
cd server && mvn spring-boot:run # Flyway migrates on first boot
```

### Android, Desktop & Admin Console

1. **Android:** Create `android/local.properties` (gitignored) with your SDK path and API host (`API_BASE_URL=http://10.0.2.2:8080` for emulator, or your LAN IP for a physical phone), then build:

   ```bash
   cd android
   ./gradlew assembleDebug
   adb install app/build/outputs/apk/debug/app-debug.apk
   ```

   Release APKs/AABs also package the hand-authored ART profiles in
   `android/app/src/main/baselineProfiles/` (`assets/dexopt/baseline.prof` in
   APKs); see [docs/release/android-release.md](docs/release/android-release.md).

2. **Desktop (Electron):**

   ```bash
   cd desktop && npm ci && npm start
   ```

3. **Admin Console:**

   ```bash
   cd admin-web && npm ci && npm run dev
   ```

Pre-built signed APKs and Desktop installers: [nexachat.io.vn/download.html](https://nexachat.io.vn/download.html)
or [GitHub Releases](https://github.com/JasonTM17/Nexachat_AppJ/releases).

## Tests and quality gates

```bash
cd server && mvn verify                          # unit + PostgreSQL integration tests (*IT)
cd android && ./gradlew testDirectDebugUnitTest testPlayDebugUnitTest lintDirectDebug lintPlayDebug assembleDebug
python tools/checks/check-markdown-links.py      # relative doc links
python tools/checks/check-api-contract.py        # controller routes vs api-contract.md
python tools/checks/check-android-strings.py     # Vi/En resource parity
python tools/checks/check-android-a11y.py        # Android layout accessibility scan
python site/check.py                             # static site & CSP checks
cd tools/site-tests && npm test                  # site & Social JS unit tests
cd desktop && npm test                           # Electron security & OAuth tests
cd tools/firebase-rules && npm test              # RTDB rules contract (local emulator)
cd admin-web && npm run lint && npm run typecheck && npm test && npm run build && npm run e2e
```

Integration tests (`*IT`) need a real PostgreSQL — locally the Compose database
on `localhost:5433`, or `IT_DB_URL`/`IT_DB_USER`/`IT_DB_PASSWORD` otherwise; see
[docs/quality/testing.md](docs/quality/testing.md). CI (`.github/workflows/ci.yml`)
runs all server, Android, repo-hygiene, site, Firebase rules, admin-web, desktop,
and secret-scan checks on every PR and push to `main`/`develop`; a green `main`
build also publishes all 3 container images (`nexachat-server`, `nexachat-web`,
`nexachat-admin`) to `ghcr.io`.

### Container Images (GitHub Packages)

| Package | Image | Purpose |
|---|---|---|
| `nexachat-server` | `ghcr.io/jasontm17/nexachat_appj/nexachat-server:latest` | Spring Boot 4 / Java 21 API & STOMP server (`server/Dockerfile`) |
| `nexachat-web` | `ghcr.io/jasontm17/nexachat_appj/nexachat-web:latest` | Static site, Web Social/Messenger SPA, and `/admin/` bundle (`deploy/docker/web.Dockerfile`) |
| `nexachat-admin` | `ghcr.io/jasontm17/nexachat_appj/nexachat-admin:latest` | Standalone Staff Admin Console (`deploy/docker/admin.Dockerfile`) |

## Release

Pushing a release tag (`v*`) on `main` triggers `Android APK Release`
(`.github/workflows/android-release.yml`) and `Desktop Release`
(`.github/workflows/desktop-release.yml`), producing signed Android APKs/AABs
verified against [`site/.well-known/assetlinks.json`](site/.well-known/assetlinks.json)
alongside macOS, Windows, and Linux Desktop installers and `.sha256` checksums.
Follow the [release checklist](docs/release/release-checklist.md).

## Repository layout

```text
server/    Spring Boot modular monolith (REST /api/v1 + STOMP /ws)
  src/main/java/com/nexachat/{auth,user,contact,conversation,message,attachment,
    retention,presence,call,summary,notification,rag,reminder,poll,label,invite,
    archive,observability,ops,recovery,google,mail,firebase,e2ee,ws,admin,common,config}/
  src/main/resources/db/migration/   Flyway V1-V108 (V21/V23 reserved)
android/   Java 21 app (XML Views, Fragments, ViewBinding, RxJava 3)
  app/src/main/java/com/nexachat/
    core/      auth · common · crypto · database (Room) · media · network · realtime · storage · ui
    data/      repositories (Room write-through, outbox, resync)
    di/        Hilt modules
    call/      call core, media engine, service, UI
    summary/   AI summary repository + ViewModel layer
    feature/   auth · chat · contacts · group · inbox · archive · ask · invite · label · poll
               · reminder · groupboard · media · profile · splash · summary · encryption · ui
  gradle/libs.versions.toml          dependency version catalog
site/      static site & Web Social/Messenger SPA (Vercel: landing, download, social, admin, assetlinks)
desktop/   Electron 45 cross-platform Desktop wrapper (loopback Google OAuth, hardened preload)
admin-web/ React + TypeScript staff Admin Console source (builds into site/admin/)
deploy/    Dockerfiles & Nginx configs for web/admin GHCR images (deploy/docker/)
docs/      audience-grouped documentation — index: docs/README.md
demo/      seed.sql + LAN bootstrap scripts
tools/     checks/ release/ ops/ backup/ e2e/ gif/ firebase-rules/ site-tests/ rag-eval/ …
.github/   workflows/ci.yml, android-release.yml, desktop-release.yml, keep-warm.yml, publish-release.yml
```

## Documentation

[docs/README.md](docs/README.md) indexes everything by audience. Key entry points:
[architecture](docs/architecture/architecture.md) ·
[API contract](docs/architecture/api-contract.md) ·
[WebSocket protocol](docs/architecture/websocket-protocol.md) ·
[Social API](docs/architecture/social-api.md) ·
[E2EE](docs/architecture/e2ee.md) ·
[calls](docs/architecture/calls.md) ·
[AI summary](docs/architecture/ai-summary.md) ·
[RAG](docs/architecture/rag.md) ·
[AI translation](docs/architecture/ai-translation.md) ·
[operations](docs/operations/operations.md) ·
[security notes](docs/quality/security.md) ·
[known limitations](docs/quality/known-limitations.md) ·
[design notes](docs/design/design-notes.md) ·
[CHANGELOG](CHANGELOG.md).

## Security & Contributing

- Supported versions and vulnerability reporting: [SECURITY.md](SECURITY.md).
- Setup, tests, branching and PR rules: [CONTRIBUTING.md](CONTRIBUTING.md).
  Never commit secrets, keystores, `.env*` or `local.properties`.

## License

[MIT](LICENSE).

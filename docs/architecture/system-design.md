# System Design & Architecture Visual Reference

This document brings together NexaChat's publish-grade system diagrams (generated via `ak:tech-graph` as crisp vector SVGs and 1920px PNGs) alongside interactive Mermaid v11 protocol flows. All figures reflect the current `v1.2.127` architecture: 42 Java packages under `server/src/main/java/com/nexachat/`, 106 Flyway migrations (`V1–V108`, `V21`/`V23` reserved), 490 API routes, and 6 localized languages (`vi`, `en`, `ja`, `ko`, `zh`, `es`).

For detailed prose specifications, see [architecture.md](architecture.md), [api-contract.md](api-contract.md), [websocket-protocol.md](websocket-protocol.md), [e2ee.md](e2ee.md), [calls.md](calls.md), and [rag.md](rag.md).

---

## 1. End-to-End System Architecture

[![NexaChat End-to-End System Architecture](../media/diagrams/01-system-architecture.png)](../media/diagrams/01-system-architecture.svg)

*Vector source: [01-system-architecture.svg](../media/diagrams/01-system-architecture.svg) · Raster: [01-system-architecture.png](../media/diagrams/01-system-architecture.png)*

- **Clients:** Android native (`android/`, Java 21, Room v24, Hilt, WorkManager, stream-webrtc), Web Social & Messenger SPA (`site/social/`, zero-build ES modules on Vercel), Electron 45 Desktop (`desktop/`, hardened preload + loopback Google OAuth), and Staff Admin Console (`admin-web/`, React 18 + Vite at `/admin/`).
- **Unified Enforcement Layer:** Both REST (`/api/v1/*`, `/api/social/v1/*` via proxy rewrites) and STOMP (`/ws`) converge on the same Spring Boot 4 service layer, rate limiters (`bucket4j`), and security context.
- **Data & Optional Integrations:** PostgreSQL 16 (`Flyway V1–V108`), pluggable object storage (local volume, S3-compatible, or Azure Blob), optional Firebase (`FCM` push & RTDB ephemeral presence bridge), and optional consent-gated AI providers.

---

## 2. Realtime Messaging, Sync & Notification Flow

[![NexaChat Realtime Messaging Flow](../media/diagrams/02-realtime-messaging-flow.png)](../media/diagrams/02-realtime-messaging-flow.svg)

*Vector source: [02-realtime-messaging-flow.svg](../media/diagrams/02-realtime-messaging-flow.svg) · Raster: [02-realtime-messaging-flow.png](../media/diagrams/02-realtime-messaging-flow.png)*

- **Commit-before-broadcast:** `SimpleBroker` events (`MESSAGE_*`, `RECEIPTS`, `TYPING`, `PRESENCE`) are dispatched strictly `AFTER_COMMIT`, so clients never observe uncommitted rows.
- **Dual fan-out & deduplication:** Conversation topics handle active thread subscribers while per-user inbox queues update badge counts and previews; Android clients reconcile missed events via delta sync v2 cursors.
- **Fallback resilience:** Web Social supports STOMP 1.2 with automatic HTTP polling fallback; Android persists sends in a Room outbox drained by WorkManager.

---

## 3. E2EE Messaging & Call E2EE v1 Architecture

[![NexaChat E2EE and Call E2EE v1 Architecture](../media/diagrams/03-e2ee-calls-architecture.png)](../media/diagrams/03-e2ee-calls-architecture.svg)

*Vector source: [03-e2ee-calls-architecture.svg](../media/diagrams/03-e2ee-calls-architecture.svg) · Raster: [03-e2ee-calls-architecture.png](../media/diagrams/03-e2ee-calls-architecture.png)*

- **Direct-chat E2EE (opt-in v1):** On-device X25519 key agreement and AES-256-GCM encryption; the server relays and stores ciphertext only. See [e2ee.md](e2ee.md).
- **Call E2EE v1:** Ephemeral per-call P-256 ECDH exchange, HKDF-derived media keys, AES-256-GCM frame encryption (Web Insertable Streams / Android native `FrameCryptor`), and a Short Authentication String (SAS) for human verification. See [calls.md](calls.md).

---

## 4. AI Summary, RAG ("Ask this chat") & Translation Pipeline

[![NexaChat AI RAG Pipeline](../media/diagrams/04-ai-rag-pipeline.png)](../media/diagrams/04-ai-rag-pipeline.svg)

*Vector source: [04-ai-rag-pipeline.svg](../media/diagrams/04-ai-rag-pipeline.svg) · Raster: [04-ai-rag-pipeline.png](../media/diagrams/04-ai-rag-pipeline.png)*

- **Consent-gated by default:** AI features (Summary, Ask this chat, Translation) require explicit user opt-in and respect E2EE boundaries.
- **Hybrid retrieval with offline fallback:** PostgreSQL lexical/trigram retrieval combines with optional embeddings and reranking; validated message citations link every generated claim back to source messages. See [ai-summary.md](ai-summary.md), [rag.md](rag.md), and [ai-translation.md](ai-translation.md).

---

## 5. CI/CD, GitHub Packages & Cloud Production Topology

[![NexaChat CI/CD and Cloud Topology](../media/diagrams/05-cicd-cloud-topology.png)](../media/diagrams/05-cicd-cloud-topology.svg)

*Vector source: [05-cicd-cloud-topology.svg](../media/diagrams/05-cicd-cloud-topology.svg) · Raster: [05-cicd-cloud-topology.png](../media/diagrams/05-cicd-cloud-topology.png)*

- **3 GHCR Container Packages:** Green builds on `main` publish `nexachat-server`, `nexachat-web`, and `nexachat-admin` to GitHub Container Registry (`ghcr.io/jasontm17/nexachat_appj/*`). Native Android (`.apk`/`.aab`) and Desktop (`.exe`/`.dmg`/`.AppImage`) binaries are distributed via GitHub Releases.
- **Cost-optimized Primary Cloud:** Azure VM `Standard_B2ats_v2` (`104.208.81.127`, `eastasia`) on `Standard_LRS (S4)` disk with `zram` swap, low-IO sysctl tuning, and capped journald — backed by managed PostgreSQL and Azure Blob Storage, with Render Free as manual failover. See [deploy-azure.md](../operations/deploy-azure.md) and [production-runbook.md](../operations/production-runbook.md).

---

## 6. Core PostgreSQL Schema (ER Diagram)

[![NexaChat Core ER Schema](../media/diagrams/06-er-core-schema.png)](../media/diagrams/06-er-core-schema.svg)

*Vector source: [06-er-core-schema.svg](../media/diagrams/06-er-core-schema.svg) · Raster: [06-er-core-schema.png](../media/diagrams/06-er-core-schema.png)*

Highlights core relationships across accounts/auth, messaging/conversations, contacts/groups, 24h notes, streaks, public feed posts/images/videos, E2EE device keys, bots, and notification preferences across Flyway migrations `V1–V108`.

---

## 7. Interactive Protocol Flows (Mermaid v11)

### 7.1 JWT Rotating Refresh Tokens & Replay Detection

```mermaid
sequenceDiagram
    autonumber
    actor Client as Client (Android / Web / Desktop)
    participant API as Spring Boot Auth Controller
    participant DB as PostgreSQL (refresh_tokens)

    Client->>API: POST /api/v1/auth/login (phone/email + password)
    API->>DB: Store refresh token hash + family_id + expiry
    API-->>Client: 200 OK (accessToken JWT + refreshToken RT1)

    Note over Client,API: Normal token rotation
    Client->>API: POST /api/v1/auth/refresh (RT1)
    API->>DB: Lookup RT1 hash (active, unused)
    API->>DB: Mark RT1 rotated, insert RT2 (same family_id)
    API-->>Client: 200 OK (new accessToken + RT2)

    Note over Client,API: Stolen token replay detected
    Client->>API: POST /api/v1/auth/refresh (replayed RT1)
    API->>DB: RT1 already rotated inside family_id
    API->>DB: Revoke entire family_id (RT1, RT2, ...)
    API-->>Client: 401 Unauthorized (session revoked)
```

### 7.2 Zero-Noise Notification Quiet Hours & Opt-In Email Delivery

```mermaid
flowchart TD
    EV["Domain Event (Message / Social / Streak / Notice)"] --> LOAD["Load User Notification Preferences"]
    LOAD --> CH{"Channel Type?"}

    CH -- "Push (FCM / Web Push)" --> MUTE{"Push Mute Active? (1h / 8h / 24h / Off)"}
    MUTE -- "Yes" --> DROP_P["Suppress Push Notification"]
    MUTE -- "No" --> QH{"Quiet Hours Enabled & In Window?"}
    QH -- "Yes" --> DROP_P
    QH -- "No" --> SEND_P["Dispatch FCM / Web Push"]

    CH -- "Email" --> OPT{"User Explicitly Opted In to Email?"}
    OPT -- "No (default)" --> DROP_E["Suppress Email (Zero Noise)"]
    OPT -- "Yes" --> UNSUB["Attach RFC 8058 One-Click List-Unsubscribe Headers"]
    UNSUB --> SEND_E["Send Localized Email (vi / en / ja / ko / zh / es)"]
```

### 7.3 Offline-First Room Outbox & Delta Sync v2 (Android)

```mermaid
stateDiagram-v2
    [*] --> Queued: User sends message (optimistic UI row in Room)
    Queued --> Sending: WorkManager drains outbox (network available)
    Sending --> Sent: Server returns 201 (serverId + seq cursor assigned)
    Sending --> RetryWait: Transient error (timeout / 5xx / offline)
    RetryWait --> Sending: Exponential backoff + connectivity restored
    Sending --> Failed: Permanent error (4xx / blocked / recalled)
    Sent --> Synced: Delta Sync v2 advances conversation cursor
    Failed --> Queued: User taps Retry
    Synced --> [*]
```

---

## 8. Diagram Index & Regeneration Notes

| # | Diagram | Style | Raster | Vector |
|---|---|---|---|---|
| 1 | System Architecture | Flat Icon (`1280×780`) | [PNG](../media/diagrams/01-system-architecture.png) | [SVG](../media/diagrams/01-system-architecture.svg) |
| 2 | Realtime Messaging Flow | Flat Icon (`1200×760`) | [PNG](../media/diagrams/02-realtime-messaging-flow.png) | [SVG](../media/diagrams/02-realtime-messaging-flow.svg) |
| 3 | E2EE & Call E2EE v1 | Dark Terminal (`1200×680`) | [PNG](../media/diagrams/03-e2ee-calls-architecture.png) | [SVG](../media/diagrams/03-e2ee-calls-architecture.svg) |
| 4 | AI / RAG Pipeline | Flat Icon (`1200×640`) | [PNG](../media/diagrams/04-ai-rag-pipeline.png) | [SVG](../media/diagrams/04-ai-rag-pipeline.svg) |
| 5 | CI/CD & Cloud Topology | Flat Icon (`1280×700`) | [PNG](../media/diagrams/05-cicd-cloud-topology.png) | [SVG](../media/diagrams/05-cicd-cloud-topology.svg) |
| 6 | Core PostgreSQL ER Schema | Flat Icon (`1280×780`) | [PNG](../media/diagrams/06-er-core-schema.png) | [SVG](../media/diagrams/06-er-core-schema.svg) |

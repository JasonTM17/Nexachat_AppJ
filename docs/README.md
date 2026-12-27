# NexaChat documentation index

Start here to navigate engineering documentation by audience. The product overview and
quick start remain in [README.md](../README.md).

## Contributors

| Document | Summary |
|---|---|
| [architecture/system-design.md](architecture/system-design.md) | Visual system design reference: 6 publish-grade SVG/PNG architecture diagrams + interactive Mermaid v11 protocol flows. |
| [architecture/architecture.md](architecture/architecture.md) | Modular monolith layout, Flyway migrations, sync cursors, and sequence diagrams. |
| [architecture/bots-slash-commands.md](architecture/bots-slash-commands.md) | Built-in bot usage, installation and slash commands, durable replies and extension constraints. |
| [architecture/botfather-external-bots.md](architecture/botfather-external-bots.md) | Owner-managed external bots, one-time tokens, exact Bot API, polling/webhook delivery, locks and configuration. |
| [architecture/api-contract.md](architecture/api-contract.md) | REST `/api/v1` route inventory, feature matrix, and migration history. |
| [architecture/social-api.md](architecture/social-api.md) | Social feed, short videos, moderation, and Web Messenger proxy endpoints. |
| [architecture/notes.md](architecture/notes.md) | 24-hour Notes data model, visibility audiences, and chat replies. |
| [architecture/streaks.md](architecture/streaks.md) | Chat streaks: data model, day boundary and grace rules, reminder push. |
| [architecture/public-feed.md](architecture/public-feed.md) | Public feed: plaintext posts/comments/reactions, visibility predicate, moderation lifecycle. |
| [architecture/websocket-protocol.md](architecture/websocket-protocol.md) | STOMP destinations, topic/inbox dual fan-out and dedupe, envelopes, delivery guarantees, and rate limits. |
| [architecture/android-sync.md](architecture/android-sync.md) | Android sync v2 checkpoints (Room schema v24), negotiation, and the legacy fallback boundary. |
| [architecture/calls.md](architecture/calls.md) | WebRTC call signaling, STOMP events, and Android call UI. |
| [architecture/e2ee.md](architecture/e2ee.md) | Optional E2EE for direct chats: on-device keys, ciphertext-only storage, and v1 limits. |
| [architecture/firebase-realtime.md](architecture/firebase-realtime.md) | Optional Firebase RTDB presence/typing bridge (STOMP default). |
| [architecture/ai-summary.md](architecture/ai-summary.md) | Conversation catch-up summary engines, consent, and citations. |
| [architecture/rag.md](architecture/rag.md) | “Ask this chat” retrieval, hybrid search, and eval harness. |
| [architecture/ai-translation.md](architecture/ai-translation.md) | RAG-grounded message translation: consent, glossary, cache, and limits. |
| [desktop/README.md](../desktop/README.md) | Electron 45 Desktop client security model, loopback Google OAuth, and packaging. |
| [quality/testing.md](quality/testing.md) | Server/Android test setup, CI gates, E2E scripts, and site checks. |
| [quality/known-limitations.md](quality/known-limitations.md) | Documented trade-offs, free-tier limits, and audit caveats. |
| [design/design-notes.md](design/design-notes.md) | Material 3 tokens and XML layout mapping. |
| [design/stitch/DESIGN.md](design/stitch/DESIGN.md) | Design-system specification for Web Social & UI components. |
| [media/README.md](media/README.md) | Screenshot and GIF walkthrough index across Android, Web, Social, and Admin. |
| [CONTRIBUTING.md](../CONTRIBUTING.md) | JDK 21 build gates, branching, and PR checklist. |

## Operators

| Document | Summary |
|---|---|
| [operations/operations.md](operations/operations.md) | Docker Compose, environment variables, Mailpit, OAuth, and R8 checks. |
| [operations/production-runbook.md](operations/production-runbook.md) | Azure VM primary + Render backup + Azure Database for PostgreSQL Flexible Server/Azure Blob/Vercel production topology, deploy/rollback, logs, and incident playbooks. |
| [operations/deploy-azure.md](operations/deploy-azure.md) | Primary Azure VM rollout/rollback: immutable `sha-<7>` image, health/config-hash checks, proxy trust, `deploy_all.py` pattern. |
| [operations/deploy-render.md](operations/deploy-render.md) | Manual Render Free backup/failover deploy, shared database/storage setup, and the free-tier performance profile. |
| [operations/backup-recovery.md](operations/backup-recovery.md) | Paired PostgreSQL and object-storage backup/local restore (local, S3, Azure Blob; `tools/backup/`), plus the owner-action backup/restore-drill checklist. |
| [operations/free-tier-observability.md](operations/free-tier-observability.md) | Capacity meters, PromQL, scraping-path requirements, and provider monitoring checks. |
| [operations/virtual-threads-evaluation.md](operations/virtual-threads-evaluation.md) | Virtual-thread evaluation for the Render profile: pinning inventory, local benchmark protocol, decision criteria. |
| [operations/domain-and-app-links.md](operations/domain-and-app-links.md) | DNS, Vercel site, App Links, and signing fingerprints. |
| [operations/google-signin-setup.md](operations/google-signin-setup.md) | Google Cloud OAuth clients and Android client IDs. |
| [demo/seed.sql](../demo/seed.sql) | Re-runnable demo accounts and sample conversations. |
| [demo/lan-up.sh](../demo/lan-up.sh) | LAN stack bootstrap (Bash / Git Bash). |
| [site/README.md](../site/README.md) | Static site, web account deletion, and `site/check.py`. |

## Release managers

| Document | Summary |
|---|---|
| [release/release-checklist.md](release/release-checklist.md) | Preconditions, gates, signing, smoke tests, and rollback. |
| [release/android-release.md](release/android-release.md) | GitHub Actions signed APK workflow and keystore secrets. |
| [release/play-store-data-safety.md](release/play-store-data-safety.md) | Play Console Data safety form mapping. |
| [tools/release/README.md](../tools/release/README.md) | Upload keystore setup and `apksigner` verification. |
| [CHANGELOG.md](../CHANGELOG.md) | Keep a Changelog release history. |
| [release-notes/](release-notes/) | Per-tag operator notes (`docs/release-notes/<tag>.md`; tooling reads this path). |

## Security and quality

| Document | Summary |
|---|---|
| [quality/security.md](quality/security.md) | AuthN/Z, storage, rate limits, Google OIDC, OTP, and account deletion. |
| [quality/testing.md](quality/testing.md) | Test databases, Firebase rules tests, and hygiene scripts. |
| [quality/known-limitations.md](quality/known-limitations.md) | Engineering scope boundaries and residual risks. |
| [tools/site-tests/README.md](../tools/site-tests/README.md) | Headless tests for `site/delete-account.js`. |

## Where does X live?

| Question | Location |
|---|---|
| System design diagrams (architecture, ER, E2EE, RAG, CI/CD)? | [architecture/system-design.md](architecture/system-design.md) |
| REST route list and `/api/v1` contract? | [architecture/api-contract.md](architecture/api-contract.md) |
| WebSocket/STOMP destinations? | [architecture/websocket-protocol.md](architecture/websocket-protocol.md) |
| Social feed, notes & short videos? | [architecture/social-api.md](architecture/social-api.md) |
| Environment variables and Docker Compose? | [operations/operations.md](operations/operations.md) |
| Production incident runbook? | [operations/production-runbook.md](operations/production-runbook.md) |
| Deploy or roll back the primary Azure VM API? | [operations/deploy-azure.md](operations/deploy-azure.md) |
| Backup and restore-drill checklist? | [operations/backup-recovery.md](operations/backup-recovery.md) |
| How do I run tests locally? | [quality/testing.md](quality/testing.md) |
| Security model and threat boundaries? | [quality/security.md](quality/security.md) |
| Release checklist before tagging? | [release/release-checklist.md](release/release-checklist.md) |
| Play Store / Data safety disclosures? | [release/play-store-data-safety.md](release/play-store-data-safety.md) |

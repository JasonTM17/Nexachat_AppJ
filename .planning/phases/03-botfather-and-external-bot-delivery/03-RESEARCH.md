# Phase 3: BotFather and external bot delivery - Research

**Researched:** 2026-12-22
**Domain:** Spring/Java/PostgreSQL Bot API, durable external delivery, Android management
**Confidence:** HIGH về nguồn hiện có và official APIs; MEDIUM về thiết kế mới cần tests

<user_constraints>
## User Constraints (from CONTEXT.md)

Nguồn nguyên văn: [VERIFIED: 03-CONTEXT.md]. CONTEXT không có các heading Decisions/Discretion/Deferred Ideas; giữ nguyên section thực tế. Scope/Required behavior/Preservation là ràng buộc; Research decisions là phạm vi được tự quyết. External scope đã thay thế deferral Phase 2.

**Mode:** Autonomous research → plan → execute → review → verification, continuing the user's original GSD request.
**User upgrade:** Register bots and issue owner tokens; configure slash commands; webhook and polling for external bots to receive commands and send replies.

## Scope and authorization

- This user request explicitly adds the external-bot features deferred by Phase 2. Preserve its built-in bots and chat integration while replacing its static identity/installation boundaries with a safe dynamic registry.
- Implement the three requested BotFather capabilities end to end in NexaChat. Use familiar getMe/getUpdates/setWebhook/deleteWebhook/getWebhookInfo/sendMessage/command-management semantics where useful. This is the NexaChat platform with its UUID chat/message identities; do not claim binary compatibility with every Telegram API method or reuse Telegram credentials.
- Deliver authenticated owner APIs and an Android My Bots/BotFather management flow for registration, profile/commands, token rotation/revocation and delivery configuration. Normal conversation Bots management and slash suggestions must discover/use registered bots and current command definitions.
- User authorization covers routine architecture/dependency choices, reversible local implementation, synthetic tests and disposable test infrastructure. No deployment, publishing, PR/push or messages to real third parties are requested.
- Phase 2's two device-UAT groups remain pending and must be retained. Their pending acceptance does not cancel this newly requested upgrade; Phase 3 depends on its implemented source/API, not a fabricated UAT pass.

## Required behavior

1. Human authenticated owners register uniquely named bots and receive a high-entropy bot token once. Tokens authorize only the bot API; they cannot become human JWTs or access arbitrary user APIs. Hash stored tokens, prevent response/log/cache leaks, isolate owners, and support immediate future-request revocation/rotation and bot lifecycle cleanup.
2. Commands are authoritative persistent definitions with bounded count/name/description/usage and validation. Owners configure them; catalog/help/suggestions/routing consume the same current definitions. Built-in definitions/behavior remain available.
3. Eligible slash messages to installed external bots atomically create durable ordered update records with the source message. Do not perform outbound HTTP in the chat transaction. Retry/replay cannot create duplicate updates, and bot replies never recursively create updates.
4. Polling uses bounded long polling, stable monotonic update IDs, offset acknowledgement, limits and retention. Webhook and polling are exclusive per bot; concurrent consumers/mode changes have defined conflict semantics without losing acknowledged state or accepting stale claims.
5. Webhook configuration validates destinations and supports an authentication secret, status/pending/error information, removal and optional pending-update cleanup. Delivery uses bounded timeouts/concurrency, durable leases, retry/backoff and success acknowledgement; failures/restarts preserve unacknowledged updates. At-least-once delivery and consumer idempotency are documented.
6. Outbound webhook HTTP resists SSRF, private/link-local/metadata addresses, DNS rebinding and redirects; TLS verifies the configured public host. Do not introduce a production allow-private bypass. Keep webhook secrets out of logs/catalog; use a documented stable deployment encryption key if persisted recoverable credentials require one.
7. External sendMessage writes identifiable ordinary bot TEXT messages through the existing ordering/history/inbox/realtime transaction, with bounded content, idempotency and valid reply references. Enforce current installation, bot activity, conversation/E2EE/block/privacy and source eligibility; do not grant human membership/read/streak credit or arbitrary history access.
8. Pending updates and replies cannot disclose suppressed/encrypted/expired/recalled or otherwise ineligible content after a policy/install change. Define admission/claim/commit boundaries and prove concurrency schedules rather than claiming impossible recall of already delivered bytes.
9. Android preserves confirmed owner/conversation/session/request state, shows typed errors/loading/empty/retry, and reveals/copies fresh tokens without saving them to Room/preferences/restorable state or logging. Add only phase-owned EN/VI strings, current theme/touch targets and both orientation integration where changed.

## Research decisions to resolve

- Minimal stable owner/bot API routes, DTOs and error/credential envelopes; exact update and reply fields for external SDK examples.
- Dynamic identity schema/constraints/migrations and every existing auth/human-relationship/message caller that must stop relying on fixed built-in IDs.
- Command routing/ambiguity with mixed built-in/external installations and discovery bounds/search as the registry grows.
- Token mutation/send/poll/webhook lock order; queue retention and current-policy revalidation; mode switching/lease fencing and restart/retry behavior.
- Existing Java/Spring HTTP/crypto/scheduling primitives versus a small justified dependency for securely pinned HTTPS webhook delivery.
- Owner UI placement, command editor validation, one-time token handling and minimal additions to conversation bot discovery.

## Preservation and verification

- Branch: `codex/botfather-external-bots`, based on implemented Phase 2. Do not switch branches during planning/execution or rewrite prior phase records.
- Initial user changes remain in E2EE Java/tests, EN/VI strings, `.env.example`, Docker/README/docs plus two untracked E2EE files. Baselines are in `%TEMP%/nexachat-botfather-baseline-01a29cc3`; stage only phase-owned hunks in shared files. Root owns selective shared-file staging and shared GSD metadata.
- `workflow.use_worktrees=false`: executors run sequentially in the main checkout; do not create temporary worktrees. Prior cleanup was rejected by automatic approval review; preserve its recovery sentinel/branch/directory without retrying deletion.
- Verify owner isolation/credential boundaries, real PostgreSQL registration/install/update/send/retry/offset/mode/lease and policy races, webhook delivery/failure/retry with synthetic endpoints, URL/DNS/redirect guards and Android lifecycle/token/command behavior. Use bounded JVM forks from Phase 2 to avoid its native-memory exhaustion.
- Java 23, existing Maven/Gradle and `D:\Android\Sdk` are available. No device/emulator/AVD is currently connected; record runtime UI acceptance limits accurately without manufacturing a passed gate.
- Deliver runnable polling and webhook examples, API/configuration/extension/testing docs, research, checked plans, atomic commits, summaries, independent reviews and goal verification. Stop optional test expansion after meaningful scoped gates pass.
</user_constraints>

## Orchestrator resolution — API compatibility

Preserve the existing GET /api/v1/bots array and ConversationBotsDto fields. Add paginated discovery at /api/v1/bots/discover. Conversation state retains all installed dynamic bots plus builtin profiles, so legacy clients can still enable builtins. New UI filters installed items for suggestions and merges discover pages by UUID. This supersedes the original page-on-/bots recommendation; UI-SPEC uses the resolved route.

## Revision 2 — Planning decisions RESOLVED (2026-12-22)

Authority: `03-API-SPEC.md` and final `03-01..03-19-PLAN.md`. Older package/cache observations are historical evidence, not the selected implementation. All four Open Questions below are resolved design/disposition decisions; compile/runtime gates remain future and unrun.

- **Dependency RESOLVED:** choose HttpClient5 **5.6.6** with coordinated HttpCore5 + HttpCore5-h2 **5.4.4**, matching client5.6.6 parent POM. Keep Spring Boot unchanged. Read-only Apache official RELEASE_NOTES and Maven Central POM were retrieved; OSV queries for selected versions returned {} on2026-12-22. Oldclient5.5.2 has CVE-2026-64607(classic connection leak, fixed5.6.3) and CVE-2026-71290(async hostname verification, fixed5.6.4). Oldcore5.3.6 has CVE-2026-54399(header parser DoS, fixed5.4.3). Apache notes confirm client5.6.3 resource fix,5.6.4 asyncTLS fix and core5.4.3 header limits. Selected-version OSV response is not malware proof; future exact dependency tree/compile/transport tests belong03-08/10. slopcheck45=version-count/no-repo adapter caveat remains.
- **Schema/locks RESOLVED:** V49 creates all real registry/delivery/queue/epoch tables before owner DTOs04; no owner fabricated queue count or V50 dependency. Canonical order sorted User parents→sender advisory→sorted bot rows→conversation→messages→updates; bot counter lock held through source commit. This supersedes older C→bot sketches. Strict proxied MessageService.sendStrictAdmission then existing send fallback, max2 attempts total; internal group REQUIRED atomicity preserved.
- **Commands RESOLVED:** only owner PUT commands/BotAPI setMyCommands raw UTF8 JSON≤512KiB(524288bytes), including whitespace/escaping, max100 rows with description256/suffix128 Unicode codepoints; worst-case fully escaped supplementary rows need more than256KiB. General source/webhook64KiB unchanged. Server/Android full literal UTF8+fully escaped maximum cases specified.
- **Secret editor RESOLVED:** state12/native15 explicitly disable saved text/freezesText/save-from-parent/autofill/suggestions, own secure-window lease before secret bind, clear editor/draft/request on background/destroy/session/success/failure while preserving nonsecret failed-save draft.
- **Physical scope RESOLVED:**19 sequential plans, each2 tasks/≤14 unique files, logical groups01–04/05–07/08–10/11–13/14–17/18–19. Exact paths and bounded human-writer table in API-SPEC. No extra implementation scope dropped.
- **Poll example RESOLVED:** ACK advances completed ascending returned prefix, allowing omitted TTL/DROPPED numeric gaps; never ACK a returned unprocessed row. Gap/lost-response/restart cases in19.

Read-only sources:
- https://hc.apache.org/security.html — official security model; applications validate hostile input/resource bounds.
- https://raw.githubusercontent.com/apache/httpcomponents-client/rel/v5.6.6/RELEASE_NOTES.txt — official5.6.6/5.6.4/5.6.3 release notes.
- https://raw.githubusercontent.com/apache/httpcomponents-core/rel/v5.4.4/RELEASE_NOTES.txt — official5.4.4/5.4.3 header changes.
- https://repo.maven.apache.org/maven2/org/apache/httpcomponents/client5/httpclient5-parent/5.6.6/httpclient5-parent-5.6.6.pom — httpcore.version5.4.4.
- https://api.osv.dev/v1/query — Maven package/version queries for client5.5.2/5.6.6,core5.3.6/5.4.4,core-h2 5.4.4. Selected versions {} at read time.
- Apache archived advisory thread retrieval timed out; client5.5.x/security.html returned404. These failed reads are not claimed successful; official tagged release notes and OSV provide recorded disposition.

## Summary

Phase 2 có source/reply transaction và normal chat transport, nhưng BotCatalog, V47/V48 và human relationship writers nhận diện đúng hai UUID. Phase 3 cần registry bền vững và loại tài khoản bot ở cả DB/auth/public writers trước khi mở registration. Giữ Spring Boot 3.5.16, target Java 21 / runtime 23, PostgreSQL/Flyway/JdbcTemplate và Android Java/Retrofit/LiveData hiện có. [VERIFIED: server/pom.xml; BotCatalog; V47/V48; Android version catalog]

Telegram xác nhận polling/webhook loại trừ nhau, offset cao hơn update_id ACKs, limit 1–100, retention tối đa 24h, HTTPS webhook POST JSON/retry khi khác 2xx. BotFather quản lý name/token/commands; command list là metadata gợi ý, không phải ACL của external handler. NexaChat dùng ngữ nghĩa quen thuộc với UUID/header riêng, không claim Telegram wire compatibility. [CITED: https://core.telegram.org/bots/api#getting-updates; #getupdates; #setwebhook; https://core.telegram.org/bots/features#botfather; #commands]

**Primary recommendation (RESOLVED):** dynamic registry/account_kind, owner/current-token isolated chain, source/update atomic, held per-bot ID lock, durable poll/webhook generations and current source/privacy, restricted normal replies.19 sequential bounded plans; real PostgreSQL/synthetic HTTPS/scoped Android gates are future validation.

**Provenance:** [VERIFIED: path/tool] = quan sát session; [CITED: URL] = official docs đã đọc; [ĐỀ XUẤT] = quyết định thiết kế được CONTEXT cho phép, không là platform fact; mọi quota/timeout là đề xuất NexaChat. [ASSUMED] dành cho factual hypothesis chưa kiểm chứng; không có giả thuyết đó khóa kế hoạch. Tất cả route/schema/code sketch mới dưới đây thuộc [ĐỀ XUẤT] trừ khi cited riêng.

## Architectural Responsibility Map

| Capability | Primary Tier | Secondary Tier | Rationale |
|---|---|---|---|
| Owner registration/profile/commands/token | API / Backend | Database | Owner authorization và mutations transactional. [ĐỀ XUẤT] |
| Bot identity/human boundaries | Database / Storage | API / Backend | SQL chống direct writes; human caller/auth guard cùng semantics. [ĐỀ XUẤT; VERIFIED: V47/V48] |
| Routing/source admission | API / Backend | Database | MessageService owns newly-created source transaction. [VERIFIED: MessageService.send] |
| Queue/ACK/leases/generations | Database / Storage | API / Backend | Multi-instance/restart state không ở memory singleton. [ĐỀ XUẤT] |
| Poll/webhook publication | API / Backend | Database | Fresh source/owner/install/privacy selection. [ĐỀ XUẤT] |
| Webhook HTTP | API / Backend worker | Public HTTPS receiver | No outbound I/O in source transaction. [ĐỀ XUẤT; CITED: api#setwebhook] |
| Bot reply transport | API / Backend MessageService | Database + realtime | Existing ordering/history/inbox/AFTER_COMMIT events. [VERIFIED: MessageService; MessageBroadcastListener] |
| My Bots/discovery/composer | Browser / Client (native Android) | API / Backend | Confirmed scoped LiveData; server remains authoritative. [VERIFIED: BotsViewModel; SlashCommandRules] |

<phase_requirements>
## Phase Requirements

Mô tả nguyên văn từ REQUIREMENTS; research support là thiết kế bên dưới. [VERIFIED: .planning/REQUIREMENTS.md]

| ID | Description | Research Support |
|---|---|---|
| BF-01 | Human owners register uniquely named dynamic bots with persistent profiles and receive high-entropy one-time bot credentials; owner access is isolated. | Registry/type/owner DTO/unique registration. |
| BF-02 | Bot tokens are hashed, bot-API-only and non-cacheable; owners rotate/revoke tokens and remove bots with current-credential and lifecycle enforcement. | Dedicated chain/hash-only/current generation/one-time response. |
| BF-03 | Owners configure validated persistent slash commands; dynamic catalog/help/suggestions/routing use the same current definitions and preserve built-ins. | Shared DB commands, dynamic discovery, external qualified unknown. |
| BF-04 | Eligible installed-bot commands atomically enqueue durable ordered updates with source messages; retries/recursion/visibility changes are enforced. | Source atomicity, unique source/bot, per-bot IDs/revision/install epoch. |
| BF-05 | External bots poll with bounded timeout/limits, monotonic IDs, offset acknowledgement and exclusive-consumer/mode semantics. | Durable exclusive request lease, offset ACK/async bounded wait. |
| BF-06 | Webhook configuration/status/removal and optional queue cleanup work; durable fenced leases, retries/backoff and bounded secure public HTTPS delivery handle failures/restarts. | Claim/revalidation/HTTP/fenced ACK, secure DNS/TLS, encrypted secret. |
| BF-07 | Bot sendMessage creates attributed durable normal chat replies with idempotency, valid references, current installation/privacy/E2EE guards and no human roster/read/streak privileges. | Source capability/shared writer/current guards/fingerprint. |
| BF-08 | Android My Bots manages registration, fresh token handling, commands and delivery; conversation discovery/help/slash uses dynamic metadata with EN/VI and lifecycle fences. | Owner VM/nonpersistent secret event/bounded installed set + paginated discovery. |
| BF-09 | Focused unit/PostgreSQL/webhook/Android regression gates, runnable external polling/webhook examples, API/configuration/testing docs and complete GSD evidence are delivered. |19 sequential plans, focused tests/examples/docs/current APK/pending device gate. |
</phase_requirements>

## Project Constraints (from AGENTS.md)

Không tìm thấy workspace AGENTS.md hoặc project .codex/skills/.agents/skills; không có graph.json. Init phase-op xác nhận phase_dir đúng, padded_phase03, commit_docs=true. Researcher chỉ ghi file này, không commit/install/source/test changes/start services; root quản selective shared files/GSD. [VERIFIED: rg/Get-ChildItem; init.phase-op; task instruction]

nyquist_validation=false nên không có Validation Architecture. security_enforcement vắng nên enabled. use_worktrees=false, executors tuần tự/main checkout; giữ prior user changes/baselines/cleanup recovery và Phase2 pending UAT. [VERIFIED: .planning/config.json; CONTEXT/STATE]

## Standard Stack

### Core

| Library/runtime | Version | Purpose | Why/Provenance |
|---|---|---|---|
| Java |23 runtime /21 target | Crypto/time/concurrency | Existing runtime and target. [VERIFIED: java -version; pom] |
| Spring Boot/Security |3.5.16 /6.5.11 BOM | MVC/transactions/isolated chains | Giữ project pins. [VERIFIED: pom; local Boot BOM] |
| PostgreSQL JDBC/Flyway |42.7.12 /11.13.3 | Queue/constraints/migrations | Existing deps. [VERIFIED: pom] |
| JdbcTemplate + JPA |Boot-managed | Explicit locks/queue + existing entities | BotService/MessageRepository/UserRepository patterns. [VERIFIED] |
| Retrofit/OkHttp/Moshi |2.11.0 /4.12.0 /1.15.1 | Android API/DTO | Existing authenticated client. [VERIFIED: android/gradle/libs.versions.toml] |
| Lifecycle/Hilt |2.8.7 /2.52 | ViewModel/LiveData/DI | Existing scoped state. [VERIFIED: catalog; BotsViewModel] |

### Supporting

| Library | Version | Purpose | When to Use |
|---|---|---|---|
| org.apache.httpcomponents.client5:httpclient5 **[WARNING: slopcheck flagged as suspicious — verify before using.]** |5.5.2 Boot-managed | Custom DNS resolver + original-host TLS + redirect/retry control | One direct Maven dependency in webhook plan; targeted source/advisory/compatibility verification. [CITED: Apache API links below; VERIFIED: BOM/Maven Central] |
| JUnit Jupiter/Testcontainers |5.12.2 BOM /1.21.4 | Unit / real PostgreSQL IT | Existing framework, no new test package. [VERIFIED: BOM/pom/FeatureItSupport] |
| JDK HttpsServer |JDK jdk.httpserver | Synthetic HTTPS receiver | Test-only certificate/address/trust injection. [ĐỀ XUẤT] |

**Installation:** add direct Maven HttpClient5 coordinate using Boot BOM; no npm/pip packages. Verify targeted client/core dependency tree (BOM core 5.3.6). [ĐỀ XUẤT; VERIFIED: local BOM]

**Version verification:** Maven Central5.5.2 artifact/source/Javadoc/POM publish2025-12-16; metadata 2026-12-16 says latest 5.7; 5.6.6 published 2026-12-07. Recommendation deliberately BOM-managed 5.5.2, not “latest”; before webhook merge perform targeted advisories/compatibility check and coordinated client/core patch if warranted, no framework upgrade. [VERIFIED: https://repo.maven.apache.org/maven2/org/apache/httpcomponents/client5/httpclient5/maven-metadata.xml; /5.5.2/; /5.6.6/; BOM]

### Alternatives Considered

| Instead of | Could Use | Tradeoff |
|---|---|---|
| HttpClient5 |JDK HttpClient/RestClient JDK backend | Public Builder21 method inventory has timeout/proxy/redirect, no custom DNS resolver found; resolve-before-request alone does not pin connection. [VERIFIED: Oracle Builder docs; ĐỀ XUẤT] |
| HttpClient5 |SSLSocket/custom HTTP | Can design pinned TLS, but must own HTTP framing/chunking/limits/cancellation; use mature transport. [ĐỀ XUẤT] |
| PostgreSQL queue |Broker/Redis | Extra service + source→queue atomicity complexity; use existing DB. [ĐỀ XUẤT] |

## Package Legitimacy Audit

No install performed. Existing slopcheck CLI install can install packages and lacks --json; invoked same read-only check_maven/analyze library functions instead. [VERIFIED: slopcheck --help; inspected installed source; result]

| Package | Registry | Age | Downloads | Source Repo | slopcheck | Disposition |
|---|---|---|---|---|---|---|
| org.apache.httpcomponents.client5:httpclient5 |Maven Central |5.5.2 published 2025-12-16; first age not inferred |Unknown; checker45 is **version count** |https://github.com/apache/httpcomponents-client; Apache official docs |SUS GHOST_TOWN/NO_REPO |Keep warning; focused official-source/advisory/compatibility gate before dependency. |

Maven adapter sets versionCount as downloads and repo_url=None: “45 downloads/no source repo” is not verified popularity/provenance. Official Apache docs + Central validate actual artifact; retain SUS evidence rather than hiding it. [VERIFIED: slopcheck.check_maven source/result; CITED: https://hc.apache.org/httpcomponents-client-5.5.x/index.html]

**Removed [SLOP]:** none. **Flagged [SUS]:** HttpClient5. Default package protocol asks human-verify for unresolved SUS; CONTEXT explicitly authorizes routine dependencies, so planner resolves this measurement false positive by documented official-source verification/review without asking permission again. If new actual unresolved risk appears, keep checkpoint. No “VERIFIED npm registry” tag for Maven. [ĐỀ XUẤT theo CONTEXT]

## Architecture Patterns

### System Architecture Diagram

```mermaid
flowchart TD
 O[Owner JWT / My Bots] --> R[Owner registry/commands/token mutation]
 R --> DB[(PostgreSQL registry/queue/leases)]
 H[Human TEXT command] --> M[MessageService source transaction]
 M --> E{Current eligible source/install?}
 E -->|No| N[Normal source only]
 E -->|Built-in| B[Bounded handler + internal message writer]
 E -->|External| Q[Atomic source/update + ordered per-bot ID]
 Q --> DB
 T[Opaque bot token header] --> A[Isolated Bot API/current credential guard]
 A --> P{Mode}
 P -->|Poll| L[Exclusive lease + fresh JSON selection]
 P -->|Webhook| C[Public HTTPS config/encrypted secret]
 DB --> W[Claim + fresh publication admission]
 W --> D[Validated DNS pin + original-host TLS]
 D --> X[External receiver/dedup update_id]
 X --> F[Fenced ACK or durable retry]
 F --> DB
 A --> S[sendMessage/current source capability]
 S --> B
 B --> MSG[(Normal messages/history/inbox)]
 MSG --> EV[AFTER_COMMIT realtime/push]
```

[ĐỀ XUẤT; VERIFIED: source transaction and AFTER_COMMIT anchors]

### Component Responsibilities / Closest Analogues

Existing paths inspected; new names are planned ownership, not already present. [VERIFIED: named files]

| Responsibility | Existing analogue → planned component |
|---|---|
| Registry/owner DTO/API |bot/BotCatalog/BotService/BotController → BotRegistryService, BotOwnerService/Controller, bot/dto |
| Credential chain/current generation |SecurityConfig/Headers/JwtAuthFilter → bot/security/BotAuthFilter, BotPrincipal, BotCredentialService |
| Identity/human boundaries |User/UserRepository, DirectConversationCreator, GroupService, V47/V48 → account_kind, V49, human caller guards |
| Routing/source/update |BotCommands/MessageService → BotCommandRouter, BotUpdateService/Repository |
| Restricted normal bot output |private MessageService.postBotReply → shared internal writer + sendExternalBotMessage |
| Poll API |new BotApiController/BotPollingService → durable lease + DeferredResult |
| Webhook |new BotWebhookService/Worker/Transport/SecretCipher/BotDeliveryProperties |
| Android owner state |BotsViewModel/RetrofitBotRepository patterns → feature/bot/owner API/DTO/Repository/VM |
| Native UI |ProfileFragment/nav_main/NexaBottomSheetFragment → MyBotsFragment/BotManageFragment/fresh-token sheet |
| Conversation discovery |BotsBottomSheetFragment/BotsViewModel/ConversationBotsDto/SlashCommandRules → separate discovery pages + complete installed state |
| Tests |BotTestSupport/FeatureItSupport/BotFlowIT/BotConcurrencyIT → phase-owned focused classes |
| Docs/examples |docs/architecture/bots-slash-commands.md + quality/testing.md → root selective staging + Python stdlib examples |

Recommended new subfolders: server bot/security, bot/delivery, bot/dto; Android feature/bot/owner. Keep source/message transaction ownership in MessageService, HTTP ownership in worker. [ĐỀ XUẤT]

### Schema / Additive Migrations

1. **V49:** users.account_kind NOT NULL default HUMAN, enum/check HUMAN/BOT; backfill two exact built-in IDs. Preserve human sign-in-anchor formula; BOT must suspended_at NOT NULL, all phone/email/password/email_verified NULL, role USER, presence/seen false. account_kind immutable after creation except migration. Do not use suspension as bot classifier. Preserve bot user FK parents/history on deletion. [ĐỀ XUẤT; VERIFIED: User/V47]

2. **bots:** id UUID PK/FK users; owner_id nullable FK HUMAN users; kind BUILTIN/EXTERNAL; normalized username unique including tombstones; displayName<=60/description<=512; enabled/deletedAt/metadataVersion; token_hash BYTEA NULL or 32 bytes; credential_generation/delivery_generation; next_update_id bigint default 0; poll_ack_offset bigint default 0; mode POLLING/WEBHOOK. BUILTIN owner/token NULL; EXTERNAL owner required. Trigger checks parent BOT/owner HUMAN. Seed profiles/commands from current catalog; built-in handlers stay code/read-only. [ĐỀ XUẤT; VERIFIED: BotCatalog]

3. **bot_commands:** PK(bot_id, command), ordered unique position; ASCII lowercase name 1–32, description 1–256, usage_suffix<=128; API max 100/unique names, count enforced under bot lock. Server derives "/command@username"+suffix. One global list, no Telegram scopes/language variants. [ĐỀ XUẤT; CITED: api#botcommand/#setmycommands]

4. **conversation_bots:** replace static CHECK with FK bot_id→bots; installation_epoch UUID random on each install/reinstall; max 32 under C lock. DELETE can remove unavailable tombstone. Replace V48 member static CHECK with trigger rejecting BOT account_kind on insert/update; trigger reads parent FOR SHARE. SQL CHECK cannot perform cross-table lookup, so no pseudo cross-table CHECK. [ĐỀ XUẤT; VERIFIED: V47/V48]

5. **V49 (complete schema in03-01) bot_updates:** PK(bot_id, update_id), unique(bot_id, source_message_id); FK source message/chat/source sender; original source_revision/requester_membership_epoch/installation_epoch; created/expires/state READY/CLAIMED/ACKED/DROPPED; attempts/next_attempt/lease UUID/until/claim_generation; internal drop_reason. No durable plaintext update JSON snapshot. Retain terminal capability row until TTL; ACK never immediately deletes reply authorization. [ĐỀ XUẤT]

6. **bot_delivery one-to-one:** bot FK PK, mode generation/consumer lease; webhook_url, secret_ciphertext/nonce/key_version, safe last-success/error/next-retry. Keep secret out normal registry projection. Generation may remain bots column; one authority only. Indexes bots(owner, created, id), partial active bots(username, id), commands(bot, position), installs(bot, chat), updates(bot, state, id), partial READY(bot, next_attempt, id), updates(expires_at), updates(source_message_id). [ĐỀ XUẤT]

Never edit V47/V48. Verify fresh DB and V48→V49 upgrade, including test seed helpers that currently insert suspended users without kind/registry. [VERIFIED: BotTestSupport; migrations highestV48; ĐỀ XUẤT]

**Every human boundary:** UserAuthValidity query excludes BOT; JWT/STOMP suspended/deleted guards remain; MessageService human send rejects kind BOT; DirectConversationCreator/GroupService/create/add/invite use dynamic kind; phone/display search/human target lookup excludes bots; owner/credential/device/session/contact/block/profile writers reject BOT; DB credentials/roster are final defenses. Audit all BotCatalog.isBot, UserRepository caller writes and credential columns; do not filter bot from history sender hydration. [ĐỀ XUẤT; VERIFIED: inspected UserRepository/auth/ws/relationship/message anchors]

### Owner JWT API / DTO

All new API choices are [ĐỀ XUẤT]. Owner routes keep existing {error:{code, message, details?}}; other-owner/deleted/built-in lookup404 BOT_NOT_FOUND. Owner current HUMAN/active check inside transaction, not cached JWT alone. [VERIFIED: GlobalExceptionHandler; CITED: ASVS access-control source below]

Base /api/v1/bots (nhóm owner /me):

| Method/route | Request | Response |
|---|---|---|
| GET /me?limit=20&cursor=... |limit 1–50; keyset(createdAt, id) |OwnerBotPage {items, nextCursor} |
| POST /me |{username, displayName, description}; Idempotency-Key UUID |201 FreshBotCredential {bot, token, credentialGeneration} |
| GET /me/{id} |— |OwnerBotDto |
| PATCH /me/{id} |{displayName?, description?, enabled?} |OwnerBotDto |
| PUT /me/{id}/commands |{commands:[{command, description, usageSuffix}]} |{commands, metadataVersion} replace atomically |
| POST /me/{id}/token/rotate |Idempotency-Key UUID |FreshBotCredential, old credential revoked |
| DELETE /me/{id}/token |— |OwnerBotDto credentialActive=false |
| DELETE /me/{id} |— |204 tombstone/revoke/drop/clear secret, retain history |
| PUT /me/{id}/webhook |{url, secretAction:KEEP/REPLACE/CLEAR, secretToken?, dropPendingUpdates:false} |DeliveryDto; first setup requires secret |
| DELETE /me/{id}/webhook?dropPendingUpdates=false |— |DeliveryDto modePOLLING |
| GET /me/{id}/delivery |— |DeliveryDto |

OwnerBotDto={id, username, displayName, description, enabled, commands, metadataVersion, credentialActive, credentialGeneration, createdAt, delivery}. DeliveryDto={mode, url, secretConfigured, pendingUpdateCount, inFlightCount, lastSuccessAt, lastErrorAt, lastErrorCode, nextRetryAt, generation}. No token/hash/ciphertext/source text/receiver-body/error stack in these DTOs. username immutable, lowercase ASCII letters/digits/underscore 5–32, first letter, suffix bot; reserved built-ins via uniqueness. Max 20 bots/owner under owner mutation lock. [ĐỀ XUẤT; CITED: features#creating-a-new-bot for familiar name conventions]

**One-time retry contract:** operation UUID+fingerprint record stores only bot ID/op/generation, never raw token. Same registration/rotation retry returns409 TOKEN_ALREADY_ISSUED+safe bot ID, does not rotate again or reveal token. Lost first response: fetch My Bots and explicitly Rotate; Android must not auto-retry uncertain token mutation. Username collision from another operation key=BOT_USERNAME_TAKEN. [ĐỀ XUẤT]

### Dynamic discovery / conversation contract

| Route | Contract |
|---|---|
| GET /api/v1/bots |Preserve BotDto[] response; bounded first50 profiles, built-ins guaranteed, deterministic order. |
| GET /api/v1/bots/discover?q=&limit=20&cursor= |New BotPage {items, nextCursor}; username-prefix q 0–32/escaped LIKE, limit 1–50, stable(username, id), cursor bound to q |
| GET /api/v1/conversations/{id}/bots |Existing ConversationBotsDto fields {bots, canManage, available, unavailableReason}; **complete installed set plus built-in profiles**, max 32 installations; uninstalled built-ins remain enableable for legacy UI |
| PUT/DELETE /conversations/{id}/bots/{username} |Existing direct/group management guards; return confirmed complete installed set |

BotDto retains id/username/displayName/description/installed/commands and adds kind/enabled/metadataVersion. Public catalog only available owner/bot profiles; installed DTO retains unavailable removable item. The new /bots/discover page is never installed state; retain the existing /bots array and uninstalled built-in conversation metadata for compatible clients. UI merges by UUID, suggestions local from installed commands; no network per keystroke. Caller own block outward only; peer-private block remains dispatch-only. [ĐỀ XUẤT; VERIFIED: BotDto/ConversationBotsDto/SlashCommandRules; BotService outward/internal availability]

### Isolated Bot API / DTO / Errors

Base /api/v1/bot-api; POST JSON only, snake_case; X-NexaChat-Bot-Token only. Reject Authorization/query/path tokens; no raw token URL/log. Bot API @Order(1) chain securityMatcher this prefix, default JWT chain @Order(2); disable BotAuthFilter servlet auto-registration and JwtAuthFilter shouldNotFilter bot prefix. BotPrincipal={botId, credentialGeneration}, never JwtPrincipal/ROLE_USER. Production HTTPS ingress. [ĐỀ XUẤT; CITED: Spring Security multiple chains; VERIFIED: existing single SecurityConfig/JwtAuthFilter]

Bot envelope {ok:true, result} or {ok:false, error_code:HTTP, code, description, parameters?}; errors preserve proper HTTP status. Reject unsupported fields rather than silent Telegram compatibility. [ĐỀ XUẤT; CITED: api#making-requests]

| POST method | Request | Result / boundaries |
|---|---|---|
| getMe |{} |Own {id, username, display_name, is_bot:true, commands} |
| getUpdates |{offset?:int64, limit?:1..100, timeout?:0..30} |Ordered Update[]; default earliest/100/0; no negative offset |
| setWebhook |{url, secret_token?, drop_pending_updates?:false} |true; initial secret required, omitted retains, emptyURL delete |
| deleteWebhook |{drop_pending_updates?:false} |true; POLLING and generation fencing |
| getWebhookInfo |{} |{url:"" in poll, pending_update_count, max_connections:1, last_error_date?, last_error_message?:safeCode, secret_configured, generation} |
| sendMessage |{chat_id:UUID, text, source_update_id:int64, reply_to_message_id:UUID, client_message_id:UUID} |BotMessage; plain text 1..4096 code points, final attributed<=10000 UTF16 units |
| setMyCommands |{commands:[{command, description, usage_suffix?}]} |true; same global authoritative command rows |
| getMyCommands |{} |Current command list |
| deleteMyCommands |{} |true; empty global command list |

Update={update_id:int64, message:{message_id:UUID, chat:{id:UUID, type:direct|group}, from:{id:UUID, display_name}, date:UnixSeconds, text, command:{name, target_username, arguments}}}. Only source text, no phone/email/roster/history/quote/attachments. BotMessage={message_id, chat:{id, type}, from:{id, is_bot:true, username, display_name}, date, text, reply_to_message_id, seq}. Java Long/JSON integer; Python int examples; document JS >safe-int requires BigInt/parser/string strategy. [ĐỀ XUẤT]

Unsupported: real Telegram tokens/integer IDs, GET/form/multipart, parse_mode/entities/media/keyboards/callbacks/business/member APIs, scopes/language_code/allowed_updates, negative-tail offset, response-body send shortcut, custom cert/ip override. No full compatibility claim. [ĐỀ XUẤT; CITED: official methods expose broader fields]

| HTTP | Codes | Meaning |
|---|---|---|
|400 |VALIDATION_FAILED/UNSUPPORTED_FIELD/BOT_OFFSET_INVALID |Malformed/bounds/cursor/offset>last allocated+1 |
|401 |BOT_TOKEN_INVALID |Generic missing/bad/revoked/stale; no existence oracle |
|403 |BOT_UNAVAILABLE/BOT_CHAT_UNAVAILABLE |Current owner/bot/install/privacy unavailable, no peer block detail |
|404 |BOT_NOT_FOUND/BOT_SOURCE_NOT_FOUND |Owner isolated lookup/source capability missing |
|409 |BOT_USERNAME_TAKEN/TOKEN_ALREADY_ISSUED/BOT_IDEMPOTENCY_CONFLICT |Uniqueness/one-time/mismatched fingerprint |
|409 |BOT_WEBHOOK_ACTIVE/BOT_POLL_CONFLICT/BOT_DELIVERY_CHANGED |Exclusive mode/consumer or generation changed |
|429 |RATE_LIMITED/BOT_QUEUE_FULL |Retry-After + bounded safe retry_after |
|503 |BOT_WEBHOOK_KEY_MISSING/BOT_DELIVERY_CAPACITY |Fail closed config/capacity |

### Token/Owner Lifecycle Pattern

Generate 32-byte SecureRandom; token nxb_<bot UUID selector>.<base64url secret>; persist SHA256 full-token digest 32 bytes, fixed-length constant-time compare. Selector nonsecret. No bot password encoder/refresh/JWT. SecureRandom is official cryptographically strong RNG; concrete token format/hash choice is NexaChat design. [ĐỀ XUẤT; CITED: Oracle SecureRandom]

Filter admission + service fresh read under transaction: token generation/hash, owner HUMAN active/notsuspended/notdeleted, bot enabled/notdeleted. No credential cache. Rotate/revoke increments credential/delivery generation, fences leases/wakes polls; revoke pauses webhook but preserves pending. Delete drops queue/config/secret, retains user/history/username tombstone. Owner suspension/deletion rejected immediately by current-owner availability; aftercommit bounded cleanup avoids bot→C lock inversion. Do not synchronously delete installs after taking bot lock. [ĐỀ XUẤT]

All owner/Bot API responses/errors no-store. Extend SecurityHeadersFilter beyond current /auth prefix; filter both chains. No raw-token request/response body/APM/header capture or DTO toString/log. Fresh token only first response. [VERIFIED: current SecurityHeadersFilter; ĐỀ XUẤT]

### Command Routing Pattern

Keep existing anchored bounded ASCII parser. New eligible human plain TEXT only; edits/retries/attachments/encryption/SYSTEM/bot-origin never enqueue. Qualified /unknown@external goes to installed current external bot regardless advertised command list; qualified built-in unknown uses builtin help. Unqualified selects exactly one installed bot advertising command; multiple=qualified choices, none=guidance; never fan-out to all external bots. Empty list still allows qualified external commands. [ĐỀ XUẤT; VERIFIED: BotCommands/dispatch guards; CITED: features#commands]

Preserve existing deterministic installed built-in guidance if any built-in installed. If only external bots installed, write deterministic **platform SYSTEM routing notice** with source human actor/source reply reference through existing internal system-message pattern (no read/streak), never impersonate arbitrary external bot. No installed bots: ordinary slash message. Bound choices/notice and deterministic key; no notices delivered as external updates. [ĐỀ XUẤT; VERIFIED: MessageService.postSystemMessage; GroupService SYSTEM pattern]

### Atomic Source → Queue and Ordered ID Pattern

Source/update in one MessageService transaction; unique(bot, source), only newly-created source dispatches. Do not enqueue via AFTER_COMMIT (crash would lose update). External HTTP never inside source transaction; built-in reply stays synchronous. [ĐỀ XUẤT; VERIFIED: created guard/AFTER_COMMIT]

**ID per bot:** C lock → bot row lock → increment next_update_id + insert update → hold bot lock through source commit. Global BIGSERIAL can allocate low ID to uncommitted T1 and high ID committed T2, letting offset skip T1. Per-bot row serialization avoids it; no global bot serialization, never reset IDs after purge/restart. Rollback can reuse ID that was never published. [ĐỀ XUẤT reasoning; CITED: PostgreSQL locks]

TTL default 24h, expiry=min(source expiry, enqueue+24h). Terminal capability rows retained until TTL; cleanup200 rows / tick. Pending cap10000 / bot + rate limits. Queue full preserves source and emits deterministic busy routing notice/no update; no bot capacity rollback of human message. These are project defaults, not SLA. [ĐỀ XUẤT; CITED: api#getting-updates for24h precedent]

### Canonical Locks / Concurrency Boundaries

**Order (RESOLVED):** bounded discovery → users sorted UUID → sender/client advisory → bots/delivery sorted UUID → conversations sorted UUID → messages → updates. Readers FOR SHARE, both block/unblock sorted NO KEY UPDATE; user write parents before bot, no SHARE→UPDATE after bot. No lower-order expansion after C, connection during wait/HTTP. API-SPEC/03-06 authoritative.

Source pre-reads installed bot users/owners/DIRECT peers, locks bounded parents (32 installs), takes C then revalidates install set. Missing newly-added parent: rollback/retry once, never reversed lock; final exhaustion handled by safe busy guidance/explicit transaction wrapper, not unlimited recursion or global catalog parent locks. Poll batch prediscovers bounded sources, all parents/C sorted then bot/queue; retry if candidate set requires new parents. Registry-only mutation users→bot never C; cleanup/install users→C→bot. Token issuance not blindly retried. [ĐỀ XUẤT; VERIFIED: MessageService currently locks both built-in user parents]

**Important evidenced gap:** block uses FOR KEY SHARE on users; unblock no parent lock. Bot users FOR SHARE does not conflict KEY SHARE, so claiming block fencing is false. Upgrade BOTH block/unblock to sorted users FOR NO KEY UPDATE + human target validation, so publication FOR SHARE conflicts. Choose this over new advisory scheme requiring every caller to participate. Real PostgreSQL deterministic race proves it before claims. [VERIFIED: UserBlockService; CITED: PostgreSQL row-lock compatibility; ĐỀ XUẤT]

| Boundary | Current guard / effect |
|---|---|
|Source admission |Human active/member, plain TEXT/noattachment/non-suppressed/notdeleted/unexpired, bot enabled/current owner, install epoch, E2EE off, either-direction DIRECT block; save source revision/membership stamp |
|Claim |Lease/mode/generation+eligibility; invalid rows dropped; reservation does not authorize later publication |
|Poll JSON selection/final webhook dispatch admission |Fresh under canonical locks; reconstruct minimal source DTO; edit/revision change, recall, expiry, encryption, suppression, membership/reinstall epoch invalidates; commit selected DTO before HTTP |
|sendMessage commit AND dedup replay |Current token/owner/bot/source capability/install/privacy; same bot/chat/exact source; retained ACKed valid until TTL; DROPPED invalid |
|Worker ACK/retry update |Lease UUID/update ID/generation predicate; stale worker cannot mutate new generation |

All boundaries [ĐỀ XUẤT]. Policy change committed **before publication admission** wins. Already admitted bytes can arrive after later revoke/recall/change; cancellation cannot retract them. Do not promise impossible zero bytes after wall-clock mutation. Test before-admission and after-admission schedules separately.

### Polling Pattern

Durable exclusive per-bot request lease UUID/gen/until=timeout+10s; even timeout0 concurrent poll conflicts409. Webhook mode409. Absent/offset0 earliest unacked; negative or>next_update_id+1 invalid. Explicit offset ACKs all IDs<offset monotonically under bot lock; lower offset never resurrects ACKed/DROPPED. Response alone neverACKs; explicit offset declaration persists even if response lost. [ĐỀ XUẤT; CITED: api#getupdates]

DeferredResult + bounded waiter scheduler default100polls; aftercommit local notifier is optimization, scheduled DB refresh handles multi-instance/restart. Short initialACK/lease transaction and short final-selection transaction; no held connection while wait. Conditional lease release on completion/error/cancel; expiry after crash. Timeout[]; mode/gen change409 or token401 before admitted response; cancellation does notACK returned records. [ĐỀ XUẤT; CITED: Spring MVC async]

### Webhook Claim/ACK/Retry Pattern

One in-flight update per bot, global concurrency 4; ordered head-of-line retry. Claim due bots with SKIP LOCKED at bot reservation level, do not skip older update to publish younger within bot. Lease UUID / generation / 30s; total HTTP 10s leaves recovery margin. Claim→boundedDNS prep→freshDB publication admission→POST→conditionalACK2xx. Non2xx/transport failure persists attempts/nextAt/status with same fenced predicate; receiver body ignored. [ĐỀ XUẤT; CITED: PostgreSQL sql-select queue caveat; api#setwebhook]

Disable client automatic retries; platform backoff min(300s,2^min(attempt,8))+bounded jitter,429Retry-After capped300s. Retry until TTL, no silent permanent give-up; safe status. Receiver dedup(bot ID, update ID); at-least-once only. set/deleteWebhook/drop/rotate/revoke increment deliveryGeneration, clear old leases/reset unacked CLAIMED READY; ACKed staysACKed; switching preserves pending unlessdrop. Old in-flight2xx may finish but stale ACK cannot consume new generation. [ĐỀ XUẤT; CITED: Apache retry control; Telegram exclusive modes/retry]

### Secure HTTPS / Secrets Pattern

URL URI parser <=2048; https only, canonical IDN ASCII hostname; reject userinfo/query/fragment/raw IP/numeric-obfuscated/local/private suffix; ports443/8443 only. Production trustedCA, no selfsigned/certificate/IP override. Validate setup and every attempt. [ĐỀ XUẤT; CITED: api#setwebhook; webhooks; OWASP SSRF]

Bound DNS executor 2 threads / bounded queue, deadline 2s, answers <=8; reject if **any** A/AAAA forbidden. Frozen IANA policy: private/linklocal/loopback/multicast/reserved/docs/shared100.64/10/benchmark198.18/15; IPv6 global 2000::/3 minus special/mapped/transition/Teredo/6to4/2001:db8/3fff::/20. Conservative reject special-purpose entries even public exceptions; not isSiteLocalAddress-only. DNS underlying call may ignore cancellation: cap actual threads, fail capacity closed, no unbounded replacement threads. [ĐỀ XUẤT; CITED: IANA CSVs; OWASP SSRF]

Apache immutable validated DnsResolver returns pinned safe IPs; request URI/TLS SNI/certificate hostname remain original host. Never IP URI+Host header. Dedicated direct route/no proxy/cookies/system properties, redirects disabled, retries disabled. Fresh per-attempt small connection manager prevents shared pooling/coalescing bypass; close each attempt, concurrency bounded. Connect 2s/pool 1s/total 10s + TLS/read deadlines/cancellation; response<=4KiB/requestJSON<=64KiB/compressionoff; never trust-all. [ĐỀ XUẤT; CITED: Apache DnsResolver/manager/builder/TLS API; webhooks TLS/SNI]

Webhook secret [A-Za-z0-9_-]{1,256}, outbound X-NexaChat-Bot-Api-Secret-Token; only secretConfigured returned. JCA AES/GCM/NoPadding,32-byte base64 deployment NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY, fresh 12-byte nonce/128-bit tag, AAD bot ID+keyVersion; separate from hash-only bot token. REPLACE/KEEP/CLEAR explicit; UI never refills old secret. [ĐỀ XUẤT; CITED: api#setwebhook alphabet; Oracle GCM]

Stable key across replicas/restarts; no boot-time random fallback/JWT-derived key. Missing key: registration/poll/send usable, setWebhook503, worker disabled/status safeerror, pending retained. Malformed supplied key fails startup; wrong key decrypt fails closed. Key rotation documented reencrypt maintenance, not unbounded UI feature. Synthetic test beans inject private test destination/trust/key only; no production allow-private flag. [ĐỀ XUẤT]

### sendMessage Pattern

Require bot's retained source_update_id and exact source UUID reply_to_message_id/chat ID; command reply capability only, no proactive arbitrary broadcast/history. ACKed retains capability until TTL, DROPPED never authorizes. Validate original revision/membership/install current/E2EE/blocks/owner/token even on exact dedup retry. [ĐỀ XUẤT]

Restricted MessageService.sendExternalBotMessage from Bot API; refactor private postBotReply sharedwriter, never public bypass boolean on human send. Fingerprint(bot/chat/source/text)+existing(sender, client UUID)unique/advisory; mismatch409, exact retry existing normalmessage after guards. Existing C seq/changeVersion/history/inbox/events/timer. Prefix displayName(@username) as builtins, plain body bounded; no bot member/read/streak/presence/typing/recursive update. [ĐỀ XUẤT; VERIFIED: postBotReply/MessageRepository expires_at/MessageBroadcastListener]

### Native Android Pattern

Profile settings “My Bots”→MyBotsFragment owner list/Create→BotManageFragment Profile/Commands/Delivery; one-time token sheet. Conversation Bots stays parent chat sheet with Installed/Discover searchpages. No fake BotFather chat account or global /newbot routing. [ĐỀ XUẤT; VERIFIED: ProfileFragment/nav/sheet patterns]

Owner repository/VM separate from conversation VM; stamp(sessionEpoch, bot ID, requestGeneration, metadataVersion), cancel and verify again on queued main-thread publication. GET/page/search independent from mutation; success invalidates older GET; cursor bound to query/mergeUUID; last confirmed remains on recoverableerror; disable pending buttons; logout/old account clears details/secret. [ĐỀ XUẤT; VERIFIED: BotsViewModel fences]

Rawtoken nonreplaying consumed in-memory event only: no sticky LiveData/SavedStateHandle/Bundle/args/Room/preferences/log/toString/network cache. TextView saveEnabled=false, FLAG_SECURE while visible; copy sensitiveclipboard + clear only owned clipboard on short expiry/dismiss where supported. Ephemeral holder may survive ordinary rotation until consumed, never processdeath; dismiss/background/account switch scrubs. Losttoken recoveryexplicitRotate, no uncertain auto-retry. Executor targeted Android official lookup for sensitiveclipboard/FLAG_SECURE, not new package. [ĐỀ XUẤT]

Command editor100rows/name 1–32/description 1–256/suffix128, unique/whole list save/field-path validation, empty list allowed, optional start/help template. Delivery Polling/Webhook exclusive, URL/secretAction/drop(defaultfalse), statuspending/lastsuccess/safeerror/retry/refresh; clearsecret input aftersave. Theme/48dp/wrapping/ENVI/both changed chat orientations; raw server messages never UI. [ĐỀ XUẤT; CITED: botcommand; VERIFIED: existing error mapping/layouts]

### Anti-Patterns to Avoid

- Static bot UUID boundaries, conflating suspended human withbot, filtering bot history sender. [VERIFIED current anchors; ĐỀ XUẤT]
- Plaintext token/retry storage, token URL/shared JWT principal/stale credential cache. [ĐỀ XUẤT]
- Commands as qualified external ACL/arbitrary external guidance author. [ĐỀ XUẤT; CITED: features#commands]
- Global sequence offset skip, AFTER_COMMIT enqueue, HTTP in source transaction/localonlyqueue. [ĐỀ XUẤT]
- Snapshot plaintext/current guard bypass on replay, bot→C→user locks, fictitious KEY SHARE block fence. [ĐỀ XUẤT; VERIFIED: blockwriter]
- DNS check withoutconnection pin/pooling bypass/redirect/proxy/trustall/privateproductiontoggle. [ĐỀ XUẤT; CITED: OWASP/Apache]
- Firstdiscoverypage as installed set/stickyrestorabletoken. [ĐỀ XUẤT]

## Don't Hand-Roll

| Problem | Don't Build | Use Instead | Why |
|---|---|---|---|
|HTTP/TLS framing |Raw socket transport |HttpClient5 + app DNS policy |Library handlestransport, app enforcesdestination. [CITED: Apache] |
|Crypto/random |Custom PRNG/encryption |JDK SecureRandom/MessageDigest/Cipher |Standard primitives/key policy. [CITED: Oracle] |
|Durability/leases |Singleton queue/map |PostgreSQL constraints/transactions |Restart/multiinstance state. [ĐỀ XUẤT] |
|Bot chat output |Separate bot message/realtime stack |Restricted MessageService writer |Existing history/inbox/order/timer. [VERIFIED] |
|Longpoll |Sleep in transaction |DeferredResult/bounded scheduler |No servingthread/DB hold. [CITED: MVCasync] |
|Android API/session |NewSDK/authstack |Existing Retrofit/Hilt/LiveData pattern |Tested current state boundaries. [VERIFIED] |

## Runtime State Inventory

Migration phase; no liveDB/privateenv/OSservice inventory queried in research. Do not convert “not audited” to “none”. [VERIFIED: task boundary]

| Category | Items Found | Action Required |
|---|---|---|
|Stored data |V47/V48 two botusers/install/memberconstraints; actualcounts unknown |V49 backfill + fresh/V48upgrade tests; preservehistory. [VERIFIED migrations; ĐỀ XUẤT] |
|Live service config |No externaldelivery in existing bot source; externalUI not audited |New durablewebhookconfig/generation, no thirdpartyUI patch assumed. [VERIFIED; ĐỀ XUẤT] |
|OS-registered state |No rename/re-registration in scope; OS tasks not queried |No OS mutation. [ĐỀ XUẤT] |
|Secrets / env vars |New webhookkey; .env.example prior user changes; values unread |Stable env/config docs+root selectivehunks, hash-onlytoken. [VERIFIED CONTEXT; ĐỀ XUẤT] |
|Build artifacts / packages |APK50,971,645bytes/2026-12-22 18:51:17local; HttpClient5 cache5.3.1/5.5.2/5.6.4 |Build currentAPK afterimplementation; baseline not newgate. [VERIFIED Get-Item] |

## Common Pitfalls

| Pitfall | What/Why | Avoid/Warning signs |
|---|---|---|
|ACKskip |LowID uncommitted/highIDcommitted |Perbotcounter/lock; stalled cross-chat schedule. [ĐỀ XUẤT] |
|StaticSQL survives |Dynamic user bypasses human boundary |KindCHECK/member trigger/direct SQL+forged JWT tests. [VERIFIED V47/V48; ĐỀ XUẤT] |
|Parent deadlock |Install newparent/cleanup holdsbot beforeC |Bounded discovery/retry/canonicalorder; pgblockers tests. [ĐỀ XUẤT] |
|StaleACK |Old2xx afterconfig consumesnewqueue |Lease+gen conditionalwrite. [ĐỀ XUẤT] |
|Source privacy |CachedJSON retainsrecalled/encrypteddata |References/revision/epoch/freshselection. [ĐỀ XUẤT] |
|Block fence fiction |KEY SHARE/unlockedunblock don't serialize |Bothwriters NO KEY UPDATE, readersSHARE, racetests. [VERIFIED; ĐỀ XUẤT] |
|SSRF/rebind/pool |Client resolvesagain/reusesroute |Immutablepin/originalTLS/freshmanager/noredirect. [CITED OWASP/Apache; ĐỀ XUẤT] |
|ACK kills reply |Delete source capability |Retain ACKeduntil TTL. [ĐỀ XUẤT] |
|Token retry |Rotate twice/reveal persistedsecret |Operationkey/409one-time/recovery. [ĐỀ XUẤT] |
|Emptycommands bricksbot |Metadata treatedACL |Qualifiedexternalunknownreceives. [CITED features#commands; ĐỀ XUẤT] |
|First page losessuggestions |Pagedcatalog replacesinstalls |Completeboundedinstalled set. [ĐỀ XUẤT] |
|APKasUAT |Build doesn'tprovekeyboard/TalkBack |Keepdevicegatepending. [VERIFIED STATE] |

## Code Examples

Design sketches need implementation tests, not claimed compiled productioncode.

### Atomic per-bot ID/source update

    -- Source transaction owns users/C and passed current eligibility.
    SELECT id FROM bots WHERE id = :bot_id FOR UPDATE;
    UPDATE bots SET next_update_id = next_update_id + 1
      WHERE id = :bot_id RETURNING next_update_id;
    INSERT INTO bot_updates
      (bot_id, update_id, source_message_id, conversation_id,
       installation_epoch, source_change_version, created_at, expires_at, state)
    VALUES (:bot,:id,:source,:chat,:epoch,:revision,
            clock_timestamp(),:expiry,'READY');
    -- Supply remaining mandatory source guard columns; unique source/bot.

[ĐỀ XUẤT; CITED: PostgreSQL explicit-locking]

### Fenced ACK

    UPDATE bot_updates u SET state='ACKED', lease_id=NULL, lease_until=NULL
    FROM bots b
    WHERE u.bot_id=b.id AND u.bot_id=:bot AND u.update_id=:id
      AND u.state='CLAIMED' AND u.lease_id=:lease
      AND u.claim_generation=:gen AND b.delivery_generation=:gen;
    -- 0 rows => stale worker; never unfenced DELETE.

[ĐỀ XUẤT]

### Secure transport composition

    var manager = PoolingHttpClientConnectionManagerBuilder.create()
        .setDnsResolver(immutableValidatedResolver)
        .setTlsSocketStrategy(verifiedOriginalHostTlsStrategy)
        .setMaxConnTotal(1).setMaxConnPerRoute(1).build();
    try (var client = HttpClients.custom().setConnectionManager(manager)
            .setRoutePlanner(directOnlyRoutePlanner)
            .disableRedirectHandling().disableAutomaticRetries()
            .disableCookieManagement().disableContentCompression().build()) {
        // POST original URI, pinned resolver; full deadlines/caps/cancel required.
    }

Methods verified in Apache docs; resolver/route/TLS policy are application components. [CITED: Apache manager/HttpClientBuilder URLs below]

### External poll/reply contract

    POST /api/v1/bot-api/getUpdates
    X-NexaChat-Bot-Token: <token from environment>
    {"offset":1,"limit":20,"timeout":25}

    For each ascending update:
      persist processing state (bot_id, update_id)
      POST sendMessage with chat_id, source_update_id, reply_to_message_id,
           text and stable persisted client_message_id UUID
      persist completed state
    Next offset=max(completed ascending returned prefix update_id)+1
    Server-omitted TTL/DROPPED numeric gaps are allowed; never ACK a returned unprocessed row.

Runnable Python stdlib examples finalplan: token env, no secret logs, SQLite/state file deduplication; webhook validatessecret constant time, durably records before 2xx, repliesviaBot API stableUUID. No real third-party messaging. [ĐỀ XUẤT; CITED: familiar getUpdates/sendMessage semantics]

## State of the Art

| Existing/other approach | Phase3 | When/Impact |
|---|---|---|
|Fixed two catalog/SQLIDs |Registry + account kind |This phase; dynamicbot no human privileges. [VERIFIED; ĐỀ XUẤT] |
|Builtin synchronous only |Keep built-ins + external durable queue |This phase; no external HTTP in chat. [VERIFIED; ĐỀ XUẤT] |
|Telegram token path / integer IDs |NexaChat header/UUID subset |This phase; no wire compatibility claim. [CITED api; ĐỀ XUẤT] |
|Telegram ID random after quiet week |NexaChat never-reset per-bot ID |This phase; simpler offsetorder. [CITED api#update; ĐỀ XUẤT] |

No unsupported deprecation claim; Apache “current” docs can drift, do not use future-only methods in5.5.2. [ĐỀ XUẤT]

## Security Domain

Enabled by absent security_enforcement. Category labels **ASVS4.0.3**, not ASVS 5 numbering; official OWASP tagged files fetched. Controls are recommendations, no compliance certification. [VERIFIED config; CITED ASVS URLs below]

### Applicable ASVS Categories

| Category | Applies | Standard Control |
|---|---|---|
|V2 Authentication |yes |High entropy / hash-only / current token and owner; separate human JWT. [ĐỀ XUẤT] |
|V3 Session Management |yes |Rotate/revoke/generation/lease/Android session/no-store. [ĐỀ XUẤT] |
|V4 Access Control |yes |Owner isolation / source capability / install / privacy / no human role. [ĐỀ XUẤT] |
|V5 Input Validation |yes |Bounded DTO / commands / UUID / offset / public HTTPS DNS. [ĐỀ XUẤT] |
|V6 Stored Cryptography |yes |JDK AES-GCM / stable key / SHA-256 / SecureRandom. [ĐỀ XUẤT] |

### Threat Patterns

| Pattern | STRIDE | Mitigation |
|---|---|---|
|Bot as human / owner |Spoofing/Elevation |Exact chain / principal / kind DB + caller checks. [ĐỀ XUẤT] |
|Other owner ID access |Disclosure/Tampering |Owner-qualified 404 / safe DTO. [ĐỀ XUẤT] |
|SSRF / rebinding / metadata |Disclosure/Elevation |All answers public / pinned original-host TLS / no redirect or proxy. [CITED OWASP; ĐỀ XUẤT] |
|Stale privacy |Disclosure |Current revision / epoch / admission boundaries. [ĐỀ XUẤT] |
|Duplicate / stale delivery |Tampering |Unique updates / fenced lease / stable client UUID / receiver dedup. [ĐỀ XUẤT] |
|Poll/DNS/queue exhaustion |DoS |Bounded quota / concurrency / timeouts / TTL / status. [ĐỀ XUẤT] |
|Secret logs / cache / UI restore |Disclosure |No-store/secret DTO exclusion/one-time event. [ĐỀ XUẤT] |

## Verification Strategy and Sequential Plans

Focused strategy, not Nyquist Validation Architecture (disabled). Research did not run suites/services. Existing JUnit 5/Mockito/MockMvc + real PostgreSQL FeatureItSupport/Failsafe *IT; Android JUnit 4/Mockito deterministic callback tests. New class names below are proposed. [VERIFIED pom/testsupport/Phase 2 summaries]

| Plan | Ownership/output | Requirements | Gate |
|---|---|---|---|
|03-01..04 registry/owner/identity |V49 schema01; human credentials02/relationships03; owner/token chain04 |BF-01/BF-02/BF-03/BF-09 |BotIdentityIT/BotHumanAuthIT/BotHumanRelationshipsIT/BotOwnerFlowIT +focused unit gates |
|03-05..07 routing/queue/poll/reply |Discovery05; atomic source/reply+locks06; poll/protocol07 |BF-03/BF-04/BF-05/BF-07/BF-09 |BotDiscoveryIT/ExternalBotConcurrencyIT/ExternalBotFlowIT +router/poll tests |
|03-08..10 secure webhook |Patched transport08; crypto/control09; worker10 |BF-02/BF-05/BF-06/BF-09 |Destination/transport/cipher tests; BotWebhookControlIT/DeliveryIT/ConcurrencyIT |
|03-11..13 Android state |DTO/repository11; scopes/commands/transientsecret12; discovery13 |BF-08/BF-09 |Owner/repository/rules/secret-draft/discovery/slash tests |
|03-14..17 nativeUI |Receipt/resources14; manage/secreteditor15; Profile/list/create16; conversation/APK17 |BF-08/BF-09 |Named window/clipboard/secret-editor/state/source gates; device review pending |
|03-18..19 integration/examples/docs |Integrated remaining races18; examples+exact docs/config19 |BF-01..09 |Actual PG/Android integration; returned-prefix gap/lost-response/restart example tests; accurate docs evidence |

Final plan authority:19 sequential plans; registry/identity/owner01–04, routing/queue/poll/reply05–07, webhook08–10, Android state11–13, native UI14–17, integration/examples/docs18–19. Each2 tasks/≤14 files. Root selective staging shared dirty strings/env/docker/index/GSD; no broker/Telegram wishlist. The grouping table above is historical research decomposition, superseded by final inventory in API-SPEC.

**Real PostgreSQL schedules:** stalled ID allocation T1/T2 across chats; source rollback/retry; install remove / reinstall / member remove / rejoin; block both directions / unblock / E2EE / recall / edit / expiry / owner deleted before claim and after claim before admission; old token poll / send / ACK racing rotation; two workers lease / restart / stale 2xx / config / drop; ACKed capability reply TTL; same client UUID concurrent / mismatch; events after commit / no human read or streak. Observe PostgreSQL blockers / latches not sleeps. [ĐỀ XUẤT; VERIFIED BotConcurrencyITpattern]

**Gate templates** (substitute created class names, split Spring context batches):

    $env:MAVEN_OPTS = '-Xmx256m'
    mvn -B -f server/pom.xml '-Dtest=BotOwnerServiceTest, BotTokenSecurityTest' '-Dit.test=BotOwnerFlowIT, ExternalBotFlowIT' '-DargLine=-Xmx768m -XX:MaxMetaspaceSize=384m -XX:ActiveProcessorCount=2' '-DforkCount=1' '-DreuseForks=false' '-DfailIfNoTests=false' verify
    android\gradlew.bat -p android :app:testDebugUnitTest --tests 'com.nexachat.feature.bot.owner.MyBotsViewModelTest' --tests 'com.nexachat.feature.bot.BotsViewModelTest' --tests 'com.nexachat.feature.bot.SlashCommandRulesTest' :app:assembleDebug

Existing IT_DB_URL/USER/PASSWORD default localhost:5433, DB pool 6; disposabletest DB only. Prior combined JVM native-memory failure recovered with bounded forks; no <30s / full suite promise. Stop optional expansion after scoped risk gates. [VERIFIED FeatureItSupport; 02-04-SUMMARY; ĐỀ XUẤT]

## Environment Availability

| Dependency | Required By | Available/version | Fallback |
|---|---|---|---|
|Java |server |Command runtime 23 / target 21 |Existing toolchain. [VERIFIED] |
|Maven |backend gates |Command present at 3.9.11 directory; version not rerun |mvn.cmd/bounded forks. [VERIFIED Get-Command] |
|Gradle/AndroidSDK |BF08 |Wrapper; AGP8.9.3; D:\Android\Sdk/adb |No global install. [VERIFIED files/catalog] |
|PostgreSQL test service |real DB |Not queried/researchmustnotstart |Executor disposableDB/ITenv. [VERIFIED boundary; ĐỀ XUẤT] |
|Docker |test DB |Executable present, daemon unchecked |Approved disposable DB alternative. [VERIFIED; ĐỀ XUẤT] |
|Python |examples |Python 3.12 path |stdlib only. [VERIFIED] |
|HttpClient5 |webhook |5.5.2 cache / BOM, not direct pom |Direct dependency in 03-03 after focused gate. [VERIFIED] |
|Stable webhook key |recoverable secret |Not configured / audited |Poll/send work; webhook fails closed. [ĐỀ XUẤT] |
|Device / emulator / AVD |UI acceptance |Unavailable per context |APK / JVM + pending device checklist. [VERIFIED STATE/CONTEXT] |

Missing acceptance substitute: real device gate. Execution preparation: disposable PostgreSQL and deploymentkey; no real production DB / key assumed or generated. [VERIFIED context; ĐỀ XUẤT]

## Assumptions Log

| # | Claim | Section | Risk if Wrong |
|---|---|---|---|
|— |No [ASSUMED] factual claim locks planning; new design / quota choices [ĐỀ XUẤT], existing facts cited |All |Executor must prove guards / races; gates still required |

## Open Questions — RESOLVED

1. **RESOLVED — dependency/advisory:** HttpClient5 5.6.6 +core/core-h2 5.4.4 chosen from official release/POM and OSV disposition above. Prior5.5.2/5.3.6 are affected; no deferred version decision. Future compile/tree/synthetic tests in03-08/10 remain unrun.
2. **RESOLVED — sizing:**20 bots/owner,32 installs,100 poll waiters,10000 queue,4 workers and24h TTL are selected configurable bounded defaults, not measured throughput SLA. Future cap/config tests are validation, not open design choice.
3. **RESOLVED — device acceptance disposition:** retain both02-UAT groups plus Phase3 runtime checklist as pending. Device absence does not block source-based planning; source/APK gates cannot certify device behavior. No test pass invented.
4. **RESOLVED — bounded human writers:** exact file/method audit ownership in03-API-SPEC table: schema/query01; auth/token/Google/recovery/device/account02; profile/settings/contact/block/direct/group/invite/message03; current bot source/reply06. E2EE public methods retain generic JWT+SQL defense with bounded tests and no dirty source edit. Signup OTP has no existing bot target. No hidden all-repository grep task.

## Sources

### Primary (HIGH confidence)

Public Python urllib official reads 2026-12-22; Telegram has no Last-Modified; do not invent publication date. Context7 MCP unavailable/ctx7 CLI not found; used official HTTP, no plugin/npx/install. [VERIFIED tools/Get-Command/publicreads]

- https://core.telegram.org/bots/api#authorizing-your-bot ; #making-requests — tokens/HTTPS/envelope.
- https://core.telegram.org/bots/api#getting-updates ; #update ; #getupdates — exclusive modes / TTL / IDs / offset / limits.
- https://core.telegram.org/bots/api#setwebhook ; #deletewebhook ; #getwebhookinfo ; #webhookinfo — delivery/secret/status/drop.
- https://core.telegram.org/bots/api#getme ; #sendmessage ; #botcommand ; #setmycommands ; #getmycommands ; #deletemycommands — supported intents/bounds.
- https://core.telegram.org/bots/features#botfather ; #creating-a-new-bot ; #edit-bots ; #commands — registration/token/commands/UI.
- https://core.telegram.org/bots/webhooks — public reachability/TLS/SNI; old operational CAexamples not reused.
- https://docs.spring.io/spring-security/reference/servlet/configuration/java.html — multiplechains/securityMatcher.
- https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-ann-async.html — DeferredResult.
- https://docs.oracle.com/en/java/javase/21/docs/api/java.net.http/java/net/http/HttpClient.Builder.html — public builder inventory.
- https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/security/SecureRandom.html ; https://docs.oracle.com/en/java/javase/21/docs/api/java.base/javax/crypto/spec/GCMParameterSpec.html — crypto.
- https://hc.apache.org/httpcomponents-client-5.5.x/current/httpclient5/apidocs/org/apache/hc/client5/http/DnsResolver.html
- https://hc.apache.org/httpcomponents-client-5.5.x/current/httpclient5/apidocs/org/apache/hc/client5/http/impl/io/PoolingHttpClientConnectionManagerBuilder.html
- https://hc.apache.org/httpcomponents-client-5.5.x/current/httpclient5/apidocs/org/apache/hc/client5/http/impl/classic/HttpClientBuilder.html
- https://hc.apache.org/httpcomponents-client-5.6.x/current/httpclient5/apidocs/org/apache/hc/client5/http/ssl/ClientTlsStrategyBuilder.html — TLS guidance; execution must compile the selected 5.6.6/core5.4.4 APIs.
- https://hc.apache.org/httpcomponents-client-5.5.x/index.html ; https://repo.maven.apache.org/maven2/org/apache/httpcomponents/client5/httpclient5/maven-metadata.xml ; https://repo.maven.apache.org/maven2/org/apache/httpcomponents/client5/httpclient5/5.5.2/ ; https://repo.maven.apache.org/maven2/org/apache/httpcomponents/client5/httpclient5/5.6.6/ — origin/version/date.
- https://www.postgresql.org/docs/current/explicit-locking.html ; https://www.postgresql.org/docs/current/sql-select.html — lock compatibility / SKIP LOCKED.
- https://raw.githubusercontent.com/OWASP/CheatSheetSeries/master/cheatsheets/Server_Side_Request_Forgery_Prevention_Cheat_Sheet.md — official fallback after website 403; DNS / redirect / private addresses.
- https://www.iana.org/assignments/iana-ipv4-special-registry/iana-ipv4-special-registry-1.csv ; https://www.iana.org/assignments/iana-ipv6-special-registry/iana-ipv6-special-registry-1.csv — special range facts.
- https://raw.githubusercontent.com/OWASP/ASVS/v4.0.3/4.0/en/0x11-V2-Authentication.md
- https://raw.githubusercontent.com/OWASP/ASVS/v4.0.3/4.0/en/0x12-V3-Session-management.md
- https://raw.githubusercontent.com/OWASP/ASVS/v4.0.3/4.0/en/0x12-V4-Access-Control.md
- https://raw.githubusercontent.com/OWASP/ASVS/v4.0.3/4.0/en/0x13-V5-Validation-Sanitization-Encoding.md
- https://raw.githubusercontent.com/OWASP/ASVS/v4.0.3/4.0/en/0x14-V6-Cryptography.md — category version 4.0.3.

Repository primary: CONTEXT/REQUIREMENTS/ROADMAP/STATE/config/Phase 2 summaries 01–04 / bots architecture; bot catalog / commands / service / controller; MessageService/Repository/Row/BroadcastListener; V47/V48; User/UserRepository/JWT/SecurityConfig/Headers/DirectConversationCreator/GroupService/BlockService/AccountDeletion; Android Bots VM / DTO / API / repo / sheet / SlashCommandRules / Profile / navigation / layouts / version catalog; FeatureItSupport/BotTestSupport/gate docs. Bounded rg/Get-Content, no tests/services.

### Secondary/Tertiary

No community or training factual claims. slopcheck result only audit with metric caveat, not popularity authority. [VERIFIED session]

## Metadata

**Confidence:** stack HIGH (existing pins / official APIs); new HTTP dependency MEDIUM (SUS measurement + targeted advisory / compile gate); architecture MEDIUM (design needs real DB races); pitfalls HIGH for static identity / lock gaps, MEDIUM for new guard proofs.

**Research date:**2026-12-22. **Valid until:**2027-01-21 stable guidance; refresh dependency advisories / dynamic docs before install within 7 days. [ĐỀ XUẤT]

**Planning revision:** 19 sequential plans in six logical feature groups; API ownership / DTO / schema / locks / queue / HTTPS / native gates defined. Planning only; compile/runtime validation remains pending and commits belong to root. [VERIFIED taskinstruction]

# Phase 2: Bots and Slash Commands - Research

**Researched:** 2026-12-22
**Domain:** Built-in bot execution in Spring/PostgreSQL chat and Android Java composer
**Confidence:** HIGH for code integration and product contract; MEDIUM for build environment until executable gates run.

<user_constraints>
## User Constraints (from CONTEXT.md)

### Locked Decisions

- The user delegates research, planning and implementation; routine product choices are autonomous.
- Ship a usable built-in utility bot (start/help, echo, UTC time, bounded roll or equivalent useful commands) with a catalog/handler extension pattern; exact useful catalog is determined in research.
- Support `/command` and `/command@bot arguments` at the start of plain-text messages. Keep ordinary texts, attachments and encryption transport intact. Define unknown and ambiguous command feedback.
- Bot processing is scoped to explicitly enabled conversations and commands; bots do not read unrelated history or invoke an AI provider.
- Group bot management follows existing administrator rules; direct-chat enabling is member authorized. Encrypted chat processing is unavailable and clearly explained.
- Replies are distinguishable as bots, durable and compatible with normal history/realtime/inbox. Concurrent REST/WS retries must not duplicate bot execution/replies or recurse.
- Android exposes Bots from chat, displays catalog/installed state/help, and shows filtered slash suggestions above the composer. Selection inserts text; sending continues through existing offline/retry message transport.
- Use Vietnamese/English resources, current theme components and view lifecycle/cancellation conventions.
- No external arbitrary webhooks or public bot credential API in this phase; document built-in extension hooks and feature scope accurately.

### Agent Discretion

The user authorized autonomous routine decisions. The following API, catalog and synchronous execution design were agreed with the orchestrator during research.

### Deferred Ideas (OUT OF SCOPE)

External arbitrary webhooks, third-party bot credentials, public Bot API, AI provider calls and full Telegram protocol compatibility.
</user_constraints>

<phase_requirements>
## Phase Requirements

| ID | Description | Research Support |
|----|-------------|------------------|
| BOT-01 | Authenticated built-in profile and command discovery | Fixed catalog, public authenticated GET, exact DTO below |
| BOT-02 | Idempotent authorized conversation management | Separate installation table, parent lock and current-role checks |
| BOT-03 | Parsing, targeting, arguments and feedback | Pure bounded parser/router and two real catalogs |
| BOT-04 | Durable attributed normal replies without duplicates | Dedicated user identities, original send transaction, existing insert/event pipeline |
| BOT-05 | Android management/help/suggestions and lifecycle | Feature API/repository/ViewModel plus existing composer and overflow hooks |
| BOT-06 | Permissions, E2EE, recursion, blocks and races | Source guards and PostgreSQL tests against actual lock/idempotency boundaries |
| BOT-07 | Bilingual UI, docs and GSD evidence | Additive bot resources, architecture/usage docs, independent checking |
</phase_requirements>

## Summary

Use two built-in bots: `helper_bot` with `/start`, `/help`, `/echo`, `/time`; `dice_bot` with `/start`, `/help`, `/roll`. Two catalogs make explicit targeting and ambiguity behavior meaningful. Keep catalog metadata and bounded handlers in Java; persist installation state and bot sender identities in PostgreSQL. This is an authorized product decision, not a claim of Telegram compatibility.

Execute the selected built-in handler synchronously inside the original `MessageService.send` transaction after the source has been created and its event published. Bot replies use the existing durable TEXT insert/change-version/inbox/event path, a dedicated bot user as sender, and a deterministic client UUID based on source message ID plus bot ID. Keep installations outside `conversation_members`, preserving two-human DIRECT, group roster, E2EE device and streak invariants. [VERIFIED: codebase `MessageService.java:294-425`, `MessageRepository.java:44-108`, `ConversationMemberRepository.java`]

Telegram documents slash commands, command selection after typing `/`, global `/start` and `/help`, explicit `/command@this_bot`, and avoiding bot-to-bot loops. This feature uses those interaction conventions with a deliberately smaller internal execution model. [CITED: https://core.telegram.org/bots/features#commands] [CITED: https://core.telegram.org/bots/api#botcommand] [CITED: https://core.telegram.org/bots/faq#what-messages-will-my-bot-get]

**Primary recommendation:** Integrate built-in command execution into the existing transactional message path; add a separate Android Bots feature and composer suggestion controller without replacing offline message delivery.

## Architectural Responsibility Map

| Capability | Primary Tier | Secondary Tier | Rationale |
|------------|--------------|----------------|-----------|
| Catalog and command definitions | Backend | Android display | One server definition shared by discovery, routing and suggestions |
| Install/remove and permissions | Backend | PostgreSQL | Current membership/admin/block/E2EE checks must be authoritative |
| Parse/routing/handler execution | Backend | — | Every transport must produce the same bounded result |
| Installation and reply idempotency | PostgreSQL | Backend | Durable unique keys and transaction rollback cover retries/crashes |
| Suggestions and command insertion | Android | Backend catalog | Local filtering avoids network calls for each keystroke |
| Sending command texts and displaying replies | Existing chat transport | PostgreSQL/Android Room | Reuse offline retry, sync, history and realtime |

These assignments are implementation decisions grounded in the existing shared REST/STOMP `MessageService.send` and Android repository architecture. [VERIFIED: `SendMessageRequest.java`, `MessageCreatedEvent.java`, `ChatViewModel.java:1374`, `MessageRepository.java`]

## Standard Stack

| Existing dependency | Version | Use | Provenance |
|---------------------|---------|-----|------------|
| Spring Boot / Spring transactions | 3.5.16 | Controller/service/auth/transaction boundaries | [VERIFIED: `server/pom.xml:10`] |
| Java backend target | 21 | Records, pure parser and handlers | [VERIFIED: `server/pom.xml:21`] |
| Flyway | 11.13.3 | Add installation schema and sender seed migration | [VERIFIED: `server/pom.xml:31`] |
| PostgreSQL JDBC | 42.7.12 | Existing native inserts/locks | [VERIFIED: `server/pom.xml:28`] |
| Retrofit / Moshi | 2.11.0 / 1.15.1 | Bots API DTOs/network | [VERIFIED: `android/gradle/libs.versions.toml`] |
| RxJava / RxAndroid | 3.1.9 / 3.0.2 | Cancellable API subscriptions | [VERIFIED: version catalog] |
| Android Lifecycle | 2.8.7 | ViewModel/LiveData state | [VERIFIED: version catalog] |
| Material Android | 1.12.0 | Current dialog/sheet/buttons/theme | [VERIFIED: version catalog] |
| JUnit/Mockito | Android 4.13.2 / 5.14.2; backend inherited JUnit 5 | Pure unit/lifecycle behavior tests | [VERIFIED: version catalog, `server/pom.xml`, existing test imports] |

No package installation or version upgrade is required. Package legitimacy installation audit is therefore inapplicable. Do not introduce another bot framework or parser dependency for this bounded built-in catalog.

## Exact API and DTO Contract

The following contract was approved by the orchestrator and is a locked implementation decision for backend/Android plans.

```text
GET    /api/v1/bots
       -> List<BotDto>
GET    /api/v1/conversations/{id}/bots
       -> ConversationBotsDto
PUT    /api/v1/conversations/{id}/bots/{username}
       -> ConversationBotsDto
DELETE /api/v1/conversations/{id}/bots/{username}
       -> ConversationBotsDto

BotDto {
  id: UUID,                         // also durable bot sender identity
  username: String,                 // helper_bot or dice_bot
  displayName: String,              // clearly includes Bot identity
  description: String,
  installed: boolean,
  commands: List<BotCommandDto>
}
BotCommandDto { command: String, description: String, usage: String }
ConversationBotsDto {
  bots: List<BotDto>,                // ALL catalog entries with installed flag
  canManage: boolean,
  available: boolean,
  unavailableReason: String|null    // stable E2EE / BLOCKED code
}
```

Authenticated global catalog does not expose conversation membership/state. Conversation endpoints check existence then current membership. Ordinary GROUP members can read installed/catalog state and use commands but receive `canManage=false`; mutation requires current ADMIN. DIRECT members may manage unless block/E2EE prevents bot use. Install/remove are idempotent, return refreshed full state, and reject unknown usernames with typed existing API validation/not-found errors. An encrypted or blocked conversation returns `available=false`, `canManage=false` and a stable reason for display; mutation returns existing typed errors. [DECISION; existing error/authorization patterns VERIFIED: `GroupService.java:642-671`, `ApiErrorCode.java`, `MessageService.java:342-360`]

No new `senderBot` wire/Room field is needed: sender UUID differs from human UUID and durable display name contains bot identification. Keep all `MessageResponse` constructors unchanged. DIRECT chat may normally hide sender labels; ensure visible bot attribution in its response text/header using catalog identity or an explicit `Helper Bot`/`Dice Bot` name prefix, while GROUP already supports sender display names. [VERIFIED: `MessageResponse.java`, `ChatMessage.java`, `MessageViewTypeMapper.java`, `MessageBubbleBinder.java`; attribution presentation is DECISION]

## Architecture Patterns

```mermaid
flowchart TD
  A[Android composer or REST/STOMP caller] --> B[Existing authenticated message send]
  B --> C[Membership + source validation + parent/idempotency/conversation locks]
  C --> D{Existing source key?}
  D -->|Yes| E[Replay original source only]
  D -->|No| F[Insert source and publish durable event]
  F --> G{Eligible plain command and enabled bot?}
  G -->|No| H[Commit ordinary message]
  G -->|Yes| I[Parse and route within fixed catalog]
  I --> J[Bounded deterministic built-in handler]
  J --> K[Insert bot reply with deterministic client key]
  K --> L[Advance chat pointer/version and publish reply event]
  L --> M[Commit both rows]
  M --> N[Existing AFTER_COMMIT realtime/inbox fan-out]
```

### Backend component responsibilities

| Component | Responsibility |
|-----------|----------------|
| `bot/BotCatalog` | Static bot IDs, metadata and command definitions; extension registry |
| `bot/SlashCommand` parser/rules | Anchored bounded parsing, lowercase command/target, arguments |
| `bot/BotCommandRouter` / handler | Installed-only routing and bounded response generation |
| `bot/BotService` + repository | Catalog/installation endpoints, transaction permission checks |
| `bot/BotController` | Authenticated API DTOs |
| MessageService integration | Validate source eligibility, dispatch once, persist attributed reply using existing mechanics |
| New Flyway migration | Seed dedicated non-authenticating bot users and `conversation_bots` with unique conversation/bot key |

Names above are recommendations; responsibilities/contract are fixed. Existing bot module search found no bot-specific implementation, while existing raw substring search for `bot` also matched `both` and `bottom`; use word boundaries in later audits. [VERIFIED: codebase searches]

### Transaction and lock rules

`send()` currently checks membership and payload, locks user parents, locks the `(senderId, clientMessageId)` advisory key, locks conversation, then rechecks membership and replays existing source early. It resolves direct blocks, validates encryption, allocates change version, inserts source, advances shared pointer unless peer-suppressed, advances human sender watermark, records human streak, and publishes `MessageCreatedEvent`. [VERIFIED: `MessageService.java:294-425`]

Place built-in dispatch after source-event publication and only when `created=true`. This preserves source-before-reply event registration and makes duplicate transports skip all handlers. Never call public `send(botUserId,...)`: bots are deliberately not conversation members; never publish an event listener that recursively executes bot TEXT replies. Do not run a second handler through source replay, edit, forward or SYSTEM paths. [DECISION based on VERIFIED source replay/event boundaries]

The internal bot reply writer runs in the already locked original transaction: derive deterministic UUID from source message ID and bot ID, probe/insert once, allocate a new change version, reuse `insertIgnoringDuplicateKey` with type TEXT and `replyToId=sourceId`, read back normal row, advance last-message pointer and publish ordinary creation event. It must not advance a human read watermark over its newly received bot reply or record human streaks. Bound replies to existing 10,000-character content contract. [VERIFIED: `MessageRepository.java:65-108`, `MessageService.java:364-425`, `MessageService.java:779-809`, `SendMessageRequest.java`; writer sequence is DECISION]

Installation mutation uses the same user-before-conversation parent lock order and validates current role after the conversation lock; this serializes with send and group membership/role changes. Bot sender rows must already exist before reply inserts. Migration seeds identities; integration tests that `TRUNCATE users CASCADE` must explicitly reseed bot users in setup because Flyway does not rerun after truncate. Do not create/lock a bot user parent late while holding a conversation lock if another path can take bot-user then conversation locks. [VERIFIED: `GroupService.java`, `SecurityITBase.java:104`, `MessageService.java:1218-1313`, PostgreSQL FK usage in `V1__init.sql`]

### Source eligibility and privacy

Dispatch only for a newly created, non-deleted, non-expired plain TEXT source with no encryption, non-E2EE conversation, non-peer-suppressed source, valid enabled bot(s), and human sender. A direct block must produce no additional bot row or block-disclosing feedback; existing suppressed-message behavior remains unchanged. E2EE may be enabled after installations exist: retain installations if desired, but return unavailable state and skip all processing under the conversation lock until plaintext is allowed again. Bot handler input is the current command and immutable source IDs/time, not history or member secrets. [DECISION based on VERIFIED block/E2EE checks in `MessageService.java:342-499`, disappearing insert in `MessageRepository.java`, CONTEXT privacy constraints]

### Parsing/routing policy

Use a pure anchored parser equivalent to `^/([a-z0-9_]{1,32})(?:@([a-z0-9_]{1,32}))?(?:\\s+([\\s\\S]*))?$`; choose and test case normalization consistently. Bot API command metadata permits lowercase English letters, digits and underscores and a 1–32 character command name. [CITED: https://core.telegram.org/bots/api#botcommand]

Product decisions: leading `/` at position zero only; trim trailing argument whitespace without altering embedded argument text; no command embedded in ordinary sentences; no suggestions once arguments are being edited. Limit parsing to normal text maximum, command/target to 32, bounded output, and `/roll` sides to e.g. 2–100. `/time` uses immutable source `createdAt` in UTC, `/roll` derives a stable result from immutable source ID and bounded sides; neither retries nor tests depend on wall-clock/random state.

For an explicit enabled target, execute its known command or reply with its help/unknown-command guidance. For unqualified commands supported by exactly one installed bot, route there. For multiple candidates, produce one deterministic guidance reply listing qualified invocations; choose stable catalog order for the guidance author. No installed bot means an ordinary slash message without invented bot response. Unknown/uninstalled explicit targets with other bots installed produce one bounded routing guidance response using a stable installed bot; never enable implicitly. `/help` shared by both bots is the ambiguity regression. [DECISION]

### Android integration

Use existing feature-local `PollApi`/module/repository or label Rx/LiveData conventions: Bots feature API DTOs, repository interface for fake callbacks, production Retrofit implementation, Hilt provider and ViewModel owning state/request cancellation. Load conversation bots on open/resume and after management success; use immutable state with loading/loaded/error/mutating flags and epoch checks so canceled or earlier conversation results cannot publish. Observe through the view lifecycle and release view references on destruction. [VERIFIED: `feature/poll/PollApi.java`, `PollRepository.java`, `PollModule.java`, `RetrofitPollRepository.java`, `LabelDialogFragment.java`; epoch/state shape is DECISION]

`ChatFragment.showMoreOptions()` builds a label/action list around line 1970 and dispatches actions in `onChatMenuItemSelected`; add Bots there. Composer TextWatcher around lines 473–490 already coordinates draft changes and mention suggestions. `configureMentionPicker` and `updateMentionPicker` use a RecyclerView immediately above the composer, hide it for no query, and insert text through existing draft state. Add an independent slash suggestion panel/controller at that position and coordinate visibility with mentions; `/help@helper_bot` must not trigger a member-mention picker. On selection insert `/command@username ` and place cursor at end, preserving arguments when replacement behavior is explicitly supported/tested. Do not immediately send. [VERIFIED: `ChatFragment.java:473-601`, `ChatFragment.java:1970-2055`; suggestion behavior is DECISION]

Preserve `ChatViewModel.send()` and `MessageRepository` offline/retry transport. Hide suggestions while editing, blocked, E2EE, not loaded/unavailable, empty result, or ordinary text. Management UI supports loading, retry, read-only GROUP state, no installed bots, per-bot installed state and command usage/help; scope requests to current conversation/session. Use existing theme colors/styles, minimum touch targets, content descriptions and bilingual `bot_*` resources. Existing strings contain unrelated uncommitted E2EE changes: executors add only bot resources and must not commit entire shared strings files. [VERIFIED: initial git status, `ChatViewModel.java:1374`, `LabelDialogFragment.java`, CONTEXT]

## Don't Hand-Roll

| Problem | Avoid | Reuse |
|---------|-------|-------|
| REST/STOMP retry consistency | Separate command-send endpoint bypassing outbox | Original message send and sender/client unique key |
| History and realtime | Ephemeral UI-only bot response | Normal MessageResponse/message persistence/events |
| Atomic bot execution | In-memory seen-ID cache / AFTER_COMMIT-only handler | Original DB transaction plus deterministic reply key |
| User/group security | Android-only disabled buttons | Existing backend membership/current ADMIN checks |
| Crypto | Server decryption or custom bot E2EE | Explicit unavailable state and no encrypted processing |
| UI framework/style | New navigation/theme stack | Existing Java fragments, Material, Hilt and LiveData |

These recommendations follow existing verified boundaries, not new package requirements.

## Common Pitfalls

1. **DIRECT roster corruption:** Adding a bot as a third member breaks two-human peers, devices and streak semantics. Keep installations separate. [VERIFIED: `ConversationService.java`, `MessageService.java` DIRECT logic]
2. **Reply lost after crash:** An AFTER_COMMIT handler can fail after source commit and transport replay then skip execution. Keep bounded built-ins transactional. [DECISION; verified source replay early return]
3. **Bot labeled as human:** Reusing `postSystemMessage` authors acting human. Dedicated bot UUID/display name must survive history/realtime/Room. [VERIFIED: `MessageService.java:779-809`]
4. **Duplicate or recursive replies:** Event callbacks see replay flags and bot messages; direct created-source dispatch avoids both. [VERIFIED: `MessageCreatedEvent.java`]
5. **Hidden block leak:** A suppressed source must not advance inbox via bot reply. Gate eligibility before reply. [VERIFIED: `MessageService.java:342-409`]
6. **Tests erase seeds:** Existing IT bases truncate users cascade. Reseed bots explicitly before tests, not via assumption that migration runs again. [VERIFIED: `SecurityITBase.java`]
7. **Role/session race:** Current ADMIN must be checked under transaction locks; UI requests require epochs and cancellation. [VERIFIED: `GroupService.java:659-671`; epoch mechanism recommended]
8. **Catalog drift:** Suggestions should use server command definitions rather than independently hardcoded client commands. [DECISION]

## Code Examples

Existing canonical durable creation pattern, to adapt within MessageService rather than independently copying transport behavior:

```java
// Source: server/src/main/java/com/nexachat/message/MessageService.java
allocateChangeVersion(conversationId);
messageRepository.insertIgnoringDuplicateKey(conversationId, botId, replyClientId,
        Message.Type.TEXT.name(), content, sourceId, false);
MessageRow row = messageRepository.findRowBySenderAndClientMessageId(botId, replyClientId)
        .orElseThrow(() -> ApiException.of(ApiErrorCode.INTERNAL_ERROR,
                "Bot reply insert/read-back inconsistency"));
conversationRepository.advanceLastMessage(conversationId, row.id(), row.seq());
eventPublisher.publishEvent(new MessageCreatedEvent(conversationId, toBroadcastResponse(row)));
```

Example is a recommended adaptation; the underlying insert/read-back/pointer/event methods were verified. Do not expose this bypass as a public bot-authored send endpoint.

## Validation and Environment

`.planning/config.json` sets `workflow.nyquist_validation=false`, so no Nyquist validation architecture is required. Meaningful functional tests remain required by CONTEXT. [VERIFIED: config]

| Dependency | Observed availability | Evidence / next gate |
|------------|-----------------------|----------------------|
| Maven | 3.9.11 | `mvn -version` verified |
| Backend Java | Oracle 23 executable; Java target 21 | `java -version`, POM; backend compile/test must confirm |
| Node | Available | Initial tool discovery |
| Docker client | Available, Linux daemon absent | `docker info` failed missing dockerDesktopLinuxEngine pipe |
| PostgreSQL | Not verified by researcher | Use disposable `IT_DB_URL` database; orchestrator must locate local service/binary or bring up daemon |
| Android Gradle wrapper | 8.14.3 configured | `android/gradle/wrapper/gradle-wrapper.properties` |
| Android SDK/Java21 runtime | Not yet verified | No JAVA_HOME/ANDROID_HOME/local.properties observed in researcher commands; discover installed SDK/JBR or Gradle toolchain during build |
| ADB | Available, no attached device | `adb devices` empty |
| Context7/ctx7 | Not discovered | Official Telegram docs fetched directly; no library installation needed |

### Required executable gates

New backend unit cases cover parser boundaries, target routing, unknown/ambiguous results, bounded roll/echo and deterministic output. New PostgreSQL/API IT covers authenticated catalog, current GROUP permissions, idempotent install/remove, two-human DIRECT roster, normal attributed reply history/inbox, command retry, simultaneous identical source send, no bot recursion, E2EE, block/suppression and removal/send serialization. Verify real event fan-out where practical. Unit mocks cannot establish PostgreSQL ordering/transaction guarantees. [DECISION based on existing `MessageFlowIT.java`, `MessageTransportIdempotencyIT.java`, `MessageCommitOrderIT.java`]

Existing integration profile validates JPA schema and runs actual Flyway migrations; tests take datasource overrides through `IT_DB_URL`, `IT_DB_USER`, `IT_DB_PASSWORD`. Several suites default to localhost:5433 databases with different names, so provide an explicit disposable database for this phase and do not reset a user's live database. [VERIFIED: `application-it.yml`, `MessageFeatureFlowIT.java:55-57`, `V39MigrationTest.java:28`, `SecurityITBase.java:60-65`]

```text
Backend focused unit: mvn -f server/pom.xml -Dtest=Bot*Test -Dsurefire.failIfNoSpecifiedTests=false test
Backend actual DB:    mvn -f server/pom.xml -Dit.test=Bot*IT -DfailIfNoTests=false verify
Android JVM:          android/gradlew.bat -p android :app:testDebugUnitTest --tests "com.nexachat.feature.bot.*"
Android APK:          android/gradlew.bat -p android :app:assembleDebug
```

Commands are plan templates; executor must adjust shell quoting/build flavor and actual test class names. Android tests should use fake callbacks to prove stale load/mutation cancellation and pure suggestion matching/insertion behavior, not just source-text string checks. Device interaction remains a documented limitation until an emulator/device is available. [DECISION; frameworks verified]

## Security Domain

Security enforcement is not disabled in config. Applicable controls below are project implementation categories, not a certification claim. [VERIFIED: `.planning/config.json`]

| ASVS category | Applies | Existing/required control |
|---------------|---------|---------------------------|
| V2 Authentication | Yes | Existing JWT principal on every Bots endpoint; bot users cannot authenticate |
| V3 Session Management | Yes | Existing server session checks and Android token/session request fences |
| V4 Access Control | Yes | Current membership/current GROUP admin; separate global catalog from scoped state |
| V5 Input Validation | Yes | UUID/known username, bounded command/arguments/output; parameterized SQL |
| V6 Cryptography | Yes | Never process encrypted sources; no new crypto or third-party bot secrets |

Threats: unauthorized installation/removal (role/membership locks), command privacy leaks (scope/block/E2EE gates), duplicate/replayed effects (transaction/unique keys), resource exhaustion (bounded deterministic handlers), bot-to-bot loops (created human source only), UI session leakage (epoch/cancel). [DECISION based on verified existing guard patterns]

## Assumptions Log

No unverified external package or compatibility claims are required. Product choices are explicitly labeled decisions authorized by CONTEXT. Build/runtime availability not observed is explicitly marked unverified above and must be resolved through executable gates.

## Open Questions (RESOLVED)

1. RESOLVED: Plan 01 must locate/start a disposable PostgreSQL instance and run V47 Flyway/API tests; plan 02 must locate a compatible task-local Android JDK/SDK and compile. Missing runtimes are failed executable gates, never passing assumptions. Docker was unavailable during research; device checks remain explicitly unverified without a device.
2. RESOLVED: Plan 01 prefixes every reply with the bot display name and @username, so DIRECT chat attribution is visible with existing message/bubble schemas.
3. RESOLVED: `/roll` defaults to six sides and accepts integer sides 2–100. Invalid input produces usage guidance. The source ID determines the repeatable result; tests assert these limits.

## Sources

### Primary documentation

- https://core.telegram.org/bots/features#commands — fetched; slash selection, syntax, global start/help.
- https://core.telegram.org/bots/api#botcommand — fetched; 1–32 lowercase command names and command metadata.
- https://core.telegram.org/bots/faq#what-messages-will-my-bot-get — fetched; explicit targets and bot loop exclusion.

### Primary local code

- `server/src/main/java/com/nexachat/message/MessageService.java` — send/replay/locks/E2EE/blocks/durable events/system author semantics.
- `server/src/main/java/com/nexachat/message/MessageRepository.java` — native idempotent insert and sender/client advisory locking.
- `server/src/main/java/com/nexachat/message/MessageCreatedEvent.java` — AFTER_COMMIT/replay semantics.
- `server/src/main/java/com/nexachat/message/dto/MessageResponse.java` and `SendMessageRequest.java` — canonical wire schema and content bounds.
- `server/src/main/java/com/nexachat/conversation/GroupService.java` and `ConversationMemberRepository.java` — current membership/admin and inbox rules.
- `server/src/main/java/com/nexachat/user/User.java` and migration chain — durable user identities.
- `android/app/src/main/java/com/nexachat/feature/chat/ChatFragment.java`, `ChatViewModel.java`, feature poll/label modules — actual integration/lifecycle conventions.
- `server/pom.xml`, Android version catalog/wrapper, integration profiles/tests — existing dependencies and gates.

## Metadata

**Standard stack confidence:** HIGH, read from project manifests; no dependency changes.
**Architecture confidence:** HIGH, concrete send/lock/idempotency/state boundaries read and API approved.
**Pitfall confidence:** HIGH for persisted sender/roster/retry/block issues; MEDIUM for visual attribution until device inspection.
**Research valid until:** Source integration points or approved contract changes.

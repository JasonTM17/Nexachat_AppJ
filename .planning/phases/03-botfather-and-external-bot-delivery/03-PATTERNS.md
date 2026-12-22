# Phase 3: BotFather and External Bot Delivery — Pattern Map

**Mapped:** 2026-12-22. **Đơn vị phân loại:** 27 nhóm file/phạm vi; tên file mới là đề xuất cho planner.
**Nguồn:** 03-CONTEXT.md, 03-RESEARCH.md, 03-UI-SPEC.md đã approved; đọc mã hiện tại có phạm vi.
**Quy ước đường dẫn:** `S` = `server/src/main/java/com/nexachat/`; `A` = `android/app/src/main/java/com/nexachat/`; `R` = `android/app/src/main/res/`; `T` = `server/src/test/java/com/nexachat/`. Không có AGENTS.md hoặc thư mục skill cục bộ được phát hiện ở root.

## File Classification

| New/Modified File (theo nhóm) | Role | Data Flow | Closest Analog | Match Quality |
|---|---|---|---|---|
| S/user/User.java, UserRepository.java, human validators | model/service | CRUD | User, ActiveUserSupport, DirectConversationCreator, GroupService | exact |
| S/auth/JwtAuthFilter.java, UserAuthValidity, STOMP guards/security config | middleware | request-response/event-driven | JwtAuthFilter, current STOMP admission | exact |
| S/bot/BotOwnerService.java | service | CRUD | S/invite/InviteService.java | role-match |
| S/bot/BotOwnerController.java, owner request/response DTO | controller/model | request-response | GroupInviteController, BotController, UserController | exact |
| S/bot/BotTokenService.java, token generator/digest | service/utility | CRUD | InviteTokenGenerator, InviteService | role-match |
| S/bot/BotRegistryRepository.java, registry/profile/command DTO | model/service | CRUD | BotService JDBC, BotCatalog | exact |
| server/.../db/migration/V49__*.sql | migration | batch | V47__conversation_bots.sql, V48__bot_membership_boundary.sql | role-match |
| server/.../db/migration/V50__*.sql | migration | batch | V47 table/FK patterns | role-match |
| S/bot/BotCommandRouter.java, BotCommands.java | service/utility | transform | BotService.replyFor, BotCommands | exact |
| S/bot/BotUpdateRepository.java, source/update DTO | model/service | CRUD | BotService JDBC, MessageRepository | role-match |
| S/message/MessageService.java, MessageBroadcastListener.java | service | event-driven | current private postBotReply + AFTER_COMMIT | exact |
| S/bot/BotApiController.java, BotTokenAuthFilter.java | controller/middleware | request-response | BotController / JwtAuthFilter structural patterns | role-match |
| S/bot/BotPollingService.java, poll lease/mode repository | service | streaming | MessageRepository advisory SQL; no polling consumer | partial |
| S/user/UserBlockService.java, lifecycle fences | service | CRUD | current sorted parent locks, DirectConversationCreator | exact |
| S/bot/WebhookSecretCipher.java, properties/config | utility/config | transform | RefreshReplayCipher/Properties/Configuration | role-match |
| S/bot/WebhookDestinationPolicy.java, pinned HTTPS transport | utility/service | request-response | Không có public-DNS pinning analog | none |
| S/bot/BotWebhookWorker.java, claim/ACK/retry repository | service | batch/event-driven | RefreshReplayCleanup scheduler, JDBC transaction patterns | partial |
| A/feature/bot/MyBotsApi.java, owner/discovery DTO | route/model | request-response | BotApi, BotDto, ConversationBotsDto | exact |
| A/feature/bot/MyBotsRepository.java, RetrofitMyBotsRepository.java, BotModule.java | service/provider | request-response | BotRepository, RetrofitBotRepository, BotModule, ApiCalls | exact |
| A/feature/bot/MyBotsViewModel.java, BotCommandsEditorRules.java | store/utility | event-driven/transform | BotsViewModel, SlashCommandRules | exact |
| A/feature/bot/BotsViewModel.java, discovery state/paging | store | event-driven | existing BotsViewModel; UserBlockService keyset shape | exact |
| A/feature/profile/ProfileFragment.java, R/layout/fragment_profile.xml, R/navigation/nav_main.xml | component/config | event-driven | profile SettingsRow navigation | exact |
| A/feature/bot/MyBotsFragment.java, ManageBotFragment.java + owner layouts | component | event-driven | ProfileFragment, BotsBottomSheetFragment, Material inputs | role-match |
| A/feature/bot/BotTokenReceipt*.java, clipboard/window seams | component/utility | event-driven | NexaBottomSheetFragment shape only; no complete receipt analog | partial |
| A/feature/bot/BotsBottomSheetFragment.java, SlashCommandRules.java, A/feature/chat/ChatFragment.java + both chat layouts | component/utility | event-driven/transform | current bot sheet/result/composer | exact |
| server bot tests; Android bot tests; focused tools checks | test | batch/event-driven | FeatureItSupport, BotConcurrencyIT, FakeOpenAiServer, BotsViewModelTest | exact |
| tools external polling/webhook examples; API/config/testing docs; shared strings/env/docker/index | utility/config | request-response/batch | existing tools conventions/docs; no external Bot API example | partial |

## Pattern Assignments

### 03-01 — identity, registry, owner/token

**Owner controller/DTO:** copy imports `S/bot/BotController.java:3-9` (`JwtPrincipal`, `ApiErrorCode`, `ApiException`, Spring annotations, `List`, `UUID`). Constructor injection; keep transport thin. `S/invite/GroupInviteController.java:42-46`:
```java
public ResponseEntity<InviteLinkResponse> createOrRotateInviteLink(
        @AuthenticationPrincipal JwtPrincipal principal,
        @PathVariable UUID conversationId,
        @Valid @RequestBody(required = false) CreateInviteLinkRequest request) {
```
**Owner authorization/serialization:** `S/invite/InviteService.java:102-105`:
```java
lockActiveUsers(callerId);
conversationRepository.findByIdForUpdate(conversationId)
        .orElseThrow(() -> ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"));
requireCurrentAdmin(conversationId, callerId);
```
Adapt to locked HUMAN owner + owned bot, not group-admin authority. InviteTokenGenerator provides digest/constant-time comparison conventions; its reusable link response is **not** a one-time bot receipt contract. Token issuance needs its own idempotency marker and secret-free replay response.

**Registry/JDBC:** `S/bot/BotService.java:13-16,25-33` uses `JdbcTemplate`, `@Service`, transactional annotations and constructor injection. Keep atomic commands replacement/quota/username uniqueness inside the transaction. `V47__conversation_bots.sql:17-20`:
```sql
CREATE TABLE conversation_bots (
    conversation_id UUID NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    bot_id UUID NOT NULL REFERENCES users(id),
    installed_by UUID REFERENCES users(id) ON DELETE SET NULL,
```
V49 generalizes V47 credential checks and V48 roster boundary to immutable `account_kind`; preserve historical user/message FK parents. `User.java:45-46` fixes `display_name` at 60: bot name max60. `User.role` remains authorization role, not account classification. HUMAN guard must cover JWT validity/cache, STOMP, credential and roster writers.

### 03-02 — router, queue, polling, replies, discovery

**Reply/source transaction:** `S/message/MessageService.java:451-455`:
```java
/** The source send transaction owns all parents; this bypass is private and never credits a human read/streak. */
private void postBotReply(UUID conversationId, MessageRow source, com.nexachat.bot.BotCommands.Reply reply) {
    UUID replyKey = UUID.nameUUIDFromBytes(("nexachat:bot:" + source.id() + ":" + reply.bot().id())
            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    if (messageRepository.findRowBySenderAndClientMessageId(reply.bot().id(), replyKey).isPresent()) return;
```
Extract only the needed writer seam; preserve replay fingerprint, sequence, visibility, no human read/streak credit. Dynamic source→update insertion belongs to source transaction; built-in reply remains supported.

**Broadcast:** `S/message/MessageBroadcastListener.java:52-55`:
```java
@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
public void onMessageCreated(MessageCreatedEvent event) {
    EventEnvelope envelope = EventEnvelope.of(
            WsEventType.MESSAGE_CREATED, event.conversationId(), event.message());
```
Use existing message event/history path; network webhook execution must run outside source transaction. Poll lease/consumer mode/generation/ACK predicates are new; copy SQL idiom, not advisory-lock lifetime as a durable lease. `S/message/MessageRepository.java:40-43`:
```sql
SELECT pg_advisory_xact_lock(hashtextextended(
    CAST(:senderId AS text) || ':' || CAST(:clientMessageId AS text), 0))
)
SELECT 1 FROM lock_acquired
```
**Discovery:** keep existing `BotController.java:16-19` GET `/bots` returning `List<BotCatalog.BotDto>`; add separate GET `/bots/discover` page. Use `UserBlockService.java:102-114` limit+1/nextCursor idiom but bind discovery cursor to normalized query and username/id ordering. Conversation DTO must retain complete installed dynamic profiles (max32) plus built-in profiles, independent of discovery pages.

### 03-03 — secure webhook

**Cipher:** copy crypto imports from `S/auth/RefreshReplayCipher.java:8-18`; new domain-specific AAD and typed safe failure. Lines81-86:
```java
Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, nonce));
cipher.updateAAD(aad(userId, predecessorId, successorId, keyDigest, rotatedAt, replayUntil));
return new EncryptedPayload(nonce, cipher.doFinal(objectMapper.writeValueAsBytes(response)));
```
Use Properties/Configuration for injected settings; missing key fails configuration, never plaintext fallback. `RefreshReplayCleanup.java:28-31` supplies `@Scheduled` + transaction skeleton only. Claim/ACK/retry and generation fence are new; transport/public IP policy follows RESEARCH, with no redirect or proxy/DNS bypass.

### 03-04 — Android DTO/repository/state

**Repository imports:** `A/feature/bot/RetrofitBotRepository.java:3-12` uses ErrorResponse, IOException, Supplier, Retrofit Call/Response and okhttp ResponseBody. Cancellable factory and verified DTO copies; typed errors, never raw exception UI. Lines67-71:
```java
@Override public void onResponse(Call<T> ignored, Response<T> response) {
    synchronized (gate) {
        if (gate.cancelled) return;
        if (!response.isSuccessful()) {
            result.failure(mapFailure(response.code(), response.errorBody()));
```
Reuse ApiCalls/TokenRefresher normal owner JWT path and Hilt BotModule. Owner DTOs must exclude token/secret; issuance response is a separate transient channel.

**ViewModel:** `A/feature/bot/BotsViewModel.java:151-155`:
```java
private void complete(Request request, ConversationBotsDto data, BotRepository.Failure failure) {
    mainExecutor.execute(() -> sessions.runIfCurrent(request.stamp, () -> {
        synchronized (lock) {
            if (!isCurrent(request)) return;
```
Copy constructor seams (67-71), session subscription, admission+publication fences (188-202), cancellation/onCleared. Extend owner scope with bot/request identity and search scope with query/cursor; confirmed state stays separate from drafts. Secret mutation uncertainty requires fetch reconciliation and fresh explicit action, not generic retry.

### 03-05 — navigation, forms, receipt, slash

**Profile row:** `A/feature/profile/ProfileFragment.java:188-191`:
```java
binding.blockedUsersRow.setTitle(getString(R.string.blocked_users_title));
binding.blockedUsersRow.setLeadingIcon(R.drawable.ic_block);
binding.blockedUsersRow.setOnClickListener(v ->
        NavHostFragment.findNavController(this).navigate(R.id.blockedUsersFragment));
```
Apply to My Bots entry before recoveryEmailRow, nav_main, native owner layouts and SettingsRowView/Material controls. NexaBottomSheetFragment supplies sheet/insets lifecycle, not secret storage. Receipt needs foreground-only event consumption, no Bundle/SavedState/token logging, secure-window ownership and clipboard ownership/deadline seams per approved UI-SPEC.

**Sheet selection:** `A/feature/bot/BotsBottomSheetFragment.java:186-190`:
```java
result.putString(CONVERSATION, conversationId);
result.putLong(SESSION, sessionEpoch);
result.putString(USERNAME, username);
result.putString(COMMAND, commandName);
getParentFragmentManager().setFragmentResult(RESULT, result);
```
Reuse current ChatFragment/SlashCommandRules composer path; recheck latest complete installed metadata at selection and insertion, preserve arguments/reply draft, no auto-send/enable. Both chat layouts remain in scope. Discovery pagination must not truncate slash metadata.

### 03-06 — integration/examples/evidence

**Race tests:** `T/bot/BotConcurrencyIT.java:48-51`:
```java
new TransactionTemplate(transactionManager).execute(tx -> {
    // Hold the sender's parent row until both real transports are waiting.
    // A start barrier alone could still let one attempt finish before the other enters SQL.
    jdbcTemplate.queryForObject("SELECT id FROM users WHERE id=? FOR UPDATE", UUID.class, bob.id());
```
Reuse BotTestSupport/FeatureItSupport real PostgreSQL setup, explicit transaction/latch schedules and rollback assertions. FakeOpenAiServer offers synthetic HTTP server lifecycle; add webhook response/delay cases. Android BotsViewModelTest covers ignored cancellation/reordered callbacks. External Python examples need actual new token-header API; never live provider calls. Focused tools checks can verify resource/source seams; device clipboard/font/TalkBack/orientation review stays pending.

## Shared Patterns

- **Auth isolation:** owner JWT routes `/bots/me`; external `X-NexaChat-Bot-Token` only under `/api/v1/bot-api`. JwtAuthFilter principal construction at89-93 is a structural analog, not permission to grant bot JWT/STOMP identity.
- **Errors/validation:** ApiException/ApiErrorCode on server; Bean Validation request DTO + transactional atomic checks; verifiedCopy and typed Failure on Android. Add required typed Bot API errors through existing error formatting.
- **Locks:** DirectConversationCreator:51-54 sorts users before FOR UPDATE; UserBlockService:71-75 locks FK parents in sorted order. Strengthen block/unblock fences to the canonical order in RESEARCH; current key-share alone is not proof of delivery exclusion.
- **Caching/logging:** S/config/SecurityHeadersFilter:43 sets `Cache-Control: no-store`; SecurityConfig:115-117 installs it after HeaderWriterFilter. Extend policy to credential-sensitive new routes including failures. A/core/network/NetworkModule:58-61 already uses BASIC + redacted Authorization; preserve stack, no need to replace it for body logging.
- **Ownership:** six executors run sequentially on main checkout. Root selectively stages EN/VI strings, env/docker/docs-index and planning metadata against dirty baseline.

## No Analog Found

No complete analog for public-DNS-pinned HTTPS transport, durable single-consumer polling lease/fenced webhook ACK, one-time owner receipt/clipboard security, or external Bot API Python examples. Use RESEARCH + approved UI-SPEC contracts; scheduler, crypto, JDBC and sheet analogs above cover only their listed structural pieces.

## Metadata

Search scope: targeted server bot/auth/user/invite/message/config/conversation, Android bot/profile/network, migrations V47/V48 and bot test anchors. Coverage: 15 exact, 7 role-match, 4 partial, 1 none (27 groups). Five primary analogs read with line numbers; supporting excerpts searched selectively. No builds, runtime certification or source changes performed.

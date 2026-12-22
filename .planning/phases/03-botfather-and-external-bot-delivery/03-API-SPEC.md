# Phase 3 — API, schema và khóa được chốt

Nguồn ưu tiên: 03-CONTEXT.md, quyết định orchestrator trong nhiệm vụ, 03-UI-SPEC.md approved, rồi 03-RESEARCH.md/03-PATTERNS.md. Các giá trị dưới đây là hợp đồng NexaChat. Không phải chứng nhận tương thích toàn bộ Telegram.

## Ranh giới thực thi

19 plan tuần tự trên checkout `codex/botfather-external-bots`; không worktree. Root sở hữu STATE/ROADMAP/REQUIREMENTS, selective staging strings EN/VI, .env.example, docker-compose và docs/README.md đang dirty. Executor giữ mọi sửa E2EE và recovery sentinel/thư mục cũ; commit exact owned paths. Root provision PostgreSQL16 test port55448; không dùng DB thật, không deploy/push/PR/gửi bot thật.

## Schema sẵn sàng từ 03-01

Tạo một migration mới `server/src/main/resources/db/migration/V49__dynamic_bot_registry.sql`; không sửa V47/V48. V49 tạo **toàn bộ schema thực** dưới đây, kể cả queue còn rỗng trước 03-06, để delivery projection/rotation/delete không đọc bảng chưa có. Không tạo DTO trả số lượng giả.

| Đối tượng | Hợp đồng |
|---|---|
| users.account_kind | HUMAN/BOT NOT NULL default HUMAN; immutable sau insert. Backfill hai built-ins. BOT suspended, role USER, phone/email/password/email_verified_at NULL, presence/seen false; giữ công thức sign-in anchor HUMAN. display_name 1–60, không widen VARCHAR60. |
| bots | id UUID PK/FK users, owner_id HUMAN nullable chỉ BUILTIN, kind BUILTIN/EXTERNAL, username lowercase unique cả tombstone, description≤512, enabled/deleted_at/metadata_version, token_hash BYTEA NULL hoặc32, credential_generation, delivery_generation, next_update_id default0, poll_ack_offset default0, created_at. Seed helper_bot/dice_bot và commands nguyên bản. |
| bot_commands | PK(bot_id,command), unique position theo bot; command ASCII [a-z0-9_] 1–32, description1–256, usage_suffix≤128, max100 dưới bot lock. Server dựng usage từ command+username+suffix. |
| conversation_bots | FK bot_id→bots thay static CHECK, installation_epoch UUID mới mỗi insert/reinstall; max32 dưới C lock. Cho remove tombstone/unavailable. |
| conversation_members | membership_epoch UUID default random mới mỗi insert/rejoin; không reset khi sửa role. Trigger reject mọi BOT insert/update, parent FOR SHARE. |
| bot_updates | PK(bot_id,update_id); unique(bot_id,source_message_id), FKs source/chat/sender, source_revision (messages.change_version), installation_epoch, requester_membership_epoch, current owner availability checked from users/bots at admission, created_at/expires_at; READY/CLAIMED/ACKED/DROPPED, attempts/next_attempt_at, lease_id/lease_until/claim_generation/drop_reason. Lưu references/revision/epoch, không snapshot plaintext. |
| bot_delivery | bot_id PK/FK, mode POLLING/WEBHOOK default POLLING, poll lease UUID/until, webhook_url, ciphertext/nonce/key_version, last_success_at/last_error_at/safe error code/next_retry_at. Generation chỉ authoritative ở bots.delivery_generation. |
| bot_credential_operations | (owner_id, operation_id UUID) unique, operation CREATE/ROTATE, fingerprint32, bot_id/generation; không token thô, không response chứa secret. |
| Index/SQL defenses | owner(created_at,id), username keyset, commands position, installs bot/chat, updates bot/state/id + READY next_attempt + expiry/source. Generic BOT credential/roster/registered-installation triggers; sorted parent locks trước cross-table validation. Không cross-table CHECK giả. |

Profile/name mutation phải update users.display_name cùng bots metadata trong một transaction. Tombstone giữ users/history/username; delete revoke, fence, DROP queue và clear webhook secret/config, không xóa message/FK parent. Credential tables/device/session/contact/human roster không nhận BOT; giữ chính sách suspended-HUMAN relationship hiện có.

## Owner JWT API — camelCase

Prefix `/api/v1/bots/me`. Current HUMAN active owner recheck dưới lock; bot khác owner/builtin/deleted→404 BOT_NOT_FOUND.

| Verb/path | Body | Result |
|---|---|---|
| GET /me?limit=20&cursor= | limit1–50, keyset(createdAt,id) | OwnerBotPage{items,nextCursor} |
| POST /me | username,displayName,description; Idempotency-Key UUID | 201 FreshBotCredential{bot,token,credentialGeneration} |
| GET /me/{id} | — | OwnerBotDto |
| PATCH /me/{id} | displayName?,description?,enabled? | OwnerBotDto |
| PUT /me/{id}/commands | commands[{command,description,usageSuffix?}] | CommandsDto{commands,metadataVersion} atomic replace |
| POST /me/{id}/token/rotate | Idempotency-Key UUID | FreshBotCredential |
| DELETE /me/{id}/token | — | OwnerBotDto credentialActive=false |
| DELETE /me/{id} | — | 204 |
| PUT /me/{id}/webhook | url,secretAction KEEP/REPLACE/CLEAR,secretToken?,dropPendingUpdates=false | DeliveryDto |
| DELETE /me/{id}/webhook?dropPendingUpdates=false | — | DeliveryDto POLLING |
| GET /me/{id}/delivery | — | DeliveryDto |

Username regex `^[a-z][a-z0-9_]{4,31}$` và suffix `bot`, normalized lowercase, immutable. Owner quota20 dưới owner write lock. DisplayName1–60; description0–512. OwnerBotDto={id,username,displayName,description,enabled,commands,metadataVersion,credentialActive,credentialGeneration,createdAt,delivery}. DeliveryDto={mode,url,secretConfigured,pendingUpdateCount,inFlightCount,lastSuccessAt,lastErrorAt,lastErrorCode,nextRetryAt,generation}; counts từ READY/CLAIMED còn TTL, not ACKED/DROPPED, inFlight lease còn hiệu lực. POLLING url=null; time/error nullable. Chỉ safe errors, không receiver body/text/secret/hash/ciphertext.

32-byte SecureRandom token `nxb_<UUID>.<base64url-secret>`; SHA256 toàn token, constant-time fixed32 comparison. Không credential cache/JWT/password. Raw token chỉ first operation response, no-store. Same operation+fingerprint retry→409 TOKEN_ALREADY_ISSUED với safe botId; mismatch→409 BOT_IDEMPOTENCY_CONFLICT. Không rotate lần nữa. Lost receipt→fetch/reconcile và **explicit** rotate; không auto retry mutation. Rotate/revoke/delete recheck current token tại mutations, increment credential+delivery generations và fence leases; revoke giữ pending.

## Catalog, discovery và installed metadata

- GET /api/v1/bots giữ BotDto[]: tối đa50, built-ins luôn có nếu profile available, built-ins trước rồi(username,id).
- GET /api/v1/bots/discover?q=&limit=20&cursor= → BotPage{items,nextCursor}; q prefix0–32, escaped LIKE, limit1–50; keyset(username,id), cursor bound normalized q.
- ConversationBotsDto **giữ fields** {bots,canManage,available,unavailableReason}: complete installed dynamic≤32 cộng uninstalled built-in profiles. Installed unavailable vẫn removable. Kind/enabled/metadataVersion additive; BotDto giữ id/username/displayName/description/installed/commands.
- PUT/DELETE /api/v1/conversations/{id}/bots/{username} giữ manager/member/E2EE semantics, trả complete confirmed set.
- Discovery page không thay installed state hoặc suggestions; owner save và resume chat refetch/invalidate metadata qua lifecycle, không request theo mỗi ký tự slash. Own-block outward; peer block chỉ internal dispatch, không oracle.

## Bot API — isolated principal, POST snake_case

Prefix `/api/v1/bot-api`; token duy nhất `X-NexaChat-Bot-Token`. Reject Authorization/query/path credential, không JWT human privilege. @Order(1) isolated chain; default human @Order(2), JwtAuthFilter skip prefix; BotTokenAuthFilter không servlet autoregister. BotPrincipal(botId,credentialGeneration) chỉ bot authority. All success/error no-store; header/body/APM không secrets.

| POST method | Input/result |
|---|---|
| getMe | {}→{id,username,display_name,is_bot:true,commands} |
| getUpdates | {offset?:int64,limit?:1..100=100,timeout?:0..30=0}→Update[] ascending |
| sendMessage | {chat_id:UUID,text,source_update_id:int64,reply_to_message_id:UUID,client_message_id:UUID}→BotMessage |
| setMyCommands/getMyCommands/deleteMyCommands | global same DB commands; snake_case usage_suffix; result true/list/true |
| setWebhook | {url,secret_token?,drop_pending_updates?:false}→true; omitted secret KEEP, provided valid REPLACE, empty url delete; first config needs secret |
| deleteWebhook | {drop_pending_updates?:false}→true POLLING |
| getWebhookInfo | {}→{url:"" in poll,pending_update_count,max_connections:1,last_error_date?,last_error_message?:safeCode,secret_configured,generation} |

Update={update_id,message:{message_id,chat:{id,type:direct|group},from:{id,display_name},date:UnixSeconds,text,command:{name,target_username,arguments}}}. No phone/email/roster/quote/history/attachment.
BotMessage={message_id,chat:{id,type},from:{id,is_bot:true,username,display_name},date,text,reply_to_message_id,seq}. int64 JSON integers (Java Long/Python int); document JS lossless parser/BigInt strategy.

Success {ok:true,result}; failure {ok:false,error_code:HTTP,code,description,parameters?}, actual HTTP status. Owner existing {error:{code,message,details?}}. Reject unsupported fields (GET/form/multipart/media/entities/parse_mode/scopes/language_code/allowed_updates/custom cert/ip override), not silently compatible.

| Status | Codes |
|---|---|
|400|VALIDATION_FAILED,UNSUPPORTED_FIELD,BOT_OFFSET_INVALID|
|401|BOT_TOKEN_INVALID (missing/bad/revoked/stale generic)|
|403|BOT_UNAVAILABLE,BOT_CHAT_UNAVAILABLE (no peer block detail)|
|404|BOT_NOT_FOUND,BOT_SOURCE_NOT_FOUND|
|409|BOT_USERNAME_TAKEN,TOKEN_ALREADY_ISSUED,BOT_IDEMPOTENCY_CONFLICT,BOT_WEBHOOK_ACTIVE,BOT_POLL_CONFLICT,BOT_DELIVERY_CHANGED|
|429|RATE_LIMITED,BOT_QUEUE_FULL with safe Retry-After|
|503|BOT_WEBHOOK_KEY_MISSING,BOT_DELIVERY_CAPACITY|

Bounds: general bot/owner request bodies≤64KiB, webhook source/request64KiB unchanged. Only PUT /api/v1/bots/me/{id}/commands and POST /api/v1/bot-api/setMyCommands accept raw serialized UTF8 JSON≤512KiB (524288bytes) before parsing. Count all bytes including whitespace/escaping; description1–256 and suffix≤128 are Unicode codepoints, commands≤100 unique ASCII names. Worst-case100 fully escaped supplementary-codepoint rows plus escaped names/keys are below512KiB;256KiB would not cover that escaping case. Accept full maximum literal UTF8 and fully escaped JSON in server+Android protocol tests; oversized bytes/invalid fields atomically reject. Bound parser depth/string/count. Rate limiter bounded keys/expiry: owner create/rotate20/min, bot mutations60/min, poll admissions120/min/bot; no retry loop that hides conflict. Return existing typed validation details for quota rather than inventing UI-only wire code.

## Canonical transaction and capability contract

**User parents(sorted UUID) → sender/client advisory(if send) → bot rows(sorted UUID) → conversations(sorted UUID) → messages → updates.** This supersedes the C→bot ordering sketch in RESEARCH. Lock bot row **before C**, increment its next_update_id only after current C/source admission, retain bot lock through source commit. Per-bot monotonic allocation prevents late low-ID commits; rollback only reuses unpublished ID.

Readers use users **FOR SHARE**; both block/unblock writers use sorted **FOR NO KEY UPDATE**; FOR KEY SHARE alone is insufficient. Owner profile/name takes appropriate user write parents *before* bot locks; no SHARE→UPDATE upgrade after bot lock. Existing E2EE/attachment ordering remains supported; no lower-order parent acquisition after higher lock.

Source/poll/materializer capture bounded parent+bot sets before locks. After C lock compare current set/epochs; missing parent/new installed bot→rollback admission, never lock newly discovered bot after C. Concrete MessageSendDispatcher.send(UUID,UUID,SendMessageRequest) outside Tx: attempt1 calls proxied @Transactional MessageService.sendStrictAdmission, rolls back on parent-set mismatch; attempt2 calls proxied existing @Transactional send using fresh capture and safe source+SYSTEM fallback on another mismatch. Both methods share private send core; max2 total attempts, REST/STOMP use dispatcher. Existing GroupService internal transactional sends keep REQUIRED atomicity and safely commit normal source plus deterministic unavailable-routing notice on admission-set mismatch; never REQUIRES_NEW/self-proxy retry. Tests prove both paths, source/group rollback and absence of lock inversion.

Queue source+update same transaction, only newly-created eligible human plain TEXT; no HTTP/AFTER_COMMIT enqueue. Qualified unknown external dispatches despite empty/unknown command metadata; builtin behavior unchanged; ambiguous mixed/external routing gives deterministic SYSTEM notice (source actor/reference/key), never external impersonation. Queue cap10000/bot; full preserves human source + deterministic busy notice. TTL=min(source expiry,24h), ACKED capability retained until TTL, DROPPED cannot reply, cleanup≤200/tick.

Fresh admission validates token/owner active, bot enabled, installation_epoch, source revision/plain eligible/not suppressed/recalled/deleted/expired, original membership_epoch still current, DIRECT both-direction blocks, E2EE off. Reinstall/leave-rejoin cannot resurrect old capability. sendMessage guards run **before dedup replay**; exact bot/chat/source/reply reference, text1–4096 codepoints and attributed≤10000 UTF16; same client UUID changed fingerprint409. Shared restricted normal writer preserves seq/changeVersion/history/inbox/timer/AFTER_COMMIT and attribution; no bot roster/read/streak/presence or recursive update.

## Poll/webhook modes and publication

Poll exclusive DB lease UUID/gen until timeout+10s even timeout0, cap100 waiters; no connection/lock while DeferredResult waits. offset absent/0 earliest unacked; explicit offset ACK ids<offset monotonic; negative or >next_update_id+1 invalid, lower offsets never resurrect terminal rows. Returned data not automatically ACKed. Conditional release on cancel/error/completion; scheduled DB refresh ensures replica/restart readiness. Recheck credentials/mode/gen before selection/publication; mode change409/token stale401.

Webhook one in-flight per bot, global4, oldest READY head only; lease30s, HTTP total10s. Claim→bounded DNS preparation→fresh locked publication admission→HTTP outside Tx→ACK only2xx with lease+generation predicates; stale ACK/retry cannot change new generation. Retry min(300s,2^min(attempt,8))+bounded jitter, 429 Retry-After≤300s, until TTL; no silent give-up. Config/delete/drop/rotate/revoke increment generation, fence leases/reset unacked CLAIMED, preserve pending unless explicit drop. At-least-once; receiver durably dedups(bot,update).

Policy change committed **before** publication admission wins. Already admitted bytes may arrive after later revoke/recall; no guarantee of retracting delivered bytes.

## Secure transport and encryption

URL≤2048, public HTTPS canonical IDN hostname, ports443/8443; reject userinfo/query/fragment/IP/numeric/local/special hosts. DNS deadline2s/2 threads/bounded queue/max8 answers; reject any private/link-local/loopback/multicast/reserved/docs/shared/benchmark/special IPv4 or IPv6 mapped/transition/Teredo/6to4/docs; conservative IANA table. Bound actual threads if resolver ignores interrupt.
Freeze validated IPs into Apache DnsResolver; original-host URI/TLS-SNI/certificate verification. No redirects/proxy/system routing/cookies/compression/automatic retry/shared pool/trust-all/private production override. Per-attempt manager1; pool1s/connect2s/TLS+read bounded/total10s; request64KiB,response4KiB,headers16KiB/64 entries, global4, close on cancellation.

RESOLVED dependency: org.apache.httpcomponents.client5:httpclient5 **5.6.6**, httpcore5 + httpcore5-h2 **5.4.4**, matching official client parent POM. Coordinate explicit client/core version overrides in server/pom.xml; keep Boot unchanged. Read-only2026-12-22 Apache RELEASE_NOTES/Central POM/OSV:5.5.2 affected by CVE-2026-64607(classic connection leak, fixed5.6.3) and CVE-2026-71290(async hostname, fixed5.6.4); Boot core5.3.6 affected CVE-2026-54399(header parser DoS, fixed5.4.3). Selected5.6.6/core5.4.4 OSV queries returned{} at read time. Apache client release notes confirm5.6.3/5.6.4 fixes; core5.4.3 notes bound headers. This is advisory disposition, not malware proof or future compile/runtime success. slopcheck45=version-count/no-repo adapter caveat retained. Compile/dependency-tree/synthetic runtime gates in03-08/10 are future validation, not open design choices.

Webhook secret [A-Za-z0-9_-]{1,256}, outbound X-NexaChat-Bot-Api-Secret-Token. AES-GCM32-byte stable base64 NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY,12-byte nonce/128bit tag,AAD(botId,keyVersion); no random/JWT fallback. Missing key keeps poll/send usable, config503 and worker fail-closed; malformed supplied key fails startup. No raw secret DTO/logs. Tests trust synthetic HTTPS only through test-owned seams.

## Android contract

Owner namespace `feature.bot.owner`; MyBotsApi/OwnerBotDtos/MyBotsRepository/RetrofitMyBotsRepository/MyBotsViewModel/BotCommandsEditorRules. Normal owner JWT Retrofit/Hilt stack; NetworkModule already BASIC and redacts Authorization.
Profile myBotsRow→myBotsFragment→botManageFragment(Profile/Commands/Delivery), UUID args only. Full100 editable native command rows, atomic validation/save. Scoped confirmed state separate draft; session/bot/request/query/cursor/generation fences on admission and queued publication.
FreshTokenEvent consumed once, nonreplaying RAM; no SavedState/Bundle/Room/preferences/cache/log/toString. Receipt token and webhook secret editor saveEnabled=false/freezesText=false where available; field+container save-from-parent disabled, secret container importantForAutofill=NO_EXCLUDE_DESCENDANTS/no autofill hints, password/no suggestions/IME no personalized learning. Shared TokenWindowGuard owns per-window refcounted secure leases before credential bind; preserves initial secure bit and overlapping owners. Secret editor acquires while visible. Clear editor/transient draft/request/listener references on background/tab-exit/destroy/session/success/**failure**, cancel repository call and clear refs; preserve nonsecret URL/mode/profile/commands draft on failure, re-enter secret for REPLACE. Never refill persisted secret. Receipt background/dismiss/session scrubs; no guaranteed immutable-string erasure. Sensitive owned clipboard120s best effort; do not clear clipboard at ordinary dialog dismiss and break external paste. Check ownership/current content before cleanup.
Exact EN/VI copy/tokens/layout/a11y in approved UI-SPEC, min48dp targets; MyBots row16dp horizontal/8dp vertical/min64, 14/16/20sp, semantic colors. Installed state separate discover pages/query fences; owner edits/resume invalidate/refetch complete metadata. Errors typed localized, no generic server exception text; selection preserves arguments/mentions/reply draft and never sends.

## Physical plan inventory and compile order

19 plans,19 sequential waves; each2 focused tasks,≤14 unique files. Six logical groups retain full scope.

|Plan|Logical group|Files|Output|
|---|---|---:|---|
|03-01|Registry/owner/identity|8|Dynamic identity và toàn bộ schema thực|
|03-02|Registry/owner/identity|11|Human credential và JWT/STOMP boundary|
|03-03|Registry/owner/identity|10|Human relationship/profile/send boundary|
|03-04|Registry/owner/identity|14|Owner API/one-time token/isolated getMe|
|03-05|Routing/queue/poll/reply|7|Dynamic discovery/installations/command router|
|03-06|Routing/queue/poll/reply|11|Atomic source/reply/canonical admission|
|03-07|Routing/queue/poll/reply|10|Bot polling/ACK/commands/reply API|
|03-08|Secure webhook|8|Patched dependency và pinned public HTTPS transport|
|03-09|Secure webhook|12|Webhook encrypted secret và mode control/status|
|03-10|Secure webhook|7|Durable webhook worker/retry/privacy races|
|03-11|Android state|7|Android owner exact API/DTO/repository|
|03-12|Android state|9|Android owner scopes/commands/transient secrets|
|03-13|Android state|10|Android discovery/complete installed slash state|
|03-14|Native owner/conversation UI|9|Secure fresh-token receipt/window/clipboard|
|03-15|Native owner/conversation UI|11|Native profile/100commands/delivery/secret editor|
|03-16|Native owner/conversation UI|9|Profile→My Bots/native create/list|
|03-17|Native owner/conversation UI|9|Conversation discovery/slash/native contract/current APK|
|03-18|Integration/examples/docs|3|Remaining integrated admission/lifecycle/owner-chat races|
|03-19|Integration/examples/docs|12|Runnable examples/exact API-config-testing evidence|

Intermediate compile order: schema/kind01→credential02→relationships03→owner/token chain04; discovery05→source/reply06→poll07; patched transport08→crypto/control09→worker10; client DTO/repo11→scoped state12→discovery13; receipt+all EN/VI resources14→management/nav15→Profile/list/create16→conversation/APK17; integrated18→examples/docs19. No absent fragment/resource/service referenced before its producing plan. Owner DTO counts use real V49 schema. Current planning does not run these gates.

Final new IT classes registered in bounded ItPhoneRanges ownership03-01: BotIdentityIT, BotHumanAuthIT, BotHumanRelationshipsIT, BotOwnerFlowIT, BotDiscoveryIT, ExternalBotConcurrencyIT, ExternalBotFlowIT, BotWebhookControlIT, BotWebhookDeliveryIT, BotWebhookConcurrencyIT, ExternalBotAdmissionIT, ExternalBotLifecycleIT.

## Bounded HUMAN writer audit ownership — RESOLVED

Only the following files/methods are in the audit; no executor-wide hidden grep scope. Preserve suspended-HUMAN policy and dirty E2EE source.

|Path under server/src/main/java/com/nexachat|Methods/surface|Owner/disposition|
|---|---|---|
|user/User.java; user/UserRepository.java|account_kind; phone/email/search/auth validity; sorted locks|03-01 generic model/query guard; keep history hydration|
|auth/JwtAuthFilter.java; ws/StompAuthChannelInterceptor.java|JWT principal/cache; STOMP CONNECT/send|03-02 current HUMAN rejection + forged principal IT|
|auth/AuthService.java|register/registerWithEmail/login/refresh/changePassword/resetPassword|03-02 explicit kind before human credential effects|
|auth/TokenService.java|issue/rotate|03-02 HUMAN guard +SQL refresh defense|
|auth/google/GoogleSignInService.java|signIn/link/unlink/issueLinkNonce|03-02 guard + user_identities SQL defense; synthetic only|
|recovery/EmailOtpService.java; user/EmailRecoveryService.java|authenticated verification/remove/deletion-code; requestVerification/verify/remove/requestDeletionCode|03-02 guard before OTP/credential effects|
|user/AccountDeletionService.java|deleteAccount/deleteAccountByVerifiedRecovery|03-02 reject BOT account mutation|
|notification/DeviceTokenService.java|registerToken/unregisterToken(UUID,...)|03-02 owner guard +SQL device defense|
|user/ActiveUserSupport.java; user/UserService.java|active mutation helper; linkPhone/removePhone/updateDisplayName/search|03-03 generic guards|
|user/UserSettingsService.java|setShowPresence/updateSettings|03-03 helper inherited; bounded test, no separate source edit|
|contact/ContactService.java|addByPhone/addByEmail/updateAlias/delete|03-03 HUMAN owner/target guards +SQL contacts defense|
|user/UserBlockService.java|block/unblock|03-03 kind caller/target;03-06 sorted NO KEY UPDATE|
|conversation/DirectConversationCreator.java|createDirect|03-03 HUMAN target/caller|
|conversation/GroupService.java|createGroup/addMembers/addMemberFromInvite/removeMember/leave|03-03 HUMAN role/caller/target;06 internal source atomicity|
|invite/InviteService.java|join/approve membership writers|03-03 HUMAN admission through GroupService +roster SQL|
|message/MessageService.java|send HUMAN caller|03-03 BOT rejection;06 restricted bot writer and source guards|
|e2ee/E2eeDeviceService.java|public register/revoke/revokeAllForUser|03-02 test current JWT rejection +03-01 e2ee_devices SQL defense; no dirty E2EE source modification|
|recovery/SignupEmailOtpService.java|signup OTP without existing bot user target|HUMAN creation/no bot target, bounded no-change disposition|
|V49 SQL|users,refresh_tokens,email_otps,user_identities,user_device_tokens,e2ee_devices,conversation_members,contacts,user_blocks,conversation_bots|03-01 generic final defenses; actual SQL IT|

## Resolved operational/device decisions

Quotas20owner/32installs/100pollwaiters/10000queue/4workers, TTL24h, bounded DNS/HTTP are selected configurable defaults, not throughput SLA. Tests validate caps later. No device/emulator available: device acceptance disposition RESOLVED as **pending runtime acceptance**, retain both02-UAT groups; source/compile/APK do not certify runtime or block planning.

## Polling example returned-prefix contract

After each ordered getUpdates result, process/persist completion for its ascending **returned prefix**, then nextOffset=max(completed prefix ID)+1. Numeric gaps omitted by server TTL/DROPPED records do not stall progress. Never acknowledge a returned unprocessed row, even if a later returned row completed out of order. Persist stable reply client UUID/payload/completion/offset before next call. Contract cases: [2,4] with missing terminal1/3 completes→offset5; [2failed,4completed] cannot ACK4; response-loss/restart reuses state and stable UUID. No arithmetic-contiguous-ID requirement.

## Evidence and source coverage audit

Every executor saves command exit/log/XML into `%TEMP%/nexachat-botfather-03-NN-01a29cc3` **before** later suite overwrites. JDK23/target21; Maven compile heap bounded adequate e.g.1GiB, test fork768m/metaspace384m/CPU2/forkCount1/reuseForks=false. Split Spring contexts; failed combined gate and recovery recorded separately. Current-source compile/APK gates, real PostgreSQL overlap via latches/pg_blocking_pids; no sleeps as schedule proof. No copied prior 64 unverified tests inflated.

|Source|ID/nhóm|Plans|Status|
|---|---|---|---|
|GOAL|Owner/register/manage/commands/tokens|01–04,11–16|COVERED|
|GOAL|Installed external queue/poll/webhook/replies|05–10|COVERED|
|REQ|BF-01/BF-02|01–04,09–12,14–16,18–19|COVERED|
|REQ|BF-03|01,04–05,07,11–13,15,17–19|COVERED|
|REQ|BF-04/BF-07|05–07,18–19|COVERED|
|REQ|BF-05/BF-06|07–12,15,18–19|COVERED|
|REQ|BF-08|11–19|COVERED|
|REQ|BF-09|all19plans|COVERED|
|RESEARCH|Registry/kind/bounded human writers/owner one-time/quota|01–04|COVERED|
|RESEARCH|Commands/discovery/source atomic ID/locks/current capability/ACK/poll|04–07|COVERED|
|RESEARCH|Patched dependency/secure DNS/TLS/crypto/control/lease/retry/worker|08–10|COVERED|
|RESEARCH|Native exact DTO/scopes/full100Unicode/secret failure/installed metadata|11–13|COVERED|
|RESEARCH|Receipt/window/clipboard/editor/nav/native forms/chat/APK|14–17|COVERED|
|RESEARCH|Actual integrated races/examples/prefix gaps/docs/config/evidence|18–19|COVERED|
|CONTEXT|Required behavior1–2|01–04,11–16|COVERED|
|CONTEXT|Required behavior3–4,7–8|05–10,18–19|COVERED|
|CONTEXT|Required behavior5–6|08–10,12,15,19|COVERED|
|CONTEXT|Required behavior9|11–19|COVERED|
|CONTEXT|Preservation/checkout/Phase2 UAT/no publication|all19plans|COVERED|

CONTEXT không có D-NN IDs; không tự gán decision ID giả. Các required-behavior citations là traceability của source thực. Excluded: hosted bot execution/full Telegram API và feature Phase1/2 ngoài regressions. Device runtime Phase3 light/night/IME/orientation/font/TalkBack/DPAD/restoration/clipboard và hai nhóm 02-UAT **pending**; APK/source check không chứng nhận chúng.

---
phase: 03-botfather-and-external-bot-delivery
reviewed: 2026-12-23T12:25:50Z
depth: standard
files_reviewed: 90
files_reviewed_list:
  - server/src/main/java/com/nexachat/bot/BotApiController.java
  - server/src/main/java/com/nexachat/bot/BotCatalog.java
  - server/src/main/java/com/nexachat/bot/BotCommandRouter.java
  - server/src/main/java/com/nexachat/bot/BotCommands.java
  - server/src/main/java/com/nexachat/bot/BotController.java
  - server/src/main/java/com/nexachat/bot/BotDeliveryRepository.java
  - server/src/main/java/com/nexachat/bot/BotOwnerController.java
  - server/src/main/java/com/nexachat/bot/BotOwnerService.java
  - server/src/main/java/com/nexachat/bot/BotPollingService.java
  - server/src/main/java/com/nexachat/bot/BotRegistryRepository.java
  - server/src/main/java/com/nexachat/bot/BotService.java
  - server/src/main/java/com/nexachat/bot/BotSourceAdmission.java
  - server/src/main/java/com/nexachat/bot/BotTokenService.java
  - server/src/main/java/com/nexachat/bot/BotUpdateMaterializer.java
  - server/src/main/java/com/nexachat/bot/BotUpdateRepository.java
  - server/src/main/java/com/nexachat/bot/delivery/BotDeliveryConfiguration.java
  - server/src/main/java/com/nexachat/bot/delivery/BotDeliveryProperties.java
  - server/src/main/java/com/nexachat/bot/delivery/BotWebhookService.java
  - server/src/main/java/com/nexachat/bot/delivery/BotWebhookWorker.java
  - server/src/main/java/com/nexachat/bot/delivery/PinnedWebhookTransport.java
  - server/src/main/java/com/nexachat/bot/delivery/WebhookDestinationPolicy.java
  - server/src/main/java/com/nexachat/bot/delivery/WebhookSecretCipher.java
  - server/src/main/java/com/nexachat/bot/dto/BotApiDtos.java
  - server/src/main/java/com/nexachat/bot/dto/BotOwnerDtos.java
  - server/src/main/java/com/nexachat/bot/security/BotPrincipal.java
  - server/src/main/java/com/nexachat/bot/security/BotTokenAuthFilter.java
  - server/src/main/java/com/nexachat/auth/AuthService.java
  - server/src/main/java/com/nexachat/auth/JwtAuthFilter.java
  - server/src/main/java/com/nexachat/auth/TokenService.java
  - server/src/main/java/com/nexachat/auth/google/GoogleSignInService.java
  - server/src/main/java/com/nexachat/common/error/ApiErrorCode.java
  - server/src/main/java/com/nexachat/config/SecurityConfig.java
  - server/src/main/java/com/nexachat/config/SecurityHeadersFilter.java
  - server/src/main/java/com/nexachat/contact/ContactService.java
  - server/src/main/java/com/nexachat/conversation/DirectConversationCreator.java
  - server/src/main/java/com/nexachat/conversation/GroupService.java
  - server/src/main/java/com/nexachat/invite/InviteService.java
  - server/src/main/java/com/nexachat/message/MessageController.java
  - server/src/main/java/com/nexachat/message/MessageSendDispatcher.java
  - server/src/main/java/com/nexachat/message/MessageService.java
  - server/src/main/java/com/nexachat/notification/DeviceTokenService.java
  - server/src/main/java/com/nexachat/recovery/EmailOtpService.java
  - server/src/main/java/com/nexachat/user/AccountDeletionService.java
  - server/src/main/java/com/nexachat/user/ActiveUserSupport.java
  - server/src/main/java/com/nexachat/user/EmailRecoveryService.java
  - server/src/main/java/com/nexachat/user/User.java
  - server/src/main/java/com/nexachat/user/UserBlockService.java
  - server/src/main/java/com/nexachat/user/UserRepository.java
  - server/src/main/java/com/nexachat/user/UserService.java
  - server/src/main/java/com/nexachat/ws/StompAuthChannelInterceptor.java
  - server/src/main/java/com/nexachat/ws/WsMessageController.java
  - server/src/main/resources/db/migration/V49__dynamic_bot_registry.sql
  - server/pom.xml
  - docker-compose.yml
  - tools/checks/check-botfather-ui-contract.py
  - tools/checks/check-api-contract.py
  - tools/checks/check-android-strings.py
  - tools/bot-examples/bot_client.py
  - tools/bot-examples/polling_bot.py
  - tools/bot-examples/webhook_bot.py
  - android/app/src/main/java/com/nexachat/feature/bot/BotApi.java
  - android/app/src/main/java/com/nexachat/feature/bot/BotDto.java
  - android/app/src/main/java/com/nexachat/feature/bot/BotModule.java
  - android/app/src/main/java/com/nexachat/feature/bot/BotPageDto.java
  - android/app/src/main/java/com/nexachat/feature/bot/BotsBottomSheetFragment.java
  - android/app/src/main/java/com/nexachat/feature/bot/BotsViewModel.java
  - android/app/src/main/java/com/nexachat/feature/bot/ConversationBotsDto.java
  - android/app/src/main/java/com/nexachat/feature/bot/RetrofitBotRepository.java
  - android/app/src/main/java/com/nexachat/feature/bot/SlashCommandAdapter.java
  - android/app/src/main/java/com/nexachat/feature/bot/SlashCommandRules.java
  - android/app/src/main/java/com/nexachat/feature/bot/owner/BotCommandEditorAdapter.java
  - android/app/src/main/java/com/nexachat/feature/bot/owner/BotCommandsEditorRules.java
  - android/app/src/main/java/com/nexachat/feature/bot/owner/BotCreateBottomSheetFragment.java
  - android/app/src/main/java/com/nexachat/feature/bot/owner/BotManageFragment.java
  - android/app/src/main/java/com/nexachat/feature/bot/owner/BotOwnerListAdapter.java
  - android/app/src/main/java/com/nexachat/feature/bot/owner/BotTokenReceipt.java
  - android/app/src/main/java/com/nexachat/feature/bot/owner/FreshBotCredentialDto.java
  - android/app/src/main/java/com/nexachat/feature/bot/owner/FreshTokenEvent.java
  - android/app/src/main/java/com/nexachat/feature/bot/owner/MyBotsApi.java
  - android/app/src/main/java/com/nexachat/feature/bot/owner/MyBotsFragment.java
  - android/app/src/main/java/com/nexachat/feature/bot/owner/MyBotsRepository.java
  - android/app/src/main/java/com/nexachat/feature/bot/owner/MyBotsViewModel.java
  - android/app/src/main/java/com/nexachat/feature/bot/owner/OwnerBotDtos.java
  - android/app/src/main/java/com/nexachat/feature/bot/owner/RetrofitMyBotsRepository.java
  - android/app/src/main/java/com/nexachat/feature/bot/owner/TokenClipboardGuard.java
  - android/app/src/main/java/com/nexachat/feature/bot/owner/TokenWindowGuard.java
  - android/app/src/main/java/com/nexachat/feature/bot/owner/WebhookSecretDraft.java
  - android/app/src/main/java/com/nexachat/feature/bot/owner/WebhookSecretEditorGuard.java
  - android/app/src/main/java/com/nexachat/feature/chat/ChatFragment.java
  - android/app/src/main/java/com/nexachat/feature/profile/ProfileFragment.java
findings:
  critical: 0
  warning: 7
  info: 3
  total: 10
status: issues_found
---

# Phase 3: Code Review Report

**Reviewed:** 2026-12-23T12:25:50Z
**Depth:** standard
**Files Reviewed:** 90
**Status:** issues_found

## Summary

Phạm vi review là các thay đổi production của Phase 03 (botfather-and-external-bot-delivery): registry bot động, Bot API (polling/webhook), worker giao webhook có pin DNS/SSRF guard, owner API + native Android UI, các guard HUMAN/BOT dùng chung, migration V49, và tool/example. Nhìn chung phần bảo mật cốt lõi được thiết kế chắc: token chỉ lưu SHA-256 + so sánh hằng thời gian, selector nằm trong token, secret webhook mã hoá AES-256-GCM với AAD botId/keyVersion, destination policy chặn IP nội bộ/kênh chuyển tiếp và DNS pin vào resolver cố định, danh sách route bot-api tách chain xác thực riêng, mọi thao tác owner/API đều khoá lại theo thứ tự users -> bot -> delivery/và fence generation. Không phát hiện lỗ hổng Critical/Blocker trong luồng xác thực, SSRF hay rò rỉ token/secret.

Các vấn đề còn lại tập trung ở tính đúng đắn hành vi/khôi phục lỗi (routing bỏ qua bot bị tắt, mất token xoay vòng khi app xuống nền, màn hình owner bị kẹt sau mutation uncertain, DNS nằm trong transaction, scheduler polling đơn luồng, và vài edge case idempotency/expiry).

## Warnings

### WR-01: Bot external bị tắt vẫn tham gia định tuyến slash command

**File:** `server/src/main/java/com/nexachat/bot/BotCommandRouter.java:97-155` (kèm `server/src/main/java/com/nexachat/bot/BotService.java:256-258, 274-280`)

**Issue:** `InstalledBot` có trường `enabled` nhưng `BotCommandRouter.route()` không hề lọc theo `enabled`. `BotService.routedBot()` truyền `profile.enabled()` vào nhưng router bỏ qua. Hệ quả: một external bot đã bị owner tắt (`enabled=false`) vẫn tham gia `supports()`, vẫn làm tăng `candidates` gây notice mơ hồ "Choose a bot" có liệt kê bot bị tắt, và `/cmd@disabledbot` vẫn chọn `External` rồi mới bị `enqueueExternalUpdate` trả `NOT_ELIGIBLE` → gửi SYSTEM notice "no longer available" thay vì fallback về builtin hoặc xử lý bình thường. Ví dụ `/help` trong chat có `helper_bot` + external bot bị tắt cũng quảng bá `help` sẽ trả notice chọn bot thay vì trả lời builtin như trước khi cài external bot.

**Fix:** Lọc bot bị tắt trước khi định tuyến (giữ builtin luôn khả dụng):
```java
List<InstalledBot> installed = installedInput.stream()
        .filter(bot -> bot != null && bot.id() != null && bot.username() != null)
        .filter(bot -> bot.builtin() || bot.enabled())
        .sorted(DETERMINISTIC_ORDER)
        .toList();
```
Hoặc lọc trong `BotService.route()` khi map `registry.installed(...)`, và thêm test cho trường hợp external bot bị disable khi trùng/gần trùng lệnh builtin.

### WR-02: Token xoay vòng bị mất im lặng khi app xuống nền trong lúc rotate

**File:** `android/app/src/main/java/com/nexachat/feature/bot/owner/BotManageFragment.java:299-304, 420-457, 206-211` (kèm `android/app/src/main/java/com/nexachat/feature/bot/owner/MyBotsViewModel.java:265-296, 1398-1405`)

**Issue:** Khi rotate token đang chạy mà fragment `onStop()` chạy, `vm.onHostBackground()` xoá `credentialListener` và đặt `foreground=false`; khi response rotate về, `completeRotateMutation` thấy `!foreground || credentialListener == null` nên gọi `credential.takeToken()` bỏ token. Sau đó `Controller.handleMutationCompleted()` xử lý nhánh `ROTATE_TOKEN` thành công và đặt `messageRes = 0`. Người dùng quay lại không hề thấy cảnh báo "token lost" — token cũ đã bị thay, token mới đã bị bỏ, bot vẫn báo token active nhưng owner không có token để dùng. Luồng tạo bot (`BotCreateBottomSheetFragment.handleMutationTransition`) đã xử lý trường hợp này bằng `receivedCredential` → `bot_token_lost`, còn rotate thì thiếu.

**Fix:** Theo dõi cờ đã nhận credential (ví dụ `rotateCredentialDelivered`) đặt `true` trong listener khi scope hiện tại, và trong nhánh `ROTATE_TOKEN` thành công:
```java
case ROTATE_TOKEN -> {
    messageRes = rotateCredentialDelivered ? 0 : R.string.bot_token_lost;
    messageIsError = !rotateCredentialDelivered;
    rotateCredentialDelivered = false;
    pendingRotateOperationId = null;
    vm.setCredentialListener(null);
}
```
Reset cờ khi bắt đầu `confirmRotateToken()`. Cân nhắc thêm test cho kịch bản background rồi rotate hoàn tất.

### WR-03: Màn hình BotManage không có cách khôi phục sau mutation uncertain

**File:** `android/app/src/main/java/com/nexachat/feature/bot/owner/BotManageFragment.java:194-204, 1541-1544, 1573-1576, 1622-1626, 1664-1666, 1762-1766, 1058-1060`

**Issue:** Khi `Controller.recoveryRequired()` đúng (ví dụ `PUT_WEBHOOK` bị `onHostBackground()` đánh dấu uncertain, hoặc rotate/revoke/delete lỗi offline/5xx), tất cả điều khiển bị vô hiệu hoá: Save (`renderTabs`), Rotate/Revoke/Delete (`renderProfile`), Add/Restore command, và cả nút Refresh/Retry ở tab Delivery vì `pending` có chứa `recoveryRequired()`. Trong khi đó `viewModel.refreshBot()` chỉ được nối vào nút `botManageRetry`, và nút này chỉ hiện khi `hasError && confirmed == null`; ở trạng thái uncertain thì `confirmed` vẫn khác null nên nút bị ẩn. `selectBot()` với cùng botId cũng return sớm, không refetch. Test `recoveryUncertainBlocksActionsUntilRefresh` gọi trực tiếp `vm.refreshBot()` nên không phát hiện thiếu đường UI; người dùng thực tế phải chọn sang bot khác rồi quay lại mới thoát được trạng thái.

**Fix:** Khi `controller.recoveryRequired()`, hiển thị `botManageRetry` (đổi nội dung/nhãn phù hợp) và cho nó gọi `viewModel.refreshBot()`; không đưa `recoveryRequired()` vào điều kiện disable của nút Refresh/Retry delivery; hoặc cho `Controller.onResume()`/`update()` tự động gọi `vm.refreshBot()` một lần khi phát hiện `recoveryRequired()` để reconcile.

### WR-04: DNS resolution chạy bên trong transaction khi cấu hình webhook

**File:** `server/src/main/java/com/nexachat/bot/delivery/BotWebhookService.java:106-127, 149-180` (hàm `resolveWebhookUrl` được gọi tại dòng 118 và 172)

**Issue:** `setOwnerWebhook` và `setBotWebhook` được đánh dấu `@Transactional`, và `resolveWebhookUrl()` gọi `WebhookDestinationPolicy.resolve()` → `BoundedDnsLookup` có thể block tới `nexachat.bot.delivery.dns.timeout-ms` (mặc định 2000ms, pool DNS chỉ 2 thread). Vì vậy JDBC connection và transaction đang mở bị giữ suốt thời gian chờ DNS (trước cả bước lock). Owner hoặc bot token (rate 60 mutation/phút) có thể giữ connection DB hàng giây mỗi request, làm cạn connection pool; đồng thời trái với nguyên tắc của chính worker ("no long wait inside a DB transaction"). Ngoài ra với `setBotWebhook` bước này chạy trước khi `lockApiBot` kiểm tra lại credential/generation.

**Fix:** Tách bước resolve URL ra ngoài transaction: một phương thức public không `@Transactional` thực hiện validate + `destinationPolicy.resolve(url)` rồi gọi phương thức `@Transactional` nội bộ (qua bean tách riêng hoặc `TransactionTemplate`) chỉ làm lock + ghi DB. Tối thiểu, chuyển `resolveWebhookUrl()` lên trước khi mở transaction trong controller/service wrapper.

### WR-05: Scheduler polling đơn luồng chạy toàn bộ truy vấn DB cho mọi waiter

**File:** `server/src/main/java/com/nexachat/bot/BotPollingService.java:130-137, 246-265, 273-309` (liên quan lease grace tại `server/src/main/java/com/nexachat/bot/BotDeliveryRepository.java:27, 197-204`)

**Issue:** Toàn bộ `refreshTick`, `refreshAllWaiters`, timeout và `refreshWaiter` (mỗi waiter mở transaction, `trySelectLocked` + `materialize` cho từng candidate) chạy tuần tự trên một thread `bot-poll-refresh` duy nhất. Một truy vấn chậm hoặc một lock wait của một bot sẽ chặn head-of-line toàn bộ waiter của các bot khác, bao gồm cả việc finish waiter và release lease. Lease chỉ dài `timeout + 10s`; nếu thread bị chặn quá 10s, mọi waiter khác sẽ fail `finalCheck` với `BOT_POLL_CONFLICT` (client nhận 409 thay vì chờ hợp lệ) hoặc giữ lease quá hạn. Với tối đa 100 waiter × nhiều bản ghi mỗi tick 500ms, đây cũng là điểm nghẽn đáng kể.

**Fix:** Cân nhắc dùng pool nhỏ có giới hạn cho việc refresh waiter (vẫn đảm bảo mỗi waiter chỉ xử lý bởi một task nhờ CAS `processing`), hoặc đặt `lock_timeout`/`statement_timeout` cho transaction refresh để một lock wait không khóa cứng scheduler; đồng thời giới hạn số waiter xử lý mỗi tick hoặc bỏ qua waiter chưa đến hạn refresh.

### WR-06: `BotTokenReceipt.show` bỏ token event khi đã có receipt active mà không xoá buffer/cảnh báo

**File:** `android/app/src/main/java/com/nexachat/feature/bot/owner/BotTokenReceipt.java:96-104` (caller: `BotManageFragment.java:1088-1098`, `BotCreateBottomSheetFragment.java:243-253`)

**Issue:** Khi `active == true`, `show()` return `false` ngay mà không gọi `event.dismiss()` và không hiện loss notice. Caller bỏ qua giá trị trả về, nên `FreshTokenEvent` vẫn giữ `char[] token` trong heap đến khi GC và người dùng mất token mà không biết cần rotate lại. Hiện dialog là modal nên khó xảy ra qua UI thông thường, nhưng contract của phase yêu cầu mọi nhánh không hiển thị đều phải scrub và báo lost/rotate.

**Fix:**
```java
synchronized (lock) {
    if (active) {
        event.dismiss();
        host.showLossNotice();
        return false;
    }
    ...
}
```

### WR-07: Idempotency replay của `sendMessage` phụ thuộc display name hiện tại của bot

**File:** `server/src/main/java/com/nexachat/message/MessageService.java:570, 575-589, 593-606`

**Issue:** Nội dung reply được dựng là `capability.botDisplayName() + " (@" + capability.botUsername() + ")\n" + text`, rồi khi trùng `client_message_id` so sánh `!content.equals(row.content())`. Nếu owner đổi `displayName` của bot giữa lần gửi đầu (response bị mất) và lần retry với cùng `client_message_id`, nội dung dựng lại khác nội dung đã lưu → server trả `IDEMPOTENCY_KEY_REUSED` dù payload phía client hoàn toàn giống nhau, khiến bot không thể xác nhận đã gửi và có thể kẹt retry.

**Fix:** So sánh theo dữ liệu do caller cung cấp và các trường bất biến (chatId, replyToId, `text`), không so theo chuỗi đã gắn tên hiển thị; ví dụ lưu/parse lại hoặc kiểm tra `row.content().endsWith("\n" + text)` kèm chat/reply/type, hoặc chỉ so `text` bằng cách so phần sau dòng tiêu đề.

## Info

### IN-01: Các endpoint đọc của owner/delivery vẫn lấy row lock `FOR SHARE`

**File:** `server/src/main/java/com/nexachat/bot/delivery/BotWebhookService.java:139-145, 190-194`; `server/src/main/java/com/nexachat/bot/BotOwnerService.java:96-112, 179-183, 267-272`

**Issue:** Các GET (`getOwnerDelivery`, `getBotWebhookInfo`, `listOwnBots`, `getOwnBot`, `commandsForBot`) chạy trong `@Transactional` và gọi `lockUsers(..., false)` / `lockApiBot(..., false)` với `FOR SHARE` trên users (và bot). Đây là thao tác đọc thuần nhưng có thể làm các mutation đồng thời (webhook config, rotate, quota) phải chờ; không cần thiết cho tính nhất quán của một snapshot đọc đơn lẻ.

**Fix:** Bỏ row lock đối với các đường đọc thuần (hoặc đánh dấu `@Transactional(readOnly = true)` và dùng câu SELECT thường); giữ `lockUsers` chỉ cho các luồng mutation cần recheck dưới lock.

### IN-02: `enqueue` có thể vi phạm ràng buộc `bot_updates_expiry_after_created`

**File:** `server/src/main/java/com/nexachat/bot/BotUpdateRepository.java:236-250` (ràng buộc tại `server/src/main/resources/db/migration/V49__dynamic_bot_registry.sql:271`)

**Issue:** `expires_at = LEAST(COALESCE(sourceExpiresAt, now()+24h), now()+24h)` với `created_at = now()` của câu INSERT. Nếu `sourceExpiresAt` không còn lớn hơn thời điểm `now()` của câu lệnh (ví dụ message hết hạn biến mất đã tới hạn trong cùng transaction hoặc timer rất ngắn), INSERT vi phạm `expires_at > created_at` và ném `DataIntegrityViolationException` trong transaction gửi tin của người dùng → trả 500 thay vì coi update là ineligible. Kiểm tra `expired` trước đó dùng snapshot khác.

**Fix:** Trả `NOT_ELIGIBLE`/`QUEUE_FULL` nếu `sourceExpiresAt != null && !sourceExpiresAt.isAfter(Instant.now())`, hoặc clamp `GREATEST(now() + interval '1 second', LEAST(...))`.

### IN-03: Mã chết/không dùng và nhánh no-op còn sót lại

**File:** `server/src/main/java/com/nexachat/bot/BotUpdateRepository.java:262-316, 455-463, 465-473, 500-526`; `server/src/main/java/com/nexachat/bot/BotService.java:263-272`; `server/src/main/java/com/nexachat/bot/delivery/WebhookDestinationPolicy.java:130-133`; `server/src/main/java/com/nexachat/bot/delivery/BotDeliveryProperties.java:372-378`

**Issue:** `claimNext`, `resetUnackedClaims`, `drop`, `find`, `BotService.replyFor`, `decodedKeyOrEmpty` không còn được production sử dụng (một số chỉ dùng trong test); `WebhookDestinationPolicy` có khối `if (dns.getThreads() != DEFAULT_DNS_THREADS) { /* comment */ }` rỗng.

**Fix:** Xoá các phương thức không dùng (hoặc ghi chú rõ chúng là test seam), xoá nhánh if rỗng để tránh gây hiểu nhầm là có kiểm tra cấu hình.

---

_Reviewed: 2026-12-23T12:25:50Z_
_Reviewer: Claude (gsd-code-reviewer)_
_Depth: standard_

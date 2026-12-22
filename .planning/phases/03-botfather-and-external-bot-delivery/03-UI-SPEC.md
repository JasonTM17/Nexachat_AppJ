---
phase: 3
slug: botfather-and-external-bot-delivery
status: approved
shadcn_initialized: false
preset: none
created: 2026-12-22
reviewed_at: 2026-12-22T16:38:41Z
---

# Phase 3 — UI Design Contract

> Hợp đồng Android cho BotFather và bot bên ngoài; BF-01/02/03/06/08 trực tiếp, BF-04/05/07 qua trạng thái giao nhận. Đã được gsd-ui-checker phê duyệt cả sáu chiều; runtime review chưa thực hiện.

## Nguồn và phạm vi

- `03-CONTEXT.md`: owner management, credential một lần, lifecycle, EN/VI và giữ Phase 2 UAT.
- `03-RESEARCH.md`: owner/Bot API DTO, commands, delivery, native Android, discovery và giới hạn dữ liệu.
- Refinement của orchestrator: giữ `GET /api/v1/bots` dạng array; thêm `/bots/discover`; conversation DTO giữ built-in chưa bật cùng toàn bộ bot đã cài. Tên hiển thị giới hạn 60 ký tự theo schema users hiện có.
- Nguồn UI: `ProfileFragment`, `fragment_profile.xml`, `SettingsRowView`, `view_settings_row.xml`, `nav_main.xml`; `BotsBottomSheetFragment`, `NexaBottomSheetFragment`, `ChatFragment`, `SlashCommandAdapter`, hai `fragment_chat.xml`; `type.xml`/`values-v28/type.xml`, `dimens_nexachat.xml`, `styles_nexachat.xml`, light/night `colors_nexachat.xml`.
- `02-UI-SPEC.md` và `02-UI-REVIEW.md` là baseline; mô tả 16sp/màu chính và lề ngang 16dp được yêu cầu trên các mặt UI sửa trong Phase 3. Không suy diễn Phase 2 đã đạt runtime UAT.
- Lựa chọn thông thường bên dưới là default đã được ủy quyền. Chỉ có owner UI, discovery và tích hợp chat; không tạo tài khoản chat BotFather hoặc đường gửi lệnh mới.

## Design System

| Property | Value |
|----------|-------|
| Tool | Native Android Java, XML/ViewBinding, themed Views hiện có |
| Preset | Không áp dụng; gate shadcn không áp dụng cho Android |
| Component library | Material Components 1.12.0, AppCompat 1.7.0, RecyclerView 1.3.2 |
| State / network | Hilt, Retrofit/OkHttp/Moshi, LiveData/ViewModel hiện có; owner VM riêng conversation VM |
| Icon library | Vector drawable nội bộ 24dp; biểu tượng bot cục bộ nếu cần |
| Font | `@font/inter`, các `TextAppearance.NexaChat.*` hiện có |
| Sheets / dialogs | `NexaBottomSheetFragment`, `applySheetInsets`, `MaterialAlertDialogBuilder`, `FormDialogs.markDestructive` |
| Buttons / inputs | `Widget.NexaChat.Button`, `.Text`, `.Outlined`, `.Destructive`; Material TextInputLayout/EditText hiện có |

Giữ `Theme.NexaChat`/Material3 và semantic attributes. Không thêm frontend stack, font từ mạng, ảnh remote hay component registry. Sheet expanded/skip collapsed, `sheet_max_width=640dp`, resize theo IME từ scaffold.

## Spacing Scale

Đơn vị layout là dp; chữ là sp. Tất cả spacing mới là bội số 4.

| Token | Value | Usage |
|-------|-------|-------|
| `space_xs` | 4dp | Khoảng tên/trạng thái, trường phụ |
| `space_sm` | 8dp | Khoảng phần tử trong hàng, padding dọc hàng mới |
| `space_md` | 16dp | Lề ngang danh sách/form/sheet và khoảng giữa trường |
| `space_lg` | 24dp | Padding trên/dưới header/footer và dialog |
| `space_xl` | 32dp | Khoảng empty state |
| `min_touch_target` / `button_min_height` | 48dp | Mọi action, tab, nút icon, mục chọn command |
| `list_item_min_height` | 64dp | Hàng hai dòng; dùng minHeight, không fixed height |

Riêng `myBotsRow` override padding ngang 16dp/dọc 8dp. Mọi bề mặt Phase 3 dùng tập spacing trên; không đổi component SettingsRowView dùng chung hoặc các hàng legacy. Divider 1dp/focus stroke 2dp là drawing tokens, không phải spacing. Handle 32×4dp, icon 24dp nằm trong target 48dp. Không dùng spacing 6/10dp cho UI mới. Hàng mô tả dài và action phải tăng chiều cao; nhóm nút xếp dọc khi không đủ rộng.

## Typography

Đúng ba cỡ 14/16/20sp và hai trọng lượng thiết kế 400/500 trên UI mới. Không thêm Display role.

| Role | Size | Weight | Line Height | Existing appearance |
|------|------|--------|-------------|---------------------|
| Heading / toolbar / sheet title | 20sp | 500 | 28sp (1.4) | `HeadlineSmall` |
| Bot name / selected command / row title | 16sp | 500 | 24sp (1.5) | `TitleMedium` |
| Body / ordinary bot-command description / form text | 16sp | 400 | 24sp (1.5) | `BodyLarge` |
| Label / username / usage / counters / status | 14sp | 400 | 20sp (1.43) | `BodyMedium` |

Các tên appearance ở trên có prefix `TextAppearance.NexaChat.`. Button labels dùng `LabelLarge` 14sp/500 hiện có. Giữ fallback bold API 26–27 và font padding hiện có. Không đặt subtitle 12sp trong My Bots settings row: chỉ title. Description wrap; token/URL wrap và selectable khi thích hợp; không ellipsize credential. Username dài có thể ellipsize nếu full value vẫn đọc được qua semantics.

## Color

60/30/10 là phân bố thiết kế của mặt UI mới, chưa phải số đo ảnh chụp.

| Role | Value light / night | Usage |
|------|---------------------|-------|
| Dominant (60%) | `?attr/colorSurface` #FFF7FC / #151316 | Nền màn quản lý và sheet |
| Secondary (30%) | `?attr/colorSurfaceContainer` #F3ECF0 / #211F22 | Nhóm settings, vùng trạng thái, slash panel |
| Accent (10%) | `?attr/colorPrimary` #733F68 / #F4B2E2 | CTA chính, tab chọn, command chọn được, focus |
| Primary text | `?attr/colorOnSurface` #1D1B1E / #E8E0E5 | Heading, tên, mô tả thông thường |
| Secondary text | `?attr/colorOnSurfaceVariant` #4F434B / #D2C2CB | Username, suffix, counters, hướng dẫn và trạng thái |
| Destructive / error | `?attr/colorError` #BA1A1A / #FFB4AB | Xóa bot, thu hồi/đổi token có cảnh báo và lỗi có văn bản |

Accent reserved for: Create bot, Save profile/commands/delivery, Enable bot, Copy token trong receipt, selected-tab indicator, qualified command token và focus indication. Close, Keep delivery settings, Refresh, Commands, Load more, Disable bot dùng màu trung tính/themed ripple. Đổi/thu hồi token và xóa bot nằm trong nhóm riêng, không tranh CTA Save. Trạng thái active/revoked, polling/webhook và unavailable luôn có nhãn; không thêm semantic green hoặc chỉ dựa vào màu. Disabled dùng state list theo theme.

## Visual Hierarchy và Component Inventory

| Component | Hợp đồng cụ thể |
|-----------|----------------|
| Profile entry | Thêm `myBotsRow` là `SettingsRowView` trong nhóm Account, trước `recoveryEmailRow`; title My Bots, vector bot, chevron, padding ngang 16dp/dọc 8dp, target tối thiểu 64dp; navigate `myBotsFragment` trong `nav_main.xml`. |
| Owner list | `MyBotsFragment`: toolbar My Bots/Back, Create bot CTA; RecyclerView tên 16sp, `@username`/active-token và delivery mode 14sp; tap cả hàng mở `botManageFragment` bằng bot UUID, không token. |
| Create bot | Native create sheet với Username, Bot name, Description theo thứ tự; helper bounds và counters; Create bot ở footer, Close bot creation; không đưa secret vào args. |
| Manage bot | `BotManageFragment`: heading tên bot, username phụ, ba tab Profile / Commands / Delivery tối thiểu 48dp. Một nội dung cuộn; CTA Save tương ứng tab. Back giữ navigation tự nhiên. |
| Profile tab | Username read-only, Name/Description editable, Enabled switch; token Active/Revoked dạng chữ. Nhóm Token actions: Rotate token, Revoke token; Delete bot ở cuối riêng. Không có Reveal existing token. |
| Commands tab | RecyclerView các hàng native: summary `/name` + description; mở một hàng để sửa Name, Description, optional Usage suffix. Add command, Remove command từng hàng, count n/100, Save commands cho toàn bộ danh sách. |
| Delivery tab | Mode radio Polling / Webhook; Webhook URL, secret choices và drop-pending checkbox; trạng thái xác nhận riêng bên dưới với Refresh; Save delivery ở footer. Không có thử poll/gửi webhook trực tiếp từ Android. |
| Fresh token receipt | Một dialog/sheet không restorable: title Bot token, hướng dẫn copy/store now, token wrap/selectable, Copy token CTA và Close token details trung tính. Không chụp ảnh token để review. |
| Conversation Bots | Giữ More → Bots và một child sheet tag `conversation_bots`; tabs Installed / Discover, header/close cố định, danh sách cuộn; tab Discover có username-prefix input và Load more cuối list. |
| Bot rows / help | Tên, username, description, installed/unavailable text; Enable/Disable và Commands. Command help dùng complete current metadata, có Use command khi admission hợp lệ. |
| Slash panel | Giữ `botSlashPanel`, `botSlashList`, `botSlashEmpty`, `openBotsButton` trong cả layout và layout-land; panel trên composer, ngoài message list. |

Tên navigation/fragment mới là mục tiêu triển khai, không khẳng định đã tồn tại. Màn quản lý dùng insets hiện có; không fixed height cho form/tab. Sheet danh sách có vùng cuộn riêng, không nested list giữ keyboard/close ngoài tầm. Slash row min 64dp, 16dp ngang/8dp dọc; panel tối đa ba hàng default (192dp), co theo viewport/IME và cho cuộn tối đa 12 candidates hiện có.

**Focal point:** Owner list ưu tiên Create bot làm CTA chính. Manage screen ưu tiên tên bot và Save profile/commands/delivery của tab hiện tại; token/destructive actions là nhóm phụ. Token receipt ưu tiên Copy token; discovery ưu tiên tên bot và Enable. Không dùng nhiều nút accent cạnh tranh trong một vùng.

## API và State Contract

| UI operation | API / dữ liệu |
|--------------|----------------|
| Owner list/create | `GET /api/v1/bots/me?limit=20&cursor=...`; `POST /api/v1/bots/me` với `Idempotency-Key` UUID |
| Profile/detail/delete | `GET/PATCH/DELETE /api/v1/bots/me/{id}` |
| Commands save | `PUT /api/v1/bots/me/{id}/commands`, thay toàn bộ ordered list |
| Credential | `POST /api/v1/bots/me/{id}/token/rotate` với `Idempotency-Key`; `DELETE /api/v1/bots/me/{id}/token` |
| Webhook / status | `PUT/DELETE /api/v1/bots/me/{id}/webhook`; `GET /api/v1/bots/me/{id}/delivery` |
| Legacy catalog | Giữ `GET /api/v1/bots` array; không ép caller hiện có đọc BotPage |
| Discovery | `GET /api/v1/bots/discover?q=&limit=20&cursor=` → `{items,nextCursor}` |
| Conversation | Giữ `GET /api/v1/conversations/{id}/bots` và PUT/DELETE `.../bots/{username}` trả `ConversationBotsDto` |

`OwnerBotDto` chứa profile, commands, enabled, metadataVersion, credentialActive/generation, delivery; không token/hash/ciphertext. `DeliveryDto` chứa mode POLLING/WEBHOOK, URL, secretConfigured, pendingUpdateCount, inFlightCount, lastSuccessAt, lastErrorAt, safe lastErrorCode, nextRetryAt, generation. Hiển thị thời gian theo locale, giá trị thiếu là “Not yet”/“Chưa có”; không suy ra queue=0 từ trạng thái chưa tải.

`FreshBotCredential={bot,token,credentialGeneration}` chỉ trả một lần sau create/rotate. Lần lặp cùng operation nhận 409 `TOKEN_ALREADY_ISSUED` cùng safe bot ID; không trả token lần nữa. UI không đọc credential từ owner DTO và không dùng token làm human auth. Owner requests sử dụng authenticated Retrofit hiện có, với no-store/error/header-body logging exclusions theo API contract.

Owner stamp gồm session epoch + bot ID + request generation; discovery thêm query/cursor generation. Hủy request cũ và kiểm tra lại khi publish lên main thread. Mutation thành công vô hiệu GET/page cũ; giữ confirmed state riêng draft. Action admission dùng latest confirmed owner/session hoặc latest conversation state, không chỉ boolean ở lúc render. Session đổi xóa chi tiết/draft/secret và đóng receipt; ordinary safe profile draft có thể sống trong VM cùng session, không credentials.

## Interaction Contract

### Owner và validation

1. Load đầu: loading label/progress, không mutation; refresh: giữ confirmed data, spinner nhỏ. Mỗi form chỉ có một mutation; chặn double tap và tab/action xung đột; Back/Close vẫn khả dụng. Success chỉ announce một lần theo transition pending→confirmed, không replay observer.
2. Username immutable: lowercase ASCII `[a-z][a-z0-9_]*`, 5–32 ký tự, kết thúc `bot`; input không gồm `@`. Name 1–60, Description 0–512; owner tối đa 20 bot. Validate trước send, server vẫn quyết định uniqueness/quota. Trường lỗi giữ draft; scroll/focus đến lỗi đầu, error gắn label.
3. Commands editor chọn **native repeated rows**, không format nhiều dòng. Name 1–32 ASCII `[a-z0-9_]+`, không `/`/`@`; unique sau normalize theo API; Description 1–256; Usage suffix tùy chọn ≤128, không phải phần tên. Không tự tạo command từ text lỗi.
4. Add mở hàng mới; Remove bỏ hàng khỏi draft, có Restore command trung tính trước Save. Save commands gửi nguyên danh sách, không từng row request. Zero commands là hợp lệ; hiện empty state và Save commands, không ép start/help. Save zero yêu cầu xác nhận “Remove all listed commands?”; qualified external commands vẫn có thể được gửi thủ công, không phát minh suggestion.
5. Field-path `commands[i].…` ánh xạ đúng hàng đang draft; lỗi count/unique hiển thị cạnh field và summary. Save thành công thay confirmed metadata rồi refresh phạm vi chat khi mở/refresh; không giả định chủ bot đẩy metadata vào các conversation đang không hiện.
6. Back khi dirty profile/commands/delivery: Discard changes? → Keep editing / Discard changes. Không gọi Save tự động. Token/secret không xuất hiện trong confirmation hoặc Snackbar.

### Fresh token, clipboard và uncertain result

1. Receipt nhận **consumed in-memory nonreplaying event**, không sticky LiveData/SavedStateHandle/Bundle/navigation args/Room/preferences/network cache/log/toString. Không giữ raw token trong owner state. Consume đúng session/bot/operation; bỏ event nếu owner đã rời foreground.
2. Token TextView và secret EditText `saveEnabled=false`, `freezesText=false` khi có, container tắt save-from-parent/autofill cho secret. Không có saved token restore sau process death/orientation. Dismiss, background, owner-session change và destroy view xóa text/refs/listener giữ credential; lost token phục hồi bằng explicit Rotate token.
3. Áp `FLAG_SECURE` vào window hiển thị credential trước bind; lưu cờ secure trước đó cho từng window, chỉ gỡ bit do receipt thêm. Không clear toàn bộ window flags hoặc gỡ secure đã có. Secret editor cũng dùng window guard khi visible; không tạo hứa hẹn chống mọi capture/OEM.
4. Copy chỉ khi receipt/session còn hợp lệ, ghi sensitive `ClipData` với extras `EXTRA_IS_SENSITIVE` API 33+ hoặc literal `android.content.extra.IS_SENSITIVE` ở API cũ. Đây là preview hint, không phải mã hóa clipboard.
5. Default expiry **120 giây từ lần Copy cuối** để dán vào ứng dụng bên ngoài. Dismiss/background scrub visible token nhưng **không xóa clipboard ngay**. In-memory expiry và session change chỉ clear nếu clip hiện tại còn nonce/fingerprint do lần Copy này sở hữu; không clear clipboard mới của người dùng. Không persist token/cleanup state; fingerprint/nonce chỉ trong RAM.
6. Clipboard cleanup là best-effort: Android hạn chế đọc clipboard khi background, timer/process có thể dừng; khi resume clear owned clip đã hết hạn nếu đọc được. Không tự đọc/clear clipboard không thuộc app, không yêu cầu background service, không hứa clear sau process death. Owner có thể revoke/rotate token thất lạc.
7. Không auto-retry create/rotate khi timeout/disconnect/response bị mất. Giữ operation UUID/fingerprint không secret; chuyển sang uncertain state. Với `TOKEN_ALREADY_ISSUED` dùng safe bot ID fetch detail; với timeout create refresh My Bots để tìm username. Chỉ khi đã xác nhận bot mới cho explicit Rotate; nếu chưa thấy, tiếp tục Refresh, không create duplicate.
8. Rotate có confirmation rằng credential cũ ngừng hoạt động; operation mới chỉ sau tap/confirm mới. Revoke giữ pending updates và làm delivery dừng; Delete bot thu hồi token/xóa pending/config nhưng giữ lịch sử chat. Failure uncertain của revoke/delete phải fetch trước khi cho thử lại; không suy diễn thành công từ dialog đóng.

### Delivery

1. Mode chọn là draft, status hiển thị **confirmed mode** riêng. Polling dùng external client; Android không gọi getUpdates. Chọn Polling rồi Save từ Webhook gọi DELETE webhook duy nhất; chọn Webhook gọi PUT duy nhất, không gọi cả hai consumers. Sau mutation fetch status có stamp mới.
2. URL chỉ HTTPS public destination; validate scheme trước send, server xác minh host/DNS/TLS. Không nút bỏ qua kiểm tra, URL riêng/internal bị lỗi typed; không hiển thị receiver body, stack, code snippet hoặc raw server exception.
3. Secret editor password-like, no suggestions/autofill/restorable text, không refill stored secret. Choices **Keep current / Replace / Clear** rõ ràng: KEEP không gửi secretToken; REPLACE bắt buộc nhập `[A-Za-z0-9_-]{1,256}`; CLEAR gửi action rõ ràng. First webhook phải REPLACE + secret; không KEEP khi chưa có secret. CLEAR webhook đã có cần confirm cảnh báo receiver authentication, server quyết định tính hợp lệ.
4. `secretConfigured` chỉ render Configured / Not configured. Clear input/secret draft sau confirmed Save hoặc rời/background/session change; khi request lỗi có thể giữ các field không secret, nhập lại secret cho retry. Không lưu secret trong generic DTO/state snapshot.
5. Drop pending updates mặc định false, không sticky sang edit kế tiếp. Chỉ gửi true sau explicit checkbox + confirmation tại Save, cho cả cấu hình/xóa webhook; cancel giữ queue. Refresh không đổi mode/queue. Confirmed status cập nhật pending/in-flight/last success/safe error/next retry; unknown không bằng healthy.
6. `BOT_WEBHOOK_ACTIVE`/`BOT_POLL_CONFLICT`/`BOT_DELIVERY_CHANGED`: typed conflict copy + Refresh status, không polling fallback ngầm. `BOT_WEBHOOK_KEY_MISSING` giữ form an toàn và báo service chưa sẵn sàng. Safe lastErrorCode ánh xạ timeout/unreachable/rejected/configuration/general; không render code raw.

### Discovery, conversation và slash

1. Conversation DTO giữ **toàn bộ installed dynamic bots (max 32)** và profile built-in kể cả chưa bật, với shape `{bots,canManage,available,unavailableReason}`. Installed tab filter `isInstalled`; discovery pages độc lập, không thay confirmed installed state. Built-in chưa bật vẫn xuất hiện/enableable trong legacy flow và được merge vào Discover bằng UUID.
2. Discover default q rỗng; username-prefix 0–32 ký tự, helper “Search by username”. Debounce 300ms, bỏ `@` đầu theo helper, normalize lowercase; request page 20. Query đổi reset cursor/items, không dùng cursor query cũ; merge pages theo UUID, giữ order username/id từ server; built-in bổ sung cũng phải khớp prefix q hiện tại. Load more chỉ khi nextCursor, pending disabled; trang lỗi giữ items và retry đúng cursor.
3. Mutation Enable/Disable nhận whole confirmed conversation DTO; update installed set và merge row status theo UUID. Không optimistic enable; max32 disable Enable và hiển thị limit, vẫn cho Disable/Commands. Unavailable installed item vẫn removable nếu server cho quản lý; không dùng command nếu bot inactive.
4. `canManage=false`: help/installed vẫn đọc được, mutations fail closed; available=false/session mismatch/member loss: không install/use/suggestions, giải thích typed. E2EE không gợi ý tắt mã hóa. Không tiết lộ peer block. Close/help/retry không mất draft chat.
5. Suggestions derive **complete installed current command metadata**, không discovery page hoặc catalog đầu. No network per slash keystroke; chỉ installed+enabled+available, tối đa 12 candidates stable order. Empty command list không tạo command giả; available qualified manual command vẫn đi normal composer/send path.
6. Giữ parsing `/`, `/he`, `/help@prefix`, cursor trong command đầu; slash/mention mutually exclusive. Không suggestions lúc edit/audio/attachments/unavailable hoặc cursor trong arguments. Reply draft giữ reply context.
7. Use command kiểm tra latest conversation/session/installation/current command definition cả sheet trước result lẫn `ChatFragment` trước insertion; result dùng các key `CONVERSATION`, `SESSION`, `USERNAME`, `COMMAND` hiện có. Đổi metadata hoặc scope thì bỏ selection cũ và refresh, không insert stale.
8. Selection thay chỉ first token bằng `/command@username`, giữ arguments/mention spans/reply draft, thêm space nếu chưa có args, focus composer/keyboard; **không auto-send/auto-enable**. Bot replies vẫn normal incoming message với tên bot/Bot marker, timestamp/order/history, không synthetic reply thành công.

## Loading / Empty / Error / Success States

| Surface | Empty / loading | Error / retry | Confirmed success |
|---------|-----------------|---------------|-------------------|
| My Bots | Loading bots; no bots → heading/body/Create bot | Initial error + Try again; refresh giữ list | Bot created; list/detail refresh, fresh receipt một lần |
| Manage/profile | Loading bot; missing bot không form editable | Field error giữ draft; unavailable → Back to My Bots | Profile saved, confirmed enabled/token status |
| Commands | No commands yet; Add command + Save zero hợp lệ | Row field errors; save error giữ nonsecret draft | Commands saved; authoritative list |
| Delivery | Loading status; no last success → Not yet | Typed safe error, Refresh status / explicit save retry | Delivery settings saved; confirmed mode/counts |
| Token receipt | Không loading placeholder token; chỉ mở khi fresh event | Uncertain/lost → Refresh bot rồi Rotate token | Token copied; không đọc token qua Snackbar/a11y announcement |
| Installed | Loading installed; none → Discover bots | Scope/error + retry, draft chat giữ | Bot enabled/disabled announced once |
| Discover | Searching; empty q catalog empty khác no matches | First-page error + Try again; page error + Retry loading more | Added page, no success toast mỗi page |
| Slash | No bots enabled / No matching commands + Open Bots | Metadata unavailable → Open Bots; normal sending còn dùng được | Insertion vào composer, không gửi |

User-facing errors map theo typed code, không `Throwable.getMessage()`/`error.message` raw: VALIDATION_FAILED→field mapping, BOT_USERNAME_TAKEN→Username taken, BOT_NOT_FOUND/BOT_UNAVAILABLE→unavailable, TOKEN_ALREADY_ISSUED→receipt unavailable recovery, BOT_IDEMPOTENCY_CONFLICT→Refresh before retry, RATE_LIMITED→localized wait/retry-after. Quota trả typed validation/quota kind, không phát minh mã wire. Auth/session errors invalidate scope; generic/network copy nêu thao tác+next step. Retry read được phép, secret mutation cần explicit action sau reconciliation.

## Copywriting Contract

Thêm resource phase-owned `bot_owner_*`, `bot_discovery_*`, `bot_delivery_*`, `bot_token_*` trong values và values-vi; giữ `bot_*` hiện có cho conversation. Username/command/server descriptions không tự dịch. Không hardcode UI text trong Java; placeholders có thứ tự, count dùng plurals. Root sở hữu selective staging EN/VI.

| Element | English | Vietnamese |
|---------|---------|------------|
| Entry / owner title | My Bots | Bot của tôi |
| Primary CTA / create title | Create bot | Tạo bot |
| Create fields | Username / Bot name / Description | Tên người dùng / Tên bot / Mô tả |
| Username helper | 5–32 characters. Start with a letter and end with bot. This cannot be changed. | 5–32 ký tự. Bắt đầu bằng chữ cái và kết thúc bằng bot. Không thể đổi sau khi tạo. |
| Owner empty heading | No bots yet | Chưa có bot nào |
| Owner empty body | Create a bot to receive commands from chats where it is enabled. | Tạo bot để nhận lệnh từ các cuộc trò chuyện đã bật bot. |
| Tabs | Profile / Commands / Delivery | Hồ sơ / Các lệnh / Nhận lệnh |
| Save actions | Save profile / Save commands / Save delivery | Lưu hồ sơ / Lưu lệnh / Lưu cấu hình nhận lệnh |
| Command actions | Add command / Remove command / Usage suffix (optional) | Thêm lệnh / Xóa lệnh / Phần sử dụng bổ sung (tùy chọn) |
| Draft removal | Command removed. / Restore command | Đã xóa lệnh khỏi bản nháp. / Khôi phục lệnh |
| Commands empty | No commands yet. Add a command, or save an empty list. | Chưa có lệnh nào. Thêm lệnh hoặc lưu danh sách trống. |
| Command helper | Use lowercase letters, numbers and underscores, without / or @. | Dùng chữ thường, số và dấu gạch dưới, không có / hoặc @. |
| Validation | Check the highlighted fields and try again. | Kiểm tra các trường được đánh dấu rồi thử lại. |
| Username collision | This username is taken. Choose another username. | Tên người dùng này đã được dùng. Hãy chọn tên khác. |
| Duplicate command | Command names must be unique. | Tên các lệnh không được trùng nhau. |
| Limits | You can own up to 20 bots. / This chat can enable up to 32 bots. | Bạn có thể sở hữu tối đa 20 bot. / Cuộc trò chuyện có thể bật tối đa 32 bot. |
| Loading | Loading bots… / Loading bot… / Loading delivery status… | Đang tải bot… / Đang tải thông tin bot… / Đang tải trạng thái nhận lệnh… |
| Load error | Could not load bots. Check your connection and try again. | Không tải được bot. Kiểm tra kết nối rồi thử lại. |
| Save error | Could not save changes. Check your connection and try again. | Không lưu được thay đổi. Kiểm tra kết nối rồi thử lại. |
| Missing/unavailable | This bot is unavailable. Return to My Bots and refresh. | Bot này không khả dụng. Quay lại Bot của tôi rồi làm mới. |
| Success | Bot created. / Profile saved. / Commands saved. / Delivery settings saved. | Đã tạo bot. / Đã lưu hồ sơ. / Đã lưu lệnh. / Đã lưu cấu hình nhận lệnh. |
| Credential states | Token active / Token revoked | Token đang hoạt động / Đã thu hồi token |
| Receipt title / body | Bot token / Copy and store this token now. It is shown only once. Anyone with it can control your bot. | Token của bot / Sao chép và lưu token ngay. Token chỉ hiển thị một lần. Người có token có thể điều khiển bot của bạn. |
| Close create form | Close bot creation | Đóng cửa sổ tạo bot |
| Receipt actions | Copy token / Close token details | Sao chép token / Đóng thông tin token |
| Clipboard success | Token copied. Paste it into your bot setup now. Clipboard cleanup is attempted after 2 minutes. | Đã sao chép token. Dán vào cấu hình bot ngay. Ứng dụng sẽ thử xóa token khỏi bảng nhớ tạm sau 2 phút. |
| Uncertain issuance | The request may have completed, but the token was not received. Refresh your bot, then rotate the token if needed. | Yêu cầu có thể đã hoàn tất nhưng chưa nhận được token. Làm mới bot rồi đổi token nếu cần. |
| Already issued/lost | This token cannot be shown again. Rotate the token to get a new one. | Không thể hiển thị lại token này. Đổi token để nhận token mới. |
| Token actions | Rotate token / Revoke token / Delete bot | Đổi token / Thu hồi token / Xóa bot |
| Rotate confirmation | Rotate token? The current token will stop working. Copy the new token when it appears. | Đổi token? Token hiện tại sẽ ngừng hoạt động. Sao chép token mới khi hiển thị. |
| Revoke confirmation | Revoke token? Your bot will stop receiving and sending messages until you rotate its token. Pending updates are kept. | Thu hồi token? Bot sẽ ngừng nhận và gửi tin nhắn cho đến khi bạn đổi token. Lệnh đang chờ được giữ lại. |
| Delete confirmation | Delete %1$s? Its token and pending updates will be removed. Existing chat messages remain. | Xóa %1$s? Token và lệnh đang chờ sẽ bị xóa. Tin nhắn đã có trong cuộc trò chuyện được giữ lại. |
| Empty-list confirmation | Remove all listed commands? Chats will no longer show command suggestions for this bot. | Xóa toàn bộ lệnh trong danh sách? Cuộc trò chuyện sẽ không còn gợi ý lệnh cho bot này. |
| Dirty back | Discard changes? / Keep editing / Discard changes | Bỏ thay đổi? / Tiếp tục sửa / Bỏ thay đổi |
| Delivery modes / helper | Polling / Webhook / Use one delivery mode at a time. Polling runs in your external bot client. | Lấy lệnh định kỳ / Webhook / Chỉ dùng một cách nhận lệnh tại một thời điểm. Việc lấy lệnh chạy trong ứng dụng bot bên ngoài. |
| Webhook URL / helper | Webhook URL / Use a publicly reachable HTTPS address. | URL webhook / Dùng địa chỉ HTTPS có thể truy cập công khai. |
| Secret choices | Keep current secret / Replace secret / Clear secret | Giữ khóa xác thực hiện tại / Thay khóa xác thực / Xóa khóa xác thực |
| Secret states | Secret configured / No secret configured | Đã cấu hình khóa xác thực / Chưa cấu hình khóa xác thực |
| First secret helper | Enter a secret to set up your first webhook. | Nhập khóa xác thực để thiết lập webhook lần đầu. |
| Clear secret confirmation | Clear the webhook secret? Your receiver will no longer receive this authentication secret. | Xóa khóa xác thực webhook? Bộ nhận sẽ không còn nhận khóa xác thực này. |
| Queue drop / confirmation | Drop pending updates / Drop pending updates? These updates cannot be recovered. | Xóa lệnh đang chờ / Xóa lệnh đang chờ? Không thể khôi phục các lệnh này. |
| Status labels | Pending updates / In flight / Last successful delivery / Last error / Next retry / Not yet | Lệnh đang chờ / Đang gửi / Lần gửi thành công gần nhất / Lỗi gần nhất / Lần thử tiếp theo / Chưa có |
| Status actions | Refresh status / Try again / Keep delivery settings | Làm mới trạng thái / Thử lại / Giữ cấu hình nhận lệnh |
| Delivery conflict | Delivery settings changed or another receiver is active. Refresh the status before trying again. | Cấu hình nhận lệnh đã đổi hoặc có bộ nhận khác đang hoạt động. Làm mới trạng thái trước khi thử lại. |
| URL error | This webhook address is not supported. Use a public HTTPS address. | Địa chỉ webhook này không được hỗ trợ. Dùng địa chỉ HTTPS công khai. |
| Delivery error / service | Delivery failed. Check your receiver and refresh the status. / Webhook setup is temporarily unavailable. Try again later. | Gửi lệnh thất bại. Kiểm tra bộ nhận rồi làm mới trạng thái. / Tạm thời chưa thể cấu hình webhook. Hãy thử lại sau. |
| Discover tabs / search | Installed / Discover / Search by username | Đã bật / Khám phá / Tìm theo tên người dùng |
| Discovery paging | Load more / Retry loading more / Searching bots… | Tải thêm / Thử tải thêm / Đang tìm bot… |
| Discovery empty | No matching bots. Try another username prefix. | Không có bot phù hợp. Thử phần đầu tên người dùng khác. |
| Catalog empty | No bots available. Try again later. | Chưa có bot khả dụng. Hãy thử lại sau. |
| Installed empty | No bots enabled. Open Discover to enable a bot. | Chưa bật bot nào. Mở Khám phá để bật bot. |
| Chat scope / permission | Bots are unavailable in encrypted chats. / Only group admins can enable or disable bots. / Your session changed. Reopen Bots. | Bot không khả dụng trong cuộc trò chuyện mã hóa. / Chỉ quản trị viên nhóm có thể bật hoặc tắt bot. / Phiên đăng nhập đã đổi. Hãy mở lại Bot. |

Giữ copy Phase 2 cho Enable/Disable/Commands/Use/Open/Close Bots, no matching commands và unavailable-chat; actions tiếp cận có bot name, ví dụ “Enable %1$s”/“Bật %1$s”. Secrets không được đọc trong announcement; receipt body và nút được đọc, token selectable chỉ trong foreground theo lựa chọn người dùng.

## Accessibility và kiểm tra có phạm vi

- Heading semantic cho title, bot group; label rõ cho fields/secret action; errors polite live region; focus lỗi đầu; whole row command có qualified command + description + bot name, child decorative tránh đọc lặp. Tab/state/selected/disabled semantics theo Material, không màu đơn độc.
- Target/action min48dp, mô tả wrap, controls còn trong vùng cuộn khi font tăng; thứ tự focus heading→fields→Save→danger actions. Keyboard/DPAD Enter chọn command, không gửi; giữ Back/IME/insets/portrait-landscape chat theo pattern hiện có.
- Executor kiểm tra source/JVM có ý nghĩa: state scopes/queued stale callbacks; DTO không token; action admission và no-auto-send; command atomic validation; installed metadata độc lập pagination; errors/empty/retry; exact semantic tokens/IDs/copy; receipt nonreplay/no saved secrets và secure-window ownership; clipboard deadline/ownership bằng API seams.
- **Pending runtime review:** light/night visual fit, portrait/landscape/keyboard/IME, 200% font, TalkBack/DPAD, tab/forms/restoration, token dialog/background/clipboard external paste/expiry trên API hỗ trợ. Không có device/emulator/AVD hay screenshot chứng minh; source checks/APK không thay các quan sát này.
- Giữ hai nhóm `02-UAT.md` pending. Phase 3 được planning trên source Phase 2 đã triển khai; không đặt điều kiện chứng nhận thiết bị giả hoặc tự đánh dấu runtime passed.

## Registry Safety

| Registry | Blocks Used | Safety Gate |
|----------|-------------|-------------|
| Native Android / Material hiện có | SettingsRowView, NexaBottomSheetFragment, Material inputs/buttons/dialogs, RecyclerView | Source/version catalog inspected 2026-12-22; không registry import |
| shadcn official | None | N/A — native Android, không `components.json` design system |
| Third-party UI registries | None | N/A — không khai báo block hoặc registry bên ngoài |

Không có third-party block cần `shadcn view`; không ghi “passed” cho gate chưa chạy. Không thêm phụ thuộc UI. Official Android clipboard/FLAG_SECURE docs được đọc 2026-12-22 qua Context7 CLI `/websites/developer_android` và Android Developers; sensitive extra là hint, FLAG_SECURE áp dụng window. Template: `gsd-core/templates/UI-SPEC.md`; `references/ui-brand.md` chỉ hướng dẫn output GSD, không phải brand palette Android.

## Checker Sign-Off

- [x] Dimension 1 Copywriting: pending
- [x] Dimension 2 Visuals: pending
- [x] Dimension 3 Color: pending
- [x] Dimension 4 Typography: pending
- [x] Dimension 5 Spacing: pending
- [x] Dimension 6 Registry Safety: pending

**Approval:** approved — gsd-ui-checker verified all six dimensions; runtime review remains pending separately.

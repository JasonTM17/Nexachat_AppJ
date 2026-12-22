---
phase: 2
slug: bots-slash-commands
status: ready
shadcn_initialized: false
preset: none
created: 2026-12-22
---

# Phase 2 — UI Design Contract

> Canonical visual and interaction contract for the Android Bots + Slash Commands feature. Derived from 02-CONTEXT.md, BOT-01 through BOT-07, the approved API contract, and existing Android resources/components. Routine choices are autonomous as requested by the user.

## Design System

| Property | Value |
|----------|-------|
| Tool | Existing native Android XML/ViewBinding and themed programmatic Views |
| Preset | Not applicable; Android Java, not React |
| Component library | Material Components 1.12.0, AppCompat, RecyclerView 1.3.2 |
| Icon library | Existing local Android vector drawables; add a local 24dp bot vector only if needed |
| Font | Existing `@font/inter`; inherit NexaChat text appearances |
| Sheet scaffold | `NexaBottomSheetFragment`: expanded on show, skip collapsed, `sheet_max_width` 640dp, resize for keyboard, `applySheetInsets` |
| Theme | Existing Material3 semantic attributes and light/night resources; no new palette |

Use `Widget.NexaChat.Button.Text` and existing MaterialButton styling for actions. Do not add web component frameworks, external registries, remote fonts, remote images or a new design system. Android layouts in both `layout/fragment_chat.xml` and `layout-land/fragment_chat.xml` must expose the same new binding IDs.

## Spacing Scale

Android layout sizes are dp; text sizes are sp. Reuse existing resource tokens. All new spacing is a multiple of 4dp.

| Token | Value | Usage |
|-------|-------|-------|
| `space_xs` | 4dp | Name/status gaps and small internal spacing |
| `space_sm` | 8dp | Command/description gaps and row vertical padding |
| `space_md` | 16dp | Sheet/catalog/slash row horizontal padding and section gaps |
| `space_lg` | 24dp | Sheet header/footer vertical breathing room |
| `space_xl` | 32dp | Large empty-state spacing only |
| `min_touch_target` | 48dp | Minimum target for every action and keyboard-focusable command |
| `list_item_min_height` | 64dp | Two-line slash suggestion row minimum |

Existing `space_inset` remains 12dp for current chat components; new slash suggestion rows use `space_md` at 16dp. Exceptions: existing 1dp divider/stroke and 2dp focus stroke remain unchanged. These are drawing tokens, not new spacing. `sheet_handle_width` 32dp and `sheet_handle_height` 4dp are inherited. Do not use fixed row heights for wrapping descriptions or large text.

## Typography

Exactly three text sizes and two design weights for new feature surfaces: 14/16/20sp and 400/500. The existing API 26–27 bold fallback for weighted text is inherited.

| Role | Size | Weight | Line Height | Existing appearance |
|------|------|--------|-------------|---------------------|
| Body / command description | 16sp | 400 | 24sp (1.5) | `TextAppearance.NexaChat.BodyLarge` |
| Label / username / status / usage | 14sp | 400 | 20sp (1.43) | `TextAppearance.NexaChat.BodyMedium` |
| Bot name / slash command | 16sp | 500 | 24sp (1.5) | `TextAppearance.NexaChat.TitleMedium` |
| Sheet heading | 20sp | 500 | 28sp (1.4) | `TextAppearance.NexaChat.HeadlineSmall` |

Use the existing type.xml and values-v28/type.xml behavior. Command syntax uses the same font; no monospace font download. Descriptions wrap. Command tokens and usernames may ellipsize at the end while their full value remains available to accessibility. Text must scale with Android font settings without hiding enable/disable or retry actions.

## Color

The 60/30/10 balance is a visual allocation guideline for the new sheet and suggestion surface; do not recolor the existing chat.

| Role | Value (light / night) | Usage |
|------|-----------------------|-------|
| Dominant (60%) | `?attr/colorSurface` #FFF7FC / #151316 | Sheet and principal content background |
| Secondary (30%) | `?attr/colorSurfaceContainer` #F3ECF0 / #211F22 | Suggestion panel and subtle installed-state containers |
| Accent (10%) | `?attr/colorPrimary` #733F68 / #F4B2E2 | Enable CTA, qualified command text, focus indication |
| Primary text | `?attr/colorOnSurface` #1D1B1E / #E8E0E5 | Names, title, ordinary description text |
| Secondary text | `?attr/colorOnSurfaceVariant` #4F434B / #D2C2CB | Username, usage, statuses, permission explanation |
| Error | `?attr/colorError` #BA1A1A / #FFB4AB | Failed request explanation only |

Accent reserved for: enabling a bot, the command token in selectable rows, and focus/selected state. Keep close/help/disable actions neutral with existing text-button styling. Installed state has a textual label, not color alone. Disable is reversible and does not use destructive red. Use semantic disabled text/container tokens and normal themed ripple; no hard-coded light colors in Views.

## Approved API and State Contract

- `GET /api/v1/bots` returns the authenticated catalog, but the conversation UI uses a single `GET /api/v1/conversations/{id}/bots` for catalog plus installation state.
- Conversation state: `{bots, canManage, available, unavailableReason}`. Each bot: `{id, username, displayName, description, installed, commands:[{command,description,usage}]}`.
- `PUT` or `DELETE /api/v1/conversations/{id}/bots/{username}` returns the updated complete conversation state. Replace the locally displayed state with this authoritative response.
- `helper_bot` supports `start`, `help`, `echo`, `time`; `dice_bot` supports `start`, `help`, `roll`.
- `id` is the bot's sender identity. Bots are separate from conversation members; never list them as human group members, presence participants, calling peers or encryption devices.
- Every suggestion inserts a qualified command such as `/echo@helper_bot ` or `/roll@dice_bot `. Arguments are entered in the existing composer and sent through the normal message path.
- UI permission checks guide available controls; the server is authoritative. Unknown/unloaded permissions fail closed for installation changes.

## Component Inventory and Layout

| Component | Contract |
|-----------|----------|
| Chat entry | Add a localized **Bots** row to the existing More actions dialog. Keep the toolbar unchanged. The row remains discoverable in E2EE chats so the feature limitation can be explained. |
| Bots sheet header | Heading **Bots**, concise conversation-scoped description, and a close action with 48dp target and localized accessibility label. Do not add another navigation screen. |
| Bot catalog rows | One scrollable list of all built-ins. The primary visual anchor is the bot display name with its textual installation state (**Enabled in this chat** or **Not enabled**); **Enable bot** is the principal action for an uninstalled bot. Each row also shows `@username`, description, Disable and Commands actions as appropriate. No catalog search is needed for two bots. |
| Command help | Commands action expands the bot's command list within the sheet or opens a themed help dialog. Each entry shows qualified command, short description, usage and a **Use command** action. No network request is needed for help. |
| Slash panel | A RecyclerView directly above the existing composer/attachment stack, outside the message list. Match the existing mention-picker integration pattern. No dialog, automatic keyboard dismissal or modal overlay. |
| Slash row | Minimum 64dp with `space_md` (16dp) horizontal inset, command token on the first line and description plus bot name on the second. Entire row is selectable/focusable with a themed ripple. Show at most three rows of height at default text scale (192dp); allow scrolling through at most 12 locally filtered candidates. Cap to remaining vertical space with keyboard visible. |
| State text | Loading, permission, E2EE and request errors appear within the sheet; retry is a separate 48dp action. Errors do not replace chat content. |

Catalog and command help can use a RecyclerView or a ScrollView for the small fixed catalog. Avoid nested scrolling that traps the close or enable controls. Suggestion row height must grow for large text; the panel scrolls instead of covering the composer. Existing reply/edit/attachment/error/notice banners and scroll-to-bottom positioning remain reachable in portrait and landscape.

## Interaction Contract

### Discovery and Management

1. More → Bots opens exactly one child-fragment sheet for the current conversation. Duplicate taps do not create duplicate sheets.
2. Refresh conversation bot state when the sheet opens. Retain current successful data during a refresh, with a small loading indicator; first load shows a loading label and no enabled mutation controls.
3. Enable/Disable acts immediately because the operation is reversible and deletes no history. Disable repeated taps on the affected row while its request is pending; keep unrelated help and close usable.
4. Successful mutation updates the whole state, updates slash suggestions in the chat and announces the concise result. A failure preserves the last confirmed installation state, shows a retryable explanation, and allows reopening/refetching.
5. `canManage=false` keeps profiles, installed status and command help visible, hides or disables mutation actions, and displays the manager explanation once above the list. Installed bot commands remain usable by ordinary members.
6. `available=false` clears slash candidates and prevents command insertion and installation changes. Render the mapped E2EE/block/membership explanation rather than a raw server enum/string. Never suggest turning off encryption as the next step.
7. Commands for an uninstalled bot remain viewable as help, but **Use command** is disabled with **Enable this bot to use its commands**. Do not silently enable bots or send a command when browsing help.

### Slash Suggestions and Composer

1. Activate only when a new plain-text draft starts with `/` and the cursor is inside the first command token. Filter installed bots locally by command prefix and optional `@username` prefix, case-insensitively. `/` shows available installed commands in stable bot/command order.
2. Do not show slash suggestions while editing an existing message, recording audio, submitting attachments, in an unavailable chat, or after the cursor moves into arguments. A reply-to draft may use slash commands and retain its reply context.
3. `/he`, `/help@he` and `/echo@helper_bot` use slash parsing. An `@` inside the slash token must not open the human mention picker. Slash and mention panels are mutually exclusive.
4. Selection replaces only the first command token with `/command@username`. Preserve existing argument text and the reply draft. If no arguments exist, append one space and place the cursor after it; if arguments exist, retain them and place the cursor at the end. Preserve ordinary mention spans/offsets through the existing draft edit mechanism.
5. Selection fills the composer, dismisses only the help sheet if applicable, restores composer focus and keeps the keyboard visible. It never sends automatically. Existing Send/IME Send/offline retry behavior remains the only send path.
6. No installed bots: show a compact **No bots enabled** message and a 48dp **Open Bots** action while a slash query is active. Zero matching commands: show **No matching commands** and the same help action. Do not manufacture a command candidate.
7. A catalog-fetch failure does not disable ordinary chat sending. Hide stale command candidates after availability/auth changes, retain the draft and expose **Open Bots** to retry in the sheet.

### Bot Replies

Render server-persisted replies through the existing incoming-message adapter. A bot reply must visibly identify its bot name and a localized **Bot** label, or an equivalent explicit bot marker in its stable display name when the message schema uses sender names. Do not present bot replies as SYSTEM notices attributed to a human. Preserve timestamps, reply reference, ordering and existing message actions. Do not synthesize a successful reply locally before the server message arrives.

## Copywriting Contract

All Android feature text is added as `bot_*` resources to both values/strings.xml and values-vi/strings.xml. Existing strings and unrelated worktree edits are preserved. Wire command tokens/usernames are not translated. Built-in command descriptions may map to localized resources by known username/command; unknown future bots retain their server-provided description.

| Element | English | Vietnamese |
|---------|---------|------------|
| Menu / sheet title | Bots | Bot |
| Sheet description | Enable bots in this chat, then type / to choose a command. | Bật bot trong cuộc trò chuyện này, rồi nhập / để chọn lệnh. |
| Primary CTA | Enable bot | Bật bot |
| Reversible action | Disable bot | Tắt bot |
| Help action | Commands | Các lệnh |
| Insert action | Use command | Dùng lệnh |
| Installed state | Enabled in this chat | Đã bật trong cuộc trò chuyện |
| Uninstalled state | Not enabled | Chưa bật |
| Loading | Loading bots… | Đang tải bot… |
| Empty installed heading | No bots enabled | Chưa bật bot nào |
| Empty installed body | Open Bots to enable a bot and see its commands. | Mở Bot để bật bot và xem các lệnh. |
| Catalog empty heading | No bots available | Chưa có bot khả dụng |
| Catalog empty body | Try again later. | Hãy thử lại sau. |
| Empty search | No matching commands | Không có lệnh phù hợp |
| Open management | Open Bots | Mở Bot |
| Initial/refresh error | Could not load bots. Check your connection and try again. | Không tải được bot. Kiểm tra kết nối rồi thử lại. |
| Mutation error | Could not update this bot. Try again. | Không cập nhật được bot này. Hãy thử lại. |
| Retry | Try again | Thử lại |
| Manager restriction | Only group admins can enable or disable bots. | Chỉ quản trị viên nhóm có thể bật hoặc tắt bot. |
| E2EE restriction | Bots are unavailable in encrypted chats. | Bot không khả dụng trong cuộc trò chuyện mã hóa. |
| Block restriction | Bots are unavailable while this chat is blocked. | Bot không khả dụng khi cuộc trò chuyện này bị chặn. |
| Membership restriction | You no longer have access to this chat. | Bạn không còn quyền truy cập cuộc trò chuyện này. |
| Use disabled hint | Enable this bot to use its commands. | Bật bot này để dùng các lệnh. |
| Enable success | Bot enabled | Đã bật bot |
| Disable success | Bot disabled | Đã tắt bot |
| Bot attribution | Bot | Bot |
| Close accessibility | Close Bots | Đóng Bot |
| Command accessibility | Insert %1$s, %2$s | Chèn %1$s, %2$s |

Destructive confirmation: none. Disabling is a reversible installation change and preserves existing replies. No confirmation dialog is required. Backend unknown/ambiguous command responses remain durable ordinary bot messages and include qualified usage guidance; do not display raw stack traces or internal codes in Android UI.

## Lifecycle, Accessibility and Verification

- Store successful bot state in a conversation-scoped ViewModel/repository; associate request results with the current conversation/session and generation. A later request must not be overwritten by an older GET or mutation callback.
- Observe UI state with `getViewLifecycleOwner()`. Release binding/adapters/listeners in `onDestroyView`; dispose subscriptions and invalidate obsolete callbacks on scope changes. Reattach the help insertion listener when FragmentManager restores a sheet.
- Prefer fragment-result communication or a parent-scoped ViewModel for command insertion, ensuring it reaches only the current chat and cannot send twice after rotation.
- Close, retry, mutations and command rows have at least 48dp targets; use text plus disabled state, not color alone. Decorative icons/handles are excluded from TalkBack. Slash rows announce full qualified token and description once.
- Support DPAD focus and Enter selection; Down from the composer focuses the first visible slash row when the slash panel is open, matching mention-picker behavior. Selection returns focus to the composer. Do not make the RecyclerView itself an extra TalkBack stop.
- Announce request errors and successful mutation once through a polite live region/event. Re-rendering or rotation must not repeat a previously handled announcement.
- Verify pure slash filtering/insertion rules, arguments and mention offset preservation, no suggestions for unavailable/edit/attachment states, stale callback protection, permission controls and successful mutation state replacement. Build both layout variants and verify English/Vietnamese resource parity.
- Device review targets: light/night, portrait/landscape, keyboard open, 200% text, TalkBack/DPAD, and sheet close/enable/disable/help flows. Record device checks as pending if no device/emulator is available; do not claim screenshots or runtime verification without evidence.

## Registry Safety

| Registry | Blocks Used | Safety Gate |
|----------|-------------|-------------|
| Existing local Android/Material components | Bottom sheet, MaterialButton, RecyclerView, text appearances, vector drawables | Not applicable — no external registry blocks introduced; codebase inventory inspected 2026-12-22 |
| shadcn official | None | Not applicable — native Android Java |
| Third-party registries | None | Not applicable — none declared or fetched |

## Sources and Defaults

| Source | Decisions Used |
|--------|----------------|
| 02-CONTEXT.md / BOT requirements | Bots from chat, installation/help, slash inserts, vi/en, role/E2EE restrictions, durable replies, preserved existing work |
| Approved API contract from orchestrator | Single conversation state GET, bot/command DTO fields, helper_bot/dice_bot, authoritative permissions, qualified insertion |
| `NexaBottomSheetFragment.java` | Expanded sheet, max width, resize and insets |
| `ChatFragment.java` / portrait and landscape chat layouts | More actions dialog, composer text watcher, mention picker, child-fragment restoration and banner stack integration |
| `dimens_nexachat.xml`, `type.xml`, `values-v28/type.xml`, color/theme files | Spacing, targets, fonts, weights, semantic light/night palette |
| Autonomous defaults | Three visible slash rows, max 12 filtered candidates, immediate reversible mutation, command-help insertion never auto-sends |

## Checker Sign-Off

- [ ] Dimension 1 Copywriting: PASS
- [ ] Dimension 2 Visuals: PASS
- [ ] Dimension 3 Color: PASS
- [ ] Dimension 4 Typography: PASS
- [ ] Dimension 5 Spacing: PASS
- [ ] Dimension 6 Registry Safety: PASS

**Approval:** pending

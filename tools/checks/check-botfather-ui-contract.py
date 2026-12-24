#!/usr/bin/env python3
"""Source/XML contract gate for the approved Phase 3 BotFather native UI.

This is a static source/resource gate only: it verifies approved navigation
wiring, exact copy/tokens, real XML inflation, both chat orientations,
receipt/secret-editor storage flags, secure-lease/cleanup ordering and the
absence of token logging. It does not certify device/runtime behaviour.

Usage (repo root):
    python tools/checks/check-botfather-ui-contract.py [--verbose]
"""
from __future__ import annotations

import argparse
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
ANDROID = "{http://schemas.android.com/apk/res/android}"
APP = "{http://schemas.android.com/apk/res-auto}"

SHEET_BOTS = "android/app/src/main/res/layout/sheet_bots.xml"
ITEM_BOT = "android/app/src/main/res/layout/item_bot.xml"
ITEM_SLASH = "android/app/src/main/res/layout/item_slash_command.xml"
CHAT_PORTRAIT = "android/app/src/main/res/layout/fragment_chat.xml"
CHAT_LAND = "android/app/src/main/res/layout-land/fragment_chat.xml"
DIALOG_TOKEN = "android/app/src/main/res/layout/dialog_bot_token.xml"
BOT_DELIVERY = "android/app/src/main/res/layout/view_bot_owner_delivery.xml"
PROFILE_LAYOUT = "android/app/src/main/res/layout/fragment_profile.xml"
NAV_MAIN = "android/app/src/main/res/navigation/nav_main.xml"
STRINGS_EN = "android/app/src/main/res/values/strings.xml"
STRINGS_VI = "android/app/src/main/res/values-vi/strings.xml"

JAVA = "android/app/src/main/java/com/nexachat/feature/"
BOT_SHEET_JAVA = JAVA + "bot/ui/BotsBottomSheetFragment.java"
SLASH_ADAPTER_JAVA = JAVA + "bot/adapter/SlashCommandAdapter.java"
CHAT_JAVA = JAVA + "chat/ui/ChatFragment.java"
CHAT_COMPOSER_JAVA = JAVA + "chat/model/ChatComposer.java"
CHAT_MENU_POLICY_JAVA = JAVA + "chat/model/ChatMenuPolicy.java"
OWNER = JAVA + "bot/owner/"
PROFILE_JAVA = JAVA + "profile/ui/ProfileFragment.java"
MY_BOTS_JAVA = OWNER + "ui/MyBotsFragment.java"
BOT_MANAGE_JAVA = OWNER + "ui/BotManageFragment.java"
BOT_CREATE_JAVA = OWNER + "ui/BotCreateBottomSheetFragment.java"
RECEIPT_JAVA = OWNER + "support/BotTokenReceipt.java"
CLIPBOARD_JAVA = OWNER + "support/TokenClipboardGuard.java"
WINDOW_JAVA = OWNER + "support/TokenWindowGuard.java"
SECRET_GUARD_JAVA = OWNER + "support/WebhookSecretEditorGuard.java"

# Exact approved EN/VI copy (03-UI-SPEC.md Copywriting Contract).
COPY: dict[str, tuple[str, str]] = {
    # Conversation bot rows / slash panel.
    "bot_title": ("Bots", "Trợ lý Bot"),
    "bot_close": ("Close", "Đóng"),
    "bot_retry": ("Retry", "Thử lại"),
    "bot_loading": ("Loading bots…", "Đang tải bot…"),
    "bot_catalog_hint": ("Enable a bot, then type / in the chat to choose a command.",
                         "Bật một bot, rồi nhập / trong chat để chọn lệnh."),
    "bot_none_installed": ("No bots enabled in this chat. Enable a bot to use its commands.",
                           "Chưa bật bot trong chat này. Bật một bot để dùng lệnh."),
    "bot_no_matches": ("No matching commands. View bot commands or try another name.",
                       "Không có lệnh phù hợp. Xem lệnh của bot hoặc thử tên khác."),
    "bot_open": ("Open Bots", "Mở Bot"),
    "bot_installed": ("Enabled in this chat", "Đã bật trong chat này"),
    "bot_not_installed": ("Not enabled", "Chưa bật"),
    "bot_enable": ("Enable bot", "Bật bot"),
    "bot_disable": ("Disable bot", "Tắt bot"),
    "bot_enable_named": ("Enable %1$s in this chat", "Bật %1$s trong chat này"),
    "bot_disable_named": ("Disable %1$s in this chat", "Tắt %1$s trong chat này"),
    "bot_commands": ("Commands", "Các lệnh"),
    "bot_commands_named": ("View commands for %1$s", "Xem lệnh của %1$s"),
    "bot_use_command": ("Use command", "Dùng lệnh"),
    "bot_use_named": ("Insert %1$s into the message", "Chèn %1$s vào tin nhắn"),
    "bot_enable_to_use": ("Enable this bot to use its commands.",
                          "Bật bot này để dùng các lệnh."),
    "bot_commands_unavailable": ("Commands are unavailable in this conversation.",
                                 "Không thể dùng lệnh trong cuộc trò chuyện này."),
    "bot_read_only": (
        "Only group admins can enable or disable bots. You can use commands from enabled bots.",
        "Chỉ quản trị viên nhóm được bật hoặc tắt bot. Bạn có thể dùng lệnh của các bot đã bật."),
    "bot_unavailable_e2ee": (
        "Bots cannot process encrypted messages. Commands are unavailable in this encrypted chat.",
        "Bot không thể xử lý tin nhắn mã hóa. Không thể dùng lệnh trong chat mã hóa này."),
    "bot_unavailable_blocked": ("Unblock this contact to enable bots and use commands.",
                                "Bỏ chặn liên hệ này để bật bot và dùng lệnh."),
    "bot_error_offline": ("Could not connect. Check your connection and retry.",
                          "Không thể kết nối. Kiểm tra kết nối rồi thử lại."),
    "bot_error_membership": ("You no longer have access to this conversation.",
                             "Bạn không còn quyền truy cập cuộc trò chuyện này."),
    "bot_error_session": ("Your session changed. Close this sheet and sign in again.",
                          "Phiên đăng nhập đã thay đổi. Đóng bảng này và đăng nhập lại."),
    "bot_error_rate_limit": ("Too many requests. Wait a moment and retry.",
                             "Quá nhiều yêu cầu. Đợi một lát rồi thử lại."),
    "bot_error_generic": ("Could not load or update bots. Try again.",
                          "Không thể tải hoặc cập nhật bot. Hãy thử lại."),
    "bot_insert_failed": ("Could not insert this command. Check the message length and try again.",
                          "Không thể chèn lệnh này. Kiểm tra độ dài tin nhắn rồi thử lại."),
    "bot_suggestion_description": ("Command %1$s. %2$s. Bot %3$s",
                                   "Lệnh %1$s. %2$s. Bot %3$s"),
    "bot_catalog_empty": ("No bots are available right now. Try again later.",
                          "Hiện chưa có bot khả dụng. Hãy thử lại sau."),
    "bot_close_accessibility": ("Close Bots", "Đóng Bot"),
    # Phase 3 discovery/conversation copy.
    "bot_discovery_tab_installed": ("Installed", "Đã bật"),
    "bot_discovery_tab_discover": ("Discover", "Khám phá"),
    "bot_discovery_search_hint": ("Search by username", "Tìm theo tên người dùng"),
    "bot_discovery_load_more": ("Load more", "Tải thêm"),
    "bot_discovery_retry_load_more": ("Retry loading more", "Thử tải thêm"),
    "bot_discovery_searching": ("Searching bots…", "Đang tìm bot…"),
    "bot_discovery_no_matches": ("No matching bots. Try another username prefix.",
                                 "Không có bot phù hợp. Thử phần đầu tên người dùng khác."),
    "bot_discovery_catalog_empty": ("No bots available. Try again later.",
                                    "Chưa có bot khả dụng. Hãy thử lại sau."),
    "bot_discovery_installed_empty": ("No bots enabled. Open Discover to enable a bot.",
                                      "Chưa bật bot nào. Mở Khám phá để bật bot."),
    "bot_discovery_unavailable_e2ee": ("Bots are unavailable in encrypted chats.",
                                       "Bot không khả dụng trong cuộc trò chuyện mã hóa."),
    "bot_discovery_admin_only": ("Only group admins can enable or disable bots.",
                                 "Chỉ quản trị viên nhóm có thể bật hoặc tắt bot."),
    "bot_discovery_session_changed": ("Your session changed. Reopen Bots.",
                                      "Phiên đăng nhập đã đổi. Hãy mở lại Bot."),
    "bot_owner_limit_chat_bots": ("This chat can enable up to 32 bots.",
                                  "Cuộc trò chuyện có thể bật tối đa 32 bot."),
    # Receipt and secret-editor copy.
    "bot_token_active": ("Token active", "Token đang hoạt động"),
    "bot_token_revoked": ("Token revoked", "Đã thu hồi token"),
    "bot_token_title": ("Bot token", "Token của bot"),
    "bot_token_body": (
        "Copy and store this token now. It is shown only once. Anyone with it can control your bot.",
        "Sao chép và lưu token ngay. Token chỉ hiển thị một lần. Người có token có thể điều khiển bot của bạn."),
    "bot_token_copy": ("Copy token", "Sao chép token"),
    "bot_token_close": ("Close token details", "Đóng thông tin token"),
    "bot_token_copied": (
        "Token copied. Paste it into your bot setup now. Clipboard cleanup is attempted after 2 minutes.",
        "Đã sao chép token. Dán vào cấu hình bot ngay. Ứng dụng sẽ thử xóa token khỏi bảng nhớ tạm sau 2 phút."),
    "bot_token_lost": ("This token cannot be shown again. Rotate the token to get a new one.",
                       "Không thể hiển thị lại token này. Đổi token để nhận token mới."),
    "bot_delivery_secret_keep": ("Keep current secret", "Giữ khóa xác thực hiện tại"),
    "bot_delivery_secret_replace": ("Replace secret", "Thay khóa xác thực"),
    "bot_delivery_secret_clear": ("Clear secret", "Xóa khóa xác thực"),
    "bot_delivery_secret_configured": ("Secret configured", "Đã cấu hình khóa xác thực"),
    "bot_delivery_secret_not_configured": ("No secret configured", "Chưa cấu hình khóa xác thực"),
    "bot_delivery_secret_first_helper": ("Enter a secret to set up your first webhook.",
                                         "Nhập khóa xác thực để thiết lập webhook lần đầu."),
    "bot_delivery_secret_clear_confirm": (
        "Clear the webhook secret? Your receiver will no longer receive this authentication secret.",
        "Xóa khóa xác thực webhook? Bộ nhận sẽ không còn nhận khóa xác thực này."),
    "bot_delivery_url_label": ("Webhook URL", "Địa chỉ webhook"),
    "bot_delivery_url_helper": ("Use a publicly reachable HTTPS address.",
                                "Dùng địa chỉ HTTPS có thể truy cập công khai."),
    "bot_delivery_url_error": (
        "This webhook address is not supported. Use a public HTTPS address.",
        "Địa chỉ webhook này không được hỗ trợ. Dùng địa chỉ HTTPS công khai."),
    "bot_delivery_drop_pending": ("Drop pending updates", "Xóa lệnh đang chờ"),
    "bot_delivery_drop_pending_confirm": ("Drop pending updates? These updates cannot be recovered.",
                                          "Xóa lệnh đang chờ? Không thể khôi phục các lệnh này."),
}

PHASE_PREFIXES = ("bot_owner_", "bot_discovery_", "bot_delivery_", "bot_token_")


def read(rel: str) -> str:
    return (ROOT / rel).read_text(encoding="utf-8")


def parse_xml(rel: str) -> ET.Element:
    return ET.parse(ROOT / rel).getroot()


def view_map(rel: str) -> dict[str, ET.Element]:
    result: dict[str, ET.Element] = {}
    for elem in parse_xml(rel).iter():
        raw = elem.get(ANDROID + "id")
        if raw and (raw.startswith("@+id/") or raw.startswith("@id/")):
            result[raw.split("/", 1)[1]] = elem
    return result


def all_ids(rel: str) -> set[str]:
    return set(view_map(rel).keys())


def parse_strings(rel: str) -> dict[str, str]:
    root = parse_xml(rel)
    values: dict[str, str] = {}
    for node in root.findall("string"):
        name = node.get("name")
        if name:
            values[name] = "".join(node.itertext()).strip()
    return values


def binding_fields(source: str, variable: str) -> set[str]:
    return set(re.findall(rf"\b{re.escape(variable)}\.([A-Za-z_][A-Za-z0-9_]*)", source))


def method_body(source: str, signature_start: str) -> str:
    start = source.find(signature_start)
    if start < 0:
        return ""
    brace = source.find("{", start)
    if brace < 0:
        return ""
    depth = 0
    for index in range(brace, len(source)):
        char = source[index]
        if char == "{":
            depth += 1
        elif char == "}":
            depth -= 1
            if depth == 0:
                return source[brace:index + 1]
    return ""


class Checker:
    def __init__(self) -> None:
        self.findings: list[str] = []
        self.passed = 0

    def check(self, condition: bool, message: str) -> None:
        if condition:
            self.passed += 1
        else:
            self.findings.append(message)

    def contains(self, source: str, needle: str, message: str) -> None:
        self.check(needle in source, message)


def check_navigation(c: Checker) -> None:
    nav = read(NAV_MAIN)
    nav_xml = parse_xml(NAV_MAIN)
    for dest in ("myBotsFragment", "botManageFragment", "botCreateBottomSheetFragment"):
        c.contains(nav, f'@+id/{dest}"', f"nav_main missing destination {dest}")
    c.contains(nav, 'android:id="@+id/action_myBots_to_botCreate"',
               "nav_main missing action_myBots_to_botCreate")
    c.contains(nav, 'app:destination="@id/botCreateBottomSheetFragment"',
               "action_myBots_to_botCreate must target botCreateBottomSheetFragment")
    for dest in nav_xml.iter():
        raw_id = dest.get(ANDROID + "id", "")
        if raw_id not in ("@+id/myBotsFragment", "@+id/botCreateBottomSheetFragment",
                          "@+id/botManageFragment"):
            continue
        for arg in dest.iter("argument"):
            name = arg.get(ANDROID + "name", "")
            c.check("token" not in name.lower() and "secret" not in name.lower(),
                    f"nav_main argument must never carry credentials: {name}")
    bot_manage_args = [
        arg.get(ANDROID + "name") for arg in nav_xml.iter("argument")
    ]
    c.check("botId" in bot_manage_args, "botManageFragment argument botId missing")

    profile_layout = view_map(PROFILE_LAYOUT)
    c.check("myBotsRow" in profile_layout and "recoveryEmailRow" in profile_layout,
            "fragment_profile must declare myBotsRow and recoveryEmailRow")
    order = list(profile_layout)
    c.check(order.index("myBotsRow") < order.index("recoveryEmailRow"),
            "myBotsRow must appear before recoveryEmailRow")
    c.check(profile_layout["myBotsRow"].tag.endswith("SettingsRowView"),
            "myBotsRow must be a SettingsRowView")

    profile = read(PROFILE_JAVA)
    c.contains(profile, "R.id.myBotsFragment", "ProfileFragment must navigate to myBotsFragment")
    c.contains(profile, "R.string.bot_owner_title", "ProfileFragment myBotsRow must use bot_owner_title")

    my_bots = read(MY_BOTS_JAVA)
    c.contains(my_bots, "R.id.action_myBots_to_botCreate",
               "MyBotsFragment must navigate via action_myBots_to_botCreate")
    c.contains(my_bots, "BotManageFragment.ARG_BOT_ID",
               "MyBotsFragment must pass only BotManageFragment.ARG_BOT_ID")
    c.contains(my_bots, "R.id.botManageFragment", "MyBotsFragment must open botManageFragment")

    bot_manage = read(BOT_MANAGE_JAVA)
    c.contains(bot_manage, 'ARG_BOT_ID = "botId"', "BotManageFragment ARG_BOT_ID must be botId")

    sheet = read(BOT_SHEET_JAVA)
    c.contains(sheet, 'TAG = "conversation_bots"', "Bots sheet child tag must be conversation_bots")
    c.contains(sheet, 'RESULT = "bot_command_selection"', "Bots sheet result key mismatch")
    c.contains(sheet, 'CONVERSATION = "conversationId"', "result key CONVERSATION mismatch")
    c.contains(sheet, 'SESSION = "sessionEpoch"', "result key SESSION mismatch")
    c.contains(sheet, 'USERNAME = "username"', "result key USERNAME mismatch")
    c.contains(sheet, 'COMMAND = "command"', "result key COMMAND mismatch")

    chat = read(CHAT_JAVA)
    c.contains(read(CHAT_MENU_POLICY_JAVA), "Action.BOTS",
               "ChatMenuPolicy must keep More Bots menu action")
    c.contains(chat, "case BOTS -> showBots();", "ChatFragment must keep More Bots menu action")
    c.contains(chat, "showBots()", "ChatFragment must open Bots sheet through showBots()")
    c.contains(chat, "BotsBottomSheetFragment.TAG", "ChatFragment must use conversation_bots tag")
    c.contains(chat, "setFragmentResultListener(", "ChatFragment must listen for sheet result")
    c.contains(chat, "BotsBottomSheetFragment.CONVERSATION",
               "ChatFragment must validate result conversation key")
    c.contains(chat, "BotsBottomSheetFragment.SESSION", "ChatFragment must validate result session key")
    c.contains(chat, "BotsBottomSheetFragment.USERNAME", "ChatFragment must validate result username key")
    c.contains(chat, "BotsBottomSheetFragment.COMMAND", "ChatFragment must validate result command key")


def check_real_xml_wiring(c: Checker) -> None:
    for rel in (SHEET_BOTS, ITEM_BOT, ITEM_SLASH, CHAT_PORTRAIT, CHAT_LAND):
        c.check((ROOT / rel).is_file(), f"missing layout {rel}")

    sheet_ids = all_ids(SHEET_BOTS)
    item_bot_ids = all_ids(ITEM_BOT)
    item_slash_ids = all_ids(ITEM_SLASH)

    sheet = read(BOT_SHEET_JAVA)
    c.contains(sheet, "SheetBotsBinding.inflate", "Bots sheet must inflate declared sheet_bots.xml")
    c.contains(sheet, "ItemBotBinding.inflate", "Bot rows must inflate declared item_bot.xml")
    refs = binding_fields(sheet, "binding")
    checked = 0
    for ref in sorted(refs):
        if ref.startswith("bots"):
            checked += 1
            c.check(ref in sheet_ids, f"sheet binding.{ref} has no matching id in sheet_bots.xml")
    c.check(checked >= 10, "Bots sheet does not wire its declared XML views")
    item_refs = {ref for ref in binding_fields(sheet, "item") if ref.startswith("botItem")}
    for ref in sorted(item_refs):
        c.check(ref in item_bot_ids, f"item_bot binding.{ref} has no matching id in item_bot.xml")
    c.check(len(item_refs) >= 8, "item_bot.xml is not wired by the bot row holder")

    adapter = read(SLASH_ADAPTER_JAVA)
    c.contains(adapter, "ItemSlashCommandBinding.inflate",
               "SlashCommandAdapter must inflate declared item_slash_command.xml")
    adapter_refs = {ref for ref in binding_fields(adapter, "binding") if ref.startswith("botSlashRow")}
    for ref in sorted(adapter_refs):
        c.check(ref in item_slash_ids,
                f"slash adapter binding.{ref} has no matching id in item_slash_command.xml")
    c.check(len(adapter_refs) >= 2, "item_slash_command.xml is not wired by SlashCommandAdapter")

    for required in ("botsSheetTitle", "botsSheetClose", "botsTabs", "botsSearchLayout",
                     "botsSearchInput", "botsScopeStatus", "botsStatus", "botsProgress",
                     "botsRetry", "botsList", "botsEmpty", "botsLoadMore"):
        c.check(required in sheet_ids, f"sheet_bots.xml missing id {required}")

    # Tabs and search wiring.
    sheet_root = parse_xml(SHEET_BOTS)
    tab_texts = [
        tab.get(ANDROID + "text") for tab in sheet_root.iter()
        if tab.tag.endswith("TabItem")
    ]
    c.check("@string/bot_discovery_tab_installed" in tab_texts
            and "@string/bot_discovery_tab_discover" in tab_texts,
            "sheet_bots tabs must use installed/discover localized copy")
    views = view_map(SHEET_BOTS)
    c.check(views["botsSearchInput"].get(ANDROID + "imeOptions", "").find("actionSearch") >= 0,
            "botsSearchInput must use explicit IME search action")
    c.check(views["botsSearchInput"].get(ANDROID + "importantForAutofill") == "no",
            "botsSearchInput must disable autofill")
    c.check(views["botsSearchLayout"].get(ANDROID + "hint") == "@string/bot_discovery_search_hint",
            "botsSearchLayout hint must be bot_discovery_search_hint")
    c.check(views["botsSheetClose"].get(ANDROID + "minHeight") == "@dimen/min_touch_target",
            "botsSheetClose must keep a 48dp target")
    c.check(views["botsRetry"].get(ANDROID + "minHeight") == "@dimen/min_touch_target",
            "botsRetry must keep a 48dp target")
    c.check(views["botsLoadMore"].get(ANDROID + "minHeight") == "@dimen/min_touch_target",
            "botsLoadMore must keep a 48dp target")
    c.check(views["botsTabs"].get(ANDROID + "minHeight") == "@dimen/min_touch_target",
            "botsTabs must keep a 48dp target")
    c.check(views["botsList"].get(ANDROID + "layout_height") == "0dp"
            and views["botsList"].get(ANDROID + "layout_weight") == "1",
            "botsList must be the bounded scrolling region of the sheet")
    c.check(views["botsScopeStatus"].get(ANDROID + "accessibilityLiveRegion") == "polite",
            "botsScopeStatus must be a polite live region")
    c.check(views["botsStatus"].get(ANDROID + "accessibilityLiveRegion") == "polite",
            "botsStatus must be a polite live region")

    # Row layout tokens.
    bot_root = view_map(ITEM_BOT)["botItemRoot"]
    c.check(bot_root.get(ANDROID + "minHeight") == "@dimen/list_item_min_height",
            "item_bot row must keep the 64dp minimum height")
    c.check(bot_root.get(ANDROID + "paddingStart") == "@dimen/space_md"
            and bot_root.get(ANDROID + "paddingEnd") == "@dimen/space_md",
            "item_bot row must keep 16dp horizontal padding")
    c.check(bot_root.get(ANDROID + "paddingTop") == "@dimen/space_sm"
            and bot_root.get(ANDROID + "paddingBottom") == "@dimen/space_sm",
            "item_bot row must keep 8dp vertical padding")
    bot_views = view_map(ITEM_BOT)
    c.check(bot_views["botItemName"].get(ANDROID + "textAppearance")
            == "@style/TextAppearance.NexaChat.TitleMedium",
            "item_bot name must use TitleMedium (16sp)")
    c.check(bot_views["botItemDescription"].get(ANDROID + "textAppearance")
            == "@style/TextAppearance.NexaChat.BodyLarge",
            "item_bot description must use BodyLarge (16sp)")
    for button in ("botItemToggle", "botItemCommands"):
        c.check(bot_views[button].get(ANDROID + "minHeight") == "@dimen/min_touch_target",
                f"{button} must keep a 48dp target")

    # Slash row tokens.
    slash_root = view_map(ITEM_SLASH)["botSlashRowRoot"]
    c.check(slash_root.get(ANDROID + "clickable") == "true"
            and slash_root.get(ANDROID + "focusable") == "true",
            "slash row must be a focusable/clickable target")
    c.check(slash_root.get(ANDROID + "minHeight") == "@dimen/list_item_min_height",
            "slash row must keep the 64dp minimum height")
    c.check(slash_root.get(ANDROID + "paddingStart") == "@dimen/space_md"
            and slash_root.get(ANDROID + "paddingEnd") == "@dimen/space_md",
            "slash row must keep 16dp horizontal padding")
    c.check(slash_root.get(ANDROID + "paddingTop") == "@dimen/space_sm"
            and slash_root.get(ANDROID + "paddingBottom") == "@dimen/space_sm",
            "slash row must keep 8dp vertical padding")
    slash_views = view_map(ITEM_SLASH)
    c.check(slash_views["botSlashRowToken"].get(ANDROID + "textColor") == "?attr/colorPrimary",
            "qualified slash command token must use the accent color")
    c.check(slash_views["botSlashRowToken"].get(ANDROID + "textAppearance")
            == "@style/TextAppearance.NexaChat.TitleMedium",
            "slash command token must use TitleMedium")
    for child in ("botSlashRowToken", "botSlashRowDescription"):
        c.check(slash_views[child].get(ANDROID + "importantForAccessibility") == "no",
                f"{child} must be decorative because the row announces semantics")

    # No literal copy in the new layouts.
    for rel in (SHEET_BOTS, ITEM_BOT, ITEM_SLASH):
        for attr in ("text", "hint", "contentDescription"):
            for elem in parse_xml(rel).iter():
                value = elem.get(ANDROID + attr)
                if value is not None:
                    c.check(value.startswith("@string/"),
                            f"{rel}: android:{attr}=\"{value}\" must use @string/")


def check_chat_layouts_and_wiring(c: Checker) -> None:
    for rel in (CHAT_PORTRAIT, CHAT_LAND):
        views = view_map(rel)
        for required in ("botSlashPanel", "botSlashList", "botSlashEmpty", "openBotsButton"):
            c.check(required in views, f"{rel} missing {required}")
        panel = views["botSlashPanel"]
        c.check(panel.get(ANDROID + "background") == "?attr/colorSurfaceContainer",
                f"{rel} botSlashPanel must use surface container")
        current = "botSlashPanel"
        seen: set[str] = set()
        reached = False
        for _ in range(12):
            if current == "composerBar":
                reached = True
                break
            if current in seen or current not in views:
                break
            seen.add(current)
            next_id = views[current].get(APP + "layout_constraintBottom_toTopOf", "")
            if not next_id.startswith("@id/"):
                break
            current = next_id[4:]
        c.check(reached, f"{rel} botSlashPanel must be constrained above composerBar")
        c.check(panel.get(APP + "layout_constraintBottom_toTopOf") == "@id/pendingAttachments",
                f"{rel} botSlashPanel must keep its anchor above pendingAttachments")
        c.check(views["mentionPicker"].get(APP + "layout_constraintBottom_toTopOf") == "@id/pendingAttachments",
                f"{rel} mentionPicker must keep its existing anchor above pendingAttachments")
        c.check(views["messageList"].get(APP + "layout_constraintBottom_toTopOf") == "@id/mentionPicker",
                f"{rel} messageList must stop above mentionPicker/bot panel")
        c.check(views["botSlashList"].get(ANDROID + "layout_height") == "192dp",
                f"{rel} botSlashList default three-row height must be 192dp")
        c.check(views["botSlashList"].get(ANDROID + "clipToPadding") == "false"
                and views["botSlashList"].get(ANDROID + "scrollbars") == "vertical",
                f"{rel} botSlashList must scroll within the viewport")
        c.check(views["openBotsButton"].get(ANDROID + "minHeight") == "@dimen/min_touch_target",
                f"{rel} openBotsButton must keep a 48dp target")
        c.check(views["botSlashEmpty"].get(ANDROID + "paddingHorizontal") == "@dimen/space_md"
                and views["botSlashEmpty"].get(ANDROID + "paddingVertical") == "@dimen/space_sm",
                f"{rel} botSlashEmpty must keep 16dp/8dp padding")
        c.check(views["openBotsButton"].get(ANDROID + "text") == "@string/bot_open",
                f"{rel} openBotsButton must use bot_open copy")

    chat = read(CHAT_JAVA)
    c.contains(chat, "BOT_SLASH_MAX_ROWS = 3", "ChatFragment slash panel must cap at three rows")
    c.contains(chat, "getWindowVisibleDisplayFrame", "ChatFragment slash panel must respect viewport/IME")
    c.contains(chat, "R.dimen.list_item_min_height", "ChatFragment slash panel must use 64dp rows")
    for ref in ("botSlashPanel", "botSlashList", "botSlashEmpty", "openBotsButton"):
        c.check(f"binding.{ref}" in chat, f"ChatFragment must wire binding.{ref}")

    c.contains(chat, "botsViewModel.onHostResume()", "ChatFragment must refetch on host resume")
    c.contains(chat, "botsViewModel.onHostPause()", "ChatFragment must pause resume dedupe")
    c.contains(chat, "notifyOwnerMetadataChanged(", "ChatFragment must wire owner metadata invalidation")
    c.contains(chat, "getMetadataRevision()", "ChatFragment must track owner metadata revision")
    c.check("submitDiscoveryQuery" not in chat and "scheduleDiscoveryQuery" not in chat,
            "ChatFragment must not issue discovery network per slash keystroke")
    insert_body = method_body(chat, "private void insertBotCommand(")
    c.check(bool(insert_body), "ChatFragment insertBotCommand method not found")
    c.check("selectCommand(" in insert_body and "insertSelected(" in insert_body,
            "ChatFragment insertion must revalidate latest metadata through the view model")
    c.check("viewModel.send(" not in insert_body and "sendButton.performClick" not in insert_body,
            "Command insertion must never auto-send")
    c.check("setInstalled(" not in insert_body,
            "Command insertion must never auto-enable a bot")
    composer_insert_body = method_body(read(CHAT_COMPOSER_JAVA), "boolean insertSlashCommand(")
    c.check(bool(composer_insert_body), "ChatComposer insertSlashCommand method not found")
    c.check("composerMentionDraft.afterEdit(" in composer_insert_body
            and "binding.composerBar.messageInput.setText(insertion.getText())" in composer_insert_body,
            "Command insertion must preserve mention/argument draft through the insertion range")
    result_body = method_body(chat, "getChildFragmentManager().setFragmentResultListener(")
    c.check("BotsBottomSheetFragment.CONVERSATION" in result_body
            and "BotsBottomSheetFragment.SESSION" in result_body
            and "BotsBottomSheetFragment.USERNAME" in result_body
            and "BotsBottomSheetFragment.COMMAND" in result_body,
            "ChatFragment result listener must validate current conversation/session result keys")

    sheet = read(BOT_SHEET_JAVA)
    for needle in ("scheduleDiscoveryQuery", "submitDiscoveryQuery", "loadMoreDiscovery",
                   "retryDiscovery", "retryDiscoveryLoadMore", "selectCommand(",
                   "isInstalled()", "ConversationBotsDto.MAX_INSTALLED",
                   "bot_discovery_installed_empty", "bot_discovery_no_matches",
                   "bot_discovery_catalog_empty", "bot_discovery_searching",
                   "bot_discovery_load_more", "bot_discovery_retry_load_more",
                   "bot_discovery_unavailable_e2ee", "bot_discovery_admin_only",
                   "bot_discovery_session_changed", "bot_enable_to_use",
                   "bot_commands_unavailable", "bot_use_command"):
        c.contains(sheet, needle, f"Bots sheet missing required wiring/copy: {needle}")
    c.check("bot_discovery_search_hint" not in sheet,
            "Search hint belongs to sheet_bots.xml, not Java")
    select_body = method_body(sheet, "private void select(")
    c.check(bool(select_body), "Bots sheet select method not found")
    c.check("viewModel.selectCommand(" in select_body,
            "Bots sheet selection must revalidate latest identity/install/commands")
    c.check("setInstalled(" not in select_body,
            "Bots sheet selection must never enable a bot")
    c.check("RESULT, result" in select_body and "CONVERSATION" in select_body
            and "SESSION" in select_body and "USERNAME" in select_body
            and "COMMAND" in select_body,
            "Bots sheet selection must emit the approved result keys")
    toggle_body = method_body(sheet, "private void toggle(")
    c.check("newest" in toggle_body or "findBot(" in toggle_body,
            "Bots sheet toggle must recheck latest install state")

    adapter = read(SLASH_ADAPTER_JAVA)
    c.contains(adapter, "SlashCommandRules.MAX_SUGGESTIONS",
               "Slash adapter must cap candidates to the shared maximum")
    c.contains(adapter, "R.string.bot_suggestion_description",
               "Slash adapter must announce qualified command semantics")
    c.contains(adapter, "KEYCODE_ENTER", "Slash adapter must support Enter selection")
    c.contains(adapter, "KEYCODE_DPAD_CENTER", "Slash adapter must support DPAD center selection")
    c.contains(adapter, "focusFirst()", "Slash adapter must support keyboard focus-first")


def check_copy(c: Checker) -> None:
    en = parse_strings(STRINGS_EN)
    vi = parse_strings(STRINGS_VI)
    for key, (expected_en, expected_vi) in COPY.items():
        c.check(en.get(key) == expected_en,
                f"EN copy mismatch for {key}: {en.get(key)!r}")
        c.check(vi.get(key) == expected_vi, f"VI copy mismatch for {key}: {vi.get(key)!r}")
    for key in sorted(en):
        if key.startswith(PHASE_PREFIXES):
            c.check(key in vi, f"missing VI translation for {key}")
    for key in sorted(vi):
        if key.startswith(PHASE_PREFIXES):
            c.check(key in en, f"VI key missing EN source: {key}")
    # Placeholder parity for all phase-owned copy.
    placeholder = re.compile(r"%(?:\d+\$)?[sd]")
    for key in sorted(en):
        if key.startswith(PHASE_PREFIXES) and key in vi:
            c.check(sorted(placeholder.findall(en[key])) == sorted(placeholder.findall(vi[key])),
                    f"placeholder mismatch EN/VI for {key}")


def check_receipt(c: Checker) -> None:
    receipt = read(RECEIPT_JAVA)
    c.contains(receipt, "event.take(currentScope)", "Receipt must consume scoped FreshTokenEvent once")
    c.contains(receipt, "if (!foreground || !sessionActive)", "Receipt must require foreground/active session")
    acquire = receipt.find("windowGuard.acquire(host.secureWindow())")
    bind = receipt.find("host.setToken(new String(token))")
    c.check(0 <= acquire < bind,
            "Receipt must acquire the owned secure lease before binding the token")
    cleanup = method_body(receipt, "private void cleanupLocked(")
    c.check("host.setToken(null)" in cleanup, "Receipt cleanup must scrub the token view")
    c.check("currentLease.release()" in cleanup, "Receipt cleanup must release the owned lease")
    c.check("boundScope = null" in cleanup, "Receipt cleanup must drop the bound scope")
    c.check("onSaveInstanceState" not in receipt, "Receipt must not persist saved state")
    c.check("SavedStateHandle" not in receipt, "Receipt must not use SavedStateHandle")
    c.check("SharedPreferences" not in receipt, "Receipt must not store tokens in preferences")
    c.check(not re.search(r"\bLog\.[a-z]\(", receipt), "Receipt must never log")
    c.check(not re.search(r"put(?:String|Extra|Serializable)\([^)]*token", receipt, re.I),
            "Receipt must never put token into args/extras")

    clip = read(CLIPBOARD_JAVA)
    c.check("EXPIRY_MS = 120_000L" in clip, "Clipboard deadline must be 120 seconds")
    c.check("EXTRA_IS_SENSITIVE" in clip and "ClipDescription.EXTRA_IS_SENSITIVE" in clip,
            "Clipboard copy must set the sensitive hint")
    c.check("fingerprint(" in clip and "nonce" in clip,
            "Clipboard cleanup must verify owned nonce/fingerprint")
    c.check("setPrimaryClip(ClipData.newPlainText(\"\", \"\"))" in clip
            or "clear()" in clip, "Clipboard guard must clear only owned clips")

    dialog = view_map(DIALOG_TOKEN)
    token = dialog["botTokenText"]
    c.check(token.get(ANDROID + "saveEnabled") == "false", "Token view must disable saved state")
    c.check(token.get(ANDROID + "freezesText") == "false", "Token view must not freeze text")
    c.check(token.get(ANDROID + "importantForAutofill") == "no",
            "Token view must disable autofill")
    c.check(token.get(ANDROID + "textIsSelectable") == "true",
            "Token view must remain user-selectable")
    c.check(token.get(ANDROID + "ellipsize") in (None, "none"),
            "Token view must never ellipsize the credential")
    c.check(token.get(ANDROID + "singleLine") in (None, "false"),
            "Token view must wrap")
    c.check(dialog["botTokenContainer"].get(ANDROID + "importantForAutofill")
            == "noExcludeDescendants",
            "Token container must disable descendant autofill")
    for button in ("botTokenCopyButton", "botTokenCloseButton"):
        c.check(dialog[button].get(ANDROID + "minHeight") == "@dimen/min_touch_target",
                f"{button} must keep a 48dp target")

    # Receipt lifecycle wiring in both owner surfaces.
    for rel in (BOT_CREATE_JAVA, BOT_MANAGE_JAVA):
        source = read(rel)
        c.contains(source, "BotTokenReceipt.create(", f"{rel} must create the token receipt")
        c.contains(source, "onBackground()", f"{rel} must scrub receipt on background")
        c.contains(source, "onDestroy()", f"{rel} must scrub receipt on destroy")
        c.contains(source, "onSessionChanged()", f"{rel} must scrub receipt on session change")


def check_secret_editor(c: Checker) -> None:
    guard = read(SECRET_GUARD_JAVA)
    required = [
        "editor.setSaveEnabled(false)",
        "editor.setFreezesText(false)",
        "editor.setSaveFromParentEnabled(false)",
        "editor.setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS)",
        "editor.setAutofillHints(new String[0])",
        "TYPE_TEXT_VARIATION_PASSWORD",
        "TYPE_TEXT_FLAG_NO_SUGGESTIONS",
        "IME_FLAG_NO_PERSONALIZED_LEARNING",
        "container.setSaveFromParentEnabled(false)",
        "container.setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS)",
        "editor.clearText()",
        "editor.clearFocus()",
    ]
    for needle in required:
        c.contains(guard, needle, f"WebhookSecretEditorGuard missing flag/cleanup: {needle}")
    acquire = guard.find("windowGuard.acquire(window)")
    first_bind = guard.find("editor.setSaveEnabled(false)")
    clear = guard.find("editor.clearText()", acquire)
    c.check(0 <= acquire < first_bind and 0 <= acquire < clear,
            "Secret editor must hold an owned secure lease before configuring/clearing the field")
    cleanup = method_body(guard, "private void cleanupLocked(")
    c.check("currentLease.release()" in cleanup and "finally" in cleanup,
            "Secret cleanup must release the owned lease in finally")
    for reason in ("TAB_EXIT", "BACKGROUND", "DESTROY", "SESSION", "SUCCESS", "FAILURE"):
        c.contains(guard, reason, f"Secret editor CloseReason missing {reason}")
    c.contains(guard, "cleanupLocked(CloseReason.SUCCESS", "Secret success must run exit cleanup")
    c.contains(guard, "cleanupLocked(CloseReason.FAILURE", "Secret failure must run exit cleanup")
    c.check("setText(" not in guard, "Secret editor must never refill stored secret text")
    c.check(not re.search(r"\bLog\.[a-z]\(", guard), "Secret editor must never log")
    c.check("SharedPreferences" not in guard, "Secret editor must not persist secrets")
    c.check("SavedStateHandle" not in guard, "Secret editor must not store secrets in SavedStateHandle")

    layout = view_map(BOT_DELIVERY)
    container = layout["botDeliverySecretLayout"]
    c.check(container.get(ANDROID + "importantForAutofill") == "noExcludeDescendants",
            "Secret container must disable descendant autofill")
    c.check(container.get(ANDROID + "saveEnabled") == "false",
            "Secret container must disable saved state")
    field = layout["botDeliverySecretInput"]
    c.check(field.get(ANDROID + "autofillHints") == "", "Secret field must have empty autofill hints")
    c.check(field.get(ANDROID + "freezesText") == "false", "Secret field must not freeze text")
    c.check("flagNoPersonalizedLearning" in field.get(ANDROID + "imeOptions", ""),
            "Secret field must disable personalized learning")
    c.check(field.get(ANDROID + "importantForAutofill") == "noExcludeDescendants",
            "Secret field must disable autofill")
    input_type = field.get(ANDROID + "inputType", "")
    c.check("textPassword" in input_type and "textNoSuggestions" in input_type,
            "Secret field must be password-like without suggestions")
    c.check(field.get(ANDROID + "saveEnabled") == "false",
            "Secret field must disable saved state")

    manage = read(BOT_MANAGE_JAVA)
    for needle in ("secretEditor.onSaveSucceeded(", "secretEditor.onSaveFailed(",
                   "secretEditor.close(", "CloseReason.BACKGROUND", "CloseReason.DESTROY",
                   "CloseReason.SESSION", "CloseReason.TAB_EXIT"):
        c.contains(manage, needle, f"BotManageFragment missing secret cleanup wiring: {needle}")


def check_no_token_logs(c: Checker) -> None:
    phase_files = [
        BOT_SHEET_JAVA, SLASH_ADAPTER_JAVA, CHAT_JAVA, PROFILE_JAVA, MY_BOTS_JAVA,
        BOT_MANAGE_JAVA, BOT_CREATE_JAVA, RECEIPT_JAVA, CLIPBOARD_JAVA, WINDOW_JAVA,
        SECRET_GUARD_JAVA, OWNER + "adapter/BotOwnerListAdapter.java", OWNER + "viewmodel/MyBotsViewModel.java",
        OWNER + "support/TokenWindowGuard.java", OWNER + "model/FreshTokenEvent.java",
    ]
    for rel in phase_files:
        source = read(rel)
        c.check(not re.search(r"\bLog\.[a-z]\(", source), f"{rel} must not log")
        c.check("System.out" not in source, f"{rel} must not print to stdout")
        c.check("printStackTrace" not in source, f"{rel} must not print stack traces")
        c.check(not re.search(r"put(?:String|Extra|Serializable)\([^)]*(?:token|secret)",
                              source, re.I | re.S),
                f"{rel} must not place credentials in args/extras")
        c.check("SavedStateHandle" not in source, f"{rel} must not use SavedStateHandle")
        c.check(not re.search(r"SharedPreferences[^;]*(?:token|secret)", source, re.I),
                f"{rel} must not persist credentials in preferences")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--verbose", action="store_true")
    args = parser.parse_args()

    checker = Checker()
    check_navigation(checker)
    check_real_xml_wiring(checker)
    check_chat_layouts_and_wiring(checker)
    check_copy(checker)
    check_receipt(checker)
    check_secret_editor(checker)
    check_no_token_logs(checker)

    if checker.findings:
        print(f"FAIL: {len(checker.findings)} issue(s) "
              f"({checker.passed} checks passed)")
        for finding in checker.findings:
            print(f"  - {finding}")
        return 1
    print(f"PASS: BotFather UI contract ({checker.passed} checks)")
    return 0


if __name__ == "__main__":
    sys.exit(main())

"""Headless Social navigation, inbox and account checks, with isolated local API responses."""
import argparse
from pathlib import Path
from urllib.parse import urlsplit

from playwright.sync_api import expect, sync_playwright
from chat_continuity import DIRECT, GROUP, STAMP, prepare_chat


def exercise(browser, width, theme, scale, output):
    context = browser.new_context(viewport={"width": width, "height": 740}, color_scheme=theme,
                                  reduced_motion="reduce")
    if theme == "dark":
        context.add_init_script("localStorage.setItem('social.theme.v2', 'dark')")
    page = context.new_page()
    direct = dict(DIRECT, streakCount=2, lastMessage={"createdAt": STAMP, "contentSnippet": "Mình gặp nhau nhé", "type": "TEXT"})
    group = dict(GROUP, title="Nhóm cuối tuần", unreadCount=3, lastMessage={
        "createdAt": STAMP, "contentSnippet": "Hẹn thứ bảy", "type": "TEXT"})
    actions, blocks, reports, unsafe = [], [], [], []
    peer = DIRECT['members'][0]['userId']

    def safety(route):
        req = route.request
        path = urlsplit(req.url).path
        if path == f"/api/social/v1/chat/users/{peer}/block":
            if req.method == "GET":
                route.fulfill(json={"blocked": bool(blocks and blocks[-1] == "POST")})
            else:
                blocks.append(req.method)
                route.fulfill(status=204)
        elif path == "/api/social/v1/reports" and req.method == "POST":
            reports.append(req.post_data_json)
            route.fulfill(status=201, json={})
        else:
            unsafe.append(path)
            route.abort()

    def inspect(request):
        url = urlsplit(request.url)
        if request.headers.get("authorization") and not (
                url.scheme == "https" and url.netloc == "chat.test"
                and url.path.startswith(("/api/social/v1/", "/api/v1/files/"))):
            unsafe.append("authorization outside API")

    page.on("request", inspect)
    page.route("**/chat/users/**", safety)
    page.route("**/api/social/v1/reports", safety)

    def inbox(route):
        req = route.request
        path = urlsplit(req.url).path
        if path.endswith("/conversations"):
            route.fulfill(json=[direct, group])
            return
        action = path.rsplit("/", 1)[-1]
        if action in {"mute", "archive", "pin"} and req.method in {"PUT", "DELETE"}:
            actions.append((action, req.method))
            direct[{"mute": "muted", "archive": "archived", "pin": "pinned"}[action]] = req.method == "PUT"
            route.fulfill(status=204)
        else:
            route.fallback()

    page.route("**/chat/conversations*", inbox)
    page.route("**/chat/conversations/*/*", inbox)
    errors, *_ = prepare_chat(context, page)
    expect(page.locator("html")).to_have_attribute("data-theme", theme)
    mobile = width <= 860
    if mobile:
        page.locator("#chat-back-btn").click()
    page.evaluate("scale=>document.documentElement.style.fontSize=scale+'%'", scale)
    page.evaluate("()=>document.fonts.ready")
    page.mouse.move(1, 1)
    rows = page.locator(".chat-inbox-row")
    expect(rows).to_have_count(2)
    label = f"{width}-{scale}"
    if output:
        page.screenshot(path=output / f"inbox-web-{label}.png")
    assert rows.first.locator(".avatar-sm").evaluate("el=>el.offsetWidth===48 && el.offsetHeight===48")
    assert page.locator(".header-nav-tab:visible").count() == (5 if mobile else 3)
    assert page.evaluate("document.documentElement.scrollWidth <= document.documentElement.clientWidth")
    nav = page.locator(".header-nav-tabs").bounding_box()
    if mobile:
        assert page.locator(".chat-inbox-list").evaluate(
            "el=>el.getBoundingClientRect().bottom") <= nav["y"] + 1
    search = page.locator("#chat-search-input")
    for text in ["nhom cuoi", "hen thu bay"]:
        search.fill(text)
        expect(rows).to_have_count(1)
        expect(rows).to_contain_text(["Nhóm cuối tuần"])
    search.clear()
    row = page.locator(f'[data-conversation-id="{DIRECT["id"]}"].chat-inbox-row')
    menu = page.locator("#chat-inbox-actions")
    expect(row.locator(".chat-streak-pill")).to_have_attribute("aria-label", "Chuỗi trò chuyện 2 ngày")
    if mobile:
        row.dispatch_event("pointerdown", {"pointerType": "touch", "isPrimary": True})
    else:
        row.click(button="right")
    expect(menu).to_be_visible()
    expect(menu.get_by_text("Chặn", exact=True)).to_be_enabled()
    if output:
        page.screenshot(path=output / f"inbox-menu-web-{label}.png")
    page.once("dialog", lambda dialog: dialog.dismiss())
    menu.get_by_text("Chặn", exact=True).click()
    assert not blocks
    for action_label in ["Chặn", "Bỏ chặn"]:
        page.once("dialog", lambda dialog: dialog.accept())
        menu.get_by_text(action_label, exact=True).click()
        expect(menu).to_be_hidden()
        row.click(button="right")
    assert blocks == ["POST", "DELETE"]
    menu.get_by_text("Ghim", exact=True).click()
    expect(menu).to_be_hidden()
    row.press("Shift+F10")
    menu.get_by_text("Bỏ ghim", exact=True).click()
    row.click(button="right")
    menu.get_by_text("Tắt tiếng", exact=True).click()
    expect(menu).to_be_hidden()
    row.click(button="right")
    menu.get_by_text("Lưu trữ", exact=True).click()
    expect(row).to_have_count(0)
    assert actions == [("pin", "PUT"), ("pin", "DELETE"), ("mute", "PUT"), ("archive", "PUT")]
    rows.first.click(button="right")
    expect(menu.get_by_text("Chặn", exact=True)).to_have_count(0)
    menu.get_by_text("Báo cáo", exact=True).click()
    page.locator("#report-submit").click()
    expect(page.locator("#report-dialog")).to_be_hidden()
    assert reports == [{"targetType": "CONVERSATION", "targetId": GROUP["id"], "reason": "SPAM"}]
    rows.first.click(button="right")
    page.once("dialog", lambda dialog: dialog.dismiss())
    menu.get_by_text("Xóa khỏi danh sách", exact=True).click()
    expect(menu).to_be_visible()
    page.once("dialog", lambda dialog: dialog.accept())
    menu.get_by_text("Xóa khỏi danh sách", exact=True).click()
    expect(menu).to_be_hidden()
    expect(rows).to_have_count(0)
    assert not unsafe, unsafe
    if mobile:
        page.locator("#nav-tab-friends").click()
        expect(page.locator("#chat-friends-dialog")).to_be_visible()
        page.keyboard.press("Escape")
        page.locator("#nav-tab-profile").click()
        expect(page.locator("#account-profile-form")).to_be_visible()
        if output:
            page.screenshot(path=output / f"profile-web-{label}.png")
        page.keyboard.press("Escape")
        expect(page.locator("#nav-tab-profile")).to_be_focused()
    context.close()
    assert not errors, errors
    print("PASS", label, theme, flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path)
    parser.add_argument("--channel", default="chrome")
    args = parser.parse_args()
    if args.output:
        args.output.mkdir(exist_ok=True, parents=True)
    with sync_playwright() as pw:
        chrome = pw.chromium.launch(channel=args.channel)
        try:
            for case in [(320, "light", 100), (390, "dark", 100), (320, "light", 150), (1280, "light", 100)]:
                exercise(chrome, *case, args.output)
        finally:
            chrome.close()

"""Exercise Social privacy controls with synthetic requests only."""
import argparse
from pathlib import Path
from urllib.parse import urlsplit

from playwright.sync_api import expect, sync_playwright

from chat_continuity import DIRECT, prepare_chat


def exercise(browser, width, lang, theme, output):
    ctx = browser.new_context(viewport={"width": width, "height": 680}, color_scheme=theme,
                              service_workers="block")
    ctx.add_init_script(f"""localStorage.setItem('social.language','{lang}');
        localStorage.setItem('nexachat-lang','{lang}');
        localStorage.setItem('social.theme.v2','{theme}');""")
    page = ctx.new_page()
    settings = dict(showPresence=True, showSeen=True, socialNotifications=False,
                    streakReminders=False, emailNotifications=False, quietHoursEnabled=False,
                    quietHoursStartMinute=1380, quietHoursEndMinute=420, quietHoursTimezone="UTC",
                    pushMutedUntil=None, aiSummaryConsent=False)
    calls, verbs = [], []
    fail = ["GET", "PATCH"]
    opt_out = {"value": False}

    def prefs(route):
        req = route.request
        calls.append((req.method, req.post_data_json if req.post_data else None))
        if fail and req.method == fail[0]:
            fail.pop(0)
            route.fulfill(status=503, json={"error": {"message": "internal"}})
            return
        if req.method == "PATCH":
            settings.update(req.post_data_json)
        route.fulfill(json=settings)

    def chat(route):
        verbs.append(route.request.method)
        if route.request.method == "PUT":
            opt_out["value"] = True
        elif route.request.method == "DELETE":
            opt_out["value"] = False
        route.fulfill(json={"conversationId": DIRECT["id"], "aiOptOut": opt_out["value"]})

    page.route("**/account/settings", prefs)
    page.route("**/conversations/" + DIRECT["id"] + "/ai-opt-out", chat)
    errors, *_ = prepare_chat(ctx, page)
    held = {"next": False, "route": None}

    def conversations(route):
        if route.request.method == "GET" and held["next"]:
            held["next"] = False
            held["route"] = route
            return
        route.fallback()

    page.route(lambda url: urlsplit(url).path.endswith("/chat/conversations"), conversations)
    element = lambda key: page.locator("#" + key)

    def open_settings():
        element("settings-trigger").click()
        element("prefs-open").click()
        expect(element("prefs-title")).to_have_text("Privacy and notifications" if lang == "en"
                                                   else "Quyền riêng tư và thông báo")

    def capture(key):
        dialog = element(key)
        assert dialog.evaluate("el => el.scrollWidth <= el.clientWidth + 1")
        if output:
            page.screenshot(path=output / f"{key}-{width}.png")

    assert not calls
    compact = element("chat-back-btn").is_visible()
    if compact:
        element("chat-back-btn").click()
    open_settings()
    save = element("prefs-save")
    expect(save).to_have_text("Reload" if lang == "en" else "Tải lại")
    save.click()
    seen = element("prefs-showSeen")
    expect(seen).to_be_checked()
    expect(save).to_be_disabled()
    expect(page.get_by_role("switch")).to_have_count(6)
    expect(element("prefs-emailNotifications")).not_to_be_checked()
    expect(element("prefs-quietHoursEnabled")).not_to_be_checked()
    assert seen.evaluate("el => el.offsetWidth > el.offsetHeight && el.parentElement.offsetHeight >= 44")
    capture("prefs-dialog")
    seen.press("Space")
    element("prefs-close").click()
    expect(element("settings-trigger")).to_be_focused()
    assert len(calls) == 2
    open_settings()
    seen.uncheck()
    save.click()
    expect(save).to_have_text("Reload" if lang == "en" else "Tải lại")
    expect(element("prefs-options")).to_be_hidden()
    save.click()
    expect(seen).to_be_checked()
    seen.uncheck()
    element("prefs-socialNotifications").check()
    save.click()
    expect(element("prefs-status")).to_have_text("Changes saved." if lang == "en" else "Đã lưu thay đổi.")
    expect(save).to_be_disabled()
    page.keyboard.press("Escape")
    open_settings()
    expect(element("prefs-socialNotifications")).to_be_checked()
    expect(seen).not_to_be_checked()
    element("prefs-close").click()
    before = list(calls)
    assert [body for method, body in before if method == "PATCH"] == [
        {"showSeen": False}, {"showSeen": False, "socialNotifications": True}]
    if compact:
        page.locator(".chat-inbox-row").first.click()
    element("chat-ask-open").click()
    element("chat-ask-input").fill("Draft")
    for verb in ["PUT", "DELETE"]:
        element("chat-ask-exclusion").click()
        expect(element("chat-ask-save")).to_be_visible()
        if verb == "PUT":
            capture("chat-ask")
        element("chat-ask-save").click()
        expect(element("chat-ask-settings")).to_be_hidden()
        expect(element("chat-ask-input")).to_have_value("Draft")
        assert verbs[-1] == verb
    # The fallback poll refreshes the inbox. Hold its GET, save the exclusion, then
    # release the now-stale response: the dialog and draft must survive.
    held["next"] = True
    for _ in range(120):
        if held["route"] is not None:
            break
        page.wait_for_timeout(100)
    assert held["route"] is not None, "chat inbox fallback poll did not issue a list request"
    element("chat-ask-exclusion").click()
    expect(element("chat-ask-save")).to_be_visible()
    element("chat-ask-save").click()
    expect(element("chat-ask-settings")).to_be_hidden()
    expect(element("chat-ask-input")).to_have_value("Draft")
    held["route"].fulfill(json=[{**DIRECT, "aiOptOut": False}])
    expect(element("chat-ask")).to_be_visible()
    expect(element("chat-ask-input")).to_have_value("Draft")
    expect(element("chat-ask-settings")).to_be_hidden()
    element("chat-ask-close").click()
    assert verbs == ["GET", "PUT", "GET", "DELETE", "GET", "PUT"]
    assert calls == before and settings["aiSummaryConsent"] is False
    assert not errors, errors
    ctx.close()
    print("PASS", width, lang, theme)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path)
    parser.add_argument("--channel", default="chrome")
    args = parser.parse_args()
    with sync_playwright() as pw:
        chromium = pw.chromium.launch(channel=args.channel)
        for config in [(320, "vi", "dark"), (390, "en", "light"), (1360, "vi", "light")]:
            exercise(chromium, *config, args.output)
        chromium.close()

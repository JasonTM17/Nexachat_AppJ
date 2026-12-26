"""Focused real-browser regression for the preferences dialog live-language switch.

Run from the worktree root with Python Playwright 1.60 and installed Chrome:

    python -B tools/site-tests/prefs_language_browser.py

All HTTP and WebSocket traffic is intercepted with synthetic fixtures. The
dialog is opened, a hashchange switches the language while its load or save is
held, and the test checks that every label, button and status follows the new
language without losing the dialog, unsaved edits, focus or pending request.
"""
import argparse
from pathlib import Path
from urllib.parse import urlsplit

from playwright.sync_api import expect, sync_playwright

from home_browser import HomeFixture
from social_notes_browser_smoke import API, ORIGIN, login


COPY = {
    "vi": {
        "title": "Quyền riêng tư và thông báo",
        "loading": "Đang tải cài đặt…",
        "saving": "Đang lưu…",
        "saved": "Đã lưu thay đổi.",
        "failed": "Chưa tải được cài đặt.",
        "save": "Lưu thay đổi",
        "retry": "Tải lại",
        "close": "Đóng",
        "cancel": "Hủy",
    },
    "en": {
        "title": "Privacy and notifications",
        "loading": "Loading settings…",
        "saving": "Saving…",
        "saved": "Changes saved.",
        "failed": "Could not load settings.",
        "save": "Save changes",
        "retry": "Reload",
        "close": "Close",
        "cancel": "Cancel",
    },
}


class PrefsLanguageFixture(HomeFixture):
    def __init__(self):
        super().__init__()
        self.settings = {
            "showPresence": True,
            "showSeen": True,
            "socialNotifications": False,
            "streakReminders": False,
            "emailNotifications": False,
            "quietHoursEnabled": False,
            "quietHoursStartMinute": 1380,
            "quietHoursEndMinute": 420,
            "quietHoursTimezone": "UTC",
            "pushMutedUntil": None,
            "aiSummaryConsent": False,
        }
        self.calls = []
        self.hold_get = False
        self.hold_patch = False
        self.fail_get = False
        self.held_get = []
        self.held_patch = []

    def route(self, route):
        request = route.request
        url = urlsplit(request.url)
        if url.netloc == urlsplit(ORIGIN).netloc and url.path == API + "/account/settings":
            body = request.post_data_json if request.post_data else None
            self.calls.append((request.method, body))
            if request.method == "GET":
                if self.fail_get:
                    self.fail_get = False
                    return self.fulfill(route, {"error": {"message": "internal"}}, 503)
                if self.hold_get:
                    self.hold_get = False
                    self.held_get.append(route)
                    return
            else:
                if self.hold_patch:
                    self.hold_patch = False
                    self.held_patch.append((route, body))
                    return
                self.settings.update(body)
            return self.fulfill(route, self.settings)
        return super().route(route)


def exercise(browser, width, lang, output):
    fixture = PrefsLanguageFixture()
    context = browser.new_context(viewport={"width": width, "height": 900}, reduced_motion="reduce")
    context.route("**/*", fixture.route)
    context.route_web_socket("**/*", lambda ws: ws.close())
    page = context.new_page()
    page.set_default_timeout(7000)
    errors = []
    page.on("pageerror", lambda exc: errors.append(str(exc)))
    page.goto(ORIGIN + "/social/#lang-" + lang)
    login(page, "owner")
    loc = page.locator
    el = lambda key: loc("#" + key)
    other = "en" if lang == "vi" else "vi"

    def requests(method):
        return [body for verb, body in fixture.calls if verb == method]

    def switch(next_lang):
        page.evaluate("lang => { location.hash = '#lang-' + lang; }", next_lang)
        expect(el("prefs-title")).to_have_text(COPY[next_lang]["title"])

    def wait_until(condition, message):
        for _ in range(120):
            if condition():
                return
            page.wait_for_timeout(50)
        raise AssertionError(message)

    def open_prefs():
        el("settings-trigger").click()
        el("prefs-open").click()
        expect(el("prefs-dialog")).to_be_visible()

    def capture(name):
        if output:
            page.screenshot(path=output / f"prefs-live-{name}-{width}-{lang}.png")

    # A held load: the language switch must re-render its pending status and
    # buttons without restarting the GET or dropping focus from the dialog.
    fixture.hold_get = True
    open_prefs()
    wait_until(lambda: bool(fixture.held_get), "preferences load did not issue a GET")
    expect(el("prefs-status")).to_have_text(COPY[lang]["loading"])
    expect(el("prefs-save")).to_have_text(COPY[lang]["save"])
    expect(el("prefs-save")).to_be_disabled()
    expect(el("prefs-close")).to_have_text(COPY[lang]["close"])
    expect(el("prefs-title")).to_be_focused()
    expect(el("prefs-options")).to_be_hidden()
    capture("loading")

    switch(other)
    expect(el("prefs-status")).to_have_text(COPY[other]["loading"])
    expect(el("prefs-save")).to_have_text(COPY[other]["save"])
    expect(el("prefs-save")).to_be_disabled()
    expect(el("prefs-close")).to_have_text(COPY[other]["close"])
    expect(el("prefs-title")).to_be_focused()
    expect(el("prefs-dialog")).to_be_visible()
    assert len(fixture.held_get) == 1, "language switch must keep the single held GET"
    assert len(requests("GET")) == 1, "language switch must not start another GET"
    capture("loading-en")

    route = fixture.held_get.pop(0)
    fixture.fulfill(route, fixture.settings)
    expect(el("prefs-options")).to_be_visible()
    expect(el("prefs-status")).to_be_empty()
    expect(el("prefs-showSeen")).to_be_checked()
    expect(el("prefs-save")).to_be_disabled()
    expect(el("prefs-close")).to_have_text(COPY[other]["close"])
    expect(el("prefs-dialog")).to_be_visible()
    expect(el("prefs-title")).to_be_focused()

    # An unsaved checkbox edit and its focus must survive a language switch,
    # and translating must not issue any request.
    seen = el("prefs-showSeen")
    seen.focus()
    page.keyboard.press("Space")
    expect(seen).not_to_be_checked()
    expect(seen).to_be_focused()
    expect(el("prefs-save")).to_be_enabled()
    expect(el("prefs-close")).to_have_text(COPY[other]["cancel"])
    before = list(fixture.calls)

    switch(lang)
    assert fixture.calls == before, "language switch must not load or save preferences"
    expect(seen).not_to_be_checked()
    expect(seen).to_be_focused()
    expect(el("prefs-save")).to_be_enabled()
    expect(el("prefs-save")).to_have_text(COPY[lang]["save"])
    expect(el("prefs-close")).to_have_text(COPY[lang]["cancel"])
    expect(el("prefs-options")).to_be_visible()
    expect(el("prefs-dialog")).to_be_visible()
    capture("dirty")

    # A held PATCH: pending text, buttons and completion all follow the
    # language active when they are rendered. The save itself is not restarted.
    fixture.hold_patch = True
    el("prefs-save").click()
    wait_until(lambda: bool(fixture.held_patch), "preferences save did not issue a PATCH")
    expect(el("prefs-status")).to_have_text(COPY[lang]["saving"])
    expect(el("prefs-save")).to_have_text(COPY[lang]["save"])
    expect(el("prefs-save")).to_be_disabled()
    expect(el("prefs-close")).to_have_text(COPY[lang]["cancel"])
    expect(el("prefs-close")).to_be_disabled()
    expect(seen).not_to_be_checked()
    focus_before = page.evaluate("document.activeElement && document.activeElement.tagName + '#' + document.activeElement.id")

    switch(other)
    expect(el("prefs-status")).to_have_text(COPY[other]["saving"])
    expect(el("prefs-save")).to_have_text(COPY[other]["save"])
    expect(el("prefs-save")).to_be_disabled()
    expect(el("prefs-close")).to_have_text(COPY[other]["cancel"])
    expect(el("prefs-close")).to_be_disabled()
    expect(el("prefs-dialog")).to_be_visible()
    expect(seen).not_to_be_checked()
    assert page.evaluate("document.activeElement && document.activeElement.tagName + '#' + document.activeElement.id") == focus_before, \
        "language switch must not move focus while a save is pending"
    assert len(fixture.held_patch) == 1
    assert requests("PATCH") == [{"showSeen": False}], "language switch must not duplicate the PATCH"
    capture("saving")

    route, patch = fixture.held_patch.pop(0)
    fixture.settings.update(patch)
    fixture.fulfill(route, fixture.settings)
    expect(el("prefs-status")).to_have_text(COPY[other]["saved"])
    expect(seen).not_to_be_checked()
    expect(el("prefs-save")).to_be_disabled()
    expect(el("prefs-save")).to_have_text(COPY[other]["save"])
    expect(el("prefs-close")).to_have_text(COPY[other]["close"])
    expect(el("prefs-close")).to_be_enabled()
    expect(el("prefs-close")).to_be_focused()
    expect(el("prefs-dialog")).to_be_visible()
    assert requests("PATCH") == [{"showSeen": False}]
    assert fixture.settings["showSeen"] is False
    capture("saved")

    # A completed save keeps its status across a language switch instead of
    # clearing it; focus on the close button also stays put.
    switch(lang)
    expect(el("prefs-status")).to_have_text(COPY[lang]["saved"])
    expect(el("prefs-save")).to_have_text(COPY[lang]["save"])
    expect(el("prefs-close")).to_have_text(COPY[lang]["close"])
    expect(el("prefs-close")).to_be_focused()
    expect(el("prefs-dialog")).to_be_visible()

    # Close, then fail the next load. The error text and retry label must be
    # re-rendered instead of the error being cleared, and focus stays on retry.
    el("prefs-close").click()
    expect(el("prefs-dialog")).to_be_hidden()
    gets_before_error = len(requests("GET"))
    fixture.fail_get = True
    open_prefs()
    expect(el("prefs-status")).to_have_text(COPY[lang]["failed"])
    expect(el("prefs-save")).to_have_text(COPY[lang]["retry"])
    expect(el("prefs-save")).to_be_enabled()
    expect(el("prefs-save")).to_be_focused()
    expect(el("prefs-options")).to_be_hidden()
    expect(el("prefs-dialog")).to_be_visible()
    capture("failed")

    switch(other)
    expect(el("prefs-status")).to_have_text(COPY[other]["failed"])
    expect(el("prefs-save")).to_have_text(COPY[other]["retry"])
    expect(el("prefs-save")).to_be_focused()
    expect(el("prefs-dialog")).to_be_visible()
    assert len(requests("GET")) == gets_before_error + 1, "language switch must not retry the failed load"

    # Retry in the current language; the successful load clears the error.
    el("prefs-save").click()
    expect(el("prefs-options")).to_be_visible()
    expect(el("prefs-status")).to_be_empty()
    expect(el("prefs-showSeen")).not_to_be_checked()
    expect(el("prefs-save")).to_be_disabled()
    expect(el("prefs-close")).to_have_text(COPY[other]["close"])
    expect(el("prefs-dialog")).to_be_visible()
    assert len(requests("GET")) == gets_before_error + 2
    assert not errors, errors

    context.close()
    print("PASS", width, lang, flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--channel", default="chrome")
    parser.add_argument("--output", type=Path, help="Optional directory for synthetic UI screenshots")
    args = parser.parse_args()
    if args.output:
        args.output.mkdir(parents=True, exist_ok=True)
    with sync_playwright() as pw:
        chromium = pw.chromium.launch(channel=args.channel)
        for case in [(1000, "vi"), (390, "en")]:
            exercise(chromium, *case, args.output)
        chromium.close()

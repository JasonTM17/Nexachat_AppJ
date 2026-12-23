"""Local keyboard, large text and narrow layout audit for the Social SPA."""
import argparse
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

from playwright.sync_api import expect, sync_playwright

from social_notes_browser_smoke import API, IDENTITY, ORIGIN, PUBLIC_POST, NotesFixture, login, sign_out_via_account


class UxFixture(NotesFixture):
    def __init__(self):
        super().__init__()
        self.fail_owner_load = False
        self.profile = {"id": IDENTITY["owner"], "displayName": "An" * 29,
                        "email": "long-address-" * 4 + "@example.test",
                        "emailVerified": False, "passwordSet": True, "bio": "NexaChat"}
        self.queries = []

    def route(self, route):
        request = route.request
        url = urlsplit(request.url)
        if url.netloc == urlsplit(ORIGIN).netloc and url.path.startswith(API + "/"):
            suffix = url.path.removeprefix(API)
            if suffix == "/account/me":
                if request.method == "PATCH":
                    self.profile.update(request.post_data_json)
                return self.fulfill(route, self.profile)
            if suffix == "/chat/conversations":
                return self.fulfill(route, [])
            if suffix == "/activity/unread-count":
                return self.fulfill(route, {"count": 0})
            if suffix == "/posts":
                query = parse_qs(url.query).get("q", [""])[0]
                self.queries.append(query)
                if query:
                    return self.fulfill(route, {"items": [], "nextCursor": None})
        return super().route(route)


def exercise(browser, width, lang, scheme, scale, output):
    fixture = UxFixture()
    context = browser.new_context(viewport={"width": width, "height": 740}, color_scheme=scheme,
                                  has_touch=width <= 390, reduced_motion="reduce")
    context.route("**/*", fixture.route)
    context.route_web_socket("**/*", lambda ws: ws.close())
    page = context.new_page()
    page.set_default_timeout(9000)
    errors = []
    page.on("pageerror", lambda exc: errors.append(str(exc)))
    page.goto(ORIGIN + "/social/#lang-" + lang)
    loc = page.locator
    expect(loc("#login-form")).to_be_visible()
    page.evaluate("factor => document.documentElement.style.fontSize = factor + '%'", scale)
    label = f"{width}-{lang}-{scheme}-{scale}"

    def audit(screen, scope):
        # Measure the settled theme, independent of button hover transitions.
        page.mouse.move(1, 1)
        page.evaluate("() => new Promise(resolve => requestAnimationFrame(() => resolve()))")
        if output:
            page.screenshot(path=output / f"{label}-{screen}.png")
        problems = loc(scope).evaluate("""root => {
          const issues = [];
          const viewport = document.documentElement.clientWidth;
          if (root.id === 'settings-panel') {
            for (const label of root.querySelectorAll('.app-color span')) {
              const range = document.createRange();
              range.selectNodeContents(label);
              const words = label.textContent.trim().split(/\\s+/).length;
              if (range.getClientRects().length > words) issues.push('split swatch ' + label.textContent);
            }
          }
          if (document.documentElement.scrollWidth > viewport + 1) issues.push('page overflow');
          if (root.scrollWidth > root.clientWidth + 1) issues.push('panel overflow');
          for (const el of root.querySelectorAll('button,input:not([type=hidden]),summary,textarea')) {
            if (!el.getClientRects().length) continue;
            const r = el.getBoundingClientRect();
            if (r.width < 2 || r.height < 2) continue;
            const inScrollRail = (() => {
              let cur = el.parentElement;
              while (cur && cur !== root.parentElement) {
                const style = getComputedStyle(cur);
                if (style.overflowX === 'auto' || style.overflowX === 'scroll') return true;
                cur = cur.parentElement;
              }
              return false;
            })();
            if (!inScrollRail && (r.x < -1 || r.right > viewport + 1)) issues.push(el.id + ' outside viewport');
            if (el.tagName === 'BUTTON' && el.scrollWidth > el.clientWidth + 1)
              issues.push(el.id + ' clipped ' + el.scrollWidth + '/' + el.clientWidth);
          }
          if (root.id === 'account-dialog') {
            const title = document.getElementById('account-dialog-title');
            if (title.clientWidth < Math.min(200, root.clientWidth * .7)) issues.push('profile title column too narrow');
          }
          if (root.id === 'feed-controls') {
            const filters = document.getElementById('feed-media-filters');
            const filterStyle = filters ? getComputedStyle(filters) : null;
            const isScrollRail = filterStyle && (filterStyle.overflowX === 'auto' || filterStyle.overflowX === 'scroll');
            if (filters && filters.scrollWidth > filters.clientWidth && !isScrollRail) {
              issues.push('hidden feed filter');
            }
          }
          return issues;
        }""")
        if problems:
            errors.append((screen, problems))

    audit("login", "#signed-out-panel")
    loc("#auth-tab-login").press("ArrowRight")
    expect(loc("#auth-tab-register")).to_have_attribute("aria-selected", "true")
    loc("#reg-method-phone").click()
    expect(loc("#reg-panel-phone")).to_be_visible()
    expect(loc("#reg-method-phone")).to_have_attribute("aria-selected", "true")
    audit("register", "#signed-out-panel")
    loc("#auth-tab-login").click()
    loc("#auth-forgot-link").click()
    expect(loc("#reset-identifier")).to_be_visible()
    audit("reset", "#signed-out-panel")
    loc("#reset-back-login").click()
    loc("#login-password").fill("test")
    toggle = loc('[data-target="login-password"]')
    toggle.click()
    expect(loc("#login-password")).to_have_attribute("type", "text")
    toggle.click()
    expect(loc("#login-password")).to_have_attribute("type", "password")
    login(page, "owner")
    audit("feed", "#feed-controls")
    search = loc("#feed-search-input")
    search.fill("không có bài")
    search.press("Enter")
    expect(loc("#feed-list .post-card")).to_have_count(0)
    expect(loc("#feed-status")).not_to_be_empty()
    loc("#feed-search-clear").click()
    expect(search).to_be_focused()
    expect(page.get_by_text(PUBLIC_POST, exact=True)).to_be_visible()
    assert "không có bài" in fixture.queries and fixture.queries[-1] == ""
    loc("#settings-trigger").click()
    loc("#theme-toggle").click()
    audit("settings", "#settings-panel")
    loc("#theme-toggle").press("Escape")
    expect(loc("#settings-trigger")).to_be_focused()
    loc("#session-user-pill").click()
    expect(loc("#account-dialog-body")).to_be_visible()
    audit("profile", "#account-dialog")
    dialog = loc("#account-dialog")
    bio = loc("#account-profile-bio")
    bio.fill("Unsaved · draft")
    bounds = dialog.bounding_box()
    outside = (bounds["x"] / 2, 360)
    # Ending text selection outside must not act as a backdrop click.
    page.mouse.move(bounds["x"] + 25, 320)
    page.mouse.down()
    page.mouse.move(*outside, steps=5)
    page.mouse.up()
    expect(dialog).to_be_visible()
    assert bounds["x"] > 0
    (page.touchscreen.tap if width <= 390 else page.mouse.click)(*outside)
    expect(dialog).to_be_hidden(timeout=2000)
    expect(loc("#session-user-pill")).to_be_focused()
    assert fixture.profile["bio"] == "NexaChat"
    loc("#session-user-pill").click()
    expect(bio).to_have_value("Unsaved · draft")
    expect(loc("#account-dialog-body")).to_be_visible()
    assert dialog.evaluate("d => d.scrollTop === 0 && d.scrollHeight > d.clientHeight")
    assert page.evaluate("getComputedStyle(document.documentElement).overflowY === 'hidden'")
    loc("#account-email-toggle").click()
    expect(loc("#account-email-form")).to_be_visible()
    audit("identity", "#account-dialog")
    loc("#account-email-cancel").click()
    expect(bio).to_have_value("Unsaved · draft")
    loc("#account-profile-bio").fill("NexaChat · local")
    loc("#account-profile-save").click()
    expect(loc("#account-profile-status")).not_to_be_empty()
    assert fixture.profile["bio"] == "NexaChat · local"
    page.keyboard.press("Escape")
    expect(loc("#account-dialog")).to_be_hidden()
    expect(loc("#session-user-pill")).to_be_focused()
    assert page.evaluate("getComputedStyle(document.documentElement).overflowY !== 'hidden'")
    sign_out_via_account(page)
    expect(loc("#login-form")).to_be_visible()
    context.close()
    print(label, errors or "PASS", flush=True)
    return errors


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--channel", default="chrome")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if args.output:
        args.output.mkdir(exist_ok=True, parents=True)
    with sync_playwright() as pw:
        chrome = pw.chromium.launch(channel=args.channel)
        try:
            results = [exercise(chrome, *case, args.output) for case in (
                (320, "vi", "dark", 100), (390, "en", "light", 100),
                (320, "vi", "light", 150), (320, "vi", "light", 200), (390, "en", "light", 200), (768, "en", "dark", 125), (1366, "vi", "light", 100))]
            assert not any(results), results
        finally:
            chrome.close()

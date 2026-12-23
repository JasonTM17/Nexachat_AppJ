"""Social home at desktop and narrow widths, isolated fixture and real browser."""
import argparse
import re
from pathlib import Path
from urllib.parse import urlsplit

from playwright.sync_api import expect, sync_playwright
from chat_continuity import DIRECT, PEERS
from social_notes_browser_smoke import API, IDENTITY, ORIGIN, foreground, login
from social_ux_browser import UxFixture


class HomeFixture(UxFixture):
    def __init__(self):
        super().__init__()
        self.online = PEERS + [
            {"userId": str(i) + PEERS[0]["userId"][1:], "displayName": name}
            for i, name in enumerate(["Đăng Khoa", "Hà My", "Hoàng Anh", "Thu Hương"], 6)
        ]
        self.offline = [
            {"userId": "a2222222-2222-4222-8222-222222222222", "displayName": "Đặng Phương"},
            {"userId": "b2222222-2222-4222-8222-222222222222", "displayName": "Mai Chi"},
        ]
        self.opened = []
        self.failed = False
        self.defer_config = False
        self.defer = False
        self.waiting = []
        self.mine = []

    def route(self, route):
        url = urlsplit(route.request.url)
        path = url.path.removeprefix(API)
        if url.netloc != urlsplit(ORIGIN).netloc:
            return route.abort()
        if path == "/session/login":
            actor = route.request.post_data_json["identifier"]
            return self.fulfill(route, {"accessToken": actor, "refreshToken": "local",
                                        "accessTokenExpiresIn": 300,
                                        "user": {"id": IDENTITY[actor], "displayName": "Ngọc An"}})
        if self.defer_config and path == "/config":
            self.waiting.append(route)
            return
        if path == "/chat/friends/active":
            if self.defer:
                self.waiting.append(route)
                return
            if self.failed:
                return self.fulfill(route, {}, 503)
            offline = self.offline
            if offline:
                offline = offline + self.online[:1] + [offline[0], None, {"userId": IDENTITY["owner"], "displayName": "Self"}]
            return self.fulfill(route, {"online": self.online, "offline": offline, "incomingCount": 2})
        if path == "/chat/friends/overview":
            return self.fulfill(route, {"friends": PEERS[:1], "suggestions": [], "incoming": PEERS[1:], "outgoing": []})
        if path == "/chat/conversations/direct":
            self.opened.append(route.request.post_data_json["userId"])
            return self.fulfill(route, DIRECT)
        if path == "/chat/conversations":
            return self.fulfill(route, [DIRECT] if self.opened else [])
        if path.endswith("/messages") or path == "/chat/sync":
            return self.fulfill(route, {"items": [], "deltas": []})
        if path == "/posts" and "authorId" in url.query:
            self.mine.append(url.query)
        return super().route(route)


def check(browser, width, theme, lang, scale, output):
    fixture = HomeFixture()
    context = browser.new_context(viewport={"width": width, "height": 920}, reduced_motion="reduce")
    context.route("**/*", fixture.route)
    context.route_web_socket("**/*", lambda ws: ws.close())
    context.add_init_script(f"localStorage.setItem('social.theme.v2', '{theme}')")
    page = context.new_page()
    page.set_default_timeout(7000)
    errors = []
    page.on("pageerror", lambda exc: errors.append(str(exc)))
    page.goto(ORIGIN + "/social/#lang-" + lang)
    page.evaluate("zoom => document.documentElement.style.fontSize = zoom + '%'", scale)
    loc = page.locator
    login(page, "owner")
    rail = loc("#home-online")
    people = loc("#home-people .home-person")
    offline = loc("#home-offline-people .home-person")
    expect(rail).to_be_visible()
    expect(people).to_have_count(7)
    expect(offline).to_have_count(2)
    expect(loc("#home-offline-count")).to_have_text("2")
    expect(loc("#home-offline-title")).to_have_text("Offline friends" if lang == "en" else "Bạn bè ngoại tuyến")
    assert offline.first.bounding_box()["y"] > people.last.bounding_box()["y"]
    expect(loc("html")).to_have_attribute("data-theme", theme)
    expect(loc("#home-online-title")).to_have_text("Active friends" if lang == "en" else "Bạn bè đang hoạt động")
    expect(loc("#home-incoming")).to_have_text("2")
    if output:
        page.screenshot(path=output / f"home-{width}-{theme}-{scale}.png")
    assert page.evaluate("document.documentElement.scrollWidth <= innerWidth")
    loc("#home-all").click()
    filters = loc("#chat-friends-filters button")
    expect(filters).to_have_count(4)
    page.evaluate("document.fonts.ready")
    if output:
        loc("#chat-friends-dialog").screenshot(path=output / f"filters-{width}-{theme}-{scale}.png")
    baseline = [button.bounding_box() for button in filters.all()]
    for index in (1, 3):
        filters.nth(index).press("Enter")
        expect(filters.nth(index)).to_be_focused()
        expect(filters.nth(index)).to_have_attribute("aria-pressed", "true")
        boxes = [button.bounding_box() for button in filters.all()]
        assert all(abs(box[axis] - start[axis]) <= 1 for box, start in zip(boxes, baseline)
                   for axis in ("x", "y")), (boxes, baseline)
        for dim in ("width", "height"):
            sizes = [box[dim] for box in boxes]
            assert min(sizes) >= 44 and max(sizes) - min(sizes) <= 1, boxes
        assert filters.evaluate_all("""buttons => buttons.every(b =>
            b.scrollWidth <= b.clientWidth && b.scrollHeight <= b.clientHeight)""")
        assert loc("#chat-friends-dialog").evaluate("el => el.scrollWidth <= el.clientWidth")
    page.keyboard.press("Escape")
    if width <= 860:
        tabs = loc("#header-nav-tabs button:visible")
        expect(tabs).to_have_count(5)
        dock = loc("#header-nav-tabs").bounding_box()
        assert dock["height"] == 64 and dock["x"] >= 16, dock
        # The reserved scrollbar gutter is outside the root's content rectangle.
        viewport = page.evaluate("document.documentElement.getBoundingClientRect().width")
        assert abs(dock["x"] * 2 + dock["width"] - viewport) <= 1, dock
        avatar = loc("#nav-tab-profile .avatar-initial")
        expect(avatar).to_be_visible()
        assert avatar.bounding_box()["width"] == avatar.bounding_box()["height"] == 30
        widths = [button.bounding_box()["width"] for button in tabs.all()]
        assert max(widths) - min(widths) < 1
        for tab in tabs.all():
            expect(tab).to_have_accessible_name(re.compile(r"\S"))
            box = tab.bounding_box()
            assert box["width"] >= 48 and box["height"] >= 48, box
            assert tab.evaluate("""button => [...button.querySelectorAll('.header-nav-label')]
                .every(label => !label.offsetWidth || label.offsetWidth === 1 ||
                    (label.scrollWidth <= button.clientWidth && label.offsetHeight <
                     1.6 * parseFloat(getComputedStyle(label).fontSize)))"""), tab.inner_text()
        top = lambda: loc("#workspace-stream").bounding_box()["y"] + page.evaluate("scrollY")
        anchor = top()
    if width >= 1024:
        feed = loc("#feed-panel").bounding_box()
        assert rail.bounding_box()["x"] >= feed["x"] + feed["width"] - 1
    if width >= 1280:
        expect(loc("#home-nav")).to_be_visible()
        loc("#home-profile").click()
        expect(loc("#account-dialog")).to_be_visible()
        page.keyboard.press("Escape")
        loc("#home-discover").click()
        expect(loc("#chat-friends-dialog [data-tab=suggestions]")).to_have_attribute("aria-pressed", "true")
        page.keyboard.press("Escape")
        loc("#home-requests").click()
        expect(loc("#chat-friends-dialog [data-tab=incoming]")).to_have_attribute("aria-pressed", "true")
        page.keyboard.press("Escape")
        loc("#home-mine").click()
        expect(loc("#feed-filter-mine")).to_have_attribute("aria-pressed", "true")
        page.wait_for_function("document.querySelector('#refresh-button').disabled === false")
        assert any(IDENTITY["owner"] in q for q in fixture.mine)
    if width == 1280:
        fixture.online.extend({"userId": f"b0aa31fe-3ed5-41e6-aa01-{i:012d}",
                               "displayName": f"Person {i}"} for i in range(25))
        fixture.offline.extend({"userId": f"c0aa31fe-3ed5-41e6-aa01-{i:012d}",
                                "displayName": f"Other {i}"} for i in range(25))
        loc("#refresh-button").click()
        expect(people).to_have_count(24)
        expect(offline).to_have_count(24)
        loc("#home-search").fill("person 24")
        expect(people).to_have_count(1)
        loc("#home-search").clear()
        loc("#home-more").click()
        expect(people).to_have_count(32)
        expect(people.nth(24)).to_be_focused()
        expect(offline).to_have_count(24)
        loc("#home-offline-more").click()
        expect(offline).to_have_count(27)
        expect(offline.nth(24)).to_be_focused()
        fixture.online = fixture.online[:7]
        fixture.offline = fixture.offline[:2]
    search = loc("#home-search")
    search.fill("dang")
    expect(people).to_have_count(1)
    expect(offline).to_have_count(1)
    expect(offline.first).to_contain_text("Đặng Phương")
    search.fill("dang khoa")
    expect(people).to_have_count(1)
    expect(offline).to_have_count(0)
    expect(people.first).to_contain_text("Đăng Khoa")
    search.fill("nobody")
    expect(people).to_have_count(0)
    if width <= 860:
        assert abs(top() - anchor) < 1, (top(), anchor)
    search.clear()
    foreground(page, False)
    expect(people).to_have_count(0)
    expect(offline).to_have_count(0)
    if width == 1440:
        fixture.defer_config = fixture.defer = True
        with page.expect_request("**/config"):
            foreground(page, True)
        assert people.count() == 7 and offline.count() == 2, "resume waited for config"
        fixture.defer_config = False
        with page.expect_request("**/chat/friends/active"):
            fixture.fulfill(fixture.waiting.pop(), {"webEnabled": True, "videoUploadsEnabled": True})
        assert people.count() == 7 and offline.count() == 2, "resume waited for network"
        fixture.defer = False
        fixture.fulfill(fixture.waiting.pop(), {"online": PEERS, "offline": [], "incomingCount": 1})
        expect(people).to_have_count(len(PEERS))
        expect(offline).to_have_count(0)
        foreground(page, False)
    if width == 1280:
        fixture.defer = True
        page.evaluate("() => { window.realNow = Date.now; Date.now = () => realNow() + 31000; }")
        with page.expect_request("**/chat/friends/active"):
            foreground(page, True)
        assert not people.count() and not offline.count(), "expired snapshot was shown"
        page.evaluate("() => { Date.now = window.realNow; }")
        fixture.defer = False
        fixture.fulfill(fixture.waiting.pop(), {"online": PEERS, "offline": [], "incomingCount": 1})
        expect(people).to_have_count(len(PEERS))
        foreground(page, False)
    fixture.failed = True
    foreground(page, True)
    expect(loc("#home-retry")).to_be_visible()
    if width <= 860:
        assert abs(top() - anchor) < 1, (top(), anchor)
    fixture.failed = False
    loc("#home-retry").click()
    expect(people).to_have_count(7)
    expect(offline).to_have_count(2)
    if width in (390, 1440):
        fixture.offline.insert(0, fixture.online.pop(0))
        loc("#refresh-button").click()
        expect(people).to_have_count(6)
        expect(offline).to_have_count(3)
        expect(offline.first).to_contain_text(PEERS[0]["displayName"])
        offline.first.press("Enter")
    else:
        people.first.click()
    expect(rail).to_be_hidden()
    expect(loc("#chat-message-input")).to_be_visible()
    assert fixture.opened == [PEERS[0]["userId"]]
    fixture.online = []
    if width <= 860:
        loc("#chat-back-btn").click()
    if width == 1440:
        fixture.defer = True
        with page.expect_request("**/chat/friends/active"):
            loc("#nav-tab-feed").click()
        assert people.count() == 6 and offline.count() == 3, "feed waited for network"
        fixture.defer = False
        fixture.fulfill(fixture.waiting.pop(), {"online": [], "offline": fixture.offline, "incomingCount": 2})
    else:
        loc("#nav-tab-feed").click()
    expect(loc("#home-count")).to_have_text("0")
    expect(loc("#home-offline-count")).to_have_text(str(len(fixture.offline)))
    expect(loc("#home-retry")).to_be_hidden()
    if width == 1440:
        fixture.defer = True
        with page.expect_request("**/chat/friends/active"):
            loc("#refresh-button").click()
        loc("#logout-button").click()
        expect(loc("#confirm-dialog")).to_be_visible()
        loc("#confirm-dialog-ok").click()
        expect(loc("#login-form")).to_be_visible()
        expect(loc("#nav-tab-profile .avatar-initial")).to_have_count(0)
        expect(offline).to_have_count(0)
        fixture.offline = []
        with page.expect_request("**/chat/friends/active"):
            login(page, "friend")
        assert not people.count() and not offline.count(), "prior account was shown"
        fixture.defer = False
        fixture.fulfill(fixture.waiting.pop(), {"online": [], "offline": [], "incomingCount": 2})
        expect(loc("#home-count")).to_have_text("0")
        expect(loc("#home-offline-count")).to_have_text("0")
        fixture.fulfill(fixture.waiting.pop(), {"online": PEERS[:1], "offline": PEERS[1:], "incomingCount": 42})
        page.evaluate("() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)))")
        expect(people).to_have_count(0)
        expect(offline).to_have_count(0)
        expect(loc("#home-incoming")).to_have_text("2")
    assert not errors, errors
    context.close()
    print("PASS", width, theme, lang, scale, flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path)
    parser.add_argument("--channel", default="chrome")
    args = parser.parse_args()
    if args.output:
        args.output.mkdir(exist_ok=True, parents=True)
    with sync_playwright() as engine:
        chrome = engine.chromium.launch(channel=args.channel)
        for case in [(375, "light", "vi", 100), (1440, "dark", "vi", 100), (1280, "light", "en", 100),
                     (1024, "light", "vi", 100), (390, "dark", "vi", 100), (320, "light", "en", 150),
                     (320, "dark", "vi", 200), (390, "light", "en", 200)]:
            check(chrome, *case, args.output)
        chrome.close()

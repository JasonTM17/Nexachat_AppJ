"""Run with the local site fixtures in an isolated copy. No live requests."""
from urllib.parse import parse_qs, urlsplit

from playwright.sync_api import expect, sync_playwright

from appearance_browser import Fixture
from social_notes_browser_smoke import API, IDENTITY, ORIGIN, PUBLIC_POST, login


def check_profile(browser):
    fixture = Fixture()
    uid = IDENTITY["friend"]
    post = {
        "id": uid, "author": {"id": uid, "displayName": "Mai Anh"},
        "body": PUBLIC_POST, "createdAt": "2026-12-18T07:10:00Z",
        "reactions": [], "commentCount": 0,
    }
    requests = []
    held = []

    def handler(route):
        url = urlsplit(route.request.url)
        if url.path == API + "/authors/" + uid:
            requests.append("profile")
            held.append(route)
            return
        if url.path == API + "/posts":
            query = parse_qs(url.query)
            if "authorId" not in query:
                return fixture.fulfill(route, {"items": [post]})
            assert query["authorId"] == [uid]
            cursor = query.get("cursor", ["first"])[0]
            shorts = query.get("media") == ["SHORT_VIDEO"]
            key = ("shorts" if shorts else "posts", cursor)
            requests.append(key)
            if requests.count(key) == 1:
                return fixture.fulfill(route, {}, 503)
            item = post if cursor == "first" else {**post, "id": IDENTITY["owner"]}
            if shorts:
                item = {**item, "video": {
                    "url": "/api/v1/feed/videos/" + item["id"],
                    "mimeType": "video/mp4", "durationMs": 14000,
                }}
            return fixture.fulfill(route, {
                "items": [item], "nextCursor": "p2" if cursor == "first" else None,
            })
        return fixture.route(route)

    context = browser.new_context(viewport={"width": 390, "height": 800}, reduced_motion="reduce")
    context.route("**/*", handler)
    context.route_web_socket("**/*", lambda ws: ws.close())
    page = context.new_page()
    errors = []
    page.on("pageerror", lambda error: errors.append(type(error).__name__))
    loc = page.locator
    page.goto(ORIGIN + "/social/#lang-vi")
    login(page, "owner")
    with page.expect_response(lambda r: "authorId=" in r.url and r.status == 503):
        loc(".post-card .author-trigger").first.click()
    assert len(held) == 1
    fixture.fulfill(held.pop(), {"userId": uid, "displayName": "Mai Anh", "postCount": 2})
    content = loc("#author-profile-content")
    expected = ["profile"]
    for tab, selector in (("posts", ".author-post-card"), ("shorts", ".author-short-tile")):
        if tab == "shorts":
            loc("#author-tab-shorts").click()
        cards = content.locator(selector)
        for loaded, cursor in enumerate(("first", "p2")):
            expect(loc("#author-profile-content-status")).to_contain_text("Không tải")
            expect(cards).to_have_count(loaded)
            retry = content.get_by_role("button", name="Thử lại")
            expect(retry).to_be_enabled()
            retry.press("Enter")
            expect(cards).to_have_count(loaded + 1)
            expected.extend([(tab, cursor)] * 2)
            assert requests == expected, requests
            if not loaded:
                content.get_by_role("button", name="Tải thêm").click()
        expect(loc("#author-profile-more")).to_be_hidden()
    assert not errors, errors
    context.close()


if __name__ == "__main__":
    with sync_playwright() as pw:
        chrome = pw.chromium.launch(channel="chrome")
        check_profile(chrome)
        chrome.close()

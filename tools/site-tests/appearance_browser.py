"""Local Chrome fixture. No live accounts or writes."""
from datetime import datetime, timezone
from pathlib import Path
import os
from urllib.parse import urlsplit

from playwright.sync_api import expect, sync_playwright

from home_browser import HomeFixture
from social_notes_browser_smoke import API, IDENTITY, ORIGIN, SITE, instant, login, sign_out_via_account


class Fixture(HomeFixture):
    def __init__(self):
        super().__init__()
        self.profile["displayName"] = "Minh An"
        self.cover = "/api/v1/files/avatars/" + IDENTITY["owner"] + ".jpg"
        self.writes = []
        self.wall = {}
        self.saves = 0
        self.failed_upload = True
        self.fail_cover_read = False
        self.links = None
        self.hold_comment_post = False
        self.held_comment = None
        self.posted_comments = 0

    def route(self, route):
        req = route.request
        path = urlsplit(req.url).path.removeprefix(API)
        if path == "/account/wallpaper":
            if req.method == "PUT":
                data = req.post_data_json
                if data.get("revision") != self.wall.get("revision"):
                    return self.fulfill(route, {"error": {"code": "SOCIAL_SETTINGS_CONFLICT"}}, 409)
                self.saves += 1
                assert not data.get("photo") or data["photo"].startswith("/9j/")
                self.wall = dict(data, revision=str(self.saves)) if data.get("photo") or data.get("preset") else {"revision": str(self.saves)}
            return self.fulfill(route, self.wall)
        if path == "/account/identities":
            if self.links is not None:
                return self.fulfill(route, {"identities": []})
            self.links = route
            return
        if path == "/chat/friends/overview":
            return self.fulfill(route, {"friends": [{"userId": IDENTITY["friend"], "displayName": "Quyên Ngọc"}],
                                        "suggestions": [], "incoming": [], "outgoing": []})
        if path == self.cover:
            if self.fail_cover_read:
                return route.fulfill(status=503)
            return route.fulfill(path=str(SITE / "assets/inbox-dark.webp"), content_type="image/webp")
        if path in ("/account/cover", "/account/avatar"):
            self.writes.append((req.method, path))
            if req.method == "DELETE":
                self.profile.pop("coverUrl", None)
                return route.fulfill(status=204)
            assert b"image/jpeg" in req.post_data_buffer
            if self.failed_upload:
                self.failed_upload = False
                return self.fulfill(route, {}, 503)
            key = "avatarUrl" if path.endswith("avatar") else "coverUrl"
            self.profile[key] = self.cover
            return self.fulfill(route, {key: self.cover})
        if path == "/authors/" + IDENTITY["owner"]:
            return self.fulfill(route, {"userId": IDENTITY["owner"], "displayName": "Minh An",
                                        "coverUrl": self.profile.get("coverUrl"), "postCount": 1})
        if path.startswith("/comments/") and "/reactions/" in path:
            from urllib.parse import unquote
            emoji = unquote(path.split("/")[-1])
            assert emoji in ("👍", "😂") and req.method in ("PUT", "DELETE")
            return self.fulfill(route, {"reactions": [] if req.method == "DELETE" else
                                        [{"emoji": emoji, "count": 1, "mine": True}]})
        if path.endswith("/comments"):
            def item(name, body, mine):
                return {"id": name, "author": {"id": IDENTITY["owner" if mine else "friend"],
                                                "displayName": name}, "mine": mine, "body": body,
                        "createdAt": instant(datetime.now(timezone.utc))}
            if req.method == "POST":
                posted = item("An", req.post_data_json["body"], True)
                self.posted_comments += 1
                posted["id"] = "posted-" + str(self.posted_comments)
                assert req.post_data_json["parentCommentId"] == "Minh An"
                posted.update(parentCommentId="Minh An", parentAuthorName="Minh An")
                if self.hold_comment_post:
                    self.hold_comment_post = False
                    self.held_comment = (route, posted)
                    return
                return self.fulfill(route, posted, 201)
            return self.fulfill(route, {"items": [item("Minh An", "Hẹn mọi người lúc 9 giờ nhé!", True),
                                                   item("Quyên Ngọc", "Hẹn gặp bạn ☕", False)]})
        return super().route(route)


def check(browser, width, lang, theme, scale):
    fixture = Fixture()
    context = browser.new_context(viewport={"width": width, "height": 900}, reduced_motion="reduce")
    context.route("**/*", fixture.route)
    context.route_web_socket("**/*", lambda ws: ws.close())
    if theme == "light":
        context.add_init_script("localStorage.setItem('social.theme','dark')")
    else:
        context.add_init_script(f"localStorage.setItem('social.theme.v2', '{theme}')")
    page = context.new_page()
    page.set_default_timeout(6000)
    errors = []
    page.on("pageerror", lambda error: errors.append(error.name))
    loc = page.locator

    def wallpaper_icon(selector):
        icon = loc(selector + " .wallpaper-icon")
        expect(icon).to_be_visible()
        expect(icon).to_have_attribute("aria-hidden", "true")
        assert icon.evaluate("el => el.getBBox().width >= 16 && el.getBoundingClientRect().width >= 18")

    def audit(selector, name):
        view = loc(selector)
        if out := os.getenv("HOME_QA_DIR"):
            view.screenshot(path=Path(out) / f"{name}-{width}-{scale}.png")
        assert view.evaluate("el => el.scrollWidth <= el.clientWidth + 1"), name
        assert page.evaluate("document.documentElement.scrollWidth <= innerWidth + 1")

    page.goto(ORIGIN + "/social/#lang-" + lang)
    login(page, "owner")
    page.evaluate("size => document.documentElement.style.fontSize = size + '%'", scale)
    loc('[data-action="comments"]').first.click()
    expect(loc(".comment-card")).to_have_count(2)
    field = loc(".comment-input")
    assert field.evaluate("el => el.rows === 1 && el.labels[0].textContent.length > 0")
    expect(loc(".comment-send")).to_have_accessible_name("Gửi bình luận" if lang == "vi" else "Send comment")
    field.focus()
    if width <= 860:
        expect(loc("#header-nav-tabs")).to_be_hidden()
    audit(".comments-region", "comments")
    like = loc('[data-action="like-comment"]').first
    like.click()
    expect(like).to_have_attribute("aria-pressed", "true")
    like.click()
    expect(like).to_have_attribute("aria-pressed", "false")
    if width > 860:
        like.hover()
        expect(loc(".reaction-emoji-option").first).to_be_visible()
        loc(".reaction-emoji-option").nth(2).click()
        expect(like).to_contain_text("😂")
    field.fill("Bình luận mới")
    reply = loc('[data-action="reply-comment"]').first
    reply.click()
    expect(field).to_be_focused()
    loc('[data-action="cancel-reply"]').click()
    expect(field).to_have_value("Bình luận mới")
    reply.click()
    field.press("Enter")
    expect(field).to_have_value("Bình luận mới\n")
    field.press("Control+Enter")
    expect(loc(".comment-card")).to_have_count(3)
    expect(loc(".comment-parent").last).to_contain_text("Minh An")
    expect(loc(".comment-reply-draft")).to_be_hidden()
    audit(".comments-region", "replied")
    expect(field).to_have_value("")
    # While a comment POST is pending, Reply and Cancel reply must be inert
    # controls rather than buttons that silently ignore clicks.
    reply.click()
    fixture.hold_comment_post = True
    field.fill("Đang gửi bình luận")
    loc(".comment-send").click()
    expect(loc(".comment-send")).to_be_disabled()
    expect(reply).to_be_disabled()
    expect(loc('[data-action="cancel-reply"]')).to_be_disabled()
    for _ in range(50):
        if fixture.held_comment is not None:
            break
        page.wait_for_timeout(50)
    assert fixture.held_comment is not None
    held_route, held_posted = fixture.held_comment
    fixture.held_comment = None
    fixture.fulfill(held_route, held_posted, 201)
    expect(loc(".comment-card")).to_have_count(4)
    expect(loc(".comment-reply-draft")).to_be_hidden()
    expect(field).to_have_value("")
    expect(reply).to_be_enabled()
    loc("#home-all").click()
    loc("#chat-friends-search").fill("quyen")
    expect(loc(".friend-row")).to_be_visible()
    loc("#chat-friends-search").fill("none")
    expect(loc(".friend-row")).to_be_hidden()
    loc("#chat-friends-close").click()
    loc("#session-user-pill").click()
    expect(loc("#account-dialog-body")).to_be_visible()
    fixture.fulfill(fixture.links, {}, 503)
    expect(loc("#identities-retry")).to_be_visible()
    expect(loc("#account-google-row")).to_be_hidden()
    loc("#account-profile-bio").fill("Giữ bản nháp")
    wallpaper_icon("#account-background")
    expect(loc("#account-background")).to_have_accessible_name("Hình nền Social" if lang == "vi" else "Social wallpaper")
    loc("#account-background").click()
    wallpaper_icon("#look-dialog header")
    loc('#look-presets [data-preset="mint"]').click()
    audit("#look-dialog", "wallpaper")
    loc("#look-close").click()
    expect(loc("#personal-wallpaper")).to_be_hidden()
    loc("#account-background").click()
    loc('#look-presets [data-preset="ocean"]').click()
    loc("#look-save").click()
    expect(loc("#personal-wallpaper")).to_have_attribute("data-preset", "ocean")
    assert not fixture.writes
    loc("#cover-open").click()
    expect(loc("#look-dialog header .wallpaper-icon")).to_be_hidden()
    loc("#look-file").set_input_files({"name": "bad.png", "mimeType": "image/png", "buffer": b"bad"})
    expect(loc("#look-status")).not_to_be_empty()
    expect(loc("#look-save")).to_be_disabled()
    loc("#look-file").set_input_files(SITE / "assets/inbox-dark.webp")
    expect(loc("#look-preview img")).to_be_visible()
    loc("#look-position").press("ArrowRight")
    loc("#look-save").click()
    expect(loc("#look-status")).not_to_be_empty()
    expect(loc("#account-cover img")).to_be_hidden()
    loc("#look-save").click()
    expect(loc("#account-cover img")).to_be_visible()
    expect(loc("#account-profile-bio")).to_have_value("Giữ bản nháp")
    loc("#account-dialog").evaluate("d => d.scrollTop=0")
    audit("#account-dialog", "account")
    loc("#avatar-open").click()
    loc("#look-file").set_input_files(SITE / "assets/inbox-dark.webp")
    loc("#look-save").click()
    expect(loc("#account-dialog-avatar img")).to_be_visible()
    loc("#public-preview").click()
    expect(loc("#author-cover img")).to_be_visible()
    assert "@example.test" not in loc("#author-dialog").inner_text()
    loc("#author-dialog-close").click()
    # An unavailable CDN preview must never take away the ability to remove a public image.
    loc("#account-dialog-close").click()
    sign_out_via_account(page)
    login(page, "owner")
    fixture.fail_cover_read = True
    with page.expect_response(lambda r: r.url.endswith(fixture.cover) and r.status == 503):
        loc("#session-user-pill").click()
    expect(loc("#account-cover img")).to_be_hidden()
    loc("#cover-open").click()
    expect(loc("#look-reset")).to_be_visible()
    loc("#look-reset").click()
    expect(loc("#look-status")).to_have_text(
        "Ảnh bìa sẽ được gỡ khỏi hồ sơ công khai. Hình nền cá nhân vẫn giữ nguyên." if lang == "vi"
        else "Your cover will be removed from your public profile. Your personal wallpaper will stay the same.")
    loc("#look-close").click()
    assert fixture.profile["coverUrl"] == fixture.cover and len(fixture.writes) == 3
    loc("#cover-open").click()
    expect(loc("#look-status")).to_be_empty()
    loc("#look-reset").click()
    loc("#look-save").click()
    expect(loc("#account-cover img")).to_be_hidden()
    expect(loc("#personal-wallpaper")).to_have_attribute("data-preset", "ocean")
    assert fixture.writes == [("POST", "/account/cover")] * 2 + [("POST", "/account/avatar"), ("DELETE", "/account/cover")]
    loc("#account-dialog-close").click()
    sign_out_via_account(page)
    expect(loc("#personal-wallpaper")).to_be_hidden()
    login(page, "friend")
    expect(loc("#personal-wallpaper")).to_be_hidden()
    sign_out_via_account(page)
    login(page, "owner")
    expect(loc("#personal-wallpaper")).to_have_attribute("data-preset", "ocean")
    loc("#settings-trigger").click()
    wallpaper_icon("#background-open")
    loc("#background-open").click()
    loc("#look-reset").click()
    expect(loc("#look-status")).to_have_text(
        "Lưu để trở về nền mặc định." if lang == "vi" else "Save to restore the default background.")
    loc("#look-save").click()
    expect(loc("#personal-wallpaper")).to_be_hidden()
    assert fixture.saves == 0
    def open_wall():
        loc("#session-user-pill").click()
        loc("#account-background").click()
        expect(loc("#look-sync")).to_be_enabled()
    open_wall()
    expect(loc("#look-sync")).not_to_be_checked()
    # Corrupt bytes with a valid PNG MIME type must end decoding and leave the
    # sync control usable, without enabling a save for the failed draft.
    loc("#look-file").set_input_files({"name": "bad.png", "mimeType": "image/png", "buffer": b"bad"})
    expect(loc("#look-status")).to_have_text(
        "Ảnh không hợp lệ hoặc quá lớn. Hãy chọn ảnh khác." if lang == "vi"
        else "Invalid or oversized image. Choose another photo.")
    expect(loc("#look-sync")).to_be_enabled()
    expect(loc("#look-save")).to_be_disabled()
    loc('#look-presets [data-preset="mint"]').click()
    loc("#look-sync").check()
    audit("#look-dialog", "sync")
    loc("#look-save").click()
    expect(loc("#personal-wallpaper")).to_have_attribute("data-preset", "mint")
    assert fixture.wall["preset"] == "mint"
    loc("#account-background").click()
    expect(loc("#look-sync")).to_be_checked()
    fixture.wall = {"revision": "new", "preset": "peach"}
    loc('#look-presets [data-preset="dune"]').click()
    loc("#look-save").click()
    expect(loc("#look-status")).to_contain_text("thiết bị khác" if lang == "vi" else "elsewhere")
    expect(loc("#look-save")).to_be_disabled()
    loc("#look-close").click()
    loc("#account-background").click()
    expect(loc("#look-preview")).to_have_attribute("data-preset", "peach")
    loc("#look-file").set_input_files(SITE / "assets/inbox-dark.webp")
    loc("#look-save").click()
    expect(loc("#personal-wallpaper img")).to_be_visible()
    assert fixture.wall["photo"]
    loc("#account-background").click()
    loc("#look-sync").uncheck()
    loc("#look-save").click()
    expect(loc("#look-dialog")).to_be_hidden()
    assert fixture.wall == {"revision": "3"} and fixture.saves == 3
    expect(loc("#personal-wallpaper img")).to_be_visible()
    assert not errors, errors
    context.unroute_all(behavior="wait")
    context.close()
    print("PASS", width, lang, theme, scale, flush=True)


if __name__ == "__main__":
    with sync_playwright() as pw:
        chrome = pw.chromium.launch(channel="chrome")
        for case in [(1360, "vi", "dark", 100), (390, "en", "light", 100), (320, "vi", "dark", 200)]:
            check(chrome, *case)
        chrome.close()

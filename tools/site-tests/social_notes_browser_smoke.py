"""Exercise the real Social frontend in Chromium against an in-memory Notes fixture.

Run from the worktree with the Python Playwright package and Chromium installed:
    python tools/site-tests/social_notes_browser_smoke.py
"""

import argparse
import json
import re
from datetime import datetime, timedelta, timezone
from mimetypes import guess_type
from pathlib import Path
from urllib.parse import urlsplit
from uuid import UUID, uuid4

from playwright.sync_api import Error, expect, sync_playwright


SITE = Path(__file__).resolve().parents[2] / "site"
ORIGIN = "http://127.0.0.1:19824"
API = "/api/social/v1"
NAME = {"owner": "An", "friend": "Bình", "close": "Chi", "stranger": "Dung"}
IDENTITY = {role: str(UUID(int=number)) for number, role in enumerate(NAME, 1)}
MUTUAL_FRIENDS = {"friend", "close"}
ORIGINAL_NOTE = "<b>Đọc dưới dạng chữ</b>"
PRIVATE_NOTE = "Chỉ chia sẻ với Bạn thân"
PUBLIC_POST = "Separate public post"


def instant(value):
    return value.isoformat(timespec="milliseconds").replace("+00:00", "Z")


class NotesFixture:
    def __init__(self):
        self.note = None
        self.selected = set()
        self.mutual = set(MUTUAL_FRIENDS)
        self.messages = {}
        self.reply_ids = []
        self.reads = []
        self.fail_owner_load = True
        self.fail_ack = False
        self.notes_enabled = True
        self.defer_role = None
        self.pending = None
        self.close_short_expiry = False

    def visible(self, actor, now):
        return (
            self.note is not None
            and self.note["deadline"] > now
            and actor != "owner"
            and (self.note["audience"] == "EVERYONE" or (actor in self.mutual
                and (self.note["audience"] == "FRIENDS" or actor in self.selected)))
        )

    def snapshot(self, actor):
        now = datetime.now(timezone.utc)
        active = self.note is not None and self.note["deadline"] > now
        own = None
        peers = []
        if active:
            row = {key: value for key, value in self.note.items() if key != "deadline"}
            row["expiresAt"] = instant(self.note["deadline"])
            if actor == "owner":
                own = row
            if self.visible(actor, now):
                row.pop("audience")
                row.pop("revision")
                row["canReply"] = actor in self.mutual
                if actor == "close" and self.close_short_expiry:
                    row["expiresAt"] = instant(now + timedelta(seconds=4))
                peers.append(row)
        return {"serverNow": instant(now), "own": own, "notes": peers}

    @staticmethod
    def fulfill(route, data, status=200):
        route.fulfill(status=status, json=data, headers={"Cache-Control": "private, no-store"})

    def route(self, route):
        request = route.request
        location = urlsplit(request.url)
        if location.netloc != urlsplit(ORIGIN).netloc:
            route.abort()
            return
        path = location.path
        if not path.startswith(API + "/"):
            if path == "/social/":
                path = "/social/index.html"
            file = SITE / path.removeprefix("/")
            if file.is_file():
                route.fulfill(path=str(file), content_type=guess_type(str(file))[0] or "text/plain")
            else:
                route.fulfill(status=404)
            return

        suffix = path.removeprefix(API)
        if suffix == "/config":
            self.fulfill(route, {"webEnabled": True, "videoUploadsEnabled": True})
            return
        if suffix == "/session/restore":
            route.fulfill(status=204)
            return
        if suffix == "/session/login":
            role = request.post_data_json["identifier"]
            self.fulfill(route, {
                "accessToken": role, "refreshToken": role + "-refresh",
                "accessTokenExpiresIn": 300,
                "user": {"userId": IDENTITY[role], "displayName": NAME[role]},
            })
            return
        actor = request.headers.get("authorization", "").removeprefix("Bearer ")
        if actor not in NAME:
            self.fulfill(route, {"error": {"code": "UNAUTHENTICATED"}}, 401)
            return
        if suffix == "/session/logout":
            route.fulfill(status=204)
            return
        if suffix == "/account/me":
            self.fulfill(route, {
                "id": IDENTITY[actor], "displayName": NAME[actor], "email": None, "emailVerified": False,
                "phone": None, "passwordSet": True, "bio": "",
            })
            return
        if suffix == "/account/identities":
            self.fulfill(route, {"identities": []})
            return
        if suffix == "/posts":
            self.fulfill(route, {"items": [{
                "id": "c3b077cc-04a5-45ab-91c6-ae90865aeb7c", "body": PUBLIC_POST,
                "author": {"userId": IDENTITY["stranger"], "displayName": NAME["stranger"]},
                "createdAt": instant(datetime.now(timezone.utc)), "reactions": [], "commentCount": 0,
            }], "nextCursor": None})
            return
        if not self.notes_enabled:
            self.fulfill(route, {"error": {"code": "NOTES_DISABLED"}}, 404)
            return
        if suffix == "/notes":
            self.reads.append(actor)
            if actor == "owner" and self.fail_owner_load:
                self.fail_owner_load = False
                self.fulfill(route, {}, 503)
            elif actor == self.defer_role:
                self.defer_role = None
                self.pending = (route, self.snapshot(actor))
            else:
                self.fulfill(route, self.snapshot(actor))
            return
        if suffix == "/notes/me" and request.method == "PUT":
            draft = request.post_data_json
            if self.note is None:
                assert draft["noteId"] is None
                self.note = {
                    "id": str(uuid4()), "authorId": IDENTITY["owner"], "displayName": NAME["owner"],
                    "deadline": datetime.now(timezone.utc) + timedelta(hours=24), "revision": 1,
                }
            else:
                assert draft["noteId"] == self.note["id"]
                assert draft["expectedRevision"] == self.note["revision"]
                self.note["revision"] += 1
            self.note.update(text=draft["text"], audience=draft["audience"])
            if self.note.get("imageUrl"):
                self.note["imageUrl"] = f"/api/v1/notes/{self.note['id']}/image?v={self.note['revision']}"
            self.fulfill(route, self.snapshot(actor)["own"])
            return
        if (request.method == "GET" and self.note
                and suffix == f"/notes/{self.note['id']}/image"):
            allowed = actor == "owner" or self.visible(actor, datetime.now(timezone.utc))
            if not self.note.get("imageUrl") or not allowed:
                self.fulfill(route, {"error": {"code": "NOTE_UNAVAILABLE"}}, 404)
            else:
                route.fulfill(path=str(SITE / "assets/chat-dark.webp"), content_type="image/webp")
            return
        if suffix.endswith("/reply"):
            draft = request.post_data_json
            if (actor not in self.mutual or not self.visible(actor, datetime.now(timezone.utc))
                    or suffix != "/notes/" + self.note["id"] + "/reply"):
                self.fulfill(route, {"error": {"code": "NOTE_UNAVAILABLE"}}, 404)
                return
            message_id = draft["clientMessageId"]
            self.reply_ids.append(message_id)
            response = self.messages.setdefault(message_id, {
                "conversationId": str(uuid4()), "messageId": str(uuid4()), "text": draft["text"],
            })
            if self.fail_ack:
                self.fail_ack = False
                self.fulfill(route, {}, 502)
            else:
                self.fulfill(route, {key: response[key] for key in ("conversationId", "messageId")})
            return
        if request.method == "DELETE" and self.note and suffix == "/notes/" + self.note["id"]:
            self.note = None
            route.fulfill(status=204)
            return
        self.fulfill(route, {"error": {"code": "NOT_FOUND"}}, 404)


def new_page(browser, fixture, width, lang="vi", scheme="light"):
    context = browser.new_context(viewport={"width": width, "height": 960}, color_scheme=scheme)
    context.route("**/*", fixture.route)
    page = context.new_page()
    page.set_default_timeout(6500)
    page.goto(ORIGIN + "/social/" + ("#lang-en" if lang == "en" else ""))
    expect(page.locator("#login-form")).to_be_visible()
    expect(page.locator("#notes-panel")).to_be_hidden()
    return page


def login(page, role):
    page.locator("#login-identifier").fill(role)
    page.locator("#login-password").fill("local fixture")
    page.locator("#login-button").click()
    expect(page.locator("#session-panel")).to_be_visible()
    expect(page.get_by_text(PUBLIC_POST, exact=True)).to_be_visible()


def sign_out_via_account(page):
    """Sign out through the Account dialog + confirm step (works at every width)."""
    page.locator("#session-user-pill").click()
    expect(page.locator("#account-dialog-body")).to_be_visible()
    page.locator("#account-logout-button").click()
    expect(page.locator("#confirm-dialog")).to_be_visible()
    page.locator("#confirm-dialog-ok").click()
    expect(page.locator("#signed-out-panel")).to_be_visible()


def foreground(page, visible):
    page.evaluate(
        """shown => {
            Object.defineProperty(document, 'hidden', { configurable: true, value: !shown });
            document.dispatchEvent(new Event('visibilitychange'));
        }""",
        visible,
    )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--channel", help="Optional Chromium channel, for example msedge")
    parser.add_argument("--evidence-dir", type=Path, help="Write synthetic UI screenshots and the receipt here")
    args = parser.parse_args()
    if args.evidence_dir:
        args.evidence_dir.mkdir(parents=True, exist_ok=True)
    fixture = NotesFixture()
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(channel=args.channel)
        owner = new_page(browser, fixture, 1366, "vi")
        assert fixture.reads == []
        login(owner, "owner")
        expect(owner.locator("#notes-retry")).to_be_visible()
        expect(owner.locator("#notes-compose")).to_be_disabled()
        owner.locator("#notes-retry").click()

        expect(owner.locator("#notes-compose")).to_be_enabled()
        owner.locator("#notes-compose").focus()
        owner.keyboard.press("Enter")
        editor = owner.locator("#note-dialog")
        note_input = editor.get_by_label("Nội dung ghi chú")
        expect(note_input).to_be_focused()
        expect(editor.locator("#note-audience")).to_have_value("FRIENDS")
        expect(editor.locator("#note-audience option")).to_have_text(["Mọi người", "Bạn bè", "Bạn thân"])
        expect(editor.locator("#note-audience-hint")).to_contain_text("danh bạ")
        note_input.fill("một\ndòng")
        expect(editor.locator("#note-submit")).to_be_disabled()
        expect(editor.get_by_text("Nhập ghi chú trên một dòng.")).to_be_visible()
        note_input.fill("👩🏽‍🚀" * 81)
        expect(editor.locator("#note-counter")).to_have_text("81 / 80")
        expect(editor.locator("#note-submit")).to_be_disabled()
        note_input.fill("👩🏽‍🚀" * 80)
        expect(editor.locator("#note-submit")).to_be_enabled()
        note_input.fill(ORIGINAL_NOTE)
        editor.get_by_role("button", name="Lưu ghi chú").click()
        expect(owner.locator("#notes-list")).to_contain_text(ORIGINAL_NOTE)
        expect(owner.locator("#notes-list b")).to_have_count(0)
        first_expiry = fixture.note["deadline"]
        first_id = fixture.note["id"]

        friend = new_page(browser, fixture, 1366, "en")
        close = new_page(browser, fixture, 320, "en", "dark")
        stranger = new_page(browser, fixture, 320, "vi")
        for page, role in ((friend, "friend"), (close, "close"), (stranger, "stranger")):
            login(page, role)
        expect(friend.locator("#notes-list")).to_contain_text(ORIGINAL_NOTE)
        expect(close.locator("#notes-list")).to_contain_text(ORIGINAL_NOTE)
        expect(stranger.locator("#notes-list button")).to_have_count(0)

        friend_note = friend.get_by_role("button", name="Reply privately to An", exact=False)
        expect(friend_note).to_have_accessible_name(re.compile(re.escape(ORIGINAL_NOTE)))
        time_left = friend_note.locator(".note-meta").inner_text()
        expect(friend_note).to_have_accessible_name(re.compile(re.escape(time_left)))
        friend_note.click()
        friend.locator("#note-input").fill("Keep this rejected draft")
        owner.locator("#notes-compose").click()
        owner.locator("#note-audience").select_option("EVERYONE")
        expect(owner.locator("#note-audience-hint")).to_contain_text("đã đăng nhập")
        owner.locator("#note-input").fill(PRIVATE_NOTE)
        owner.locator("#note-submit").click()
        expect(owner.locator("#notes-list")).to_contain_text(PRIVATE_NOTE)
        if args.evidence_dir:
            owner.locator("#notes-panel").screenshot(path=str(args.evidence_dir / "notes-desktop-vi-light.png"))
        assert fixture.note["deadline"] == first_expiry
        assert fixture.note["id"] == first_id
        stranger.locator("#refresh-button").click()
        stranger.get_by_role("button", name="Xem ghi chú của An", exact=False).click()
        expect(stranger.locator("#note-quote")).to_have_text(PRIVATE_NOTE)
        expect(stranger.locator("#note-submit")).to_be_hidden()
        expect(stranger.locator("#note-input")).to_be_hidden()
        fixture.mutual.remove("friend")
        friend.get_by_role("button", name="Send privately").click()
        expect(friend.locator("#note-dialog-status")).to_contain_text("no longer available")
        expect(friend.locator("#note-input")).to_have_value("Keep this rejected draft")
        expect(friend.locator("#note-quote")).to_be_empty()
        expect(friend.locator("#note-submit")).to_be_disabled()
        friend.keyboard.press("Escape")
        owner.locator("#notes-compose").click()
        owner.locator("#note-audience").select_option("FRIENDS")
        owner.locator("#note-submit").click()
        expect(owner.locator("#notes-status")).to_contain_text("đã được lưu")
        foreground(stranger, False)
        foreground(stranger, True)
        expect(stranger.locator("#note-quote")).to_be_empty()
        stranger.keyboard.press("Escape")
        friend.locator("#refresh-button").click()
        expect(friend.locator("#notes-list button")).to_have_count(0)
        assert fixture.messages == {}

        foreground(close, False)
        expect(close.locator("#notes-list")).to_be_empty()
        foreground(close, True)
        expect(close.locator("#notes-list")).to_contain_text(PRIVATE_NOTE)
        assert close.evaluate(
            "document.documentElement.scrollWidth <= document.documentElement.clientWidth"
        )
        card = close.get_by_role("button", name="Reply privately to An", exact=False)
        card.focus()
        close.keyboard.press("Enter")
        expect(close.get_by_role("dialog", name="Reply privately to An")).to_be_visible()
        expect(close.locator("#note-input")).to_be_focused()
        if args.evidence_dir:
            close.locator("#note-dialog").screenshot(path=str(args.evidence_dir / "notes-mobile-en-dark.png"))
        close.keyboard.press("Escape")
        expect(card).to_be_focused()

        card.click()
        close.locator("#note-input").fill("Safe idempotent reply")
        fixture.fail_ack = True
        close.locator("#note-submit").click()
        expect(close.locator("#note-dialog-status")).to_contain_text("Could not confirm delivery")
        expect(close.locator("#note-input")).to_have_value("Safe idempotent reply")
        close.locator("#note-submit").click()
        expect(close.locator("#notes-status")).to_contain_text("Sent in a private chat with An")
        assert len(fixture.reply_ids) == 2 and len(set(fixture.reply_ids)) == 1
        assert len(fixture.messages) == 1

        fixture.close_short_expiry = True
        close.clock.install()
        close.locator("#refresh-button").click()
        expect(close.locator(".note-meta")).to_have_text("1h left")
        card.click()
        close.locator("#note-input").fill("Draft through expiry")
        close.clock.fast_forward(5000)
        expect(close.locator("#notes-list button")).to_have_count(0)
        expect(close.locator("#note-quote")).to_be_empty()
        expect(close.locator("#note-submit")).to_be_disabled()
        expect(close.locator("#note-input")).to_have_value("Draft through expiry")
        close.keyboard.press("Escape")
        expect(close.locator("#note-dialog")).to_be_hidden()

        fixture.defer_role = "owner"
        with owner.expect_request_finished(lambda request: urlsplit(request.url).path == API + "/posts"):
            owner.locator("#refresh-button").click()
        assert fixture.pending is not None
        owner.locator("#logout-button").click()
        expect(owner.locator("#confirm-dialog")).to_be_visible()
        owner.locator("#confirm-dialog-ok").click()
        expect(owner.locator("#notes-panel")).to_be_hidden()
        expect(owner.locator("#notes-list")).to_be_empty()
        login(owner, "stranger")
        try:
            fixture.fulfill(*fixture.pending)
        except Error:
            pass  # The former account's read was already aborted.
        expect(owner.locator("#notes-list button")).to_have_count(0)
        assert owner.evaluate(
            """() => !JSON.stringify({...localStorage, ...sessionStorage}).includes(
                'Chỉ chia sẻ với Bạn thân')"""
        )
        owner.locator("#logout-button").click()
        expect(owner.locator("#confirm-dialog")).to_be_visible()
        owner.locator("#confirm-dialog-ok").click()
        expect(owner.locator("#signed-out-panel")).to_be_visible()
        login(owner, "owner")
        fixture.note["audience"] = "CLOSE_FRIENDS"
        fixture.selected.add("close")
        with owner.expect_response(lambda reply: urlsplit(reply.url).path == API + "/notes"):
            owner.locator("#refresh-button").click()
        expect(owner.locator(".note-meta")).to_contain_text("Bạn thân")
        owner.locator("#notes-compose").click()
        expect(owner.locator("#note-audience")).to_have_value("CLOSE_FRIENDS")
        expect(owner.locator("#note-audience-hint")).to_contain_text("ứng dụng NexaChat")
        expect(owner.locator("#note-submit")).to_be_enabled()
        owner.keyboard.press("Escape")
        expect(owner.locator("#note-dialog")).to_be_hidden()

        # Photo note: authenticated rail background and peer detail card.
        fixture.note["imageUrl"] = f"/api/v1/notes/{fixture.note['id']}/image?v={fixture.note['revision']}"
        with owner.expect_response(lambda reply: urlsplit(reply.url).path == API + "/notes"):
            owner.locator("#refresh-button").click()
        owner.locator("#notes-list .note-card-own.has-photo").scroll_into_view_if_needed()
        expect(owner.locator("#notes-list .note-card-own.has-photo img.note-photo")).to_have_attribute(
            "src", re.compile(r"^blob:")
        )
        fixture.close_short_expiry = False
        close.locator("#refresh-button").click()
        peer_photo = close.locator("#notes-list .note-card.has-photo")
        expect(peer_photo).to_have_count(1)
        peer_photo.scroll_into_view_if_needed()
        expect(peer_photo.locator("img.note-photo")).to_have_attribute("src", re.compile(r"^blob:"))
        peer_photo.click()
        expect(close.locator("#note-quote.has-photo img.note-photo")).to_have_attribute(
            "src", re.compile(r"^blob:")
        )
        expect(close.locator("#note-quote")).to_contain_text(PRIVATE_NOTE)
        close.keyboard.press("Escape")
        expect(close.locator("#note-dialog")).to_be_hidden()

        owner.locator("#notes-compose").click()
        expect(owner.locator("#note-audience")).to_have_value("CLOSE_FRIENDS")
        owner.locator("#note-remove").click()
        expect(owner.locator("#confirm-dialog")).to_be_visible()
        owner.locator("#confirm-dialog-ok").click()
        expect(owner.locator("#notes-list button")).to_have_count(0)
        assert fixture.note is None

        fixture.notes_enabled = False
        owner.locator("#refresh-button").click()
        expect(owner.locator("#notes-panel")).to_be_hidden()
        expect(owner.get_by_text(PUBLIC_POST, exact=True)).to_be_visible()
        browser.close()

    result = {
        "status": "PASS", "engine": "Chromium", "channel": args.channel, "widths": [320, 1366],
        "themes": ["light", "dark"], "locales": ["vi", "en"], "actors": list(NAME),
        "asserted": ["same-origin authenticated load and retry", "80 graphemes and one line",
                     "everyone, friends and close friends", "close-friends audience preserved in composer",
                     "photo note rail and detail backgrounds", "preserved edit expiry", "stale reply denial",
                     "keyboard and focus restoration", "same UUID retry", "timer expiry",
                     "foreground refresh", "session teardown", "remove and disabled gate"],
    }
    print(json.dumps(result, ensure_ascii=False))
    if args.evidence_dir:
        (args.evidence_dir / "chromium-notes.json").write_text(
            json.dumps(result, indent=2, ensure_ascii=False) + "\n", encoding="utf-8"
        )


if __name__ == "__main__":
    main()

"""Idle prefetch + STOMP-aware foreground polling guard (WEB-P1-1, WEB-P1-5).

Run from the worktree with Python Playwright and installed Chrome:
    python -B tools/site-tests/web_prefetch_poll_browser.py --channel chrome

The fixture serves the real site on the production origin (so the STOMP client
resolves its production URL) and mocks the API plus a minimal live STOMP
endpoint through Playwright routing. It asserts:
  1. after login + 6 s idle, no Chat module (social-chat.js, social-call.js,
     group-call.js, social-ask.js, chat/*) is requested and no
     /chat/conversations or /chat/contacts API call fires, while the smaller
     features (notes, shorts, account, authors, reports, bots) still warm;
  2. hovering #nav-tab-chat starts loading social-chat.js without fetching the
     inbox; clicking opens the inbox, renders rows and fires the APIs;
  3. with STOMP live and the feed foregrounded, a 65 s idle window issues at
     most 2 API requests (alternating friends/notes) and never re-fetches
     conversations/contacts/unread-count.
"""
import argparse
import json
import re
from datetime import datetime, timezone
from mimetypes import guess_type
from pathlib import Path
from urllib.parse import urlsplit
from uuid import UUID

from playwright.sync_api import expect, sync_playwright

SITE = Path(__file__).resolve().parents[2] / "site"
ORIGIN = "https://nexachat.io.vn"
API = "/api/social/v1"
ME = str(UUID(int=1))
PEER = str(UUID(int=300))
POST_ID = "c3b077cc-04a5-45ab-91c6-ae90865aeb7c"
CONV_ID = str(UUID(int=2000))


def instant():
    return datetime.now(timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")


def stomp_socket(ws):
    """Minimal STOMP-over-WebSocket endpoint: CONNECTED + heartbeat echoes."""
    def on_message(message):
        text = message if isinstance(message, str) else message.decode("utf-8", "replace")
        if text.startswith("CONNECT"):
            ws.send("CONNECTED\nversion:1.2\nheart-beat:0,0\n\n\x00")
        elif not text.strip():
            ws.send("\n")
    ws.on_message(on_message)


class PollFixture:
    def __init__(self):
        self.signed_in = False
        self.api = []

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
        if suffix != "/session/restore":
            self.api.append({"method": request.method, "path": suffix})
        if suffix == "/config":
            return self.fulfill(route, {"webEnabled": True, "videoUploadsEnabled": True})
        if suffix == "/session/login":
            self.signed_in = True
            return self.fulfill(route, {
                "accessToken": "owner", "refreshToken": "owner-refresh", "accessTokenExpiresIn": 300,
                "user": {"userId": ME, "displayName": "Minh Anh"},
            })
        if suffix == "/session/restore":
            route.fulfill(status=204)
            return
        if suffix == "/session/logout":
            self.signed_in = False
            route.fulfill(status=204)
            return
        if suffix == "/posts":
            return self.fulfill(route, {"items": [{
                "id": POST_ID,
                "body": "Idle prefetch fixture post",
                "author": {"userId": PEER, "displayName": "Lan Nguyen", "avatarUrl": None},
                "createdAt": instant(), "reactions": [], "commentCount": 0,
            }], "nextCursor": None})
        if suffix == "/notes":
            return self.fulfill(route, {"serverNow": instant(), "own": None, "notes": []})
        if suffix == "/chat/friends/active":
            return self.fulfill(route, {
                "online": [{"userId": PEER, "displayName": "Lan Nguyen", "avatarUrl": None}],
                "offline": [], "incomingCount": 0,
            })
        if suffix == "/activity/unread-count":
            return self.fulfill(route, {"count": 0})
        if suffix.startswith("/activity"):
            return self.fulfill(route, {"items": [], "unreadCount": 0, "nextCursor": None})
        if suffix == "/chat/conversations":
            return self.fulfill(route, [{
                "id": CONV_ID, "type": "DIRECT",
                "members": [{"userId": ME, "displayName": "Minh Anh"}, {"userId": PEER, "displayName": "Lan Nguyen"}],
                "unreadCount": 3, "pinned": False,
                "peerPresence": {"online": True, "lastSeenAt": instant()},
                "lastMessage": {"seq": 1, "createdAt": instant(), "type": "TEXT", "contentSnippet": "Xin chào", "senderId": PEER},
            }])
        if suffix.startswith("/chat/contacts"):
            return self.fulfill(route, [])
        if suffix == "/chat/sync":
            return self.fulfill(route, {"deltas": [], "serverTime": instant()})
        if suffix.endswith("/pins") or suffix.endswith("/messages"):
            return self.fulfill(route, {"items": [], "hasMore": False, "nextBeforeSeq": None})
        if suffix == "/account/me":
            return self.fulfill(route, {
                "id": ME, "displayName": "Minh Anh", "email": None, "emailVerified": False,
                "phone": None, "passwordSet": True, "bio": "",
            })
        if suffix == "/account/identities":
            return self.fulfill(route, {"identities": []})
        if request.method == "GET":
            return self.fulfill(route, {})
        route.fulfill(status=204)


def exercise(browser, idle_seconds):
    fixture = PollFixture()
    context = browser.new_context(viewport={"width": 1280, "height": 900})
    context.route("**/*", fixture.route)
    context.route_web_socket("**/*", stomp_socket)
    page = context.new_page()
    page.set_default_timeout(15000)
    requests = []
    errors = []
    page.on("request", lambda req: requests.append(urlsplit(req.url).path))
    page.on("pageerror", lambda exc: errors.append(str(exc)[:200]))
    page.on("console", lambda msg: errors.append(msg.text[:200]) if msg.type == "error" else None)

    page.goto(ORIGIN + "/social/#lang-vi", wait_until="load")
    expect(page.locator("#login-form")).to_be_visible()
    page.locator("#login-identifier").fill("owner")
    page.locator("#login-password").fill("local fixture")
    start = len(requests)
    page.locator("#login-button").click()
    expect(page.locator(".post-card")).to_be_visible()
    expect(page.locator("#notes-panel")).to_be_visible()
    expect(page.locator("#home-online")).to_be_visible()

    # 1) Login + idle prefetch wave (6 s): Chat stays out, lightweight features warm.
    page.wait_for_timeout(6000)
    idle_paths = requests[start:]
    idle_norm = [re.sub(r"^/social/v/[0-9a-f]+", "", p) for p in idle_paths]
    idle_api = [p for p in idle_paths if p.startswith(API + "/")]
    chat_modules = [p for p in idle_norm if p in (
        "/social/social-chat.js", "/social/social-call.js", "/social/group-call.js", "/social/social-ask.js",
        "/social/chat/ui/thread.js", "/social/chat/ui/inbox.js", "/social/chat/sync/connection.js",
        "/social/social-stomp.js",
    )]
    chat_api = [p for p in idle_api if p in (API + "/chat/conversations", API + "/chat/contacts")]
    chat_contacts = [p for p in idle_api if p == API + "/chat/contacts"]
    chat_summary = [p for p in idle_api if p == API + "/chat/conversations"]
    assert not chat_modules, f"idle wave must not request Chat modules: {chat_modules}"
    assert not chat_contacts, f"idle wave must not fetch Chat contacts: {chat_contacts}"
    assert len(chat_summary) <= 1, f"only the lightweight unread summary may read conversations: {chat_summary}"
    expect(page.locator("#chat-unread-badge")).to_be_visible()
    expect(page.locator("#chat-unread-badge")).to_have_text("3")
    warmed = [p for p in idle_norm if p in (
        "/social/social-notes.js", "/social/social-short-videos.js", "/social/social-account.js",
        "/social/feed/author-dialog.js", "/social/feed/report-dialog.js", "/social/social-bots.js",
    )]
    assert len(warmed) == 6, f"lightweight idle features must still warm, got {warmed}"
    idle_js = [p for p in idle_norm if p.startswith("/social/") and p.endswith(".js")]
    idle_css = [p for p in idle_norm if p.endswith(".css")]

    # 2) Hover intent loads the Chat module without fetching; click hydrates it.
    api_before_hover = len(fixture.api)
    with page.expect_request(lambda req: urlsplit(req.url).path.endswith("/social-chat.js"), timeout=6000):
        page.hover("#nav-tab-chat")
    page.wait_for_timeout(700)
    pre_open_api = [r["path"] for r in fixture.api[api_before_hover:]
                    if r["path"] in ("/chat/conversations", "/chat/contacts")]
    assert not pre_open_api, f"hover intent must not fetch chat data before Chat opens: {pre_open_api}"
    with page.expect_request(lambda req: urlsplit(req.url).path == API + "/chat/conversations", timeout=8000):
        page.click("#nav-tab-chat")
    expect(page.locator("#messenger-workspace")).to_be_visible()
    expect(page.locator(".chat-inbox-row")).to_have_count(1)
    page.wait_for_function("() => document.getElementById('chat-sync-status')?.dataset.syncState === 'live'")
    assert any(r["path"] == "/chat/contacts" for r in fixture.api), "opening Chat loads contacts"
    page.click("#nav-tab-feed")
    expect(page.locator("#feed-panel")).to_be_visible()
    page.wait_for_timeout(2000)

    # 3) Foreground idle with STOMP live: <= 2 API calls, never the reconciled ones.
    fixture.api.clear()
    page.wait_for_timeout(int(idle_seconds * 1000))
    idle_window_api = list(fixture.api)
    assert len(idle_window_api) <= 2, f"{idle_seconds}s idle window made {len(idle_window_api)} API calls: {idle_window_api}"
    forbidden = [r for r in idle_window_api if r["path"] in (
        "/chat/conversations", "/chat/contacts", "/activity/unread-count",
    )]
    assert not forbidden, f"STOMP-live ticks must not REST-refetch inbox/activity: {forbidden}"
    assert all(r["path"] in ("/chat/friends/active", "/notes") for r in idle_window_api), idle_window_api
    assert not errors, errors
    context.close()
    return {
        "status": "PASS", "idleWave": {
            "js": len(idle_js), "css": len(idle_css), "api": len(idle_api),
            "warmedFeatures": [p.rsplit("/", 1)[-1] for p in warmed],
            "chatModules": chat_modules, "chatApi": chat_api,
        },
        "idleSeconds": idle_seconds,
        "idleWindowApi": idle_window_api,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--channel", default="chrome")
    parser.add_argument("--idle-seconds", type=float, default=65)
    args = parser.parse_args()
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(channel=args.channel)
        try:
            result = exercise(browser, args.idle_seconds)
        finally:
            browser.close()
    print(json.dumps(result, ensure_ascii=False))


if __name__ == "__main__":
    main()

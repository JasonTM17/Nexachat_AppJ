"""Local Chromium regression for chat resume, groups and friend notifications.

Run with python tools/site-tests/chat_continuity.py. Intercept all requests,
including WebSockets. No cookies, accounts or external services required.
"""
import argparse
from pathlib import Path
from urllib.parse import urlsplit

from playwright.sync_api import expect, sync_playwright

SITE = Path(__file__).resolve().parents[2] / "site"
ORIGIN = "https://chat.test"
ME = {"id": "11111111-1111-4111-8111-111111111111", "displayName": "Minh"}
PEERS = [{"userId": f"{n}2222222-2222-4222-8222-222222222222", "displayName": name}
         for n, name in enumerate(["Linh Nguyễn", "An Trần", "Minh Phạm"], 2)]
DIRECT = {"id": "55555555-5555-4555-8555-555555555555", "type": "DIRECT", "members": [PEERS[0]]}
GROUP = {"id": "66666666-6666-4666-8666-666666666666", "type": "GROUP", "members": PEERS[:2]}
STAMP = "2026-12-16T07:00:00Z"


def prepare_chat(context, page):
    sync_delta = {"conversationId": DIRECT["id"], "pinned": False, "archived": False}
    context.route_web_socket("**/*", lambda ws: ws.close())
    errors, created, changes = [], [], []
    page.on("pageerror", lambda exc: errors.append(str(exc)))
    page.set_default_timeout(6000)

    def respond(route):
        request = route.request
        url = urlsplit(request.url)
        path = url.path
        if url.hostname != "chat.test":
            route.abort()
            return
        if not path.startswith("/api/"):
            file = (SITE / path.lstrip("/") / ("index.html" if path.endswith("/") else "")).resolve()
            if SITE in file.parents and file.is_file():
                route.fulfill(path=str(file))
            else:
                route.abort()
            return
        key = path.removeprefix("/api/social/v1/")
        result = {
            "config": {"webEnabled": True, "videoUploadsEnabled": True},
            "session/restore": {"user": ME, "accessToken": "local", "refreshToken": "local", "accessTokenExpiresIn": 3600},
            "account/me": ME, "notes": {"serverNow": STAMP, "notes": [
                {"id": DIRECT["id"], "displayName": "Linh", "text": "Ghi chú thử nghiệm",
                 "expiresAt": "2026-12-16T08:00:00Z"}]},
            "activity/unread-count": {"count": 0 if changes else 1},
            "activity": {"items": [{"id": "invite", "kind": "FRIEND_REQUEST", "actorId": PEERS[2]["userId"],
                                    "actorName": PEERS[2]["displayName"], "createdAt": STAMP}], "unreadCount": 1},
            "posts": {"items": []}, "chat/contacts": PEERS[:2],
            "chat/users/search": PEERS[1:2],
            "chat/conversations": [DIRECT] + ([dict(GROUP, title=created[0]["title"])] if created else []),
            "chat/sync": {"deltas": [sync_delta]},
            "chat/friends/overview": {"suggestions": PEERS[:2], "friends": PEERS[2:] if changes else [],
                                      "incoming": [] if changes else PEERS[2:], "outgoing": []},
        }.get(key)
        if key.endswith("/messages"):
            result = {"items": [{"id": str(i), "seq": i, "type": "TEXT", "content": f"Tin nhắn {i}",
                                 "createdAt": STAMP, "senderId": PEERS[0]["userId"], "conversationId": DIRECT["id"]}
                                for i in range(1, 30)] if DIRECT["id"] in key else [], "hasMore": False}
        if key == "chat/conversations/group":
            created.append(request.post_data_json)
            result = GROUP
        if key.endswith("/accept"):
            changes.append(key)
        if key == "chat/conversations/direct":
            result = DIRECT
        if result is None:
            route.fulfill(status=204)
        else:
            route.fulfill(json=result)

    context.route("**/*", respond)
    page.goto(ORIGIN + "/social/#chat")
    page.locator(".chat-inbox-row").first.click()
    page.locator("#chat-message-input").fill("Bản nháp")
    expect(page.locator("#chat-messages-list [data-message-id]")).to_have_count(29)
    page.evaluate("""() => {
      const byId = id => document.getElementById(id);
      const pane = byId('chat-messages-scroll');
      pane.scrollTop = 137;
      window.snapshot = () => ['messenger-workspace','chat-thread-active','chat-messages-scroll','chat-message-input']
        .map(id => byId(id).getBoundingClientRect()).map(r => [r.x,r.y,r.width,r.height]);
      window.positions = snapshot();
      window.anchorRow = document.querySelector('.chat-inbox-row');
      window.anchorMessage = document.querySelector('#chat-messages-list [data-message-id]');
    }""")
    return errors, created, changes, sync_delta


def exercise(browser, width, output):
    context = browser.new_context(viewport={"width": width, "height": 810}, color_scheme="dark")
    page = context.new_page()
    errors, created, changes, _ = prepare_chat(context, page)
    # Consecutive messages share one time marker. Tapping the bubble or
    # using the keyboard reveals the local time without replacing the row.
    expect(page.locator(".chat-time-marker")).to_have_count(1)
    expect(page.locator(".chat-msg-time:visible")).to_have_count(0)
    first = page.locator(".chat-msg-bubble").first
    first.click()
    expect(page.locator(".chat-msg-time:visible")).to_have_count(1)
    expect(first).to_have_attribute("aria-expanded", "true")
    first.press("Escape")
    expect(page.locator(".chat-msg-time:visible")).to_have_count(0)
    first.press("Space")
    expect(page.locator(".chat-msg-time:visible")).to_have_count(1)
    first.press("Enter")
    expect(page.locator(".chat-msg-time:visible")).to_have_count(0)
    assert page.locator(".chat-msg-row").nth(1).evaluate("""row => {
        const prev = row.previousElementSibling;
        const gap = row.getBoundingClientRect().top - prev.getBoundingClientRect().bottom;
        return gap >= 2 && gap <= 6 && row.querySelector('summary').getBoundingClientRect().top
          >= prev.querySelector('summary').getBoundingClientRect().bottom - 0.5;
    }""")
    if output:
        page.locator("#chat-messages-scroll").evaluate("pane => pane.scrollTop = 0")
        page.screenshot(path=output / f"time-{width}.png")
    page.locator("#chat-messages-scroll").evaluate("pane => pane.scrollTop = 137")
    # Exercise the actual visibility listener with a deterministic hidden state.
    with page.expect_response(lambda r: r.url.endswith("/chat/sync")):
        page.evaluate("""() => {
          for (const hidden of [true,false]) {
            Object.defineProperty(document,'hidden',{configurable:true,value:hidden});
            document.dispatchEvent(new Event('visibilitychange'));
          }
          delete document.hidden;
        }""")
    for phase in ("foreground", "feed"):
        if phase == "feed":
            if width <= 860:  # full-screen phone threads hide the header
                page.locator("#chat-back-btn").click()
            page.locator("#nav-tab-feed").click()
            with page.expect_response(lambda r: r.url.endswith("/chat/sync")):
                page.locator("#nav-tab-chat").click()
            if width <= 860:
                page.locator(".chat-inbox-row").first.click()
        page.evaluate("() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve())) )")
        assert page.evaluate("anchorRow === document.querySelector('.chat-inbox-row')"), phase
        assert page.evaluate("anchorMessage === document.querySelector('#chat-messages-list [data-message-id]')"), phase
        assert page.evaluate("document.getElementById('chat-messages-scroll').scrollTop") == 137, phase
        assert page.evaluate("JSON.stringify(positions) === JSON.stringify(snapshot())"), phase
        expect(page.locator("#chat-message-input")).to_have_value("Bản nháp")
    if width <= 860:
        page.locator("#chat-back-btn").click()
    page.locator("#chat-new-group-btn").click()
    page.locator("#chat-new-group-title-input").fill("Nhóm học tập")
    options = page.locator(".chat-group-member-option")
    options.first.click()
    expect(page.locator("#chat-new-group-create")).to_be_disabled()
    page.locator("#chat-new-group-search").fill("An")
    expect(options).to_have_count(1)
    options.first.click()
    expect(page.locator("#chat-new-group-create")).to_be_enabled()
    assert page.locator("#chat-new-group-dialog").evaluate("node => node.scrollWidth <= node.clientWidth")
    if output:
        page.screenshot(path=output / f"group-{width}.png")
    page.locator("#chat-new-group-create").click()
    expect(page.locator("#chat-thread-title")).to_have_text("Nhóm học tập")
    assert created == [{"title": "Nhóm học tập", "memberIds": [p["userId"] for p in PEERS[:2]]}]
    if width <= 860:
        page.locator("#chat-back-btn").click()
    page.locator("#activity-trigger").click()
    page.locator("#activity-list .activity-item").first.click()
    expect(page.locator("#chat-friends-dialog")).to_be_visible()
    expect(page.locator(".friend-name")).to_have_text(PEERS[2]["displayName"])
    accept = page.locator('[data-action="accept"]').bounding_box()
    decline = page.locator('[data-action="decline"]').bounding_box()
    assert accept and decline
    assert accept["y"] == decline["y"] and accept["height"] == decline["height"] >= 44, (accept, decline)
    if width <= 480:
        assert abs(accept["width"] - decline["width"]) <= 1, (accept, decline)
    print(f'{width}px buttons: y={accept["y"]}/{decline["y"]} height={accept["height"]} widths={accept["width"]}/{decline["width"]}')
    if output:
        page.screenshot(path=output / f"invite-{width}.png")
    page.locator('[data-action="accept"]').click()
    expect(page.locator('[data-action="chat"]')).to_be_visible()
    assert changes == ["chat/friends/" + PEERS[2]["userId"] + "/accept"]
    page.locator("#chat-friends-close").click()
    assert not errors, errors
    context.close()
    print(f"PASS {width}px: stable DOM, geometry, scroll and draft; group; friend invitation")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path)
    parser.add_argument("--channel", help="Installed browser channel, for example chrome")
    parser.add_argument("--widths", type=int, nargs="+", default=[1536, 390, 320])
    args = parser.parse_args()
    if args.output:
        args.output.mkdir(parents=True, exist_ok=True)
    with sync_playwright() as pw:
        chromium = pw.chromium.launch(channel=args.channel)
        for viewport in args.widths:
            exercise(chromium, viewport, args.output)
        chromium.close()

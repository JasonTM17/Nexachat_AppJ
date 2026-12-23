"""Local Chrome. Use actual mouse, keyboard and CDP touch with intercepted APIs."""
import argparse
import re
from pathlib import Path
from urllib.parse import unquote, urlsplit

from playwright.sync_api import expect, sync_playwright

from chat_continuity import DIRECT, ME, PEERS, STAMP, prepare_chat
from chat_messenger_ux import inside_pane


def touch(page, session, target, scroll=False):
    box = target.bounding_box()
    point = {"x": box["x"] + box["width"] / 2, "y": box["y"] + box["height"] / 2}
    session.send("Input.dispatchTouchEvent", {"type": "touchStart", "touchPoints": [point]})
    if scroll:
        point["y"] -= 60
        session.send("Input.dispatchTouchEvent", {"type": "touchMove", "touchPoints": [point]})
    page.wait_for_timeout(580)
    session.send("Input.dispatchTouchEvent", {"type": "touchEnd", "touchPoints": []})


def video_message(page, session, width, output):
    row = page.locator('[data-message-id="20"]')
    video = row.locator("video.chat-msg-video[controls]")
    expect(row.locator(".is-media-only")).to_have_count(1)
    video.evaluate("el => el.scrollIntoView({block: 'center'})")
    page.wait_for_function("document.querySelector('.chat-msg-video').readyState >= 1")
    page.wait_for_timeout(200)
    tray = row.locator(".reaction-picker-tray")
    trigger = row.locator(".chat-msg-more")
    if width == 320:
        expect(trigger).to_have_css("opacity", "0")
        touch(page, session, video)
    else:
        video.hover()
    inside_pane(tray)
    expect(trigger).to_have_css("opacity", "1")
    assert video.evaluate("el => el.paused && el.controls")
    if output:
        page.screenshot(path=output / f"video-message-{width}.png")
    if width == 320:
        trigger.tap()
    else:
        trigger.click()
    expect(tray).to_be_hidden()
    inside_pane(row.locator(".chat-msg-actions"))
    expect(row.get_by_role("button", name="Trả lời")).to_be_visible()
    trigger.press("Escape")
    if width != 320:
        # Hovering the native playback strip must not reopen the tray.
        box = video.bounding_box()
        video.hover(position={"x": 24, "y": box["height"] - 15})
        page.wait_for_timeout(400)
        expect(tray).to_be_hidden()
    video.press("Space")
    page.wait_for_function("document.querySelector('.chat-msg-video').currentTime > 0")
    expect(tray).to_be_hidden()
    print(f"PASS video message {width}, picker, reply menu and playback")


def expect_chat_pills(pills, expected):
    expect(pills).to_have_count(len(expected))
    for index, (emoji, count) in enumerate(expected):
        pill = pills.nth(index)
        expect(pill).to_have_text(re.compile(rf"^{re.escape(emoji)}\s*{count}$"))
        expect(pill).to_have_accessible_name(f"Thả cảm xúc {emoji} ({count})")
        expect(pill).to_have_attribute("aria-pressed", "true")
        parts = pill.locator("span > span")
        expect(parts).to_have_count(2)
        expect(parts.nth(0)).to_have_text(emoji)
        expect(parts.nth(1)).to_have_text(str(count))


def quick_like(page, session, card, calls, mobile, output):
    like = card.locator('[data-action="like"]')
    tray = card.locator(".reaction-picker-tray")
    summary = card.locator(".reaction-pill")
    expect(like).to_have_accessible_name("Thích")
    expect(like).to_have_attribute("aria-pressed", "false")
    assert card.locator(".post-actions-row button").evaluate_all(
        "buttons => buttons.map(b => b.dataset.action)") == ["like", "comments", "share"]
    like.evaluate("button => button.scrollIntoView({block:'center'})")
    calls.clear()
    for selected in (True, False, True):
        with page.expect_response("**/reactions/*"):
            like.tap() if mobile else like.click()
        expect(like).to_have_attribute("aria-pressed", str(selected).lower())
        expect(summary).to_have_count(int(selected))
        if mobile:
            expect(like).to_be_in_viewport(ratio=1)
            assert like.bounding_box()["y"] + like.bounding_box()["height"] <= page.locator(
                ".header-nav-tabs").bounding_box()["y"], "Floating bar must not hide Like after a tap"
    assert calls == [("PUT", "👍"), ("DELETE", "👍"), ("PUT", "👍")], calls
    before = like.bounding_box()
    if mobile:
        touch(page, session, like)
    else:
        like.hover()
    expect(tray).to_be_visible()
    expect(like).to_have_attribute("aria-expanded", "true")
    assert before == like.bounding_box()
    assert len(calls) == 3, "Hold or hover must not toggle the selected Like"
    choice = tray.locator('[data-emoji="❤️"]')
    expect(choice).to_have_accessible_name("Thả cảm xúc Yêu thích")
    if not mobile:
        box = choice.bounding_box()
        page.mouse.move(box["x"] + box["width"] / 2, box["y"] + box["height"] / 2, steps=10)
        page.wait_for_timeout(300)
        expect(choice).to_be_visible()
        assert choice.evaluate("el => getComputedStyle(el, '::after').content") == '"Yêu thích"'
    if output:
        page.screenshot(path=output / ("like-touch.png" if mobile else "like-hover.png"))
    with page.expect_response("**/reactions/*"):
        choice.tap() if mobile else choice.click()
    expect(tray).to_be_hidden()
    expect(like).to_have_accessible_name("Yêu thích")
    expect(like).to_be_focused()
    expect(summary).to_have_text("❤️ 1")
    like.press("ArrowDown")
    expect(choice).to_be_focused()
    page.keyboard.press("Escape")
    expect(like).to_be_focused()
    expect(tray).to_be_hidden()
    with page.expect_response("**/reactions/*"):
        like.press("Enter")
    expect(summary).to_have_count(0)
    expect(like).to_have_accessible_name("Thích")
    assert calls[3:] == [("PUT", "❤️"), ("DELETE", "❤️")], calls
    page.keyboard.press("Tab")
    page.keyboard.press("Shift+Tab")
    expect(like).to_be_focused()
    expect(tray).to_be_visible()
    page.keyboard.press("Escape")
    expect(tray).to_be_hidden()
    if mobile:
        page.evaluate("document.documentElement.style.fontSize = '200%'")
        assert card.locator(".post-actions-row").evaluate("""row =>
            row.scrollWidth <= row.clientWidth && [...row.children].every(b =>
                b.scrollWidth <= b.clientWidth && b.offsetHeight >= 48)""")
        page.evaluate("document.documentElement.style.fontSize = ''")
    print("PASS post Like, undo, change, focus, dismissal and single mutation")


def exercise(browser, width, output):
    mobile = width == 320
    context = browser.new_context(viewport={"width": width, "height": 760},
                                  has_touch=mobile, is_mobile=mobile, reduced_motion="reduce")
    if mobile:
        context.add_init_script("localStorage.setItem('social.theme.v2','dark')")
    page = context.new_page()
    session = context.new_cdp_session(page)
    post = {"id": ME["id"], "body": "Một ngày thật đẹp!", "author": ME, "createdAt": STAMP,
            "mine": True, "reactions": [], "commentCount": 0}
    calls = []

    def react(route):
        method = route.request.method
        path = unquote(urlsplit(route.request.url).path)
        emoji = path.split("/")[-1]
        calls.append((method, emoji))
        if "/chat/" in path:
            route.fulfill(status=204)
        else:
            post["reactions"] = [] if method == "DELETE" else [{"emoji": emoji, "count": 1, "mine": True}]
            route.fulfill(json={"reactions": post["reactions"]})

    video = Path(__file__).resolve().parents[2] / "server/src/test/resources/fixtures/feed_video_h264_64x48.mp4"
    messages = [{"id": str(i), "seq": i, "type": "TEXT", "content": f"Tin nhắn {i}",
                 "createdAt": STAMP, "senderId": PEERS[0]["userId"], "conversationId": DIRECT["id"]}
                for i in range(1, 30)]
    messages[19].update(type="VIDEO", content="", attachments=[{"id": ME["id"], "mimeType": "video/mp4"}])
    page.route("**/chat/conversations/*/messages*", lambda route: route.fulfill(json={"items": messages}))
    page.route("**/chat/attachments/*/content", lambda route: route.fulfill(path=video, content_type="video/mp4"))
    page.route("**/posts?*", lambda route: route.fulfill(json={"items": [post]}))
    page.route("**/chat/friends/active", lambda route: route.fulfill(
        json={"online": [], "offline": [], "incomingCount": 0}))
    page.route("**/reactions/*", react)
    errors, _, _, _ = prepare_chat(context, page)
    page.evaluate("document.fonts.ready")
    row = page.locator('[data-message-id="10"]')
    for kind in ("chat", "post"):
        chat = kind == "chat"
        if not chat:
            video_message(page, session, width, output)
            if mobile:
                page.locator("#chat-back-btn").click()
            page.locator("#nav-tab-feed").click()
        host = row if chat else page.locator(".post-card").first
        anchor = host.locator(".chat-msg-bubble") if chat else host
        target = anchor if chat else host.locator(".post-body")
        expect(target).to_be_visible()
        target.evaluate("el => el.scrollIntoView({block: 'center'})")
        page.wait_for_timeout(150)
        tray = host.locator(".reaction-picker-tray")
        summary = host.locator(".chat-reaction-pill" if chat else ".reaction-pill")
        expect(summary).to_have_count(0)
        if chat:
            expect(host.locator('[data-action="like"], [data-react-trigger-for]')).to_have_count(0)
        else:
            quick_like(page, session, host, calls, mobile, output)
            like = host.locator('[data-action="like"]')
            calls.clear()
            host.locator(".post-more-trigger").click()
            host.locator('[data-action="edit"]').click()
            expect(like).to_be_disabled()
            if mobile:
                like.evaluate("el => el.scrollIntoView({block: 'center', behavior: 'instant'})")
                touch(page, session, like)
                expect(tray).to_be_hidden()
                assert not calls, "No reaction while editing"
            host.locator('[data-edit-action="cancel"]').click()
            expect(like).to_be_enabled()
            target.evaluate("el => el.scrollIntoView({block: 'center'})")
            page.wait_for_timeout(180)
        calls.clear()
        if mobile:
            if chat:
                trigger = row.locator(".chat-msg-more")
                expect(trigger).to_have_css("opacity", "0")
                anchor.tap()
                expect(trigger).to_have_css("opacity", "1")
                trigger.tap()
                expect(row.locator(".chat-msg-actions")).to_be_visible()
                trigger.press("Escape")
                anchor.tap()
                expect(row.locator(".chat-msg-time")).to_be_hidden()
            touch(page, session, target, scroll=True)
            expect(tray).to_be_hidden()
            target.evaluate("el => el.scrollIntoView({block: 'center'})")
            page.wait_for_timeout(180)
        before = target.bounding_box()
        if mobile:
            touch(page, session, target)
        else:
            target.hover()
        expect(tray).to_be_visible()
        assert before == target.bounding_box(), "Opening the picker shifted the layout"
        assert not calls
        assert not page.evaluate("getSelection().toString()"), "Hold should not select text"
        if chat:
            inside_pane(tray)
            expect(row.locator(".chat-msg-time")).to_be_hidden()
        assert tray.evaluate("""node => {
          const r = node.getBoundingClientRect();
          return r.x >= 0 && r.right <= innerWidth && r.top >= 0 && r.bottom <= innerHeight &&
            node.clientWidth >= node.scrollWidth && document.documentElement.scrollWidth <= innerWidth;
        }""")
        if output:
            page.screenshot(path=output / f"{kind}-{width}.png")
        choice = tray.locator('[data-emoji="❤️"]')
        if mobile:
            choice.tap()
        else:
            choice.click()
        if chat:
            expect_chat_pills(summary, [("❤️", 1)])
        else:
            expect(summary).to_have_text("❤️ 1")
        expect(tray).to_be_hidden()
        expect(anchor).to_be_focused()
        anchor.press("ArrowDown")
        expect(tray.locator('[data-emoji="❤️"]')).to_be_focused()
        page.keyboard.press("Escape")
        expect(anchor).to_be_focused()
        expect(tray).to_be_hidden()
        anchor.press("ArrowDown")
        page.mouse.click(4, 4)
        expect(tray).to_be_hidden()
        anchor.press("ArrowDown")
        page.keyboard.press("ArrowRight")
        page.keyboard.press("Enter")
        if chat:
            expect_chat_pills(summary, [("❤️", 1), ("😂", 1)])
            anchor.press("ArrowDown")
            page.keyboard.press("Enter")
            # Chat keeps both pills until the DELETE response arrives. Wait for the
            # exact one-item list instead of resolving a strict single locator early.
            expect_chat_pills(summary, [("😂", 1)])
        else:
            expect(summary).to_have_text(["😂 1"])
        anchor.press("ArrowDown")
        page.keyboard.press("Enter")
        expect(summary).to_have_count(0)
        assert calls == ([("PUT", "❤️"), ("PUT", "😂"), ("DELETE", "❤️"), ("DELETE", "😂")] if chat else
                         [("PUT", "❤️"), ("PUT", "😂"), ("DELETE", "😂")]), calls
        if chat:
            expect(page.locator("#chat-message-input")).to_have_value("Bản nháp")
            anchor.press("ArrowDown")
            expect(tray).to_be_visible()
            page.locator("#chat-messages-scroll").evaluate("pane => { pane.scrollTop += 80; }")
            expect(tray).to_be_hidden()
        print(f"PASS {kind} {width}, tray, geometry, keyboard, dismissal and mutation sequence")
    clip = dict(post, video={"url": "/api/v1/feed/videos/" + ME["id"], "durationMs": 560,
                             "mimeType": "video/mp4"})
    page.route("**/posts?media=SHORT_VIDEO*", lambda route: route.fulfill(json={"items": [clip]}))
    page.route("**/posts/" + ME["id"], lambda route: route.fulfill(json=clip))
    page.route("**/videos/*", lambda route: route.fulfill(path=video, content_type="video/mp4"))
    page.locator("#nav-tab-shorts").click()
    stage = page.locator("#shorts-stage")
    expect(page.locator("#shorts-player")).to_be_visible()
    page.wait_for_function("document.getElementById('shorts-player').readyState >= 2")
    like = page.locator("#shorts-like")
    expect(like).to_be_in_viewport()
    calls.clear()
    like.click()
    expect(like).to_have_attribute("aria-pressed", "true")
    expect(page.locator("#shorts-reactions")).to_have_text("👍 1")
    like.click()
    expect(like).to_have_attribute("aria-pressed", "false")
    assert calls == [("PUT", "👍"), ("DELETE", "👍")], calls
    counts = page.locator("#shorts-reactions")
    expect(counts).to_be_hidden()
    calls.clear()
    if mobile:
        touch(page, session, stage)
    else:
        stage.hover()
    video_tray = page.locator("#shorts-dialog .reaction-picker-tray")
    expect(video_tray).to_be_visible()
    expect(stage).to_have_attribute("data-paused", "false")
    if output:
        page.screenshot(path=output / f"shorts-{width}.png")
    video_tray.locator('[data-emoji="😮"]').click()
    expect(counts).to_have_text("😮 1")
    stage.press("ArrowDown")
    expect(video_tray.locator('[data-emoji="😮"]')).to_be_focused()
    page.keyboard.press("Enter")
    expect(counts).to_be_hidden()
    assert calls == [("PUT", "😮"), ("DELETE", "😮")], calls
    print(f"PASS short video {width}, playback, tray, mutation sequence")
    assert not errors, errors
    context.close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if args.output:
        args.output.mkdir(parents=True, exist_ok=True)
    with sync_playwright() as pw:
        chrome = pw.chromium.launch(channel="chrome")
        for viewport in (1360, 320):
            exercise(chrome, viewport, args.output)
        chrome.close()

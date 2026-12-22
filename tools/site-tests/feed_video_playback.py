"""Local real-decoder checks for feed autoplay and Shorts, with intercepted API traffic."""
import argparse
from pathlib import Path

from playwright.sync_api import expect, sync_playwright

from chat_continuity import ME, PEERS, STAMP, prepare_chat


def check_inline_caption(toggle):
    assert toggle.evaluate("""el => {
      const caption = document.querySelector('#shorts-caption');
      const text = caption.getBoundingClientRect();
      const action = el.getBoundingClientRect();
      const line = parseFloat(getComputedStyle(caption).lineHeight);
      const css = getComputedStyle(el);
      const padTop = parseFloat(css.paddingTop);
      const padBottom = parseFloat(css.paddingBottom);
      const labelBottom = action.top + padTop + line;
      return Math.abs(text.bottom - action.bottom) < 2 && action.right <= text.right + 1 &&
        action.height >= 44 && action.width >= 44 &&
        Math.abs(labelBottom - (action.bottom - padBottom)) < 2 &&
        Math.abs(padTop + line + padBottom - action.height) < 2 &&
        css.backgroundColor === 'rgba(0, 0, 0, 0)' &&
        css.textDecorationLine === 'none' && css.color === 'rgb(255, 255, 255)' &&
        caption.scrollWidth <= caption.clientWidth && el.scrollWidth <= el.clientWidth;
    }"""), "Show more must sit at the end of line two with a 44px hit box and no button background"


def check_rotation(page, output):
    # Keep the active player open while the layout crosses viewer breakpoints.
    initial = page.viewport_size
    for width, height, scale in [(844, 390, 100), (768, 1024, 100), (390, 844, 200)]:
        page.set_viewport_size({"width": width, "height": height})
        page.evaluate("n => document.documentElement.style.fontSize = n + '%'", scale)
        page.evaluate("document.fonts.ready")
        controls = page.locator("#shorts-dialog")
        expect(page.locator("#shorts-caption-toggle")).to_be_in_viewport(ratio=1)
        check_inline_caption(page.locator("#shorts-caption-toggle"))
        blocked = controls.evaluate("""dialog => [...dialog.querySelectorAll(
          '.shorts-actions button, #shorts-progress-bar, #shorts-close, #shorts-caption-toggle'
        )].filter(button => {
          const r = button.getBoundingClientRect();
          const hit = document.elementFromPoint(r.left + r.width/2, r.top + r.height/2);
          return !button.contains(hit) || r.bottom > innerHeight + 1 || r.right > innerWidth + 1;
        }).map(button => button.id)""")
        assert not blocked, (width, height, scale, blocked)
        if output:
            page.screenshot(path=output / f"rotate-{width}-{scale}.png")
        page.locator("#shorts-comments").click()
        expect(page.locator("#shorts-comment-input")).to_be_in_viewport()
        expect(page.locator("#shorts-close")).to_be_in_viewport()
        page.keyboard.press("Escape")
        expect(page.locator("#shorts-comments")).to_be_focused()
        assert controls.evaluate("dialog => dialog.open && dialog.dataset.commentsOpen === 'false'")
    page.evaluate("document.documentElement.style.fontSize = ''")
    page.set_viewport_size(initial)


def exercise(browser, width, output=None):
    mobile = width < 600
    context = browser.new_context(viewport={"width": width, "height": 610 if width == 320 else 800},
                                  has_touch=mobile, is_mobile=mobile)
    page = context.new_page()
    video = Path(__file__).resolve().parents[2] / "server/src/test/resources/fixtures/feed_video_h264_64x48.mp4"
    ids = [ME["id"], *(peer["userId"] for peer in PEERS)]
    clips = [{"id": key, "body": f"Video {i}", "author": ME, "createdAt": STAMP, "mine": True,
              "reactions": [], "commentCount": 0,
              "video": {"url": "/api/v1/feed/videos/" + key, "durationMs": 560, "mimeType": "video/mp4"}}
             for i, key in enumerate(ids)]
    clips[0]["body"] = "Mọi người thường làm gì vào cuối tuần? " * 24
    clips[0]["author"] = {**ME, "displayName": "Nguyễn Minh Anh và những người bạn thân thiết"}
    page.route("**/posts?*", lambda route: route.fulfill(json={"items": clips}))
    for clip in clips:
        page.route("**/posts/" + clip["id"], lambda route, request, item=clip: route.fulfill(json=item))
    page.route("**/videos/*", lambda route: route.fulfill(path=video, content_type="video/mp4"))
    def react(route):
        clip = clips[0]
        clip["reactions"] = [] if route.request.method == "DELETE" else [{"emoji": "👍", "count": 1, "mine": True}]
        route.fulfill(json={"reactions": clip["reactions"]})

    page.route("**/reactions/*", react)
    errors, *_ = prepare_chat(context, page)
    if mobile:
        page.locator("#chat-back-btn").click()
    page.locator("#nav-tab-feed").click()
    wraps = page.locator(".post-video-wrap")
    expect(wraps).to_have_count(4)
    button = page.locator(".post-caption-toggle").first
    expect(button).to_be_visible()
    expect(page.locator(".post-caption-toggle:visible")).to_have_count(1)
    button.click()
    expect(button).to_have_attribute("aria-expanded", "true")
    button.click()
    expect(button).to_have_attribute("aria-expanded", "false")
    for index in (0, 2, 0):
        wraps.nth(index).evaluate("el => el.scrollIntoView({block: 'center', behavior: 'instant'})")
        page.wait_for_function("""i => {
          const video = document.querySelectorAll('.post-video-wrap')[i].querySelector('video');
          return video && video.currentTime > 0 && video.muted && !video.paused
            && [...document.querySelectorAll('.post-video')].filter(v => !v.paused).length === 1;
        }""", arg=index)
        assert wraps.nth(index).locator(".video-load-button").count() == 0, f"wrap {index} auto-loaded"
        expect(wraps.nth(index).locator("video.post-video")).to_have_count(1)
    first = wraps.first.locator("video")
    expect(wraps.first.locator("canvas.video-backdrop")).to_have_count(1)
    row = page.locator(".post-actions-row").first
    like = row.locator('[data-action="like"]')
    expect(row.locator("button")).to_have_count(3)
    assert row.evaluate("""el => el.scrollWidth <= el.clientWidth &&
      [...el.children].every(b => b.offsetHeight >= 48 && b.offsetWidth >= 44)""")
    original_video = first.element_handle()
    like.click()
    expect(like).to_have_text("Đã thích")
    assert original_video.evaluate("el => el.isConnected && !el.paused")
    if output:
        page.screenshot(path=output / f"liked-{width}.png")
    like.click()
    expect(like).to_have_text("Thích")
    first.evaluate("el => el.pause()")
    page.mouse.wheel(0, 12)
    page.wait_for_timeout(180)
    assert first.evaluate("el => el.paused")
    page.locator("#nav-tab-shorts").click()
    page.wait_for_function("document.querySelector('#shorts-player').currentTime > 0")
    toggle = page.locator("#shorts-caption-toggle")
    expect(toggle).to_be_in_viewport(ratio=1)
    title = page.locator("#shorts-title")
    assert title.evaluate("el => el.clientWidth <= 1 || el.scrollWidth <= el.clientWidth"), "clipped Shorts title"
    for control in ("#shorts-counter", "#shorts-tab-foryou", "#shorts-tab-following", "#shorts-close"):
        expect(page.locator(control)).to_be_in_viewport(ratio=1)
    check_inline_caption(toggle)
    activate = toggle.tap if mobile else toggle.click
    activate()
    expect(toggle).to_have_attribute("aria-expanded", "true")
    expect(toggle).to_be_in_viewport(ratio=1)
    if output:
        page.screenshot(path=output / f"caption-open-{width}.png")
    activate()
    expect(toggle).to_have_attribute("aria-expanded", "false")
    assert toggle.evaluate("""el => {
      const css = getComputedStyle(el);
      return !el.matches(':focus-visible') && css.webkitTapHighlightColor === 'rgba(0, 0, 0, 0)' &&
        css.textDecorationLine === 'none';
    }"""), "unexpected square highlight after pointer input"
    check_inline_caption(toggle)
    if output:
        page.screenshot(path=output / f"caption-pointer-{width}.png")
    # Keyboard focus must remain visible, without the square outline touching the label.
    page.locator("#shorts-caption").focus()
    page.keyboard.press("Tab")
    expect(toggle).to_be_focused()
    assert toggle.evaluate("""el => {
      const css = getComputedStyle(el);
      return el.matches(':focus-visible') && css.outlineStyle !== 'none' &&
        parseFloat(css.borderRadius) >= 6 && parseFloat(css.paddingInlineStart) >= 4 &&
        css.textDecorationLine === 'none' && el.offsetHeight >= 24;
    }"""), "caption toggle needs a padded, rounded keyboard focus indicator"
    if output:
        page.screenshot(path=output / f"caption-focus-{width}.png")
    toggle.press("Enter")
    expect(toggle).to_have_attribute("aria-expanded", "true")
    expect(toggle).to_be_in_viewport(ratio=1)
    if output:
        page.screenshot(path=output / f"caption-expanded-{width}.png")
    caption = page.locator("#shorts-caption")
    assert caption.text_content() == clips[0]["body"]
    assert caption.evaluate("el => el.scrollHeight > el.clientHeight")
    caption.evaluate("el => el.scrollTop = el.scrollHeight")
    activate()
    assert caption.evaluate("el => el.scrollTop === 0")
    original = page.locator("#shorts-original").bounding_box()
    seek_box = page.locator("#shorts-progress-bar").bounding_box()
    assert original["y"] + original["height"] <= seek_box["y"] or original["x"] >= seek_box["x"] + seek_box["width"]
    if output:
        page.screenshot(path=output / f"caption-{width}.png")
    page.locator("#shorts-comments").click()
    expect(page.locator("#shorts-comment-input")).to_be_in_viewport()
    page.locator("#shorts-comments-close").click()
    expect(page.locator("#shorts-comments")).to_be_focused()
    if width == 390:
        check_rotation(page, output)
        # A deep scroll or resize can release the decoder while Shorts is open.
        # Recreate it deterministically and verify the pause survives.
        wraps.last.evaluate("el => el.scrollIntoView({block:'center',behavior:'instant'})")
        expect(first).to_have_count(0)
        wraps.first.evaluate("el => el.scrollIntoView({block:'center',behavior:'instant'})")
        expect(first).to_be_visible()
    page.locator("#shorts-close").click()
    page.wait_for_function("!document.querySelector('#shorts-dialog').open")
    assert first.evaluate("el => el.paused"), "closing Shorts must preserve a deliberate pause"
    first.evaluate("el => el.play()")
    page.locator("#nav-tab-shorts").click()
    player = page.locator("#shorts-player")
    page.wait_for_function("document.querySelector('#shorts-player').currentTime > 0")
    assert first.evaluate("el => el.paused")
    expect(page.locator("#shorts-stage .video-backdrop")).to_have_count(1)
    page.locator("#shorts-mute").click()
    assert player.evaluate("el => !el.muted")
    stage = page.locator("#shorts-stage")
    stage.click()
    assert player.evaluate("el => el.paused")
    seek = page.locator("#shorts-progress-bar")
    seek.press("Home")
    assert player.evaluate("el => el.currentTime === 0")
    stage.click()
    if mobile:
        session = context.new_cdp_session(page)
        box = stage.bounding_box()
        for kind, offset in [("touchStart", 0), ("touchMove", 130), ("touchEnd", 130)]:
            point = {"x": box["x"] + box["width"] / 2, "y": box["y"] + box["height"] / 2 - offset}
            session.send("Input.dispatchTouchEvent",
                         {"type": kind, "touchPoints": [] if kind == "touchEnd" else [point]})
    else:
        stage_box = stage.bounding_box()
        nav = page.locator(".shorts-navigation").bounding_box()
        gap = nav["x"] - (stage_box["x"] + stage_box["width"])
        assert 0 <= gap <= 24, (gap, nav, stage_box)
        assert abs((nav["y"] + nav["height"] / 2) - (stage_box["y"] + stage_box["height"] / 2)) <= 2, (nav, stage_box)
        assert nav["x"] + nav["width"] < width - 48, (nav, width)
        stage.hover()
        page.mouse.wheel(0, 160)
        page.mouse.wheel(0, 12)
    expect(page.locator("#shorts-counter")).to_have_text("2 / 4")
    expect(toggle).to_be_hidden()
    assert caption.evaluate("el => el.tabIndex < 0 && !el.hasAttribute('role') && !el.hasAttribute('aria-expanded')")
    page.wait_for_function("!document.querySelector('#shorts-player').paused")
    assert page.locator("#shorts-dialog").evaluate("el => el.scrollWidth <= el.clientWidth")
    if output:
        page.screenshot(path=output / f"shorts-{width}.png")
    page.locator("#shorts-close").click()
    page.wait_for_function("!document.querySelector('.post-video').paused")
    expect(page.locator("#shorts-stage .video-backdrop")).to_have_count(0)
    if output:
        page.screenshot(path=output / f"feed-{width}.png")
    assert not errors, errors
    context.close()
    print(f"PASS {width}px feed playback, manual pause, Shorts, audio, seek, navigation and return")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path)
    output = parser.parse_args().output
    if output:
        output.mkdir(parents=True, exist_ok=True)
    with sync_playwright() as pw:
        chrome = pw.chromium.launch(channel="chrome")
        for viewport in (1360, 390, 320):
            exercise(chrome, viewport, output)
        chrome.close()

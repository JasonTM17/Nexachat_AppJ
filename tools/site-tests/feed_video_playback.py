"""Local real-decoder checks for feed autoplay and Shorts, with intercepted API traffic."""
import argparse
from pathlib import Path

from playwright.sync_api import expect, sync_playwright

from chat_continuity import ME, PEERS, STAMP, prepare_chat


def exercise(browser, width, output=None):
    mobile = width < 600
    context = browser.new_context(viewport={"width": width, "height": 800},
                                  has_touch=mobile, is_mobile=mobile)
    page = context.new_page()
    video = Path(__file__).resolve().parents[2] / "server/src/test/resources/fixtures/feed_video_h264_64x48.mp4"
    ids = [ME["id"], *(peer["userId"] for peer in PEERS)]
    clips = [{"id": key, "body": f"Video {i}", "author": ME, "createdAt": STAMP, "mine": True,
              "reactions": [], "commentCount": 0,
              "video": {"url": "/api/v1/feed/videos/" + key, "durationMs": 560, "mimeType": "video/mp4"}}
             for i, key in enumerate(ids)]
    page.route("**/posts?*", lambda route: route.fulfill(json={"items": clips}))
    for clip in clips:
        page.route("**/posts/" + clip["id"], lambda route, request, item=clip: route.fulfill(json=item))
    page.route("**/videos/*", lambda route: route.fulfill(path=video, content_type="video/mp4"))
    errors, *_ = prepare_chat(context, page)
    if mobile:
        page.locator("#chat-back-btn").click()
    page.locator("#nav-tab-feed").click()
    wraps = page.locator(".post-video-wrap")
    expect(wraps).to_have_count(4)
    for index in (0, 2, 0):
        wraps.nth(index).evaluate("el => el.scrollIntoView({block: 'center', behavior: 'instant'})")
        page.wait_for_function("""i => {
          const video = document.querySelectorAll('.post-video-wrap')[i].querySelector('video');
          return video && video.currentTime > 0 && video.muted && !video.paused
            && [...document.querySelectorAll('.post-video')].filter(v => !v.paused).length === 1;
        }""", arg=index)
    expect(page.locator(".video-load-button")).to_have_count(0)
    first = wraps.first.locator("video")
    expect(wraps.first.locator("canvas.video-backdrop")).to_have_count(1)
    first.evaluate("el => el.pause()")
    page.mouse.wheel(0, 12)
    page.wait_for_timeout(180)
    assert first.evaluate("el => el.paused")
    page.locator("#nav-tab-shorts").click()
    page.wait_for_function("document.querySelector('#shorts-player').currentTime > 0")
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
        stage.hover()
        page.mouse.wheel(0, 160)
    expect(page.locator("#shorts-counter")).to_have_text("2 / 4")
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
        for viewport in (1360, 390):
            exercise(chrome, viewport, output)
        chrome.close()

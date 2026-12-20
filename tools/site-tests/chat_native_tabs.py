"""Drive installed Chrome tabs without focus emulation or synthetic visibility events."""
import argparse
import os
import shutil
import subprocess
import tempfile
import time
from contextlib import contextmanager
from pathlib import Path

from playwright.sync_api import expect, sync_playwright

from chat_continuity import DIRECT, PEERS, STAMP, prepare_chat


@contextmanager
def installed_chrome(pw, path, headed):
    # Default Playwright contexts emulate focus even when another tab is active.
    with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as profile:
        args = [path, "--user-data-dir=" + profile, "--remote-debugging-port=0",
                "--remote-debugging-address=127.0.0.1", "--no-first-run",
                "--no-default-browser-check", "--disable-background-networking",
                "--disable-sync", "--disable-extensions", "--disable-backgrounding-occluded-windows"]
        if not headed:
            args.append("--headless=new")
        proc = subprocess.Popen(args + ["about:blank"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        browser = None
        try:
            marker = Path(profile) / "DevToolsActivePort"
            port = None
            deadline = time.monotonic() + 30
            while time.monotonic() < deadline:
                if proc.poll() is not None:
                    raise RuntimeError(f"Chrome exited before publishing DevToolsActivePort (rc={proc.returncode})")
                try:
                    lines = marker.read_text().splitlines()
                except OSError:
                    lines = []
                if lines and lines[0].strip().isdigit():
                    port = int(lines[0].strip())
                    break
                time.sleep(.1)
            if port is None:
                raise RuntimeError("Chrome did not publish a valid DevToolsActivePort within 30s")
            browser = None
            last_error = None
            for _ in range(50):
                try:
                    browser = pw.chromium.connect_over_cdp(f"http://127.0.0.1:{port}", no_defaults=True)
                    break
                except Exception as error:
                    last_error = error
                    time.sleep(.2)
            if browser is None:
                raise RuntimeError(f"Could not connect to Chrome DevTools port {port}: {last_error}")
            print("Chrome", browser.version, "headed" if headed else "headless")
            yield browser.contexts[0]
        finally:
            if browser and browser.is_connected():
                browser.new_browser_cdp_session().send("Browser.close")
            try:
                proc.wait(timeout=30)
            except subprocess.TimeoutExpired:
                proc.terminate()
                proc.wait(timeout=20)


def message(i):
    return {"id": str(i), "seq": i, "type": "TEXT", "content": f"Tin nhắn {i}",
            "createdAt": STAMP, "senderId": PEERS[0]["userId"], "conversationId": DIRECT["id"]}


def expect_hidden(page):
    # Browser background timers can be throttled. Poll visibility from the driver.
    deadline = time.monotonic() + 15
    while not page.evaluate("document.hidden"):
        if time.monotonic() >= deadline:
            raise AssertionError("Chrome did not hide the application tab")
        page.wait_for_timeout(50)


def exercise(context, width):
    page = context.pages[0]
    page.bring_to_front()
    page.set_viewport_size({"width": width, "height": 810})
    errors, _, _, delta = prepare_chat(context, page)
    page.set_default_timeout(15000)
    page.evaluate("""() => {
      window.events = [];
      window.frames = [];
      window.pane = document.getElementById('chat-messages-scroll');
      window.anchor = document.querySelector('#chat-messages-list [data-message-id="5"]');
      // Chrome may quantize a requested 137 CSS px to a device pixel (e.g. 136.8).
      window.initialScroll = pane.scrollTop;
      window.topOfAnchor = anchor.getBoundingClientRect().top;
      document.addEventListener('visibilitychange', () => events.push(document.visibilityState));
      const sample = () => {
        if (!document.hidden) frames.push([JSON.stringify(snapshot()) === JSON.stringify(positions),
          pane.scrollTop, document.querySelector('#chat-messages-list [data-message-id="5"]')?.getBoundingClientRect().top,snapshot()]);
        requestAnimationFrame(sample);
      };
      requestAnimationFrame(sample);
    }""")
    assert page.evaluate("Math.abs(initialScroll - 137) < 1 && initialScroll > 0")
    other = context.new_page()
    for turn, mode in enumerate(["idle"] * 4 + ["duplicate", "incoming", "bottom"], 1):
        other.bring_to_front()
        expect_hidden(page)
        if mode in ("duplicate", "incoming", "bottom"):
            delta["newMessages"] = [message({"duplicate": 29, "incoming": 30, "bottom": 31}[mode])]
        page.evaluate("frames.length = 0")
        with page.expect_response(lambda r: r.url.endswith("/chat/sync")) as response:
            page.bring_to_front()
        assert response.value.ok
        page.wait_for_function("!document.hidden && frames.length >= 8")
        expect(page.locator("#chat-messages-list [data-message-id]")).to_have_count(31 if mode == "bottom" else 30 if mode == "incoming" else 29)
        events, stable, count = page.evaluate("""() => [events, frames.every(([stable]) => stable), frames.length]""")
        assert events == ["hidden", "visible"] * turn, events
        assert stable, (mode, page.evaluate("({positions, now:snapshot(), frames:frames.slice(0,8)})"))
        expect(page.locator("#chat-message-input")).to_have_value("Bản nháp")
        if mode == "bottom":
            assert page.evaluate("Math.abs(pane.scrollHeight - pane.clientHeight - pane.scrollTop) <= 1")
        else:
            assert page.evaluate("frames.every(([,scroll,top]) => scroll === initialScroll && top === topOfAnchor)"), mode
            assert page.evaluate("anchor === document.querySelector('#chat-messages-list [data-message-id=\"5\"]')"), mode
        if mode == "incoming":
            page.evaluate("pane.scrollTop = pane.scrollHeight")
        print(f"PASS {width}px {mode}, native hidden -> visible, {count} stable frames")
    if width <= 860:
        page.locator("#chat-back-btn").click()
    page.locator("#nav-tab-feed").click()
    expect(page.locator("#notes-list button")).to_have_count(1)
    page.evaluate("() => new Promise(done => requestAnimationFrame(() => requestAnimationFrame(() => done())))")
    page.evaluate("""() => {
      window.feedRect = () => {
        const {x, y, width} = document.getElementById('workspace-stream').getBoundingClientRect();
        return [x, y, width];
      };
      window.feedStart = feedRect();
      window.feedFrames = [];
      const sampleFeed = () => {
        if (!document.hidden) feedFrames.push(feedRect());
        requestAnimationFrame(sampleFeed);
      };
      requestAnimationFrame(sampleFeed);
    }""")
    # The initial fixture returns no data for presence (retry state). Then
    # delay each snapshot across actual tab changes, including recovery.
    expect(page.locator("#home-retry")).to_be_visible()
    waiting = []
    context.route("**/chat/friends/active", lambda route: waiting.append(route))
    for mode in ("error", "online", "unchanged", "empty", "offline", "recover"):
        other.bring_to_front()
        expect_hidden(page)
        assert page.locator("#notes-list button").count() == 0
        assert page.locator(".home-person").count() == 0
        page.evaluate("feedFrames.length = 0")
        with page.expect_response(lambda r: r.url.endswith("/notes")):
            page.bring_to_front()
        expect(page.locator("#notes-list button")).to_have_count(1)
        page.wait_for_function("feedFrames.length >= 8")
        assert len(waiting) == 1, (mode, len(waiting))
        pending = waiting.pop()
        if mode == "error":
            pending.fulfill(status=503, json={})
            expect(page.locator("#home-retry")).to_be_visible()
        else:
            online = [] if mode in ("empty", "offline") else PEERS
            snapshot = {"online": online, "incomingCount": 2}
            if mode == "offline":
                snapshot["offline"] = PEERS
            if mode == "recover":
                snapshot["offline"] = None
            pending.fulfill(json=snapshot)
            expect(page.locator("#home-count")).to_have_text(str(len(online)))
            expect(page.locator("#home-people .home-person")).to_have_count(len(online))
            expect(page.locator("#home-offline-people .home-person")).to_have_count(len(snapshot.get("offline") or []))
            if mode != "offline":
                expect(page.locator("#home-offline-count")).to_be_hidden()
                expect(page.locator("#home-offline-status")).to_be_visible()
        page.evaluate("() => new Promise(done => requestAnimationFrame(() => requestAnimationFrame(done)))")
        start, frames = page.evaluate("[feedStart, feedFrames]")
        assert all(rect == start for rect in frames), (mode, start, frames[:3], frames[-3:])
        print(f"PASS {width}px feed {mode}, anchor and private row removal")
    assert not errors, errors
    other.close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--chrome", default=shutil.which("google-chrome") or shutil.which("chrome")
                        or str(Path(os.environ.get("ProgramFiles", "")) / "Google/Chrome/Application/chrome.exe"))
    parser.add_argument("--headed", action="store_true")
    parser.add_argument("--widths", type=int, nargs="+", default=[1536, 390])
    args = parser.parse_args()
    with sync_playwright() as pw:
        for viewport in args.widths:
            with installed_chrome(pw, args.chrome, args.headed) as session:
                exercise(session, viewport)

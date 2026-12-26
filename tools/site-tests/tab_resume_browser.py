"""Native tab returns with delayed config and presence. No live accounts."""
import os
import shutil
from pathlib import Path

from playwright.sync_api import expect, sync_playwright

from chat_native_tabs import expect_hidden, installed_chrome
from home_browser import HomeFixture, ORIGIN, login


def exercise(context, width):
    fixture = HomeFixture()
    fixture.online.extend({"userId": f"a2222222-2222-4222-8111-{i:012d}", "displayName": f"Test {i}"}
                          for i in range(12))
    context.route("**/*", fixture.route)
    context.route_web_socket("**/*", lambda ws: ws.close())
    page = context.pages[0]
    errors = []
    page.on("pageerror", lambda exc: errors.append(str(exc)))
    page.set_viewport_size({"width": width, "height": 810})
    page.set_default_timeout(12000)
    page.goto(ORIGIN + "/social/#lang-vi")
    login(page, "owner")
    # The friends rail is revealed together with the settled notes panel.
    expect(page.locator("#home-online")).to_be_visible()
    rows = page.locator("#home-people .home-person")
    expect(rows).to_have_count(len(fixture.online))
    target = rows.nth(14)
    target.focus()
    target.evaluate("el => el.scrollIntoView({block:'center',inline:'center',behavior:'instant'})")
    page.evaluate("() => document.fonts.ready")
    page.evaluate("() => new Promise(done => requestAnimationFrame(() => requestAnimationFrame(done)))")
    page.evaluate("""() => {
      const panel = document.querySelector('#context-panel');
      const strip = document.querySelector('#home-people').parentElement;
      const row = () => document.querySelectorAll('#home-people .home-person')[14];
      const sample = () => [scrollY, panel.scrollTop, strip.scrollLeft, row() === document.activeElement];
      window.initial = sample();
      window.readings = [];
      window.changes = [];
      document.addEventListener('visibilitychange', () => {
        changes.push(document.visibilityState);
        if (document.hidden) return;
        const start = performance.now();
        function check() {
          if (document.hidden) return;
          readings.push([performance.now() - start, ...sample()]);
          requestAnimationFrame(check);
        }
        requestAnimationFrame(check);
      });
    }""")
    start = page.evaluate("initial")
    assert start[-1] and start[1 if width > 900 else 2] > 0, start
    other = context.new_page()
    other.bring_to_front()
    expect_hidden(page)
    assert rows.count() == 0
    fixture.defer_config = fixture.defer = True
    with page.expect_request("**/config"):
        page.bring_to_front()
    page.wait_for_function("readings.length >= 8")
    expect(rows).to_have_count(len(fixture.online))
    fixture.defer_config = False
    with page.expect_request("**/chat/friends/active"):
        fixture.fulfill(fixture.waiting.pop(), {"webEnabled": True, "videoUploadsEnabled": True})
    page.wait_for_function("readings.length >= 16")
    fixture.defer = False
    fixture.fulfill(fixture.waiting.pop(), {"online": fixture.online, "offline": fixture.offline, "incomingCount": 3})
    expect(page.locator("#home-incoming")).to_have_text("3")
    page.evaluate("() => new Promise(done => requestAnimationFrame(() => requestAnimationFrame(done)))")
    events, frames = page.evaluate("[changes,readings]")
    assert events == ["hidden", "visible"], events
    drift = max(abs(v - ref) for row in frames for v, ref in zip(row[1:4], start[:3]))
    print(f"{width}px first frame {frames[0][0]:.1f} ms, {len(frames)} frames, drift {drift}px", flush=True)
    assert drift < 1 and all(row[-1] for row in frames), (start, frames[0], frames[-1])
    expect(target).to_be_focused()
    assert not errors, errors
    other.close()


if __name__ == "__main__":
    chrome = shutil.which("google-chrome") or shutil.which("chrome") or str(
        Path(os.environ.get("ProgramFiles", "")) / "Google/Chrome/Application/chrome.exe")
    with sync_playwright() as pw:
        for size in (1440, 390, 320):
            with installed_chrome(pw, chrome, False) as session:
                exercise(session, size)

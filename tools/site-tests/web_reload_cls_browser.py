"""Signed-in reload CLS guard for the web shell (WEB-P0-2).

Run from the worktree with Python Playwright and installed Chrome:
    python -B tools/site-tests/web_reload_cls_browser.py --channel chrome
    python -B tools/site-tests/web_reload_cls_browser.py --channel chrome --output <dir>

For each viewport the fixture signs in, seeds the signed-in hint, reloads with
/session/restore delayed 1.5 s, and asserts:
  * cumulative layout shift < 0.02 on login and on the hinted reload;
  * #main and #settings-trigger rects are identical across the skeleton →
    workspace swap (last hint frame vs first restored frame);
  * no console/page errors.
"""
import argparse
import json
from datetime import datetime, timezone
from mimetypes import guess_type
from pathlib import Path
from urllib.parse import urlsplit
from uuid import UUID

from playwright.sync_api import sync_playwright

SITE = Path(__file__).resolve().parents[2] / "site"
ORIGIN = "http://127.0.0.1:19824"
API = "/api/social/v1"
IDENTITY = str(UUID(int=1))
OTHER = str(UUID(int=2))
POST_ID = "c3b077cc-04a5-45ab-91c6-ae90865aeb7c"


def instant():
    return datetime.now(timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")


PERF_SCRIPT = r"""
(() => {
  const state = { cls: [], shifts: [], geom: [] };
  window.__clsState = state;
  window.__resetCls = () => { state.cls = []; state.shifts = []; };
  window.__clsTotal = () => state.cls.reduce((sum, v) => sum + v, 0);
  window.__geomFrames = () => state.geom;
  new PerformanceObserver((list) => {
    for (const entry of list.getEntries()) {
      if (entry.hadRecentInput) continue;
      state.cls.push(entry.value);
      state.shifts.push({
        t: Math.round(entry.startTime), v: Number(entry.value.toFixed(5)),
        src: (entry.sources || []).map((s) => s.node && s.node.id ? '#' + s.node.id : '?'),
      });
    }
  }).observe({ type: 'layout-shift', buffered: true });
  const rect = (id) => {
    const el = document.getElementById(id);
    if (!el) return null;
    const r = el.getBoundingClientRect();
    return [Math.round(r.x), Math.round(r.y), Math.round(r.width), Math.round(r.height)];
  };
  const start = () => {
    let frames = 0;
    const tick = () => {
      state.geom.push({
        t: Math.round(performance.now()),
        hint: document.documentElement.hasAttribute('data-signed-in-hint'),
        main: rect('main'),
        settings: rect('settings-trigger'),
        nav: rect('header-nav-tabs'),
        session: rect('session-panel'),
      });
      if (++frames < 420) requestAnimationFrame(tick);
    };
    requestAnimationFrame(tick);
  };
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start);
  else start();
})();
"""

DELAY_RESTORE = r"""
(() => {
  const original = window.fetch;
  window.fetch = async (...args) => {
    const input = args[0];
    const url = typeof input === 'string' ? input : (input && input.url) || '';
    if (url.includes('/session/restore')) await new Promise((resolve) => setTimeout(resolve, 1500));
    return original(...args);
  };
})();
"""


class ClsFixture:
    def __init__(self):
        self.signed_in = False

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
            return self.fulfill(route, {"webEnabled": True, "videoUploadsEnabled": True})
        if suffix == "/session/login":
            self.signed_in = True
            return self.fulfill(route, {
                "accessToken": "owner", "refreshToken": "owner-refresh", "accessTokenExpiresIn": 300,
                "user": {"userId": IDENTITY, "displayName": "Minh Anh"},
            })
        if suffix == "/session/restore":
            if not self.signed_in:
                route.fulfill(status=204)
                return
            return self.fulfill(route, {
                "user": {"userId": IDENTITY, "displayName": "Minh Anh"},
                "accessToken": "owner", "refreshToken": "owner-refresh", "accessTokenExpiresIn": 3600,
            })
        if suffix == "/session/logout":
            self.signed_in = False
            route.fulfill(status=204)
            return
        if suffix == "/posts":
            return self.fulfill(route, {"items": [{
                "id": POST_ID,
                "body": "Reload CLS fixture post",
                "author": {"userId": OTHER, "displayName": "Lan Nguyen", "avatarUrl": None},
                "createdAt": instant(), "reactions": [], "commentCount": 0,
            }], "nextCursor": None})
        if suffix == "/notes":
            return self.fulfill(route, {"serverNow": instant(), "own": None, "notes": []})
        if suffix == "/chat/friends/active":
            return self.fulfill(route, {
                "online": [
                    {"userId": OTHER, "displayName": "Lan Nguyen", "avatarUrl": None},
                    {"userId": str(UUID(int=3)), "displayName": "Binh Tran", "avatarUrl": None},
                ],
                "offline": [], "incomingCount": 0,
            })
        if suffix == "/activity/unread-count":
            return self.fulfill(route, {"count": 0})
        if suffix.startswith("/activity"):
            return self.fulfill(route, {"items": [], "unreadCount": 0, "nextCursor": None})
        if suffix == "/chat/conversations":
            return self.fulfill(route, [])
        if suffix == "/chat/contacts":
            return self.fulfill(route, [])
        if suffix == "/chat/sync":
            return self.fulfill(route, {"deltas": [], "serverTime": instant()})
        if suffix == "/account/me":
            return self.fulfill(route, {
                "id": IDENTITY, "displayName": "Minh Anh", "email": None, "emailVerified": False,
                "phone": None, "passwordSet": True, "bio": "",
            })
        if suffix == "/account/identities":
            return self.fulfill(route, {"identities": []})
        if request.method == "GET":
            return self.fulfill(route, {})
        route.fulfill(status=204)


def exercise(browser, width, height, mobile, output):
    fixture = ClsFixture()
    context = browser.new_context(
        viewport={"width": width, "height": height}, device_scale_factor=1, is_mobile=mobile, has_touch=mobile,
    )
    context.route("**/*", fixture.route)
    context.route_web_socket("**/*", lambda ws: ws.close())
    context.add_init_script(PERF_SCRIPT)
    page = context.new_page()
    errors = []
    page.on("pageerror", lambda exc: errors.append(str(exc)[:200]))
    page.on("console", lambda msg: errors.append(msg.text[:200]) if msg.type == "error" else None)
    page.set_default_timeout(12000)
    page.goto(ORIGIN + "/social/#lang-vi", wait_until="load")
    page.wait_for_selector("#login-form", state="visible")
    page.wait_for_timeout(350)

    # Measure the login (no hint) transition as well: it used to carry the same
    # 0.009 notes-rail shift.
    page.evaluate("() => window.__resetCls()")
    page.fill("#login-identifier", "owner")
    page.fill("#login-password", "local fixture")
    page.click("#login-button")
    page.wait_for_selector(".post-card", timeout=12000)
    page.wait_for_selector("#notes-panel", state="visible")
    page.wait_for_selector("#home-online", state="visible")
    page.wait_for_timeout(800)
    login_cls = page.evaluate("() => window.__clsTotal()")

    # Seed the signed-in hint and reload with /session/restore delayed 1.5 s.
    page.evaluate("() => localStorage.setItem('social.signedInHint', '1')")
    context.add_init_script(DELAY_RESTORE)
    page.reload(wait_until="load")
    page.wait_for_timeout(450)
    assert page.evaluate("() => document.documentElement.hasAttribute('data-signed-in-hint')"), "hint must still be pending mid-restore"
    if output:
        page.screenshot(path=output / f"web-cls-{width}x{height}-hint.png")
    page.wait_for_selector(".post-card", timeout=15000)
    page.wait_for_selector("#notes-panel", state="visible")
    page.wait_for_selector("#home-online", state="visible")
    page.wait_for_timeout(1100)
    if output:
        page.screenshot(path=output / f"web-cls-{width}x{height}-settled.png")

    reload_cls = page.evaluate("() => window.__clsTotal()")
    shifts = page.evaluate("() => window.__clsState.shifts")
    geom = page.evaluate("() => window.__geomFrames()")
    context.close()

    hint_frames = [g for g in geom if g["hint"]]
    post_frames = [g for g in geom if not g["hint"]]
    assert hint_frames, "the reload must paint at least one hinted frame"
    assert post_frames, "the restored workspace must paint after the hint"
    before, after = hint_frames[-1], post_frames[0]
    assert before["main"] == after["main"], f"{width}x{height}: #main moved across restore {before['main']} → {after['main']}"
    assert before["settings"] == after["settings"], (
        f"{width}x{height}: #settings-trigger moved across restore {before['settings']} → {after['settings']}")
    assert before["nav"] == after["nav"], f"{width}x{height}: header nav moved {before['nav']} → {after['nav']}"
    assert before["session"] == after["session"], f"{width}x{height}: session slot moved {before['session']} → {after['session']}"
    assert reload_cls < 0.02, f"{width}x{height}: reload CLS {reload_cls} (shifts {shifts})"
    assert login_cls < 0.02, f"{width}x{height}: login CLS {login_cls}"
    assert not errors, errors
    return {
        "viewport": f"{width}x{height}", "hintFrames": len(hint_frames), "reloadCls": round(reload_cls, 5),
        "loginCls": round(login_cls, 5), "shifts": shifts,
        "main": before["main"], "settings": before["settings"], "nav": before["nav"], "session": before["session"],
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--channel", default="chrome")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if args.output:
        args.output.mkdir(parents=True, exist_ok=True)
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(channel=args.channel)
        try:
            results = [
                exercise(browser, width, height, mobile, args.output)
                for width, height, mobile in ((1280, 900, False), (1920, 1080, False), (390, 844, True))
            ]
        finally:
            browser.close()
    for row in results:
        print(json.dumps(row, ensure_ascii=False))
    print(json.dumps({"status": "PASS", "cases": len(results)}))


if __name__ == "__main__":
    main()

"""Measure the Web chat thread header across narrow viewports.

The page is served statically with JavaScript blocked, then forced into the
normal direct-chat thread state (back button, 40 px avatar, call/video call,
archive, wallpaper, Ask, title "Alice Nguyen", status "Online") so CSS layout
at phone widths can be measured deterministically in headless Chrome/Chromium.

Usage:
    python tools/site-tests/chat_header_layout.py --report header-layout.json
    python tools/site-tests/chat_header_layout.py --baseline-rev origin/main --report header-layout.json
"""

from __future__ import annotations

import argparse
import json
import re
import shutil
import subprocess
import tempfile
from contextlib import closing
from pathlib import Path
from urllib.parse import urlsplit

from playwright.sync_api import sync_playwright

REPO = Path(__file__).resolve().parents[2]
SITE = REPO / "site"
DEFAULT_WIDTHS = (
    320, 360, 380, 390, 411, 420, 421, 430, 440, 450, 480, 520, 521, 600,
    700, 768, 860, 1024,
)
MIN_IDENTITY_PX = 80
CHROME_CANDIDATES = (
    r"C:\Program Files\Google\Chrome\Application\chrome.exe",
    r"C:\Program Files (x86)\Google\Chrome\Application\chrome.exe",
    r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
    r"C:\Program Files\Microsoft\Edge\Application\msedge.exe",
)
ORIGIN = "http://chat-header.test"
CONTENT_TYPES = {
    ".css": "text/css",
    ".woff2": "font/woff2",
    ".txt": "text/plain",
}


def page_content_type(path: Path) -> str:
    return CONTENT_TYPES.get(path.suffix.lower(), "application/octet-stream")


def write_revision_site(repo: Path, revision: str, destination: Path) -> Path:
    """Materialize index.html and Social stylesheets for a git revision under destination/social."""
    destination.mkdir(parents=True, exist_ok=True)
    files = subprocess.check_output(
        ["git", "-C", str(repo), "ls-tree", "-r", "--name-only", revision, "site/social/"],
        text=True,
    ).splitlines()
    for path in files:
        if path != "site/social/index.html" and not path.endswith(".css"):
            continue
        relative = path.removeprefix("site/")
        content = subprocess.check_output(
            ["git", "-C", str(repo), "show", f"{revision}:site/{relative}"],
        )
        target = destination / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(content)
    return destination


def find_browser_executable() -> str | None:
    for candidate in CHROME_CANDIDATES:
        if Path(candidate).is_file():
            return candidate
    for command in ("google-chrome", "google-chrome-stable", "chromium", "chromium-browser", "chrome"):
        found = shutil.which(command)
        if found:
            return found
    return None


LAZY_CHAT_STYLES = (
    ('/social/styles/compact.css', ('/social/styles/thread.css',)),
    ('/social/styles/media.css', ('/social/styles/emoji-picker.css', '/social/styles/emoji-shortcuts.css')),
    ('/social/home.css', ('/social/styles/groups.css',)),
    ('/assets/app-color.css', ('/social/group-info.css', '/social/group-call.css')),
)


VERSION_PREFIX_RE = re.compile(r"/social/v/[0-9a-f]+/")


def version_prefix(html: str) -> str:
    """Return the /social/v/<hash>/ prefix when the shell uses the versioned tree."""
    match = VERSION_PREFIX_RE.search(html)
    return match.group(0) if match else ""


def with_chat_styles(html: str) -> str:
    """These fixtures disable social-app.js, so restore the CSS it injects lazily."""
    prefix = version_prefix(html)

    def asset(path: str) -> str:
        return prefix + path.lstrip("/") if prefix else path

    for anchor, paths in LAZY_CHAT_STYLES:
        actual_anchor = asset(anchor)
        missing = [path for path in paths if f'href="{asset(path)}"' not in html]
        marker = f'<link rel="stylesheet" href="{actual_anchor}">'
        if missing and marker in html:
            links = ''.join(f'<link rel="stylesheet" href="{asset(path)}">\n  ' for path in missing)
            html = html.replace(marker, links + marker, 1)
    settings_href = asset('/social/chat-settings.css')
    if f'href="{settings_href}"' not in html:
        html = html.replace('</head>', f'<link rel="stylesheet" href="{settings_href}">\n</head>', 1)
    return html


def route_static(route, site_dir: Path):
    request = route.request
    path = urlsplit(request.url).path
    if path in ("/social/", "/social/index.html"):
        page = (site_dir / "social/index.html").read_text(encoding="utf-8")
        route.fulfill(
            body=with_chat_styles(page),
            content_type="text/html",
        )
        return
    if path.startswith("/social/") and path.endswith(".css") and ".." not in path:
        route.fulfill(
            path=str(site_dir / path.lstrip("/")),
            content_type="text/css",
        )
        return
    if "/assets/fonts/" in path and path.endswith((".woff2", ".css")) and ".." not in path:
        for base in (site_dir, SITE):
            asset = base / path.lstrip("/")
            if asset.is_file():
                route.fulfill(path=str(asset), content_type=page_content_type(asset))
                return
    route.abort()


FORCE_THREAD_STATE = """
() => {
  const byId = (id) => document.getElementById(id);
  const setHidden = (id, hidden) => {
    const node = byId(id);
    if (node) node.hidden = hidden;
  };
  setHidden('welcome', true);
  setHidden('workspace', false);
  const workspace = byId('workspace');
  if (workspace) workspace.dataset.activeView = 'chat';
  setHidden('feed-panel', true);
  setHidden('messenger-workspace', false);
  const messenger = byId('messenger-workspace');
  if (messenger) messenger.dataset.chatView = 'thread';
  setHidden('chat-thread-empty', true);
  setHidden('chat-thread-active', false);
  const title = byId('chat-thread-title');
  if (title) title.textContent = 'Alice Nguyen';
  const status = byId('chat-thread-status');
  if (status) {
    status.textContent = 'Online';
    status.dataset.online = '1';
  }
  const avatar = byId('chat-thread-avatar');
  if (avatar) {
    const node = document.createElement('span');
    node.className = 'avatar-initial avatar-tone-0 avatar-sm';
    node.textContent = 'AN';
    node.setAttribute('aria-hidden', 'true');
    avatar.replaceChildren(node);
  }
  for (const id of [
    'chat-call-audio-btn',
    'chat-call-video-btn',
    'chat-archive-btn',
    'chat-wallpaper-btn',
    'chat-ask-open',
    'chat-settings-open',
  ]) {
    setHidden(id, false);
  }
  const askLabel = byId('chat-ask-label');
  if (askLabel) askLabel.textContent = 'Ask AI';
}
"""

MEASURE = """
() => {
  const byId = (id) => document.getElementById(id);
  const round = (value) => Math.round(value * 10) / 10;
  const box = (node) => {
    if (!node) return null;
    const rect = node.getBoundingClientRect();
    return {
      x: round(rect.x),
      width: round(rect.width),
      right: round(rect.right),
      display: getComputedStyle(node).display,
    };
  };
  const header = document.querySelector('.chat-thread-header');
  const identity = document.querySelector('.chat-thread-identity');
  const title = byId('chat-thread-title');
  const status = byId('chat-thread-status');
  const ask = byId('chat-ask-open');
  const headerRect = header.getBoundingClientRect();
  return {
    viewport: window.innerWidth,
    header: {
      rectWidth: round(headerRect.width),
      clientWidth: header.clientWidth,
      scrollWidth: header.scrollWidth,
      overflow: header.scrollWidth - header.clientWidth,
    },
    identity: {
      width: round(identity.getBoundingClientRect().width),
      clientWidth: identity.clientWidth,
    },
    title: {
      width: round(title.getBoundingClientRect().width),
      clientWidth: title.clientWidth,
      scrollWidth: title.scrollWidth,
      truncated: title.scrollWidth > title.clientWidth,
    },
    status: {
      width: round(status.getBoundingClientRect().width),
      clientWidth: status.clientWidth,
      scrollWidth: status.scrollWidth,
      truncated: status.scrollWidth > status.clientWidth + 1,
    },
    askClipped: ask ? Math.max(0, round(ask.getBoundingClientRect().right - headerRect.right)) : null,
    controls: {
      back: box(byId('chat-back-btn')),
      avatar: box(byId('chat-thread-avatar')),
      identity: box(identity),
      callAudio: box(byId('chat-call-audio-btn')),
      callVideo: box(byId('chat-call-video-btn')),
      archive: box(byId('chat-archive-btn')),
      wallpaper: box(byId('chat-wallpaper-btn')),
      options: box(byId('chat-settings-open')),
      ask: box(ask),
    },
  };
}
"""


def measure(browser, site_dir: Path, width: int) -> dict:
    with closing(browser.new_context(
        viewport={"width": width, "height": 800},
        reduced_motion="reduce",
        is_mobile=width < 768,
        has_touch=width < 768,
    )) as context:
        context.route("**/*", lambda route: route_static(route, site_dir))
        page = context.new_page()
        page.goto(ORIGIN + "/social/", wait_until="load")
        page.evaluate(FORCE_THREAD_STATE)
        page.evaluate("() => document.fonts.ready.then(() => true)")
        page.evaluate("() => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)))")
        return page.evaluate(MEASURE)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--baseline-rev", help="git revision to compare against (e.g. origin/main or a SHA)")
    parser.add_argument("--report", type=Path, help="write the measurement JSON to this path")
    parser.add_argument("--chrome", type=Path, help="explicit Chrome/Chromium executable path (auto-detected by default)")
    parser.add_argument("--engine", choices=("chromium", "webkit"), default="chromium")
    parser.add_argument("--widths", default=",".join(str(width) for width in DEFAULT_WIDTHS))
    parser.add_argument("--assert", dest="run_assertions", action="store_true", help="fail when layout regressions are found")
    args = parser.parse_args()
    widths = tuple(int(part) for part in args.widths.split(",") if part.strip())
    if args.chrome:
        chrome_path = str(args.chrome)
    elif args.engine == "chromium":
        chrome_path = find_browser_executable()
    else:
        chrome_path = None

    with tempfile.TemporaryDirectory(prefix="nexachat-header-baseline-") as temp_dir:
        baseline_dir = None
        if args.baseline_rev:
            baseline_dir = write_revision_site(REPO, args.baseline_rev, Path(temp_dir))

        with sync_playwright() as pw:
            launch_options = {"executable_path": chrome_path} if chrome_path else {}
            browser_type = pw.webkit if args.engine == "webkit" else pw.chromium
            with closing(browser_type.launch(**launch_options)) as browser:
                current_cases = [measure(browser, SITE, width) for width in widths]
                baseline_cases = (
                    [measure(browser, baseline_dir, width) for width in widths]
                    if baseline_dir else None
                )
                report = {
                    "browser": f"{args.engine} {browser.version}",
                    "current": current_cases,
                }
                if baseline_cases is not None:
                    report["baseline"] = baseline_cases
                    report["baseline_rev"] = args.baseline_rev

    if args.report:
        args.report.parent.mkdir(parents=True, exist_ok=True)
        args.report.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")

    def line(case: dict, label: str) -> str:
        header = case["header"]
        return (
            f"{label}@{case['viewport']}: identity={case['identity']['width']}px "
            f"title={case['title']['width']}px truncated={case['title']['truncated']} "
            f"statusTruncated={case['status']['truncated']} "
            f"header={header['scrollWidth']}/{header['clientWidth']} overflow={header['overflow']}px "
            f"askW={case['controls']['ask']['width'] if case['controls'].get('ask') else None}px "
            f"askClipped={case['askClipped']}px"
        )

    for index, case in enumerate(report["current"]):
        print(line(case, "current"))
        if baseline_cases is not None:
            print(line(baseline_cases[index], "baseline"))

    if args.run_assertions:
        failures = []
        baseline_by_width = {
            case["viewport"]: case for case in (baseline_cases or [])
        }
        for case in current_cases:
            width = case["viewport"]
            header = case["header"]
            if header["scrollWidth"] > header["clientWidth"]:
                failures.append(f"{width}px: header overflows by {header['overflow']}px")
            if header["scrollWidth"] > width:
                failures.append(f"{width}px: header extends past the viewport")
            if case["askClipped"] > 0.5:
                failures.append(f"{width}px: Ask control is clipped by {case['askClipped']}px")
            ask = case["controls"].get("ask")
            if ask and abs(ask["width"] - 44) > 0.5:
                failures.append(f"{width}px: Ask control is {ask['width']}px wide, expected the 44px icon button")
            if case["identity"]["width"] + 0.5 < MIN_IDENTITY_PX:
                failures.append(
                    f"{width}px: identity width {case['identity']['width']}px is narrower than "
                    f"{MIN_IDENTITY_PX}px"
                )
            if case["title"]["truncated"] and width <= 360:
                failures.append(f"{width}px: the full conversation title should fit on the narrow two-row header")
            if case["status"]["truncated"]:
                failures.append(f"{width}px: the presence status is truncated")
            baseline = baseline_by_width.get(width)
            if baseline:
                if case["header"]["overflow"] > baseline["header"]["overflow"]:
                    failures.append(
                        f"{width}px: overflow {case['header']['overflow']}px is worse than baseline "
                        f"{baseline['header']['overflow']}px"
                    )
                if case["identity"]["width"] + 0.5 < baseline["identity"]["width"]:
                    failures.append(
                        f"{width}px: identity width {case['identity']['width']}px is narrower than "
                        f"baseline {baseline['identity']['width']}px"
                    )
                if case["askClipped"] > baseline["askClipped"] + 0.5:
                    failures.append(
                        f"{width}px: Ask control clipping {case['askClipped']}px is worse than baseline "
                        f"{baseline['askClipped']}px"
                    )
        if failures:
            for failure in failures:
                print("FAIL:", failure)
            return 1
        print("PASS: chat thread header fits at every measured width")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

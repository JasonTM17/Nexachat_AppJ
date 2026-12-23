"""Headless Chromium evidence for web Shorts navigation placement and swipe speed.

Runs the real Social site CSS/JS with intercepted API traffic and the tiny local
MP4 fixture. No accounts, cookies or external services are used.

    python tools/site-tests/web_shorts_perf_nav.py --output <dir>

Set PLAYWRIGHT_CHROMIUM_EXECUTABLE (or --chromium) to pin a headless Chromium
binary; otherwise the locally installed Chrome channel is used.
"""

import argparse
import json
import os
import re
import time
from pathlib import Path
from urllib.parse import urlsplit

from playwright.sync_api import sync_playwright

from chat_continuity import ME, PEERS, STAMP, prepare_chat

VIDEO = Path(__file__).resolve().parents[2] / "server/src/test/resources/fixtures/feed_video_h264_64x48.mp4"
CAPTIONS = [
    "Buổi sáng bình yên ở Hà Nội",
    "Góc phố mùa thu",
    "Một ngày làm việc tập trung",
    "Cà phê chiều muộn",
    "Bầu trời sau cơn mưa",
    "Bếp nhỏ cuối tuần",
    "Chuyến tàu ven biển",
    "Đêm đọc sách",
]


def make_clips(count=8):
    authors = [ME, *[{"id": peer["userId"], "displayName": peer["displayName"]} for peer in PEERS]]
    clips = []
    for i in range(count):
        n = i + 1
        key = f"{n:08d}-1111-4111-8111-{n:012d}"
        media = f"{n:08x}-2222-4222-8222-{n:012x}"
        clips.append({
            "id": key,
            "body": f"Clip {n} — {CAPTIONS[i % len(CAPTIONS)]}",
            "author": authors[i % len(authors)],
            "createdAt": STAMP,
            "mine": i == 0,
            "reactions": [{"emoji": "❤️", "count": 2 + i, "mine": False}],
            "commentCount": 2,
            "video": {"url": f"/api/v1/feed/videos/{media}", "durationMs": 560, "mimeType": "video/mp4"},
        })
    return clips


def install_routes(page, clips, requests=None):
    def record(kind, clip):
        if requests is not None:
            requests.append({"kind": kind, "clip": clip["body"].split(" — ")[0], "id": clip["id"]})

    def list_route(route):
        record("list", {"body": "list", "id": "list"})
        route.fulfill(json={"items": clips, "nextCursor": None})

    def detail_handler(clip):
        def handler(route):
            record("detail", clip)
            route.fulfill(json=clip, headers={"Cache-Control": "no-store"})
        return handler

    def media_handler(clip):
        def handler(route):
            record("media", clip)
            route.fulfill(path=str(VIDEO), content_type="video/mp4", headers={"Cache-Control": "no-store"})
        return handler

    page.route("**/posts?*", list_route)
    for clip in clips:
        page.route("**/posts/" + clip["id"], detail_handler(clip))
        media_id = clip["video"]["url"].rsplit("/", 1)[-1]
        page.route("**/videos/" + media_id, media_handler(clip))

    page.route(re.compile(r"/posts/[0-9a-f-]{36}/comments\?limit=20"), lambda route: route.fulfill(
        json={"items": [
            {"id": "c1", "author": {"displayName": "Linh Nguyễn"}, "body": "Đẹp quá!", "createdAt": STAMP},
            {"id": "c2", "author": {"displayName": "An Trần"}, "body": "Lướt mượt thật.", "createdAt": STAMP},
        ], "nextCursor": None},
        headers={"Cache-Control": "no-store"},
    ))


MEASURE_JS = """() => {
  const rect = (selector) => {
    const el = document.querySelector(selector);
    if (!el) return null;
    const r = el.getBoundingClientRect();
    return {
      left: +r.left.toFixed(2), right: +r.right.toFixed(2), top: +r.top.toFixed(2), bottom: +r.bottom.toFixed(2),
      width: +r.width.toFixed(2), height: +r.height.toFixed(2),
      cx: +(r.left + r.width / 2).toFixed(2), cy: +(r.top + r.height / 2).toFixed(2),
    };
  };
  const overlap = (a, b) => (!a || !b) ? 0 : +(
    Math.max(0, Math.min(a.right, b.right) - Math.max(a.left, b.left)) *
    Math.max(0, Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top))
  ).toFixed(2);
  const stage = rect('#shorts-stage');
  const dialog = rect('#shorts-dialog');
  const nav = rect('.shorts-navigation');
  const previous = rect('#shorts-previous');
  const next = rect('#shorts-next');
  const postActions = rect('.shorts-post-actions');
  const details = rect('#shorts-details');
  const meta = rect('.shorts-meta');
  const like = rect('#shorts-like');
  const comments = rect('#shorts-comments');
  const video = rect('#shorts-player');
  return {
    theme: document.documentElement.dataset.theme || '',
    viewport: { width: innerWidth, height: innerHeight },
    stage, dialog, nav, previous, next, postActions, details, meta, like, comments, video,
    gapStageToNav: +(nav.left - stage.right).toFixed(2),
    gapNavToActions: +(postActions.left - nav.right).toFixed(2),
    gapNavToViewportRight: +(innerWidth - nav.right).toFixed(2),
    navCenterDeltaY: +(nav.cy - stage.cy).toFixed(2),
    navInsideStage: nav.left >= stage.left - 0.5 && nav.right <= stage.right + 0.5
      && nav.top >= stage.top - 0.5 && nav.bottom <= stage.bottom + 0.5,
    navInsideDialog: nav.left >= dialog.left - 0.5 && nav.right <= dialog.right + 0.5
      && nav.top >= dialog.top - 0.5 && nav.bottom <= dialog.bottom + 0.5,
    navInsideViewport: nav.left >= 0 && nav.right <= innerWidth && nav.top >= 0 && nav.bottom <= innerHeight,
    overlapNavStage: overlap(nav, stage),
    overlapNavDetails: overlap(nav, details),
    overlapNavMeta: overlap(nav, meta),
    overlapNavActions: overlap(nav, postActions),
    buttonSizes: [previous, next].map(button => [button.width, button.height]),
    buttonsEnabled: [document.getElementById('shorts-previous').disabled,
      document.getElementById('shorts-next').disabled],
    ariaLabels: [document.getElementById('shorts-previous').getAttribute('aria-label'),
      document.getElementById('shorts-next').getAttribute('aria-label')],
    dialogOverflowX: document.getElementById('shorts-dialog').scrollWidth
      - document.getElementById('shorts-dialog').clientWidth,
    activeCaption: document.getElementById('shorts-caption').textContent,
    counter: document.getElementById('shorts-counter').textContent,
  };
}"""

LATENCY_SCRIPT = """
(() => {
  const realFetch = window.fetch.bind(window);
  const stats = { detailDelayMs: 150, mediaDelayMs: 550, issued: [], aborted: [], completed: [] };
  window.__shortsPerf = stats;
  const label = (url) => {
    const path = new URL(url, location.href).pathname;
    return path;
  };
  window.fetch = (input, init = {}) => {
    const url = typeof input === 'string' ? input : (input && input.url) || '';
    const signal = init.signal;
    let delay = 0;
    if (/\\/posts\\/[0-9a-f-]{36}$/i.test(urlsplitPath(url))) delay = stats.detailDelayMs;
    else if (/\\/videos\\/[0-9a-f-]{36}$/i.test(urlsplitPath(url))) delay = stats.mediaDelayMs;
    if (!delay) return realFetch(input, init);
    function urlsplitPath(value) { try { return new URL(value, location.href).pathname; } catch { return ''; } }
    const entry = { path: label(url), t: performance.now() };
    stats.issued.push(entry);
    return new Promise((resolve, reject) => {
      if (signal && signal.aborted) {
        stats.aborted.push(entry);
        reject(new DOMException('Aborted', 'AbortError'));
        return;
      }
      const onAbort = () => {
        clearTimeout(timer);
        stats.aborted.push(entry);
        reject(new DOMException('Aborted', 'AbortError'));
      };
      const timer = setTimeout(() => {
        signal && signal.removeEventListener('abort', onAbort);
        realFetch(input, init).then((response) => {
          stats.completed.push(entry);
          resolve(response);
        }, reject);
      }, delay);
      signal && signal.addEventListener('abort', onAbort, { once: true });
    });
  };
})();
"""


def launch(pw, chromium_path):
    if chromium_path:
        return pw.chromium.launch(executable_path=chromium_path, args=["--no-sandbox"])
    return pw.chromium.launch(channel="chrome", args=["--no-sandbox"])


def layout_case(browser, width, height, theme, output, mobile=False, with_comments=False):
    context = browser.new_context(
        viewport={"width": width, "height": height}, color_scheme=theme,
        has_touch=mobile, is_mobile=mobile, reduced_motion="reduce",
    )
    page = context.new_page()
    page.set_default_timeout(12000)
    errors = prepare_chat(context, page)[0]
    clips = make_clips(8)
    requests = []
    install_routes(page, clips, requests)
    page.evaluate("theme => { document.documentElement.dataset.theme = theme; }", theme)
    if mobile:
        page.locator("#chat-back-btn").click()
    page.locator("#nav-tab-shorts").click()
    page.wait_for_function("""() => {
      const p = document.getElementById('shorts-player');
      return p && p.readyState >= 2 && !p.paused
        && document.getElementById('shorts-caption').textContent.startsWith('Clip 1')
        && document.getElementById('shorts-stage').getAttribute('aria-busy') === 'false';
    }""")
    page.wait_for_timeout(200)
    metrics = page.evaluate(MEASURE_JS)
    label = f"{width}x{height}-{theme}"
    shot = output / f"web-shorts-{label}.png"
    page.screenshot(path=str(shot))
    result = {"case": label, "screenshot": str(shot), "metrics": metrics}

    if mobile:
        assert metrics["navInsideStage"], metrics
        assert metrics["overlapNavDetails"] == 0, metrics
        assert metrics["overlapNavActions"] == 0, metrics
        assert metrics["navInsideViewport"], metrics
        assert all(size[0] >= 40 and size[1] >= 40 for size in metrics["buttonSizes"]), metrics["buttonSizes"]
    else:
        assert 8 <= metrics["gapStageToNav"] <= 20, metrics
        assert abs(metrics["navCenterDeltaY"]) <= 1, metrics
        assert metrics["navInsideDialog"] and metrics["navInsideViewport"], metrics
        assert metrics["overlapNavStage"] == 0, metrics
        assert metrics["overlapNavDetails"] == 0, metrics
        assert metrics["overlapNavMeta"] == 0, metrics
        assert metrics["overlapNavActions"] == 0, metrics
        assert all(abs(size[0] - 44) <= 0.5 and abs(size[1] - 44) <= 0.5 for size in metrics["buttonSizes"]), metrics["buttonSizes"]
        assert metrics["gapNavToViewportRight"] > 48, metrics
        assert metrics["gapNavToActions"] > 0, metrics
        assert metrics["ariaLabels"] == ["Video trước", "Video tiếp theo"], metrics["ariaLabels"]
        assert metrics["buttonsEnabled"] == [True, False], metrics["buttonsEnabled"]

    if with_comments:
        page.locator("#shorts-comments").click()
        page.wait_for_function("() => document.getElementById('shorts-dialog').dataset.commentsOpen === 'true'")
        page.wait_for_timeout(320)
        comment_metrics = page.evaluate(MEASURE_JS)
        comment_shot = output / f"web-shorts-{label}-comments.png"
        page.screenshot(path=str(comment_shot))
        result["comments"] = {"screenshot": str(comment_shot), "metrics": comment_metrics}
        assert comment_metrics["overlapNavDetails"] == 0, comment_metrics
        assert comment_metrics["dialogOverflowX"] <= 1, comment_metrics
    assert not errors, errors
    context.close()
    return result


def perf_case(browser, output):
    # Capable motion/connection profile: prefetch warming is part of the measured path.
    context = browser.new_context(viewport={"width": 1280, "height": 900}, color_scheme="dark", reduced_motion="no-preference")
    context.add_init_script(LATENCY_SCRIPT)
    page = context.new_page()
    page.set_default_timeout(15000)
    errors = prepare_chat(context, page)[0]
    clips = make_clips(8)
    requests = []
    install_routes(page, clips, requests)
    page.evaluate("() => { document.documentElement.dataset.theme = 'dark'; }")
    request_failed = []
    page.on("requestfailed", lambda request: request_failed.append({"url": request.url, "failure": request.failure}))

    t_open = time.perf_counter()
    page.locator("#nav-tab-shorts").click()
    page.wait_for_function("""() => {
      const p = document.getElementById('shorts-player');
      return p && p.readyState >= 2 && !p.paused
        && document.getElementById('shorts-counter').textContent === '1 / 8'
        && document.getElementById('shorts-stage').getAttribute('aria-busy') === 'false';
    }""")
    initial_open_ms = (time.perf_counter() - t_open) * 1000

    clip1_media = clips[0]["video"]["url"].rsplit("/", 1)[-1]
    clip2_media = clips[1]["video"]["url"].rsplit("/", 1)[-1]
    clip3_media = clips[2]["video"]["url"].rsplit("/", 1)[-1]
    # The adjacent clip warms only after active playback starts plus the short idle delay.
    page.wait_for_function("""(suffixes) => {
      const completed = window.__shortsPerf.completed.map(entry => entry.path);
      return suffixes.every(suffix => completed.filter(path => path.endsWith(suffix)).length === 1);
    }""", arg=[clips[0]["id"], clip1_media, clips[1]["id"], clip2_media])
    page.wait_for_timeout(300)
    after_open = page.evaluate("() => ({ perf: window.__shortsPerf, counter: document.getElementById('shorts-counter').textContent })")
    issued_paths = [entry["path"] for entry in after_open["perf"]["issued"]]
    assert sum(path.endswith(clips[0]["id"]) for path in issued_paths) == 1, issued_paths
    assert sum(path.endswith(clip1_media) for path in issued_paths) == 1, issued_paths
    assert sum(path.endswith(clips[1]["id"]) for path in issued_paths) == 1, issued_paths
    assert sum(path.endswith(clip2_media) for path in issued_paths) == 1, issued_paths
    assert not any(path.endswith(clips[2]["id"]) or path.endswith(clip3_media) for path in issued_paths), issued_paths
    assert len(after_open["perf"]["completed"]) == 4, after_open["perf"]

    # Clip 2 is warm: one synchronous key press must switch immediately.
    cached = page.evaluate("""() => {
      const dialog = document.getElementById('shorts-dialog');
      const player = document.getElementById('shorts-player');
      const before = { counter: document.getElementById('shorts-counter').textContent, src: player.src };
      const t0 = performance.now();
      dialog.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowDown', bubbles: true, cancelable: true }));
      const t1 = performance.now();
      return {
        before,
        elapsedMs: +(t1 - t0).toFixed(3),
        counter: document.getElementById('shorts-counter').textContent,
        caption: document.getElementById('shorts-caption').textContent,
        busy: document.getElementById('shorts-stage').getAttribute('aria-busy'),
        status: document.getElementById('shorts-status').textContent,
        srcChanged: player.src !== before.src,
      };
    }""")
    assert cached["before"]["counter"] == "1 / 8", cached
    assert cached["counter"] == "2 / 8", cached
    assert cached["caption"].startswith("Clip 2"), cached
    assert cached["busy"] == "false" and cached["status"] == "", cached
    assert cached["srcChanged"], cached
    # Clip 3 prefetch starts after the idle delay and stays in flight (media delay 550 ms).
    page.wait_for_function("""(suffixes) => {
      const issued = window.__shortsPerf.issued.map(entry => entry.path);
      return suffixes.every(suffix => issued.filter(path => path.endsWith(suffix)).length === 1);
    }""", arg=[clips[2]["id"], clip3_media])
    after_cached = page.evaluate("() => window.__shortsPerf")
    assert sum(entry["path"].endswith(clips[1]["id"]) for entry in after_cached["issued"]) == 1
    assert sum(entry["path"].endswith(clip2_media) for entry in after_cached["issued"]) == 1

    # Five rapid key presses from clip 2 while clip 3 is still prefetching.
    t_rapid = time.perf_counter()
    rapid_immediate = page.evaluate("""() => {
      const dialog = document.getElementById('shorts-dialog');
      const before = document.getElementById('shorts-counter').textContent;
      for (let i = 0; i < 5; i += 1) {
        dialog.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowDown', bubbles: true, cancelable: true }));
      }
      return {
        before,
        counter: document.getElementById('shorts-counter').textContent,
        caption: document.getElementById('shorts-caption').textContent,
        busy: document.getElementById('shorts-stage').getAttribute('aria-busy'),
      };
    }""")
    assert rapid_immediate["before"] == "2 / 8", rapid_immediate
    assert rapid_immediate["counter"] == "7 / 8", rapid_immediate
    assert rapid_immediate["caption"].startswith("Clip 2"), rapid_immediate
    assert rapid_immediate["busy"] == "true", rapid_immediate
    page.wait_for_function("""() => {
      const p = document.getElementById('shorts-player');
      return p && p.readyState >= 2 && !p.paused
        && document.getElementById('shorts-caption').textContent.startsWith('Clip 7')
        && document.getElementById('shorts-counter').textContent === '7 / 8'
        && document.getElementById('shorts-stage').getAttribute('aria-busy') === 'false';
    }""")
    rapid_settle_ms = (time.perf_counter() - t_rapid) * 1000
    clip6 = clips[5]
    clip6_media = clip6["video"]["url"].rsplit("/", 1)[-1]
    clip8 = clips[7]
    clip8_media = clip8["video"]["url"].rsplit("/", 1)[-1]
    # After settling, the idle delay warms clip 6 again (now previous) and clip 8 (next).
    page.wait_for_function("""(suffixes) => {
      const issued = window.__shortsPerf.issued.map(entry => entry.path);
      return issued.filter(path => path.endsWith(suffixes[0])).length === 2
        && issued.filter(path => path.endsWith(suffixes[1])).length === 2
        && issued.filter(path => path.endsWith(suffixes[2])).length === 1
        && issued.filter(path => path.endsWith(suffixes[3])).length === 1;
    }""", arg=[clip6["id"], clip6_media, clip8["id"], clip8_media])
    after_rapid = page.evaluate("""() => ({
      perf: window.__shortsPerf,
      counter: document.getElementById('shorts-counter').textContent,
      caption: document.getElementById('shorts-caption').textContent,
      src: document.getElementById('shorts-player').src,
      paused: document.getElementById('shorts-player').paused,
    })""")
    aborted_paths = [entry["path"] for entry in after_rapid["perf"]["aborted"]]
    issued_all = [entry["path"] for entry in after_rapid["perf"]["issued"]]
    completed_paths = [entry["path"] for entry in after_rapid["perf"]["completed"]]
    # Clips 3-5 were superseded before completion and never re-requested while out of window.
    for index in (2, 3, 4):
        clip = clips[index]
        media_id = clip["video"]["url"].rsplit("/", 1)[-1]
        assert sum(path.endswith(clip["id"]) for path in issued_all) == 1, (index, issued_all)
        assert sum(path.endswith(media_id) for path in issued_all) == 1, (index, issued_all)
        assert any(path.endswith(media_id) for path in aborted_paths), (index, aborted_paths)
        assert not any(path.endswith(media_id) for path in completed_paths), (index, completed_paths)
        if index >= 3:
            # Clips 4-5 were aborted synchronously before either delayed fetch was sent.
            assert any(path.endswith(clip["id"]) for path in aborted_paths), (index, aborted_paths)
            assert not any(path.endswith(clip["id"]) for path in completed_paths), (index, completed_paths)
    # Clip 6 was cancelled mid-flight, then prefetched once more as the previous neighbour of clip 7.
    assert sum(path.endswith(clip6["id"]) for path in issued_all) == 2, issued_all
    assert sum(path.endswith(clip6_media) for path in issued_all) == 2, issued_all
    assert sum(path.endswith(clip6["id"]) for path in aborted_paths) == 1, aborted_paths
    assert sum(path.endswith(clip6_media) for path in aborted_paths) == 1, aborted_paths
    # The fresh clip 6 prefetch starts after settling and is still in flight when sampled.
    clip7 = clips[6]
    clip7_media = clip7["video"]["url"].rsplit("/", 1)[-1]
    assert sum(path.endswith(clip7["id"]) for path in issued_all) == 1, issued_all
    assert sum(path.endswith(clip7_media) for path in issued_all) == 1, issued_all
    assert sum(path.endswith(clip7["id"]) for path in completed_paths) == 1, completed_paths
    assert sum(path.endswith(clip7_media) for path in completed_paths) == 1, completed_paths
    # Clip 8 is prefetched once as the new next neighbour; clip 6 once as the previous neighbour.
    assert sum(path.endswith(clips[7]["id"]) for path in issued_all) == 1, issued_all
    assert sum(path.endswith(clip8_media) for path in issued_all) == 1, issued_all

    shot = output / "web-shorts-rapid-settle-1280x900-dark.png"
    page.screenshot(path=str(shot))
    assert not errors, errors
    context.close()
    return {
        "delaysMs": {"detail": 150, "media": 550},
        "initialOpenMs": round(initial_open_ms, 1),
        "cachedSwipeMs": cached["elapsedMs"],
        "cachedState": cached,
        "rapidImmediate": rapid_immediate,
        "rapidSettleMs": round(rapid_settle_ms, 1),
        "rapidFinal": after_rapid,
        "abortedCount": len(aborted_paths),
        "requestFailed": request_failed,
        "screenshot": str(shot),
        "issuedPaths": issued_all,
    }


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--chromium", default=os.environ.get("PLAYWRIGHT_CHROMIUM_EXECUTABLE", ""))
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    results = {"layout": [], "perf": None}
    with sync_playwright() as pw:
        browser = launch(pw, args.chromium)
        for width, height, theme, mobile in [
            (1280, 900, "dark", False),
            (1280, 900, "light", False),
            (1440, 900, "dark", False),
            (1440, 900, "light", False),
            (1024, 768, "dark", False),
            (1024, 768, "light", False),
            (390, 844, "dark", True),
            (390, 844, "light", True),
        ]:
            results["layout"].append(layout_case(
                browser, width, height, theme, args.output,
                mobile=mobile, with_comments=(width == 1280 and theme == "dark"),
            ))
            print(f"PASS layout {width}x{height} {theme}")
        results["perf"] = perf_case(browser, args.output)
        print("PASS perf rapids", results["perf"]["rapidSettleMs"], "ms")
        browser.close()
    (args.output / "web-shorts-measurements.json").write_text(
        json.dumps(results, indent=2, ensure_ascii=False), encoding="utf-8")
    print("wrote", args.output / "web-shorts-measurements.json")


if __name__ == "__main__":
    main()

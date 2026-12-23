"""Local, three-peer Chromium media smoke test. No external endpoints or real devices."""
import argparse
import json
import time
from pathlib import Path
from urllib.parse import urlsplit

from playwright.sync_api import sync_playwright

SITE = Path(__file__).resolve().parents[2] / "site" / "social"
ORIGIN = "https://call.test"
APK = "https://appassets.androidplatform.net/group-call/"
ACTIVITY = SITE.parents[1] / "android/app/src/main/java/com/nexachat/feature/groupcall/GroupCallActivity.java"


class LocalRoom:
    """Implements the room contract in memory. Chromium performs actual WebRTC."""

    def __init__(self):
        self.members = {}
        self.signals = []

    def request(self, actor, path, message):
        assert path.startswith("/chat/conversations/test/group-call/")
        op = path.rsplit("/", 1)[-1]
        if op == "join":
            self.members[actor] = {
                "displayName": {"a": "An", "b": "Bình", "c": "Chi"}[actor],
                "sessionId": actor,
                "video": message["video"],
            }
        else:
            assert actor == message["sessionId"]
        if op == "leave":
            self.members.pop(actor)
            return {}
        if op == "signal":
            self.signals.append({"seq": len(self.signals) + 1, "from": actor,
                                 "to": message["to"], "payload": message["payload"]})
            return {}
        assert op in ("join", "poll")
        return {
            "sessionId": actor,
            # Match Spring Boot CallIceConfig.IceServer JSON shape (null username/credential for STUN).
            "iceServers": [{"urls": ["stun:stun.l.google.com:19302"], "username": None, "credential": None}],
            "peers": [m for key, m in self.members.items() if key != actor],
            "signals": [s for s in self.signals if s["to"] == actor and s["seq"] > message.get("after", 0)],
        }


def serve(route):
    url = urlsplit(route.request.url)
    if route.request.url == APK + "index.html":
        html = ACTIVITY.read_text(encoding="utf-8").split('String HTML = """', 1)[1].split('"""', 1)[0]
        route.fulfill(body=html, content_type="text/html", headers={
            "Content-Security-Policy": "default-src 'none'; script-src 'self'; style-src 'self'; "
                                       "media-src blob:; frame-src 'none'; base-uri 'none'; form-action 'none'"
        })
    elif route.request.url in {APK + "group-call.js", APK + "group-call.css"}:
        route.fulfill(path=SITE / url.path.split("/")[-1],
                      content_type="text/javascript" if url.path.endswith(".js") else "text/css")
    elif url.hostname != "call.test":
        route.abort()
    elif url.path == "/":
        route.fulfill(body='<!doctype html><html lang="vi"><meta charset="utf-8">'
                           '<link rel="stylesheet" href="/group-call.css"><body></body></html>',
                      content_type="text/html")
    elif url.path in {"/group-call.js", "/group-call.css"}:
        route.fulfill(path=SITE / url.path[1:],
                      content_type="text/javascript" if url.path.endswith(".js") else "text/css")
    else:
        route.abort()


def wait_for_state(page, expression):
    # Chromium disallows wait_for_function's internal eval in the APK fixture.
    # Evaluate the same condition directly without changing its CSP.
    deadline = time.monotonic() + 24
    while time.monotonic() < deadline:
        if page.evaluate(expression):
            return
        page.wait_for_timeout(100)
    state = page.evaluate("""() => ({
      status: document.querySelector('.gc-status')?.textContent,
      visible: document.visibilityState,
      tracks: [...document.querySelectorAll('video')].map(v => ({
        local: v.classList.contains('gc-self'),
        media: v.srcObject?.getTracks().map(t => [t.kind, t.readyState, t.muted, t.enabled]),
      })),
    })""")
    raise AssertionError(f"{page.url} timed out waiting for {expression}: {state}")


def install_video_source(page, actor):
    """Windows Chrome's fake camera can end after one frame even in a single tab.

    Replace only camera input. Chromium still provides the fake microphone,
    real MediaStreamTracks, encoding, peer connections and decoding.
    """
    page.evaluate("""actor => {
      const devices = navigator.mediaDevices;
      const getMedia = devices.getUserMedia.bind(devices);
      devices.getUserMedia = async ({audio, video}) => {
        const stream = audio ? await getMedia({audio}) : new MediaStream();
        if (!video) return stream;
        const canvas = document.createElement('canvas');
        canvas.width = 480;
        canvas.height = 360;
        const ctx = canvas.getContext('2d');
        const track = canvas.captureStream(15).getVideoTracks()[0];
        stream.addTrack(track);
        let frame = 0;
        const draw = () => {
          if (track.readyState === 'ended') return;
          ctx.fillStyle = actor === 'b' ? '#076a66' : '#673b88';
          ctx.fillRect(0, 0, canvas.width, canvas.height);
          ctx.fillStyle = 'white';
          ctx.textAlign = 'center';
          ctx.font = 'bold 44px sans-serif';
          ctx.fillText(actor.toUpperCase(), 240, 174);
          ctx.font = '22px monospace';
          ctx.fillText(String(++frame), 240, 210);
          ctx.beginPath();
          ctx.arc(240 + 50 * Math.sin(frame / 6), 265, 12, 0, 2 * Math.PI);
          ctx.fill();
          setTimeout(draw, 65);
        };
        draw();
        return stream;
      };
    }""", actor)


def browser_smoke(browsers, output):
    room = LocalRoom()
    pages = {}
    errors = []
    # Give each client its own media process, camera and independent origin storage.
    for browser, (actor, video) in zip(browsers, [("a", False), ("b", True), ("c", True)], strict=True):
        context = browser.new_context(permissions=["microphone", "camera"])
        page = context.new_page()
        page.bring_to_front()
        page.set_viewport_size({"width": 320 if actor == "a" else 390, "height": 640})
        pages[actor] = page
        page.set_default_timeout(24000)
        page.route("**/*", serve)
        page.on("pageerror", lambda exc, key=actor: errors.append(f"{key}: {exc}"))
        page.expose_function("signalRequest", lambda path, body, key=actor: room.request(key, path, body))
        page.goto(APK + "index.html" if actor == "c" else ORIGIN)
        if video:
            install_video_source(page, actor)
        if actor == "c":
            # Exercise the JS half of the Android message channel and local asset restrictions.
            page.evaluate("""video => {
              const { port1, port2 } = new MessageChannel();
              window.hostPort = port1;
              port1.onmessage = async ({data}) => {
                if (data === 'ready' || data === 'close') {
                  window[data + 'Received'] = true;
                  return;
                }
                const {id, operation, body} = JSON.parse(data);
                const result = await window.signalRequest('/chat/conversations/test/group-call/' + operation, body);
                port1.postMessage(JSON.stringify({id, status: 200, result}));
              };
              window.postMessage(JSON.stringify({conversationId:'test', video, lang:'vi'}), location.origin, [port2]);
            }""", video)
            wait_for_state(page, "window.readyReceived")
        else:
            page.evaluate("""async video => {
              const { startGroupCall } = await import('/group-call.js');
              const client = { request: (path, {body}) => window.signalRequest(path, body) };
              window.leave = startGroupCall({ conversationId:'test', client, doc:document, win:window, video, lang:'vi' });
            }""", video)
        try:
            wait_for_state(page, "!document.querySelector('[data-icon=mic]').disabled")
        except AssertionError as failure:
            raise AssertionError(f"Peer {actor} did not join. Page errors {errors}") from failure
        page.evaluate("window.localTracks = document.querySelector('.gc-self').srcObject.getTracks()")
    for actor, page in pages.items():
        wait_for_state(page, """() => {
          const videos = [...document.querySelectorAll('video:not(.gc-self)')];
          return videos.length === 2 && videos.every(v => !v.paused && v.currentTime > 0
              && v.srcObject?.getAudioTracks().some(t => t.readyState === 'live' && !t.muted))
              && document.querySelectorAll('.gc-visible').length === 2
              && [...document.querySelectorAll('.gc-visible')].every(v =>
                  v.videoWidth > 0 && v.videoHeight > 0 && v.readyState >= 2
                  && v.getVideoPlaybackQuality().totalVideoFrames > 1);
        }""")
        page.evaluate("""window.initialFrames = [...document.querySelectorAll('.gc-visible')]
            .map(v => [v, v.getVideoPlaybackQuality().totalVideoFrames])""")
        wait_for_state(page, """() => initialFrames.length === 2 && initialFrames.every(([v, start]) =>
            v.classList.contains('gc-visible') && v.getVideoPlaybackQuality().totalVideoFrames > start + 2)""")
        print(actor, page.evaluate("""initialFrames.map(([v, start]) =>
            [v.videoWidth, v.videoHeight, start, v.getVideoPlaybackQuality().totalVideoFrames])"""))
        assert page.evaluate("document.querySelector('dialog').scrollWidth <= innerWidth")
        if output:
            output.mkdir(exist_ok=True, parents=True)
            page.screenshot(path=output / f"group-call-{actor}.png")
    assert not pages["a"].locator("[data-icon=camera]").is_visible()
    pages["b"].locator("[data-icon=mic]").click()
    pages["b"].locator("[data-icon=camera]").click()
    pages["a"].get_by_text("Đã tắt mic", exact=True).wait_for()
    pages["a"].wait_for_function("document.querySelectorAll('.gc-visible').length === 1")
    pages["b"].locator("[data-icon=camera]").click()
    pages["a"].wait_for_function("document.querySelectorAll('.gc-visible').length === 2")
    pages["b"].locator("[data-icon=leave]").click()
    pages["a"].wait_for_function("document.querySelectorAll('.gc-tile').length === 2")
    pages["c"].keyboard.press("Escape")
    wait_for_state(pages["c"], "window.closeReceived")
    pages["a"].wait_for_function("document.querySelectorAll('.gc-tile').length === 1")
    pages["a"].evaluate("window.leave()")
    for page in pages.values():
        wait_for_state(page, "!document.querySelector('.gc-room') && localTracks.every(t => t.readyState === 'ended')")
    assert not room.members and not errors, errors
    offers = [s for s in room.signals if json.loads(s["payload"]).get("description", {}).get("type") == "offer"]
    assert {(s["from"], s["to"]) for s in offers} == {("a", "b"), ("a", "c"), ("b", "c")}
    print("PASS 3 Chromium peers including simulated Android port, mixed media, mute, camera, exit, device cleanup")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--executable", type=Path)
    parser.add_argument("--channel")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    with sync_playwright() as pw:
        # All three tabs must keep processing frames and signaling while the
        # last peer is in front. These flags do not grant media permissions.
        launch_opts = {
            "args": ["--use-fake-device-for-media-stream", "--use-fake-ui-for-media-stream",
                     "--autoplay-policy=no-user-gesture-required", "--disable-background-timer-throttling",
                     "--disable-renderer-backgrounding", "--disable-backgrounding-occluded-windows"],
        }
        if args.executable:
            launch_opts["executable_path"] = args.executable
        elif args.channel:
            launch_opts["channel"] = args.channel
        browsers = [pw.chromium.launch(**launch_opts) for _ in range(3)]
        try:
            browser_smoke(browsers, args.output)
        finally:
            for browser in browsers:
                browser.close()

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


def room_metrics(page):
    return page.evaluate("""() => {
      const room = document.querySelector('dialog.gc-room');
      if (!room) return null;
      const rect = el => { const r = el.getBoundingClientRect(); return [r.left, r.top, r.width, r.height, r.right, r.bottom]; };
      const grid = room.querySelector('.gc-grid');
      const controls = room.querySelector('.gc-controls');
      const visible = el => el.getClientRects().length > 0;
      const buttons = [...controls.querySelectorAll('.gc-control')].filter(visible).map(el => {
        const r = el.getBoundingClientRect();
        const label = el.querySelector('.gc-label');
        return {
          rect: [r.left, r.top, r.width, r.height, r.right, r.bottom],
          labelOverflow: label ? label.scrollWidth - label.clientWidth : 0,
        };
      });
      const pip = room.querySelector('.gc-local');
      const tiles = [...grid.querySelectorAll('.gc-tile:not(.gc-local)')].map(el => {
        const r = el.getBoundingClientRect(); return [r.left, r.top, r.width, r.height, r.right, r.bottom];
      });
      return {
        viewport: [innerWidth, innerHeight], room: rect(room), grid: rect(grid), controls: rect(controls),
        buttons, pip: rect(pip), tiles, radius: getComputedStyle(room).borderTopLeftRadius,
        overflow: [room.scrollWidth, room.clientWidth, document.documentElement.scrollWidth, innerWidth],
        count: grid.dataset.count,
      };
    }""")


def assert_fullscreen_room(metrics, label, expected_controls):
    assert metrics, label
    vw, vh = metrics["viewport"]
    left, top, width, height, right, bottom = metrics["room"]
    assert abs(left) <= 1 and abs(top) <= 1, (label, "room does not start at viewport origin", metrics["room"])
    assert abs(width - vw) <= 1 and abs(height - vh) <= 1, (label, "room does not fill viewport", metrics["room"], vw, vh)
    assert abs(right - vw) <= 1.5 and abs(bottom - vh) <= 1.5, (label, "room overflows viewport", metrics["room"])
    assert metrics["radius"] == "0px", (label, "room must be edge-to-edge", metrics["radius"])
    room_scroll, room_client, doc_scroll, _ = metrics["overflow"]
    assert room_scroll <= room_client + 1, (label, "room horizontal overflow", metrics["overflow"])
    assert doc_scroll <= vw + 1, (label, "page horizontal overflow", metrics["overflow"])
    buttons = metrics["buttons"]
    assert len(buttons) == expected_controls, (label, "visible controls", len(buttons))
    for button in buttons:
        rect = button["rect"]
        assert rect[2] >= 44 and rect[3] >= 44, (label, "touch target", button)
        assert rect[0] >= -0.5 and rect[4] <= vw + 0.5 and rect[1] >= -0.5 and rect[5] <= vh + 0.5, (label, "button outside viewport", button)
        assert button["labelOverflow"] <= 1, (label, "control label clipped", button)
    controls = metrics["controls"]
    assert controls[1] >= metrics["grid"][1] and controls[5] <= vh + 1, (label, "dock below stage", controls, metrics["grid"])
    grid = metrics["grid"]
    assert grid[2] > vw * 0.9 and grid[3] > vh * 0.4, (label, "stage must fill most of the room", grid)
    pip = metrics["pip"]
    assert pip[2] <= grid[2] * 0.45 and pip[3] <= grid[3] * 0.45, (label, "self preview must be compact PiP", pip)
    assert pip[0] >= grid[0] - 1 and pip[4] <= grid[4] + 1 and pip[1] >= grid[1] - 1, (label, "PiP outside stage", pip)
    tiles = metrics["tiles"]
    assert len(tiles) >= 1, (label, "remote tiles present")
    tile_area = sum(t[2] * t[3] for t in tiles)
    assert tile_area / (grid[2] * grid[3]) > 0.8, (label, "remote tiles must own the stage", tile_area, grid[2] * grid[3])
    for tile in tiles:
        assert tile[0] >= grid[0] - 1 and tile[4] <= grid[4] + 1 and tile[1] >= grid[1] - 1 and tile[5] <= grid[5] + 2, (label, "tile outside stage", tile, grid)
    return metrics


def audio_geometry(page):
    return page.evaluate("""() => {
      const room = document.querySelector('dialog.gc-room');
      const panel = room?.querySelector('#gc-audio-panel');
      if (!room || !panel) return null;
      const rect = el => { const r = el.getBoundingClientRect(); return [r.left, r.top, r.width, r.height, r.right, r.bottom]; };
      const visible = el => !!el && el.getClientRects().length > 0;
      const mic = room.querySelector('#gc-audio-mic');
      const speaker = room.querySelector('#gc-audio-speaker');
      const options = sel => sel ? [...sel.options].map(o => [o.value, o.textContent]) : [];
      const selfVideo = room.querySelector('.gc-self');
      return {
        open: !panel.hidden, panel: rect(panel), viewport: [innerWidth, innerHeight],
        scroll: [panel.scrollWidth, panel.clientWidth, panel.scrollHeight, panel.clientHeight],
        expanded: room.querySelector('[data-icon=audio]').getAttribute('aria-expanded'),
        focused: document.activeElement?.className || '',
        micVisible: visible(mic), micDisabled: mic.disabled, micValue: mic.value, micOptions: options(mic),
        speakerVisible: visible(speaker), speakerDisabled: speaker.disabled, speakerValue: speaker.value, speakerOptions: options(speaker),
        gainValue: room.querySelector('#gc-audio-mic-gain').value,
        gainText: room.querySelector('#gc-audio-mic-gain').closest('.gc-audio-field').querySelector('output').textContent,
        volumeValue: room.querySelector('#gc-audio-speaker-volume').value,
        volumeText: room.querySelector('#gc-audio-speaker-volume').closest('.gc-audio-field').querySelector('output').textContent,
        noiseChecked: room.querySelector('#gc-audio-noise').checked,
        echoChecked: room.querySelector('#gc-audio-echo').checked,
        autoGainChecked: room.querySelector('#gc-audio-auto-gain').checked,
        status: room.querySelector('.gc-audio-status').textContent,
        remoteAudio: [...room.querySelectorAll('video.gc-player:not(.gc-self)')].map(v => ({
          volume: v.volume, muted: v.muted, paused: v.paused, sink: v.sinkId ?? '',
          audio: v.srcObject ? v.srcObject.getAudioTracks().map(t => [t.readyState, t.muted, t.enabled]) : []
        })),
        localAudio: selfVideo?.srcObject ? selfVideo.srcObject.getAudioTracks().map(t => [t.readyState, t.muted, t.enabled, t.id]) : [],
      };
    }""")


def assert_audio_panel_bounds(info, label):
    assert info and info["open"], (label, "audio panel must be open")
    left, top, width, height, right, bottom = info["panel"]
    vw, vh = info["viewport"]
    assert left >= -0.5 and top >= -0.5 and right <= vw + 0.5 and bottom <= vh + 0.5, (label, "audio panel outside viewport", info["panel"], info["viewport"])
    assert width >= 240 and height >= 160, (label, "audio panel too small", info["panel"])
    assert info["scroll"][0] <= info["scroll"][1] + 1, (label, "audio panel horizontal overflow", info["scroll"])


def all_remote_audio_live(info):
    return bool(info["remoteAudio"]) and all(
        entry["audio"] and all(track[0] == "live" and not track[1] for track in entry["audio"])
        for entry in info["remoteAudio"]
    )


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
    # Full-screen/full-face layout: the web room covers the whole viewport at
    # phone, landscape and desktop sizes; remote tiles own the stage and self is PiP.
    layout = {}
    for actor, page in pages.items():
        label = f"{actor}-mobile"
        layout[label] = assert_fullscreen_room(room_metrics(page), label, 4 if actor in ("b", "c") else 3)
    pages["a"].set_viewport_size({"width": 1280, "height": 900})
    pages["a"].wait_for_timeout(200)
    layout["a-desktop"] = assert_fullscreen_room(room_metrics(pages["a"]), "a-desktop", 3)
    if output:
        pages["a"].screenshot(path=output / "group-call-desktop-a.png")
    pages["a"].set_viewport_size({"width": 844, "height": 390})
    pages["a"].wait_for_timeout(200)
    layout["a-landscape"] = assert_fullscreen_room(room_metrics(pages["a"]), "a-landscape", 3)
    if output:
        pages["a"].screenshot(path=output / "group-call-landscape-a.png")
    pages["a"].set_viewport_size({"width": 320, "height": 640})
    pages["a"].wait_for_timeout(180)

    # In-call audio customization on a normal web peer.
    page_b = pages["b"]
    page_b.locator("[data-icon=audio]").click()
    page_b.locator("#gc-audio-panel").wait_for(state="visible")
    info = audio_geometry(page_b)
    assert info["open"] and info["expanded"] == "true", info
    assert "gc-audio-close" in info["focused"], info["focused"]
    assert_audio_panel_bounds(info, "b-mobile-audio")
    assert info["micVisible"] and not info["micDisabled"] and len(info["micOptions"]) >= 3, info
    assert info["speakerVisible"] and not info["speakerDisabled"] and len(info["speakerOptions"]) >= 3, info
    assert info["gainValue"] == "100" and info["gainText"] == "100%", info
    assert info["volumeValue"] == "100" and info["volumeText"] == "100%", info
    if output:
        page_b.screenshot(path=output / "group-call-mobile-audio-panel.png")

    before_track = page_b.evaluate("document.querySelector('.gc-self').srcObject.getAudioTracks()[0].id")
    mic_target = next(value for value, _ in info["micOptions"] if value)
    page_b.locator("#gc-audio-mic").select_option(mic_target)
    wait_for_state(page_b, """() => {
      const t = document.querySelector('.gc-self').srcObject?.getAudioTracks()[0];
      return t && t.readyState === 'live' && t.enabled && t.id !== %s &&
        document.querySelector('.gc-audio-status').textContent === '';
    }""" % json.dumps(before_track))
    info = audio_geometry(page_b)
    assert info["micValue"] == mic_target and info["status"] == "", info
    assert info["localAudio"] and info["localAudio"][0][0] == "live" and info["localAudio"][0][2] is True, info
    assert all_remote_audio_live(info), info["remoteAudio"]

    page_b.locator("#gc-audio-speaker-volume").evaluate(
        "el => { el.value = '35'; el.dispatchEvent(new Event('input', { bubbles: true })); }")
    page_b.wait_for_timeout(80)
    info = audio_geometry(page_b)
    assert info["volumeValue"] == "35" and info["volumeText"] == "35%", info
    assert all(abs(entry["volume"] - 0.35) < 0.001 for entry in info["remoteAudio"]), info["remoteAudio"]

    speaker_target = next(value for value, _ in info["speakerOptions"] if value)
    page_b.locator("#gc-audio-speaker").select_option(speaker_target)
    wait_for_state(page_b, """() => {
      const room = document.querySelector('dialog.gc-room');
      return room.querySelector('#gc-audio-speaker').value === %s &&
        room.querySelector('.gc-audio-status').textContent === '';
    }""" % json.dumps(speaker_target))
    page_b.wait_for_timeout(150)
    info = audio_geometry(page_b)
    assert info["speakerValue"] == speaker_target and info["status"] == "", info
    assert all(entry["sink"] == speaker_target for entry in info["remoteAudio"]), info["remoteAudio"]
    assert all_remote_audio_live(info), info["remoteAudio"]

    noise_before = info["localAudio"][0][3]
    page_b.locator("#gc-audio-noise").click()
    # Chromium/WebView recapture the microphone (new track id) because live
    # applyConstraints is ignored; browsers that honor it keep the id and flip
    # getSettings().noiseSuppression. Accept either completion signal.
    wait_for_state(page_b, """() => {
      const room = document.querySelector('dialog.gc-room');
      const t = room.querySelector('.gc-self').srcObject?.getAudioTracks()[0];
      const settings = t?.getSettings?.() || {};
      return room.querySelector('#gc-audio-noise').checked === false &&
        room.querySelector('.gc-audio-status').textContent === '' &&
        t && t.readyState === 'live' && t.enabled &&
        (t.id !== %s || settings.noiseSuppression === false);
    }""" % json.dumps(noise_before))
    info = audio_geometry(page_b)
    assert info["noiseChecked"] is False and info["status"] == "", info
    noise_off_track = info["localAudio"][0][3]
    page_b.locator("#gc-audio-noise").click()
    wait_for_state(page_b, """() => {
      const room = document.querySelector('dialog.gc-room');
      const t = room.querySelector('.gc-self').srcObject?.getAudioTracks()[0];
      const settings = t?.getSettings?.() || {};
      return room.querySelector('#gc-audio-noise').checked === true &&
        room.querySelector('.gc-audio-status').textContent === '' &&
        t && t.readyState === 'live' && t.enabled &&
        (t.id !== %s || settings.noiseSuppression === true);
    }""" % json.dumps(noise_off_track))
    info = audio_geometry(page_b)
    assert info["noiseChecked"] is True and info["status"] == "", info
    assert all_remote_audio_live(info), info["remoteAudio"]

    gain_before = info["localAudio"][0][3]
    page_b.locator("#gc-audio-mic-gain").focus()
    page_b.keyboard.press("End")
    wait_for_state(page_b, """() => {
      const room = document.querySelector('dialog.gc-room');
      const t = room.querySelector('.gc-self').srcObject?.getAudioTracks()[0];
      return t && t.readyState === 'live' && t.enabled && t.id !== %s &&
        room.querySelector('.gc-audio-status').textContent === '';
    }""" % json.dumps(gain_before))
    info = audio_geometry(page_b)
    assert info["gainValue"] == "150" and info["gainText"] == "150%", info
    assert info["localAudio"] and info["localAudio"][0][0] == "live" and info["localAudio"][0][2] is True, info
    assert all_remote_audio_live(info), info["remoteAudio"]
    assert_audio_panel_bounds(info, "b-mobile-audio-gain")

    page_b.set_viewport_size({"width": 1280, "height": 900})
    page_b.wait_for_timeout(220)
    info_desktop = audio_geometry(page_b)
    assert_audio_panel_bounds(info_desktop, "b-desktop-audio")
    if output:
        page_b.screenshot(path=output / "group-call-desktop-audio.png")
    page_b.set_viewport_size({"width": 390, "height": 640})
    page_b.wait_for_timeout(200)

    page_b.locator("#gc-audio-reset").click()
    wait_for_state(page_b, """() => {
      const room = document.querySelector('dialog.gc-room');
      const self = room.querySelector('.gc-self');
      return room.querySelector('#gc-audio-mic').value === '' &&
        room.querySelector('#gc-audio-speaker').value === '' &&
        room.querySelector('#gc-audio-mic-gain').value === '100' &&
        room.querySelector('#gc-audio-speaker-volume').value === '100' &&
        room.querySelector('.gc-audio-status').textContent === '' &&
        self.srcObject?.getAudioTracks().some(t => t.readyState === 'live' && t.enabled) &&
        [...room.querySelectorAll('video.gc-player:not(.gc-self)')].every(v =>
          Math.abs(v.volume - 1) < 0.001 && v.srcObject?.getAudioTracks().some(t => t.readyState === 'live'));
    }""")
    info = audio_geometry(page_b)
    assert info["gainText"] == "100%" and info["volumeText"] == "100%", info
    assert info["noiseChecked"] is True and info["echoChecked"] is True and info["autoGainChecked"] is True, info
    assert info["micValue"] == "" and info["speakerValue"] == "", info
    assert all(abs(entry["volume"] - 1) < 0.001 for entry in info["remoteAudio"]), info["remoteAudio"]
    assert all(entry["sink"] == "" for entry in info["remoteAudio"]), info["remoteAudio"]
    assert all_remote_audio_live(info), info["remoteAudio"]
    if output:
        page_b.screenshot(path=output / "group-call-mobile-audio.png")

    page_b.keyboard.press("Escape")
    page_b.locator("#gc-audio-panel").wait_for(state="hidden")
    page_b.wait_for_timeout(120)
    assert page_b.locator("dialog.gc-room").is_visible(), "Escape must close only the audio panel first"
    wait_for_state(pages["a"], """() => [...document.querySelectorAll('.gc-player:not(.gc-self)')]
        .every(v => v.srcObject?.getAudioTracks().some(t => t.readyState === 'live' && !t.muted))""")

    page_b.set_viewport_size({"width": 320, "height": 640})
    page_b.wait_for_timeout(200)
    layout["b-320"] = assert_fullscreen_room(room_metrics(page_b), "b-320", 4)
    if output:
        page_b.screenshot(path=output / "group-call-320-b.png")
    page_b.set_viewport_size({"width": 390, "height": 640})
    page_b.wait_for_timeout(200)

    # Simulated Android WebView peer: microphone picker works, output sink picker is hidden.
    page_c = pages["c"]
    page_c.locator("[data-icon=audio]").click()
    page_c.locator("#gc-audio-panel").wait_for(state="visible")
    info_c = audio_geometry(page_c)
    assert info_c["open"] and info_c["expanded"] == "true", info_c
    assert info_c["micVisible"] and not info_c["micDisabled"] and len(info_c["micOptions"]) >= 2, info_c
    assert not info_c["speakerVisible"], "simulated Android WebView must hide the unsupported output picker"
    assert_audio_panel_bounds(info_c, "c-apk-audio")
    assert all_remote_audio_live(info_c), info_c["remoteAudio"]
    if output:
        page_c.screenshot(path=output / "group-call-apk-audio.png")
    before_apk_track = info_c["localAudio"][0][3]
    apk_mic_target = next(value for value, _ in info_c["micOptions"] if value)
    page_c.locator("#gc-audio-mic").select_option(apk_mic_target)
    wait_for_state(page_c, """() => {
      const room = document.querySelector('dialog.gc-room');
      const t = room.querySelector('.gc-self').srcObject?.getAudioTracks()[0];
      return t && t.readyState === 'live' && t.enabled && t.id !== %s &&
        room.querySelector('.gc-audio-status').textContent === '';
    }""" % json.dumps(before_apk_track))
    info_c = audio_geometry(page_c)
    assert info_c["micValue"] == apk_mic_target and info_c["status"] == "", info_c
    assert all_remote_audio_live(info_c), info_c["remoteAudio"]
    page_c.locator(".gc-audio-close").click()
    page_c.locator("#gc-audio-panel").wait_for(state="hidden")
    wait_for_state(page_c, "!window.closeReceived")
    layout["b-desktop-audio-panel"] = info_desktop["panel"]
    layout["c-apk-audio-panel"] = info_c["panel"]
    if output:
        (output / "group-call-layout-metrics.json").write_text(json.dumps(layout, indent=2), encoding="utf-8")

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
    print("PASS 3 Chromium peers including simulated Android port: full-screen/PiP layout, audio panel, "
          "mic/output switching, volume, gain, processing, reset, mute, camera, exit, device cleanup")


GRID_VIEWPORTS = [
    ("phone-portrait", 390, 844),
    ("phone-small", 320, 640),
    ("tablet-portrait", 768, 1024),
    ("desktop", 1280, 900),
    ("short-landscape", 844, 390),
    ("full-hd", 1920, 1080),
]


def expected_grid_rows(width, height, count):
    if count == 2:
        return [1]
    tall_phone = width / height <= 0.75 and width <= 600
    tall_tablet = width / height <= 0.75 and width >= 601
    short_landscape = width > height and height <= 480
    if short_landscape:
        return {3: [2], 4: [3], 5: [4], 6: [5]}[count]
    if tall_phone:
        return {3: [1, 1], 4: [1, 1, 1], 5: [2, 2], 6: [2, 2, 1]}[count]
    if tall_tablet:
        return {3: [1, 1], 4: [2, 1], 5: [2, 2], 6: [2, 2, 1]}[count]
    return {3: [2], 4: [3], 5: [2, 2], 6: [3, 2]}[count]


def verify_grid_matrix(browser):
    """Measure all 1-6 participant grid formulas in real Chromium layout."""
    context = browser.new_context(viewport={"width": 1280, "height": 900})
    page = context.new_page()
    controls = (
        '<button class="gc-control" data-icon="mic"><span class="gc-label">Tắt mic</span></button>'
        '<button class="gc-control" data-icon="camera"><span class="gc-label">Tắt camera</span></button>'
        '<button class="gc-control" data-icon="audio"><span class="gc-label">Âm thanh</span></button>'
        '<button class="gc-control" data-icon="leave"><span class="gc-label">Rời cuộc gọi</span></button>'
    )
    room_html = (
        '<!doctype html><html lang="vi"><head><meta charset="utf-8">'
        '<link rel="stylesheet" href="/group-call.css"></head><body>'
        '<dialog class="gc-room" open><h2 class="gc-heading">Gọi video nhóm</h2>'
        '<p class="gc-status">6 người trong cuộc gọi</p>'
        '<div class="gc-grid" data-count="1"></div>'
        f'<div class="gc-controls">{controls}</div>'
        '<p class="gc-fallback" role="status" aria-live="polite" hidden></p>'
        '<aside class="gc-audio" id="gc-audio-panel" hidden></aside></dialog></body></html>'
    )

    def serve(route):
        url = urlsplit(route.request.url)
        if url.hostname != "grid.test":
            route.abort()
        elif url.path == "/group-call.css":
            route.fulfill(path=SITE / "group-call.css", content_type="text/css")
        elif url.path == "/":
            route.fulfill(body=room_html, content_type="text/html")
        else:
            route.abort()

    page.route("**/*", serve)
    page.goto("https://grid.test/")
    results = {}
    for label, width, height in GRID_VIEWPORTS:
        page.set_viewport_size({"width": width, "height": height})
        for count in range(2, 7):
            metrics = page.evaluate("""count => {
              const grid = document.querySelector('.gc-grid');
              grid.replaceChildren();
              grid.dataset.count = String(count);
              for (let i = 0; i < count; i += 1) {
                const tile = document.createElement('div');
                tile.className = 'gc-tile' + (i === 0 ? ' gc-local' : '');
                const name = document.createElement('span'); name.className = 'gc-name'; name.textContent = i === 0 ? 'Bạn' : 'P' + i;
                const notice = document.createElement('span'); notice.className = 'gc-notice';
                if (i > 0) notice.textContent = 'Đã tắt mic';
                tile.append(name, notice); grid.append(tile);
              }
              const rect = el => { const r = el.getBoundingClientRect(); return [r.left, r.top, r.width, r.height, r.right, r.bottom]; };
              const tiles = [...grid.querySelectorAll('.gc-tile:not(.gc-local)')];
              return {
                viewport: [innerWidth, innerHeight],
                room: rect(document.querySelector('.gc-room')),
                grid: rect(grid), pip: rect(grid.querySelector('.gc-local')),
                tiles: tiles.map(tile => ({ rect: rect(tile), notice: rect(tile.querySelector('.gc-notice')) })),
                overflow: [document.querySelector('.gc-room').scrollWidth, document.querySelector('.gc-room').clientWidth, document.documentElement.scrollWidth],
              };
            }""", count)
            rows = expected_grid_rows(width, height, count)
            key = f"{label}-{count}"
            results[key] = metrics
            vw, vh = metrics["viewport"]
            assert [vw, vh] == [width, height], key
            r = metrics["room"]
            assert abs(r[0]) <= 1 and abs(r[1]) <= 1 and abs(r[2] - vw) <= 1 and abs(r[3] - vh) <= 1, (key, "room", r)
            assert metrics["overflow"][0] <= metrics["overflow"][1] + 1 and metrics["overflow"][2] <= vw + 1, (key, "overflow", metrics["overflow"])
            g = metrics["grid"]
            tiles = metrics["tiles"]
            assert len(tiles) == count - 1, (key, len(tiles))
            pip = metrics["pip"]
            assert pip[2] <= g[2] * 0.35 and pip[3] <= g[3] * 0.35, (key, "PiP too large", pip, g)
            assert pip[0] >= g[0] and pip[4] <= g[4] + 1 and pip[1] >= g[1] and pip[5] <= g[5] + 1, (key, "PiP outside stage", pip, g)
            def overlap(a, b):
                return max(0, min(a[4], b[4]) - max(a[0], b[0])) * max(0, min(a[5], b[5]) - max(a[1], b[1]))
            assert abs(overlap(pip, g) - pip[2] * pip[3]) <= 2, (key, "PiP clipped by stage", pip, g)
            for i, tile in enumerate(tiles):
                t = tile["rect"]
                assert t[0] >= g[0] - 1 and t[4] <= g[4] + 1 and t[1] >= g[1] - 1 and t[5] <= g[5] + 2, (key, "tile outside stage", t, g)
                assert overlap(tile["notice"], pip) <= 1, (key, "peer notice hidden by PiP", tile["notice"], pip)
                for other in tiles[i + 1:]:
                    assert overlap(t, other["rect"]) <= 2, (key, "tiles overlap", t, other["rect"])
            tile_area = sum(tile["rect"][2] * tile["rect"][3] for tile in tiles)
            assert tile_area / (g[2] * g[3]) > 0.70, (key, "remote stage coverage", tile_area / (g[2] * g[3]))
            # Group tiles by row (top edge) and compare against the CSS formula.
            rows_found = []
            for tile in sorted(tiles, key=lambda entry: (round(entry["rect"][1]), entry["rect"][0])):
                if rows_found and abs(tile["rect"][1] - rows_found[-1][0]) <= 2:
                    rows_found[-1][1].append(tile["rect"])
                else:
                    rows_found.append([tile["rect"][1], [tile["rect"]]])
            assert [len(row[1]) for row in rows_found] == rows, (key, "row shape", [len(row[1]) for row in rows_found], rows)
            for _, row_tiles in rows_found:
                widths = [tile[2] for tile in row_tiles]
                assert max(widths) - min(widths) <= 2, (key, "uneven row widths", widths)
            if count == 6 and len(rows) == 3:
                last_width = max(tile[2] for tile in rows_found[-1][1])
                first_width = max(tile[2] for tile in rows_found[0][1])
                assert last_width > first_width * 1.4, (key, "final tile should span both columns", last_width, first_width)
    context.close()
    return results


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
            grid_matrix = verify_grid_matrix(browsers[0])
            if args.output:
                args.output.mkdir(exist_ok=True, parents=True)
                (args.output / "group-call-grid-matrix.json").write_text(json.dumps(grid_matrix, indent=2), encoding="utf-8")
            print(f"PASS responsive grid matrix: 1-6 participant layouts across {len(GRID_VIEWPORTS)} viewports "
                  "(1x1, PiP, row shapes, no overlap, notices clear of PiP)")
        finally:
            for browser in browsers:
                browser.close()

"""Three-browser Chromium verification for group-call web-v1 E2EE.

Scenario 1 (E2EE mesh):
  p1 (video, s-100) <-> p2 (video, s-200) <-> p3 (audio-only APK WebView
  fixture, s-300, highest session id -> answerer for both video peers).
  The audio-only answerer must pre-bind a video receiver for the remote video
  m-line so it still decodes both cameras under web-v1. Every SDP is restricted
  to VP8(+RTX)/Opus, every leg reaches E2EE-active with matching SAS on both
  sides, and encoded-stream taps prove media leaves encrypted and is restored
  only after receiver decryption.

Scenario 2 (legacy-peer fallback):
  A transport-only peer without encoded-stream support (same wire behavior as
  an older client: no hello, no codec prefs) joins a new room with a modern
  peer. The modern peer locks media until the 5 s hello timeout, then falls
  back to plain DTLS-SRTP passthrough, shows transport encryption (never
  E2EE), and both peers still exchange audio.
"""
import argparse
import json
import time
from pathlib import Path
from urllib.parse import urlsplit

from playwright.sync_api import sync_playwright

SITE = Path(__file__).resolve().parents[2] / "site" / "social"
ORIGIN = "https://group-e2ee.test"
APK = "https://appassets.androidplatform.net/group-call/"
ACTIVITY = SITE.parents[1] / "android/app/src/main/java/com/nexachat/feature/groupcall/ui/GroupCallActivity.java"

SESSIONS = {"p1": "s-100", "p2": "s-200", "p3": "s-300"}
DISPLAY = {"p1": "An", "p2": "Bình", "p3": "Chi", "legacy": "An", "modern": "Bình"}


class E2eeRoom:
    """In-memory group-call relay preserving ordered per-pair signal queues."""

    def __init__(self, sessions):
        self.sessions = dict(sessions)
        self.members = {}
        self.signals = []
        self.actor_by_session = {}

    def request(self, actor, path, message):
        assert path.startswith("/chat/conversations/test/group-call/"), path
        op = path.rsplit("/", 1)[-1]
        if op == "join":
            sid = self.sessions[actor]
            self.actor_by_session[sid] = actor
            self.members[sid] = {
                "sessionId": sid,
                "displayName": DISPLAY[actor],
                "video": bool(message.get("video")),
            }
            return self._updates(sid, 0)
        if op == "active":
            return {
                "active": bool(self.members),
                "participants": len(self.members),
                "video": any(m["video"] for m in self.members.values()),
            }
        sid = message.get("sessionId")
        assert self.actor_by_session.get(sid) == actor, (actor, sid)
        if op == "leave":
            self.members.pop(sid, None)
            return {}
        if op == "signal":
            self.signals.append({
                "seq": len(self.signals) + 1,
                "from": sid,
                "to": message["to"],
                "payload": message["payload"],
            })
            return {}
        if op == "poll":
            return self._updates(sid, message.get("after", 0))
        raise AssertionError(op)

    def _updates(self, sid, after):
        return {
            "sessionId": sid,
            "iceServers": [{"urls": ["stun:stun.l.google.com:19302"], "username": None, "credential": None}],
            "peers": [m for key, m in self.members.items() if key != sid],
            "signals": [s for s in self.signals if s["to"] == sid and s["seq"] > after],
        }


def serve(route):
    url = urlsplit(route.request.url)
    if route.request.url == APK + "index.html":
        html = ACTIVITY.read_text(encoding="utf-8").split('String HTML = """', 1)[1].split('"""', 1)[0]
        route.fulfill(body=html, content_type="text/html", headers={
            "Content-Security-Policy": "default-src 'none'; script-src 'self'; style-src 'self'; "
                                       "media-src blob:; frame-src 'none'; base-uri 'none'; form-action 'none'"
        })
    elif route.request.url in {APK + "group-call.js", APK + "group-call.css", APK + "call-e2ee.js"}:
        route.fulfill(path=SITE / url.path.split("/")[-1],
                      content_type="text/javascript" if url.path.endswith(".js") else "text/css")
    elif url.hostname != "group-e2ee.test":
        route.abort()
    elif url.path == "/":
        route.fulfill(body='<!doctype html><html lang="vi"><meta charset="utf-8">'
                           '<link rel="stylesheet" href="/group-call.css"><body></body></html>',
                      content_type="text/html")
    elif url.path in {"/group-call.js", "/group-call.css", "/call-e2ee.js"}:
        route.fulfill(path=SITE / url.path[1:],
                      content_type="text/javascript" if url.path.endswith(".js") else "text/css")
    else:
        route.abort()


def wait_for_state(page, expression, timeout=30):
    deadline = time.monotonic() + timeout
    last_error = None
    while time.monotonic() < deadline:
        try:
            if page.evaluate(expression):
                return
        except Exception as exc:  # noqa: BLE001 - transient during navigation
            last_error = exc
        page.wait_for_timeout(120)
    state = page.evaluate("""() => ({
      status: document.querySelector('.gc-status')?.textContent,
      e2ee: document.querySelector('dialog.gc-room')?.dataset.e2ee,
      tiles: [...document.querySelectorAll('.gc-tile')].map(t => ({
        name: t.querySelector('.gc-name')?.textContent, e2ee: t.dataset.e2ee, sas: t.dataset.e2eeSas,
      })),
      videos: [...document.querySelectorAll('video.gc-player')].map(v => ({
        self: v.classList.contains('gc-self'), visible: v.classList.contains('gc-visible'),
        w: v.videoWidth, h: v.videoHeight, frames: v.getVideoPlaybackQuality?.().totalVideoFrames,
        audio: v.srcObject?.getAudioTracks().map(t => [t.readyState, t.muted]),
      })),
    })""")
    raise AssertionError(f"{page.url} timed out waiting for {expression}: {state} {last_error or ''}")


def install_video_source(page, actor, width=480, height=360):
    """Replace only camera input (Windows fake camera can stall); keep Chromium's real codec stack."""
    page.evaluate("""({actor, width, height}) => {
      const devices = navigator.mediaDevices;
      const getMedia = devices.getUserMedia.bind(devices);
      devices.getUserMedia = async ({audio, video}) => {
        const stream = audio ? await getMedia({audio}) : new MediaStream();
        if (!video) return stream;
        const canvas = document.createElement('canvas');
        canvas.width = width;
        canvas.height = height;
        const ctx = canvas.getContext('2d');
        const track = canvas.captureStream(15).getVideoTracks()[0];
        stream.addTrack(track);
        let frame = 0;
        const draw = () => {
          if (track.readyState === 'ended') return;
          ctx.fillStyle = actor === 'p2' ? '#076a66' : '#673b88';
          ctx.fillRect(0, 0, width, height);
          ctx.fillStyle = 'white';
          ctx.textAlign = 'center';
          ctx.font = 'bold 44px sans-serif';
          ctx.fillText(actor.toUpperCase(), width / 2, height * 0.48);
          ctx.font = '22px monospace';
          ctx.fillText(String(++frame), width / 2, height * 0.6);
          setTimeout(draw, 65);
        };
        draw();
        return stream;
      };
    }""", {"actor": actor, "width": width, "height": height})


WIRE_TAP_SCRIPT = """() => {
  window.__wire = { rawSent: [], wireSent: [], wireRecv: [], plainRecv: [] };
  const MAX_CAPTURE = 80;
  const capture = (frame) => {
    const meta = typeof frame.getMetadata === 'function' ? (frame.getMetadata() || {}) : {};
    return {
      data: frame.data.slice(0),
      timestamp: frame.timestamp,
      type: frame.type || null,
      mime: meta.mimeType || '',
    };
  };
  const push = (arr, frame) => { if (arr.length < MAX_CAPTURE && frame && frame.data) arr.push(capture(frame)); };
  const origSenderStreams = RTCRtpSender.prototype.createEncodedStreams;
  RTCRtpSender.prototype.createEncodedStreams = function() {
    const streams = origSenderStreams.call(this);
    const [forCodec, tap] = streams.readable.tee();
    tap.pipeTo(new WritableStream({ write(frame) { push(window.__wire.rawSent, frame); } })).catch(() => {});
    const writer = streams.writable.getWriter();
    const wireTap = new WritableStream({
      write(frame) { push(window.__wire.wireSent, frame); return writer.write(frame); },
      close() { return writer.close(); },
      abort(reason) { return writer.abort(reason); },
    });
    return { readable: forCodec, writable: wireTap };
  };
  const origReceiverStreams = RTCRtpReceiver.prototype.createEncodedStreams;
  RTCRtpReceiver.prototype.createEncodedStreams = function() {
    const streams = origReceiverStreams.call(this);
    const writer = streams.writable.getWriter();
    const wireTap = new TransformStream({
      transform(frame, controller) { push(window.__wire.wireRecv, frame); controller.enqueue(frame); },
    });
    const plainTap = new WritableStream({
      write(frame) { push(window.__wire.plainRecv, frame); return writer.write(frame); },
      close() { return writer.close(); },
      abort(reason) { return writer.abort(reason); },
    });
    return { readable: streams.readable.pipeThrough(wireTap), writable: plainTap };
  };
}"""

LEGACY_NO_TRANSFORM_SCRIPT = """() => {
  for (const Ctor of [window.RTCRtpSender, window.RTCRtpReceiver]) {
    if (!Ctor) continue;
    try { delete Ctor.prototype.createEncodedStreams; } catch (e) {}
    if (typeof Ctor.prototype.createEncodedStreams === 'function') {
      try {
        Object.defineProperty(Ctor.prototype, 'createEncodedStreams', { value: undefined, configurable: true });
      } catch (e) {}
    }
  }
}"""


PC_TAP_SCRIPT = """() => {
  const Orig = window.RTCPeerConnection;
  window.__pcs = [];
  window.RTCPeerConnection = class extends Orig {
    constructor(...args) { super(...args); window.__pcs.push(this); }
  };
}"""


def bootstrap_web_page(browser, room, actor, video, wire_tap=True, legacy=False, prepare=None, pc_tap=False):
    context = browser.new_context(permissions=["microphone", "camera"], viewport={"width": 390, "height": 700})
    page = context.new_page()
    errors = []
    page.on("pageerror", lambda exc: errors.append(f"{actor}:pageerror:{exc}"))
    if wire_tap:
        page.add_init_script(f"({WIRE_TAP_SCRIPT})()")
    if legacy:
        page.add_init_script(f"({LEGACY_NO_TRANSFORM_SCRIPT})()")
    if pc_tap:
        page.add_init_script(f"({PC_TAP_SCRIPT})()")
    page.route("**/*", serve)
    page.expose_function("signalRequest", lambda path, body: room.request(actor, path, body))
    page.goto(ORIGIN)
    if prepare:
        prepare(page)
    page.evaluate("""async ({video, actor}) => {
      const { startGroupCall } = await import('/group-call.js');
      const client = { request: (path, {body}) => window.signalRequest(path, body) };
      window.leave = startGroupCall({ conversationId: 'test', client, doc: document, win: window, video, lang: 'vi' });
    }""", {"video": video, "actor": actor})
    return context, page, errors


def bootstrap_apk_page(browser, room, actor, video):
    context = browser.new_context(permissions=["microphone", "camera"], viewport={"width": 390, "height": 700})
    page = context.new_page()
    errors = []
    page.on("pageerror", lambda exc: errors.append(f"{actor}:pageerror:{exc}"))
    page.add_init_script(f"({WIRE_TAP_SCRIPT})()")
    page.route("**/*", serve)
    page.expose_function("signalRequest", lambda path, body: room.request(actor, path, body))
    page.goto(APK + "index.html")
    assert page.evaluate("typeof RTCRtpSender.prototype.createEncodedStreams") == "function"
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
      window.postMessage(JSON.stringify({conversationId: 'test', video, lang: 'vi'}), location.origin, [port2]);
    }""", video)
    wait_for_state(page, "window.readyReceived && !document.querySelector('[data-icon=mic]').disabled")
    return context, page, errors


def close_room(actor, page):
    if actor == "p3":
        # APK fixture: Escape closes the dialog; hostPort then posts 'close'.
        page.keyboard.press("Escape")
    else:
        page.evaluate("window.leave()")


def e2ee_snapshot(page):
    return page.evaluate("""() => {
      const room = document.querySelector('dialog.gc-room');
      const badge = room?.querySelector('.gc-e2ee');
      return {
        state: room?.dataset.e2ee || '',
        badgeHidden: badge ? badge.hidden : true,
        badgeVisible: badge ? badge.getClientRects().length > 0 : false,
        badgeText: badge?.querySelector('.gc-e2ee-text')?.textContent || '',
        tiles: [...(room?.querySelectorAll('.gc-tile:not(.gc-local)') || [])].map(tile => ({
          name: tile.querySelector('.gc-name')?.textContent || '',
          state: tile.dataset.e2ee || '',
          sas: tile.dataset.e2eeSas || '',
          sasVisible: tile.querySelector('.gc-e2ee-sas')?.hidden === false,
          sasText: tile.querySelector('.gc-e2ee-sas')?.textContent || '',
        })),
      };
    }""")


def assert_pairwise_sas(snapshots, names_by_actor, pairs):
    for left, right in pairs:
        sas_left = next(t["sas"] for t in snapshots[left]["tiles"] if t["name"] == names_by_actor[right])
        sas_right = next(t["sas"] for t in snapshots[right]["tiles"] if t["name"] == names_by_actor[left])
        assert sas_left == sas_right and len(sas_left) == 9 and sas_left[4] == "-", (left, right, sas_left, sas_right)


def first_signals_by_pair(room):
    first = {}
    for signal in room.signals:
        key = (signal["from"], signal["to"])
        if key not in first:
            first[key] = (signal, json.loads(signal["payload"]))
    return first


def assert_e2ee_sdp_codecs(room, minimum=6):
    checked = 0
    for signal in room.signals:
        payload = json.loads(signal["payload"])
        description = payload.get("description")
        if not isinstance(description, dict):
            continue
        sdp = description.get("sdp") or ""
        if "m=video" not in sdp or "m=audio" not in sdp:
            continue
        for line_start in ("m=audio", "m=video"):
            block = sdp[sdp.index(line_start):]
            next_m = block.find("\r\nm=", 1)
            if next_m > 0:
                block = block[:next_m]
            rtpmaps = [line for line in block.split("\r\n") if line.startswith("a=rtpmap:")]
            joined = "\n".join(rtpmaps).lower()
            if line_start == "m=video":
                assert "vp8/90000" in joined, (signal["from"], signal["to"], description.get("type"), rtpmaps)
                for forbidden in ("h264", "vp9", "av1"):
                    assert forbidden not in joined, (signal["from"], signal["to"], forbidden, rtpmaps)
            else:
                assert "opus/48000" in joined, (signal["from"], signal["to"], description.get("type"), rtpmaps)
                for forbidden in ("pcmu", "pcma", "g722"):
                    assert forbidden not in joined, (signal["from"], signal["to"], forbidden, rtpmaps)
        checked += 1
    assert checked >= minimum, f"expected at least {minimum} video SDPs, got {checked}"


def analyze_wire(page):
    return page.evaluate("""() => {
      const wire = window.__wire;
      const isVideoMime = (f) => String(f.mime || '').toLowerCase().startsWith('video/');
      const prefixOf = (f) => isVideoMime(f) ? (f.type === 'key' ? 10 : 3) : 1;
      const hex = (buf) => Array.from(new Uint8Array(buf), (b) => b.toString(16).padStart(2, '0')).join('');
      const describe = (f) => {
        const bytes = new Uint8Array(f.data);
        const prefix = prefixOf(f);
        return {
          kind: isVideoMime(f) ? 'video' : 'audio', frameType: f.type, mime: f.mime,
          length: bytes.length, prefix, version: bytes.length > prefix ? bytes[prefix] : null,
        };
      };
      const findPlaintextLeak = (plainList, wireList) => {
        let checked = 0;
        for (const plain of plainList) {
          const plainBytes = new Uint8Array(plain.data);
          const prefix = prefixOf(plain);
          if (plainBytes.length < prefix + 24) continue;
          const needle = hex(plainBytes.slice(prefix, prefix + 24));
          checked += 1;
          for (const wireFrame of wireList) {
            if (wireFrame.mime !== plain.mime) continue;
            if (hex(new Uint8Array(wireFrame.data)).includes(needle)) {
              return { leaked: true, needlePrefix: needle.slice(0, 16), mime: plain.mime };
            }
          }
        }
        return { leaked: false, checked };
      };
      const headersPreserved = (rawFrames, wireFrames) => {
        let checked = 0;
        for (const raw of rawFrames) {
          const a = new Uint8Array(raw.data);
          const prefix = prefixOf(raw);
          if (a.length < prefix) continue;
          const match = wireFrames.find((w) => {
            if (w.mime !== raw.mime || w.timestamp !== raw.timestamp || w.type !== raw.type) return false;
            const b = new Uint8Array(w.data);
            if (b.length < prefix) return false;
            for (let i = 0; i < prefix; i += 1) if (a[i] !== b[i]) return false;
            return true;
          });
          if (match) checked += 1;
        }
        return { preserved: checked > 0, checked };
      };
      const expanded = (rawFrames, wireFrames) => {
        let checked = 0;
        for (const raw of rawFrames) {
          const match = wireFrames.find((w) => w.mime === raw.mime && w.timestamp === raw.timestamp
            && w.type === raw.type && new Uint8Array(w.data).length === new Uint8Array(raw.data).length + 29);
          if (match) checked += 1;
        }
        return { checked };
      };
      const rawSent = wire.rawSent.map(describe);
      const wireSent = wire.wireSent.map(describe);
      const wireRecv = wire.wireRecv.map(describe);
      const plainRecv = wire.plainRecv.map(describe);
      const count = (list, kind) => list.filter((f) => f.kind === kind).length;
      const bad = (list) => list.filter((f) => f.version !== 1 || f.length < f.prefix + 1 + 12 + 16).length;
      return {
        counts: {
          rawSent: { audio: count(rawSent, 'audio'), video: count(rawSent, 'video') },
          wireSent: { audio: count(wireSent, 'audio'), video: count(wireSent, 'video') },
          wireRecv: { audio: count(wireRecv, 'audio'), video: count(wireRecv, 'video') },
          plainRecv: { audio: count(plainRecv, 'audio'), video: count(plainRecv, 'video') },
        },
        versions: {
          wireSent: [...new Set(wireSent.map((f) => f.version))],
          wireRecv: [...new Set(wireRecv.map((f) => f.version))],
        },
        malformedSent: bad(wireSent),
        malformedRecv: bad(wireRecv),
        plaintextScan: findPlaintextLeak(wire.rawSent, wire.wireSent),
        inboundScan: findPlaintextLeak(wire.plainRecv, wire.wireRecv),
        headersPreservedSent: headersPreserved(wire.rawSent, wire.wireSent),
        headersPreservedRecv: headersPreserved(wire.plainRecv, wire.wireRecv),
        expandedSent: expanded(wire.rawSent, wire.wireSent),
      };
    }""")


def media_flowing_expression(visible_videos):
    """Remote peers are two: p1/p2 each expect one remote camera, audio-only p3 expects two."""
    return """() => {
      const room = document.querySelector('dialog.gc-room');
      if (!room) return false;
      const videos = [...room.querySelectorAll('video.gc-player:not(.gc-self)')];
      if (videos.length !== 2) return false;
      const audible = videos.every(v => !v.paused
        && v.srcObject?.getAudioTracks().some(t => t.readyState === 'live' && !t.muted));
      const showing = videos.filter(v => v.classList.contains('gc-visible')
        && v.videoWidth > 0 && v.videoHeight > 0 && !v.paused
        && v.getVideoPlaybackQuality().totalVideoFrames > 2
        && v.srcObject?.getVideoTracks().some(t => t.readyState === 'live'));
      return audible && showing.length === %d;
    }""" % visible_videos


def e2ee_mesh_scenario(browsers):
    room = E2eeRoom(SESSIONS)
    contexts, pages, errors = {}, {}, []
    try:
        ctx, page, errs = bootstrap_web_page(browsers[0], room, "p1", video=True,
                                             prepare=lambda p: install_video_source(p, "p1"))
        contexts["p1"], pages["p1"], errors = ctx, page, errors + errs
        wait_for_state(page, "!document.querySelector('[data-icon=mic]').disabled")

        ctx, page, errs = bootstrap_web_page(browsers[1], room, "p2", video=True,
                                             prepare=lambda p: install_video_source(p, "p2"))
        contexts["p2"], pages["p2"], errors = ctx, page, errors + errs
        wait_for_state(page, "!document.querySelector('[data-icon=mic]').disabled")

        ctx, page, errs = bootstrap_apk_page(browsers[2], room, "p3", video=False)
        contexts["p3"], pages["p3"], errors = ctx, page, errors + errs

        for actor, page in pages.items():
            wait_for_state(page, "() => document.querySelector('dialog.gc-room')?.dataset.e2ee === 'active'"
                                 " && [...document.querySelectorAll('.gc-tile:not(.gc-local)')].length === 2"
                                 " && [...document.querySelectorAll('.gc-tile:not(.gc-local)')].every(t => t.dataset.e2ee === 'active')")
            # p3 is audio-only, so its two remote tiles carry both remote cameras.
            wait_for_state(page, f"({media_flowing_expression(2 if actor == 'p3' else 1)})()")

        snapshots = {actor: e2ee_snapshot(page) for actor, page in pages.items()}
        for actor, snap in snapshots.items():
            assert snap["state"] == "active", (actor, snap)
            assert snap["badgeHidden"] is False and snap["badgeVisible"] is True, (actor, snap)
            assert snap["badgeText"] == "Mã hóa đầu cuối", (actor, snap)
            assert len(snap["tiles"]) == 2 and all(tile["state"] == "active" for tile in snap["tiles"]), (actor, snap)
            assert all(tile["sasVisible"] is True and tile["sasText"] == tile["sas"] for tile in snap["tiles"]), (actor, snap)
        assert_pairwise_sas(snapshots, DISPLAY, [("p1", "p2"), ("p1", "p3"), ("p2", "p3")])

        # The dedicated hello is the first signal in every direction, and every
        # later signal repeats the same offer so a lost hello cannot strand one
        # side active while the other falls back.
        first = first_signals_by_pair(room)
        directions = [("p1", "p2"), ("p2", "p1"), ("p1", "p3"), ("p3", "p1"), ("p2", "p3"), ("p3", "p2")]
        for left, right in directions:
            key = (SESSIONS[left], SESSIONS[right])
            assert key in first, (left, right, list(first))
            signal, payload = first[key]
            assert list(payload.keys()) == ["e2ee"], (left, right, payload)
            offer = payload["e2ee"]
            assert offer["v"] == 1 and offer["modes"] == ["web-v1"] and offer["required"] is False, (left, right, offer)
            assert len(offer["pub"]) == 87, (left, right, offer)
        expected_dirs = {(SESSIONS[l], SESSIONS[r]) for l, r in directions}
        seen_dirs = set()
        for signal in room.signals:
            key = (signal["from"], signal["to"])
            if key not in expected_dirs:
                continue
            seen_dirs.add(key)
            payload = json.loads(signal["payload"])
            assert "e2ee" in payload, (key, payload)
            assert payload["e2ee"]["pub"] == first[key][1]["e2ee"]["pub"], (key, payload["e2ee"])
        assert seen_dirs == expected_dirs, (seen_dirs, expected_dirs)

        # Offerer and answerer SDPs on every video leg are restricted to VP8(+RTX) and Opus.
        assert_e2ee_sdp_codecs(room, minimum=6)

        # The audio-only APK answerer decodes both remote cameras, proving the
        # pre-SRD recvonly video transceiver path works in real Chrome.
        p3_tracks = pages["p3"].evaluate("""() => [...document.querySelectorAll('video.gc-player:not(.gc-self)')]
            .map(v => [v.videoWidth, v.videoHeight, v.getVideoPlaybackQuality().totalVideoFrames])""")
        assert all(w > 0 and h > 0 and frames > 2 for w, h, frames in p3_tracks), p3_tracks

        reports = {}
        for actor, page in pages.items():
            wait_for_state(page, """() => {
              const w = window.__wire;
              return w.wireSent.length >= 12 && w.rawSent.length >= 10 && w.wireRecv.length >= 10 && w.plainRecv.length >= 8;
            }""")
            reports[actor] = analyze_wire(page)
        for actor, report in reports.items():
            video_sender = actor != "p3"
            assert report["malformedSent"] == 0, (actor, report["malformedSent"])
            assert report["malformedRecv"] == 0, (actor, report["malformedRecv"])
            assert report["versions"]["wireSent"] == [1], (actor, report["versions"])
            assert report["versions"]["wireRecv"] == [1], (actor, report["versions"])
            assert report["plaintextScan"]["leaked"] is False and report["plaintextScan"]["checked"] >= 4, (actor, report["plaintextScan"])
            assert report["inboundScan"]["leaked"] is False and report["inboundScan"]["checked"] >= 4, (actor, report["inboundScan"])
            assert report["counts"]["wireSent"]["audio"] >= 2, (actor, report["counts"])
            assert report["counts"]["wireSent"]["video"] >= 2 if video_sender else report["counts"]["wireSent"]["video"] == 0, (actor, report["counts"])
            assert report["counts"]["wireRecv"]["video"] >= 4, (actor, report["counts"])
            assert report["counts"]["wireRecv"]["audio"] >= 2, (actor, report["counts"])
            assert report["counts"]["plainRecv"]["video"] >= 4 and report["counts"]["plainRecv"]["audio"] >= 2, (actor, report["counts"])
            assert report["headersPreservedSent"]["preserved"] is True and report["headersPreservedSent"]["checked"] >= 6, (actor, report["headersPreservedSent"])
            assert report["headersPreservedRecv"]["preserved"] is True and report["headersPreservedRecv"]["checked"] >= 6, (actor, report["headersPreservedRecv"])
            assert report["expandedSent"]["checked"] >= 6, (actor, report["expandedSent"])

        close_room("p1", pages["p1"])
        close_room("p2", pages["p2"])
        close_room("p3", pages["p3"])
        for actor, page in pages.items():
            wait_for_state(page, "!document.querySelector('dialog.gc-room')")
        wait_for_state(pages["p3"], "window.closeReceived")
        assert not room.members, room.members
        assert not errors, f"Page errors: {errors}"
        evidence = {
            actor: {
                "state": snap["state"],
                "badge": snap["badgeText"],
                "tiles": {tile["name"]: tile["sas"] for tile in snap["tiles"]},
                "wire": {
                    "counts": reports[actor]["counts"],
                    "plaintextScan": reports[actor]["plaintextScan"],
                    "inboundScan": reports[actor]["inboundScan"],
                    "headersPreservedSent": reports[actor]["headersPreservedSent"],
                    "headersPreservedRecv": reports[actor]["headersPreservedRecv"],
                },
            } for actor, snap in snapshots.items()
        }
        return evidence
    finally:
        for context in contexts.values():
            try:
                context.close()
            except Exception:  # noqa: BLE001
                pass


def legacy_fallback_scenario(browsers):
    room = E2eeRoom({"legacy": "s-100", "modern": "s-200"})
    contexts, pages, errors = {}, {}, []
    try:
        ctx, page, errs = bootstrap_web_page(browsers[0], room, "legacy", video=False, wire_tap=False,
                                             legacy=True, pc_tap=True)
        contexts["legacy"], pages["legacy"], errors = ctx, page, errors + errs
        assert page.evaluate("typeof RTCRtpSender.prototype.createEncodedStreams !== 'function'"
                             " && typeof RTCRtpReceiver.prototype.createEncodedStreams !== 'function'")
        wait_for_state(page, "!document.querySelector('[data-icon=mic]').disabled")

        ctx, page, errs = bootstrap_web_page(browsers[1], room, "modern", video=False, wire_tap=False, pc_tap=True)
        contexts["modern"], pages["modern"], errors = ctx, page, errors + errs
        wait_for_state(page, "!document.querySelector('[data-icon=mic]').disabled")

        started = time.monotonic()
        # Legacy peer negotiates immediately; the modern leg must stay locked
        # and honest until the 5 s hello timeout, then fall back to transport.
        # inbound-rtp audio sample/energy stats only grow once frames pass the
        # (locked until fallback) receiver transform and reach the decoder.
        decoded_audio_expression = """async () => {
          const room = document.querySelector('dialog.gc-room');
          const remote = room?.querySelector('.gc-player:not(.gc-self)');
          if (!remote || remote.paused || remote.currentTime <= 0) return false;
          if (!remote.srcObject?.getAudioTracks().some(t => t.readyState === 'live' && !t.muted)) return false;
          for (const pc of window.__pcs || []) {
            const stats = await pc.getStats();
            let decoded = false;
            stats.forEach(entry => {
              if (entry.type === 'inbound-rtp' && entry.kind === 'audio'
                  && ((entry.totalSamplesReceived || 0) > 0 || (entry.totalAudioEnergy || 0) > 0)) decoded = true;
            });
            if (decoded) return true;
          }
          return false;
        }"""
        for actor, page in pages.items():
            wait_for_state(page, decoded_audio_expression, timeout=25)
        elapsed = time.monotonic() - started
        assert elapsed >= 4.0, f"fallback happened before the hello timeout: {elapsed:.2f}s"
        wait_for_state(pages["modern"], "() => document.querySelector('dialog.gc-room')?.dataset.e2ee === 'transport'")

        legacy = e2ee_snapshot(pages["legacy"])
        modern = e2ee_snapshot(pages["modern"])
        assert legacy["state"] == "transport" and legacy["badgeText"] == "Mã hóa vận chuyển", legacy
        assert len(legacy["tiles"]) == 1 and legacy["tiles"][0]["state"] == "off" and legacy["tiles"][0]["sas"] == "", legacy
        assert legacy["tiles"][0]["sasVisible"] is False and legacy["tiles"][0]["sasText"] == "", legacy
        assert modern["state"] == "transport" and modern["badgeText"] == "Mã hóa vận chuyển", modern
        assert modern["badgeHidden"] is False and modern["badgeVisible"] is True, modern
        assert len(modern["tiles"]) == 1 and modern["tiles"][0]["state"] == "fallback" and modern["tiles"][0]["sas"] == "", modern
        assert modern["tiles"][0]["sasVisible"] is False and modern["tiles"][0]["sasText"] == "", modern

        # Modern peer advertised E2EE (repeated offer) and restricted its answer to
        # Opus; OLD_LEGACY_JS sent no e2ee field at all and kept its default codecs.
        modern_offers = [json.loads(s["payload"])["e2ee"] for s in room.signals
                         if s["from"] == "s-200" and "e2ee" in json.loads(s["payload"])]
        legacy_offers = [json.loads(s["payload"])["e2ee"] for s in room.signals
                         if s["from"] == "s-100" and "e2ee" in json.loads(s["payload"])]
        assert len(modern_offers) >= 1 and legacy_offers == [], (modern_offers, legacy_offers)
        assert all(offer["modes"] == ["web-v1"] for offer in modern_offers), modern_offers
        assert len({offer["pub"] for offer in modern_offers}) == 1, "modern peer keeps one offer per session"
        modern_answer = next(
            json.loads(s["payload"])["description"]["sdp"]
            for s in room.signals
            if s["from"] == "s-200" and json.loads(s["payload"]).get("description", {}).get("type") == "answer"
        )
        legacy_offer = next(
            json.loads(s["payload"])["description"]["sdp"]
            for s in room.signals
            if s["from"] == "s-100" and json.loads(s["payload"]).get("description", {}).get("type") == "offer"
        )
        assert "opus/48000" in modern_answer.lower() and "pcmu" not in modern_answer.lower(), modern_answer
        assert "pcmu" in legacy_offer.lower(), "transport-only peer keeps its default codec set"

        # Both peers keep live audio both ways after fallback.
        for actor, page in pages.items():
            wait_for_state(page, """() => {
              const room = document.querySelector('dialog.gc-room');
              const remote = room.querySelector('.gc-player:not(.gc-self)');
              return remote && !remote.paused && remote.currentTime > 0
                && remote.srcObject?.getAudioTracks().some(t => t.readyState === 'live' && !t.muted);
            }""", timeout=15)

        for page in pages.values():
            page.evaluate("window.leave()")
        for page in pages.values():
            wait_for_state(page, "!document.querySelector('dialog.gc-room')")
        assert not room.members, room.members
        assert not errors, f"Page errors: {errors}"
        return {"elapsedSeconds": round(elapsed, 2), "legacy": legacy, "modern": modern,
                "modernAnswerOpusOnly": True, "legacyOfferHadPcmu": True}
    finally:
        for context in contexts.values():
            try:
                context.close()
            except Exception:  # noqa: BLE001
                pass


def run_suite(channel=None, executable=None):
    launch_opts = {
        "args": [
            "--use-fake-device-for-media-stream",
            "--use-fake-ui-for-media-stream",
            "--autoplay-policy=no-user-gesture-required",
            "--disable-background-timer-throttling",
            "--disable-renderer-backgrounding",
            "--disable-backgrounding-occluded-windows",
        ]
    }
    if executable:
        launch_opts["executable_path"] = executable
    elif channel:
        launch_opts["channel"] = channel
    with sync_playwright() as pw:
        browsers = [pw.chromium.launch(**launch_opts) for _ in range(3)]
        try:
            evidence = e2ee_mesh_scenario(browsers)
            print("PASS group call E2EE web-v1 mesh: 3 peers (video+video+audio-only APK answerer), "
                  "pairwise SAS match, VP8+Opus SDP, encrypted wire frames, decoded media", flush=True)
            legacy = legacy_fallback_scenario(browsers)
            print("PASS group call E2EE legacy fallback: locked until 5 s hello timeout, transport passthrough, "
                  "audio both ways, no E2EE claim", flush=True)
            print("EVIDENCE " + json.dumps({"mesh": evidence, "legacyFallback": legacy}, ensure_ascii=True), flush=True)
        finally:
            for browser in browsers:
                browser.close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--channel", default="chrome")
    parser.add_argument("--executable", type=Path)
    args = parser.parse_args()
    run_suite(channel=None if args.executable else args.channel, executable=args.executable)

"""Two-browser Chromium verification for Web 1:1 Call E2EE v1.

Runs the real site/social/social-call.js + call-e2ee.js inside two Chromium
peers with a server-like signaling relay that enforces the required E2EE
handshake, then proves at the Encoded Transform boundary that media payloads
leave the sender encrypted and are restored only after receiver decryption.
"""
import argparse
import json
from pathlib import Path
from urllib.parse import urlsplit

from playwright.sync_api import sync_playwright

SITE_DIR = Path(__file__).resolve().parents[2] / "site"
SOCIAL_DIR = SITE_DIR / "social"
ORIGIN = "https://call-e2ee.test"
CONV_ID = "conv-e2ee-1"
FAKE_CALL_PREFIX = "/api/social/v1/chat/calls/"


class E2eeCallRelay:
    """Mirrors the server's required-E2EE direct-call signaling rules."""

    def __init__(self):
        self.inboxes = {"a": [], "b": []}
        self.sent_by = {"a": [], "b": []}
        self.offers = {}
        self.e2ee_offers = {}
        self.e2ee_accepts = {}
        self.sdp_by_caller = {}
        self.sdp_by_callee = {}
        self.errors = []

    def reset(self):
        for box in self.inboxes.values():
            box.clear()
        for box in self.sent_by.values():
            box.clear()
        self.offers.clear()
        self.e2ee_offers.clear()
        self.e2ee_accepts.clear()
        self.sdp_by_caller.clear()
        self.sdp_by_callee.clear()
        self.errors.clear()

    def _error(self, target, code, call_id, conv_id):
        self.errors.append({"target": target, "code": code, "callId": call_id})
        self.inboxes[target].append({
            "eventType": "CALL_ERROR",
            "code": code,
            "callId": call_id,
            "conversationId": conv_id,
        })

    def route_signal(self, sender, conv_id, sig):
        self.sent_by[sender].append(sig)
        kind = sig.get("type")
        call_id = sig.get("callId")
        target = "b" if sender == "a" else "a"
        if kind == "INVITE":
            e2ee = sig.get("e2ee")
            if not isinstance(e2ee, dict) or e2ee.get("v") != 1 or not isinstance(e2ee.get("modes"), list):
                self._error(sender, "CALL_STATE_INVALID", call_id, conv_id)
                return
            self.e2ee_offers[call_id] = e2ee
            self.inboxes[target].append({
                "eventType": "CALL_INVITE",
                "callId": call_id,
                "conversationId": conv_id,
                "fromUserId": "u-a",
                "callerDisplayName": "Minh Anh",
                "e2eeEnabled": True,
                "payload": {
                    "callId": call_id,
                    "mediaType": sig.get("mediaType", "AUDIO"),
                    "e2ee": e2ee,
                },
            })
        elif kind == "ACCEPT":
            offer = self.e2ee_offers.get(call_id)
            e2ee = sig.get("e2ee")
            if offer is None:
                self._error(sender, "VALIDATION_FAILED", call_id, conv_id)
                return
            if (offer.get("required") and (not isinstance(e2ee, dict) or e2ee.get("mode") not in offer.get("modes", []))):
                self._error(sender, "CALL_STATE_INVALID", call_id, conv_id)
                return
            if e2ee is not None and e2ee.get("mode") not in offer.get("modes", []):
                self._error(sender, "VALIDATION_FAILED", call_id, conv_id)
                return
            self.e2ee_accepts[call_id] = e2ee
            for recipient in ("a", "b"):
                self.inboxes[recipient].append({
                    "eventType": "CALL_ACCEPTED",
                    "callId": call_id,
                    "conversationId": conv_id,
                    "fromUserId": "u-b",
                    "payload": {"type": "ACCEPT", "callId": call_id, "e2ee": e2ee},
                })
        elif kind == "SDP":
            sdp = sig.get("sdp")
            if sdp and sdp.get("type") == "offer":
                self.offers[call_id] = sdp
                self.sdp_by_caller[call_id] = sdp.get("description", "")
            elif sdp and sdp.get("type") == "answer":
                self.sdp_by_callee[call_id] = sdp.get("description", "")
            self.inboxes[target].append({
                "eventType": "CALL_SDP",
                "callId": call_id,
                "conversationId": conv_id,
                "fromUserId": "u-a" if sender == "a" else "u-b",
                "payload": {"type": "SDP", "callId": call_id, "sdp": sdp},
            })
        elif kind == "ICE":
            self.inboxes[target].append({
                "eventType": "CALL_ICE",
                "callId": call_id,
                "conversationId": conv_id,
                "fromUserId": "u-a" if sender == "a" else "u-b",
                "payload": {"type": "ICE", "callId": call_id, "candidate": sig.get("candidate")},
            })
        elif kind in ("END", "CANCEL", "REJECT"):
            event = {"END": "CALL_ENDED", "CANCEL": "CALL_CANCELLED", "REJECT": "CALL_REJECTED"}[kind]
            self.inboxes[target].append({
                "eventType": event,
                "callId": call_id,
                "conversationId": conv_id,
                "fromUserId": "u-a" if sender == "a" else "u-b",
                "payload": {"type": kind, "callId": call_id},
            })

    def drain(self, actor):
        items = list(self.inboxes[actor])
        self.inboxes[actor].clear()
        return items


def build_fixture_html():
    raw = (SOCIAL_DIR / "index.html").read_text(encoding="utf-8")
    start = raw.index('<section class="chat-call-overlay"')
    end = raw.index('<div class="floating-banner-stack">')
    call_markup = raw[start:end]
    return f"""<!doctype html>
<html lang="vi" data-theme="dark">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <link rel="stylesheet" href="/social/social.css">
  <link rel="stylesheet" href="/social/styles/conversation.css">
</head>
<body>
  <main id="main"><button id="call-trigger" type="button">Call</button></main>
  {call_markup}
</body>
</html>"""


def serve_static(route, relay):
    url = urlsplit(route.request.url)
    if url.hostname != "call-e2ee.test":
        route.abort()
        return
    if url.path == "/":
        route.fulfill(body=build_fixture_html(), content_type="text/html; charset=utf-8")
        return
    if url.path.startswith(FAKE_CALL_PREFIX):
        if url.path.endswith("/ice-config"):
            route.fulfill(content_type="application/json", body=json.dumps({
                "iceServers": [{"urls": ["stun:stun.l.google.com:19302"], "username": None, "credential": None}],
                "ttlSeconds": 300,
            }))
            return
        if url.path.endswith("/offer"):
            call_id = url.path.removeprefix(FAKE_CALL_PREFIX).removesuffix("/offer")
            sdp = relay.offers.get(call_id)
            if sdp:
                route.fulfill(content_type="application/json", body=json.dumps({"sdp": sdp}))
            else:
                route.fulfill(status=404, content_type="application/json", body="{}")
            return
    file_path = SITE_DIR / url.path.lstrip("/")
    if file_path.is_file():
        ctype = (
            "text/javascript; charset=utf-8" if file_path.suffix == ".js"
            else "text/css; charset=utf-8" if file_path.suffix == ".css"
            else "application/octet-stream"
        )
        route.fulfill(path=file_path, content_type=ctype)
        return
    route.abort()


def bootstrap_page(page, relay, actor):
    errors = []
    page.on("pageerror", lambda e: errors.append(f"{actor}:pageerror:{e}"))
    page.route("**/*", lambda route: serve_static(route, relay))
    page.expose_function("__relaySend", lambda conv_id, sig: (relay.route_signal(actor, conv_id, sig), True)[1])
    page.expose_function("__relayDrain", lambda: relay.drain(actor))
    page.goto(ORIGIN + "/")
    page.evaluate(
        """async ([actor, convId]) => {
          const { initSocialCall } = await import('/social/social-call.js');
          window.__wire = { rawSent: [], wireSent: [], wireRecv: [], plainRecv: [] };
          const MAX_CAPTURE = 70;
          const capture = (frame) => {
            const meta = typeof frame.getMetadata === 'function' ? (frame.getMetadata() || {}) : {};
            return {
              data: frame.data.slice(0),
              timestamp: frame.timestamp,
              type: frame.type || null,
              mime: meta.mimeType || '',
            };
          };
          const push = (arr, frame) => { if (arr.length < MAX_CAPTURE && frame?.data) arr.push(capture(frame)); };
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

          const makeSyntheticStream = (withVideo) => {
            const ac = new AudioContext();
            const osc = ac.createOscillator();
            const dst = ac.createMediaStreamDestination();
            osc.frequency.value = actor === 'a' ? 440 : 660;
            osc.connect(dst);
            osc.start();
            const stream = new MediaStream(dst.stream.getAudioTracks());
            if (withVideo) {
              const canvas = document.createElement('canvas');
              canvas.width = 320;
              canvas.height = 240;
              const ctx = canvas.getContext('2d');
              let tick = 0;
              const draw = () => {
                ctx.fillStyle = tick % 2 === 0 ? '#733f68' : '#246b57';
                ctx.fillRect(0, 0, 320, 240);
                ctx.fillStyle = '#ffffff';
                ctx.font = 'bold 28px sans-serif';
                ctx.fillText(actor.toUpperCase() + ' ' + tick++, 24, 120);
              };
              draw();
              const iv = setInterval(draw, 120);
              const vt = canvas.captureStream(10).getVideoTracks()[0];
              const origStop = vt.stop.bind(vt);
              vt.stop = () => { clearInterval(iv); ac.close().catch(() => {}); origStop(); };
              stream.addTrack(vt);
            }
            window.__localStreams = window.__localStreams || [];
            window.__localStreams.push(stream);
            return stream;
          };
          const mediaDevices = {
            getUserMedia: async (c) => makeSyntheticStream(Boolean(c?.video)),
            enumerateDevices: async () => [{ kind: 'videoinput', deviceId: 'cam-1' }],
          };
          const client = {
            getCallIceConfig: async () => ({
              iceServers: [{ urls: ['stun:stun.l.google.com:19302'], username: null, credential: null }],
            }),
            getCallOffer: async (id) => {
              const r = await fetch('/api/social/v1/chat/calls/' + id + '/offer');
              return r.ok ? r.json() : null;
            },
          };
          window.__call = initSocialCall({
            doc: document,
            win: window,
            client,
            getAccount: () => ({ id: 'u-' + actor }),
            getConversation: (id) => id === convId
              ? { id, type: 'DIRECT', e2eeEnabled: true, encryption: 'E2EE' }
              : null,
            getPeerDisplay: () => ({ displayName: actor === 'a' ? 'Bao Nam' : 'Minh Anh' }),
            sendSignal: (cid, sig) => { window.__relaySend(cid, sig); return true; },
            isStompConnected: () => true,
            getLang: () => 'vi',
            PeerConnectionImpl: window.RTCPeerConnection,
            mediaDevices,
        });
          window.__pollId = setInterval(async () => {
            const events = await window.__relayDrain();
            for (const ev of events) {
              if (ev.eventType === 'CALL_ERROR') window.__lastError = ev;
              window.__call.handleCallEvent(ev);
            }
          }, 40);
        }""",
        [actor, CONV_ID],
    )
    return errors


def wait_for(page, expr, timeout_s=25, label="condition"):
    import time
    deadline = time.monotonic() + timeout_s
    last = None
    while time.monotonic() < deadline:
        try:
            if page.evaluate(expr):
                return
        except Exception as exc:  # noqa: BLE001 - transient during page transitions
            last = exc
        page.wait_for_timeout(120)
    raise AssertionError(f"Timed out waiting for {label}" + (f": {last}" if last else ""))


def assert_sdp_codecs(sdp, side):
    assert "m=video" in sdp and "m=audio" in sdp, f"{side}: expected audio+video m-lines"
    for line_start in ("m=audio", "m=video"):
        block = sdp[sdp.index(line_start):]
        next_m = block.find("\r\nm=", 1)
        if next_m > 0:
            block = block[:next_m]
        rtpmaps = [line for line in block.split("\r\n") if line.startswith("a=rtpmap:")]
        if line_start == "m=video":
            assert any("VP8/90000" in line for line in rtpmaps), f"{side}: VP8 missing in {rtpmaps}"
            joined = "\n".join(rtpmaps).lower()
            for forbidden in ("h264", "vp9", "av1"):
                assert forbidden not in joined, f"{side}: {forbidden} unexpectedly negotiated: {rtpmaps}"
        else:
            assert any("opus/48000" in line.lower() for line in rtpmaps), f"{side}: Opus missing in {rtpmaps}"
            joined = "\n".join(rtpmaps).lower()
            for forbidden in ("pcmu", "pcma", "g722"):
                assert forbidden not in joined, f"{side}: {forbidden} unexpectedly negotiated: {rtpmaps}"


def analyze_wire(page):
    return page.evaluate(
        """() => {
          const wire = window.__wire;
          const hex = (buf) => Array.from(new Uint8Array(buf), (b) => b.toString(16).padStart(2, '0')).join('');
          const describe = (frame, role, keepHex = false) => {
            const bytes = new Uint8Array(frame.data);
            const isVideo = String(frame.mime || '').toLowerCase().startsWith('video/');
            const prefix = isVideo ? (frame.type === 'key' ? 10 : 3) : 1;
            let version = null;
            if (bytes.length > prefix) version = bytes[prefix];
            const result = {
              role, kind: isVideo ? 'video' : 'audio', frameType: frame.type, mime: frame.mime,
              length: bytes.length, prefix, version,
            };
            if (keepHex) result.frameHex = hex(bytes);
            return result;
          };
          const findPlaintextLeak = (rawList, wireList) => {
            let checked = 0;
            for (const raw of rawList) {
              const rawBytes = new Uint8Array(raw.data);
              const isVideo = String(raw.mime || '').toLowerCase().startsWith('video/');
              const prefix = isVideo ? (raw.type === 'key' ? 10 : 3) : 1;
              if (rawBytes.length < prefix + 32) continue;
              const needle = hex(rawBytes.slice(prefix, prefix + 32));
              checked += 1;
              for (const wireFrame of wireList) {
                if (wireFrame.mime !== raw.mime) continue;
                const hay = hex(new Uint8Array(wireFrame.data));
                if (hay.includes(needle)) return { leaked: true, needlePrefix: needle.slice(0, 24), mime: raw.mime };
              }
            }
            return { leaked: false, checked };
          };
          const rawSent = wire.rawSent.map((f) => describe(f, 'rawSent'));
          const wireSent = wire.wireSent.map((f) => describe(f, 'wireSent'));
          const wireRecv = wire.wireRecv.map((f) => describe(f, 'wireRecv'));
          const plainRecv = wire.plainRecv.map((f) => describe(f, 'plainRecv'));
          const rawChanged = (() => {
            let compared = 0;
            for (const raw of wire.rawSent) {
              const isVideo = String(raw.mime || '').toLowerCase().startsWith('video/');
              const prefix = isVideo ? (raw.type === 'key' ? 10 : 3) : 1;
              const rawBytes = new Uint8Array(raw.data);
              if (rawBytes.length < prefix + 8) continue;
              const wireFrame = wire.wireSent.find((w) => w.mime === raw.mime && w.timestamp === raw.timestamp && w.type === raw.type);
              if (!wireFrame) continue;
              const wireBytes = new Uint8Array(wireFrame.data);
              const same = wireBytes.length === rawBytes.length && wireBytes.every((b, i) => b === rawBytes[i]);
              if (same) return { unchanged: true, mime: raw.mime, timestamp: raw.timestamp };
              compared += 1;
            }
            return { unchanged: false, compared };
          })();
          const plaintextScan = findPlaintextLeak(wire.rawSent, wire.wireSent);
          const inboundScan = findPlaintextLeak(wire.plainRecv, wire.wireRecv);
          const headersPreserved = (rawFrames, wireFrames) => {
            let checked = 0;
            for (const raw of rawFrames) {
              const isVideo = String(raw.mime || '').toLowerCase().startsWith('video/');
              const prefix = isVideo ? (raw.type === 'key' ? 10 : 3) : 1;
              const match = wireFrames.find((w) => w.mime === raw.mime && w.timestamp === raw.timestamp && w.type === raw.type);
              if (!match) continue;
              const a = new Uint8Array(raw.data);
              const b = new Uint8Array(match.data);
              if (a.length < prefix || b.length < prefix) continue;
              for (let i = 0; i < prefix; i += 1) if (a[i] !== b[i]) return { preserved: false, checked, mime: raw.mime, timestamp: raw.timestamp };
              checked += 1;
            }
            return { preserved: checked > 0, checked };
          };
          const headersPreservedSent = headersPreserved(wire.rawSent, wire.wireSent);
          const headersPreservedRecv = headersPreserved(wire.plainRecv, wire.wireRecv);
          const count = (list, kind, frameType = null) => list.filter((f) => f.kind === kind && (frameType === null || f.frameType === frameType)).length;
          return {
            counts: {
              rawSent: { audio: count(rawSent, 'audio'), video: count(rawSent, 'video'), videoKey: count(rawSent, 'video', 'key'), videoDelta: count(rawSent, 'video', 'delta') },
              wireSent: { audio: count(wireSent, 'audio'), video: count(wireSent, 'video'), videoKey: count(wireSent, 'video', 'key'), videoDelta: count(wireSent, 'video', 'delta') },
              wireRecv: { audio: count(wireRecv, 'audio'), video: count(wireRecv, 'video') },
              plainRecv: { audio: count(plainRecv, 'audio'), video: count(plainRecv, 'video') },
            },
            versions: {
              wireSent: [...new Set(wireSent.map((f) => f.version))],
              wireRecv: [...new Set(wireRecv.map((f) => f.version))],
            },
            malformedSent: wireSent.filter((f) => f.version !== 1 || f.length < f.prefix + 1 + 12 + 16).length,
            malformedRecv: wireRecv.filter((f) => f.version !== 1 || f.length < f.prefix + 1 + 12 + 16).length,
            rawChanged, plaintextScan, inboundScan, headersPreservedSent, headersPreservedRecv,
            samples: (() => {
              const isVideo = (f) => String(f.mime || '').toLowerCase().startsWith('video/');
              const pickKey = (list) => list.find((f) => isVideo(f) && f.type === 'key') || list.find(isVideo);
              const out = {};
              for (const [name, frames] of [['rawSent', wire.rawSent], ['wireSent', wire.wireSent], ['wireRecv', wire.wireRecv], ['plainRecv', wire.plainRecv]]) {
                const chosen = pickKey(frames);
                out[name] = chosen ? describe(chosen, name, true) : null;
              }
              return out;
            })(),
            samplePrefixes: (() => {
              const isVideo = (f) => String(f.mime || '').toLowerCase().startsWith('video/');
              const pickKey = (list) => list.find((f) => isVideo(f) && f.type === 'key') || list.find(isVideo);
              const out = {};
              for (const [name, frames] of [['rawSent', wire.rawSent], ['wireSent', wire.wireSent], ['wireRecv', wire.wireRecv], ['plainRecv', wire.plainRecv]]) {
                const chosen = pickKey(frames);
                out[name] = chosen ? hex(new Uint8Array(chosen.data).slice(0, 10)) : null;
              }
              return out;
            })(),
          };
        }"""
    )


def run_suite(channel=None, executable=None):
    relay = E2eeCallRelay()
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
        browser_a = pw.chromium.launch(**launch_opts)
        browser_b = pw.chromium.launch(**launch_opts)
        try:
            page_a = browser_a.new_context(viewport={"width": 390, "height": 844}).new_page()
            page_b = browser_b.new_context(viewport={"width": 390, "height": 844}).new_page()
            errors = []
            errors += bootstrap_page(page_a, relay, "a")
            errors += bootstrap_page(page_b, relay, "b")

            assert page_a.evaluate("window.__call.startCall('conv-e2ee-1', 'VIDEO')") is True
            wait_for(page_b, "window.__call.getCallSnapshot()?.state === 'INCOMING_RINGING'", label="callee ringing")
            call_id = page_a.evaluate("window.__call.getCallSnapshot().callId")
            offer_e2ee = relay.e2ee_offers.get(call_id)
            assert offer_e2ee and offer_e2ee["v"] == 1 and offer_e2ee["modes"] == ["web-v1"]
            assert offer_e2ee["required"] is True and len(offer_e2ee["pub"]) == 87, offer_e2ee

            assert page_b.evaluate("window.__call.acceptIncoming({ video: true })") is True
            wait_for(page_a, "window.__call.getCallSnapshot()?.state === 'ACTIVE'", label="caller active")
            wait_for(page_b, "window.__call.getCallSnapshot()?.state === 'ACTIVE'", label="callee active")

            accept_e2ee = relay.e2ee_accepts.get(call_id)
            assert accept_e2ee and accept_e2ee["v"] == 1 and accept_e2ee["mode"] == "web-v1", accept_e2ee
            assert len(accept_e2ee["pub"]) == 87 and accept_e2ee["pub"] != offer_e2ee["pub"]

            for label, page in (("a", page_a), ("b", page_b)):
                snap = page.evaluate("window.__call.getCallSnapshot()")
                assert snap["e2eeActive"] is True and snap["e2eeMode"] == "web-v1", (label, snap)
                wait_for(page, """() => {
                  const rv = document.getElementById('chat-call-remote-video');
                  return rv.muted === true && rv.videoWidth > 0 && rv.getVideoPlaybackQuality().totalVideoFrames > 1;
                }""", label=f"{label} decoded remote video")
                wait_for(page, """() => {
                  const ra = document.getElementById('chat-call-remote-audio');
                  return Boolean(ra.srcObject) && ra.srcObject.getAudioTracks().some((t) => t.readyState === 'live' && !t.muted);
                }""", label=f"{label} remote audio live")
                wait_for(page, """() => {
                  const badge = document.getElementById('chat-call-e2ee');
                  return badge && badge.hidden === false && document.getElementById('chat-call-e2ee-text').textContent.includes(window.__call.getCallSnapshot().e2eeCode);
                }""", label=f"{label} E2EE badge")
            code_a = page_a.evaluate("window.__call.getCallSnapshot().e2eeCode")
            code_b = page_b.evaluate("window.__call.getCallSnapshot().e2eeCode")
            assert code_a == code_b and len(code_a) == 9 and code_a[4] == "-", (code_a, code_b)

            assert_sdp_codecs(relay.sdp_by_caller[call_id], "caller SDP")
            assert_sdp_codecs(relay.sdp_by_callee[call_id], "callee SDP")

            for label, page in (("a", page_a), ("b", page_b)):
                wait_for(page, """() => {
                  const w = window.__wire;
                  return w.wireSent.length >= 12 && w.rawSent.length >= 8 && w.wireRecv.length >= 8 && w.plainRecv.length >= 4;
                }""", label=f"{label} wire frame capture")
            report_a = analyze_wire(page_a)
            report_b = analyze_wire(page_b)
            for label, report in (("a", report_a), ("b", report_b)):
                assert report["malformedSent"] == 0, (label, report["malformedSent"])
                assert report["malformedRecv"] == 0, (label, report["malformedRecv"])
                assert report["versions"]["wireSent"] == [1], (label, report["versions"])
                assert report["versions"]["wireRecv"] == [1], (label, report["versions"])
                assert report["rawChanged"]["unchanged"] is False and report["rawChanged"]["compared"] >= 4, (label, report["rawChanged"])
                assert report["plaintextScan"]["leaked"] is False, (label, report["plaintextScan"])
                assert report["inboundScan"]["leaked"] is False, (label, report["inboundScan"])
                assert report["counts"]["wireSent"]["audio"] >= 1, (label, report["counts"])
                assert report["counts"]["wireSent"]["video"] >= 2, (label, report["counts"])
                assert report["counts"]["wireRecv"]["audio"] >= 1 and report["counts"]["wireRecv"]["video"] >= 1, (label, report["counts"])
                assert report["counts"]["plainRecv"]["video"] >= 1, (label, report["counts"])
                assert report["samples"]["wireSent"]["prefix"] == 10 and report["samples"]["wireSent"]["frameType"] == "key"
                assert report["headersPreservedSent"]["preserved"] is True and report["headersPreservedSent"]["checked"] >= 2, (label, report["headersPreservedSent"])
                assert report["headersPreservedRecv"]["preserved"] is True and report["headersPreservedRecv"]["checked"] >= 1, (label, report["headersPreservedRecv"])
                for side in ("rawSent", "wireSent", "wireRecv", "plainRecv"):
                    prefix_hex = report["samplePrefixes"][side]
                    assert prefix_hex and prefix_hex[6:20] == "9d012a4001f000", (label, side, prefix_hex)
                assert report["samples"]["rawSent"]["length"] + 29 == report["samples"]["wireSent"]["length"]

            page_b.evaluate("window.__call.hangup()")
            wait_for(page_a, "window.__call.hasActiveCall() === false", label="caller ended")
            wait_for(page_b, "window.__call.hasActiveCall() === false", label="callee ended")
            for page in (page_a, page_b):
                assert page.evaluate("document.getElementById('chat-call-e2ee').hidden === true")
            assert not errors, f"Page errors: {errors}"
            print("PASS Call E2EE web-v1: required handshake, matching SAS/badge, VP8+Opus-only SDP, encrypted wire frames, decoded media", flush=True)
            print("EVIDENCE " + json.dumps({
                "callId": call_id,
                "e2eeMode": "web-v1",
                "sasA": code_a,
                "sasB": code_b,
                "offer": {"v": offer_e2ee["v"], "modes": offer_e2ee["modes"], "required": offer_e2ee["required"], "pubLen": len(offer_e2ee["pub"])},
                "accept": {"v": accept_e2ee["v"], "mode": accept_e2ee["mode"], "pubLen": len(accept_e2ee["pub"])},
                "wireA": {"counts": report_a["counts"], "sampleLengths": {k: v["length"] for k, v in report_a["samples"].items()}, "plaintextScan": report_a["plaintextScan"], "inboundScan": report_a["inboundScan"]},
                "wireB": {"counts": report_b["counts"], "sampleLengths": {k: v["length"] for k, v in report_b["samples"].items()}},
            }, ensure_ascii=True), flush=True)

            # 2) Voice-only answer to an E2EE video invite: call must stay ACTIVE on
            # encrypted audio instead of failing on the late unbound video receiver.
            relay.reset()
            assert page_a.evaluate("window.__call.startCall('conv-e2ee-1', 'VIDEO')") is True
            wait_for(page_b, "window.__call.getCallSnapshot()?.state === 'INCOMING_RINGING'", label="callee ringing 2")
            call_id_2 = page_a.evaluate("window.__call.getCallSnapshot().callId")
            assert page_b.evaluate("window.__call.acceptIncoming({ video: false })") is True
            wait_for(page_a, "window.__call.getCallSnapshot()?.state === 'ACTIVE'", label="caller active 2")
            wait_for(page_b, "window.__call.getCallSnapshot()?.state === 'ACTIVE'", label="callee active 2")
            page_a.wait_for_timeout(900)
            snap_a2 = page_a.evaluate("window.__call.getCallSnapshot()")
            snap_b2 = page_b.evaluate("window.__call.getCallSnapshot()")
            assert snap_a2["e2eeActive"] is True and snap_b2["e2eeActive"] is True, (snap_a2, snap_b2)
            assert snap_a2["e2eeCode"] == snap_b2["e2eeCode"], (snap_a2, snap_b2)
            assert relay.e2ee_accepts.get(call_id_2, {}).get("mode") == "web-v1", relay.e2ee_accepts.get(call_id_2)
            for label, page in (("a", page_a), ("b", page_b)):
                wait_for(page, """() => {
                  const ra = document.getElementById('chat-call-remote-audio');
                  return Boolean(ra.srcObject) && ra.srcObject.getAudioTracks().some((t) => t.readyState === 'live' && !t.muted);
                }""", label=f"{label} audio-only E2EE remote audio")
                assert page.evaluate("window.__call.getCallSnapshot()?.e2eeActive === true && document.getElementById('chat-call-e2ee').hidden === false")
            assert page_b.evaluate("""() => {
              const rv = document.getElementById('chat-call-remote-video');
              return rv.hidden === true && (!rv.srcObject || rv.srcObject.getVideoTracks().length === 0);
            }"""), "voice-only answer must not render an unbound remote video track"
            page_b.evaluate("window.__call.hangup()")
            wait_for(page_a, "window.__call.hasActiveCall() === false", label="caller ended 2")
            wait_for(page_b, "window.__call.hasActiveCall() === false", label="callee ended 2")
            assert not errors, f"Page errors: {errors}"
            print("PASS Call E2EE voice-only answer to video invite: audio stays encrypted/active, video m-line dropped fail-closed", flush=True)
        finally:
            browser_a.close()
            browser_b.close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--channel", default="chrome")
    parser.add_argument("--executable", type=Path)
    args = parser.parse_args()
    run_suite(channel=None if args.executable else args.channel, executable=args.executable)

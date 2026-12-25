"""Local two-browser Chromium WebRTC verification for 1:1 voice & video calling.

Exercises the real site/social/social-call.js module and site/social/index.html
markup inside two separate Chromium browser processes (Caller + Callee) with
an in-memory signaling relay mirroring CallService/STOMP semantics.
"""
import argparse
import json
import time
from pathlib import Path
from urllib.parse import urlsplit

from playwright.sync_api import sync_playwright

SITE_DIR = Path(__file__).resolve().parents[2] / "site"
SOCIAL_DIR = SITE_DIR / "social"
ORIGIN = "https://call-1to1.test"
FAKE_OFFER_PREFIX = "/api/social/v1/chat/calls/"


class CallRelay:
    """In-memory 1:1 call signaling relay mirroring server CallService routing."""

    def __init__(self):
        self.inboxes = {"a": [], "b": [], "b2": []}
        self.offers = {}
        self.sent_by = {"a": [], "b": [], "b2": []}

    def reset(self):
        for k in self.inboxes:
            self.inboxes[k].clear()
            self.sent_by[k].clear()
        self.offers.clear()

    def route_signal(self, sender, conv_id, sig):
        self.sent_by[sender].append(sig)
        kind = sig.get("type")
        call_id = sig.get("callId")
        targets = ["b", "b2"] if sender == "a" else ["a"]
        if kind == "INVITE":
            for t in targets:
                self.inboxes[t].append({
                    "eventType": "CALL_INVITE",
                    "callId": call_id,
                    "conversationId": conv_id,
                    "fromUserId": f"u-{sender}",
                    "callerDisplayName": "Minh Anh" if sender == "a" else "Bao Nam",
                    "e2eeEnabled": False,
                    "payload": {
                        "callId": call_id,
                        "mediaType": sig.get("mediaType", "AUDIO"),
                        "e2ee": sig.get("e2ee"),
                    },
                })
        elif kind == "ACCEPT":
            # Server broadcasts CALL_ACCEPTED to BOTH caller and callee (all tabs/devices).
            for t in ("a", "b", "b2"):
                self.inboxes[t].append({
                    "eventType": "CALL_ACCEPTED",
                    "callId": call_id,
                    "conversationId": conv_id,
                    "fromUserId": f"u-{sender}",
                    "payload": {"callId": call_id, "e2ee": sig.get("e2ee")},
                })
        elif kind == "SDP":
            sdp = sig.get("sdp")
            if sdp and sdp.get("type") == "offer":
                self.offers[call_id] = sdp
            for t in targets:
                self.inboxes[t].append({
                    "eventType": "CALL_SDP",
                    "callId": call_id,
                    "conversationId": conv_id,
                    "fromUserId": f"u-{sender}",
                    "payload": {"callId": call_id, "sdp": sdp},
                })
        elif kind == "ICE":
            for t in targets:
                self.inboxes[t].append({
                    "eventType": "CALL_ICE",
                    "callId": call_id,
                    "conversationId": conv_id,
                    "fromUserId": f"u-{sender}",
                    "payload": {"callId": call_id, "candidate": sig.get("candidate")},
                })
        elif kind in ("END", "CANCEL", "REJECT"):
            evt = {"END": "CALL_ENDED", "CANCEL": "CALL_CANCELLED", "REJECT": "CALL_REJECTED"}[kind]
            for t in targets:
                self.inboxes[t].append({
                    "eventType": evt,
                    "callId": call_id,
                    "conversationId": conv_id,
                    "fromUserId": f"u-{sender}",
                    "payload": {"callId": call_id},
                })

    def drain(self, actor):
        items = list(self.inboxes[actor])
        self.inboxes[actor].clear()
        return items


def build_fixture_html():
    raw = (SOCIAL_DIR / "index.html").read_text(encoding="utf-8")
    # Extract only the real 1:1 call overlay, mini-bar and toast nodes.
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


def serve_static(route, relay, actor):
    url = urlsplit(route.request.url)
    if url.hostname != "call-1to1.test":
        route.abort()
        return
    if url.path == "/":
        route.fulfill(body=build_fixture_html(), content_type="text/html; charset=utf-8")
        return
    if url.path.startswith(FAKE_OFFER_PREFIX):
        if url.path.endswith("/ice-config"):
            route.fulfill(
                content_type="application/json",
                body=json.dumps({
                    "iceServers": [{"urls": ["stun:stun.l.google.com:19302"], "username": None, "credential": None}],
                    "ttlSeconds": 300,
                }),
            )
            return
        if url.path.endswith("/offer"):
            call_id = url.path.removeprefix(FAKE_OFFER_PREFIX).removesuffix("/offer")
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
    page.route("**/*", lambda route: serve_static(route, relay, actor))

    def send_signal(conv_id, sig):
        relay.route_signal(actor, conv_id, sig)
        return True

    def drain_events():
        return relay.drain(actor)

    page.expose_function("__relaySend", send_signal)
    page.expose_function("__relayDrain", drain_events)
    page.goto(ORIGIN + "/")
    page.evaluate(
        """async ([actor]) => {
          const { initSocialCall } = await import('/social/social-call.js');
          const origAddTrack = RTCPeerConnection.prototype.addTrack;
          window.__pcs = [];
          window.__avatarBuildCount = 0;
          const OrigPC = window.RTCPeerConnection;
          window.RTCPeerConnection = function(cfg) {
            const pc = new OrigPC(cfg);
            window.__pcs.push(pc);
            return pc;
          };
          window.RTCPeerConnection.prototype = OrigPC.prototype;

          // Synthetic canvas video + oscillator audio stream for deterministic Windows WebRTC.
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
            getConversation: (id) => id === 'conv-dm-1'
              ? { id, type: 'DIRECT', e2eeEnabled: false }
              : null,
            getPeerDisplay: () => ({ displayName: actor === 'a' ? 'Bao Nam Very Long Name For Overlap Check' : 'Minh Anh' }),
            makeAvatar: (u, cls) => {
              window.__avatarBuildCount += 1;
              const s = document.createElement('span');
              s.className = 'avatar-initial ' + cls;
              s.textContent = (u?.displayName || 'N').slice(0, 2);
              return s;
            },
            sendSignal: (convId, sig) => { window.__relaySend(convId, sig); return true; },
            isStompConnected: () => true,
            getLang: () => 'vi',
            PeerConnectionImpl: window.RTCPeerConnection,
            mediaDevices,
            AudioContextImpl: undefined,
          });
          // Poll relay for incoming signaling frames.
          window.__pollId = setInterval(async () => {
            const events = await window.__relayDrain();
            for (const ev of events) window.__call.handleCallEvent(ev);
          }, 40);
          window.__origAddTrack = origAddTrack;
        }""",
        [actor],
    )
    return errors


def wait_for(page, expr, timeout_s=20, label="condition"):
    deadline = time.monotonic() + timeout_s
    while time.monotonic() < deadline:
        if page.evaluate(expr):
            return
        page.wait_for_timeout(120)
    raise AssertionError(f"Timed out waiting for {label}")


def run_suite(channel=None, executable=None):
    relay = CallRelay()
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
        b_a = pw.chromium.launch(**launch_opts)
        b_b = pw.chromium.launch(**launch_opts)
        try:
            ctx_a = b_a.new_context(viewport={"width": 390, "height": 844})
            ctx_b = b_b.new_context(viewport={"width": 390, "height": 844})
            page_a = ctx_a.new_page()
            page_b = ctx_b.new_page()
            page_b2 = ctx_b.new_page()
            errs = []
            errs += bootstrap_page(page_a, relay, "a")
            errs += bootstrap_page(page_b, relay, "b")
            errs += bootstrap_page(page_b2, relay, "b2")

            # 1) Web-to-Web 1:1 Video Call + Multi-tab CALL_ACCEPTED dismiss + no double audio + layout check
            page_a.evaluate("window.__call.startCall('conv-dm-1', 'VIDEO')")
            wait_for(page_b, "window.__call.getCallSnapshot()?.state === 'INCOMING_RINGING'", label="b incoming video")
            wait_for(page_b2, "window.__call.getCallSnapshot()?.state === 'INCOMING_RINGING'", label="b2 incoming video")

            # Check WCAG contrast on Accept / Decline buttons in dark theme.
            contrasts = page_b.evaluate("""() => {
              const parse = (rgb) => rgb.match(/[\\d.]+/g).slice(0, 3).map(Number);
              const lum = ([r, g, b]) => [r, g, b].map(v => {
                v /= 255; return v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4;
              }).reduce((a, v, i) => a + v * [0.2126, 0.7152, 0.0722][i], 0);
              const ratio = (id) => {
                const s = getComputedStyle(document.getElementById(id));
                const l1 = lum(parse(s.color)), l2 = lum(parse(s.backgroundColor));
                return (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05);
              };
              return { accept: ratio('chat-call-accept-video'), decline: ratio('chat-call-decline-btn') };
            }""")
            assert contrasts["accept"] >= 4.5, f"Accept contrast too low: {contrasts}"
            assert contrasts["decline"] >= 4.5, f"Decline contrast too low: {contrasts}"

            page_b.evaluate("window.__call.acceptIncoming({ video: true })")
            # P1-2: second tab MUST stop ringing silently without sending REJECT!
            wait_for(page_b2, "!window.__call.hasActiveCall()", label="b2 dismissed on CALL_ACCEPTED")
            assert not any(s.get("type") == "REJECT" for s in relay.sent_by["b2"]), "b2 must not REJECT!"

            wait_for(page_a, "window.__pcs[0]?.connectionState === 'connected'", label="a connected")
            wait_for(page_b, "window.__pcs[0]?.connectionState === 'connected'", label="b connected")

            # Verify real decoded video frames + remote video muted (P1-1 no double audio) + live audio bytes.
            for label, pg in (("a", page_a), ("b", page_b)):
                wait_for(pg, """() => {
                  const rv = document.getElementById('chat-call-remote-video');
                  return rv.muted === true && rv.videoWidth > 0 && rv.getVideoPlaybackQuality().totalVideoFrames > 1;
                }""", label=f"{label} video frames")
                wait_for(pg, """async () => {
                  const stats = await window.__pcs[0].getStats();
                  for (const s of stats.values()) {
                    if (s.type === 'inbound-rtp' && s.kind === 'audio' && s.bytesReceived > 0) return true;
                  }
                  return false;
                }""", label=f"{label} audio bytes")

            # P2-1: verify avatar DOM is NOT rebuilt across 2+ seconds of active call timer.
            av_before = page_a.evaluate("window.__avatarBuildCount")
            page_a.wait_for_timeout(2300)
            av_after = page_a.evaluate("window.__avatarBuildCount")
            assert av_after == av_before, f"Avatar rebuilt during active timer: {av_before} -> {av_after}"

            # Check peer card does NOT overlap local PiP at 390x844 and 320x640, and mini-bar fits 320px!
            for vw, vh in ((390, 844), (320, 640), (667, 375)):
                page_a.set_viewport_size({"width": vw, "height": vh})
                page_a.wait_for_timeout(120)
                overlap = page_a.evaluate("""() => {
                  const card = document.getElementById('chat-call-peer-card').getBoundingClientRect();
                  const pip = document.getElementById('chat-call-local-wrap').getBoundingClientRect();
                  return card.right > pip.left + 1 && card.bottom > pip.top + 1;
                }""")
                assert not overlap, f"Peer card overlaps PiP at {vw}x{vh}"

            page_a.set_viewport_size({"width": 320, "height": 640})
            page_a.evaluate("window.__call.setMinimized(true)")
            page_a.wait_for_timeout(100)
            mini_ok = page_a.evaluate("""() => {
              const r = document.getElementById('chat-call-mini-bar').getBoundingClientRect();
              return r.left >= -1 && r.right <= innerWidth + 1;
            }""")
            assert mini_ok, "Mini bar clips outside 320px viewport"
            page_a.evaluate("window.__call.hangup('endedStatus')")
            wait_for(page_b, "!window.__call.hasActiveCall()", label="b ended")
            for pg in (page_a, page_b):
                assert pg.evaluate("window.__localStreams.every(s => s.getTracks().every(t => t.readyState === 'ended'))")
            print("PASS 1:1 Web-to-Web video, multi-tab CALL_ACCEPTED, no double audio, contrast, layout, avatar stability, cleanup", flush=True)

            # 2) Simulated Android separate-stream interop (P0-1 regression!)
            relay.reset()
            # The raw Android peer below drains actor "a" itself; stop the web
            # controller's poll loop so it cannot consume CALL_SDP/CALL_ICE first.
            page_a.evaluate("clearInterval(window.__pollId); window.__pcs = []; window.__localStreams = [];")
            page_b.evaluate("window.__pcs = []; window.__localStreams = [];")
            page_a.evaluate("""async () => {
              const ac = new AudioContext();
              const osc = ac.createOscillator();
              const dst = ac.createMediaStreamDestination();
              osc.connect(dst); osc.start();
              const canvas = document.createElement('canvas');
              canvas.width = 160; canvas.height = 120;
              const ctx = canvas.getContext('2d');
              let n = 0;
              const draw = () => { ctx.fillStyle = n++ % 2 ? '#118844' : '#881144'; ctx.fillRect(0,0,160,120); };
              draw();
              const iv = setInterval(draw, 120);
              const vt = canvas.captureStream(10).getVideoTracks()[0];
              const origStop = vt.stop.bind(vt);
              vt.stop = () => { clearInterval(iv); ac.close().catch(() => {}); origStop(); };
              const pc = new RTCPeerConnection({ iceServers: [] });
              window.__pcs.push(pc);
              pc.addTrack(dst.stream.getAudioTracks()[0], new MediaStream([dst.stream.getAudioTracks()[0]]));
              pc.addTrack(vt, new MediaStream([vt]));
              pc.onicecandidate = (e) => {
                if (e.candidate) window.__relaySend('conv-dm-1', {
                  type: 'ICE', callId: 'android-sep-1',
                  candidate: { sdpMid: e.candidate.sdpMid, sdpMLineIndex: e.candidate.sdpMLineIndex, candidate: e.candidate.candidate }
                });
              };
              window.__relaySend('conv-dm-1', { type: 'INVITE', callId: 'android-sep-1', mediaType: 'VIDEO' });
              window.__androidPc = pc;
            }""")
            wait_for(page_b, "window.__call.getCallSnapshot()?.state === 'INCOMING_RINGING'", label="b android invite")
            page_b.evaluate("window.__call.acceptIncoming({ video: true })")
            page_a.evaluate("""async () => {
              const offer = await window.__androidPc.createOffer();
              await window.__androidPc.setLocalDescription(offer);
              window.__relaySend('conv-dm-1', { type: 'SDP', callId: 'android-sep-1', sdp: { type: 'offer', description: offer.sdp } });
              let remoteSet = false;
              const pendingIce = [];
              const drainAndroidSignals = async () => {
                const evs = await window.__relayDrain();
                for (const ev of evs) {
                  if (ev.callId !== 'android-sep-1') continue;
                  if (ev.eventType === 'CALL_SDP' && ev.payload?.sdp?.type === 'answer' && !remoteSet) {
                    remoteSet = true;
                    await window.__androidPc.setRemoteDescription({ type: 'answer', sdp: ev.payload.sdp.description });
                    for (const candidate of pendingIce.splice(0)) {
                      await window.__androidPc.addIceCandidate(candidate).catch(() => {});
                    }
                  } else if (ev.eventType === 'CALL_ICE' && ev.payload?.candidate) {
                    if (remoteSet) await window.__androidPc.addIceCandidate(ev.payload.candidate).catch(() => {});
                    else pendingIce.push(ev.payload.candidate);
                  }
                }
              };
              // Keep draining after the answer: candidates may arrive both before
              // and after the SDP answer, and pre-answer candidates must be buffered.
              window.__androidDrain = setInterval(() => { void drainAndroidSignals(); }, 40);
            }""")
            wait_for(page_b, "window.__pcs[0]?.connectionState === 'connected'", label="b android connected")
            wait_for(page_b, """() => {
              const ra = document.getElementById('chat-call-remote-audio');
              const rv = document.getElementById('chat-call-remote-video');
              return ra.srcObject
                && ra.srcObject.getAudioTracks().length === 1
                && ra.srcObject.getVideoTracks().length === 1
                && rv.muted === true
                && rv.videoWidth > 0;
            }""", label="b keeps BOTH audio and video from Android separate streams")
            page_b.evaluate("window.__call.hangup('endedStatus')")
            page_a.evaluate("clearInterval(window.__androidDrain); window.__androidPc.close()")
            print("PASS P0-1 simulated Android separate-stream audio+video interop", flush=True)

            assert not errs, f"Page errors: {errs}"
        finally:
            b_a.close()
            b_b.close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--channel", default="chrome")
    parser.add_argument("--executable", type=Path)
    args = parser.parse_args()
    run_suite(channel=None if args.executable else args.channel, executable=args.executable)

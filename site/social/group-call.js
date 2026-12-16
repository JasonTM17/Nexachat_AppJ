// Shared by Social and the bundled, origin-locked Android call screen.
const labels = {
  vi: {
    lostCamera: 'Camera đã dừng',
    audio: 'Gọi thoại nhóm', video: 'Gọi video nhóm', me: 'Bạn', guest: 'Thành viên',
    waiting: 'Đang chờ thành viên khác tham gia', connecting: 'Đang kết nối…',
    connected: 'người trong cuộc gọi', reconnect: 'Đang kết nối lại…', failed: 'Mất kết nối',
    mute: 'Tắt mic', unmute: 'Bật mic', off: 'Tắt camera', on: 'Bật camera',
    end: 'Rời cuộc gọi', close: 'Đóng', play: 'Phát âm thanh', muted: 'Đã tắt mic',
    unsupported: 'Thiết bị này chưa hỗ trợ gọi nhóm.',
    denied: 'Cần quyền dùng micro để gọi thoại và quyền camera để gọi video.',
    media: 'Không thể mở micro hoặc camera. Hãy kiểm tra thiết bị và thử lại.',
    access: 'Bạn không còn quyền vào cuộc gọi này.',
    busy: 'Phòng đã đủ 6 người hoặc tài khoản đang trong cuộc gọi.',
    error: 'Không thể kết nối phòng gọi. Hãy kiểm tra mạng và thử lại.',
  },
  en: {
    lostCamera: 'Camera stopped',
    audio: 'Group audio call', video: 'Group video call', me: 'You', guest: 'Member',
    waiting: 'Waiting for others to join', connecting: 'Connecting…',
    connected: 'people in this call', reconnect: 'Reconnecting…', failed: 'Disconnected',
    mute: 'Mute', unmute: 'Unmute', off: 'Camera off', on: 'Camera on',
    end: 'Leave call', close: 'Close', play: 'Play audio', muted: 'Muted',
    unsupported: 'This device does not support group calls.',
    denied: 'Allow microphone access for calls and camera access for video.',
    media: 'Could not open the microphone or camera. Check your device and try again.',
    access: 'You no longer have access to this call.',
    busy: 'The room is full (6 people) or your account is already in a call.',
    error: 'Could not connect to the call. Check your connection and try again.',
  },
};

const icons = {
  mic: 'M9 6a3 3 0 0 1 6 0v6a3 3 0 0 1-6 0ZM5 11v1a7 7 0 0 0 14 0v-1M12 19v3',
  camera: 'M4 5h10a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2ZM16 10l6-4v12l-6-4',
  leave: 'M2 15Q0 12 4 10C8 7 16 7 20 10Q24 12 22 15L18 17Q16 17 16 15V13Q12 11 8 13V15Q8 17 6 17Z',
};

function makeRoom(doc, text, video) {
  function element(tag, name, content = '') {
    const node = doc.createElement(tag);
    node.className = 'gc-' + name;
    node.textContent = content;
    return node;
  }
  const dialog = element('dialog', 'room');
  const title = element('h2', 'heading', video ? text.video : text.audio);
  const status = element('p', 'status', text.connecting);
  status.setAttribute('role', 'status');
  dialog.setAttribute('aria-label', title.textContent);
  const grid = element('div', 'grid');
  const controls = element('div', 'controls');
  function button(icon, name) {
    const btn = element('button', 'control');
    const svg = doc.createElementNS('http://www.w3.org/2000/svg', 'svg');
    svg.setAttribute('viewBox', '0 0 24 24');
    svg.setAttribute('aria-hidden', 'true');
    const path = doc.createElementNS(svg.namespaceURI, 'path');
    path.setAttribute('d', icons[icon]);
    svg.append(path);
    btn.append(svg, element('span', 'label', name));
    btn.type = 'button';
    btn.dataset.icon = icon;
    controls.append(btn);
    return btn;
  }
  const mic = button('mic', text.mute);
  const camera = button('camera', text.off);
  const leave = button('leave', text.end);
  camera.hidden = !video;
  mic.disabled = camera.disabled = true;
  dialog.append(title, status, grid, controls);
  doc.body.append(dialog);
  dialog.showModal();
  leave.focus();

  function tile(name, local = false) {
    const panel = element('div', 'tile');
    const initials = element('span', 'initials', Array.from(name.trim())[0]?.toUpperCase() || '•');
    initials.setAttribute('aria-hidden', 'true');
    const player = element('video', 'player');
    player.autoplay = true;
    player.playsInline = true;
    player.muted = local;
    player.classList.toggle('gc-self', local);
    const identity = element('span', 'name', name);
    const notice = element('span', 'notice', local ? '' : text.connecting);
    const play = element('button', 'play', text.play);
    play.type = 'button';
    play.hidden = true;
    const resume = () => player.play().then(() => { play.hidden = true; }, () => {
      if (!local && player.srcObject && player.paused) play.hidden = false;
    });
    play.onclick = resume;
    panel.append(initials, player, identity, notice, play);
    grid.append(panel);
    let cameraActive = false;
    function refresh() {
      const showing = cameraActive && player.srcObject?.getVideoTracks()
        .some(track => track.readyState === 'live' && !track.muted);
      player.classList.toggle('gc-visible', Boolean(showing));
    }
    return {
      notice,
      showCamera(visible) { cameraActive = visible; refresh(); },
      stream(stream) {
        player.srcObject = stream;
        for (const track of stream.getVideoTracks()) {
          track.onmute = track.onunmute = track.onended = refresh;
        }
        refresh();
        void resume();
      },
      remove() {
        player.pause();
        player.srcObject = null;
        panel.remove();
      },
    };
  }
  return { dialog, grid, status, mic, camera, leave, tile };
}

// Each member owns a single connection to each other member. Compare opaque
// session ids, not user names, so both ends select exactly one offerer.
export function startGroupCall({ conversationId, video, client, doc, win, lang, onClose }) {
  const t = labels[lang] || labels.en;
  const ui = makeRoom(doc, t, video);
  const peers = new Map();
  const base = '/chat/conversations/' + encodeURIComponent(conversationId) + '/group-call/';
  const post = (op, body) => client.request(base + op, { method: 'POST', body });
  const self = ui.tile(t.me, true);
  let local, sessionId, iceServers, timer, leaseTimer, ended = false, closed = false;
  let cursor = 0;
  let failures = 0;

  function removePeer(id) {
    const peer = peers.get(id);
    if (!peer) return;
    peers.delete(id);
    peer.pc.close();
    peer.tile.remove();
  }
  function end() {
    if (ended) return;
    ended = true;
    win.clearTimeout(timer);
    win.clearTimeout(leaseTimer);
    for (const id of peers.keys()) removePeer(id);
    for (const track of local?.getTracks() || []) track.stop();
    self.remove();
    if (sessionId) post('leave', { sessionId }).catch(() => {});
  }
  function close() {
    if (closed) return;
    closed = true;
    end();
    win.removeEventListener('pagehide', close);
    ui.dialog.close();
    ui.dialog.remove();
    onClose?.();
  }
  function fail(reason) {
    if (ended) return;
    end();
    ui.status.textContent = reason;
    ui.grid.hidden = ui.mic.hidden = ui.camera.hidden = true;
    ui.leave.lastElementChild.textContent = t.close;
    ui.leave.focus();
  }
  ui.leave.onclick = close;
  ui.dialog.oncancel = ui.dialog.onclose = close;
  win.addEventListener('pagehide', close);

  function localFlags() {
    const camera = local.getVideoTracks()[0];
    return { muted: !local.getAudioTracks()[0]?.enabled, camera: !!camera?.enabled && camera.readyState !== 'ended' };
  }

  // A hung fetch must not keep sending media indefinitely after membership
  // changes. The server grants a 25-second lease on join and each poll.
  function renewLease() {
    win.clearTimeout(leaseTimer);
    leaseTimer = win.setTimeout(() => fail(t.error), 20000);
  }

  function updatePeer(peer) {
    const state = peer.pc.connectionState;
    if (state === 'connected') peer.tile.notice.textContent = peer.muted ? t.muted : '';
    else if (state === 'failed') peer.tile.notice.textContent = t.failed;
    else peer.tile.notice.textContent = state === 'disconnected' ? t.reconnect : t.connecting;
  }

  function createPeer(member) {
    const id = member.sessionId;
    const pc = new win.RTCPeerConnection({ iceServers, bundlePolicy: 'max-bundle' });
    const tile = ui.tile(member.displayName || t.guest);
    const stream = new win.MediaStream();
    tile.showCamera(Boolean(member.video));
    const peer = { pc, tile, pending: [], muted: false, out: Promise.resolve() };
    peers.set(id, peer);
    const active = () => !ended && peers.get(id) === peer;
    // Trickle ICE can fire during setLocalDescription. A per-peer send queue
    // and a receive-side buffer handle either candidate/description order.
    peer.send = message => {
      peer.out = peer.out.then(async () => {
        if (!active()) return;
        await post('signal', { sessionId, to: id, payload: JSON.stringify(message) });
      }).catch(error => {
        if (active() && error.status !== 404) fail(error.status === 403 ? t.access : t.error);
      });
    };
    pc.onicecandidate = event => { if (event.candidate) peer.send({ candidate: event.candidate }); };
    pc.ontrack = event => {
      if (!active()) return;
      stream.addTrack(event.track);
      tile.stream(stream);
    };
    pc.onconnectionstatechange = () => {
      if (!active()) return;
      updatePeer(peer);
      if (pc.connectionState === 'failed' && sessionId < id && !peer.restarted) {
        peer.restarted = true;
        void offer(true).catch(() => { if (active()) tile.notice.textContent = t.failed; });
      }
    };
    for (const track of local.getTracks()) pc.addTrack(track, local);
    // An audio-only initiator still needs a video m-line for a video answer.
    if (!video && member.video && sessionId < id) pc.addTransceiver('video', { direction: 'recvonly' });
    async function offer(iceRestart) {
      const description = await pc.createOffer({ iceRestart });
      if (!active()) return;
      await pc.setLocalDescription(description);
      peer.send({ description: pc.localDescription });
    }
    if (sessionId < id) void offer(false).catch(() => { if (active()) tile.notice.textContent = t.failed; });
    peer.send(localFlags());
    return peer;
  }

  function roster(members) {
    const live = new Set(members.map(m => m.sessionId));
    for (const id of peers.keys()) if (!live.has(id)) removePeer(id);
    for (const member of members) {
      if (member.sessionId !== sessionId && !peers.has(member.sessionId)) createPeer(member);
    }
    const status = peers.size ? (peers.size + 1) + ' ' + t.connected : t.waiting;
    if (ui.status.textContent !== status) ui.status.textContent = status;
  }

  async function receive({ from, payload }) {
    const peer = peers.get(from);
    if (!peer) return;
    const message = JSON.parse(payload);
    const { pc } = peer;
    if (message.description) {
      const expected = sessionId < from ? 'answer' : 'offer';
      if (message.description.type !== expected) return;
      await pc.setRemoteDescription(message.description);
      if (expected === 'offer') {
        await pc.setLocalDescription(await pc.createAnswer());
        peer.send({ description: pc.localDescription });
      }
      for (const candidate of peer.pending.splice(0)) await pc.addIceCandidate(candidate);
    } else if (message.candidate) {
      if (pc.remoteDescription) await pc.addIceCandidate(message.candidate);
      else if (peer.pending.length < 64) peer.pending.push(message.candidate);
    } else if (typeof message.muted === 'boolean') {
      peer.muted = message.muted;
      peer.tile.showCamera(Boolean(message.camera));
      updatePeer(peer);
    }
  }

  function updateMediaState() {
    const flags = localFlags();
    self.showCamera(flags.camera);
    self.notice.textContent = video && local.getVideoTracks()[0]?.readyState === 'ended'
      ? t.lostCamera : flags.muted ? t.muted : '';
    for (const peer of peers.values()) peer.send(flags);
  }

  // Losing the camera should not silently freeze an image or end audio. Re-open
  // capture only on an explicit tap. Keep the same negotiated sender.
  function watchCamera(track) {
    if (!track) return;
    const lost = () => {
      if (ended || local.getVideoTracks()[0] !== track) return;
      updateMediaState();
      ui.camera.lastElementChild.textContent = t.on;
      ui.camera.setAttribute('aria-pressed', 'true');
      ui.camera.onclick = async () => {
        if (ended || ui.camera.disabled) return;
        ui.camera.disabled = true;
        let fresh;
        try {
          const stream = await win.navigator.mediaDevices.getUserMedia({ audio: false, video: cameraOptions });
          fresh = stream.getVideoTracks()[0];
          if (ended) return;
          if (!fresh || fresh.readyState !== 'live') throw new Error('camera unavailable');
          local.removeTrack(track);
          local.addTrack(fresh);
          await Promise.all([...peers.values()].map(peer => {
            const sender = peer.pc.getSenders().find(item => item.track === track);
            return sender?.replaceTrack(fresh);
          }));
          if (ended) return;
          self.stream(local);
          ui.camera.lastElementChild.textContent = t.off;
          control(ui.camera, fresh, t.off, t.on);
          watchCamera(fresh);
          updateMediaState();
        } catch {
          if (!ended && fresh && local.getVideoTracks().includes(fresh)) fail(t.media);
          else if (!ended) ui.camera.disabled = false;
        } finally {
          if (ended || (fresh && !local.getVideoTracks().includes(fresh))) fresh?.stop();
        }
      };
    };
    track.addEventListener('ended', lost, { once: true });
    if (track.readyState === 'ended') lost();
  }

  function control(button, track, enabled, disabled) {
    if (!track) return;
    button.disabled = false;
    button.setAttribute('aria-pressed', 'false');
    button.onclick = () => {
      track.enabled = !track.enabled;
      button.setAttribute('aria-pressed', String(!track.enabled));
      button.lastElementChild.textContent = track.enabled ? enabled : disabled;
      updateMediaState();
    };
  }

  async function poll() {
    if (ended) return;
    try {
      const data = await post('poll', { sessionId, after: cursor });
      if (ended) return;
      renewLease();
      failures = 0;
      roster(data.peers);
      for (const signal of data.signals || []) {
        if (ended) return;
        if (signal.seq <= cursor) continue;
        try { await receive(signal); } catch {
          // A malformed signal from one participant must not stall the room.
          const p = peers.get(signal.from);
          if (p && p.pc.connectionState !== 'connected') p.tile.notice.textContent = t.failed;
        }
        cursor = signal.seq;
      }
    } catch (error) {
      if ([401, 403, 404].includes(error.status)) return fail(t.access);
      if (++failures >= 3) return fail(t.error);
      ui.status.textContent = t.reconnect;
    }
    const connecting = Array.from(peers.values()).some(p => p.pc.connectionState === 'connecting'
      || p.pc.connectionState === 'new');
    if (!ended) timer = win.setTimeout(poll, connecting ? 1000 : 2000);
  }

  const cameraOptions = { facingMode: 'user', width: { ideal: 480 }, height: { ideal: 360 },
    frameRate: { ideal: 18, max: 24 } };

  async function join() {
    if (!win.navigator?.mediaDevices?.getUserMedia || !win.RTCPeerConnection) return fail(t.unsupported);
    try {
      local = await win.navigator.mediaDevices.getUserMedia({
        audio: { echoCancellation: true, noiseSuppression: true },
        video: video ? cameraOptions : false,
      });
    } catch (error) {
      return fail(error.name === 'NotAllowedError' ? t.denied : t.media);
    }
    if (ended) {
      for (const track of local.getTracks()) track.stop();
      return;
    }
    try {
      self.stream(local);
      self.showCamera(video);
      renewLease();
      const data = await post('join', { video });
      sessionId = data.sessionId;
      if (ended) {
        await post('leave', { sessionId });
        return;
      }
      renewLease();
      iceServers = data.iceServers || [];
      roster(data.peers);
      control(ui.mic, local.getAudioTracks()[0], t.mute, t.unmute);
      control(ui.camera, local.getVideoTracks()[0], t.off, t.on);
      watchCamera(local.getVideoTracks()[0]);
      local.getAudioTracks()[0]?.addEventListener?.('ended', () => fail(t.media), { once: true });
      void poll();
    } catch (error) {
      if (error.status === 409) return fail(t.busy);
      fail([401, 403, 404].includes(error.status) ? t.access : t.error);
    }
  }
  void join();
  return close;
}

// On Android, the APK supplies this module and stylesheet from a private
// HTTPS origin. The dedicated port can perform only the four call operations.
// The browser never receives the app bearer token or a native JS interface.
if (globalThis.location?.href === 'https://appassets.androidplatform.net/group-call/index.html') {
  window.addEventListener('message', event => {
    const port = event.ports[0];
    if (!port) return;
    const config = JSON.parse(event.data);
    const pending = new Map();
    let nextId = 0;
    port.onmessage = reply => {
      const { id, status, result } = JSON.parse(reply.data);
      const entry = pending.get(id);
      if (!entry) return;
      pending.delete(id);
      if (status >= 200 && status < 300) entry.resolve(result);
      else entry.reject({ status });
    };
    const client = {
      request(path, { body }) {
        return new Promise((resolve, reject) => {
          const id = ++nextId;
          pending.set(id, { resolve, reject });
          port.postMessage(JSON.stringify({ id, operation: path.split('/').pop(), body }));
        });
      },
    };
    port.postMessage('ready');
    startGroupCall({ ...config, client, doc: document, win: window, onClose: () => port.postMessage('close') });
  }, { once: true });
}

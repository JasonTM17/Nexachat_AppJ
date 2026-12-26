import { resolveCopy } from './i18n/registry.js';
// Shared by Social and the bundled, origin-locked Android call screen.
import {
  attachCallE2eeStream,
  buildCallE2eeOffer,
  createCallE2eeIdentity,
  createLockedCallFrameCipher,
  deriveCallE2eeKeys,
  groupCallE2eeScope,
  isCallE2eeSupported,
  parseCallE2eeOffer,
  preferCallE2eeCodecs,
} from './call-e2ee.js';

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
    cameraFallback: 'Không mở được camera. Đã tham gia bằng giọng nói.',
    access: 'Bạn không còn quyền vào cuộc gọi này.',
    ended: 'Cuộc gọi đã kết thúc.',
    busy: 'Phòng đã đủ 6 người hoặc tài khoản đang trong cuộc gọi.',
    error: 'Không thể kết nối phòng gọi. Hãy kiểm tra mạng và thử lại.',
    audioSettings: 'Âm thanh', audioTitle: 'Tùy chỉnh âm thanh', closeAudio: 'Đóng tùy chỉnh âm thanh',
    microphone: 'Micro', micLevel: 'Âm lượng micro', speaker: 'Loa', speakerLevel: 'Âm lượng loa',
    noiseSuppression: 'Khử ồn', echoCancellation: 'Khử tiếng vọng', autoGainControl: 'Tự động cân bằng âm lượng',
    defaultDevice: 'Mặc định', micOption: 'Micro {n}', speakerOption: 'Loa {n}',
    resetAudio: 'Đặt lại', devicesUnsupported: 'Trình duyệt này không cho chọn thiết bị âm thanh.',
    processingUnsupported: 'Thiết bị không hỗ trợ một số tùy chọn đã tắt.',
    gainUnsupported: 'Trình duyệt này không hỗ trợ chỉnh âm lượng micro.',
    audioSwitchFailed: 'Không chuyển được thiết bị âm thanh. Đã giữ thiết bị cũ.',
    audioApplyFailed: 'Không áp dụng được thiết lập âm thanh.',
    e2eeActive: 'Mã hóa đầu cuối', e2eePending: 'Đang mã hóa…',
    e2eeTransport: 'Mã hóa vận chuyển', e2eeFailed: 'Không thể mã hóa đầu cuối',
    e2eeSas: 'Mã xác minh',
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
    cameraFallback: 'Camera unavailable. Joined with voice.',
    access: 'You no longer have access to this call.',
    ended: 'This call has ended.',
    busy: 'The room is full (6 people) or your account is already in a call.',
    error: 'Could not connect to the call. Check your connection and try again.',
    audioSettings: 'Audio', audioTitle: 'Audio settings', closeAudio: 'Close audio settings',
    microphone: 'Microphone', micLevel: 'Mic volume', speaker: 'Speaker', speakerLevel: 'Speaker volume',
    noiseSuppression: 'Noise suppression', echoCancellation: 'Echo cancellation', autoGainControl: 'Auto gain',
    defaultDevice: 'Default', micOption: 'Microphone {n}', speakerOption: 'Speaker {n}',
    resetAudio: 'Reset', devicesUnsupported: 'This browser does not support choosing audio devices.',
    processingUnsupported: 'Some unavailable options are turned off for this device.',
    gainUnsupported: 'This browser does not support microphone volume.',
    audioSwitchFailed: 'Could not switch audio device. Kept the previous one.',
    audioApplyFailed: 'Could not apply audio settings.',
    e2eeActive: 'End-to-end encrypted', e2eePending: 'Encrypting…',
    e2eeTransport: 'Transport encryption', e2eeFailed: 'Could not encrypt end-to-end',
    e2eeSas: 'Verification code',
  },
};

const icons = {
  mic: 'M9 6a3 3 0 0 1 6 0v6a3 3 0 0 1-6 0ZM5 11v1a7 7 0 0 0 14 0v-1M12 19v3',
  camera: 'M4 5h10a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2ZM16 10l6-4v12l-6-4',
  leave: 'M2 15Q0 12 4 10C8 7 16 7 20 10Q24 12 22 15L18 17Q16 17 16 15V13Q12 11 8 13V15Q8 17 6 17Z',
  audio: 'M4 14v-2a8 8 0 0 1 16 0v2M4 14H3a1 1 0 0 0-1 1v3a1 1 0 0 0 1 1h2v-5H4ZM20 14h1a1 1 0 0 1 1 1v3a1 1 0 0 1-1 1h-2v-5h1Z',
  lock: 'M7 10V7a5 5 0 0 1 10 0v3M6 10h12v9H6z',
};

const AUDIO_PREFS_KEY = 'nexachat.groupCall.audio.v1';
const AUDIO_RESUME_TIMEOUT_MS = 1200;

function clampAudio(value, min, max) {
  return Math.min(max, Math.max(min, Number.isFinite(value) ? value : min));
}

function sanitizeAudioPrefs(raw) {
  const input = raw && typeof raw === 'object' ? raw : {};
  const number = (value, fallback, min, max) => {
    const parsed = Number(value);
    return Number.isFinite(parsed) ? Math.round(clampAudio(parsed, min, max) * 100) / 100 : fallback;
  };
  return {
    micGain: number(input.micGain, 1, 0.5, 1.5),
    outputVolume: number(input.outputVolume, 1, 0, 1),
    noiseSuppression: typeof input.noiseSuppression === 'boolean' ? input.noiseSuppression : true,
    echoCancellation: typeof input.echoCancellation === 'boolean' ? input.echoCancellation : true,
    autoGainControl: typeof input.autoGainControl === 'boolean' ? input.autoGainControl : true,
  };
}

function loadAudioPrefs(win) {
  try {
    const raw = win?.localStorage?.getItem(AUDIO_PREFS_KEY);
    return sanitizeAudioPrefs(raw ? JSON.parse(raw) : null);
  } catch {
    return sanitizeAudioPrefs(null);
  }
}

function saveAudioPrefs(win, prefs) {
  try {
    win?.localStorage?.setItem(AUDIO_PREFS_KEY, JSON.stringify(sanitizeAudioPrefs(prefs)));
  } catch {
    // Android WebView keeps DOM storage disabled; preferences stay per-call.
  }
}

function audioProcessing(prefs) {
  return {
    echoCancellation: prefs.echoCancellation !== false,
    noiseSuppression: prefs.noiseSuppression !== false,
    autoGainControl: prefs.autoGainControl !== false,
  };
}

function audioConstraints(prefs, deviceId) {
  const audio = audioProcessing(prefs);
  if (deviceId) audio.deviceId = { exact: deviceId };
  return audio;
}

function audioDeviceEntries(devices, kind, template) {
  const entries = [];
  const seen = new Set();
  for (const device of Array.isArray(devices) ? devices : []) {
    if (!device || device.kind !== kind) continue;
    const id = typeof device.deviceId === 'string' ? device.deviceId : '';
    if (!id || id === 'default' || id === 'communications' || seen.has(id)) continue;
    seen.add(id);
    const label = typeof device.label === 'string' && device.label.trim()
      ? device.label.trim() : template.replace('{n}', String(entries.length + 1));
    entries.push({ id, label });
  }
  return entries;
}

function resumeAudioContext(win, ctx, timeoutMs = AUDIO_RESUME_TIMEOUT_MS) {
  if (!ctx || typeof ctx.resume !== 'function') return Promise.resolve();
  let timer = null;
  const timeout = new Promise(resolve => {
    if (typeof win?.setTimeout !== 'function') {
      resolve();
      return;
    }
    timer = win.setTimeout(resolve, timeoutMs);
  });
  return Promise.race([
    Promise.resolve().then(() => ctx.resume()).catch(() => {}),
    timeout,
  ]).finally(() => {
    if (timer !== null) {
      try { win.clearTimeout(timer); } catch { /* ignore */ }
    }
  });
}

// A lazy Web Audio gain stage keeps the default 100% path on the raw capture
// track; it is created only after a user gesture when boost/attenuation is used.
async function openMicGraph(win, rawTrack, gainValue) {
  const AudioCtx = win?.AudioContext || win?.webkitAudioContext;
  if (typeof AudioCtx !== 'function' || !rawTrack || typeof win?.MediaStream !== 'function') return null;
  let ctx = null, source = null, gain = null, destination = null, output = null;
  const release = () => {
    try { output?.stop?.(); } catch { /* ignore */ }
    try { source?.disconnect?.(); } catch { /* ignore */ }
    try { gain?.disconnect?.(); } catch { /* ignore */ }
    try { destination?.disconnect?.(); } catch { /* ignore */ }
    try {
      const closing = ctx?.close?.();
      if (closing && typeof closing.catch === 'function') closing.catch(() => {});
    } catch { /* ignore */ }
  };
  const blocked = () => ctx.state === 'suspended' || ctx.state === 'interrupted';
  try {
    ctx = new AudioCtx();
    if (typeof ctx.resume === 'function' && blocked()) {
      await resumeAudioContext(win, ctx);
    }
    if (blocked()) {
      release();
      return null;
    }
    source = ctx.createMediaStreamSource(new win.MediaStream([rawTrack]));
    gain = ctx.createGain();
    gain.gain.value = clampAudio(Number(gainValue), 0.5, 1.5);
    destination = ctx.createMediaStreamDestination();
    source.connect(gain);
    gain.connect(destination);
    output = destination.stream?.getAudioTracks?.()[0] || null;
    if (!output) {
      release();
      return null;
    }
    return {
      track: output,
      setGain(value) { gain.gain.value = clampAudio(Number(value), 0.5, 1.5); },
      needsResume: blocked,
      async resume() {
        if (blocked() && typeof ctx.resume === 'function') {
          await resumeAudioContext(win, ctx);
        }
        return !blocked();
      },
      dispose: release,
    };
  } catch {
    release();
    return null;
  }
}

const LEASE_WATCHDOG_MS = 30000;
const POLL_CONNECTING_MS = 1000;
const POLL_RECOVERING_MS = 1000;
const POLL_STABLE_MS = 2000;
const POLL_BACKOFF_BASE_MS = 1000;
const POLL_BACKOFF_MAX_MS = 5000;
const SIGNAL_RETRY_BASE_MS = 250;
const SIGNAL_RETRY_MAX_MS = 5000;
const SIGNAL_MAX_ATTEMPTS = 6;
const SIGNAL_MAX_QUEUE = 64;
const CANDIDATE_BATCH_MS = 400;
const CANDIDATE_LIMIT = 64;
const ICE_DISCONNECT_GRACE_MS = 8000;
const ICE_RESTART_MAX_ATTEMPTS = 3;
const ICE_RESTART_ANSWER_TIMEOUT_MS = 8000;
const ICE_RESTART_BACKOFF_BASE_MS = 2000;
const ICE_RESTART_BACKOFF_MAX_MS = 8000;
const RESUME_POLL_COOLDOWN_MS = 1000;
const JOIN_RETRY_BASE_MS = 400;
const JOIN_RETRY_MAX_MS = 2000;
const JOIN_INITIAL_RETRY_MAX_WAIT_MS = 5000;
const REJOIN_MAX_ATTEMPTS = 8;
const REJOIN_BACKOFF_BASE_MS = 1000;
const REJOIN_BACKOFF_MAX_MS = 5000;
const REJOIN_RESUME_COOLDOWN_MS = 1000;
// Older group-call clients ignore the E2EE hello and never send one back; a
// new peer locks media for at most this long before falling back to DTLS-SRTP.
export const GROUP_CALL_E2EE_HELLO_TIMEOUT_MS = 5000;

function makeRoom(doc, text, video, groupName) {
  function element(tag, name, content = '') {
    const node = doc.createElement(tag);
    node.className = 'gc-' + name;
    node.textContent = content;
    return node;
  }
  const dialog = element('dialog', 'room');
  const headingText = mode => (mode ? text.video : text.audio) + (groupName ? ' · ' + groupName : '');
  const title = element('h2', 'heading', headingText(video));
  const status = element('p', 'status', text.connecting);
  status.setAttribute('role', 'status');
  dialog.setAttribute('aria-label', title.textContent);
  const grid = element('div', 'grid');
  grid.setAttribute('data-count', '1');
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
  const audio = button('audio', text.audioSettings);
  const leave = button('leave', text.end);
  camera.hidden = !video;
  mic.disabled = camera.disabled = audio.disabled = true;
  audio.setAttribute('aria-expanded', 'false');
  audio.setAttribute('aria-controls', 'gc-audio-panel');
  // Kept after controls so existing dialog positions stay stable; text is
  // filled only when voice fallback actually happens so it announces reliably.
  const fallback = element('p', 'fallback', '');
  fallback.setAttribute('role', 'status');
  fallback.setAttribute('aria-live', 'polite');
  fallback.hidden = true;

  // Appended last so existing dialog child indices stay stable; CSS `order`
  // places it under the status line. Hidden until at least one peer exists.
  const e2ee = element('p', 'e2ee', '');
  e2ee.hidden = true;
  e2ee.setAttribute('role', 'status');
  e2ee.setAttribute('aria-live', 'polite');
  const e2eeIcon = doc.createElementNS('http://www.w3.org/2000/svg', 'svg');
  e2eeIcon.setAttribute('viewBox', '0 0 24 24');
  e2eeIcon.setAttribute('aria-hidden', 'true');
  const e2eePath = doc.createElementNS(e2eeIcon.namespaceURI, 'path');
  e2eePath.setAttribute('d', icons.lock);
  e2eeIcon.append(e2eePath);
  const e2eeText = element('span', 'e2ee-text', '');
  e2ee.append(e2eeIcon, e2eeText);

  const audioPanel = element('aside', 'audio');
  audioPanel.id = 'gc-audio-panel';
  audioPanel.hidden = true;
  audioPanel.setAttribute('aria-label', text.audioTitle);
  const audioHead = element('div', 'audio-head');
  const audioTitle = element('h3', 'audio-title', text.audioTitle);
  const audioClose = element('button', 'audio-close', '×');
  audioClose.type = 'button';
  audioClose.id = 'gc-audio-close';
  audioClose.setAttribute('aria-label', text.closeAudio);
  audioHead.append(audioTitle, audioClose);
  function audioField(id, labelText) {
    const wrap = element('div', 'audio-field');
    const label = element('label', 'audio-label', labelText);
    label.setAttribute('for', id);
    wrap.append(label);
    return wrap;
  }
  const micField = audioField('gc-audio-mic', text.microphone);
  const micSelect = element('select', 'audio-select');
  micSelect.id = 'gc-audio-mic';
  micSelect.setAttribute('aria-label', text.microphone);
  const devicesHint = element('p', 'audio-hint', '');
  devicesHint.hidden = true;
  micField.append(micSelect, devicesHint);

  const micLevel = element('div', 'audio-field');
  const micLevelHead = element('div', 'audio-row');
  const micLevelLabel = element('label', 'audio-label', text.micLevel);
  micLevelLabel.setAttribute('for', 'gc-audio-mic-gain');
  const micGainOutput = element('output', 'audio-value', '100%');
  micGainOutput.setAttribute('for', 'gc-audio-mic-gain');
  micLevelHead.append(micLevelLabel, micGainOutput);
  const micGain = element('input', 'audio-range');
  micGain.type = 'range';
  micGain.id = 'gc-audio-mic-gain';
  micGain.min = '50';
  micGain.max = '150';
  micGain.step = '5';
  micGain.value = '100';
  micGain.setAttribute('aria-label', text.micLevel);
  micLevel.append(micLevelHead, micGain);

  const toggles = element('div', 'audio-toggles');
  function audioToggle(id, labelText) {
    const wrap = element('label', 'audio-toggle');
    wrap.setAttribute('for', id);
    const input = element('input', 'audio-check');
    input.type = 'checkbox';
    input.id = id;
    input.checked = true;
    wrap.append(input, element('span', 'audio-toggle-text', labelText));
    toggles.append(wrap);
    return input;
  }
  const noiseToggle = audioToggle('gc-audio-noise', text.noiseSuppression);
  const echoToggle = audioToggle('gc-audio-echo', text.echoCancellation);
  const autoGainToggle = audioToggle('gc-audio-auto-gain', text.autoGainControl);
  const processingHint = element('p', 'audio-hint', '');
  processingHint.hidden = true;
  toggles.append(processingHint);

  const speakerField = audioField('gc-audio-speaker', text.speaker);
  const speakerSelect = element('select', 'audio-select');
  speakerSelect.id = 'gc-audio-speaker';
  speakerSelect.setAttribute('aria-label', text.speaker);
  speakerField.append(speakerSelect);

  const speakerLevel = element('div', 'audio-field');
  const speakerLevelHead = element('div', 'audio-row');
  const speakerLevelLabel = element('label', 'audio-label', text.speakerLevel);
  speakerLevelLabel.setAttribute('for', 'gc-audio-speaker-volume');
  const speakerOutput = element('output', 'audio-value', '100%');
  speakerOutput.setAttribute('for', 'gc-audio-speaker-volume');
  speakerLevelHead.append(speakerLevelLabel, speakerOutput);
  const speakerVolume = element('input', 'audio-range');
  speakerVolume.type = 'range';
  speakerVolume.id = 'gc-audio-speaker-volume';
  speakerVolume.min = '0';
  speakerVolume.max = '100';
  speakerVolume.step = '5';
  speakerVolume.value = '100';
  speakerVolume.setAttribute('aria-label', text.speakerLevel);
  speakerLevel.append(speakerLevelHead, speakerVolume);

  const audioFoot = element('div', 'audio-foot');
  const audioReset = element('button', 'audio-reset', text.resetAudio);
  audioReset.type = 'button';
  audioReset.id = 'gc-audio-reset';
  const audioStatus = element('p', 'audio-status', '');
  audioStatus.setAttribute('role', 'status');
  audioStatus.setAttribute('aria-live', 'polite');
  audioFoot.append(audioReset, audioStatus);
  audioPanel.append(audioHead, micField, micLevel, toggles, speakerField, speakerLevel, audioFoot);

  dialog.append(title, status, grid, controls, fallback, audioPanel, e2ee);
  const previousFocus = doc.activeElement;
  doc.body.append(dialog);
  dialog.showModal();
  title.tabIndex = -1;
  title.focus();

  function tile(name, local = false) {
    const panel = element('div', 'tile');
    if (local) panel.classList.add('gc-local');
    const initials = element('span', 'initials', Array.from(name.trim())[0]?.toUpperCase() || '•');
    initials.setAttribute('aria-hidden', 'true');
    const player = element('video', 'player');
    player.autoplay = true;
    player.playsInline = true;
    player.muted = local;
    player.setAttribute('aria-hidden', 'true');
    player.tabIndex = -1;
    player.controls = false;
    player.disablePictureInPicture = true;
    player.setAttribute('controlslist', 'nodownload nofullscreen noremoteplayback');
    player.classList.toggle('gc-self', local);
    const identity = element('span', 'name', name);
    const notice = element('span', 'notice', local ? '' : text.connecting);
    notice.setAttribute('role', 'status');
    notice.setAttribute('aria-live', 'polite');
    const play = element('button', 'play', text.play);
    play.type = 'button';
    play.hidden = true;
    const sasLabel = element('span', 'e2ee-sas', '');
    sasLabel.hidden = true;
    const resume = () => player.play().then(() => { play.hidden = true; }, () => {
      if (!local && player.srcObject && player.paused) play.hidden = false;
    });
    play.onclick = resume;
    panel.append(initials, player, identity, notice, sasLabel, play);
    grid.append(panel);
    let cameraActive = false;
    function refresh() {
      // A transient receiver-side track mute (network decode stall) must not
      // flash initials while the peer's camera flag is still on; camera off is
      // driven by the camera flag and an ended track always hides the player.
      const showing = cameraActive && player.srcObject?.getVideoTracks()
        .some(track => track.readyState !== 'ended');
      player.classList.toggle('gc-visible', Boolean(showing));
    }
    return {
      player,
      notice,
      e2ee(state = '', sas = '') {
        if (state) panel.dataset.e2ee = state;
        else delete panel.dataset.e2ee;
        if (sas) panel.dataset.e2eeSas = sas;
        else delete panel.dataset.e2eeSas;
        const visible = state === 'active' && Boolean(sas);
        sasLabel.hidden = !visible;
        sasLabel.textContent = visible ? sas : '';
        sasLabel.setAttribute('aria-label', visible ? `${text.e2eeSas} ${sas}` : '');
      },
      showCamera(visible) { cameraActive = visible; refresh(); },
      stream(stream) {
        if (player.srcObject !== stream) player.srcObject = stream;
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
  return {
    dialog, grid, status, mic, camera, audio, leave, tile, fallback, audioPanel, e2ee, e2eeText, previousFocus,
    audioUi: {
      close: audioClose, micSelect, devicesHint, micGain, micGainOutput,
      noiseToggle, echoToggle, autoGainToggle, processingHint, speakerField, speakerSelect,
      speakerVolume, speakerOutput, audioReset, audioStatus,
    },
    syncCount(count) { grid.setAttribute('data-count', String(Math.min(6, Math.max(1, count)))); },
    setAudioPanelOpen(open) {
      audioPanel.hidden = !open;
      audio.setAttribute('aria-expanded', String(open));
      // The sheet sits at the end of the dialog DOM so existing child indices
      // stay stable; skip the destructive Leave button while tabbing into it.
      leave.tabIndex = open ? -1 : 0;
    },
    setAudioOnly() {
      const heading = headingText(false);
      title.textContent = heading;
      dialog.setAttribute('aria-label', heading);
      camera.hidden = true;
      camera.disabled = true;
      fallback.hidden = false;
      fallback.textContent = text.cameraFallback;
    },
  };
}

function readActiveInfo(data) {
  if (!data || typeof data !== 'object' || typeof data.active !== 'boolean') return null;
  const active = data.active === true;
  const participants = active ? Math.max(0, Math.trunc(Number(data.participants) || 0)) : 0;
  return { active: active && participants > 0, participants, video: active && Boolean(data.video) };
}

function retryAfterMs(error) {
  const values = [
    error?.retryAfterSeconds,
    error?.retryAfter,
    error?.payload?.error?.details?.retryAfterSeconds,
    error?.payload?.error?.retryAfterSeconds,
    error?.details?.retryAfterSeconds,
  ];
  for (const value of values) {
    const seconds = Number(value);
    if (Number.isFinite(seconds) && seconds > 0) return Math.min(60000, Math.round(seconds * 1000));
  }
  return 0;
}

function retryDelay(error, attempt, base, max) {
  const backoff = Math.min(max, base * 2 ** Math.max(0, attempt - 1));
  return Math.max(backoff, retryAfterMs(error));
}

const VIDEO_SENDER_MAX_BITRATE = 2_000_000;

// Camera capture defaults to a low resolution/bitrate for mesh calls, which
// looks fine on a phone-sized preview but turns blocky and soft when a desktop
// stage scales it up. Request a normal video-call frame and ask WebRTC to keep
// resolution (dropping frame rate first) when the uplink fluctuates.
function tuneVideoTrack(track) {
  if (!track || track.kind !== 'video') return;
  try { track.contentHint = 'motion'; } catch { /* not supported */ }
}

function tuneVideoSender(sender) {
  if (!sender || typeof sender.getParameters !== 'function'
      || typeof sender.setParameters !== 'function') return;
  const apply = withDegradationPreference => {
    const params = sender.getParameters();
    if (!params || !Array.isArray(params.encodings) || !params.encodings.length) return null;
    for (const encoding of params.encodings) encoding.maxBitrate = VIDEO_SENDER_MAX_BITRATE;
    if (withDegradationPreference) params.degradationPreference = 'maintain-resolution';
    return sender.setParameters(params);
  };
  const fallback = () => {
    try {
      const result = apply(false);
      if (result && typeof result.catch === 'function') result.catch(() => {});
    } catch { /* keep browser defaults */ }
  };
  try {
    const result = apply(true);
    if (result && typeof result.catch === 'function') result.catch(fallback);
  } catch {
    // Some engines reject setParameters before negotiation or without the
    // degradationPreference member; retry with just the bitrate cap.
    fallback();
  }
}

function tunePeerVideoSenders(pc) {
  if (typeof pc?.getSenders !== 'function') return;
  for (const sender of pc.getSenders()) {
    if (sender?.track?.kind === 'video') tuneVideoSender(sender);
  }
}

function normalizeIceServers(raw) {
  if (!Array.isArray(raw)) return [];
  const normalized = [];
  for (const entry of raw) {
    if (!entry || !Array.isArray(entry.urls)) continue;
    const urls = entry.urls.filter(Boolean);
    if (!urls.length) continue;
    const item = { urls };
    if (typeof entry.username === 'string' && entry.username.length > 0) {
      item.username = entry.username;
    }
    if (typeof entry.credential === 'string' && entry.credential.length > 0) {
      item.credential = entry.credential;
    }
    normalized.push(item);
  }
  return normalized;
}

// Each member owns a single connection to each other member. Compare opaque
// session ids, not user names, so both ends select exactly one offerer.
export function startGroupCall({ conversationId, video, client, doc, win, lang, groupName, onClose, onEnded, e2eeHelloTimeoutMs }) {
  const t = resolveCopy(labels, lang, 'groupCall');
  const ui = makeRoom(doc, t, video, groupName);
  const peers = new Map();
  const base = '/chat/conversations/' + encodeURIComponent(conversationId) + '/group-call/';
  const post = (op, body, options) => client.request(base + op, { method: 'POST', body, ...options });
  const self = ui.tile(t.me, true);
  const timers = new Map();
  let local, sessionId, iceServers, ended = false, closed = false, recovering = false;
  let effectiveVideo = Boolean(video);
  let cursor = 0, failures = 0, stablePolls = 0, autoRejoinUsed = false;
  let pollTimer = null, leaseTimer = null, pollSeq = 0;
  let pollTimerFast = true, pollTimerBackoff = false;
  let rejoinRetryTimer = null, rejoinCooldownTimer = null;
  let rejoinAttempts = 0, rejoinInFlight = false, rejoinKick = false;
  let polling = false, pollRequestPending = false, pollKick = false;
  let resumeCooldownTimer = null, resumeListenersAttached = false;
  let audioPrefs = loadAudioPrefs(win);
  let appliedProcessing = audioProcessing(audioPrefs);
  let rawAudioTrack = null, outgoingAudioTrack = null, outgoingSwapTarget = null, micGraph = null, rawAudioEndedHandler = null;
  let audioSwitching = false, audioPanelOpen = false, audioVolumeSupported = true, audioSinkSupported = false;
  let selectedMicId = '', selectedMicInitialized = false, selectedOutputId = '';
  let gainBusy = false, gainDirty = false, audioQueue = Promise.resolve(), processingRequestId = 0;
  let pendingResetAudio = false, deviceListenerBound = false;
  let speakerBusy = false, speakerRequestId = 0, deviceRefreshSeq = 0;
  const helloTimeoutMs = Number.isFinite(e2eeHelloTimeoutMs) && e2eeHelloTimeoutMs > 0
    ? e2eeHelloTimeoutMs : GROUP_CALL_E2EE_HELLO_TIMEOUT_MS;
  const e2eeSource = () => (win?.crypto?.subtle ? win : globalThis);
  const e2eeSupported = isCallE2eeSupported(win);
  let e2eeIdentity = null;

  function runAudioTask(task) {
    const run = audioQueue.then(task, task);
    audioQueue = run.catch(() => {});
    return run;
  }

  function syncGridCount() {
    ui.syncCount(1 + peers.size);
  }

  function schedule(fn, ms) {
    const id = win.setTimeout(() => {
      timers.delete(id);
      if (!ended) fn();
    }, ms);
    timers.set(id, null);
    return id;
  }
  function cancelTimer(id) {
    if (id === null || id === undefined) return;
    if (timers.has(id)) {
      timers.delete(id);
      win.clearTimeout(id);
      return;
    }
    win.clearTimeout(id);
  }
  function cancelAllTimers() {
    for (const [id, cancel] of [...timers]) {
      timers.delete(id);
      win.clearTimeout(id);
      try { cancel?.(); } catch { /* ignore */ }
    }
  }
  function sleep(ms) {
    return new Promise(resolve => {
      const id = win.setTimeout(() => {
        timers.delete(id);
        resolve(true);
      }, ms);
      timers.set(id, () => resolve(false));
    });
  }

  async function ensureE2eeIdentity() {
    e2eeIdentity = null;
    if (!e2eeSupported) return null;
    try {
      const identity = await createCallE2eeIdentity(e2eeSource());
      if (ended || closed) return null;
      e2eeIdentity = identity;
    } catch {
      e2eeIdentity = null;
    }
    return e2eeIdentity;
  }

  // Aggregate honest E2EE state: one transport-only or failed leg must never be
  // hidden behind an "encrypted" badge; pending hides until every leg resolves.
  function e2eeSummary() {
    let total = 0, active = 0, pending = 0, legacy = 0, fallback = 0, failed = 0;
    for (const peer of peers.values()) {
      total += 1;
      const e = peer.e2ee;
      if (!e) { legacy += 1; continue; }
      if (e.state === 'active') active += 1;
      else if (e.state === 'pending') pending += 1;
      else if (e.state === 'fallback') fallback += 1;
      else if (e.state === 'failed') failed += 1;
    }
    if (!total) return { state: 'none', text: '' };
    if (failed) return { state: 'failed', text: t.e2eeFailed };
    if (fallback || legacy) return { state: 'transport', text: t.e2eeTransport };
    if (pending) return { state: 'pending', text: t.e2eePending };
    if (active === total) return { state: 'active', text: t.e2eeActive };
    return { state: 'none', text: '' };
  }

  function updateE2eeUi() {
    const summary = e2eeSummary();
    ui.dialog.dataset.e2ee = summary.state;
    ui.e2ee.dataset.state = summary.state;
    ui.e2ee.hidden = summary.state === 'none';
    if (ui.e2eeText.textContent !== summary.text) ui.e2eeText.textContent = summary.text;
  }

  function trackPeerCipher(peer, cipher) {
    const e = peer.e2ee;
    e.ciphers.push(cipher);
    if (e.state === 'active' && e.keys) cipher.unlock(e.keys);
    else if (e.state === 'fallback') cipher.fallback();
    return cipher;
  }

  function failPeerE2ee(peer) {
    const e = peer?.e2ee;
    if (!e || e.state === 'failed' || e.state === 'fallback') return;
    if (e.timer !== null) {
      cancelTimer(e.timer);
      e.timer = null;
    }
    e.state = 'failed';
    for (const cipher of e.ciphers) {
      try { cipher.lock(); } catch { /* ignore */ }
    }
    peer.tile.e2ee('failed');
    updateE2eeUi();
  }

  function fallbackPeerE2ee(peer) {
    const e = peer?.e2ee;
    if (!e || e.state !== 'pending') return;
    if (e.timer !== null) {
      cancelTimer(e.timer);
      e.timer = null;
    }
    e.state = 'fallback';
    for (const cipher of e.ciphers) {
      try { cipher.fallback(); } catch { /* ignore */ }
    }
    peer.tile.e2ee('fallback');
    updateE2eeUi();
  }

  function sendE2eeHello(peer) {
    const e = peer?.e2ee;
    if (!e || e.state !== 'pending' || e.helloQueued) return;
    e.helloQueued = true;
    // The legacy-fallback timer is armed only once this peer actually sends us
    // a signal (see receive()). Starting it at enqueue time could expire while a
    // slow but E2EE-capable peer is still joining/polling, producing asymmetric
    // legs where one side is active and the other has fallen back to plaintext.
    enqueue(peer, { kind: 'e2ee', payload: { e2ee: e.offer } });
  }

  function armPeerE2eeTimeout(peer) {
    const e = peer?.e2ee;
    if (!e || e.state !== 'pending' || e.remotePub || e.timer !== null) return;
    e.timer = schedule(() => {
      e.timer = null;
      if (!activePeer(peer) || peer.e2ee !== e || e.state !== 'pending' || e.remotePub) return;
      fallbackPeerE2ee(peer);
    }, helloTimeoutMs);
  }

  function bindPeerReceivers(peer) {
    const e = peer.e2ee;
    const { pc } = peer;
    if (!e) return;
    if (typeof pc.getTransceivers !== 'function') throw new Error('Transceivers unavailable');
    for (const transceiver of pc.getTransceivers() || []) {
      const receiver = transceiver?.receiver;
      if (!receiver || e.receiverSet.has(receiver)) continue;
      const kind = receiver.track?.kind || transceiver.sender?.track?.kind || 'audio';
      const cipher = createLockedCallFrameCipher(kind, {
        source: e2eeSource(),
        onError: () => { e.errors += 1; },
      });
      // Receivers must be bound before setRemoteDescription: Chrome rejects
      // createEncodedStreams() once the remote description has been applied.
      attachCallE2eeStream(win, receiver, cipher, 'decrypt');
      e.receiverSet.add(receiver);
      trackPeerCipher(peer, cipher);
    }
  }

  function attachPeerSender(peer, sender, kind) {
    const e = peer?.e2ee;
    if (!e || !sender) return;
    const cipher = createLockedCallFrameCipher(kind, {
      source: e2eeSource(),
      onError: () => { e.errors += 1; },
    });
    attachCallE2eeStream(win, sender, cipher, 'encrypt');
    trackPeerCipher(peer, cipher);
  }

  function setupPeerE2ee(peer) {
    const e = peer?.e2ee;
    if (!e || e.state !== 'pending') return;
    try {
      bindPeerReceivers(peer);
      preferCallE2eeCodecs(peer.pc, win);
    } catch {
      // No safe encoded transform or required codec: keep the call alive on
      // transport security and never send a hello this leg cannot honor.
      fallbackPeerE2ee(peer);
      return;
    }
    sendE2eeHello(peer);
  }

  // Chrome ignores transceivers created by addTransceiver() when an answerer
  // applies a remote offer: it creates a fresh receiver during SRD instead,
  // too late for createEncodedStreams(). A transceiver created by addTrack()
  // IS matched with the remote m-line, and removeTrack() turns it recvonly,
  // so announce the missing video kind with a throwaway 2x2 canvas track.
  function addAnswererRecvonlyTransceiver(pc, kind) {
    if (kind === 'video') {
      let track = null;
      try {
        const canvas = doc.createElement('canvas');
        canvas.width = 2;
        canvas.height = 2;
        if (typeof canvas.captureStream === 'function') {
          track = canvas.captureStream(0).getVideoTracks?.()[0] || null;
          if (track) {
            const stream = typeof win.MediaStream === 'function' ? new win.MediaStream([track]) : undefined;
            const sender = stream ? pc.addTrack(track, stream) : pc.addTrack(track);
            if (sender) {
              pc.removeTrack(sender);
              return;
            }
          }
        }
      } catch {
        // Fall through to the plain recvonly transceiver below.
      } finally {
        try { track?.stop?.(); } catch { /* ignore */ }
      }
    }
    if (typeof pc.addTransceiver !== 'function') throw new Error('Transceiver unavailable');
    pc.addTransceiver(kind, { direction: 'recvonly' });
  }

  // Remote offer m-lines for a kind we did not add (an audio-only answerer
  // receiving video) would create receivers during SRD, too late to encrypt.
  // Add a matched recvonly transceiver and bind its receiver before SRD.
  function prepareRemoteOfferE2ee(peer, description) {
    const e = peer.e2ee;
    if (!e || e.state === 'fallback' || e.state === 'failed') return;
    const { pc } = peer;
    const sdp = typeof description?.sdp === 'string' ? description.sdp : '';
    const have = new Set();
    for (const transceiver of (typeof pc.getTransceivers === 'function' ? pc.getTransceivers() || [] : [])) {
      const kind = transceiver?.receiver?.track?.kind || transceiver?.sender?.track?.kind;
      if (kind) have.add(kind);
    }
    let added = false;
    for (const match of sdp.matchAll(/^m=(audio|video)\b/gm)) {
      const kind = match[1];
      if (have.has(kind)) continue;
      have.add(kind);
      addAnswererRecvonlyTransceiver(pc, kind);
      added = true;
    }
    if (added) bindPeerReceivers(peer);
    try {
      preferCallE2eeCodecs(pc, win);
    } catch (error) {
      // A committed (valid hello received) leg must be encrypted with the
      // web-v1 codecs or fail closed. Before a hello, the peer may be an older
      // client without VP8/Opus: skip the restriction so it can still negotiate
      // and use the transport fallback at the hello deadline.
      if (e.remotePub) throw error;
    }
  }

  function handlePeerE2eeHello(peer, raw) {
    const e = peer?.e2ee;
    if (!e || e.state !== 'pending' || e.remotePub) return;
    const offer = parseCallE2eeOffer(raw);
    if (!offer || !offer.modes.includes('web-v1')) return;
    const identity = e2eeIdentity;
    if (!identity) return;
    // A valid hello commits this leg to E2EE: a later failure locks media
    // instead of ever falling back to plaintext.
    e.remotePub = offer.pub;
    e.remoteHello = offer;
    if (e.timer !== null) {
      cancelTimer(e.timer);
      e.timer = null;
    }
    const session = sessionId;
    const localRole = peer.offerer ? 'a' : 'b';
    const scope = groupCallE2eeScope(conversationId, session, peer.id);
    Promise.resolve().then(() => deriveCallE2eeKeys({
      source: e2eeSource(),
      privateKey: identity.privateKey,
      localPub: identity.pub,
      peerPub: offer.pub,
      localRole,
      mode: 'web-v1',
      scope,
    })).then(keys => {
      if (!activePeer(peer) || peer.e2ee !== e || e.state !== 'pending'
          || e.remotePub !== offer.pub || sessionId !== session) return;
      e.keys = { sendKey: keys.sendKey, receiveKey: keys.receiveKey };
      e.sas = keys.sas;
      e.state = 'active';
      for (const cipher of e.ciphers) {
        try { cipher.unlock(e.keys); } catch { /* a cipher that cannot unlock stays locked */ }
      }
      peer.tile.e2ee('active', keys.sas);
      updateE2eeUi();
    }, () => {
      if (!activePeer(peer) || peer.e2ee !== e || e.state !== 'pending' || sessionId !== session) return;
      failPeerE2ee(peer);
    });
  }

  function removePeer(id) {
    const peer = peers.get(id);
    if (!peer) return;
    peers.delete(id);
    cancelTimer(peer.candidateTimer);
    cancelTimer(peer.cooldownTimer);
    cancelTimer(peer.disconnectTimer);
    cancelTimer(peer.restartTimer);
    cancelTimer(peer.pendingOffer?.timer);
    peer.candidateTimer = peer.cooldownTimer = peer.pendingOffer = null;
    peer.disconnectTimer = peer.restartTimer = null;
    if (peer.e2ee) {
      cancelTimer(peer.e2ee.timer);
      peer.e2ee.timer = null;
      for (const cipher of peer.e2ee.ciphers) {
        try { cipher.lock(); } catch { /* ignore */ }
      }
      peer.e2ee.ciphers.length = 0;
      peer.e2ee = null;
    }
    peer.queue.length = 0;
    peer.current = null;
    peer.pc.close();
    peer.tile.remove();
    syncGridCount();
    updateE2eeUi();
  }
  function notifyEnded() {
    try { onEnded?.(); } catch { /* ignore */ }
  }
  function end({ keepalive = false } = {}) {
    if (ended) return;
    ended = true;
    recovering = false;
    rejoinInFlight = false;
    rejoinKick = false;
    rejoinAttempts = 0;
    cancelAllTimers();
    pollTimer = leaseTimer = resumeCooldownTimer = null;
    rejoinRetryTimer = rejoinCooldownTimer = null;
    pollSeq += 1;
    polling = false;
    pollRequestPending = false;
    pollKick = false;
    detachResumeListeners();
    for (const id of [...peers.keys()]) removePeer(id);
    e2eeIdentity = null;
    disposeAudio();
    self.remove();
    const sid = sessionId;
    if (sid) {
      let done = false;
      let fallback = null;
      const finish = () => {
        if (done) return;
        done = true;
        if (fallback !== null) win.clearTimeout(fallback);
        notifyEnded();
      };
      let leaving;
      try { leaving = Promise.resolve(post('leave', { sessionId: sid }, keepalive ? { keepalive: true } : undefined)); }
      catch { leaving = Promise.resolve(); }
      leaving.then(finish, finish);
      if (!done) fallback = win.setTimeout(finish, 1500);
    } else {
      notifyEnded();
    }
  }
  function close(options) {
    if (closed) return;
    closed = true;
    const fromPageHide = options?.type === 'pagehide';
    end({ keepalive: fromPageHide });
    win.removeEventListener('pagehide', close);
    ui.dialog.close();
    ui.dialog.remove();
    const target = ui.previousFocus;
    if (target && target.isConnected !== false && !target.disabled && typeof target.focus === 'function') {
      try { target.focus(); } catch { /* ignore */ }
    }
    onClose?.();
  }
  function fail(reason) {
    if (ended) return;
    end();
    closeAudioPanel(false);
    ui.dialog.classList.add('gc-failed');
    ui.status.textContent = reason;
    ui.grid.hidden = ui.mic.hidden = ui.camera.hidden = ui.fallback.hidden = ui.audio.hidden = true;
    ui.e2ee.hidden = true;
    ui.dialog.dataset.e2ee = 'none';
    ui.audioPanel.hidden = true;
    ui.leave.lastElementChild.textContent = t.close;
    ui.leave.focus();
  }
  ui.leave.onclick = close;
  ui.dialog.oncancel = event => {
    if (audioPanelOpen) {
      event?.preventDefault?.();
      closeAudioPanel();
      return;
    }
    close();
  };
  ui.dialog.onclose = close;
  win.addEventListener('pagehide', close);

  // Returning to the foreground or regaining connectivity should not wait for
  // a poll timer that the OS/WebView may have throttled.
  const canListenWin = typeof win.addEventListener === 'function'
    && typeof win.removeEventListener === 'function';
  const canListenDoc = typeof doc?.addEventListener === 'function'
    && typeof doc?.removeEventListener === 'function';
  function onOnline() {
    requestResumePoll();
  }
  function onWindowFocus() {
    if (audioPanelOpen && !ended && !closed) void refreshAudioDevices();
  }
  function onVisibility() {
    if (doc.visibilityState !== 'visible') return;
    if (micGraph) void recoverMicGraphIfNeeded();
    if (audioPanelOpen && !ended && !closed) void refreshAudioDevices();
    requestResumePoll();
  }
  function attachResumeListeners() {
    if (resumeListenersAttached) return;
    resumeListenersAttached = true;
    if (canListenWin) {
      win.addEventListener('online', onOnline);
      win.addEventListener('focus', onWindowFocus);
    }
    if (canListenDoc) doc.addEventListener('visibilitychange', onVisibility);
  }
  function detachResumeListeners() {
    if (!resumeListenersAttached) return;
    resumeListenersAttached = false;
    if (canListenWin) {
      try { win.removeEventListener('online', onOnline); } catch { /* ignore */ }
      try { win.removeEventListener('focus', onWindowFocus); } catch { /* ignore */ }
    }
    if (canListenDoc) {
      try { doc.removeEventListener('visibilitychange', onVisibility); } catch { /* ignore */ }
    }
  }
  attachResumeListeners();

  function requestResumePoll() {
    if (ended || closed) return;
    if (recovering) {
      requestResumeRecovery();
      return;
    }
    if (!sessionId) return;
    if (resumeCooldownTimer !== null) return;
    if (!polling && pollTimer === null) return;
    resumeCooldownTimer = schedule(() => {
      resumeCooldownTimer = null;
    }, RESUME_POLL_COOLDOWN_MS);
    if (polling) {
      if (!pollRequestPending) {
        // Mid-signal handling: finish this poll, then retry immediately only
        // if it fails; overlapping polls would race cursor/signal ordering.
        pollKick = true;
        return;
      }
      // A poll request is stuck waiting on the network: abandon it by moving
      // the poll generation forward and start a fresh poll now.
      pollSeq += 1;
      polling = false;
      pollRequestPending = false;
    }
    if (pollTimer !== null) {
      cancelTimer(pollTimer);
      pollTimer = null;
    }
    failures = 0;
    void poll();
  }

  function localFlags() {
    const camera = local.getVideoTracks()[0];
    return { muted: !local.getAudioTracks()[0]?.enabled, camera: !!camera?.enabled && camera.readyState !== 'ended' };
  }

  // The server grants a 25-second lease on join and each poll. The watchdog
  // waits past that lease plus a poll cadence before treating it as lost.
  function renewLease() {
    if (leaseTimer !== null) cancelTimer(leaseTimer);
    leaseTimer = schedule(onLeaseTimeout, LEASE_WATCHDOG_MS);
  }
  function onLeaseTimeout() {
    leaseTimer = null;
    if (ended) return;
    if (recovering) {
      // A long outage can outlast the lease while recovery is still retrying.
      // Keep the watchdog alive and retry now if recovery is idling between
      // attempts; never fail just because the watchdog fired mid-recovery.
      renewLease();
      if (!rejoinInFlight) {
        if (rejoinRetryTimer !== null) {
          cancelTimer(rejoinRetryTimer);
          rejoinRetryTimer = null;
        }
        void runRejoinAttempt();
      }
      return;
    }
    void recoverLease();
  }

  function updatePeer(peer) {
    const state = peer.pc.connectionState;
    if (state === 'connected') peer.tile.notice.textContent = peer.muted ? t.muted : '';
    else if (state === 'failed' || peer.iceTimedOut) peer.tile.notice.textContent = t.failed;
    else peer.tile.notice.textContent = state === 'disconnected' ? t.reconnect : t.connecting;
  }

  function activePeer(peer) {
    return !ended && !recovering && peers.get(peer.id) === peer;
  }
  // Description errors on an already connected peer are usually stale or
  // duplicate signaling; keep its live status instead of flashing a failure.
  function reportPeerFailure(peer) {
    if (!activePeer(peer)) return;
    if (peer.pc.connectionState === 'connected') updatePeer(peer);
    else peer.tile.notice.textContent = t.failed;
  }
  function clearPendingOffer(peer, pending = peer.pendingOffer) {
    if (!pending) return;
    if (pending.timer !== null && pending.timer !== undefined) {
      cancelTimer(pending.timer);
      pending.timer = null;
    }
    if (peer.pendingOffer === pending) peer.pendingOffer = null;
  }
  function hasRecoveringPeer() {
    return Array.from(peers.values()).some(p => {
      const state = p.pc.connectionState;
      return state === 'new' || state === 'connecting'
        || state === 'disconnected' || state === 'failed';
    });
  }
  // Shorten a healthy 2s stable poll wait as soon as a peer drops, so the
  // answer to a fresh ICE restart is not stuck behind the slow cadence.
  function ensureFastPoll() {
    if (ended || recovering || polling || pollTimer === null) return;
    if (pollTimerBackoff || pollTimerFast || !hasRecoveringPeer()) return;
    cancelTimer(pollTimer);
    pollTimerFast = true;
    pollTimer = schedule(() => {
      pollTimer = null;
      void poll();
    }, POLL_RECOVERING_MS);
  }
  function enqueue(peer, item) {
    if (!activePeer(peer)) return false;
    if (item.kind === 'flags') {
      const index = peer.queue.findIndex(entry => entry.kind === 'flags');
      if (index >= 0) peer.queue[index] = item;
      else if (peer.queue.length < SIGNAL_MAX_QUEUE) peer.queue.push(item);
      else return false;
    } else {
      if (peer.queue.length >= SIGNAL_MAX_QUEUE) {
        if (item.kind === 'candidates') return false;
        let drop = peer.queue.findIndex(entry => entry.kind === 'candidates');
        if (drop < 0) drop = peer.queue.findIndex(entry => entry.kind === 'flags');
        if (drop < 0) return false;
        const [dropped] = peer.queue.splice(drop, 1);
        if (dropped.kind === 'flags') peer.lastFlags = '';
      }
      peer.queue.push(item);
    }
    void drain(peer);
    return true;
  }
  // Until a leg falls back, repeat the same E2EE offer on every outgoing signal.
  // The first signal is still the dedicated hello, but if that POST is lost or
  // throttled the next flags/description/candidate batch re-delivers the offer,
  // so a transient signaling failure cannot strand the peers in asymmetric
  // active/fallback states.
  function wirePayload(peer, payload) {
    const e = peer?.e2ee;
    if (!e || !e.offer || e.state === 'fallback' || !payload || payload.e2ee !== undefined) {
      return payload;
    }
    return { ...payload, e2ee: e.offer };
  }

  async function drain(peer) {
    if (peer.sending || !activePeer(peer)) return;
    peer.sending = true;
    try {
      while (activePeer(peer) && !peer.cooldownTimer && peer.queue.length) {
        const item = peer.queue.shift();
        peer.current = item;
        try {
          await post('signal', { sessionId, to: peer.id, payload: JSON.stringify(wirePayload(peer, item.payload)) });
          if (!activePeer(peer)) return;
          peer.current = null;
          peer.attempt = 0;
        } catch (error) {
          peer.current = null;
          if (!activePeer(peer)) return;
          const status = error?.status;
          if (status === 401 || status === 403) {
            fail(t.access);
            return;
          }
          if (status === 404) {
            // The recipient left; the next roster removes the tile.
            peer.attempt = 0;
            continue;
          }
          const transient = status === 429 || status === 408 || (status >= 500 && status <= 599) || !status;
          if (!transient) {
            // A permanently rejected payload must not tear down the room.
            peer.attempt = 0;
            continue;
          }
          peer.attempt += 1;
          if (peer.attempt > SIGNAL_MAX_ATTEMPTS) {
            peer.attempt = 0;
            // Forget the failed flags state so drain()'s finally can retry with
            // the latest media state once signaling is usable again.
            if (item.kind === 'flags') peer.lastFlags = '';
            if (item.kind === 'description') reportPeerFailure(peer);
            continue;
          }
          peer.queue.unshift(item);
          const delay = retryDelay(error, peer.attempt, SIGNAL_RETRY_BASE_MS, SIGNAL_RETRY_MAX_MS);
          peer.cooldownTimer = schedule(() => {
            peer.cooldownTimer = null;
            void drain(peer);
          }, delay);
          return;
        }
      }
    } finally {
      peer.sending = false;
      // A flags update that found the queue full was not recorded as sent;
      // deliver the latest media state once the backlog drains.
      if (activePeer(peer) && !peer.cooldownTimer && peer.queue.length < SIGNAL_MAX_QUEUE) {
        const flags = localFlags();
        if (peer.lastFlags !== flags.muted + ':' + flags.camera) sendFlags(peer);
      }
    }
  }
  function sendDescription(peer, description, meta = {}) {
    const payload = { description, batch: true };
    // Old clients ignore these fields; newer peers echo offerSeq as answerTo so
    // an answer to a superseded offer can never be applied to a newer one.
    if (Number.isInteger(meta.offerSeq)) payload.offerSeq = meta.offerSeq;
    if (Number.isInteger(meta.answerTo)) payload.answerTo = meta.answerTo;
    enqueue(peer, { kind: 'description', payload });
  }
  function sendFlags(peer, force = false) {
    if (ended) return;
    const flags = localFlags();
    const key = flags.muted + ':' + flags.camera;
    if (!force && peer.lastFlags === key) return;
    const previous = peer.lastFlags;
    peer.lastFlags = key;
    if (!enqueue(peer, { kind: 'flags', payload: { muted: flags.muted, camera: flags.camera, batch: true } })) {
      peer.lastFlags = previous;
    }
  }
  function queueCandidate(peer, candidate) {
    if (!activePeer(peer) || peer.outCandidates.length >= CANDIDATE_LIMIT) return;
    peer.outCandidates.push(candidate);
    // A fast gather flushes as soon as the browser reports completion so the
    // final candidate joins the same batch; slow gathers flush at the bounded
    // window instead of delaying the first candidates further.
    if (peer.pc.iceGatheringState === 'complete') {
      flushCandidates(peer);
      return;
    }
    if (peer.candidateTimer === null) {
      peer.candidateTimer = schedule(() => {
        peer.candidateTimer = null;
        flushCandidates(peer);
      }, CANDIDATE_BATCH_MS);
    }
  }
  function flushCandidates(peer) {
    if (peer.candidateTimer !== null) {
      cancelTimer(peer.candidateTimer);
      peer.candidateTimer = null;
    }
    const list = peer.outCandidates.splice(0);
    if (!list.length || !activePeer(peer)) return;
    // Always send one batched payload, even before the peer's first signal:
    // receivers accept {candidates:[...]} unconditionally, and individual
    // candidates otherwise cost one signal POST and DB write each.
    enqueue(peer, { kind: 'candidates', payload: { candidates: list, batch: true } });
  }

  function createPeer(member) {
    const id = member.sessionId;
    const pc = new win.RTCPeerConnection({ iceServers, bundlePolicy: 'max-bundle' });
    const tile = ui.tile(member.displayName || t.guest);
    applyOutputToPlayer(tile.player);
    const stream = new win.MediaStream();
    tile.showCamera(Boolean(member.video));
    const offerer = sessionId < id;
    const peer = {
      id, pc, tile, stream, pending: [], muted: false, offerer,
      queue: [], sending: false, attempt: 0, cooldownTimer: null, current: null,
      candidateTimer: null, outCandidates: [], lastFlags: '',
      disconnectTimer: null, restartTimer: null, restartAttempts: 0,
      pendingOffer: null, offerSeq: 0, lastRemoteOfferSeq: 0,
      iceTimedOut: false, offering: false, closed: false,
      e2ee: null,
    };
    if (e2eeIdentity && e2eeSupported) {
      try {
        peer.e2ee = {
          state: 'pending',
          offer: buildCallE2eeOffer(e2eeIdentity, { modes: ['web-v1'], required: false }),
          remotePub: '', remoteHello: null, timer: null, helloQueued: false,
          keys: null, sas: '', ciphers: [], receiverSet: new Set(),
          decryptFailures: 0, errors: 0, droppedTracks: 0,
        };
      } catch {
        peer.e2ee = null;
      }
    }
    peers.set(id, peer);
    tile.e2ee(peer.e2ee ? 'pending' : 'off');
    syncGridCount();
    const active = () => activePeer(peer);
    function registerPendingOffer(seq, restart, attempt) {
      if (peer.pendingOffer) clearPendingOffer(peer);
      const pending = { seq, restart, attempt, timer: null };
      peer.pendingOffer = pending;
      if (!restart) return;
      // A restart answer should arrive within a few fast polls. Wait a bounded
      // time before declaring the attempt lost and moving to the next offer.
      pending.timer = schedule(() => {
        pending.timer = null;
        if (peer.pendingOffer !== pending || !active()) return;
        peer.pendingOffer = null;
        reportPeerFailure(peer);
        const state = pc.connectionState;
        if (state === 'failed' || (state === 'disconnected' && peer.iceTimedOut)) {
          // The timeout itself was the wait, so retry now if budget remains.
          if (peer.restartAttempts < ICE_RESTART_MAX_ATTEMPTS) attemptIceRecovery();
          return;
        }
        // Stay rate-limited while connected/stable so remote requests cannot storm.
        scheduleRestartRetry(pending.attempt);
      }, ICE_RESTART_ANSWER_TIMEOUT_MS);
    }
    async function offer(iceRestart, attempt = 0) {
      if (peer.closed || peer.offering) return false;
      if (pc.signalingState === 'closed' || pc.connectionState === 'closed') return false;
      peer.offering = true;
      try {
        const description = await pc.createOffer({ iceRestart });
        if (!active()) return false;
        await pc.setLocalDescription(description);
        if (!active()) return false;
        tunePeerVideoSenders(pc);
        const seq = ++peer.offerSeq;
        registerPendingOffer(seq, Boolean(iceRestart), attempt);
        sendDescription(peer, pc.localDescription, { offerSeq: seq });
        return true;
      } finally {
        peer.offering = false;
      }
    }
    function clearDisconnectTimer() {
      if (peer.disconnectTimer !== null) {
        cancelTimer(peer.disconnectTimer);
        peer.disconnectTimer = null;
      }
    }
    function clearRestartTimer() {
      if (peer.restartTimer !== null) {
        cancelTimer(peer.restartTimer);
        peer.restartTimer = null;
      }
    }
    function restartBackoff(attempt) {
      return Math.min(ICE_RESTART_BACKOFF_MAX_MS,
        ICE_RESTART_BACKOFF_BASE_MS * 2 ** Math.max(0, attempt - 1));
    }
    function scheduleRestartRetry(attempt) {
      clearRestartTimer();
      if (!active() || peer.closed) return;
      if (pc.connectionState === 'closed') return;
      // Keep the cooldown even while connected: an answerer may request again
      // after a forced restart without our own state having left connected.
      peer.restartTimer = schedule(() => {
        peer.restartTimer = null;
        if (!active()) return;
        const current = pc.connectionState;
        if (current === 'failed' || (current === 'disconnected' && peer.iceTimedOut)) {
          attemptIceRecovery();
        }
      }, restartBackoff(attempt));
    }
    // Only the offerer creates offers (including ICE restarts), so both peers
    // can never restart at once. Answerers ask through a {restart:true} signal.
    // While an offer is unanswered no new offer is sent; answer/timeout decides.
    function sendRestartOffer({ fromRequest = false } = {}) {
      if (!active() || !offerer || peer.closed) return;
      if (peer.pendingOffer || peer.restartTimer !== null || peer.offering) return;
      if (!fromRequest && peer.restartAttempts >= ICE_RESTART_MAX_ATTEMPTS) return;
      if (pc.connectionState === 'closed' || pc.signalingState === 'closed') return;
      peer.restartAttempts += 1;
      const attempt = peer.restartAttempts;
      clearRestartTimer();
      clearDisconnectTimer();
      void offer(true, attempt).then(sent => {
        if (!active()) return;
        // A sent offer is driven by its answer or answer timeout.
        if (sent || peer.pendingOffer) return;
        reportPeerFailure(peer);
        scheduleRestartRetry(attempt);
      }, () => {
        if (!active()) return;
        reportPeerFailure(peer);
        scheduleRestartRetry(attempt);
      });
    }
    function sendRestartRequest() {
      if (!active() || offerer || peer.closed) return;
      if (peer.restartTimer !== null) return;
      if (peer.restartAttempts >= ICE_RESTART_MAX_ATTEMPTS) return;
      peer.restartAttempts += 1;
      const attempt = peer.restartAttempts;
      enqueue(peer, { kind: 'restart', payload: { restart: true } });
      scheduleRestartRetry(attempt);
    }
    function attemptIceRecovery() {
      if (!active()) return;
      const state = pc.connectionState;
      const failed = state === 'failed' || (state === 'disconnected' && peer.iceTimedOut);
      if (!failed) return;
      if (offerer) sendRestartOffer();
      else sendRestartRequest();
    }
    // An answerer can detect a dead path before our own connection state does.
    // Accept its rate-limited restart request even while we still report
    // connected, and even after the local recovery attempt cap was reached.
    function restartFromRequest() {
      if (!active() || !offerer) return;
      sendRestartOffer({ fromRequest: true });
    }
    peer.restartFromRequest = restartFromRequest;
    peer.scheduleRestartRetry = scheduleRestartRetry;
    pc.onicecandidate = event => {
      if (!event.candidate) {
        // Some engines report the end of gathering through the null candidate
        // before/without a separate state-change notification.
        if (pc.iceGatheringState === 'complete') flushCandidates(peer);
        return;
      }
      queueCandidate(peer, event.candidate);
    };
    pc.onicegatheringstatechange = () => {
      if (pc.iceGatheringState === 'complete') flushCandidates(peer);
    };
    pc.ontrack = event => {
      if (!active()) return;
      const e = peer.e2ee;
      if (e && e.state !== 'fallback' && event.receiver && !e.receiverSet.has(event.receiver)) {
        const inactive = event.transceiver?.currentDirection === 'inactive';
        if (!inactive) {
          // A receiving transceiver appeared without a decrypt transform while
          // this leg is E2EE-locked: fail closed, never hand plaintext to a tile.
          e.droppedTracks += 1;
          return;
        }
      }
      stream.addTrack(event.track);
      tile.stream(stream);
    };
    pc.onconnectionstatechange = () => {
      if (!active()) return;
      const state = pc.connectionState;
      if (state === 'connected') {
        clearDisconnectTimer();
        clearRestartTimer();
        peer.iceTimedOut = false;
        peer.restartAttempts = 0;
        updatePeer(peer);
        return;
      }
      if (state === 'disconnected') {
        ensureFastPoll();
        if (peer.iceTimedOut) {
          updatePeer(peer);
          return;
        }
        updatePeer(peer);
        if (peer.disconnectTimer === null) {
          peer.disconnectTimer = schedule(() => {
            peer.disconnectTimer = null;
            if (!active() || pc.connectionState !== 'disconnected') return;
            peer.iceTimedOut = true;
            updatePeer(peer);
            attemptIceRecovery();
          }, ICE_DISCONNECT_GRACE_MS);
        }
        return;
      }
      clearDisconnectTimer();
      peer.iceTimedOut = false;
      if (state === 'closed') {
        peer.closed = true;
        clearRestartTimer();
        if (peer.pendingOffer) clearPendingOffer(peer);
        updatePeer(peer);
        return;
      }
      updatePeer(peer);
      if (state === 'failed') {
        ensureFastPoll();
        attemptIceRecovery();
      }
    };
    let e2eeSendersReady = Boolean(peer.e2ee);
    for (const track of local.getTracks()) {
      if (track.kind === 'video') tuneVideoTrack(track);
      const sender = pc.addTrack(track, local);
      if (track.kind === 'video') tuneVideoSender(sender);
      if (e2eeSendersReady) {
        try { attachPeerSender(peer, sender, track.kind); }
        catch { e2eeSendersReady = false; }
      }
    }
    // An audio-only initiator still needs a video m-line for a video answer.
    if (!effectiveVideo && member.video && offerer) pc.addTransceiver('video', { direction: 'recvonly' });
    if (peer.e2ee) {
      if (e2eeSendersReady) {
        setupPeerE2ee(peer);
      } else {
        fallbackPeerE2ee(peer);
      }
    }
    updateE2eeUi();
    if (offerer) void offer(false).catch(() => { if (active()) tile.notice.textContent = t.failed; });
    sendFlags(peer, true);
    return peer;
  }

  function roster(members) {
    const list = Array.isArray(members) ? members : [];
    const live = new Set(list.map(m => m.sessionId));
    for (const id of [...peers.keys()]) if (!live.has(id)) removePeer(id);
    for (const member of list) {
      if (member.sessionId !== sessionId && !peers.has(member.sessionId)) createPeer(member);
    }
    syncGridCount();
    const status = peers.size ? (peers.size + 1) + ' ' + t.connected : t.waiting;
    if (ui.status.textContent !== status) ui.status.textContent = status;
  }

  async function receive({ from, payload }) {
    const peer = peers.get(from);
    if (!peer || !activePeer(peer)) return;
    const message = JSON.parse(payload);
    if (!message || typeof message !== 'object') return;
    const { pc } = peer;
    if (message.e2ee !== undefined) handlePeerE2eeHello(peer, message.e2ee);
    // A peer that has spoken without committing a valid hello gets the bounded
    // legacy grace period, measured from its first signal rather than from our
    // own enqueue/roster timing. Silence keeps the leg locked (no plaintext).
    if (peer.e2ee?.state === 'pending' && !peer.e2ee.remotePub) armPeerE2eeTimeout(peer);
    const addCandidate = async candidate => {
      if (!pc.remoteDescription) {
        if (peer.pending.length < CANDIDATE_LIMIT) peer.pending.push(candidate);
        return;
      }
      try {
        await pc.addIceCandidate(candidate);
      } catch {
        // One invalid or stale candidate must not block the rest of a batch.
      }
    };
    if (message.description) {
      if (typeof message.description !== 'object') return;
      const expected = sessionId < from ? 'answer' : 'offer';
      if (message.description.type !== expected) return;
      if (expected === 'answer') {
        const pending = peer.pendingOffer;
        // Only an answer to the offer still awaiting one may be applied. A
        // late answer to a superseded offer must never move signaling state.
        if (!pending || pc.signalingState !== 'have-local-offer') return;
        if (message.answerTo !== undefined && message.answerTo !== null
            && message.answerTo !== pending.seq) return;
        try {
          await pc.setRemoteDescription(message.description);
        } catch {
          reportPeerFailure(peer);
          return;
        }
        if (!activePeer(peer)) return;
        if (peer.pendingOffer === pending) {
          clearPendingOffer(peer, pending);
          if (pending.restart) peer.scheduleRestartRetry?.(pending.attempt);
        }
      } else {
        const offerSeq = Number.isInteger(message.offerSeq) ? message.offerSeq : null;
        if (offerSeq !== null && offerSeq <= peer.lastRemoteOfferSeq) return;
        try {
          prepareRemoteOfferE2ee(peer, message.description);
        } catch {
          // Only a leg already committed by a valid hello fails closed here; a
          // pending leg may be a legacy peer and stays on the fallback path.
          if (peer.e2ee?.remotePub) failPeerE2ee(peer);
        }
        try {
          await pc.setRemoteDescription(message.description);
        } catch {
          reportPeerFailure(peer);
          return;
        }
        if (!activePeer(peer)) return;
        if (offerSeq !== null) peer.lastRemoteOfferSeq = offerSeq;
        try {
          const answer = await pc.createAnswer();
          await pc.setLocalDescription(answer);
          tunePeerVideoSenders(pc);
        } catch {
          reportPeerFailure(peer);
          return;
        }
        if (!activePeer(peer)) return;
        sendDescription(peer, pc.localDescription, { answerTo: offerSeq });
      }
      for (const candidate of peer.pending.splice(0)) {
        if (!activePeer(peer)) return;
        try {
          await pc.addIceCandidate(candidate);
        } catch {
          // Ignore a single rejected queued candidate and keep applying the rest in order.
        }
      }
    } else if (Array.isArray(message.candidates)) {
      for (const candidate of message.candidates) await addCandidate(candidate);
    } else if (message.candidate) {
      await addCandidate(message.candidate);
    } else if (message.restart === true) {
      peer.restartFromRequest?.();
    } else if (typeof message.muted === 'boolean') {
      peer.muted = message.muted;
      peer.tile.showCamera(Boolean(message.camera));
      updatePeer(peer);
    }
  }

  function updateMediaState() {
    // A mute/unmute tap during a sender/local swap must reach the incoming track too.
    if (outgoingSwapTarget && outgoingAudioTrack) outgoingSwapTarget.enabled = outgoingAudioTrack.enabled;
    const flags = localFlags();
    self.showCamera(flags.camera);
    self.notice.textContent = effectiveVideo && local.getVideoTracks()[0]?.readyState === 'ended'
      ? t.lostCamera : flags.muted ? t.muted : '';
    for (const peer of peers.values()) sendFlags(peer);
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
          tuneVideoTrack(fresh);
          local.removeTrack(track);
          local.addTrack(fresh);
          await Promise.all([...peers.values()].map(peer => {
            const sender = peer.pc.getSenders().find(item => item.track === track);
            if (!sender) return undefined;
            tuneVideoSender(sender);
            return sender.replaceTrack(fresh);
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

  function control(button, trackOrGetter, enabled, disabled) {
    const current = typeof trackOrGetter === 'function' ? trackOrGetter : () => trackOrGetter;
    if (!current()) return;
    const sync = () => {
      const track = current();
      if (!track) return;
      button.setAttribute('aria-pressed', String(!track.enabled));
      button.lastElementChild.textContent = track.enabled ? enabled : disabled;
    };
    button.disabled = false;
    sync();
    button.onclick = () => {
      const track = current();
      if (!track) return;
      track.enabled = !track.enabled;
      sync();
      updateMediaState();
    };
  }

  function requireJoinSession(data) {
    if (!data || typeof data !== 'object' || Array.isArray(data)
        || typeof data.sessionId !== 'string' || !data.sessionId) {
      // A 2xx with an empty/non-JSON body arrives as null from the shared
      // client; throwing an unstatused error keeps it on the retry path.
      throw new Error('Invalid group call join response');
    }
    return data;
  }

  async function requestJoin(retry) {
    const attempts = retry ? 3 : 2;
    let attempt = 0;
    for (;;) {
      attempt += 1;
      try {
        return requireJoinSession(await post('join', { video: effectiveVideo }));
      } catch (error) {
        const status = error?.status;
        const transient = status === 429 || status === 408 || (status >= 500 && status <= 599) || !status;
        if (ended || closed || !transient || attempt >= attempts) throw error;
        const wait = retryDelay(error, attempt, JOIN_RETRY_BASE_MS, JOIN_RETRY_MAX_MS);
        // Do not make the first join wait behind the dialog for a long server
        // Retry-After; report the error and let the user try again instead.
        if (!retry && wait > JOIN_INITIAL_RETRY_MAX_WAIT_MS) throw error;
        const ok = await sleep(wait);
        if (!ok || ended || closed) throw error;
      }
    }
  }

  // A 404 from poll or a stalled poll past the lease means the server lease is
  // gone. Confirm the room still exists, then join again with the same local
  // capture; if the room ended, close cleanly with the ended message. The
  // Android bridge uses the same path (operation "active" is a body-less GET
  // and join replaces the stale room session).
  //
  // A real outage can outlast the lease: recovery keeps running across bounded
  // transient retries (REJOIN_MAX_ATTEMPTS) instead of failing on the first
  // offline join, while permanent outcomes (401/403, 409, 404, inactive room)
  // stay terminal immediately.
  async function recoverLease() {
    if (ended || closed || recovering) return;
    if (autoRejoinUsed) {
      fail(t.ended);
      return;
    }
    clearRejoinTimers();
    recovering = true;
    autoRejoinUsed = true;
    stablePolls = 0;
    rejoinAttempts = 0;
    rejoinInFlight = false;
    rejoinKick = false;
    pollSeq += 1;
    polling = false;
    pollRequestPending = false;
    pollKick = false;
    if (pollTimer !== null) {
      cancelTimer(pollTimer);
      pollTimer = null;
    }
    if (leaseTimer !== null) {
      cancelTimer(leaseTimer);
      leaseTimer = null;
    }
    renewLease();
    ui.status.textContent = t.reconnect;
    await runRejoinAttempt();
  }

  function clearRejoinTimers() {
    if (rejoinRetryTimer !== null) {
      cancelTimer(rejoinRetryTimer);
      rejoinRetryTimer = null;
    }
    if (rejoinCooldownTimer !== null) {
      cancelTimer(rejoinCooldownTimer);
      rejoinCooldownTimer = null;
    }
  }

  function finishRejoinFailure(reason) {
    if (ended || closed) return;
    recovering = false;
    rejoinInFlight = false;
    rejoinKick = false;
    clearRejoinTimers();
    fail(reason);
  }

  // Online/visible resume while recovering wakes the next recovery attempt
  // immediately instead of waiting out backoff, at most once per cooldown and
  // never overlapping an in-flight active/join request.
  function requestResumeRecovery() {
    if (ended || closed || !recovering) return;
    if (rejoinCooldownTimer !== null) return;
    rejoinCooldownTimer = schedule(() => {
      rejoinCooldownTimer = null;
    }, REJOIN_RESUME_COOLDOWN_MS);
    if (rejoinInFlight) {
      // The in-flight request cannot be cancelled; skip the next backoff as
      // soon as it settles instead of waiting out the retry timer.
      rejoinKick = true;
      return;
    }
    if (rejoinRetryTimer !== null) {
      cancelTimer(rejoinRetryTimer);
      rejoinRetryTimer = null;
    }
    void runRejoinAttempt();
  }

  async function runRejoinAttempt() {
    if (ended || closed || !recovering || rejoinInFlight) return;
    rejoinInFlight = true;
    const attempt = rejoinAttempts;
    rejoinAttempts += 1;
    let data = null;
    try {
      // The Android channel only allows a bodyless active probe while JOINED;
      // a failed recovery join leaves it FAILED, so only the first attempt may
      // probe there. Web re-checks on every attempt so a room that ends while
      // retrying still stops promptly.
      const bridge = Boolean(client?.groupCallBridge);
      if (typeof client?.request === 'function' && (attempt === 0 || !bridge)) {
        let active = null;
        try {
          active = await client.request(base + 'active', { method: 'GET' });
        } catch (error) {
          if (ended || closed || !recovering) return;
          const status = error?.status;
          if (status === 401 || status === 403) {
            finishRejoinFailure(t.access);
            return;
          }
        }
        if (ended || closed || !recovering) return;
        const stateInfo = readActiveInfo(active);
        if (stateInfo && (!stateInfo.active || stateInfo.participants <= 0)) {
          finishRejoinFailure(t.ended);
          return;
        }
      }
      data = requireJoinSession(await requestJoin(true));
    } catch (error) {
      rejoinInFlight = false;
      if (ended || closed || !recovering) return;
      const status = error?.status;
      if (status === 409) return finishRejoinFailure(t.busy);
      if (status === 401 || status === 403) return finishRejoinFailure(t.access);
      if (status === 404) return finishRejoinFailure(t.ended);
      const transient = status === 408 || status === 429
        || (status >= 500 && status <= 599) || !status;
      if (!transient) return finishRejoinFailure(t.error);
      if (rejoinAttempts >= REJOIN_MAX_ATTEMPTS) return finishRejoinFailure(t.error);
      if (rejoinKick) {
        rejoinKick = false;
        void runRejoinAttempt();
        return;
      }
      const delay = retryDelay(error, rejoinAttempts, REJOIN_BACKOFF_BASE_MS, REJOIN_BACKOFF_MAX_MS);
      rejoinRetryTimer = schedule(() => {
        rejoinRetryTimer = null;
        void runRejoinAttempt();
      }, delay);
      return;
    }
    if (ended || closed) {
      if (data?.sessionId) await Promise.resolve(post('leave', { sessionId: data.sessionId })).catch(() => {});
      return;
    }
    if (!recovering) return;
    recovering = false;
    rejoinInFlight = false;
    rejoinKick = false;
    rejoinAttempts = 0;
    clearRejoinTimers();
    for (const id of [...peers.keys()]) removePeer(id);
    sessionId = data.sessionId;
    iceServers = normalizeIceServers(data.iceServers);
    cursor = 0;
    failures = 0;
    stablePolls = 0;
    // A recovered seat gets a new sessionId, so the old pairwise transcripts
    // and identity must not be reused: derive fresh keys per peer.
    e2eeIdentity = null;
    await ensureE2eeIdentity();
    if (ended || closed) return;
    renewLease();
    roster(data.peers || []);
    void poll();
  }

  async function poll() {
    if (ended || recovering || polling) return;
    polling = true;
    pollRequestPending = true;
    pollTimer = null;
    const mine = pollSeq;
    const currentSession = sessionId;
    let outcome = 'exit';
    try {
      const data = await post('poll', { sessionId: currentSession, after: cursor });
      if (ended || recovering || mine !== pollSeq) return;
      pollRequestPending = false;
      renewLease();
      failures = 0;
      stablePolls += 1;
      if (autoRejoinUsed && stablePolls >= 3) autoRejoinUsed = false;
      if (micGraph?.needsResume?.()) void recoverMicGraphIfNeeded();
      roster(data.peers);
      for (const signal of data.signals || []) {
        if (ended || recovering || mine !== pollSeq) return;
        if (signal.seq <= cursor) continue;
        try { await receive(signal); } catch {
          // A malformed signal from one participant must not stall the room.
          if (mine === pollSeq) {
            const p = peers.get(signal.from);
            if (p) reportPeerFailure(p);
          }
        }
        if (ended || recovering || mine !== pollSeq) return;
        cursor = signal.seq;
      }
      if (ended || recovering || mine !== pollSeq) return;
      const recoveringPeer = hasRecoveringPeer();
      pollTimerFast = recoveringPeer;
      pollTimerBackoff = false;
      pollTimer = schedule(() => {
        pollTimer = null;
        void poll();
      }, recoveringPeer ? POLL_RECOVERING_MS : POLL_STABLE_MS);
      outcome = 'ok';
    } catch (error) {
      if (ended || recovering || mine !== pollSeq) return;
      pollRequestPending = false;
      const status = error?.status;
      if (status === 401 || status === 403) return fail(t.access);
      if (status === 404) {
        void recoverLease();
        return;
      }
      failures += 1;
      ui.status.textContent = t.reconnect;
      const delay = retryDelay(error, failures, POLL_BACKOFF_BASE_MS, POLL_BACKOFF_MAX_MS);
      pollTimerFast = false;
      pollTimerBackoff = true;
      pollTimer = schedule(() => {
        pollTimer = null;
        void poll();
      }, delay);
      outcome = 'retry';
    } finally {
      if (mine === pollSeq) {
        polling = false;
        pollRequestPending = false;
        if (pollKick) {
          pollKick = false;
          if (outcome === 'retry' && !ended && !recovering) {
            // Resume arrived while this poll was failing: retry right away
            // with a fresh backoff budget instead of waiting out the timer.
            if (pollTimer !== null) {
              cancelTimer(pollTimer);
              pollTimer = null;
            }
            failures = 0;
            void poll();
          }
        }
      }
    }
  }

  function setAudioStatus(message, error = false) {
    const node = ui.audioUi.audioStatus;
    node.textContent = message || '';
    node.classList.toggle('is-error', Boolean(message) && Boolean(error));
  }

  function audioSupportedConstraints() {
    const md = win.navigator?.mediaDevices;
    try {
      return typeof md?.getSupportedConstraints === 'function' ? md.getSupportedConstraints() : null;
    } catch {
      return null;
    }
  }

  function refreshProcessingSupport() {
    const supported = audioSupportedConstraints();
    const canApply = Boolean(rawAudioTrack && typeof rawAudioTrack.applyConstraints === 'function');
    const a = ui.audioUi;
    let unavailable = false;
    for (const [key, input] of [
      ['noiseSuppression', a.noiseToggle],
      ['echoCancellation', a.echoToggle],
      ['autoGainControl', a.autoGainToggle],
    ]) {
      const unsupported = !canApply || Boolean(supported && supported[key] === false);
      input.disabled = unsupported;
      if (unsupported) {
        input.checked = false;
        unavailable = true;
      }
    }
    a.processingHint.textContent = t.processingUnsupported;
    a.processingHint.hidden = !unavailable;
  }

  function processingFromSettings(track, fallback) {
    const result = { ...fallback };
    try {
      const settings = typeof track?.getSettings === 'function' ? track.getSettings() : null;
      if (settings) {
        for (const key of Object.keys(result)) {
          if (typeof settings[key] === 'boolean') result[key] = settings[key];
        }
      }
    } catch { /* ignore */ }
    return result;
  }

  function absorbAppliedProcessing(track = rawAudioTrack) {
    const next = processingFromSettings(track, audioProcessing(audioPrefs));
    appliedProcessing = next;
    let changed = false;
    for (const key of Object.keys(next)) {
      if (audioPrefs[key] !== next[key]) {
        audioPrefs[key] = next[key];
        changed = true;
      }
    }
    if (changed) saveAudioPrefs(win, audioPrefs);
  }

  function syncAudioPrefsToUi() {
    const a = ui.audioUi;
    const gain = Math.round(audioPrefs.micGain * 100);
    const volume = Math.round(audioPrefs.outputVolume * 100);
    a.micGain.value = String(gain);
    a.micGainOutput.textContent = gain + '%';
    a.speakerVolume.value = String(volume);
    a.speakerVolume.disabled = !audioVolumeSupported;
    a.speakerOutput.textContent = audioVolumeSupported ? volume + '%' : '—';
    if (!a.noiseToggle.disabled) a.noiseToggle.checked = audioPrefs.noiseSuppression;
    if (!a.echoToggle.disabled) a.echoToggle.checked = audioPrefs.echoCancellation;
    if (!a.autoGainToggle.disabled) a.autoGainToggle.checked = audioPrefs.autoGainControl;
  }

  function probeVolumeSupport() {
    const player = self.player;
    if (!player) return;
    const previous = Number.isFinite(Number(player.volume)) ? Number(player.volume) : 1;
    try {
      player.volume = 0.5;
      audioVolumeSupported = Math.abs(Number(player.volume) - 0.5) < 0.01;
      player.volume = previous;
    } catch {
      audioVolumeSupported = false;
    }
  }

  function applyOutputVolumeToPlayers() {
    if (!audioVolumeSupported) return;
    for (const peer of peers.values()) {
      const player = peer.tile.player;
      if (!player) continue;
      try { player.volume = audioPrefs.outputVolume; } catch { /* ignore */ }
    }
  }

  function applyOutputToPlayer(player) {
    if (!player) return;
    if (audioVolumeSupported) {
      try { player.volume = audioPrefs.outputVolume; } catch { /* ignore */ }
    }
    if (audioSinkSupported && selectedOutputId && typeof player.setSinkId === 'function') {
      void Promise.resolve(player.setSinkId(selectedOutputId)).catch(() => {});
    }
  }

  async function applySinkToAllPlayers(sinkId) {
    if (!audioSinkSupported) return false;
    const players = [...peers.values()].map(peer => peer.tile.player)
      .filter(player => player && typeof player.setSinkId === 'function');
    if (!players.length) return true;
    const results = await Promise.allSettled(players.map(player => Promise.resolve(player.setSinkId(sinkId || ''))));
    return results.every(result => result.status === 'fulfilled');
  }

  async function syncProcessingConstraints(requestId = processingRequestId) {
    if (ended || closed) return;
    const desired = audioProcessing(audioPrefs);
    const keys = ['noiseSuppression', 'echoCancellation', 'autoGainControl'];
    const raw = rawAudioTrack;
    let applyOk = false;
    if (raw && typeof raw.applyConstraints === 'function') {
      try {
        await raw.applyConstraints(desired);
        applyOk = true;
      } catch {
        applyOk = false;
      }
      if (ended || closed) return;
    }
    let actual = null;
    try {
      actual = raw && typeof raw.getSettings === 'function' ? raw.getSettings() : null;
    } catch { /* ignore */ }
    const next = { ...desired };
    if (actual) {
      for (const key of keys) {
        if (typeof actual[key] === 'boolean') next[key] = actual[key];
      }
    }
    const mismatch = !applyOk || keys.some(key => next[key] !== desired[key]);
    // A newer toggle or Reset arrived while applyConstraints was pending: let
    // the newer queued request reconcile from the latest user intent instead of
    // recapturing (or reverting) with this stale snapshot.
    if (requestId !== processingRequestId) return;
    if (mismatch && audioSwitching) {
      // A microphone switch is queued or in flight. Let it capture with the
      // latest processing prefs; its finally block re-runs this sync with the
      // old capture if the switch fails instead of reverting the toggle here.
      return;
    }
    if (mismatch && !audioSwitching) {
      // Chromium/WebView can resolve applyConstraints while keeping the old
      // AEC/NS/AGC state. A fresh microphone capture with the requested
      // constraints is the only reliable way to change them, so retry there
      // before reverting the toggle.
      audioSwitching = true;
      ui.audioUi.micSelect.disabled = true;
      let result = { ok: false, graphFailed: false, actual: null, matchedDesired: false };
      try {
        result = await replaceMicrophoneCapture({
          deviceId: selectedMicId,
          desired,
          releaseCurrent: true,
          fallbackDesired: audioProcessing(appliedProcessing),
        });
      } finally {
        audioSwitching = false;
        if (!ended && !closed) {
          ui.audioUi.micSelect.disabled = false;
          refreshProcessingSupport();
          syncAudioPrefsToUi();
          void refreshAudioDevices();
          nudgeGain();
        }
        runPendingResetIfAny();
      }
      if (ended || closed) return;
      if (result.ok) {
        appliedProcessing = result.actual;
        saveAudioPrefs(win, audioPrefs);
        syncAudioPrefsToUi();
        if (requestId !== processingRequestId) return; // a newer toggle is queued and will reconcile
        const stillMismatch = result.graphFailed || !result.matchedDesired
          || keys.some(key => result.actual[key] !== desired[key]);
        setAudioStatus(result.graphFailed ? t.gainUnsupported : stillMismatch ? t.audioApplyFailed : '', stillMismatch);
        return;
      }
      if (ended || closed) return;
      if (requestId !== processingRequestId) return;
      audioPrefs = { ...audioPrefs, ...appliedProcessing };
      saveAudioPrefs(win, audioPrefs);
      syncAudioPrefsToUi();
      setAudioStatus(t.audioApplyFailed, true);
      return;
    }
    if (requestId !== processingRequestId) return;
    if (mismatch) {
      audioPrefs = { ...audioPrefs, ...appliedProcessing };
      saveAudioPrefs(win, audioPrefs);
      syncAudioPrefsToUi();
      setAudioStatus(t.audioApplyFailed, true);
      return;
    }
    appliedProcessing = next;
    let changed = false;
    for (const key of keys) {
      if (audioPrefs[key] !== next[key]) {
        audioPrefs[key] = next[key];
        changed = true;
      }
    }
    if (changed) saveAudioPrefs(win, audioPrefs);
    syncAudioPrefsToUi();
    setAudioStatus('');
  }

  function queueProcessingToggle(key, input) {
    if (ended || closed) return;
    audioPrefs[key] = Boolean(input.checked);
    saveAudioPrefs(win, audioPrefs);
    const requestId = ++processingRequestId;
    setAudioStatus('');
    void runAudioTask(() => syncProcessingConstraints(requestId)).catch(() => {});
  }

  function fillDeviceSelect(select, items, selected, defaultLabel, template) {
    for (const child of [...(select.children || [])]) child.remove?.();
    const add = (value, label) => {
      const option = doc.createElement('option');
      option.value = value;
      option.textContent = label;
      select.append(option);
    };
    add('', defaultLabel);
    items.forEach((item, index) => add(item.id, item.label || template.replace('{n}', String(index + 1))));
    select.value = items.some(item => item.id === selected) ? selected : '';
  }

  async function refreshAudioDevices() {
    if (ended || closed) return;
    const refreshSeq = ++deviceRefreshSeq;
    const a = ui.audioUi;
    audioSinkSupported = !client?.groupCallBridge && typeof self.player?.setSinkId === 'function';
    const md = win.navigator?.mediaDevices;
    if (typeof md?.enumerateDevices !== 'function') {
      fillDeviceSelect(a.micSelect, [], '', t.defaultDevice, t.micOption);
      a.micSelect.disabled = true;
      a.devicesHint.textContent = t.devicesUnsupported;
      a.devicesHint.hidden = false;
      a.speakerField.hidden = true;
      return;
    }
    let list = [];
    try { list = await md.enumerateDevices(); } catch { list = []; }
    if (ended || closed || refreshSeq !== deviceRefreshSeq) return;
    const inputs = audioDeviceEntries(list, 'audioinput', t.micOption);
    const outputs = audioDeviceEntries(list, 'audiooutput', t.speakerOption);
    if (!selectedMicInitialized) {
      selectedMicInitialized = true;
      let active = '';
      try {
        active = typeof rawAudioTrack?.getSettings === 'function'
          ? rawAudioTrack.getSettings()?.deviceId || '' : '';
      } catch { /* ignore */ }
      if (active && inputs.some(item => item.id === active)) selectedMicId = active;
    }
    if (selectedMicId && !inputs.some(item => item.id === selectedMicId)) selectedMicId = '';
    fillDeviceSelect(a.micSelect, inputs, selectedMicId, t.defaultDevice, t.micOption);
    a.micSelect.disabled = audioSwitching || inputs.length === 0;
    a.devicesHint.textContent = '';
    a.devicesHint.hidden = true;
    const showSpeaker = audioSinkSupported && outputs.length > 0;
    a.speakerField.hidden = !showSpeaker;
    if (showSpeaker && !speakerBusy) {
      if (selectedOutputId && !outputs.some(item => item.id === selectedOutputId)) {
        selectedOutputId = '';
        speakerRequestId += 1;
        void applySinkToAllPlayers('');
      }
      fillDeviceSelect(a.speakerSelect, outputs, selectedOutputId, t.defaultDevice, t.speakerOption);
      a.speakerSelect.disabled = false;
    } else if (showSpeaker) {
      a.speakerSelect.disabled = true;
    }
  }

  function onDeviceChange() {
    if (!ended && !closed) void refreshAudioDevices();
  }

  function bindDeviceListener() {
    const md = win.navigator?.mediaDevices;
    if (deviceListenerBound || typeof md?.addEventListener !== 'function') return;
    md.addEventListener('devicechange', onDeviceChange);
    deviceListenerBound = true;
  }

  function unbindDeviceListener() {
    if (!deviceListenerBound) return;
    deviceListenerBound = false;
    try { win.navigator?.mediaDevices?.removeEventListener?.('devicechange', onDeviceChange); } catch { /* ignore */ }
  }

  function openAudioPanel() {
    if (ended || closed || audioPanelOpen || ui.audio.disabled) return;
    audioPanelOpen = true;
    ui.setAudioPanelOpen(true);
    setAudioStatus('');
    refreshProcessingSupport();
    void refreshAudioDevices();
    if (micGraph) void recoverMicGraphIfNeeded();
    ui.audioUi.close.focus?.();
  }

  function closeAudioPanel(restoreFocus = true) {
    if (!audioPanelOpen) return;
    audioPanelOpen = false;
    ui.setAudioPanelOpen(false);
    if (restoreFocus && !ended && !closed) ui.audio.focus?.();
  }

  function toggleAudioPanel() {
    if (audioPanelOpen) closeAudioPanel();
    else openAudioPanel();
  }

  function attachRawAudio(track) {
    rawAudioTrack = track || null;
    if (!track) {
      rawAudioEndedHandler = null;
      return;
    }
    const handler = () => {
      if (ended || closed || rawAudioTrack !== track) return;
      fail(t.media);
    };
    rawAudioEndedHandler = handler;
    track.addEventListener?.('ended', handler, { once: true });
    if (track.readyState === 'ended') handler();
  }

  function detachRawAudio(track) {
    if (!track || !rawAudioEndedHandler) return;
    const handler = rawAudioEndedHandler;
    rawAudioEndedHandler = null;
    try { track.removeEventListener?.('ended', handler); } catch { /* ignore */ }
  }

  function disposeAudio() {
    unbindDeviceListener();
    closeAudioPanel(false);
    const oldRaw = rawAudioTrack;
    rawAudioTrack = null;
    if (oldRaw) detachRawAudio(oldRaw);
    const graph = micGraph;
    micGraph = null;
    outgoingSwapTarget = null;
    if (graph) { try { graph.dispose(); } catch { /* ignore */ } }
    outgoingAudioTrack = null;
    if (oldRaw) { try { oldRaw.stop(); } catch { /* ignore */ } }
    for (const track of local?.getTracks() || []) {
      try { track.stop(); } catch { /* ignore */ }
    }
  }

  async function swapOutgoingTrack(oldTrack, nextTrack) {
    if (!local || !nextTrack) return;
    if (oldTrack === nextTrack) {
      nextTrack.enabled = oldTrack?.enabled !== false;
      for (const track of [...(local.getAudioTracks?.() || [])]) {
        if (track !== nextTrack) local.removeTrack(track);
      }
      if (!(local.getAudioTracks?.() || []).includes(nextTrack)) local.addTrack(nextTrack);
      return;
    }
    const replaceSenders = async () => {
      const jobs = [];
      for (const peer of [...peers.values()]) {
        const senders = typeof peer.pc.getSenders === 'function' ? peer.pc.getSenders() : [];
        const sender = senders.find(item => item.track === oldTrack);
        if (!sender || typeof sender.replaceTrack !== 'function') continue;
        jobs.push(Promise.resolve(sender.replaceTrack(nextTrack)).catch(() => {
          if (!ended && peers.get(peer.id) === peer) removePeer(peer.id);
        }));
      }
      await Promise.all(jobs);
    };
    const previousTarget = outgoingSwapTarget;
    outgoingSwapTarget = nextTrack;
    nextTrack.enabled = oldTrack?.enabled !== false;
    try {
      // Keep the old track in `local` while senders are replaced so peers
      // created mid-swap and all media-state reads see one consistent state;
      // mute taps update both tracks through updateMediaState().
      await replaceSenders();
      if (ended || closed) return;
      nextTrack.enabled = oldTrack?.enabled !== false;
      for (const track of [...(local.getAudioTracks?.() || [])]) {
        if (track !== nextTrack) local.removeTrack(track);
      }
      if (!(local.getAudioTracks?.() || []).includes(nextTrack)) local.addTrack(nextTrack);
      // Any peer created during the first await still holds oldTrack.
      await replaceSenders();
    } finally {
      if (outgoingSwapTarget === nextTrack) outgoingSwapTarget = previousTarget;
    }
  }

  async function teardownMicGraphToRaw() {
    const graph = micGraph;
    if (!graph || !rawAudioTrack) return;
    // Clear the active graph synchronously so a slider change during the swap
    // await falls into the gainBusy/gainDirty path instead of updating a graph
    // that is about to be disposed and leaving raw audio at the wrong gain.
    micGraph = null;
    const oldOutgoing = outgoingAudioTrack;
    const raw = rawAudioTrack;
    await swapOutgoingTrack(oldOutgoing, raw);
    if (ended || closed) {
      try { graph.dispose(); } catch { /* ignore */ }
      return;
    }
    outgoingAudioTrack = raw;
    try { graph.dispose(); } catch { /* ignore */ }
    self.stream(local);
  }

  async function reconcileMicGainOnce() {
    if (ended || closed || audioSwitching || !rawAudioTrack) return;
    const target = clampAudio(audioPrefs.micGain, 0.5, 1.5);
    if (target === 1) {
      await teardownMicGraphToRaw();
      return;
    }
    if (micGraph) {
      micGraph.setGain(target);
      return;
    }
    const graph = await openMicGraph(win, rawAudioTrack, audioPrefs.micGain);
    if (!graph) {
      if (!ended && !closed) {
        audioPrefs.micGain = 1;
        saveAudioPrefs(win, audioPrefs);
        syncAudioPrefsToUi();
        setAudioStatus(t.gainUnsupported, true);
      }
      return;
    }
    if (ended || closed) {
      graph.dispose();
      return;
    }
    if (audioPrefs.micGain === 1) {
      graph.dispose();
      return;
    }
    graph.setGain(audioPrefs.micGain);
    const oldOutgoing = outgoingAudioTrack;
    graph.track.enabled = oldOutgoing?.enabled !== false;
    await swapOutgoingTrack(oldOutgoing, graph.track);
    if (ended || closed) {
      graph.dispose();
      return;
    }
    micGraph = graph;
    outgoingAudioTrack = graph.track;
    self.stream(local);
  }

  async function applyMicGain(rawPercent) {
    if (ended || closed) return;
    const value = clampAudio(Number(rawPercent) / 100, 0.5, 1.5);
    audioPrefs.micGain = value;
    saveAudioPrefs(win, audioPrefs);
    syncAudioPrefsToUi();
    setAudioStatus('');
    if (!rawAudioTrack || audioSwitching) return;
    if (micGraph && value !== 1) {
      micGraph.setGain(value);
      if (micGraph.needsResume()) void recoverMicGraphIfNeeded();
      return;
    }
    if (gainBusy) {
      gainDirty = true;
      return;
    }
    gainBusy = true;
    try {
      await runAudioTask(reconcileMicGainOnce);
      while (gainDirty && !ended && !closed && !audioSwitching) {
        gainDirty = false;
        await runAudioTask(reconcileMicGainOnce);
      }
    } finally {
      gainBusy = false;
    }
  }

  function nudgeGain() {
    if (ended || closed || audioSwitching || !rawAudioTrack) return;
    if (micGraph) {
      if (audioPrefs.micGain === 1) {
        void applyMicGain(100);
      } else {
        micGraph.setGain(audioPrefs.micGain);
        gainDirty = false;
      }
      return;
    }
    if (audioPrefs.micGain !== 1) void applyMicGain(Math.round(audioPrefs.micGain * 100));
  }

  function runPendingResetIfAny() {
    if (!pendingResetAudio) return;
    pendingResetAudio = false;
    if (!ended && !closed && !audioSwitching) resetAudio();
  }

  function processingDiffersFromApplied() {
    const desired = audioProcessing(audioPrefs);
    return Object.keys(desired).some(key => desired[key] !== appliedProcessing[key]);
  }

  // A backgrounded/suspended AudioContext delivers silence through the
  // destination track; if it cannot resume on return, swap back to the raw
  // microphone so a boosted call never stays silently muted.
  async function recoverMicGraphIfNeeded() {
    const graph = micGraph;
    if (!graph) return;
    const ok = await graph.resume();
    if (ok || ended || closed || micGraph !== graph) return;
    audioPrefs.micGain = 1;
    saveAudioPrefs(win, audioPrefs);
    syncAudioPrefsToUi();
    if (gainBusy || audioSwitching) {
      gainDirty = true;
      return;
    }
    gainBusy = true;
    try {
      await runAudioTask(reconcileMicGainOnce);
    } finally {
      gainBusy = false;
    }
    if (ended || closed) return;
    setAudioStatus(t.gainUnsupported, true);
    // A slider raise during the recovery teardown must be applied to the raw
    // (or newly switched) capture instead of leaving UI/prefs out of sync.
    if (audioPrefs.micGain !== 1 && !audioSwitching) {
      gainDirty = false;
      void applyMicGain(Math.round(audioPrefs.micGain * 100));
    } else if (audioPrefs.micGain === 1) {
      gainDirty = false;
    }
  }

  async function replaceMicrophoneCapture({
    deviceId = '', desired = audioProcessing(audioPrefs), releaseCurrent = false, fallbackDesired = null,
  } = {}) {
    const md = win.navigator?.mediaDevices;
    if (typeof md?.getUserMedia !== 'function' || !rawAudioTrack) {
      return { ok: false, graphFailed: false, actual: null, matchedDesired: false };
    }
    const keys = ['noiseSuppression', 'echoCancellation', 'autoGainControl'];
    const startingPrefs = audioProcessing(audioPrefs);
    if (releaseCurrent) {
      // Chromium/WebView only honor new AEC/NS/AGC constraints on a fresh
      // capture after the previous microphone stream has been released.
      detachRawAudio(rawAudioTrack);
      try { rawAudioTrack.stop(); } catch { /* ignore */ }
    }
    const attempts = [desired];
    if (releaseCurrent && fallbackDesired && keys.some(key => fallbackDesired[key] !== desired[key])) {
      attempts.push(fallbackDesired);
    }
    for (let index = 0; index < attempts.length; index += 1) {
      const wanted = attempts[index];
      let newStream = null, newRaw = null, newGraph = null, committed = false, graphFailed = false;
      try {
        newStream = await md.getUserMedia({
          audio: { ...wanted, ...(deviceId ? { deviceId: { exact: deviceId } } : {}) },
          video: false,
        });
        if (ended || closed) return { ok: false, graphFailed: false, actual: null, matchedDesired: false };
        newRaw = newStream.getAudioTracks()[0];
        if (!newRaw) throw new Error('microphone unavailable');
        if (audioPrefs.micGain !== 1) {
          newGraph = await openMicGraph(win, newRaw, audioPrefs.micGain);
          if (ended || closed) return { ok: false, graphFailed: false, actual: null, matchedDesired: false };
          if (newGraph && audioPrefs.micGain === 1) {
            newGraph.dispose();
            newGraph = null;
          }
          if (newGraph) {
            newGraph.setGain(audioPrefs.micGain);
          } else if (audioPrefs.micGain !== 1) {
            graphFailed = true;
            audioPrefs.micGain = 1;
            saveAudioPrefs(win, audioPrefs);
            syncAudioPrefsToUi();
          }
        }
        const nextOutgoing = newGraph ? newGraph.track : newRaw;
        const oldRaw = rawAudioTrack;
        const oldOutgoing = outgoingAudioTrack;
        const oldGraph = micGraph;
        nextOutgoing.enabled = oldOutgoing?.enabled !== false;
        // The replacement capture is ready; ignore a late ended event from the
        // old device while its sender is being replaced.
        detachRawAudio(oldRaw);
        await swapOutgoingTrack(oldOutgoing, nextOutgoing);
        if (ended || closed) return { ok: false, graphFailed: false, actual: null, matchedDesired: false };
        if (newGraph && audioPrefs.micGain !== 1) newGraph.setGain(audioPrefs.micGain);
        committed = true;
        rawAudioTrack = newRaw;
        outgoingAudioTrack = nextOutgoing;
        micGraph = newGraph;
        newGraph = null;
        attachRawAudio(newRaw);
        const actual = processingFromSettings(newRaw, wanted);
        appliedProcessing = { ...actual };
        for (const key of keys) {
          // Preserve a newer user toggle that arrived while this capture was in flight.
          if (audioPrefs[key] === startingPrefs[key]) audioPrefs[key] = actual[key];
        }
        saveAudioPrefs(win, audioPrefs);
        if (oldGraph) { try { oldGraph.dispose(); } catch { /* ignore */ } }
        if (oldRaw && oldRaw !== newRaw && oldRaw !== nextOutgoing) {
          try { oldRaw.stop(); } catch { /* ignore */ }
        }
        if (oldOutgoing && oldOutgoing !== oldRaw && oldOutgoing !== nextOutgoing) {
          try { oldOutgoing.stop(); } catch { /* ignore */ }
        }
        newRaw = null;
        newStream = null;
        self.stream(local);
        return { ok: true, graphFailed, actual: { ...actual }, matchedDesired: index === 0 };
      } catch {
        // A failed capture falls through to the previous processing profile
        // when releaseCurrent dropped the prior microphone stream.
      } finally {
        if (!committed) {
          try { newGraph?.dispose(); } catch { /* ignore */ }
          if (newRaw) { try { newRaw.stop(); } catch { /* ignore */ } }
          if (newStream) {
            for (const track of newStream.getTracks?.() || []) {
              try { track.stop(); } catch { /* ignore */ }
            }
          }
        }
        if (!committed && !ended && !closed && rawAudioTrack
            && !rawAudioEndedHandler && rawAudioTrack.readyState !== 'ended') {
          attachRawAudio(rawAudioTrack);
        }
      }
    }
    if (releaseCurrent && !ended && !closed) fail(t.media);
    return { ok: false, graphFailed: false, actual: null, matchedDesired: false };
  }

  async function performMicSwitchInQueue(target) {
    if (ended || closed || !rawAudioTrack) return;
    const result = await replaceMicrophoneCapture({ deviceId: target });
    if (ended || closed) return;
    if (result.ok) {
      selectedMicId = target;
      selectedMicInitialized = true;
      syncAudioPrefsToUi();
      if (result.graphFailed) setAudioStatus(t.gainUnsupported, true);
    } else {
      ui.audioUi.micSelect.value = selectedMicId;
      setAudioStatus(t.audioSwitchFailed, true);
    }
  }

  async function switchMicrophone(deviceId) {
    if (ended || closed || audioSwitching || !rawAudioTrack) return;
    const md = win.navigator?.mediaDevices;
    if (typeof md?.getUserMedia !== 'function') return;
    const target = typeof deviceId === 'string' ? deviceId : '';
    audioSwitching = true;
    setAudioStatus('');
    ui.audioUi.micSelect.disabled = true;
    try {
      await runAudioTask(async () => {
        if (ended || closed || !rawAudioTrack) return;
        await performMicSwitchInQueue(target);
      });
    } finally {
      audioSwitching = false;
      if (!ended && !closed) {
        ui.audioUi.micSelect.disabled = false;
        refreshProcessingSupport();
        syncAudioPrefsToUi();
        void refreshAudioDevices();
        nudgeGain();
        if (!pendingResetAudio && processingDiffersFromApplied()) {
          const requestId = processingRequestId;
          void runAudioTask(() => syncProcessingConstraints(requestId)).catch(() => {});
        }
      }
      runPendingResetIfAny();
    }
  }

  async function changeSpeaker(deviceId) {
    const a = ui.audioUi;
    if (ended || closed || !audioSinkSupported || speakerBusy) {
      if (!ended && !closed && !speakerBusy) a.speakerSelect.value = selectedOutputId;
      return;
    }
    const target = typeof deviceId === 'string' ? deviceId : '';
    const previous = selectedOutputId;
    if (target === previous) return;
    const requestId = ++speakerRequestId;
    speakerBusy = true;
    selectedOutputId = target; // peers created during the await also route to target
    a.speakerSelect.disabled = true;
    setAudioStatus('');
    const players = () => [...peers.values()].map(peer => peer.tile.player)
      .filter(player => player && typeof player.setSinkId === 'function');
    try {
      const results = await Promise.allSettled(players().map(player => Promise.resolve(player.setSinkId(target))));
      if (ended || closed || requestId !== speakerRequestId) return;
      if (results.every(result => result.status === 'fulfilled')) return;
      selectedOutputId = previous;
      await Promise.allSettled(players().map(player => Promise.resolve(player.setSinkId(previous))));
      if (ended || closed || requestId !== speakerRequestId) return;
      a.speakerSelect.value = previous;
      setAudioStatus(t.audioSwitchFailed, true);
    } finally {
      if (speakerRequestId === requestId) {
        speakerBusy = false;
        if (!ended && !closed) {
          a.speakerSelect.disabled = false;
          a.speakerSelect.value = selectedOutputId;
          void refreshAudioDevices();
        }
      }
    }
  }

  function resetAudio() {
    if (ended || closed) return;
    if (audioSwitching) {
      pendingResetAudio = true;
      return;
    }
    setAudioStatus('');
    audioPrefs = sanitizeAudioPrefs(null);
    saveAudioPrefs(win, audioPrefs);
    syncAudioPrefsToUi();
    applyOutputVolumeToPlayers();
    if (audioSinkSupported && (selectedOutputId || speakerBusy)) {
      speakerRequestId += 1;
      speakerBusy = false;
      selectedOutputId = '';
      ui.audioUi.speakerSelect.disabled = false;
      ui.audioUi.speakerSelect.value = '';
      void applySinkToAllPlayers('').then(ok => {
        if (!ok && !ended && !closed) setAudioStatus(t.audioApplyFailed, true);
      });
    }
    const requestId = ++processingRequestId;
    ui.audioUi.micSelect.disabled = true;
    const task = runAudioTask(async () => {
      if (ended || closed) return;
      await syncProcessingConstraints(requestId);
      if (ended || closed) return;
      await teardownMicGraphToRaw();
      if (ended || closed) return;
      if (selectedMicId) await performMicSwitchInQueue('');
    });
    const cleanup = () => {
      if (!ended && !closed) {
        ui.audioUi.micSelect.disabled = audioSwitching;
        refreshProcessingSupport();
        syncAudioPrefsToUi();
        void refreshAudioDevices();
        nudgeGain();
      }
      runPendingResetIfAny();
    };
    void task.then(cleanup, cleanup);
  }

  function finishAudioSetup() {
    absorbAppliedProcessing();
    refreshProcessingSupport();
    probeVolumeSupport();
    syncAudioPrefsToUi();
    ui.audio.disabled = false;
    bindDeviceListener();
    void refreshAudioDevices();
    nudgeGain(); // apply a persisted mic boost/attenuation from the previous call
  }

  function wireAudio() {
    const a = ui.audioUi;
    probeVolumeSupport();
    ui.audio.onclick = toggleAudioPanel;
    a.close.onclick = () => closeAudioPanel();
    a.micSelect.onchange = () => { void switchMicrophone(a.micSelect.value); };
    a.micGain.oninput = () => { void applyMicGain(Number(a.micGain.value)); };
    a.speakerSelect.onchange = () => { void changeSpeaker(a.speakerSelect.value); };
    a.speakerVolume.oninput = () => {
      if (ended || closed) return;
      audioPrefs.outputVolume = clampAudio(Number(a.speakerVolume.value) / 100, 0, 1);
      saveAudioPrefs(win, audioPrefs);
      syncAudioPrefsToUi();
      applyOutputVolumeToPlayers();
    };
    a.noiseToggle.onchange = () => queueProcessingToggle('noiseSuppression', a.noiseToggle);
    a.echoToggle.onchange = () => queueProcessingToggle('echoCancellation', a.echoToggle);
    a.autoGainToggle.onchange = () => queueProcessingToggle('autoGainControl', a.autoGainToggle);
    a.audioReset.onclick = resetAudio;
    refreshProcessingSupport();
    syncAudioPrefsToUi();
  }

  const cameraOptions = { facingMode: 'user', width: { ideal: 1280 }, height: { ideal: 720 },
    frameRate: { ideal: 24, max: 30 } };

  async function join() {
    if (!win.navigator?.mediaDevices?.getUserMedia || !win.RTCPeerConnection) return fail(t.unsupported);
    const audioOnly = { audio: audioConstraints(audioPrefs), video: false };
    try {
      local = await win.navigator.mediaDevices.getUserMedia({
        audio: audioConstraints(audioPrefs),
        video: video ? cameraOptions : false,
      });
    } catch (error) {
      if (error?.name === 'NotAllowedError') return fail(t.denied);
      if (!video) return fail(t.media);
      // A requested video join whose camera is missing, busy or otherwise
      // unusable continues with the microphone instead of ending in a dead screen.
      if (ended) return;
      try {
        local = await win.navigator.mediaDevices.getUserMedia(audioOnly);
      } catch {
        return fail(t.media);
      }
      if (ended) {
        for (const track of local.getTracks()) track.stop();
        return;
      }
      effectiveVideo = false;
      ui.setAudioOnly();
    }
    if (ended) {
      for (const track of local.getTracks()) track.stop();
      return;
    }
    rawAudioTrack = local.getAudioTracks()[0] || null;
    outgoingAudioTrack = rawAudioTrack;
    attachRawAudio(rawAudioTrack);
    if (ended) return; // capture was already dead; fail() cleaned up without requesting a seat
    try {
      self.stream(local);
      self.showCamera(effectiveVideo);
      renewLease();
      const data = requireJoinSession(await requestJoin(false));
      sessionId = data.sessionId;
      if (ended) {
        await post('leave', { sessionId }).catch(() => {});
        return;
      }
      renewLease();
      iceServers = normalizeIceServers(data.iceServers);
      await ensureE2eeIdentity();
      if (ended) return;
      roster(data.peers);
      control(ui.mic, () => outgoingAudioTrack, t.mute, t.unmute);
      control(ui.camera, local.getVideoTracks()[0], t.off, t.on);
      watchCamera(local.getVideoTracks()[0]);
      finishAudioSetup();
      void poll();
    } catch (error) {
      if (ended) return;
      if (error?.status === 409) return fail(t.busy);
      fail([401, 403, 404].includes(error?.status) ? t.access : t.error);
    }
  }
  wireAudio();
  void join();
  return close;
}

// On Android, the APK supplies this module and stylesheet from a private
// HTTPS origin. The dedicated port can perform only the call operations
// (join, poll, signal, leave, active).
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
      groupCallBridge: true,
      request(path, options = {}) {
        return new Promise((resolve, reject) => {
          const id = ++nextId;
          pending.set(id, { resolve, reject });
          const message = { id, operation: path.split('/').pop() };
          if (options.body !== undefined) message.body = options.body;
          port.postMessage(JSON.stringify(message));
        });
      },
    };
    port.postMessage('ready');
    startGroupCall({ ...config, client, doc: document, win: window, onClose: () => port.postMessage('close') });
  }, { once: true });
}

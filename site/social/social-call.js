import { resolveCopy } from './i18n/registry.js';
const CALL_RING_TIMEOUT_MS = 45_000;
const CALL_SETUP_TIMEOUT_MS = 25_000;
const STATUS_TOAST_MS = 4_000;
import { showChatToast, hideChatToast } from './chat/ui/toast.js';
import {
  attachCallE2eeStream,
  buildCallE2eeAccept,
  buildCallE2eeOffer,
  canAcceptCallE2ee,
  createCallE2eeIdentity,
  createWebCallFrameCipher,
  deriveCallE2eeKeys,
  isCallE2eeSupported,
  oneToOneCallE2eeScope,
  parseCallE2eeAccept,
  parseCallE2eeOffer,
  preferCallE2eeCodecs,
  WEB_E2EE_MODES,
} from './call-e2ee.js';

const CALL_LABELS = {
  vi: {
    audioCallLabel: 'Gọi thoại',
    videoCallLabel: 'Gọi video',
    calling: 'Đang gọi…',
    ringing: 'Đang đổ chuông…',
    connecting: 'Đang kết nối…',
    incomingAudio: 'Cuộc gọi thoại đến',
    incomingVideo: 'Cuộc gọi video đến',
    acceptVoice: 'Nghe máy',
    acceptVideo: 'Trả lời video',
    acceptAudioOnly: 'Chỉ nghe tiếng',
    decline: 'Từ chối',
    endCall: 'Kết thúc',
    muteMic: 'Tắt micro',
    unmuteMic: 'Bật micro',
    cameraOff: 'Tắt camera',
    cameraOn: 'Bật camera',
    flipCamera: 'Đổi camera',
    minimize: 'Thu nhỏ',
    expand: 'Mở rộng',
    localPreviewAlt: 'Camera của bạn',
    busyStatus: 'Người nhận đang bận.',
    rejectedStatus: 'Cuộc gọi đã bị từ chối.',
    cancelledStatus: 'Cuộc gọi đã hủy.',
    timeoutStatus: 'Không có phản hồi.',
    endedStatus: 'Cuộc gọi đã kết thúc.',
    endedWithDuration: 'Cuộc gọi đã kết thúc · {duration}',
    permissionDenied: 'Hãy cấp quyền micro/camera trong trình duyệt để thực hiện cuộc gọi.',
    mediaUnavailable: 'Không tìm thấy thiết bị micro hoặc camera khả dụng.',
    unsupported: 'Trình duyệt này chưa hỗ trợ gọi thoại/video.',
    notConnected: 'Đang mất kết nối thời gian thực. Vui lòng thử lại sau giây lát.',
    callFailed: 'Không thể thiết lập cuộc gọi.',
    unknownCaller: 'Người gọi không xác định',
    e2eeUnsupported: 'Cuộc trò chuyện này yêu cầu mã hóa đầu cuối nhưng cuộc gọi không thể thiết lập mã hóa đầu cuối.',
    e2eeFailed: 'Không thể thiết lập mã hóa đầu cuối.',
    e2eeBadge: 'Mã hóa đầu cuối · {code}',
    directOnly: 'Hiện chỉ hỗ trợ gọi 1-1 trong cuộc trò chuyện trực tiếp.',
    alreadyInCall: 'Bạn đang trong một cuộc gọi khác.',
    playAudio: 'Phát âm thanh',
    micMutedBadge: 'Đã tắt micro',
    cameraOffBadge: 'Đã tắt camera',
    callInProgress: 'Cuộc gọi đang diễn ra',
  },
  en: {
    audioCallLabel: 'Voice call',
    videoCallLabel: 'Video call',
    calling: 'Calling…',
    ringing: 'Ringing…',
    connecting: 'Connecting…',
    incomingAudio: 'Incoming voice call',
    incomingVideo: 'Incoming video call',
    acceptVoice: 'Answer',
    acceptVideo: 'Video answer',
    acceptAudioOnly: 'Audio only',
    decline: 'Decline',
    endCall: 'End call',
    muteMic: 'Mute microphone',
    unmuteMic: 'Unmute microphone',
    cameraOff: 'Turn off camera',
    cameraOn: 'Turn on camera',
    flipCamera: 'Switch camera',
    minimize: 'Minimize',
    expand: 'Expand',
    localPreviewAlt: 'Your camera preview',
    busyStatus: 'Recipient is busy.',
    rejectedStatus: 'Call declined.',
    cancelledStatus: 'Call cancelled.',
    timeoutStatus: 'No answer.',
    endedStatus: 'Call ended.',
    endedWithDuration: 'Call ended · {duration}',
    permissionDenied: 'Allow microphone/camera permission in your browser to place a call.',
    mediaUnavailable: 'No usable microphone or camera device was found.',
    unsupported: 'Your browser does not support voice/video calling.',
    notConnected: 'Realtime connection is not ready yet. Please try again in a moment.',
    callFailed: 'Could not establish the call.',
    unknownCaller: 'Unknown caller',
    e2eeUnsupported: 'This conversation requires end-to-end encryption, but this call could not establish it.',
    e2eeFailed: 'Could not establish end-to-end encryption.',
    e2eeBadge: 'End-to-end encrypted · {code}',
    directOnly: 'Calling is supported in 1-to-1 direct conversations.',
    alreadyInCall: 'You are already in another call.',
    playAudio: 'Play audio',
    micMutedBadge: 'Mic muted',
    cameraOffBadge: 'Camera off',
    callInProgress: 'Call in progress',
  },
};

function formatCallDuration(seconds) {
  const total = Math.max(0, Math.floor(Number(seconds) || 0));
  const hrs = Math.floor(total / 3600);
  const mins = Math.floor((total % 3600) / 60);
  const secs = total % 60;
  if (hrs > 0) {
    return `${hrs}:${String(mins).padStart(2, '0')}:${String(secs).padStart(2, '0')}`;
  }
  return `${String(mins).padStart(2, '0')}:${String(secs).padStart(2, '0')}`;
}

function generateCallUuid(randomUUIDFn) {
  if (typeof randomUUIDFn === 'function') {
    return randomUUIDFn();
  }
  if (typeof globalThis?.crypto?.randomUUID === 'function') {
    return globalThis.crypto.randomUUID();
  }
  const bytes = new Uint8Array(16);
  if (typeof globalThis?.crypto?.getRandomValues === 'function') {
    globalThis.crypto.getRandomValues(bytes);
  } else {
    for (let i = 0; i < 16; i += 1) {
      bytes[i] = Math.floor(Math.random() * 256);
    }
  }
  bytes[6] = (bytes[6] & 0x0f) | 0x40;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  const hex = Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

function normalizeIceServers(rawConfig) {
  const servers = Array.isArray(rawConfig?.iceServers) ? rawConfig.iceServers : [];
  const normalized = [];
  for (const entry of servers) {
    if (!entry || !Array.isArray(entry.urls) || entry.urls.length === 0) continue;
    const item = { urls: entry.urls.filter(Boolean) };
    if (!item.urls.length) continue;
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

function isEncryptedConversation(conv) {
  return Boolean(conv && (conv.e2eeEnabled === true || conv.encryption));
}

export function initSocialCall({
  doc,
  win,
  client,
  getAccount = () => null,
  getConversation = () => null,
  getPeerDisplay = () => ({ displayName: '', avatarUrl: null }),
  makeAvatar,
  sendSignal = () => false,
  isStompConnected = () => false,
  onCallEnded = () => {},
  onStatusToast = () => {},
  getLang = () => 'vi',
  PeerConnectionImpl = win?.RTCPeerConnection || globalThis.RTCPeerConnection,
  mediaDevices = win?.navigator?.mediaDevices || globalThis?.navigator?.mediaDevices || null,
  AudioContextImpl = win?.AudioContext || win?.webkitAudioContext || globalThis.AudioContext,
  randomUUID,
  setTimer = win?.setTimeout?.bind(win) || globalThis.setTimeout,
  clearTimer = win?.clearTimeout?.bind(win) || globalThis.clearTimeout,
  setIntervalFn = win?.setInterval?.bind(win) || globalThis.setInterval,
  clearIntervalFn = win?.clearInterval?.bind(win) || globalThis.clearInterval,
} = {}) {
  const $ = (id) => (doc ? doc.getElementById(id) : null);

  const els = {
    overlay: $('chat-call-overlay'),
    stage: $('chat-call-stage'),
    peerAvatar: $('chat-call-avatar'),
    peerName: $('chat-call-peer-name'),
    statusLabel: $('chat-call-status'),
    timerLabel: $('chat-call-timer'),
    e2eeBadge: $('chat-call-e2ee'),
    e2eeBadgeText: $('chat-call-e2ee-text'),
    remoteVideo: $('chat-call-remote-video'),
    remoteAudio: $('chat-call-remote-audio'),
    localWrap: $('chat-call-local-wrap'),
    localVideo: $('chat-call-local-video'),
    localFallback: $('chat-call-local-fallback'),
    playAudioBtn: $('chat-call-play-audio'),
    incomingActions: $('chat-call-incoming-actions'),
    activeActions: $('chat-call-active-actions'),
    acceptVideoBtn: $('chat-call-accept-video'),
    acceptAudioBtn: $('chat-call-accept-audio'),
    declineBtn: $('chat-call-decline-btn'),
    muteBtn: $('chat-call-mute-btn'),
    cameraBtn: $('chat-call-camera-btn'),
    flipBtn: $('chat-call-flip-btn'),
    minimizeBtn: $('chat-call-minimize-btn'),
    endBtn: $('chat-call-end-btn'),
    miniBar: $('chat-call-mini-bar'),
    miniAvatar: $('chat-call-mini-avatar'),
    miniName: $('chat-call-mini-name'),
    miniTimer: $('chat-call-mini-timer'),
    miniExpandBtn: $('chat-call-mini-expand'),
    miniMuteBtn: $('chat-call-mini-mute'),
    miniEndBtn: $('chat-call-mini-end'),
    toast: $('chat-call-toast'),
  };

  let call = null;
  let pendingStart = null;
  let ringTimeoutId = null;
  let durationTimerId = null;
  let setupTimeoutId = null;
  let ringToneTimerId = null;
  let audioCtx = null;
  let wasOverlayVisible = false;
  let hadCallUi = false;
  let previousFocus = null;
  let lastRenderedAvatarKey = '';
  const inertBackground = new Map();

  function tr(key, vars = {}) {
    const lang = getLang() === 'en' ? 'en' : 'vi';
    const dict = resolveCopy(CALL_LABELS, lang, 'call');
    const raw = dict[key] || CALL_LABELS.en[key] || key;
    return String(raw).replace(/\{(\w+)\}/g, (_, k) => (vars[k] ?? ''));
  }

  function e2eeSource() {
    return win?.crypto?.subtle ? win : globalThis;
  }

  function e2eeCryptoUsable() {
    return isCallE2eeSupported(win);
  }

  async function deriveOneToOneKeys(targetCall, identity, peerPub, mode, role) {
    return deriveCallE2eeKeys({
      source: e2eeSource(),
      privateKey: identity.privateKey,
      localPub: identity.pub,
      peerPub,
      localRole: role,
      mode,
      scope: oneToOneCallE2eeScope(targetCall.conversationId, targetCall.callId),
    });
  }

  function acceptedE2eeForOffer(offer, rawAccept) {
    const accept = parseCallE2eeAccept(rawAccept);
    if (!accept || !offer || !Array.isArray(offer.modes) || !offer.modes.includes(accept.mode)) return null;
    return accept;
  }

  async function prepareAccepterE2ee(targetCall, offer) {
    if (!offer || !e2eeCryptoUsable()) return null;
    try {
      const identity = await createCallE2eeIdentity(e2eeSource());
      const accept = buildCallE2eeAccept(identity, offer, { supportedModes: WEB_E2EE_MODES });
      if (!accept) return null;
      const keys = await deriveOneToOneKeys(targetCall, identity, offer.pub, accept.mode, 'b');
      return { accept, material: { mode: accept.mode, sas: keys.sas, keys, transcript: keys.transcript } };
    } catch {
      return null;
    }
  }

  async function completeCallerE2ee(targetCall, rawAccept) {
    const offer = targetCall.e2eeOffer;
    const identity = targetCall.e2eeIdentity;
    if (!offer || !identity) return null;
    const accept = acceptedE2eeForOffer(offer, rawAccept);
    if (!accept) return null;
    try {
      const keys = await deriveOneToOneKeys(targetCall, identity, accept.pub, accept.mode, 'a');
      return { mode: accept.mode, sas: keys.sas, keys, transcript: keys.transcript };
    } catch {
      return null;
    }
  }

  function attachSenderE2ee(targetCall, sender, kind) {
    if (!targetCall?.e2ee?.keys || !sender) return;
    const cipher = createWebCallFrameCipher(targetCall.e2ee.keys, kind, { source: e2eeSource() });
    attachCallE2eeStream(win, sender, cipher, 'encrypt');
    targetCall.e2ee.senderCiphers.push(cipher);
  }

  function attachReceiverE2ee(targetCall, receiver, kind) {
    if (!targetCall?.e2ee?.keys || !receiver) return;
    if (!targetCall.e2ee.receiverSet) targetCall.e2ee.receiverSet = new Set();
    if (targetCall.e2ee.receiverSet.has(receiver)) return;
    const cipher = createWebCallFrameCipher(targetCall.e2ee.keys, kind, {
      source: e2eeSource(),
      onError: () => {
        targetCall.e2ee.decryptFailures = (targetCall.e2ee.decryptFailures || 0) + 1;
      },
    });
    attachCallE2eeStream(win, receiver, cipher, 'decrypt');
    targetCall.e2ee.receiverSet.add(receiver);
    targetCall.e2ee.receiverCiphers.push(cipher);
  }

  function avatarNode(userLike, sizeClass) {
    if (typeof makeAvatar === 'function') {
      return makeAvatar(userLike, sizeClass);
    }
    const node = doc.createElement('span');
    node.className = `avatar-initial ${sizeClass}`.trim();
    const label = (userLike?.displayName || 'N').trim();
    node.textContent = label.slice(0, 2).toUpperCase();
    return node;
  }

  function showToast(text) {
    onStatusToast(text);
    if (!els.toast) return;
    if (text) showChatToast(els.toast, text, { durationMs: STATUS_TOAST_MS, setTimer, clearTimer });
    else hideChatToast(els.toast, clearTimer);
  }

  function stopRingAudio() {
    if (ringToneTimerId !== null) {
      clearIntervalFn(ringToneTimerId);
      ringToneTimerId = null;
    }
    if (audioCtx) {
      try {
        void audioCtx.close?.();
      } catch {
        // Ignore AudioContext teardown failures.
      }
      audioCtx = null;
    }
  }

  function setPlayAudioPrompt(visible) {
    if (!els.playAudioBtn) return;
    els.playAudioBtn.hidden = !visible;
    els.playAudioBtn.textContent = tr('playAudio');
  }

  function playToneBurst(freqA, freqB, durationSec, gainValue) {
    if (typeof AudioContextImpl !== 'function') return;
    try {
      if (!audioCtx || audioCtx.state === 'closed') {
        audioCtx = new AudioContextImpl();
      }
      const schedule = () => {
        if (!audioCtx || audioCtx.state !== 'running') return;
        if (!call || (call.state !== 'OUTGOING_RINGING' && call.state !== 'INCOMING_RINGING')) return;
        try {
          const now = audioCtx.currentTime;
          const gain = audioCtx.createGain();
          gain.gain.setValueAtTime(0.001, now);
          gain.gain.exponentialRampToValueAtTime(gainValue, now + 0.04);
          gain.gain.exponentialRampToValueAtTime(0.001, now + durationSec);
          gain.connect(audioCtx.destination);
          for (const freq of [freqA, freqB]) {
            const osc = audioCtx.createOscillator();
            osc.type = 'sine';
            osc.frequency.setValueAtTime(freq, now);
            osc.connect(gain);
            osc.start(now);
            osc.stop(now + durationSec + 0.02);
          }
        } catch {
          // Ignore AudioContext scheduling errors on teardown.
        }
      };
      if (audioCtx.state === 'suspended' && typeof audioCtx.resume === 'function') {
        const res = audioCtx.resume();
        if (res && typeof res.then === 'function') {
          void res.then(schedule, () => {});
        }
        return;
      }
      if (!audioCtx.state || audioCtx.state === 'running') {
        schedule();
      }
    } catch {
      // Ignore autoplay blocks on unattended audio contexts.
    }
  }

  function startRingAudio(kind) {
    stopRingAudio();
    if (typeof AudioContextImpl !== 'function') return;
    const play = () => {
      if (!call || (call.state !== 'OUTGOING_RINGING' && call.state !== 'INCOMING_RINGING')) {
        stopRingAudio();
        return;
      }
      if (kind === 'incoming') {
        playToneBurst(523.25, 659.25, 0.45, 0.06);
      } else {
        playToneBurst(440, 480, 0.35, 0.035);
      }
    };
    play();
    ringToneTimerId = setIntervalFn(play, kind === 'incoming' ? 2200 : 2800);
  }

  function clearCallTimers() {
    if (ringTimeoutId !== null) {
      clearTimer(ringTimeoutId);
      ringTimeoutId = null;
    }
    if (durationTimerId !== null) {
      clearIntervalFn(durationTimerId);
      durationTimerId = null;
    }
    if (setupTimeoutId !== null) {
      clearTimer(setupTimeoutId);
      setupTimeoutId = null;
    }
    stopRingAudio();
  }

  function clearSetupTimeout() {
    if (setupTimeoutId !== null) {
      clearTimer(setupTimeoutId);
      setupTimeoutId = null;
    }
  }

  function armSetupTimeout(targetCall) {
    clearSetupTimeout();
    setupTimeoutId = setTimer(() => {
      setupTimeoutId = null;
      if (call !== targetCall) return;
      const pcState = targetCall.pc?.connectionState || targetCall.pc?.iceConnectionState;
      if (targetCall.remoteDescriptionSet || pcState === 'connected' || pcState === 'completed') {
        return;
      }
      hangup('callFailed');
    }, CALL_SETUP_TIMEOUT_MS);
  }

  function stopStream(stream) {
    if (!stream || typeof stream.getTracks !== 'function') return;
    for (const track of stream.getTracks()) {
      try {
        track.stop?.();
      } catch {
        // Ignore stopped track errors.
      }
    }
  }

  function attachStream(el, stream, { onAutoplayBlocked = null, muted = null } = {}) {
    if (!el) return;
    try {
      if (muted !== null) el.muted = Boolean(muted);
      const changed = !('srcObject' in el) || el.srcObject !== (stream || null);
      if ('srcObject' in el || typeof HTMLMediaElement !== 'undefined') {
        if (changed) el.srcObject = stream || null;
      }
      if (stream && typeof el.play === 'function') {
        const res = el.play();
        if (res && typeof res.catch === 'function') {
          res.catch((error) => {
            if (onAutoplayBlocked && call && el.srcObject === stream) {
              if (error?.name === 'NotAllowedError' || el.paused !== false) {
                onAutoplayBlocked();
              }
            }
          });
        }
      }
    } catch {
      // Ignore mock DOM media element assignment failures.
    }
  }

  function hasLiveVideoTrack(stream) {
    const tracks = stream?.getVideoTracks?.();
    if (!Array.isArray(tracks) || !tracks.length) return false;
    return tracks.some((t) => t && t.readyState !== 'ended');
  }

  function addTrackUnique(stream, track) {
    if (!stream || !track || typeof stream.addTrack !== 'function') return false;
    const existing = stream.getTracks?.() || [];
    if (existing.includes(track)) return false;
    stream.addTrack(track);
    return true;
  }

  function mergeIncomingTrack(targetCall, event) {
    const incomingStream = event?.streams?.[0] || null;
    if (!targetCall.remoteStream) {
      if (typeof MediaStream === 'function') {
        targetCall.remoteStream = new MediaStream();
      } else if (incomingStream) {
        targetCall.remoteStream = incomingStream;
      }
    }
    if (!targetCall.remoteStream) return null;
    if (targetCall.remoteStream !== incomingStream) {
      if (event?.track) {
        addTrackUnique(targetCall.remoteStream, event.track);
      } else if (incomingStream?.getTracks) {
        for (const t of incomingStream.getTracks()) {
          addTrackUnique(targetCall.remoteStream, t);
        }
      }
    }
    return targetCall.remoteStream;
  }

  function updateCallTimerUi() {
    if (!call || call.state !== 'ACTIVE') return;
    const elapsedSec = call.connectedAtMs
      ? Math.max(0, Math.floor((Date.now() - call.connectedAtMs) / 1000))
      : 0;
    const formattedDuration = formatCallDuration(elapsedSec);
    if (els.timerLabel) {
      els.timerLabel.hidden = false;
      els.timerLabel.textContent = formattedDuration;
    }
    if (els.miniTimer) {
      els.miniTimer.textContent = formattedDuration;
    }
  }

  async function hasMultipleCameras() {
    if (!mediaDevices || typeof mediaDevices.enumerateDevices !== 'function') {
      return false;
    }
    try {
      const devices = await mediaDevices.enumerateDevices();
      const cams = Array.isArray(devices)
        ? devices.filter((d) => d && d.kind === 'videoinput')
        : [];
      return cams.length > 1;
    } catch {
      return false;
    }
  }

  function nodeShown(node) {
    let cur = node;
    while (cur) {
      if (cur.hidden) return false;
      cur = cur.parentElement;
    }
    return true;
  }

  function focusableOverlayControls() {
    if (!els.overlay?.querySelectorAll) return [];
    const nodes = els.overlay.querySelectorAll('button, [href], input, select, textarea, [tabindex]');
    return Array.from(nodes).filter((node) => {
      if (!node || node.disabled) return false;
      if (node.getAttribute?.('tabindex') === '-1') return false;
      if (node.getAttribute?.('aria-hidden') === 'true') return false;
      const tag = String(node.tagName || '').toUpperCase();
      if (!['BUTTON', 'A', 'INPUT', 'SELECT', 'TEXTAREA'].includes(tag) && !node.hasAttribute?.('tabindex')) {
        return false;
      }
      return nodeShown(node);
    });
  }

  function moveFocusIntoOverlay(items = focusableOverlayControls()) {
    if (!items.length) return;
    let candidates;
    if (call?.state === 'INCOMING_RINGING') {
      candidates = [els.acceptVideoBtn, els.acceptAudioBtn, els.declineBtn];
    } else if (call?.state === 'OUTGOING_RINGING' || call?.state === 'CONNECTING') {
      candidates = [els.endBtn, els.muteBtn];
    } else {
      candidates = [els.muteBtn, els.endBtn];
    }
    const target = candidates.find((node) => node && items.includes(node)) || items[0];
    target.focus?.();
  }

  function setNodeInert(node, on) {
    if (on) {
      node.inert = true;
      node.setAttribute?.('inert', '');
    } else {
      node.inert = false;
      node.removeAttribute?.('inert');
    }
  }

  function closeBlockingDialogs() {
    if (typeof doc?.querySelectorAll !== 'function') return;
    for (const dialog of Array.from(doc.querySelectorAll('dialog[open]') || [])) {
      try {
        if (typeof dialog.close === 'function') dialog.close();
      } catch {
        // A dialog that is already closing must not block call presentation.
      }
    }
  }

  function setBackgroundInert(on) {
    if (on) {
      if (inertBackground.size > 0) return;
      const body = doc?.body;
      if (!body?.children) return;
      const keep = new Set([els.overlay, els.miniBar, els.toast].filter(Boolean));
      for (const node of Array.from(body.children)) {
        if (!node || keep.has(node)) continue;
        const tag = String(node.tagName || '').toUpperCase();
        if (['SCRIPT', 'STYLE', 'LINK', 'META', 'TEMPLATE', 'NOSCRIPT'].includes(tag)) continue;
        const useInert = 'inert' in node;
        const record = useInert
          ? { useInert, hadInert: Boolean(node.inert || node.hasAttribute?.('inert')) }
          : { useInert, previousAriaHidden: node.getAttribute?.('aria-hidden') ?? null };
        if (useInert) setNodeInert(node, true);
        else node.setAttribute?.('aria-hidden', 'true');
        inertBackground.set(node, record);
      }
      return;
    }
    for (const [node, record] of inertBackground) {
      if (record.useInert) {
        setNodeInert(node, record.hadInert);
      } else if (record.previousAriaHidden == null) {
        node.removeAttribute?.('aria-hidden');
      } else {
        node.setAttribute?.('aria-hidden', record.previousAriaHidden);
      }
    }
    inertBackground.clear();
  }

  function restorePreviousFocus() {
    const target = previousFocus;
    previousFocus = null;
    if (!target || target.isConnected === false || !nodeShown(target) || target.disabled) return;
    target.focus?.();
  }

  function syncCallFocus() {
    const hasCall = Boolean(call);
    const overlayVisible = Boolean(hasCall && !call.minimized && els.overlay && !els.overlay.hidden);
    if (overlayVisible) {
      setBackgroundInert(true);
      const items = focusableOverlayControls();
      const active = doc?.activeElement;
      const focusInsideOverlay = Boolean(active && els.overlay.contains?.(active));
      const activeIsFocusable = Boolean(active && items.includes(active));
      if (!wasOverlayVisible) {
        if (!hadCallUi) {
          previousFocus = active && active !== doc.body && active !== doc.documentElement ? active : null;
        }
        moveFocusIntoOverlay(items);
      } else if (!activeIsFocusable
        && (!active || active === doc.body || active === doc.documentElement || focusInsideOverlay)) {
        moveFocusIntoOverlay(items);
      }
    } else {
      setBackgroundInert(false);
      if (wasOverlayVisible) {
        if (hasCall && call.minimized) {
          (els.miniExpandBtn || els.miniBar)?.focus?.();
        } else if (!hasCall) {
          restorePreviousFocus();
        }
      } else if (hadCallUi && !hasCall) {
        restorePreviousFocus();
      }
    }
    wasOverlayVisible = overlayVisible;
    hadCallUi = hasCall;
  }

  function handleKeydown(event) {
    if (!call || call.minimized || !els.overlay || els.overlay.hidden) return;
    if (event.key === 'Escape') {
      event.preventDefault?.();
      event.stopPropagation?.();
      // Escape declines a ringing call; during an active/outgoing call it only minimizes.
      if (call.state === 'INCOMING_RINGING') hangup(null);
      else setMinimized(true);
      return;
    }
    if (event.key !== 'Tab') return;
    const items = focusableOverlayControls();
    if (!items.length) {
      event.preventDefault?.();
      return;
    }
    const active = doc?.activeElement;
    const index = items.indexOf(active);
    if (index === -1) {
      event.preventDefault?.();
      (event.shiftKey ? items[items.length - 1] : items[0]).focus?.();
      return;
    }
    if (!event.shiftKey && index === items.length - 1) {
      event.preventDefault?.();
      items[0].focus?.();
    } else if (event.shiftKey && index === 0) {
      event.preventDefault?.();
      items[items.length - 1].focus?.();
    }
  }

  function renderUi() {
    if (!els.overlay) return;
    if (!call) {
      els.overlay.hidden = true;
      els.overlay.dataset.callState = '';
      els.overlay.dataset.mediaType = '';
      if (els.miniBar) els.miniBar.hidden = true;
      if (els.remoteVideo) {
        els.remoteVideo.hidden = true;
        attachStream(els.remoteVideo, null);
      }
      if (els.remoteAudio) attachStream(els.remoteAudio, null);
      if (els.localVideo) attachStream(els.localVideo, null);
      if (els.localWrap) els.localWrap.hidden = true;
      setPlayAudioPrompt(false);
      lastRenderedAvatarKey = '';
      syncCallFocus();
      return;
    }

    const minimized = Boolean(call.minimized);
    els.overlay.hidden = minimized;
    els.overlay.dataset.callState = call.state;
    els.overlay.dataset.mediaType = call.mediaType;
    if (els.miniBar) {
      els.miniBar.hidden = !minimized;
      const miniLabel = tr('callInProgress');
      els.miniBar.setAttribute('aria-label', miniLabel);
      els.miniBar.title = miniLabel;
    }

    if (els.peerName) els.peerName.textContent = call.peerName;
    if (els.miniName) els.miniName.textContent = call.peerName;
    const avatarKey = `${call.peerName}|${call.peerAvatarUrl || ''}`;
    if (avatarKey !== lastRenderedAvatarKey) {
      lastRenderedAvatarKey = avatarKey;
      if (els.peerAvatar) {
        els.peerAvatar.replaceChildren(avatarNode({ displayName: call.peerName, avatarUrl: call.peerAvatarUrl }, 'avatar-lg'));
      }
      if (els.miniAvatar) {
        els.miniAvatar.replaceChildren(avatarNode({ displayName: call.peerName, avatarUrl: call.peerAvatarUrl }, 'avatar-sm'));
      }
    }

    let statusText = '';
    if (call.state === 'OUTGOING_RINGING') statusText = tr('ringing');
    else if (call.state === 'INCOMING_RINGING') statusText = tr(call.mediaType === 'VIDEO' ? 'incomingVideo' : 'incomingAudio');
    else if (call.state === 'CONNECTING') statusText = tr('connecting');
    else if (call.state === 'ACTIVE') statusText = call.micMuted ? tr('micMutedBadge') : '';

    if (els.statusLabel) {
      els.statusLabel.textContent = statusText;
      els.statusLabel.hidden = !statusText && call.state === 'ACTIVE';
    }

    const elapsedSec = call.connectedAtMs
      ? Math.max(0, Math.floor((Date.now() - call.connectedAtMs) / 1000))
      : 0;
    const formattedDuration = formatCallDuration(elapsedSec);
    if (els.timerLabel) {
      els.timerLabel.hidden = call.state !== 'ACTIVE';
      els.timerLabel.textContent = formattedDuration;
    }
    if (els.miniTimer) {
      els.miniTimer.textContent = call.state === 'ACTIVE' ? formattedDuration : statusText;
    }
    if (els.e2eeBadge) {
      const e2eeCode = call.e2eeStatus === 'active' && call.e2ee?.sas ? call.e2ee.sas : '';
      const badgeText = e2eeCode ? tr('e2eeBadge', { code: e2eeCode }) : '';
      els.e2eeBadge.hidden = !e2eeCode;
      if (els.e2eeBadgeText && els.e2eeBadgeText.textContent !== badgeText) {
        els.e2eeBadgeText.textContent = badgeText;
      }
    }

    const isIncomingRinging = call.state === 'INCOMING_RINGING';
    if (els.incomingActions) els.incomingActions.hidden = !isIncomingRinging;
    if (els.activeActions) els.activeActions.hidden = isIncomingRinging;

    const acceptBusy = Boolean(call.accepting);
    if (els.acceptVideoBtn) {
      const isVideoInvite = call.mediaType === 'VIDEO';
      els.acceptVideoBtn.textContent = tr(isVideoInvite ? 'acceptVideo' : 'acceptVoice');
      els.acceptVideoBtn.disabled = acceptBusy;
    }
    if (els.acceptAudioBtn) {
      els.acceptAudioBtn.hidden = call.mediaType !== 'VIDEO';
      els.acceptAudioBtn.textContent = tr('acceptAudioOnly');
      els.acceptAudioBtn.disabled = acceptBusy;
    }
    if (els.declineBtn) els.declineBtn.textContent = tr('decline');
    if (els.playAudioBtn && !els.playAudioBtn.hidden) {
      els.playAudioBtn.textContent = tr('playAudio');
    }

    const hasLocalVideo = hasLiveVideoTrack(call.localStream);
    const hasRemoteVideo = hasLiveVideoTrack(call.remoteStream);
    if (els.remoteVideo) {
      els.remoteVideo.hidden = !hasRemoteVideo;
    }
    if (els.localVideo) {
      els.localVideo.classList?.toggle?.('is-rear', call.facingMode === 'environment');
    }
    if (els.stage) {
      els.stage.classList.toggle('has-remote-video', hasRemoteVideo);
    }
    if (els.localWrap) {
      els.localWrap.hidden = !hasLocalVideo || isIncomingRinging;
    }
    if (els.localFallback) {
      els.localFallback.hidden = !hasLocalVideo || !call.cameraMuted;
    }

    if (els.muteBtn) {
      els.muteBtn.setAttribute('aria-pressed', String(Boolean(call.micMuted)));
      els.muteBtn.setAttribute('aria-label', tr(call.micMuted ? 'unmuteMic' : 'muteMic'));
      els.muteBtn.title = tr(call.micMuted ? 'unmuteMic' : 'muteMic');
      els.muteBtn.classList.toggle('is-muted', Boolean(call.micMuted));
    }
    if (els.miniMuteBtn) {
      els.miniMuteBtn.setAttribute('aria-pressed', String(Boolean(call.micMuted)));
      els.miniMuteBtn.setAttribute('aria-label', tr(call.micMuted ? 'unmuteMic' : 'muteMic'));
      els.miniMuteBtn.classList.toggle('is-muted', Boolean(call.micMuted));
    }
    if (els.cameraBtn) {
      els.cameraBtn.hidden = !hasLocalVideo;
      els.cameraBtn.setAttribute('aria-pressed', String(Boolean(call.cameraMuted)));
      els.cameraBtn.setAttribute('aria-label', tr(call.cameraMuted ? 'cameraOn' : 'cameraOff'));
      els.cameraBtn.title = tr(call.cameraMuted ? 'cameraOn' : 'cameraOff');
      els.cameraBtn.classList.toggle('is-muted', Boolean(call.cameraMuted));
    }
    if (els.flipBtn) {
      els.flipBtn.hidden = !hasLocalVideo || !call.canFlipCamera || call.cameraMuted;
      els.flipBtn.setAttribute('aria-label', tr('flipCamera'));
      els.flipBtn.title = tr('flipCamera');
    }
    if (els.minimizeBtn) {
      els.minimizeBtn.setAttribute('aria-label', tr('minimize'));
      els.minimizeBtn.title = tr('minimize');
    }
    if (els.miniExpandBtn) {
      els.miniExpandBtn.setAttribute('aria-label', tr('expand'));
      els.miniExpandBtn.title = tr('expand');
    }
    if (els.endBtn) {
      els.endBtn.setAttribute('aria-label', tr('endCall'));
      els.endBtn.title = tr('endCall');
    }
    if (els.miniEndBtn) {
      els.miniEndBtn.setAttribute('aria-label', tr('endCall'));
      els.miniEndBtn.title = tr('endCall');
    }
    syncCallFocus();
  }

  function cleanupCall({ toast = null, refreshConvId = null } = {}) {
    clearCallTimers();
    const current = call;
    pendingStart = null;
    call = null;
    if (current) {
      if (current.pc) {
        try {
          current.pc.onicecandidate = null;
          current.pc.ontrack = null;
          current.pc.onconnectionstatechange = null;
          current.pc.oniceconnectionstatechange = null;
          current.pc.close?.();
        } catch {
          // Ignore peer connection teardown errors.
        }
      }
      stopStream(current.pendingCamera);
      stopStream(current.localStream);
      if (current.e2ee) {
        for (const cipher of [...(current.e2ee.senderCiphers || []), ...(current.e2ee.receiverCiphers || [])]) {
          try { cipher.lock(); } catch { /* ignore */ }
        }
      }
      current.e2ee = null;
      current.e2eeIdentity = null;
      current.e2eeOffer = null;
    }
    if (els.e2eeBadge) els.e2eeBadge.hidden = true;
    renderUi();
    if (toast) {
      showToast(toast);
    }
    if (refreshConvId) {
      onCallEnded(refreshConvId);
    }
  }

  function startConnectedTimer(targetCall) {
    if (!targetCall || targetCall.connectedAtMs) return;
    targetCall.state = 'ACTIVE';
    targetCall.connectedAtMs = Date.now();
    stopRingAudio();
    clearSetupTimeout();
    if (ringTimeoutId !== null) {
      clearTimer(ringTimeoutId);
      ringTimeoutId = null;
    }
    if (durationTimerId !== null) {
      clearIntervalFn(durationTimerId);
    }
    durationTimerId = setIntervalFn(() => {
      if (call === targetCall && call.state === 'ACTIVE') {
        updateCallTimerUi();
      }
    }, 1000);
    renderUi();
  }

  function markConnecting(targetCall) {
    if (!targetCall || call !== targetCall) return;
    if (targetCall.state !== 'ACTIVE') {
      targetCall.state = 'CONNECTING';
    }
    stopRingAudio();
    if (ringTimeoutId !== null) {
      clearTimer(ringTimeoutId);
      ringTimeoutId = null;
    }
    renderUi();
  }

  async function requestLocalMedia(withVideo, facingMode = 'user') {
    if (!mediaDevices || typeof mediaDevices.getUserMedia !== 'function') {
      throw Object.assign(new Error('mediaDevices unavailable'), { name: 'NotSupportedError' });
    }
    const constraints = {
      audio: true,
      video: withVideo
        ? {
            facingMode: { ideal: facingMode },
            width: { ideal: 1280 },
            height: { ideal: 720 },
          }
        : false,
    };
    return mediaDevices.getUserMedia(constraints);
  }

  function mapMediaError(error) {
    const name = String(error?.name || '');
    if (name === 'NotAllowedError' || name === 'PermissionDeniedError' || name === 'SecurityError') {
      return tr('permissionDenied');
    }
    if (name === 'NotSupportedError') {
      return tr('unsupported');
    }
    if (name === 'NotFoundError' || name === 'DevicesNotFoundError' || name === 'OverconstrainedError'
        || name === 'NotReadableError' || name === 'TrackStartError') {
      return tr('mediaUnavailable');
    }
    return tr('callFailed');
  }

  async function flushPendingIce(targetCall) {
    if (!targetCall?.pc || !targetCall.remoteDescriptionSet) return;
    while (targetCall.pendingIce.length > 0) {
      const candidate = targetCall.pendingIce.shift();
      try {
        await targetCall.pc.addIceCandidate(candidate);
      } catch {
        // Ignore stale ICE candidate failures after remote close.
      }
    }
  }

  async function setupPeerConnection(targetCall) {
    if (typeof PeerConnectionImpl !== 'function') {
      throw Object.assign(new Error('RTCPeerConnection unavailable'), { name: 'NotSupportedError' });
    }
    let iceConfig;
    try {
      if (typeof client?.getCallIceConfig !== 'function') {
        throw new Error('Call ICE config lookup unavailable');
      }
      iceConfig = await client.getCallIceConfig();
    } catch {
      throw Object.assign(new Error('Call ICE config unavailable'), { name: 'CallIceConfigError' });
    }
    if (call !== targetCall) return null;

    const iceServers = normalizeIceServers(iceConfig);
    if (!iceServers.length) {
      throw Object.assign(new Error('Call ICE config has no usable servers'), { name: 'CallIceConfigError' });
    }
    const pc = new PeerConnectionImpl({ iceServers });
    targetCall.pc = pc;

    if (targetCall.localStream && typeof targetCall.localStream.getTracks === 'function') {
      for (const track of targetCall.localStream.getTracks()) {
        const sender = pc.addTrack(track, targetCall.localStream);
        attachSenderE2ee(targetCall, sender, track.kind);
      }
    }
    // Receivers must be bound before setRemoteDescription: Chrome rejects
    // createEncodedStreams() once the remote description is applied.
    if (targetCall.e2ee?.keys) {
      if (typeof pc.getTransceivers !== 'function') throw new Error('Call E2EE transceivers unavailable');
      for (const transceiver of pc.getTransceivers() || []) {
        const receiver = transceiver?.receiver;
        if (receiver) attachReceiverE2ee(targetCall, receiver, receiver.track?.kind || 'audio');
      }
      preferCallE2eeCodecs(pc, win);
    }

    pc.onicecandidate = (event) => {
      if (call !== targetCall || !event?.candidate) return;
      const cand = event.candidate;
      sendSignal(targetCall.conversationId, {
        type: 'ICE',
        callId: targetCall.callId,
        sdp: null,
        candidate: {
          sdpMid: cand.sdpMid ?? null,
          sdpMLineIndex: typeof cand.sdpMLineIndex === 'number' ? cand.sdpMLineIndex : null,
          candidate: cand.candidate,
        },
      });
    };

    pc.ontrack = (event) => {
      if (call !== targetCall) return;
      if (targetCall.e2ee?.keys && event.receiver && !targetCall.e2ee.receiverSet?.has(event.receiver)) {
        const kind = event.track?.kind || 'audio';
        const inactive = event.transceiver?.currentDirection === 'inactive';
        const hasLocalKind = (targetCall.localStream?.getTracks?.() || []).some((track) => track.kind === kind);
        // A voice-only answer (or a video track that appeared after our local
        // transceivers were fixed) has no pre-bound decrypt transform. Video is
        // dropped fail-closed; the negotiated answer marks that m-line inactive
        // so the peer stops sending it. Audio without a transform ends the call.
        if (inactive || (kind === 'video' && !hasLocalKind)) return;
        void hangup('e2eeFailed');
        return;
      }
      const remoteStream = mergeIncomingTrack(targetCall, event);
      if (remoteStream) {
        attachStream(els.remoteVideo, remoteStream, { muted: true });
        attachStream(els.remoteAudio, remoteStream, {
          onAutoplayBlocked: () => {
            if (call === targetCall) setPlayAudioPrompt(true);
          },
        });
      }
      if (event.track?.kind === 'video') {
        event.track.onunmute = () => {
          if (call === targetCall) renderUi();
        };
        event.track.onended = () => {
          if (call === targetCall) renderUi();
        };
      }
      renderUi();
    };

    const handleStateCheck = () => {
      if (call !== targetCall) return;
      const connState = pc.connectionState;
      const iceState = pc.iceConnectionState;
      if (connState === 'connected' || connState === 'completed'
          || iceState === 'connected' || iceState === 'completed') {
        startConnectedTimer(targetCall);
      } else if (connState === 'failed' || iceState === 'failed') {
        void hangup('callFailed');
      }
    };
    pc.onconnectionstatechange = handleStateCheck;
    pc.oniceconnectionstatechange = handleStateCheck;

    return pc;
  }

  function downgradeOutgoingVideoIfInactive(targetCall) {
    if (targetCall.direction !== 'OUTGOING' || targetCall.mediaType !== 'VIDEO') return;
    if (typeof targetCall.pc?.getTransceivers !== 'function') return;
    const videoTransceivers = (targetCall.pc.getTransceivers() || []).filter((t) => (
      t?.sender?.track?.kind === 'video' || t?.receiver?.track?.kind === 'video'
    ));
    if (!videoTransceivers.length) return;
    if (!videoTransceivers.every((t) => t.currentDirection === 'inactive')) return;
    const localVideoTracks = targetCall.localStream?.getVideoTracks?.() || [];
    for (const track of localVideoTracks) {
      try { track.stop?.(); } catch { /* ignore */ }
      try { targetCall.localStream?.removeTrack?.(track); } catch { /* ignore */ }
    }
    targetCall.mediaType = 'AUDIO';
    targetCall.cameraMuted = false;
    targetCall.canFlipCamera = false;
    renderUi();
  }

  function stopIncomingVideoForVoiceAnswer(targetCall) {
    // Answering a video call audio-only must mark the offer's video m-line
    // inactive, matching Android. Without this the answer is receive-only and
    // the caller keeps capturing/sending video that is never shown.
    if (targetCall.direction !== 'INCOMING' || targetCall.mediaType !== 'VIDEO') return;
    const localVideo = targetCall.localStream?.getVideoTracks?.() || [];
    if (localVideo.some((track) => track && track.readyState !== 'ended')) return;
    if (typeof targetCall.pc?.getTransceivers !== 'function') return;
    for (const transceiver of targetCall.pc.getTransceivers() || []) {
      const kind = transceiver?.receiver?.track?.kind || transceiver?.sender?.track?.kind;
      if (kind !== 'video') continue;
      try {
        transceiver.direction = 'inactive';
      } catch {
        // Best effort: browsers without writable direction keep the old answer.
      }
    }
  }

  async function applyRemoteSdp(targetCall, sdp) {
    if (!targetCall?.pc || !sdp?.description || call !== targetCall) return;
    await targetCall.pc.setRemoteDescription({
      type: sdp.type || (targetCall.direction === 'INCOMING' ? 'offer' : 'answer'),
      sdp: sdp.description,
    });
    if (call !== targetCall) return;
    targetCall.remoteDescriptionSet = true;
    clearSetupTimeout();
    await flushPendingIce(targetCall);
    if (call !== targetCall) return;
    if (targetCall.direction === 'INCOMING' && (sdp.type === 'offer' || !sdp.type)) {
      stopIncomingVideoForVoiceAnswer(targetCall);
      const answer = await targetCall.pc.createAnswer();
      await targetCall.pc.setLocalDescription(answer);
      if (call !== targetCall) return;
      const sent = sendSignal(targetCall.conversationId, {
        type: 'SDP',
        callId: targetCall.callId,
        sdp: {
          type: 'answer',
          description: answer.sdp,
        },
        candidate: null,
      });
      if (!sent) {
        cleanupCall({ toast: tr('notConnected'), refreshConvId: targetCall.conversationId });
      }
    } else if (targetCall.direction === 'OUTGOING' && sdp.type === 'answer') {
      downgradeOutgoingVideoIfInactive(targetCall);
    }
  }

  async function startCall(conversationId, mediaType = 'AUDIO') {
    const resolvedType = String(mediaType).toUpperCase() === 'VIDEO' ? 'VIDEO' : 'AUDIO';
    const me = getAccount();
    if (!me || !conversationId) return false;
    if (call || pendingStart) {
      showToast(tr('alreadyInCall'));
      return false;
    }
    const conv = getConversation(conversationId);
    if (!conv || conv.type !== 'DIRECT') {
      showToast(tr('directOnly'));
      return false;
    }
    if (isEncryptedConversation(conv) && !e2eeCryptoUsable()) {
      showToast(tr('e2eeUnsupported'));
      return false;
    }
    if (typeof PeerConnectionImpl !== 'function' || !mediaDevices?.getUserMedia) {
      showToast(tr('unsupported'));
      return false;
    }
    if (!isStompConnected()) {
      showToast(tr('notConnected'));
      return false;
    }

    const peer = getPeerDisplay(conv) || {};
    const request = {};
    pendingStart = request;
    let stream;
    try {
      stream = await requestLocalMedia(resolvedType === 'VIDEO', 'user');
    } catch (error) {
      if (pendingStart === request) {
        pendingStart = null;
        showToast(mapMediaError(error));
      }
      return false;
    }

    const stillPending = pendingStart === request;
    function releasePendingStart() {
      if (pendingStart === request) pendingStart = null;
    }
    const currentConv = getConversation(conversationId);
    if (!stillPending || call || getAccount()?.id !== me.id || !isStompConnected()
        || currentConv?.type !== 'DIRECT') {
      releasePendingStart();
      stopStream(stream);
      return false;
    }
    const encryptedNow = isEncryptedConversation(currentConv);
    if (encryptedNow && !e2eeCryptoUsable()) {
      releasePendingStart();
      stopStream(stream);
      showToast(tr('e2eeUnsupported'));
      return false;
    }

    const callId = generateCallUuid(randomUUID);
    let e2eeIdentity = null;
    let e2eeOffer = null;
    if (e2eeCryptoUsable()) {
      try {
        e2eeIdentity = await createCallE2eeIdentity(e2eeSource());
        e2eeOffer = buildCallE2eeOffer(e2eeIdentity, { required: encryptedNow });
      } catch {
        e2eeIdentity = null;
        e2eeOffer = null;
      }
    }
    // The caller may cancel (clear/pagehide) while the ephemeral identity is
    // being generated; pendingStart is the ownership token for this start.
    if (pendingStart !== request || call || getAccount()?.id !== me.id || !isStompConnected()) {
      releasePendingStart();
      stopStream(stream);
      return false;
    }
    if (encryptedNow && !e2eeOffer) {
      releasePendingStart();
      stopStream(stream);
      showToast(tr('e2eeFailed'));
      return false;
    }
    pendingStart = null;

    const nextCall = {
      callId,
      conversationId,
      direction: 'OUTGOING',
      state: 'OUTGOING_RINGING',
      mediaType: resolvedType,
      facingMode: 'user',
      peerName: peer.displayName || tr('unknownCaller'),
      peerAvatarUrl: peer.avatarUrl || null,
      localStream: stream,
      remoteStream: null,
      pc: null,
      remoteDescriptionSet: false,
      pendingOffer: null,
      pendingIce: [],
      micMuted: false,
      cameraMuted: false,
      canFlipCamera: false,
      minimized: false,
      connectedAtMs: 0,
      e2eeEnabled: encryptedNow,
      e2eeRequired: encryptedNow,
      e2eeIdentity,
      e2eeOffer,
      e2ee: null,
      e2eeStatus: e2eeOffer ? 'pending' : 'none',
    };
    call = nextCall;
    attachStream(els.localVideo, stream);
    renderUi();
    startRingAudio('outgoing');

    if (resolvedType === 'VIDEO') {
      void hasMultipleCameras().then((multi) => {
        if (call === nextCall) {
          nextCall.canFlipCamera = multi;
          renderUi();
        }
      });
    }

    ringTimeoutId = setTimer(() => {
      if (call === nextCall && nextCall.state === 'OUTGOING_RINGING') {
        sendSignal(nextCall.conversationId, {
          type: 'CANCEL',
          callId: nextCall.callId,
          sdp: null,
          candidate: null,
        });
        cleanupCall({ toast: tr('timeoutStatus'), refreshConvId: nextCall.conversationId });
      }
    }, CALL_RING_TIMEOUT_MS);

    const invite = {
      type: 'INVITE',
      callId,
      sdp: null,
      candidate: null,
      mediaType: resolvedType,
    };
    if (e2eeOffer) invite.e2ee = e2eeOffer;
    const sent = sendSignal(conversationId, invite);
    if (!sent) {
      cleanupCall({ toast: tr('notConnected') });
      return false;
    }
    return true;
  }

  async function acceptIncoming({ video = true } = {}) {
    const targetCall = call;
    if (!targetCall || targetCall.direction !== 'INCOMING' || targetCall.state !== 'INCOMING_RINGING') {
      return false;
    }
    if (targetCall.accepting) return false;
    targetCall.accepting = true;
    const wantVideo = video && targetCall.mediaType === 'VIDEO';
    const encryptedNow = isEncryptedConversation(getConversation(targetCall.conversationId));
    const e2eeRequired = targetCall.e2eeRequired === true || targetCall.e2eeEnabled === true || encryptedNow;
    let prepared = null;
    if (targetCall.e2eeOffer) {
      prepared = await prepareAccepterE2ee(targetCall, targetCall.e2eeOffer);
    }
    if (call !== targetCall) return false;
    if ((e2eeRequired && !prepared) || (!prepared && isEncryptedConversation(getConversation(targetCall.conversationId)))) {
      targetCall.accepting = false;
      // Do not signal a decline: the same account may still answer on another client.
      cleanupCall({ toast: tr('e2eeUnsupported'), refreshConvId: targetCall.conversationId });
      return false;
    }
    renderUi();
    let stream;
    try {
      stream = await requestLocalMedia(wantVideo, 'user');
    } catch (error) {
      if (call !== targetCall) return false;
      if (wantVideo && (error?.name === 'NotFoundError' || error?.name === 'OverconstrainedError')) {
        try {
          stream = await requestLocalMedia(false, 'user');
        } catch (audioError) {
          targetCall.accepting = false;
          renderUi();
          showToast(mapMediaError(audioError));
          return false;
        }
      } else {
        targetCall.accepting = false;
        renderUi();
        showToast(mapMediaError(error));
        return false;
      }
    }
    if (call !== targetCall || targetCall.state !== 'INCOMING_RINGING') {
      if (call === targetCall) targetCall.accepting = false;
      stopStream(stream);
      return false;
    }
    function encryptedWhileUnprepared() {
      if (call !== targetCall) return true;
      if (prepared || !isEncryptedConversation(getConversation(targetCall.conversationId))) return false;
      targetCall.accepting = false;
      // No ACCEPT was sent yet, so stop locally without declining for other devices.
      cleanupCall({ toast: tr('e2eeUnsupported'), refreshConvId: targetCall.conversationId });
      return true;
    }
    if (encryptedWhileUnprepared()) {
      stopStream(stream);
      return false;
    }

    targetCall.accepting = false;
    targetCall.e2ee = prepared
      ? { ...prepared.material, senderCiphers: [], receiverCiphers: [], receiverSet: new Set() }
      : null;
    targetCall.e2eeStatus = prepared ? 'active' : 'none';
    targetCall.localStream = stream;
    if (!wantVideo) targetCall.cameraMuted = true;
    attachStream(els.localVideo, stream);
    markConnecting(targetCall);
    renderUi();
    // Cover the ICE-config and stored-offer fetches too: a stalled request
    // must not leave the callee in CONNECTING with live camera/microphone.
    armSetupTimeout(targetCall);

    if (wantVideo) {
      void hasMultipleCameras().then((multi) => {
        if (call === targetCall) {
          targetCall.canFlipCamera = multi;
          renderUi();
        }
      });
    }

    try {
      await setupPeerConnection(targetCall);
    } catch (error) {
      if (call === targetCall) {
        cleanupCall({
          toast: prepared ? tr('e2eeFailed') : mapMediaError(error),
          refreshConvId: targetCall.conversationId,
        });
      }
      return false;
    }
    if (encryptedWhileUnprepared()) return false;

    if (!targetCall.pendingOffer && typeof client?.getCallOffer === 'function') {
      try {
        // The server only serves the stored offer while the call is RINGING,
        // so fetch it before ACCEPT flips the server-side state to ACTIVE.
        const fetched = await client.getCallOffer(targetCall.callId);
        if (call !== targetCall) return false;
        if (fetched?.sdp?.description) {
          targetCall.pendingOffer = fetched.sdp;
        }
      } catch {
        // The caller may still relay its offer over CALL_SDP after acceptance.
      }
    }
    if (encryptedWhileUnprepared()) return false;

    const acceptSignal = {
      type: 'ACCEPT',
      callId: targetCall.callId,
      sdp: null,
      candidate: null,
    };
    if (prepared?.accept) acceptSignal.e2ee = prepared.accept;
    const sent = sendSignal(targetCall.conversationId, acceptSignal);
    if (!sent) {
      cleanupCall({ toast: tr('notConnected') });
      return false;
    }

    if (targetCall.pendingOffer && !targetCall.remoteDescriptionSet) {
      const offer = targetCall.pendingOffer;
      targetCall.pendingOffer = null;
      try {
        await applyRemoteSdp(targetCall, offer);
      } catch {
        if (call === targetCall) await hangup('callFailed');
        return false;
      }
    }
    return true;
  }

  function hangup(toastKey = 'endedStatus') {
    const targetCall = call;
    if (!targetCall) return;
    let signalType = 'END';
    if (targetCall.state === 'OUTGOING_RINGING') {
      signalType = 'CANCEL';
    } else if (targetCall.state === 'INCOMING_RINGING') {
      signalType = 'REJECT';
    }
    sendSignal(targetCall.conversationId, {
      type: signalType,
      callId: targetCall.callId,
      sdp: null,
      candidate: null,
    });
    const convId = targetCall.conversationId;
    const duration = targetCall.connectedAtMs
      ? formatCallDuration(Math.floor((Date.now() - targetCall.connectedAtMs) / 1000))
      : '';
    const message = toastKey === 'endedStatus' && duration
      ? tr('endedWithDuration', { duration })
      : (toastKey ? tr(toastKey) : null);
    cleanupCall({ toast: message, refreshConvId: convId });
  }

  function toggleMute() {
    if (!call) return false;
    call.micMuted = !call.micMuted;
    const tracks = call.localStream?.getAudioTracks?.() || [];
    for (const track of tracks) {
      track.enabled = !call.micMuted;
    }
    renderUi();
    return call.micMuted;
  }

  function toggleCamera() {
    if (!call) return false;
    const tracks = call.localStream?.getVideoTracks?.() || [];
    if (!tracks.length) return false;
    call.cameraMuted = !call.cameraMuted;
    for (const track of tracks) {
      track.enabled = !call.cameraMuted;
    }
    renderUi();
    return call.cameraMuted;
  }

  async function flipCamera() {
    const target = call;
    if (!target?.canFlipCamera || !target.localStream || target.cameraMuted || target.flipping) return false;
    const nextFacing = target.facingMode === 'user' ? 'environment' : 'user';
    const oldTracks = [...target.localStream.getVideoTracks()];
    target.flipping = true;
    try {
      const stream = await mediaDevices.getUserMedia({
        audio: false,
        video: { facingMode: { ideal: nextFacing }, width: { ideal: 1280 }, height: { ideal: 720 } },
      });
      target.pendingCamera = stream;
      const next = stream.getVideoTracks()[0];
      if (call !== target || !next || target.cameraMuted) return false;

      // replaceTrack may start sending before its promise settles. Keep the new
      // track silent until ownership and the latest mute state are both known.
      next.enabled = false;
      const sender = target.pc?.getSenders().find(s => s.track?.kind === 'video');
      if (target.pc && !sender) return false;
      if (sender) await sender.replaceTrack(next);
      if (call !== target) return false;

      target.localStream.addTrack(next);
      target.pendingCamera = null;
      for (const old of oldTracks) {
        target.localStream.removeTrack(old);
        old.stop();
      }
      next.enabled = !target.cameraMuted;
      target.facingMode = nextFacing;
      attachStream(els.localVideo, target.localStream);
      renderUi();
      return true;
    } catch {
      return false;
    } finally {
      stopStream(target.pendingCamera);
      target.pendingCamera = null;
      target.flipping = false;
    }
  }

  function setMinimized(minimized) {
    if (!call) return;
    call.minimized = Boolean(minimized);
    renderUi();
  }

  async function handleCallAccepted(targetCall, payload = {}) {
    if (call !== targetCall || targetCall.state !== 'OUTGOING_RINGING') return;
    markConnecting(targetCall);
    armSetupTimeout(targetCall);
    if (targetCall.e2eeOffer) {
      const rawAccept = payload?.e2ee;
      if (rawAccept == null) {
        targetCall.e2eeIdentity = null;
        targetCall.e2eeOffer = null;
        targetCall.e2eeStatus = 'none';
        if (targetCall.e2eeRequired) {
          await hangup('e2eeFailed');
          return;
        }
      } else {
        const material = await completeCallerE2ee(targetCall, rawAccept);
        if (call !== targetCall) return;
        if (!material) {
          await hangup('e2eeFailed');
          return;
        }
        targetCall.e2ee = { ...material, senderCiphers: [], receiverCiphers: [], receiverSet: new Set() };
        targetCall.e2eeIdentity = null;
        targetCall.e2eeStatus = 'active';
        renderUi();
      }
    } else if (targetCall.e2eeRequired) {
      await hangup('e2eeFailed');
      return;
    }
    try {
      const pc = await setupPeerConnection(targetCall);
      if (!pc || call !== targetCall) return;
      const offer = await pc.createOffer();
      await pc.setLocalDescription(offer);
      if (call !== targetCall) return;
      const sent = sendSignal(targetCall.conversationId, {
        type: 'SDP',
        callId: targetCall.callId,
        sdp: {
          type: 'offer',
          description: offer.sdp,
        },
        candidate: null,
      });
      if (!sent) {
        cleanupCall({ toast: tr('notConnected'), refreshConvId: targetCall.conversationId });
      }
    } catch {
      if (call === targetCall) await hangup(targetCall.e2ee ? 'e2eeFailed' : 'callFailed');
    }
  }

  function firstTrimmedString(...values) {
    for (const value of values) {
      if (typeof value === 'string' && value.trim()) {
        return value.trim();
      }
    }
    return '';
  }

  function firstString(...values) {
    for (const value of values) {
      if (typeof value === 'string' && value.trim()) {
        return value;
      }
    }
    return null;
  }

  function inviteE2eeFlag(event, payload) {
    if (typeof event?.e2eeEnabled === 'boolean') return event.e2eeEnabled;
    if (typeof payload?.e2eeEnabled === 'boolean') return payload.e2eeEnabled;
    return null;
  }

  function invitePeerIdentity(event, payload, conv) {
    const cached = conv ? (getPeerDisplay(conv) || {}) : {};
    return {
      displayName: firstTrimmedString(
        event?.callerDisplayName,
        payload?.callerDisplayName,
        cached.displayName,
      ) || tr('unknownCaller'),
      avatarUrl: firstString(
        event?.callerAvatarUrl,
        payload?.callerAvatarUrl,
        cached.avatarUrl,
      ),
    };
  }

  function handleCallEvent(event) {
    if (!event || !event.eventType) return;
    const type = event.eventType;
    const payload = event.payload || {};
    const callId = event.callId || payload.callId;

    if (type === 'CALL_INVITE') {
      const me = getAccount();
      if (!me || !callId || !event.conversationId) return;
      if (event.fromUserId && event.fromUserId === me.id) return;
      if (call && call.callId === callId) return;
      const conv = getConversation(event.conversationId);
      const serverE2ee = inviteE2eeFlag(event, payload);
      const e2eeOffer = parseCallE2eeOffer(payload.e2ee);
      const convEncrypted = serverE2ee === true || isEncryptedConversation(conv);
      const e2eeRequired = convEncrypted || e2eeOffer?.required === true;
      const compatible = Boolean(e2eeOffer && canAcceptCallE2ee(e2eeOffer, WEB_E2EE_MODES) && e2eeCryptoUsable());
      if (e2eeRequired && !compatible) {
        // Stay silent: the same account may still answer this call on another client.
        // Sending REJECT/END/CANCEL here would end the ringing call for that device.
        showToast(tr('e2eeUnsupported'));
        return;
      }
      if (call) {
        if (call.state === 'OUTGOING_RINGING') {
          sendSignal(call.conversationId, {
            type: 'CANCEL',
            callId: call.callId,
            sdp: null,
            candidate: null,
          });
          cleanupCall();
        } else {
          return;
        }
      }
      const peer = invitePeerIdentity(event, payload, conv);
      const mediaType = String(payload.mediaType || 'AUDIO').toUpperCase() === 'VIDEO' ? 'VIDEO' : 'AUDIO';
      const incoming = {
        callId,
        conversationId: event.conversationId,
        direction: 'INCOMING',
        state: 'INCOMING_RINGING',
        mediaType,
        facingMode: 'user',
        peerName: peer.displayName,
        peerAvatarUrl: peer.avatarUrl,
        e2eeEnabled: convEncrypted,
        e2eeRequired,
        e2eeOffer: compatible ? e2eeOffer : null,
        e2eeIdentity: null,
        e2ee: null,
        e2eeStatus: compatible ? 'pending' : 'none',
        localStream: null,
        remoteStream: null,
        pc: null,
        remoteDescriptionSet: false,
        pendingOffer: null,
        pendingIce: [],
        micMuted: false,
        cameraMuted: false,
        canFlipCamera: false,
        minimized: false,
        connectedAtMs: 0,
      };
      // A native modal dialog paints in the top layer above this overlay and
      // makes the rest of the document inert; close it so Accept/Decline stay
      // visible, focusable and reachable when a call arrives.
      closeBlockingDialogs();
      call = incoming;
      renderUi();
      startRingAudio('incoming');
      ringTimeoutId = setTimer(() => {
        if (call === incoming && incoming.state === 'INCOMING_RINGING') {
          cleanupCall({ toast: tr('timeoutStatus'), refreshConvId: incoming.conversationId });
        }
      }, CALL_RING_TIMEOUT_MS);
      return;
    }

    if (!call || call.callId !== callId) return;

    if (type === 'CALL_ACCEPTED') {
      if (call.direction === 'INCOMING' && call.state === 'INCOMING_RINGING') {
        // Answered on another device or tab: stop ringing silently without sending REJECT/END.
        cleanupCall();
        return;
      }
      void handleCallAccepted(call, payload);
      return;
    }

    if (type === 'CALL_SDP') {
      const sdp = payload.sdp;
      if (!sdp?.description) return;
      if (!call.pc) {
        call.pendingOffer = sdp;
        return;
      }
      const targetCall = call;
      void applyRemoteSdp(targetCall, sdp).catch(() => {
        if (call === targetCall) void hangup('callFailed');
      });
      return;
    }

    if (type === 'CALL_ICE') {
      const cand = payload.candidate;
      if (!cand?.candidate) return;
      const iceInit = {
        sdpMid: cand.sdpMid ?? undefined,
        sdpMLineIndex: typeof cand.sdpMLineIndex === 'number' ? cand.sdpMLineIndex : undefined,
        candidate: cand.candidate,
      };
      if (!call.pc || !call.remoteDescriptionSet) {
        call.pendingIce.push(iceInit);
      } else {
        void call.pc.addIceCandidate(iceInit).catch(() => {});
      }
      return;
    }

    if (type === 'CALL_BUSY') {
      cleanupCall({ toast: tr('busyStatus'), refreshConvId: call.conversationId });
    } else if (type === 'CALL_REJECTED') {
      cleanupCall({ toast: tr('rejectedStatus'), refreshConvId: call.conversationId });
    } else if (type === 'CALL_CANCELLED') {
      cleanupCall({ toast: tr('cancelledStatus'), refreshConvId: call.conversationId });
    } else if (type === 'CALL_TIMEOUT') {
      cleanupCall({ toast: tr('timeoutStatus'), refreshConvId: call.conversationId });
    } else if (type === 'CALL_ENDED') {
      const durationSec = Number(payload.durationSeconds || 0);
      const msg = durationSec > 0
        ? tr('endedWithDuration', { duration: formatCallDuration(durationSec) })
        : (call.connectedAtMs
            ? tr('endedWithDuration', { duration: formatCallDuration(Math.floor((Date.now() - call.connectedAtMs) / 1000)) })
            : tr('endedStatus'));
      cleanupCall({ toast: msg, refreshConvId: call.conversationId });
    }
  }

  function handleErrorEvent(errorFrame) {
    if (!call || !errorFrame) return;
    const code = String(errorFrame.code || errorFrame.error?.code || '');
    const frameCallId = errorFrame.callId || null;
    if (frameCallId && frameCallId !== call.callId) return;
    if (!frameCallId && !code.startsWith('CALL_')) {
      return;
    }
    if (code === 'CALL_BUSY') {
      cleanupCall({ toast: tr('busyStatus'), refreshConvId: call.conversationId });
    } else if (code) {
      cleanupCall({ toast: tr('callFailed'), refreshConvId: call.conversationId });
    }
  }

  function handlePageHide() {
    pendingStart = null;
    if (!call) return;
    const signalType = call.state === 'OUTGOING_RINGING'
      ? 'CANCEL'
      : call.state === 'INCOMING_RINGING'
        ? 'REJECT'
        : 'END';
    sendSignal(call.conversationId, {
      type: signalType,
      callId: call.callId,
      sdp: null,
      candidate: null,
    });
    cleanupCall();
  }

  function handleStompDisconnected() {
    if (!call) return;
    if (call.state === 'OUTGOING_RINGING' || call.state === 'INCOMING_RINGING') {
      cleanupCall({ toast: tr('notConnected'), refreshConvId: call.conversationId });
    }
  }

  function clear() {
    hideChatToast(els.toast, clearTimer);
    cleanupCall();
  }

  function syncLanguage() {
    renderUi();
  }

  function retryRemotePlayback() {
    setPlayAudioPrompt(false);
    if (els.remoteAudio && typeof els.remoteAudio.play === 'function') {
      const res = els.remoteAudio.play();
      if (res && typeof res.catch === 'function') {
        res.catch(() => {
          if (call) setPlayAudioPrompt(true);
        });
      }
    }
    if (els.remoteVideo && !els.remoteVideo.hidden && typeof els.remoteVideo.play === 'function') {
      const res = els.remoteVideo.play();
      if (res && typeof res.catch === 'function') {
        res.catch(() => {});
      }
    }
  }

  els.playAudioBtn?.addEventListener('click', retryRemotePlayback);
  els.acceptVideoBtn?.addEventListener('click', () => void acceptIncoming({ video: true }));
  els.acceptAudioBtn?.addEventListener('click', () => void acceptIncoming({ video: false }));
  els.declineBtn?.addEventListener('click', () => hangup(null));
  els.muteBtn?.addEventListener('click', toggleMute);
  els.miniMuteBtn?.addEventListener('click', toggleMute);
  els.cameraBtn?.addEventListener('click', toggleCamera);
  els.flipBtn?.addEventListener('click', () => void flipCamera());
  els.minimizeBtn?.addEventListener('click', () => setMinimized(true));
  els.miniExpandBtn?.addEventListener('click', () => setMinimized(false));
  els.endBtn?.addEventListener('click', () => hangup('endedStatus'));
  els.miniEndBtn?.addEventListener('click', () => hangup('endedStatus'));
  doc?.addEventListener?.('keydown', handleKeydown, true);

  return {
    startCall,
    acceptIncoming,
    hangup,
    toggleMute,
    toggleCamera,
    flipCamera,
    setMinimized,
    handleCallEvent,
    handleErrorEvent,
    handleStompDisconnected,
    handlePageHide,
    syncLanguage,
    clear,
    hasActiveCall: () => Boolean(call),
    getCallSnapshot: () => (call ? {
      callId: call.callId,
      conversationId: call.conversationId,
      direction: call.direction,
      state: call.state,
      mediaType: call.mediaType,
      micMuted: call.micMuted,
      cameraMuted: call.cameraMuted,
      minimized: call.minimized,
      e2eeActive: call.e2eeStatus === 'active' && Boolean(call.e2ee?.keys),
      e2eeMode: call.e2eeStatus === 'active' ? call.e2ee?.mode || null : null,
      e2eeCode: call.e2eeStatus === 'active' ? call.e2ee?.sas || null : null,
    } : null),
  };
}

// NexaChat Call E2EE v1 (web-v1): ephemeral P-256 ECDH, HKDF-SHA256 directional
// keys, short authentication string and AES-256-GCM encoded-frame transforms.
// Pure ES module: no DOM access outside the optional WebRTC glue helpers.

export const CALL_E2EE_LABEL = 'nexachat-call-e2ee-v1';
export const CALL_E2EE_VERSION = 1;
export const CALL_E2EE_MODES = Object.freeze({
  WEB_V1: 'web-v1',
  ANDROID_V1: 'android-v1',
});
export const WEB_E2EE_MODES = Object.freeze([CALL_E2EE_MODES.WEB_V1]);
const KNOWN_MODES = new Set(Object.values(CALL_E2EE_MODES));

const FRAME_LABEL_BYTES = new TextEncoder().encode('nexachat-call-e2ee-frame-v1');
const FRAME_VERSION = 1;
const NONCE_BYTES = 12;
const PREFIX_BYTES = 4;
const TAG_BYTES = 16;
const KEY_BYTES = 32;
const P256_PUBLIC_BYTES = 65;
const P256_PUBLIC_CHARS = 87;
// Codec headers must stay readable on the wire so WebRTC's depacketizer and
// decoder can frame packets; they are authenticated as AAD but not encrypted.
// VP8: 10-byte uncompressed keyframe header (RFC 6386 9.1), 3-byte delta tag.
// Opus: 1-byte TOC (RFC 6716 3.1).
const VP8_INTRACODE_HEADER = 10;
const VP8_INTERFRAME_HEADER = 3;
const OPUS_PREFIX = 1;
const BASE64URL_RE = /^[A-Za-z0-9_-]+$/;
const SHA_256_BITS = 256;
const HKDF_KEYS_BITS = 512;
const SAS_BITS = 32;

const textEncoder = new TextEncoder();

function bytesToBase64Url(bytes) {
  let binary = '';
  for (let i = 0; i < bytes.length; i += 1) binary += String.fromCharCode(bytes[i]);
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/g, '');
}

function base64UrlToBytes(value) {
  if (typeof value !== 'string' || !value || !BASE64URL_RE.test(value)) return null;
  const padded = value.replace(/-/g, '+').replace(/_/g, '/') + '='.repeat((4 - (value.length % 4)) % 4);
  try {
    const binary = atob(padded);
    const bytes = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i += 1) bytes[i] = binary.charCodeAt(i);
    return bytes;
  } catch {
    return null;
  }
}

function utf8(value) {
  return textEncoder.encode(String(value));
}

function subtleOf(source) {
  const cryptoImpl = source?.crypto?.subtle ? source.crypto : source?.subtle ? source : null;
  return cryptoImpl && cryptoImpl.subtle ? cryptoImpl : null;
}

/** True when this browser/runtime can negotiate and run web-v1 encoded transforms. */
export function isCallE2eeSupported(win = globalThis) {
  const sender = win?.RTCRtpSender?.prototype;
  const receiver = win?.RTCRtpReceiver?.prototype;
  const cryptoObj = win?.crypto || globalThis.crypto;
  return Boolean(
    cryptoObj?.subtle
    && typeof cryptoObj.subtle.generateKey === 'function'
    && typeof cryptoObj.subtle.deriveBits === 'function'
    && typeof cryptoObj.subtle.encrypt === 'function'
    && sender && typeof sender.createEncodedStreams === 'function'
    && receiver && typeof receiver.createEncodedStreams === 'function',
  );
}

export function isValidCallPublicKey(value) {
  if (typeof value !== 'string' || value.length !== P256_PUBLIC_CHARS) return false;
  const bytes = base64UrlToBytes(value);
  return Boolean(bytes && bytes.length === P256_PUBLIC_BYTES && bytes[0] === 0x04);
}

/** Structurally validates an INVITE e2ee offer; returns null on any malformed field. */
export function parseCallE2eeOffer(raw) {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return null;
  if (raw.v !== CALL_E2EE_VERSION) return null;
  if (!Array.isArray(raw.modes) || raw.modes.length < 1 || raw.modes.length > 4) return null;
  const seen = new Set();
  const modes = [];
  for (const mode of raw.modes) {
    if (typeof mode !== 'string' || !KNOWN_MODES.has(mode) || seen.has(mode)) return null;
    seen.add(mode);
    modes.push(mode);
  }
  if (!isValidCallPublicKey(raw.pub)) return null;
  if (raw.required !== undefined && raw.required !== null && typeof raw.required !== 'boolean') return null;
  return { v: CALL_E2EE_VERSION, modes, pub: raw.pub, required: raw.required === true };
}

/** Structurally validates an ACCEPT e2ee answer; returns null on any malformed field. */
export function parseCallE2eeAccept(raw) {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return null;
  if (raw.v !== CALL_E2EE_VERSION) return null;
  if (typeof raw.mode !== 'string' || !KNOWN_MODES.has(raw.mode)) return null;
  if (!isValidCallPublicKey(raw.pub)) return null;
  return { v: CALL_E2EE_VERSION, mode: raw.mode, pub: raw.pub };
}

export function selectCallE2eeMode(offer, supportedModes = WEB_E2EE_MODES) {
  const supported = new Set(Array.isArray(supportedModes) ? supportedModes : []);
  if (!offer || !Array.isArray(offer.modes)) return null;
  for (const mode of offer.modes) {
    if (typeof mode === 'string' && supported.has(mode)) return mode;
  }
  return null;
}

/** Returns true when this client can accept the incoming E2EE offer at all. */
export function canAcceptCallE2ee(offer, supportedModes = WEB_E2EE_MODES) {
  return Boolean(parseCallE2eeOffer(offer) && selectCallE2eeMode(offer, supportedModes));
}

/** Generates an ephemeral per-call P-256 identity. Private key never leaves JS memory. */
export async function createCallE2eeIdentity(source = globalThis) {
  const cryptoImpl = subtleOf(source);
  if (!cryptoImpl) throw new Error('WebCrypto unavailable');
  const pair = await cryptoImpl.subtle.generateKey(
    { name: 'ECDH', namedCurve: 'P-256' },
    true,
    ['deriveBits'],
  );
  const raw = await cryptoImpl.subtle.exportKey('raw', pair.publicKey);
  const pubBytes = new Uint8Array(raw);
  if (pubBytes.length !== P256_PUBLIC_BYTES || pubBytes[0] !== 0x04) {
    throw new Error('Unexpected P-256 public key encoding');
  }
  return { privateKey: pair.privateKey, publicKey: pair.publicKey, pub: bytesToBase64Url(pubBytes) };
}

export function buildCallE2eeOffer(identity, { modes = WEB_E2EE_MODES, required = false } = {}) {
  if (!identity || !isValidCallPublicKey(identity.pub)) throw new Error('Call identity unavailable');
  const list = [...new Set(modes)].filter((mode) => KNOWN_MODES.has(mode));
  if (!list.length) throw new Error('No supported call E2EE modes');
  return { v: CALL_E2EE_VERSION, modes: list, pub: identity.pub, required: required === true };
}

/** Chooses a mutually supported mode and builds the ACCEPT e2ee answer, or null. */
export function buildCallE2eeAccept(identity, offer, { supportedModes = WEB_E2EE_MODES } = {}) {
  const parsed = parseCallE2eeOffer(offer);
  if (!parsed || !identity || !isValidCallPublicKey(identity.pub)) return null;
  const mode = selectCallE2eeMode(parsed, supportedModes);
  if (!mode) return null;
  return { v: CALL_E2EE_VERSION, mode, pub: identity.pub };
}

/**
 * Derives the 64-byte key material + SAS from an ECDH transcript.
 * localRole is 'a' for the caller / lower-sessionId group peer, 'b' otherwise.
 * Exported for deterministic cross-language vectors; production callers should
 * use deriveCallE2eeKeys so raw bytes are not kept around.
 */
export async function deriveRawCallE2eeKeys({
  source = globalThis,
  privateKey,
  localPub,
  peerPub,
  localRole,
  mode,
  scope,
}) {
  const cryptoImpl = subtleOf(source);
  if (!cryptoImpl) throw new Error('WebCrypto unavailable');
  if (localRole !== 'a' && localRole !== 'b') throw new Error('Invalid local role');
  if (typeof mode !== 'string' || !KNOWN_MODES.has(mode)) throw new Error('Unsupported call E2EE mode');
  if (typeof scope !== 'string' || !scope) throw new Error('Call E2EE scope required');
  if (!isValidCallPublicKey(localPub) || !isValidCallPublicKey(peerPub)) {
    throw new Error('Invalid call E2EE public key');
  }
  const peerBytes = base64UrlToBytes(peerPub);
  const peerKey = await cryptoImpl.subtle.importKey(
    'raw', peerBytes, { name: 'ECDH', namedCurve: 'P-256' }, false, [],
  );
  const shared = await cryptoImpl.subtle.deriveBits(
    { name: 'ECDH', public: peerKey }, privateKey, SHA_256_BITS,
  );
  const pubA = localRole === 'a' ? localPub : peerPub;
  const pubB = localRole === 'a' ? peerPub : localPub;
  const transcript = `${CALL_E2EE_LABEL}|${mode}|${scope}|a:${pubA}|b:${pubB}`;
  const hkdfKey = await cryptoImpl.subtle.importKey('raw', shared, 'HKDF', false, ['deriveBits']);
  const salt = utf8(CALL_E2EE_LABEL);
  const okm = new Uint8Array(await cryptoImpl.subtle.deriveBits(
    { name: 'HKDF', hash: 'SHA-256', salt, info: utf8(`${transcript}|keys`) }, hkdfKey, HKDF_KEYS_BITS,
  ));
  const sasBytes = new Uint8Array(await cryptoImpl.subtle.deriveBits(
    { name: 'HKDF', hash: 'SHA-256', salt, info: utf8(`${transcript}|sas`) }, hkdfKey, SAS_BITS,
  ));
  const keyAtoB = okm.slice(0, KEY_BYTES);
  const keyBtoA = okm.slice(KEY_BYTES, KEY_BYTES * 2);
  const sas = Array.from(sasBytes, (byte) => byte.toString(16).padStart(2, '0'))
    .join('').toUpperCase().replace(/^(.{4})(.{4})$/, '$1-$2');
  return { keyAtoB, keyBtoA, sas, transcript };
}

/** Imports directional AES-256-GCM keys for the local role. */
export async function deriveCallE2eeKeys(options) {
  const { source = globalThis, localRole } = options;
  const cryptoImpl = subtleOf(source);
  if (!cryptoImpl) throw new Error('WebCrypto unavailable');
  const raw = await deriveRawCallE2eeKeys(options);
  const sendRaw = localRole === 'a' ? raw.keyAtoB : raw.keyBtoA;
  const receiveRaw = localRole === 'a' ? raw.keyBtoA : raw.keyAtoB;
  const sendKey = await cryptoImpl.subtle.importKey(
    'raw', sendRaw, { name: 'AES-GCM' }, false, ['encrypt'],
  );
  const receiveKey = await cryptoImpl.subtle.importKey(
    'raw', receiveRaw, { name: 'AES-GCM' }, false, ['decrypt'],
  );
  sendRaw.fill(0);
  receiveRaw.fill(0);
  raw.keyAtoB.fill(0);
  raw.keyBtoA.fill(0);
  return { mode: options.mode, scope: options.scope, sas: raw.sas, transcript: raw.transcript, sendKey, receiveKey };
}

export function oneToOneCallE2eeScope(conversationId, callId) {
  return `1:1|${conversationId}|${callId}`;
}

export function groupCallE2eeScope(conversationId, sessionA, sessionB) {
  const [first, second] = [String(sessionA), String(sessionB)].sort();
  return `group|${conversationId}|${first}|${second}`;
}

function frameAad(kind, timestamp, prefix) {
  const kindByte = kind === 'video' ? 2 : 1;
  const aad = new Uint8Array(FRAME_LABEL_BYTES.length + 1 + 1 + 8 + 1 + prefix.length);
  aad.set(FRAME_LABEL_BYTES, 0);
  aad[FRAME_LABEL_BYTES.length] = 0;
  aad[FRAME_LABEL_BYTES.length + 1] = kindByte;
  const view = new DataView(aad.buffer);
  const raw = Number.isFinite(Number(timestamp)) ? Math.trunc(Number(timestamp)) : 0;
  view.setBigUint64(FRAME_LABEL_BYTES.length + 2, BigInt.asUintN(64, BigInt(raw)));
  const prefixOffset = FRAME_LABEL_BYTES.length + 10;
  aad[prefixOffset] = prefix.length;
  aad.set(prefix, prefixOffset + 1);
  return aad;
}

/** Codec header bytes left in the clear (and authenticated) for a frame. */
export function callE2eeFramePrefixLength(kind, frameType, mimeType = '') {
  if (kind === 'video') {
    if (mimeType && !/video\/vp8/i.test(String(mimeType))) {
      throw new Error('Unsupported call E2EE video codec');
    }
    return frameType === 'key' ? VP8_INTRACODE_HEADER : VP8_INTERFRAME_HEADER;
  }
  return OPUS_PREFIX;
}

function toArrayBuffer(data) {
  if (data instanceof ArrayBuffer) return data;
  if (ArrayBuffer.isView(data)) {
    return data.buffer.slice(data.byteOffset, data.byteOffset + data.byteLength);
  }
  return new ArrayBuffer(0);
}

export function emptyCallE2eeFrame(data) {
  return data && data.byteLength === 0;
}

/**
 * Per-track frame cryptor. States:
 * - locked: drops both directions (negotiating or wrong-key safety)
 * - active: encrypts outgoing / authenticates+decrypts incoming, drops on failure
 * - passthrough: legacy peer fallback, frames pass untouched
 */
export class CallFrameCipher {
  constructor({
    source = globalThis,
    kind = 'audio',
    state = 'locked',
    sendKey = null,
    receiveKey = null,
    prefix = null,
    onError = null,
  } = {}) {
    const cryptoImpl = subtleOf(source);
    if (!cryptoImpl) throw new Error('WebCrypto unavailable');
    this.crypto = cryptoImpl;
    this.kind = kind === 'video' ? 'video' : 'audio';
    this.state = state;
    this.sendKey = sendKey;
    this.receiveKey = receiveKey;
    this.counter = 0n;
    this.onError = typeof onError === 'function' ? onError : null;
    this.prefix = prefix ? new Uint8Array(prefix) : null;
    if (this.prefix && this.prefix.length !== PREFIX_BYTES) throw new Error('Invalid nonce prefix');
    if (!this.prefix) {
      // 3 random bytes + kind marker: audio and video senders sharing one leg
      // key can never collide on the same nonce counter stream.
      this.prefix = new Uint8Array(PREFIX_BYTES);
      this.crypto.getRandomValues(this.prefix.subarray(0, PREFIX_BYTES - 1));
      this.prefix[PREFIX_BYTES - 1] = this.kind === 'video' ? 2 : 1;
    }
    if (state === 'active' && (!sendKey || !receiveKey)) {
      throw new Error('Active call cipher requires both directional keys');
    }
  }

  unlock({ sendKey, receiveKey }) {
    if (!sendKey || !receiveKey) throw new Error('Missing directional keys');
    this.sendKey = sendKey;
    this.receiveKey = receiveKey;
    this.state = 'active';
  }

  fallback() {
    this.state = 'passthrough';
    this.sendKey = null;
    this.receiveKey = null;
  }

  lock() {
    this.state = 'locked';
    this.sendKey = null;
    this.receiveKey = null;
  }

  isActive() {
    return this.state === 'active';
  }

  nextNonce() {
    if (this.counter >= 0xffffffffffffffffn) throw new Error('Nonce space exhausted');
    const nonce = new Uint8Array(NONCE_BYTES);
    nonce.set(this.prefix, 0);
    new DataView(nonce.buffer).setBigUint64(PREFIX_BYTES, this.counter);
    this.counter += 1n;
    return nonce;
  }

  fail(cause) {
    if (this.onError) {
      try { this.onError(cause); } catch { /* status callback must not break media */ }
    }
  }

  /** Returns encrypted ArrayBuffer, pass-through ArrayBuffer, or null to drop. */
  async encrypt(data, meta = {}) {
    if (this.state === 'locked') return null;
    if (this.state === 'passthrough') return toArrayBuffer(data);
    try {
      const input = toArrayBuffer(data);
      if (input.byteLength === 0) return input;
      const prefixLen = callE2eeFramePrefixLength(this.kind, meta.frameType, meta.mimeType);
      if (input.byteLength < prefixLen) return null;
      const prefix = new Uint8Array(input, 0, prefixLen);
      const body = new Uint8Array(input, prefixLen);
      const nonce = this.nextNonce();
      const aad = frameAad(this.kind, meta.timestamp, prefix);
      const ciphertext = await this.crypto.subtle.encrypt(
        { name: 'AES-GCM', iv: nonce, additionalData: aad, tagLength: 128 },
        this.sendKey,
        body,
      );
      // prefix (plaintext, authenticated) || version || nonce || ciphertext+tag
      const out = new Uint8Array(prefixLen + 1 + NONCE_BYTES + ciphertext.byteLength);
      out.set(prefix, 0);
      out[prefixLen] = FRAME_VERSION;
      out.set(nonce, prefixLen + 1);
      out.set(new Uint8Array(ciphertext), prefixLen + 1 + NONCE_BYTES);
      return out.buffer;
    } catch (error) {
      this.fail(error);
      return null;
    }
  }

  /** Returns plaintext ArrayBuffer, pass-through ArrayBuffer, or null to drop. */
  async decrypt(data, meta = {}) {
    if (this.state === 'locked') return null;
    if (this.state === 'passthrough') return toArrayBuffer(data);
    try {
      const input = toArrayBuffer(data);
      if (input.byteLength === 0) return input;
      const prefixLen = callE2eeFramePrefixLength(this.kind, meta.frameType, meta.mimeType);
      if (input.byteLength < prefixLen + 1 + NONCE_BYTES + TAG_BYTES) return null;
      const wire = new Uint8Array(input);
      if (wire[prefixLen] !== FRAME_VERSION) return null;
      const prefix = wire.slice(0, prefixLen);
      const nonce = wire.slice(prefixLen + 1, prefixLen + 1 + NONCE_BYTES);
      const ciphertext = wire.slice(prefixLen + 1 + NONCE_BYTES);
      const aad = frameAad(this.kind, meta.timestamp, prefix);
      const body = await this.crypto.subtle.decrypt(
        { name: 'AES-GCM', iv: nonce, additionalData: aad, tagLength: 128 },
        this.receiveKey,
        ciphertext,
      );
      const out = new Uint8Array(prefixLen + body.byteLength);
      out.set(prefix, 0);
      out.set(new Uint8Array(body), prefixLen);
      return out.buffer;
    } catch (error) {
      this.fail(error);
      return null;
    }
  }
}

function createCallFrameCipher(options) {
  return new CallFrameCipher(options);
}

/**
 * Restricts every transceiver to the codecs whose frame headers web-v1 knows
 * how to authenticate: VP8 (+ RTX) for video and Opus for audio. Must run
 * before createOffer/createAnswer; throws so callers can fail closed.
 */
export function preferCallE2eeCodecs(pc, win = globalThis) {
  if (!pc || typeof pc.getTransceivers !== 'function') throw new Error('Transceivers unavailable');
  const getCapabilities = win?.RTCRtpSender?.getCapabilities;
  if (typeof getCapabilities !== 'function') throw new Error('Codec capabilities unavailable');
  const cache = new Map();
  function codecsFor(kind) {
    if (cache.has(kind)) return cache.get(kind);
    const caps = getCapabilities.call(win.RTCRtpSender, kind)?.codecs || [];
    const wanted = kind === 'video' ? 'video/vp8' : 'audio/opus';
    const index = caps.findIndex((codec) => String(codec?.mimeType || '').toLowerCase() === wanted);
    if (index < 0) throw new Error(`Required ${wanted} codec unavailable`);
    const chosen = [caps[index]];
    if (kind === 'video') {
      const rtx = caps.slice(index + 1).find((codec) => String(codec?.mimeType || '').toLowerCase() === 'video/rtx');
      if (rtx) chosen.push(rtx);
    }
    cache.set(kind, chosen);
    return chosen;
  }
  let applied = 0;
  for (const transceiver of pc.getTransceivers() || []) {
    if (!transceiver || typeof transceiver.setCodecPreferences !== 'function') {
      throw new Error('Codec preference API unavailable');
    }
    const kind = transceiver.receiver?.track?.kind || transceiver.sender?.track?.kind;
    if (kind !== 'audio' && kind !== 'video') continue;
    transceiver.setCodecPreferences(codecsFor(kind));
    applied += 1;
  }
  if (!applied) throw new Error('No transceivers to secure');
  return true;
}

/**
 * Wires one CallFrameCipher into an RTCRtpSender (encrypt) or RTCRtpReceiver
 * (decrypt) via createEncodedStreams. Throws if the endpoint cannot create
 * encoded streams or was already bound, so callers fail closed instead of
 * sending plaintext.
 */
export function attachCallE2eeStream(win, endpoint, cipher, role) {
  if (!endpoint || typeof endpoint.createEncodedStreams !== 'function') {
    throw new Error('Encoded transform unavailable');
  }
  if (role !== 'encrypt' && role !== 'decrypt') throw new Error('Invalid transform role');
  const streams = endpoint.createEncodedStreams();
  if (!streams?.readable || !streams?.writable) throw new Error('Encoded streams unavailable');
  const TransformStreamImpl = win?.TransformStream || globalThis.TransformStream;
  if (typeof TransformStreamImpl !== 'function') throw new Error('TransformStream unavailable');
  const transform = new TransformStreamImpl({
    async transform(frame, controller) {
      if (!frame || !frame.data) return;
      let metadata = null;
      try { metadata = typeof frame.getMetadata === 'function' ? frame.getMetadata() : null; } catch { /* optional */ }
      const meta = {
        kind: cipher.kind,
        timestamp: frame.timestamp,
        frameType: frame.type,
        mimeType: metadata?.mimeType || '',
      };
      const out = role === 'encrypt' ? await cipher.encrypt(frame.data, meta) : await cipher.decrypt(frame.data, meta);
      if (out === null) return;
      frame.data = out;
      controller.enqueue(frame);
    },
  });
  streams.readable.pipeThrough(transform).pipeTo(streams.writable).catch(() => {});
  return cipher;
}

/** Creates an active 1:1 web-v1 cipher for one track kind from derived keys. */
export function createWebCallFrameCipher(keys, kind, options = {}) {
  return createCallFrameCipher({ ...options, kind, state: 'active', sendKey: keys.sendKey, receiveKey: keys.receiveKey });
}

/** Creates a locked cipher used while a group-call peer handshake is in flight. */
export function createLockedCallFrameCipher(kind, options = {}) {
  return createCallFrameCipher({ ...options, kind, state: 'locked' });
}

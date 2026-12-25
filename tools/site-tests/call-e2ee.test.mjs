import test from 'node:test';
import assert from 'node:assert/strict';
import {
  CALL_E2EE_LABEL,
  CALL_E2EE_MODES,
  CallFrameCipher,
  WEB_E2EE_MODES,
  attachCallE2eeStream,
  buildCallE2eeAccept,
  buildCallE2eeOffer,
  callE2eeFramePrefixLength,
  canAcceptCallE2ee,
  createCallE2eeIdentity,
  createLockedCallFrameCipher,
  createWebCallFrameCipher,
  deriveCallE2eeKeys,
  deriveRawCallE2eeKeys,
  groupCallE2eeScope,
  isCallE2eeSupported,
  isValidCallPublicKey,
  oneToOneCallE2eeScope,
  parseCallE2eeAccept,
  parseCallE2eeOffer,
  preferCallE2eeCodecs,
  selectCallE2eeMode,
} from '../../site/social/call-e2ee.js';

const bytes = (text) => new TextEncoder().encode(text);
const hex = (buffer) => Buffer.from(buffer).toString('hex');
const VP8_KEY_HEADER = new Uint8Array([0xd0, 0x12, 0x00, 0x9d, 0x01, 0x2a, 0x40, 0x01, 0xf0, 0x00]);
const VP8_DELTA_PREFIX_FOR_TEST = 3;

const JWK_A = {
  key_ops: ['deriveBits'], ext: true, kty: 'EC', crv: 'P-256',
  x: 'H6ae4vx4RFko3fC23xNNWA5C1TwrCCY31492JzZRMPE',
  y: 'RP00IW0WJqj0-RndGp6WwICKEZFS-6Pof0D8pqtM-_4',
  d: '1QAW245brEZrOvtyinfxIcIwPuz7jqd_Gt8iMr4aACw',
};
const JWK_B = {
  key_ops: ['deriveBits'], ext: true, kty: 'EC', crv: 'P-256',
  x: '1LK2PdxA9_7PvT-qql9aLwJm54wAbIJocVleBmoxbbQ',
  y: 'rLXXeZADGFkm7VGZYJ3AIHCgl7-6nwubGgtYp9GM4c8',
  d: 'J5y0bLQtaGwRVLcPO8boyVqEgJxA3pa5r-IfDBAA79E',
};
const A_PUB = 'BB-mnuL8eERZKN3wtt8TTVgOQtU8KwgmN9ePdic2UTDxRP00IW0WJqj0-RndGp6WwICKEZFS-6Pof0D8pqtM-_4';
const B_PUB = 'BNSytj3cQPf-z70_qqpfWi8CZueMAGyCaHFZXgZqMW20rLXXeZADGFkm7VGZYJ3AIHCgl7-6nwubGgtYp9GM4c8';
const VECTOR_SCOPE = '1:1|11111111-1111-4111-8111-111111111111|22222222-2222-4222-8222-222222222222';

test('isCallE2eeSupported requires WebCrypto and both encoded-stream endpoints', () => {
  assert.equal(isCallE2eeSupported({}), false);
  assert.equal(isCallE2eeSupported(globalThis), false);
  const sender = { createEncodedStreams() {} };
  const receiver = { createEncodedStreams() {} };
  const win = {
    crypto: globalThis.crypto,
    RTCRtpSender: { prototype: sender },
    RTCRtpReceiver: { prototype: receiver },
  };
  assert.equal(isCallE2eeSupported(win), true);
  assert.equal(isCallE2eeSupported({ ...win, RTCRtpSender: { prototype: {} } }), false);
  assert.equal(isCallE2eeSupported({ ...win, RTCRtpReceiver: { prototype: {} } }), false);
  assert.equal(isCallE2eeSupported({ ...win, crypto: {} }), false);
});

test('offer/accept shape validation rejects malformed, unknown and non-P256 values', async () => {
  const id = await createCallE2eeIdentity(globalThis);
  const offer = buildCallE2eeOffer(id, { required: true });
  assert.deepEqual(offer, { v: 1, modes: ['web-v1'], pub: id.pub, required: true });
  assert.deepEqual(parseCallE2eeOffer(offer), offer);
  assert.equal(parseCallE2eeOffer({ ...offer, required: undefined }).required, false);
  assert.equal(parseCallE2eeOffer(null), null);
  assert.equal(parseCallE2eeOffer({ ...offer, v: 2 }), null);
  assert.equal(parseCallE2eeOffer({ ...offer, v: '1' }), null);
  assert.equal(parseCallE2eeOffer({ ...offer, modes: [] }), null);
  assert.equal(parseCallE2eeOffer({ ...offer, modes: ['web-v1', 'web-v1'] }), null);
  assert.equal(parseCallE2eeOffer({ ...offer, modes: ['web-v2'] }), null);
  assert.equal(parseCallE2eeOffer({ ...offer, modes: ['web-v1', 'android-v1', 'web-v1'] }), null);
  assert.equal(parseCallE2eeOffer({ ...offer, modes: ['web-v1', 'android-v1', 'web-v1', 'x', 'y'] }), null);
  assert.equal(parseCallE2eeOffer({ ...offer, required: 'yes' }), null);
  assert.equal(parseCallE2eeOffer({ ...offer, pub: id.pub.slice(0, -1) }), null);
  assert.equal(parseCallE2eeOffer({ ...offer, pub: 'A'.repeat(87) }), null, 'must start with 0x04 and be canonical');
  assert.equal(parseCallE2eeOffer({ ...offer, pub: `${id.pub.slice(0, -1)}!` }), null);
  assert.deepEqual(
    parseCallE2eeOffer({ v: 1, modes: ['android-v1'], pub: A_PUB, required: false }),
    { v: 1, modes: ['android-v1'], pub: A_PUB, required: false },
  );
});

test('known test public keys are valid uncompressed P-256 points', () => {
  assert.equal(isValidCallPublicKey(A_PUB), true);
  assert.equal(isValidCallPublicKey(B_PUB), true);
  assert.equal(isValidCallPublicKey(''), false);
  assert.equal(isValidCallPublicKey(null), false);
});

test('mode negotiation only accepts a mode this client actually implements', () => {
  const androidOnly = { v: 1, modes: ['android-v1'], pub: A_PUB, required: false };
  const both = { v: 1, modes: ['android-v1', 'web-v1'], pub: A_PUB, required: false };
  assert.equal(selectCallE2eeMode(androidOnly, WEB_E2EE_MODES), null);
  assert.equal(selectCallE2eeMode(both, WEB_E2EE_MODES), 'web-v1');
  assert.equal(canAcceptCallE2ee(androidOnly), false);
  assert.equal(canAcceptCallE2ee(both), true);
  assert.equal(canAcceptCallE2ee(null), false);
  const identity = { privateKey: null, pub: B_PUB };
  assert.equal(buildCallE2eeAccept(identity, androidOnly), null);
  assert.deepEqual(buildCallE2eeAccept(identity, both), { v: 1, mode: 'web-v1', pub: B_PUB });
  assert.deepEqual(parseCallE2eeAccept({ v: 1, mode: 'web-v1', pub: B_PUB }), { v: 1, mode: 'web-v1', pub: B_PUB });
  assert.equal(parseCallE2eeAccept({ v: 1, mode: 'web-v2', pub: B_PUB }), null);
  assert.equal(parseCallE2eeAccept({ v: 1, mode: 'web-v1', pub: 'bad' }), null);
  assert.equal(parseCallE2eeAccept({ v: 1, mode: 'web-v1', pub: B_PUB, modes: ['web-v1'] }).modes, undefined);
});

test('fixed cross-language vector: ECDH + HKDF keys and SAS match pinned values', async () => {
  const privateA = await crypto.subtle.importKey('jwk', JWK_A, { name: 'ECDH', namedCurve: 'P-256' }, false, ['deriveBits']);
  const privateB = await crypto.subtle.importKey('jwk', JWK_B, { name: 'ECDH', namedCurve: 'P-256' }, false, ['deriveBits']);
  const rawA = await deriveRawCallE2eeKeys({
    source: globalThis, privateKey: privateA, localPub: A_PUB, peerPub: B_PUB,
    localRole: 'a', mode: 'web-v1', scope: VECTOR_SCOPE,
  });
  const rawB = await deriveRawCallE2eeKeys({
    source: globalThis, privateKey: privateB, localPub: B_PUB, peerPub: A_PUB,
    localRole: 'b', mode: 'web-v1', scope: VECTOR_SCOPE,
  });
  const expectedSas = 'F609-E467';
  const expectedAtoB = '298204a7ea7784659d31a8eadd8f0583361c496b8b76c8ecf370ee96fd016e4b';
  const expectedBtoA = '91409f21fd8b13bc6cc64789478c19625c9b2055711d2fa2bae5cd9a6b97e573';
  for (const raw of [rawA, rawB]) {
    assert.equal(raw.sas, expectedSas);
    assert.equal(hex(raw.keyAtoB), expectedAtoB);
    assert.equal(hex(raw.keyBtoA), expectedBtoA);
    assert.equal(
      raw.transcript,
      `${CALL_E2EE_LABEL}|web-v1|${VECTOR_SCOPE}|a:${A_PUB}|b:${B_PUB}`,
    );
  }
  // Role ordering binds keys to caller/callee, not to local key order.
  const wrongRole = await deriveRawCallE2eeKeys({
    source: globalThis, privateKey: privateB, localPub: B_PUB, peerPub: A_PUB,
    localRole: 'a', mode: 'web-v1', scope: VECTOR_SCOPE,
  });
  assert.notEqual(wrongRole.sas, expectedSas);
  assert.notEqual(hex(wrongRole.keyAtoB), expectedAtoB);
});

test('per-call ephemeral identities produce identical SAS and interoperable keys on both ends', async () => {
  const caller = await createCallE2eeIdentity(globalThis);
  const callee = await createCallE2eeIdentity(globalThis);
  const callerKeys = await deriveCallE2eeKeys({
    source: globalThis, privateKey: caller.privateKey, localPub: caller.pub, peerPub: callee.pub,
    localRole: 'a', mode: 'web-v1', scope: oneToOneCallE2eeScope('conv-1', 'call-1'),
  });
  const calleeKeys = await deriveCallE2eeKeys({
    source: globalThis, privateKey: callee.privateKey, localPub: callee.pub, peerPub: caller.pub,
    localRole: 'b', mode: 'web-v1', scope: oneToOneCallE2eeScope('conv-1', 'call-1'),
  });
  assert.match(callerKeys.sas, /^[0-9A-F]{4}-[0-9A-F]{4}$/);
  assert.equal(callerKeys.sas, calleeKeys.sas);

  const callerVideo = createWebCallFrameCipher(callerKeys, 'video');
  const calleeVideo = createWebCallFrameCipher(calleeKeys, 'video');
  const videoFrame = bytes('encoded-video-frame');
  const encrypted = await callerVideo.encrypt(videoFrame, { timestamp: 90000 });
  assert.ok(encrypted);
  assert.equal(new Uint8Array(encrypted)[3], 1, 'delta video frames keep a 3-byte header before the version');
  const decrypted = await calleeVideo.decrypt(encrypted, { timestamp: 90000 });
  assert.deepEqual(new Uint8Array(decrypted), videoFrame);

  // Reverse direction uses the opposite key.
  const calleeAudio = createWebCallFrameCipher(calleeKeys, 'audio');
  const callerAudio = createWebCallFrameCipher(callerKeys, 'audio');
  const audioFrame = bytes('opus-frame');
  const back = await calleeAudio.encrypt(audioFrame, { timestamp: 960 });
  assert.deepEqual(new Uint8Array(await callerAudio.decrypt(back, { timestamp: 960 })), audioFrame);
  // A caller-encrypted frame cannot be reflected back by the caller's own decrypt cipher.
  assert.equal(await callerVideo.decrypt(encrypted, { timestamp: 90000 }), null);
});

test('keys are bound to mode, scope, callId and peer ephemeral key', async () => {
  const caller = await createCallE2eeIdentity(globalThis);
  const callee = await createCallE2eeIdentity(globalThis);
  const base = {
    source: globalThis, privateKey: caller.privateKey, localPub: caller.pub,
    peerPub: callee.pub, localRole: 'a', mode: 'web-v1',
    scope: oneToOneCallE2eeScope('conv-1', 'call-1'),
  };
  const reference = await deriveRawCallE2eeKeys(base);
  for (const changed of [
    { scope: oneToOneCallE2eeScope('conv-1', 'call-2') },
    { scope: oneToOneCallE2eeScope('conv-2', 'call-1') },
    { mode: 'android-v1' },
  ]) {
    const other = await deriveRawCallE2eeKeys({ ...base, ...changed });
    assert.notEqual(other.sas, reference.sas);
    assert.notEqual(hex(other.keyAtoB), hex(reference.keyAtoB));
    assert.notEqual(hex(other.keyBtoA), hex(reference.keyBtoA));
  }
  const third = await createCallE2eeIdentity(globalThis);
  const otherPeer = await deriveRawCallE2eeKeys({ ...base, peerPub: third.pub });
  assert.notEqual(otherPeer.sas, reference.sas);
});

test('group scope sorts session ids so both peers derive the same transcript', async () => {
  const first = await createCallE2eeIdentity(globalThis);
  const second = await createCallE2eeIdentity(globalThis);
  const scopeA = groupCallE2eeScope('room-1', 'peer-b', 'peer-a');
  const scopeB = groupCallE2eeScope('room-1', 'peer-a', 'peer-b');
  assert.equal(scopeA, 'group|room-1|peer-a|peer-b');
  assert.equal(scopeA, scopeB);
  const low = await deriveCallE2eeKeys({
    source: globalThis, privateKey: first.privateKey, localPub: first.pub, peerPub: second.pub,
    localRole: 'a', mode: 'web-v1', scope: scopeA,
  });
  const high = await deriveCallE2eeKeys({
    source: globalThis, privateKey: second.privateKey, localPub: second.pub, peerPub: first.pub,
    localRole: 'b', mode: 'web-v1', scope: scopeB,
  });
  assert.equal(low.sas, high.sas);
  const f1 = createWebCallFrameCipher(low, 'video');
  const f2 = createWebCallFrameCipher(high, 'video');
  const frame = bytes('group-frame');
  assert.deepEqual(new Uint8Array(await f2.decrypt(await f1.encrypt(frame, { timestamp: 1 }), { timestamp: 1 })), frame);
});

test('frame cipher keeps the codec header, encrypts the body, and authenticates both', async () => {
  const caller = await createCallE2eeIdentity(globalThis);
  const callee = await createCallE2eeIdentity(globalThis);
  const keysA = await deriveCallE2eeKeys({
    source: globalThis, privateKey: caller.privateKey, localPub: caller.pub, peerPub: callee.pub,
    localRole: 'a', mode: 'web-v1', scope: oneToOneCallE2eeScope('conv-1', 'call-vec'),
  });
  const keysB = await deriveCallE2eeKeys({
    source: globalThis, privateKey: callee.privateKey, localPub: callee.pub, peerPub: caller.pub,
    localRole: 'b', mode: 'web-v1', scope: oneToOneCallE2eeScope('conv-1', 'call-vec'),
  });
  const sender = createWebCallFrameCipher(keysA, 'video', { prefix: new Uint8Array([1, 2, 3, 4]) });
  const receiver = createWebCallFrameCipher(keysB, 'video');
  const header = new Uint8Array([0xd0, 0x12, 0x00, 0x9d, 0x01, 0x2a, 0x40, 0x01, 0xf0, 0x00]);
  const payload = bytes('video payload '.repeat(40));
  const plaintext = new Uint8Array(header.length + payload.length);
  plaintext.set(header, 0);
  plaintext.set(payload, header.length);
  const meta = { timestamp: 123456, frameType: 'key', mimeType: 'video/VP8' };
  const one = new Uint8Array(await sender.encrypt(plaintext, meta));
  const two = new Uint8Array(await sender.encrypt(plaintext, meta));
  assert.equal(one.length, 10 + 1 + 12 + payload.length + 16);
  assert.deepEqual([...one.slice(0, 10)], [...header], 'VP8 keyframe header stays in place for framing');
  assert.equal(one[10], 1);
  assert.deepEqual([...one.slice(11, 15)], [1, 2, 3, 4]);
  assert.equal(Buffer.from(one.slice(15, 23)).readBigUInt64BE(0), 0n);
  assert.equal(Buffer.from(two.slice(15, 23)).readBigUInt64BE(0), 1n);
  assert.notDeepEqual(one, two);
  assert.equal(hex(one.slice(10)).includes(Buffer.from(payload).toString('hex')), false, 'media payload must not appear on the wire');

  assert.deepEqual(new Uint8Array(await receiver.decrypt(one.buffer, meta)), plaintext);
  assert.deepEqual(new Uint8Array(await receiver.decrypt(two.buffer, meta)), plaintext);

  // Wrong timestamp, frame type, codec, or media kind changes AAD/layout -> drop.
  assert.equal(await receiver.decrypt(one.buffer, { ...meta, timestamp: 123457 }), null);
  assert.equal(await receiver.decrypt(one.buffer, { ...meta, timestamp: 0 }), null);
  assert.equal(await receiver.decrypt(one.buffer, { ...meta, frameType: 'delta' }), null);
  assert.equal(await receiver.decrypt(one.buffer, { ...meta, mimeType: 'video/H264' }), null);
  const audioReceiver = createWebCallFrameCipher(keysB, 'audio');
  assert.equal(await audioReceiver.decrypt(one.buffer, meta), null);

  // Any tampered byte (including the authenticated header), truncation, wrong version or key drops.
  for (const index of [0, 5, 9, 10, 11, 23, 24, one.length - 1, Math.floor(one.length / 2)]) {
    const tampered = one.slice();
    tampered[index] ^= 0x01;
    assert.equal(await receiver.decrypt(tampered.buffer, meta), null, `tamper at byte ${index} must drop`);
  }
  assert.equal(await receiver.decrypt(one.slice(0, 40).buffer, meta), null);
  assert.equal((await receiver.decrypt(new ArrayBuffer(0), meta))?.byteLength, 0, 'empty DTX frame passes through');
  const wrong = createWebCallFrameCipher(keysA, 'video');
  assert.equal(await wrong.decrypt(one.buffer, meta), null, 'direction keys are not interchangeable');
  const delta = new Uint8Array(await sender.encrypt(plaintext.slice(3), { ...meta, frameType: 'delta' }));
  assert.equal(delta.length, 3 + 1 + 12 + (plaintext.length - 3 - 3) + 16);
  assert.deepEqual(new Uint8Array(await receiver.decrypt(delta.buffer, { ...meta, frameType: 'delta' })), plaintext.slice(3));

  const empty = await sender.encrypt(new Uint8Array(0), meta);
  assert.equal(empty.byteLength, 0, 'empty frame stays empty');
  assert.equal(await sender.encrypt(header.slice(0, 5), meta), null, 'frames shorter than the codec header are dropped');
  assert.equal(callE2eeFramePrefixLength('video', 'key', 'video/VP8'), 10);
  assert.equal(callE2eeFramePrefixLength('video', 'delta', 'video/VP8'), 3);
  assert.equal(callE2eeFramePrefixLength('audio', undefined, 'audio/opus'), 1);
  assert.throws(() => callE2eeFramePrefixLength('video', 'key', 'video/H264'), /Unsupported/);
});

test('frame cipher state machine: locked drops, passthrough is legacy-only, unlock is fail-closed', async () => {
  const caller = await createCallE2eeIdentity(globalThis);
  const callee = await createCallE2eeIdentity(globalThis);
  const keysA = await deriveCallE2eeKeys({
    source: globalThis, privateKey: caller.privateKey, localPub: caller.pub, peerPub: callee.pub,
    localRole: 'a', mode: 'web-v1', scope: oneToOneCallE2eeScope('conv-1', 'call-state'),
  });
  const keysB = await deriveCallE2eeKeys({
    source: globalThis, privateKey: callee.privateKey, localPub: callee.pub, peerPub: caller.pub,
    localRole: 'b', mode: 'web-v1', scope: oneToOneCallE2eeScope('conv-1', 'call-state'),
  });
  const locked = createLockedCallFrameCipher('audio');
  const meta = { timestamp: 42 };
  assert.equal(await locked.encrypt(bytes('x'), meta), null);
  assert.equal(await locked.decrypt(bytes('x'), meta), null);
  assert.equal(await locked.encrypt(new Uint8Array(0), meta), null, 'locked drops even empty frames');
  locked.unlock({ sendKey: keysA.sendKey, receiveKey: keysA.receiveKey });
  assert.equal(locked.isActive(), true);
  const wire = await locked.encrypt(bytes('secret'), meta);
  assert.ok(wire);
  const peer = createWebCallFrameCipher(keysB, 'audio');
  assert.deepEqual(new Uint8Array(await peer.decrypt(wire, meta)), bytes('secret'));

  const fallback = createLockedCallFrameCipher('audio');
  fallback.fallback();
  assert.equal(fallback.isActive(), false);
  const rawFrame = new Uint8Array([9, 8, 7, 6]);
  assert.deepEqual(new Uint8Array(await fallback.encrypt(rawFrame, meta)), rawFrame);
  assert.deepEqual(new Uint8Array(await fallback.decrypt(rawFrame, meta)), rawFrame);

  const noKeys = new CallFrameCipher({ source: globalThis, kind: 'video', state: 'active', sendKey: keysA.sendKey, receiveKey: keysA.receiveKey });
  noKeys.lock();
  assert.equal(await noKeys.encrypt(rawFrame, meta), null);
  assert.throws(() => new CallFrameCipher({ source: globalThis, kind: 'video', state: 'active', sendKey: keysA.sendKey }), /directional keys/);
  const errors = [];
  const failing = createWebCallFrameCipher(keysA, 'video', { onError: (error) => errors.push(error) });
  assert.equal(await failing.decrypt(new Uint8Array([1, 2, 3]).buffer, meta), null);
  assert.equal(errors.length, 0, 'short frames are rejected before cryptography');
  const malformed = new Uint8Array(40);
  malformed[VP8_DELTA_PREFIX_FOR_TEST] = 1;
  assert.equal(await failing.decrypt(malformed.buffer, meta), null);
  assert.equal(errors.length, 1, 'authentication failures notify the status callback');
});

class FakePipeEndpoint {
  constructor() {
    this.received = [];
    const endpoint = this;
    this.readable = new ReadableStream({
      start(controller) {
        endpoint.sourceController = controller;
      },
    });
    this.writable = new WritableStream({
      write(chunk) {
        endpoint.received.push(chunk);
      },
    });
  }

  createEncodedStreams() {
    return { readable: this.readable, writable: this.writable };
  }
}

test('attachCallE2eeStream encrypts/sends on sender and decrypts/drops on receiver', async () => {
  const caller = await createCallE2eeIdentity(globalThis);
  const callee = await createCallE2eeIdentity(globalThis);
  const scope = oneToOneCallE2eeScope('conv-1', 'call-stream');
  const keysA = await deriveCallE2eeKeys({
    source: globalThis, privateKey: caller.privateKey, localPub: caller.pub, peerPub: callee.pub,
    localRole: 'a', mode: 'web-v1', scope,
  });
  const keysB = await deriveCallE2eeKeys({
    source: globalThis, privateKey: callee.privateKey, localPub: callee.pub, peerPub: caller.pub,
    localRole: 'b', mode: 'web-v1', scope,
  });
  const senderCipher = createWebCallFrameCipher(keysA, 'video');
  const receiverCipher = createWebCallFrameCipher(keysB, 'video');
  const sender = new FakePipeEndpoint();
  const receiver = new FakePipeEndpoint();
  attachCallE2eeStream(globalThis, sender, senderCipher, 'encrypt');
  attachCallE2eeStream(globalThis, receiver, receiverCipher, 'decrypt');

  const body = new Uint8Array(bytes('frame-one'));
  const plaintext = new Uint8Array(VP8_KEY_HEADER.length + body.length);
  plaintext.set(VP8_KEY_HEADER, 0);
  plaintext.set(body, VP8_KEY_HEADER.length);
  const encodedFrame = (data, timestamp, type = 'key') => ({
    data, timestamp, type, getMetadata: () => ({ mimeType: 'video/VP8' }),
  });
  sender.sourceController.enqueue(encodedFrame(plaintext.buffer.slice(0), 1000));
  await new Promise((resolve) => setTimeout(resolve, 30));
  assert.equal(sender.received.length, 1);
  const wire = new Uint8Array(sender.received[0].data);
  assert.deepEqual([...wire.slice(0, 10)], [...VP8_KEY_HEADER]);
  assert.equal(wire[10], 1);
  assert.notDeepEqual(Array.from(wire.slice(10)), Array.from(plaintext.slice(10)));

  receiver.sourceController.enqueue(encodedFrame(sender.received[0].data.slice(0), 1000));
  await new Promise((resolve) => setTimeout(resolve, 30));
  assert.equal(receiver.received.length, 1);
  assert.deepEqual(new Uint8Array(receiver.received[0].data), plaintext);

  // Tampered inbound frame is dropped (not enqueued) and pipeline stays alive.
  const tampered = wire.slice();
  tampered[tampered.length - 1] ^= 0xff;
  receiver.sourceController.enqueue(encodedFrame(tampered.buffer, 1000));
  receiver.sourceController.enqueue(encodedFrame(sender.received[0].data.slice(0), 1001));
  await new Promise((resolve) => setTimeout(resolve, 30));
  // The timestamp 1001 frame is valid ciphertext for timestamp 1000 -> dropped too (AAD mismatch).
  assert.equal(receiver.received.length, 1);
});

test('attachCallE2eeStream throws when encoded streams are unavailable or role is invalid', () => {
  assert.throws(() => attachCallE2eeStream(globalThis, {}, createLockedCallFrameCipher('audio'), 'encrypt'), /Encoded transform/);
  const endpoint = { createEncodedStreams: () => ({ readable: new ReadableStream(), writable: new WritableStream() }) };
  assert.throws(() => attachCallE2eeStream(globalThis, endpoint, createLockedCallFrameCipher('audio'), 'sideways'), /role/);
});

test('preferCallE2eeCodecs restricts calls to VP8(+RTX) and Opus before negotiation', () => {
  const caps = {
    video: [{ mimeType: 'video/VP8' }, { mimeType: 'video/rtx' }, { mimeType: 'video/H264' }, { mimeType: 'video/VP9' }],
    audio: [{ mimeType: 'audio/opus' }, { mimeType: 'audio/PCMU' }],
  };
  function RTCRtpSender() {}
  RTCRtpSender.getCapabilities = (kind) => ({ codecs: caps[kind] });
  const win = { RTCRtpSender };
  const transceiver = (kind) => ({
    receiver: { track: { kind } }, sender: { track: { kind } }, prefs: null,
    setCodecPreferences(list) { this.prefs = list; },
  });
  const video = transceiver('video');
  const audio = transceiver('audio');
  const pc = { getTransceivers: () => [video, audio] };
  assert.equal(preferCallE2eeCodecs(pc, win), true);
  assert.deepEqual(video.prefs.map((c) => c.mimeType), ['video/VP8', 'video/rtx']);
  assert.deepEqual(audio.prefs.map((c) => c.mimeType), ['audio/opus']);

  const noVp8 = { RTCRtpSender: function NoVp8() {} };
  noVp8.RTCRtpSender.getCapabilities = () => ({ codecs: [{ mimeType: 'video/H264' }] });
  assert.throws(() => preferCallE2eeCodecs({ getTransceivers: () => [transceiver('video')] }, noVp8), /Required video\/vp8/);
  assert.throws(() => preferCallE2eeCodecs({ getTransceivers: () => [] }, win), /No transceivers/);
  assert.throws(() => preferCallE2eeCodecs({ getTransceivers: () => [{ receiver: { track: { kind: 'audio' } } }] }, win), /Codec preference API/);
  assert.throws(() => preferCallE2eeCodecs({}, win), /Transceivers/);
});

test('one-to-one scope encodes conversation and call ids unambiguously', () => {
  assert.equal(oneToOneCallE2eeScope('conv-1', 'call-1'), '1:1|conv-1|call-1');
  assert.equal(CALL_E2EE_MODES.WEB_V1, 'web-v1');
  assert.equal(CALL_E2EE_MODES.ANDROID_V1, 'android-v1');
});

import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  base64UrlDecode,
  base64UrlEncode,
  isWebAuthnSupported,
  mapWebAuthnError,
  serializeAssertionCredential,
  serializeRegistrationCredential,
  toCreationOptions,
  toRequestOptions,
  WebAuthnClientError,
} from '../../src/lib/webauthn';

const bytes = (...values: number[]): ArrayBuffer => Uint8Array.from(values).buffer;

const asciiBuffer = (text: string): ArrayBuffer => {
  const out = new Uint8Array(text.length);
  for (let i = 0; i < text.length; i += 1) out[i] = text.charCodeAt(i);
  return out.buffer;
};

const arrayBytes = (value: ArrayBuffer): number[] => Array.from(new Uint8Array(value));

const originalCreate = Object.getOwnPropertyDescriptor(navigator, 'credentials');
const originalPublicKeyCredential = Object.getOwnPropertyDescriptor(window, 'PublicKeyCredential');

afterEach(() => {
  if (originalCreate) Object.defineProperty(navigator, 'credentials', originalCreate);
  else delete (navigator as unknown as Record<string, unknown>).credentials;
  if (originalPublicKeyCredential) {
    Object.defineProperty(window, 'PublicKeyCredential', originalPublicKeyCredential);
  } else {
    delete (window as unknown as Record<string, unknown>).PublicKeyCredential;
  }
  vi.restoreAllMocks();
});

describe('base64url helpers', () => {
  it('encodes canonical base64url without padding', () => {
    expect(base64UrlEncode(asciiBuffer('hello'))).toBe('aGVsbG8');
    expect(base64UrlEncode(bytes(251, 255, 191))).toBe('-_-_');
    expect(base64UrlEncode(new Uint8Array(0))).toBe('');
    // Bytes outside a view's window must be ignored.
    const backing = Uint8Array.from([0, 104, 101, 108, 108, 111, 0]);
    expect(base64UrlEncode(new Uint8Array(backing.buffer, 1, 5))).toBe('aGVsbG8');
    expect(base64UrlEncode(new DataView(backing.buffer, 1, 5))).toBe('aGVsbG8');
  });

  it('decodes base64url and tolerates optional trailing padding', () => {
    expect(arrayBytes(base64UrlDecode('aGVsbG8'))).toEqual([104, 101, 108, 108, 111]);
    expect(arrayBytes(base64UrlDecode('aGVsbG8='))).toEqual([104, 101, 108, 108, 111]);
    expect(arrayBytes(base64UrlDecode('-_-_'))).toEqual([251, 255, 191]);
    expect(arrayBytes(base64UrlDecode('YQ'))).toEqual([97]);
    expect(arrayBytes(base64UrlDecode('YQ=='))).toEqual([97]);
    expect(arrayBytes(base64UrlDecode('YWI='))).toEqual([97, 98]);
    expect(arrayBytes(base64UrlDecode(''))).toEqual([]);
  });

  it('rejects malformed base64url values as a failed WebAuthn error', () => {
    for (const invalid of ['a+b/', 'abcde', '====', 'ab=c', 'a b']) {
      expect(() => base64UrlDecode(invalid)).toThrow(WebAuthnClientError);
      try {
        base64UrlDecode(invalid);
      } catch (err) {
        expect((err as WebAuthnClientError).code).toBe('failed');
      }
    }
  });
});

describe('WebAuthn option conversion', () => {
  it('converts registration options and decodes every binary credential field', () => {
    const options = toCreationOptions({
      challenge: 'AQIDBA',
      rp: { id: 'admin.example.test', name: 'NexaChat Admin' },
      user: { id: 'BQYH', name: 'admin@example.test', displayName: 'Admin' },
      pubKeyCredParams: [
        { type: 'public-key', alg: -7 },
        { type: 'public-key', alg: -257 },
      ],
      timeout: 300000,
      attestation: 'none',
      authenticatorSelection: { residentKey: 'preferred', userVerification: 'required' },
      excludeCredentials: [
        { type: 'public-key', id: 'CAkK', transports: ['internal', 'usb'] },
      ],
    });

    expect(arrayBytes(options.challenge as ArrayBuffer)).toEqual([1, 2, 3, 4]);
    expect(options.rp).toEqual({ id: 'admin.example.test', name: 'NexaChat Admin' });
    expect(arrayBytes(options.user.id as ArrayBuffer)).toEqual([5, 6, 7]);
    expect(options.user.name).toBe('admin@example.test');
    expect(options.user.displayName).toBe('Admin');
    expect(options.pubKeyCredParams).toEqual([
      { type: 'public-key', alg: -7 },
      { type: 'public-key', alg: -257 },
    ]);
    expect(options.timeout).toBe(300000);
    expect(options.attestation).toBe('none');
    expect(options.authenticatorSelection).toEqual({
      residentKey: 'preferred',
      userVerification: 'required',
    });
    expect(options.excludeCredentials).toHaveLength(1);
    expect(arrayBytes(options.excludeCredentials?.[0].id as ArrayBuffer)).toEqual([8, 9, 10]);
    expect(options.excludeCredentials?.[0].type).toBe('public-key');
    expect(options.excludeCredentials?.[0].transports).toEqual(['internal', 'usb']);
  });

  it('converts passkey step-up request options and decodes allowCredentials ids', () => {
    const options = toRequestOptions({
      challenge: 'AQIDBA',
      rpId: 'admin.example.test',
      timeout: 120000,
      userVerification: 'required',
      allowCredentials: [
        { type: 'public-key', id: 'CAkK', transports: ['hybrid'] },
      ],
    });
    expect(arrayBytes(options.challenge as ArrayBuffer)).toEqual([1, 2, 3, 4]);
    expect(options.rpId).toBe('admin.example.test');
    expect(options.timeout).toBe(120000);
    expect(options.userVerification).toBe('required');
    expect(options.allowCredentials).toHaveLength(1);
    expect(arrayBytes(options.allowCredentials?.[0].id as ArrayBuffer)).toEqual([8, 9, 10]);
    expect(options.allowCredentials?.[0].transports).toEqual(['hybrid']);
  });

  it('fails closed on malformed server options without echoing contents', () => {
    expect(() => toCreationOptions({ challenge: 'AQIDBA' })).toThrow(WebAuthnClientError);
    expect(() => toRequestOptions({ challenge: 'not valid!' })).toThrow(WebAuthnClientError);
  });
});

describe('WebAuthn credential serialization', () => {
  it('serializes a registration credential with base64url binary fields and transports', () => {
    const clientData = asciiBuffer('{"type":"webauthn.create","challenge":"AQIDBA"}');
    const credential = {
      id: 'CAkK',
      rawId: bytes(8, 9, 10),
      type: 'public-key',
      response: {
        clientDataJSON: clientData,
        attestationObject: bytes(1, 2, 3, 4, 5),
        getTransports: () => ['internal', 'usb', 'internal', 'bogus'],
      },
    } as unknown as PublicKeyCredential;

    const payload = serializeRegistrationCredential(credential);
    expect(payload.id).toBe('CAkK');
    expect(payload.rawId).toBe('CAkK');
    expect(payload.type).toBe('public-key');
    expect(payload.response.attestationObject).toBe('AQIDBAU');
    expect(payload.response.clientDataJSON).toBe(base64UrlEncode(clientData));
    expect(payload.response.clientDataJSON).not.toContain('=');
    expect(payload.response.transports).toEqual(['internal', 'usb']);
  });

  it('omits transports when the browser does not expose getTransports', () => {
    const credential = {
      id: 'CAkK',
      rawId: bytes(8, 9, 10),
      type: 'public-key',
      response: {
        clientDataJSON: asciiBuffer('data'),
        attestationObject: bytes(1),
      },
    } as unknown as PublicKeyCredential;
    const payload = serializeRegistrationCredential(credential);
    expect(payload.response).not.toHaveProperty('transports');
  });

  it('serializes an assertion credential and includes userHandle only when present', () => {
    const base = {
      id: 'CAkK',
      rawId: bytes(8, 9, 10),
      type: 'public-key',
    };
    const withHandle = {
      ...base,
      response: {
        clientDataJSON: asciiBuffer('client'),
        authenticatorData: asciiBuffer('auth'),
        signature: bytes(250, 251),
        userHandle: bytes(5, 6, 7),
      },
    } as unknown as PublicKeyCredential;
    const payload = serializeAssertionCredential(withHandle);
    expect(payload.id).toBe('CAkK');
    expect(payload.rawId).toBe('CAkK');
    expect(payload.response).toEqual({
      clientDataJSON: base64UrlEncode(asciiBuffer('client')),
      authenticatorData: base64UrlEncode(asciiBuffer('auth')),
      signature: base64UrlEncode(bytes(250, 251)),
      userHandle: 'BQYH',
    });

    const withoutHandle = {
      ...base,
      response: {
        clientDataJSON: asciiBuffer('client'),
        authenticatorData: asciiBuffer('auth'),
        signature: bytes(250, 251),
        userHandle: null,
      },
    } as unknown as PublicKeyCredential;
    const noHandlePayload = serializeAssertionCredential(withoutHandle);
    expect(noHandlePayload.response).not.toHaveProperty('userHandle');
  });

  it('rejects malformed browser credentials', () => {
    expect(() => serializeAssertionCredential({
      id: 'AQ',
      rawId: bytes(1),
      type: 'public-key',
      response: {},
    } as unknown as PublicKeyCredential)).toThrow(WebAuthnClientError);
  });
});

describe('WebAuthn support detection and error mapping', () => {
  it('detects browser support safely', () => {
    expect(isWebAuthnSupported()).toBe(false);
    Object.defineProperty(window, 'PublicKeyCredential', {
      configurable: true,
      value: function PublicKeyCredential() {},
    });
    Object.defineProperty(navigator, 'credentials', {
      configurable: true,
      value: { create: vi.fn(), get: vi.fn() },
    });
    expect(isWebAuthnSupported()).toBe(true);
  });

  it('maps DOMExceptions to friendly error codes without leaking raw details', () => {
    const cases: Array<[string, string]> = [
      ['NotAllowedError', 'cancelled'],
      ['AbortError', 'cancelled'],
      ['InvalidStateError', 'alreadyRegistered'],
      ['SecurityError', 'originMismatch'],
      ['NotSupportedError', 'notSupported'],
      ['UnknownError', 'failed'],
    ];
    for (const [name, code] of cases) {
      const mapped = mapWebAuthnError(new DOMException('sensitive detail', name));
      expect(mapped).toBeInstanceOf(WebAuthnClientError);
      expect(mapped.code).toBe(code);
      expect(mapped.message).not.toContain('sensitive detail');
    }
    const passthrough = new WebAuthnClientError('unsupported');
    expect(mapWebAuthnError(passthrough)).toBe(passthrough);
    expect(mapWebAuthnError('not an error')).toMatchObject({ code: 'failed' });
  });
});

// Browser WebAuthn helpers for staff passkey enrollment and passkey step-up.
// Binary fields travel as canonical base64url without padding (the server
// decoder also tolerates optional trailing "="). Nothing here logs credential
// or key material.

import type { StringKey } from '../i18n';

export type WebAuthnErrorCode =
  | 'unsupported'
  | 'cancelled'
  | 'alreadyRegistered'
  | 'originMismatch'
  | 'notSupported'
  | 'failed';

export class WebAuthnClientError extends Error {
  constructor(public readonly code: WebAuthnErrorCode) {
    super(`webauthn:${code}`);
    this.name = 'WebAuthnClientError';
  }
}

export const WEBAUTHN_ERROR_KEYS: Record<WebAuthnErrorCode, StringKey> = {
  unsupported: 'mfa.passkeys.unsupported',
  cancelled: 'mfa.passkeys.error.cancelled',
  alreadyRegistered: 'mfa.passkeys.error.alreadyRegistered',
  originMismatch: 'mfa.passkeys.error.originMismatch',
  notSupported: 'mfa.passkeys.error.notSupported',
  failed: 'mfa.passkeys.error.failed',
};

export interface ServerCredentialDescriptor {
  type?: string;
  id: string;
  transports?: string[];
}

export interface ServerRegistrationOptions {
  challenge: string;
  rp: { id: string; name: string };
  user: { id: string; name: string; displayName: string };
  pubKeyCredParams: Array<{ type: string; alg: number }>;
  timeout?: number;
  attestation?: string;
  authenticatorSelection?: {
    residentKey?: string;
    userVerification?: string;
    requireResidentKey?: boolean;
  };
  excludeCredentials?: ServerCredentialDescriptor[];
}

export interface ServerStepUpOptions {
  challenge: string;
  rpId?: string;
  timeout?: number;
  userVerification?: string;
  allowCredentials?: ServerCredentialDescriptor[];
}

export interface RegistrationCredentialResponse {
  clientDataJSON: string;
  attestationObject: string;
  transports?: string[];
}

export interface RegistrationCredentialPayload {
  id: string;
  rawId: string;
  type: 'public-key';
  response: RegistrationCredentialResponse;
}

export interface AssertionCredentialResponse {
  clientDataJSON: string;
  authenticatorData: string;
  signature: string;
  userHandle?: string;
}

export interface AssertionCredentialPayload {
  id: string;
  rawId: string;
  type: 'public-key';
  response: AssertionCredentialResponse;
}

const BASE64URL_PATTERN = /^[A-Za-z0-9_-]*={0,2}$/;
const ALLOWED_TRANSPORTS = new Set(['usb', 'nfc', 'ble', 'hybrid', 'internal']);

/** Encode bytes as canonical base64url without padding. */
export function base64UrlEncode(value: ArrayBuffer | ArrayBufferView): string {
  const bytes = ArrayBuffer.isView(value)
    ? new Uint8Array(value.buffer, value.byteOffset, value.byteLength)
    : new Uint8Array(value);
  let binary = '';
  const chunkSize = 0x8000;
  for (let offset = 0; offset < bytes.length; offset += chunkSize) {
    const end = Math.min(offset + chunkSize, bytes.length);
    let chunk = '';
    for (let i = offset; i < end; i += 1) chunk += String.fromCharCode(bytes[i]);
    binary += chunk;
  }
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

/** Decode base64url (tolerating optional trailing padding) to an ArrayBuffer. */
export function base64UrlDecode(value: string): ArrayBuffer {
  if (typeof value !== 'string' || !BASE64URL_PATTERN.test(value)) {
    throw new WebAuthnClientError('failed');
  }
  const unpadded = value.replace(/=+$/, '');
  if (unpadded.length % 4 === 1) {
    throw new WebAuthnClientError('failed');
  }
  const standard = unpadded.replace(/-/g, '+').replace(/_/g, '/');
  const padded = standard + '='.repeat((4 - (standard.length % 4)) % 4);
  let binary: string;
  try {
    binary = atob(padded);
  } catch {
    throw new WebAuthnClientError('failed');
  }
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i += 1) bytes[i] = binary.charCodeAt(i);
  return bytes.buffer;
}

function asRecord(value: unknown): Record<string, unknown> {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) {
    throw new WebAuthnClientError('failed');
  }
  return value as Record<string, unknown>;
}

function requiredString(raw: Record<string, unknown>, key: string): string {
  const value = raw[key];
  if (typeof value !== 'string' || value.length === 0) {
    throw new WebAuthnClientError('failed');
  }
  return value;
}

function optionalTimeout(raw: Record<string, unknown>): number | undefined {
  const value = raw.timeout;
  return typeof value === 'number' && Number.isFinite(value) && value > 0 ? value : undefined;
}

function toDescriptor(value: unknown): PublicKeyCredentialDescriptor {
  const raw = asRecord(value);
  const descriptor: PublicKeyCredentialDescriptor = {
    id: base64UrlDecode(requiredString(raw, 'id')),
    type: (typeof raw.type === 'string' && raw.type ? raw.type : 'public-key') as PublicKeyCredentialType,
  };
  if (Array.isArray(raw.transports)) {
    const transports = raw.transports.filter(
      (item): item is AuthenticatorTransport => typeof item === 'string',
    );
    if (transports.length > 0) descriptor.transports = transports;
  }
  return descriptor;
}

function toDescriptors(value: unknown): PublicKeyCredentialDescriptor[] {
  if (!Array.isArray(value)) throw new WebAuthnClientError('failed');
  return value.map(toDescriptor);
}

/** Convert the server's registration options JSON into browser creation options. */
export function toCreationOptions(value: unknown): PublicKeyCredentialCreationOptions {
  const raw = asRecord(value);
  const rpRaw = asRecord(raw.rp);
  const userRaw = asRecord(raw.user);
  if (!Array.isArray(raw.pubKeyCredParams) || raw.pubKeyCredParams.length === 0) {
    throw new WebAuthnClientError('failed');
  }
  const pubKeyCredParams: PublicKeyCredentialParameters[] = raw.pubKeyCredParams.map((entry) => {
    const param = asRecord(entry);
    if (typeof param.type !== 'string' || typeof param.alg !== 'number' || !Number.isFinite(param.alg)) {
      throw new WebAuthnClientError('failed');
    }
    return { type: param.type as PublicKeyCredentialType, alg: param.alg };
  });
  const rpId = requiredString(rpRaw, 'id');
  const rpName = requiredString(rpRaw, 'name');
  const options: PublicKeyCredentialCreationOptions = {
    challenge: base64UrlDecode(requiredString(raw, 'challenge')),
    rp: { id: rpId, name: rpName },
    user: {
      id: base64UrlDecode(requiredString(userRaw, 'id')),
      name: requiredString(userRaw, 'name'),
      displayName: requiredString(userRaw, 'displayName'),
    },
    pubKeyCredParams,
  };
  const timeout = optionalTimeout(raw);
  if (timeout !== undefined) options.timeout = timeout;
  if (typeof raw.attestation === 'string') {
    options.attestation = raw.attestation as AttestationConveyancePreference;
  }
  if (raw.authenticatorSelection !== undefined && raw.authenticatorSelection !== null) {
    const selectionRaw = asRecord(raw.authenticatorSelection);
    const selection: AuthenticatorSelectionCriteria = {};
    if (typeof selectionRaw.residentKey === 'string') {
      selection.residentKey = selectionRaw.residentKey as ResidentKeyRequirement;
    }
    if (typeof selectionRaw.userVerification === 'string') {
      selection.userVerification = selectionRaw.userVerification as UserVerificationRequirement;
    }
    if (typeof selectionRaw.requireResidentKey === 'boolean') {
      selection.requireResidentKey = selectionRaw.requireResidentKey;
    }
    options.authenticatorSelection = selection;
  }
  if (raw.excludeCredentials !== undefined && raw.excludeCredentials !== null) {
    options.excludeCredentials = toDescriptors(raw.excludeCredentials);
  }
  return options;
}

/** Convert the server's passkey step-up options JSON into browser request options. */
export function toRequestOptions(value: unknown): PublicKeyCredentialRequestOptions {
  const raw = asRecord(value);
  const options: PublicKeyCredentialRequestOptions = {
    challenge: base64UrlDecode(requiredString(raw, 'challenge')),
  };
  if (typeof raw.rpId === 'string' && raw.rpId) options.rpId = raw.rpId;
  const timeout = optionalTimeout(raw);
  if (timeout !== undefined) options.timeout = timeout;
  if (typeof raw.userVerification === 'string') {
    options.userVerification = raw.userVerification as UserVerificationRequirement;
  }
  if (raw.allowCredentials !== undefined && raw.allowCredentials !== null) {
    options.allowCredentials = toDescriptors(raw.allowCredentials);
  }
  return options;
}

function credentialIdField(credential: PublicKeyCredential, rawId: string): string {
  return typeof credential.id === 'string' && credential.id ? credential.id : rawId;
}

function registrationTransports(response: unknown): string[] | undefined {
  const getTransports = (response as { getTransports?: unknown }).getTransports;
  if (typeof getTransports !== 'function') return undefined;
  let raw: unknown;
  try {
    raw = (getTransports as () => unknown).call(response);
  } catch {
    return undefined;
  }
  if (!Array.isArray(raw)) return undefined;
  const transports: string[] = [];
  for (const item of raw) {
    if (typeof item !== 'string') continue;
    const clean = item.toLowerCase();
    if (ALLOWED_TRANSPORTS.has(clean) && !transports.includes(clean)) transports.push(clean);
  }
  return transports.length > 0 ? transports.slice(0, 8) : undefined;
}

/** Serialize a browser registration credential into the server verify request shape. */
export function serializeRegistrationCredential(credential: PublicKeyCredential): RegistrationCredentialPayload {
  if (!credential || credential.type !== 'public-key') {
    throw new WebAuthnClientError('failed');
  }
  const response = credential.response as Partial<AuthenticatorAttestationResponse> | undefined;
  if (!response || !response.clientDataJSON || !response.attestationObject) {
    throw new WebAuthnClientError('failed');
  }
  const rawId = typeof credential.rawId === 'undefined'
    ? base64UrlDecode(credential.id)
    : credential.rawId;
  const encodedRawId = base64UrlEncode(rawId);
  const payloadResponse: RegistrationCredentialResponse = {
    clientDataJSON: base64UrlEncode(response.clientDataJSON),
    attestationObject: base64UrlEncode(response.attestationObject),
  };
  const transports = registrationTransports(response);
  if (transports) payloadResponse.transports = transports;
  return {
    id: credentialIdField(credential, encodedRawId),
    rawId: encodedRawId,
    type: 'public-key',
    response: payloadResponse,
  };
}

/** Serialize a browser assertion credential into the server step-up verify request shape. */
export function serializeAssertionCredential(credential: PublicKeyCredential): AssertionCredentialPayload {
  if (!credential || credential.type !== 'public-key') {
    throw new WebAuthnClientError('failed');
  }
  const response = credential.response as Partial<AuthenticatorAssertionResponse> | undefined;
  if (!response || !response.clientDataJSON || !response.authenticatorData || !response.signature) {
    throw new WebAuthnClientError('failed');
  }
  const rawId = typeof credential.rawId === 'undefined'
    ? base64UrlDecode(credential.id)
    : credential.rawId;
  const encodedRawId = base64UrlEncode(rawId);
  const payloadResponse: AssertionCredentialResponse = {
    clientDataJSON: base64UrlEncode(response.clientDataJSON),
    authenticatorData: base64UrlEncode(response.authenticatorData),
    signature: base64UrlEncode(response.signature),
  };
  if (response.userHandle !== null && typeof response.userHandle !== 'undefined') {
    payloadResponse.userHandle = base64UrlEncode(response.userHandle);
  }
  return {
    id: credentialIdField(credential, encodedRawId),
    rawId: encodedRawId,
    type: 'public-key',
    response: payloadResponse,
  };
}

/** True when the browser exposes the WebAuthn credential APIs. */
export function isWebAuthnSupported(): boolean {
  return (
    typeof window !== 'undefined'
    && Boolean(window.PublicKeyCredential)
    && typeof navigator !== 'undefined'
    && Boolean(navigator.credentials)
    && typeof navigator.credentials.create === 'function'
    && typeof navigator.credentials.get === 'function'
  );
}

/** Map WebAuthn DOMExceptions to a small localized-friendly error code. */
export function mapWebAuthnError(error: unknown): WebAuthnClientError {
  if (error instanceof WebAuthnClientError) return error;
  const name = typeof error === 'object' && error !== null && 'name' in error
    ? (error as { name?: unknown }).name
    : undefined;
  switch (name) {
    case 'NotAllowedError':
    case 'AbortError':
      return new WebAuthnClientError('cancelled');
    case 'InvalidStateError':
      return new WebAuthnClientError('alreadyRegistered');
    case 'SecurityError':
      return new WebAuthnClientError('originMismatch');
    case 'NotSupportedError':
      return new WebAuthnClientError('notSupported');
    default:
      return new WebAuthnClientError('failed');
  }
}

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import SecurityPage from '../../src/pages/SecurityPage';
import { I18nProvider } from '../../src/i18n';
import { ApiException, type AdminMfaStatus } from '../../src/api';
import { base64UrlEncode } from '../../src/lib/webauthn';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return {
    ...actual,
    api: vi.fn(),
    getAdminMfaStatus: vi.fn(),
    getPasskeys: vi.fn(),
    getPasskeyRegistrationOptions: vi.fn(),
    verifyPasskeyRegistration: vi.fn(),
    revokePasskey: vi.fn(),
  };
});

import {
  api,
  getAdminMfaStatus,
  getPasskeys,
  getPasskeyRegistrationOptions,
  revokePasskey,
  verifyPasskeyRegistration,
  type AdminPasskeySummary as PasskeySummary,
} from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;
const getStatusMock = getAdminMfaStatus as ReturnType<typeof vi.fn>;
const getPasskeysMock = getPasskeys as ReturnType<typeof vi.fn>;
const getOptionsMock = getPasskeyRegistrationOptions as ReturnType<typeof vi.fn>;
const verifyRegistrationMock = verifyPasskeyRegistration as ReturnType<typeof vi.fn>;
const revokePasskeyMock = revokePasskey as ReturnType<typeof vi.fn>;

const status = (over: Partial<AdminMfaStatus> = {}): AdminMfaStatus => ({
  enrolled: true,
  confirmed: true,
  recoveryCodesRemaining: 5,
  passkeyCount: 0,
  ...over,
});

const credentialId = 'cred_abcdefghijklmnopqrstuvwxyz_123456';

const passkey = (over: Partial<PasskeySummary> = {}): PasskeySummary => ({
  id: 'pk-1',
  credentialId,
  label: 'Work laptop',
  transports: ['internal', 'hybrid'],
  createdAt: '2026-12-20T10:00:00Z',
  lastUsedAt: null,
  signCount: 0,
  ...over,
});

const bytes = (...values: number[]): ArrayBuffer => Uint8Array.from(values).buffer;

const asciiBuffer = (text: string): ArrayBuffer => {
  const out = new Uint8Array(text.length);
  for (let i = 0; i < text.length; i += 1) out[i] = text.charCodeAt(i);
  return out.buffer;
};

const registrationOptions = {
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
  excludeCredentials: [{ type: 'public-key', id: 'CAkK', transports: ['internal'] }],
};

const clientData = '{"type":"webauthn.create","challenge":"AQIDBA"}';

const fakeRegistrationCredential = {
  id: 'CAkK',
  rawId: bytes(8, 9, 10),
  type: 'public-key',
  response: {
    clientDataJSON: asciiBuffer(clientData),
    attestationObject: bytes(1, 2, 3, 4, 5),
    getTransports: () => ['internal', 'usb'],
  },
} as unknown as PublicKeyCredential;

const originalCredentials = Object.getOwnPropertyDescriptor(navigator, 'credentials');
const originalPublicKeyCredential = Object.getOwnPropertyDescriptor(window, 'PublicKeyCredential');

function installWebAuthn(create: ReturnType<typeof vi.fn>, get = vi.fn()) {
  Object.defineProperty(window, 'PublicKeyCredential', {
    configurable: true,
    writable: true,
    value: function PublicKeyCredential() {},
  });
  Object.defineProperty(navigator, 'credentials', {
    configurable: true,
    value: { create, get },
  });
}

const renderPage = () =>
  render(
    <I18nProvider>
      <SecurityPage />
    </I18nProvider>,
  );

beforeEach(() => {
  apiMock.mockReset();
  getStatusMock.mockReset().mockResolvedValue(status());
  getPasskeysMock.mockReset().mockResolvedValue([]);
  getOptionsMock.mockReset().mockResolvedValue(registrationOptions);
  verifyRegistrationMock.mockReset();
  revokePasskeyMock.mockReset();
  localStorage.clear();
  sessionStorage.clear();
});

afterEach(() => {
  if (originalCredentials) Object.defineProperty(navigator, 'credentials', originalCredentials);
  else delete (navigator as unknown as Record<string, unknown>).credentials;
  if (originalPublicKeyCredential) {
    Object.defineProperty(window, 'PublicKeyCredential', originalPublicKeyCredential);
  } else {
    delete (window as unknown as Record<string, unknown>).PublicKeyCredential;
  }
  vi.restoreAllMocks();
});

describe('SecurityPage passkeys', () => {
  it('lists enrolled passkeys with safe metadata and counts from status', async () => {
    installWebAuthn(vi.fn());
    getStatusMock.mockResolvedValue(status({ passkeyCount: 2 }));
    getPasskeysMock.mockResolvedValue([
      passkey(),
      passkey({
        id: 'pk-2',
        credentialId: 'short-id',
        label: null,
        transports: [],
        createdAt: '2026-12-21T08:30:00Z',
        lastUsedAt: '2026-12-22T09:00:00Z',
        signCount: 7,
      }),
    ]);
    renderPage();

    expect(await screen.findByText('Work laptop')).toBeInTheDocument();
    expect(screen.getByText('Passkeys: 2')).toBeInTheDocument();
    expect(screen.getByText('2 enrolled')).toBeInTheDocument();
    expect(screen.getByText(/cannot be used for passwordless sign-in/i)).toBeInTheDocument();
    expect(screen.queryByText(/does not support passkeys/i)).toBeNull();

    const firstItem = screen.getByText('Work laptop').closest('li')!;
    expect(within(firstItem).getByText('cred_abc…123456')).toBeInTheDocument();
    expect(within(firstItem).queryByText(credentialId)).toBeNull();
    expect(within(firstItem).getByText('internal, hybrid')).toBeInTheDocument();
    expect(within(firstItem).getByText('Never')).toBeInTheDocument();
    expect(within(firstItem).getByRole('button', { name: 'Remove passkey Work laptop' })).toBeInTheDocument();

    const secondItem = screen.getByText('Passkey').closest('li')!;
    expect(within(secondItem).getByText('short-id')).toBeInTheDocument();
    expect(within(secondItem).getByText('-')).toBeInTheDocument();
    expect(within(secondItem).getByText('7')).toBeInTheDocument();
    expect(within(secondItem).queryByText('Never')).toBeNull();
    expect(within(secondItem).getByRole('button', { name: 'Remove passkey Passkey' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Add passkey' })).toBeInTheDocument();
  });

  it('shows the unsupported browser guidance and keeps TOTP available', async () => {
    getStatusMock.mockResolvedValue(status({ confirmed: false, enrolled: false, passkeyCount: 0 }));
    renderPage();

    expect(await screen.findByText('No passkeys enrolled.')).toBeInTheDocument();
    expect(screen.getByText(/does not support passkeys/i)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Add passkey' })).toBeNull();
    expect(screen.getByRole('button', { name: 'Start setup' })).toBeInTheDocument();
  });

  it('registers a passkey with options conversion, browser create, verify, and refresh', async () => {
    let enrolled = false;
    let list: PasskeySummary[] = [];
    getStatusMock.mockImplementation(() => Promise.resolve(status({ passkeyCount: enrolled ? 1 : 0 })));
    getPasskeysMock.mockImplementation(() => Promise.resolve(list));
    verifyRegistrationMock.mockImplementation((body: { label?: string; credential: unknown }) => {
      enrolled = true;
      const created = passkey({ label: body.label ?? null, transports: ['internal', 'usb'] });
      list = [created];
      return Promise.resolve(created);
    });
    const user = userEvent.setup();
    let resolveCreate!: (credential: PublicKeyCredential) => void;
    const createDeferred = new Promise<PublicKeyCredential>((resolve) => { resolveCreate = resolve; });
    const create = vi.fn().mockReturnValue(createDeferred);
    installWebAuthn(create);
    renderPage();

    expect(await screen.findByText('No passkeys enrolled.')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Add passkey' }));
    const labelInput = screen.getByLabelText('Passkey label (optional)');
    expect(labelInput).toHaveFocus();
    expect(labelInput).toHaveAttribute('maxLength', '100');
    await user.type(labelInput, '  Work laptop  ');
    await user.click(screen.getByRole('button', { name: 'Create passkey' }));

    await waitFor(() => expect(create).toHaveBeenCalledTimes(1));
    expect(screen.getByRole('button', { name: 'Waiting for authenticator…' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Cancel' })).toBeDisabled();
    const publicKey = (create.mock.calls[0][0] as { publicKey: PublicKeyCredentialCreationOptions }).publicKey;
    expect(Array.from(new Uint8Array(publicKey.challenge as ArrayBuffer))).toEqual([1, 2, 3, 4]);
    expect(publicKey.rp).toEqual({ id: 'admin.example.test', name: 'NexaChat Admin' });
    expect(Array.from(new Uint8Array(publicKey.user.id as ArrayBuffer))).toEqual([5, 6, 7]);
    expect(publicKey.pubKeyCredParams).toEqual(registrationOptions.pubKeyCredParams);
    expect(publicKey.attestation).toBe('none');
    expect(publicKey.authenticatorSelection).toEqual({
      residentKey: 'preferred',
      userVerification: 'required',
    });
    expect(Array.from(new Uint8Array(publicKey.excludeCredentials![0].id as ArrayBuffer)))
      .toEqual([8, 9, 10]);

    resolveCreate(fakeRegistrationCredential);
    await waitFor(() => expect(verifyRegistrationMock).toHaveBeenCalledTimes(1));
    expect(verifyRegistrationMock).toHaveBeenCalledWith({
      label: 'Work laptop',
      credential: {
        id: 'CAkK',
        rawId: 'CAkK',
        type: 'public-key',
        response: {
          clientDataJSON: base64UrlEncode(asciiBuffer(clientData)),
          attestationObject: 'AQIDBAU',
          transports: ['internal', 'usb'],
        },
      },
    });
    expect(await screen.findByText('Passkey added')).toBeInTheDocument();
    expect(await screen.findByText('Work laptop')).toBeInTheDocument();
    expect(screen.getByText('Passkeys: 1')).toBeInTheDocument();
    expect(screen.getByText('1 enrolled')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Create passkey' })).toBeNull();
    expect(screen.getByRole('button', { name: 'Add passkey' })).toBeInTheDocument();
  });

  it('handles label validation, cancellation, InvalidStateError, and server errors without closing the panel', async () => {
    const user = userEvent.setup();
    const create = vi.fn();
    installWebAuthn(create);
    renderPage();

    await screen.findByText('No passkeys enrolled.');
    await user.click(screen.getByRole('button', { name: 'Add passkey' }));
    const labelInput = screen.getByLabelText('Passkey label (optional)');
    fireEvent.change(labelInput, { target: { value: 'a'.repeat(101) } });
    await user.click(screen.getByRole('button', { name: 'Create passkey' }));
    expect(await screen.findByText('Label must be 100 characters or fewer.')).toBeInTheDocument();
    expect(getOptionsMock).not.toHaveBeenCalled();

    fireEvent.change(labelInput, { target: { value: 'Laptop' } });
    create.mockRejectedValueOnce(new DOMException('cancelled', 'NotAllowedError'));
    await user.click(screen.getByRole('button', { name: 'Create passkey' }));
    expect(await screen.findByText('Passkey request was cancelled or timed out. Try again.')).toBeInTheDocument();
    expect(verifyRegistrationMock).not.toHaveBeenCalled();
    expect(screen.getByRole('button', { name: 'Create passkey' })).toBeEnabled();

    create.mockRejectedValueOnce(new DOMException('already registered', 'InvalidStateError'));
    await user.click(screen.getByRole('button', { name: 'Create passkey' }));
    expect(await screen.findByText('This passkey is already registered.')).toBeInTheDocument();

    create.mockResolvedValue(fakeRegistrationCredential);
    verifyRegistrationMock.mockRejectedValueOnce(new ApiException(409, 'CONFLICT', 'already registered'));
    await user.click(screen.getByRole('button', { name: 'Create passkey' }));
    expect(await screen.findByText('This passkey is already registered.')).toBeInTheDocument();

    verifyRegistrationMock.mockRejectedValueOnce(new ApiException(400, 'VALIDATION_FAILED', 'bad attestation'));
    await user.click(screen.getByRole('button', { name: 'Create passkey' }));
    expect(await screen.findByText('Passkey registration could not be verified. Try again.')).toBeInTheDocument();

    verifyRegistrationMock.mockRejectedValueOnce(new ApiException(429, 'RATE_LIMITED', 'slow down', 12));
    await user.click(screen.getByRole('button', { name: 'Create passkey' }));
    expect(await screen.findByText(/Too many requests.*12 seconds/i)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Create passkey' })).toBeEnabled();
    expect(screen.getByRole('button', { name: 'Cancel' })).toBeEnabled();
  });

  it('requires the current password to remove a passkey and refreshes status and list on success', async () => {
    const user = userEvent.setup();
    let revoked = false;
    getStatusMock.mockImplementation(() => Promise.resolve(status({ passkeyCount: revoked ? 0 : 1 })));
    getPasskeysMock.mockImplementation(() => Promise.resolve(revoked ? [] : [passkey()]));
    revokePasskeyMock.mockRejectedValueOnce(new ApiException(401, 'WRONG_PASSWORD', 'Current password is incorrect'));
    revokePasskeyMock.mockImplementationOnce(() => {
      revoked = true;
      return Promise.resolve(undefined);
    });
    installWebAuthn(vi.fn());
    renderPage();

    await screen.findByText('Work laptop');
    await user.click(screen.getByRole('button', { name: 'Remove passkey Work laptop' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Remove passkey' });
    expect(dialog).toHaveAttribute('aria-modal', 'true');
    expect(within(dialog).getByText(/removed immediately/i)).toBeInTheDocument();
    const password = within(dialog).getByLabelText(/Current password/);
    expect(password).toHaveFocus();
    expect(password).toHaveAttribute('type', 'password');
    expect(password).toHaveAttribute('autocomplete', 'current-password');

    await user.click(within(dialog).getByRole('button', { name: 'Remove passkey' }));
    expect(await within(dialog).findByText('Enter your current password.')).toBeInTheDocument();
    expect(revokePasskeyMock).not.toHaveBeenCalled();

    await user.type(password, 'wrong-pw');
    await user.click(within(dialog).getByRole('button', { name: 'Remove passkey' }));
    expect(await within(dialog).findByText('Current password is incorrect. Try again.')).toBeInTheDocument();
    expect(revokePasskeyMock).toHaveBeenLastCalledWith('pk-1', 'wrong-pw');
    expect(screen.getByRole('alertdialog')).toBeInTheDocument();

    await user.clear(password);
    await user.type(password, 'right-pw');
    await user.click(within(dialog).getByRole('button', { name: 'Remove passkey' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument());
    expect(revokePasskeyMock).toHaveBeenLastCalledWith('pk-1', 'right-pw');
    expect(await screen.findByText('Passkey removed')).toBeInTheDocument();
    expect(await screen.findByText('No passkeys enrolled.')).toBeInTheDocument();
    expect(screen.getByText('Passkeys: 0')).toBeInTheDocument();
    expect(screen.getByText('0 enrolled')).toBeInTheDocument();
    await waitFor(() => expect(getStatusMock.mock.calls.length).toBeGreaterThanOrEqual(2));
    await waitFor(() => expect(getPasskeysMock.mock.calls.length).toBeGreaterThanOrEqual(2));
  });

  it('maps PASSWORD_REQUIRED and NOT_FOUND on revoke and refreshes on a missing passkey', async () => {
    const user = userEvent.setup();
    revokePasskeyMock
      .mockRejectedValueOnce(new ApiException(409, 'PASSWORD_REQUIRED', 'No password'))
      .mockRejectedValueOnce(new ApiException(404, 'NOT_FOUND', 'Passkey not found'));
    getPasskeysMock.mockResolvedValue([passkey()]);
    getStatusMock.mockResolvedValue(status({ passkeyCount: 1 }));
    installWebAuthn(vi.fn());
    renderPage();

    await screen.findByText('Work laptop');
    await user.click(screen.getByRole('button', { name: 'Remove passkey Work laptop' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Remove passkey' });
    const password = within(dialog).getByLabelText(/Current password/);
    await user.type(password, 'pw');
    await user.click(within(dialog).getByRole('button', { name: 'Remove passkey' }));
    expect(await within(dialog).findByText('This account has no password, so passkeys cannot be removed here.')).toBeInTheDocument();

    const passkeysCallsBefore = getPasskeysMock.mock.calls.length;
    const statusCallsBefore = getStatusMock.mock.calls.length;
    await user.click(within(dialog).getByRole('button', { name: 'Remove passkey' }));
    expect(await within(dialog).findByText('This passkey is no longer available.')).toBeInTheDocument();
    await waitFor(() => expect(getPasskeysMock.mock.calls.length).toBeGreaterThan(passkeysCallsBefore));
    await waitFor(() => expect(getStatusMock.mock.calls.length).toBeGreaterThan(statusCallsBefore));
    expect(screen.getByRole('alertdialog')).toBeInTheDocument();
  });
});

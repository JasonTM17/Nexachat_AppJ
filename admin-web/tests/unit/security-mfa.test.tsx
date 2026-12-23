import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import SecurityPage from '../../src/pages/SecurityPage';
import { I18nProvider } from '../../src/i18n';
import { ApiException, type AdminMfaStatus } from '../../src/api';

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
} from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;
const getStatusMock = getAdminMfaStatus as ReturnType<typeof vi.fn>;
const getPasskeysMock = getPasskeys as ReturnType<typeof vi.fn>;
const getOptionsMock = getPasskeyRegistrationOptions as ReturnType<typeof vi.fn>;
const verifyRegistrationMock = verifyPasskeyRegistration as ReturnType<typeof vi.fn>;
const revokePasskeyMock = revokePasskey as ReturnType<typeof vi.fn>;

const status = (over: Partial<AdminMfaStatus> = {}): AdminMfaStatus => ({
  enrolled: false,
  confirmed: false,
  recoveryCodesRemaining: 0,
  passkeyCount: 0,
  ...over,
});

const setupPayload = {
  secret: 'JBSWY3DPEHPK3PXP',
  otpauthUri: 'otpauth://totp/NexaChat%20Admin:admin?secret=JBSWY3DPEHPK3PXP&issuer=NexaChat%20Admin',
};

const renderPage = () =>
  render(
    <I18nProvider>
      <SecurityPage />
    </I18nProvider>,
  );

let clipboardWrite: ReturnType<typeof vi.fn>;
let originalClipboard: PropertyDescriptor | undefined;
let originalCreateObjectURL: typeof URL.createObjectURL | undefined;
let originalRevokeObjectURL: typeof URL.revokeObjectURL | undefined;
let createObjectURLMock: ReturnType<typeof vi.fn>;
let revokeObjectURLMock: ReturnType<typeof vi.fn>;

beforeEach(() => {
  apiMock.mockReset();
  getStatusMock.mockReset().mockResolvedValue(status());
  getPasskeysMock.mockReset().mockResolvedValue([]);
  getOptionsMock.mockReset();
  verifyRegistrationMock.mockReset();
  revokePasskeyMock.mockReset();
  localStorage.clear();
  sessionStorage.clear();
  clipboardWrite = vi.fn().mockResolvedValue(undefined);
  originalClipboard = Object.getOwnPropertyDescriptor(navigator, 'clipboard');
  Object.defineProperty(navigator, 'clipboard', {
    configurable: true,
    value: { writeText: clipboardWrite },
  });
  originalCreateObjectURL = URL.createObjectURL;
  originalRevokeObjectURL = URL.revokeObjectURL;
  createObjectURLMock = vi.fn().mockReturnValue('blob:https://admin.test/recovery.txt');
  revokeObjectURLMock = vi.fn();
  Object.defineProperty(URL, 'createObjectURL', {
    configurable: true,
    writable: true,
    value: createObjectURLMock,
  });
  Object.defineProperty(URL, 'revokeObjectURL', {
    configurable: true,
    writable: true,
    value: revokeObjectURLMock,
  });
});

afterEach(() => {
  if (originalClipboard) Object.defineProperty(navigator, 'clipboard', originalClipboard);
  else delete (navigator as unknown as Record<string, unknown>).clipboard;
  if (originalCreateObjectURL) {
    Object.defineProperty(URL, 'createObjectURL', {
      configurable: true,
      writable: true,
      value: originalCreateObjectURL,
    });
  } else {
    delete (URL as unknown as Record<string, unknown>).createObjectURL;
  }
  if (originalRevokeObjectURL) {
    Object.defineProperty(URL, 'revokeObjectURL', {
      configurable: true,
      writable: true,
      value: originalRevokeObjectURL,
    });
  } else {
    delete (URL as unknown as Record<string, unknown>).revokeObjectURL;
  }
});

describe('SecurityPage MFA', () => {
  it('shows MFA status, the step-up requirement, and the passkey section for an unsupported browser', async () => {
    renderPage();
    expect(await screen.findByText('Not enrolled')).toBeInTheDocument();
    expect(screen.getByText(/dangerous actions require a fresh step-up re-authentication/i)).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'Passkeys (WebAuthn)' })).toBeInTheDocument();
    expect(await screen.findByText('No passkeys enrolled.')).toBeInTheDocument();
    expect(screen.getByText(/does not support passkeys/i)).toBeInTheDocument();
    expect(screen.getByText(/cannot be used for passwordless sign-in/i)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /passkey/i })).toBeNull();
    expect(screen.queryByText(/Passkeys are not available yet/)).toBeNull();
    expect(screen.getByRole('button', { name: 'Start setup' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Disable MFA' })).toBeNull();
    expect(screen.getByText('0')).toBeInTheDocument();
    expect(screen.getByText('Passkeys: 0')).toBeInTheDocument();
  });

  it('runs TOTP setup, confirms with a 6-digit code, shows recovery codes once, copies/downloads, and refreshes status', async () => {
    const user = userEvent.setup();
    // userEvent installs its own clipboard shim on setup; spy on the active one.
    clipboardWrite = vi.spyOn(navigator.clipboard, 'writeText').mockResolvedValue(undefined);
    let statusCalls = 0;
    getStatusMock.mockImplementation(() => {
      statusCalls += 1;
      return Promise.resolve(statusCalls === 1
        ? status()
        : status({ enrolled: true, confirmed: true, recoveryCodesRemaining: 10 }));
    });
    apiMock.mockImplementation((path: string, opts?: { method?: string; body?: Record<string, unknown> }) => {
      if (path === '/api/v1/admin/mfa/totp/setup' && opts?.method === 'POST') {
        return Promise.resolve(setupPayload);
      }
      if (path === '/api/v1/admin/mfa/totp/confirm' && opts?.method === 'POST') {
        return Promise.resolve({ recoveryCodes: ['AAAA-BBBB', 'CCCC-DDDD'] });
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderPage();

    await user.click(await screen.findByRole('button', { name: 'Start setup' }));
    expect(await screen.findByText('JBSWY3DPEHPK3PXP')).toBeInTheDocument();
    expect(screen.getByText(setupPayload.otpauthUri)).toBeInTheDocument();
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/mfa/totp/setup', { method: 'POST', noStore: true });

    await user.click(screen.getByRole('button', { name: 'Copy: Secret key' }));
    await waitFor(() => expect(clipboardWrite).toHaveBeenCalledWith('JBSWY3DPEHPK3PXP'));
    expect(await screen.findByText('Copied to clipboard')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Copy: Authenticator URI' }));
    await waitFor(() => expect(clipboardWrite).toHaveBeenCalledWith(setupPayload.otpauthUri));

    // Client-side validation: submitting an empty code does not call the API.
    await user.click(screen.getByRole('button', { name: 'Confirm and enable' }));
    expect(await screen.findByText('Enter the code from your authenticator app.')).toBeInTheDocument();
    expect(apiMock).not.toHaveBeenCalledWith(
      '/api/v1/admin/mfa/totp/confirm',
      expect.anything(),
    );

    await user.type(screen.getByLabelText(/6-digit code/), '123456');
    await user.click(screen.getByRole('button', { name: 'Confirm and enable' }));
    await waitFor(() => expect(apiMock).toHaveBeenCalledWith(
      '/api/v1/admin/mfa/totp/confirm',
      { method: 'POST', body: { code: '123456' }, noStore: true },
    ));

    // Recovery codes are shown once with a warning; setup secret disappears.
    expect(await screen.findByText('AAAA-BBBB')).toBeInTheDocument();
    expect(screen.getByText('CCCC-DDDD')).toBeInTheDocument();
    expect(screen.getByText(/shown once/i)).toBeInTheDocument();
    expect(screen.queryByText('JBSWY3DPEHPK3PXP')).toBeNull();
    expect(await screen.findByText('Active')).toBeInTheDocument();
    await waitFor(() => expect(statusCalls).toBe(2));

    await user.click(screen.getByRole('button', { name: 'Copy codes' }));
    await waitFor(() => expect(clipboardWrite).toHaveBeenCalledWith('AAAA-BBBB\nCCCC-DDDD'));
    expect(await screen.findByRole('button', { name: 'Recovery codes copied' })).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Download .txt' }));
    expect(createObjectURLMock).toHaveBeenCalledTimes(1);
    expect(revokeObjectURLMock).toHaveBeenCalledWith('blob:https://admin.test/recovery.txt');

    await user.click(screen.getByRole('button', { name: 'I have saved these codes' }));
    expect(screen.queryByText('AAAA-BBBB')).toBeNull();
    expect(screen.getByText('10')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Disable MFA' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Start setup' })).toBeNull();
  });

  it('maps MFA_CODE_INVALID on confirm and keeps the setup panel open for retry', async () => {
    const user = userEvent.setup();
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/mfa/totp/setup') return Promise.resolve(setupPayload);
      if (path === '/api/v1/admin/mfa/totp/confirm') {
        return Promise.reject(new ApiException(400, 'MFA_CODE_INVALID', 'Invalid authentication code'));
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderPage();
    await user.click(await screen.findByRole('button', { name: 'Start setup' }));
    await screen.findByText('JBSWY3DPEHPK3PXP');
    await user.type(screen.getByLabelText(/6-digit code/), '000000');
    await user.click(screen.getByRole('button', { name: 'Confirm and enable' }));
    expect(await screen.findByText('The authentication code is invalid or was already used.')).toBeInTheDocument();
    expect(screen.getByText('JBSWY3DPEHPK3PXP')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Confirm and enable' })).toBeEnabled();
  });

  it('maps setup/already-enabled errors clearly', async () => {
    const user = userEvent.setup();
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/mfa/totp/setup') {
        return Promise.reject(new ApiException(409, 'MFA_ALREADY_ENABLED', 'already enabled'));
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderPage();
    await user.click(await screen.findByRole('button', { name: 'Start setup' }));
    expect(await screen.findByText('Authenticator MFA is already enabled. Disable it before enrolling again.')).toBeInTheDocument();
  });

  it('disables MFA with password + TOTP or recovery code, confirms in an alertdialog, maps errors, and refreshes status', async () => {
    const user = userEvent.setup();
    let statusCalls = 0;
    const disableCalls: Record<string, unknown>[] = [];
    let phase = 0;
    getStatusMock.mockImplementation(() => {
      statusCalls += 1;
      return Promise.resolve(statusCalls === 1
        ? status({ enrolled: true, confirmed: true, recoveryCodesRemaining: 7 })
        : status());
    });
    apiMock.mockImplementation((path: string, opts?: { method?: string; body?: Record<string, unknown> }) => {
      if (path === '/api/v1/admin/mfa/totp/disable' && opts?.method === 'POST') {
        disableCalls.push(opts.body ?? {});
        if (phase === 0) {
          return Promise.reject(new ApiException(400, 'WRONG_PASSWORD', 'Current password is incorrect'));
        }
        if (phase === 1) {
          return Promise.reject(new ApiException(400, 'MFA_CODE_INVALID', 'Invalid authentication code'));
        }
        return Promise.resolve(undefined);
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderPage();
    expect(await screen.findByText('Active')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Disable MFA' }));

    const dialog = await screen.findByRole('alertdialog', { name: 'Disable authenticator MFA' });
    expect(dialog).toHaveAttribute('aria-modal', 'true');
    const password = within(dialog).getByLabelText(/Current password/);
    expect(password).toHaveFocus();
    expect(password).toHaveAttribute('type', 'password');
    expect(password).toHaveAttribute('autocomplete', 'current-password');
    const codeInput = within(dialog).getByLabelText(/Authenticator code/);
    expect(codeInput).toHaveAttribute('autocomplete', 'one-time-code');

    // Client validation requires both password and code.
    await user.click(within(dialog).getByRole('button', { name: 'Disable MFA' }));
    expect(await within(dialog).findByText('Enter your current password.')).toBeInTheDocument();
    await user.type(password, 'wrong-pw');
    await user.click(within(dialog).getByRole('button', { name: 'Disable MFA' }));
    expect(await within(dialog).findByText('Enter an authenticator code or a recovery code.')).toBeInTheDocument();
    expect(disableCalls).toHaveLength(0);

    await user.type(codeInput, '123456');
    phase = 0;
    await user.click(within(dialog).getByRole('button', { name: 'Disable MFA' }));
    expect(await within(dialog).findByText('Current password is incorrect. Try again.')).toBeInTheDocument();
    expect(screen.getByRole('alertdialog')).toBeInTheDocument();

    phase = 1;
    await user.clear(password);
    await user.type(password, 'right-pw');
    await user.click(within(dialog).getByRole('button', { name: 'Disable MFA' }));
    expect(await within(dialog).findByText('The authentication code is invalid or was already used.')).toBeInTheDocument();

    // Switch to a recovery code; totpCode must be omitted from the payload.
    await user.click(within(dialog).getByRole('button', { name: 'Use recovery code' }));
    const recoveryInput = within(dialog).getByLabelText(/Recovery code/);
    expect(recoveryInput).toHaveAttribute('autocomplete', 'off');
    await user.type(recoveryInput, 'ABCD-EFGH');
    phase = 2;
    await user.click(within(dialog).getByRole('button', { name: 'Disable MFA' }));

    await waitFor(() => expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument());
    expect(disableCalls[disableCalls.length - 1]).toEqual({
      password: 'right-pw',
      recoveryCode: 'ABCD-EFGH',
    });
    expect(disableCalls[disableCalls.length - 1]).not.toHaveProperty('totpCode');
    await waitFor(() => expect(statusCalls).toBe(2));
    expect(await screen.findByText('Not enrolled')).toBeInTheDocument();
    expect(await screen.findByText('Authenticator MFA disabled')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Start setup' })).toBeInTheDocument();
  });
});

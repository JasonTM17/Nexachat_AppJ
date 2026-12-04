import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import LoginPage from '../../src/pages/LoginPage';
import { I18nProvider } from '../../src/i18n';
import { SessionProvider } from '../../src/auth';
import { ApiException, tokenStore } from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return {
    ...actual,
    api: vi.fn(),
    login: vi.fn(),
  };
});

import { api } from '../../src/api';

const renderLogin = () =>
  render(
    <MemoryRouter>
      <I18nProvider>
        <SessionProvider>
          <LoginPage />
        </SessionProvider>
      </I18nProvider>
    </MemoryRouter>,
  );

beforeEach(() => {
  sessionStorage.clear();
  // The language choice persists in localStorage; reset it so the
  // Vietnamese rendering test cannot leak into the English assertions.
  localStorage.clear();
});

describe('LoginPage', () => {
  it('renders the sign-in form with labels', () => {
    renderLogin();
    expect(screen.getByLabelText('Email or phone')).toBeInTheDocument();
    expect(screen.getByLabelText('Password')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Sign in' })).toBeInTheDocument();
  });

  it('renders the brand lockup, welcome hierarchy, and footnote', () => {
    renderLogin();
    expect(screen.getByText('NexaChat Admin')).toBeInTheDocument();
    expect(
      screen.getByRole('heading', { level: 1, name: 'Welcome back' }),
    ).toBeInTheDocument();
    expect(
      screen.getByText('Sign in with an admin account to continue.'),
    ).toBeInTheDocument();
    expect(screen.getByText('Authorized staff only.')).toBeInTheDocument();
  });

  it('renders the login copy in Vietnamese', async () => {
    const user = userEvent.setup();
    renderLogin();
    await user.click(screen.getByRole('radio', { name: 'Tiếng Việt' }));
    expect(
      screen.getByRole('heading', { level: 1, name: 'Chào mừng trở lại' }),
    ).toBeInTheDocument();
    expect(
      screen.getByText('Đăng nhập bằng tài khoản quản trị để tiếp tục.'),
    ).toBeInTheDocument();
    expect(
      screen.getByText('Chỉ dành cho nhân viên được ủy quyền.'),
    ).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Đăng nhập' })).toBeInTheDocument();
  });

  it('shows staff error when login succeeds but /me rejects', async () => {
    const user = userEvent.setup();
    renderLogin();
    (api as ReturnType<typeof vi.fn>).mockRejectedValue(
      new ApiException(403, 'FORBIDDEN', 'no'),
    );
    await user.type(screen.getByLabelText('Email or phone'), '+841234');
    await user.type(screen.getByLabelText('Password'), 'secret');
    await user.click(screen.getByRole('button', { name: 'Sign in' }));
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'This account has no admin access',
    );

    await user.click(screen.getByRole('radio', { name: 'Tiếng Việt' }));
    expect(screen.getByRole('alert')).toHaveTextContent('Tài khoản không có quyền quản trị');
    expect(screen.getByRole('textbox')).toHaveValue('+841234');
    expect(screen.getByLabelText('Mật khẩu')).toHaveValue('secret');
  });

  it('shows a session-expired notice once when api.ts flagged it', () => {
    sessionStorage.setItem('admin.sessionExpired', '1');
    renderLogin();
    expect(screen.getByRole('status')).toHaveTextContent(
      'Your session has expired — please sign in again.',
    );
    // the flag is consumed, not shown again on the next visit
    expect(sessionStorage.getItem('admin.sessionExpired')).toBeNull();
  });

  it('leaves a replacement session intact when the old profile lookup fails', async () => {
    let failLookup!: (reason: ApiException) => void;
    vi.mocked(api).mockReturnValueOnce(new Promise((_resolve, reject) => {
      failLookup = reject;
    }));
    tokenStore.set('session-a', 'refresh-a');
    renderLogin();

    tokenStore.set('session-b', 'refresh-b');
    await act(async () => {
      failLookup(new ApiException(403, 'FORBIDDEN', 'Fixture profile unavailable'));
    });

    expect(tokenStore.access).toBe('session-b');
    expect(tokenStore.refresh).toBe('refresh-b');
  });

  it('escapes user input — phone typed stays a value, never HTML', async () => {
    const user = userEvent.setup();
    const { container } = renderLogin();
    await user.type(screen.getByLabelText('Email or phone'), '<img src=x onerror=alert(1)>');
    expect(container.querySelector('img')).toBeNull();
    expect(screen.getByLabelText('Email or phone')).toHaveValue('<img src=x onerror=alert(1)>');
  });
});

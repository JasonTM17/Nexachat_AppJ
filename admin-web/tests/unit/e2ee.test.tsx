import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import E2eePage from '../../src/pages/E2eePage';
import { I18nProvider } from '../../src/i18n';
import { SessionProvider } from '../../src/auth';
import {
  ApiException,
  type E2eeAdminSnapshot,
  type E2eeConversationSummary,
  type E2eeDeviceRosterEntry,
  type Page,
} from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;

const snapshot = (over: Partial<E2eeAdminSnapshot['settings']> = {}): E2eeAdminSnapshot => ({
  settings: {
    revision: 3,
    activationEnabled: false,
    activationOverride: null,
    envActivationDefault: false,
    requireV2: false,
    settingsUiEnabled: false,
    settingsUiOverride: null,
    maxActiveDevices: 10,
    updatedBy: 'admin-1',
    updatedAt: '2026-12-22T08:00:00Z',
    ...over,
  },
  overview: {
    activeDevices: 12,
    v2CapableDevices: 9,
    revokedDevices: 2,
    usersWithActiveDevice: 7,
    enabledConversations: 4,
    v2Conversations: 3,
    v1Conversations: 1,
    overCapUsers: 0,
  },
});

const pageOf = <T,>(items: T[], over: Partial<Page<T>> = {}): Page<T> => ({
  items,
  page: 0,
  size: 25,
  total: items.length,
  hasMore: false,
  ...over,
});

const convPage = (items: E2eeConversationSummary[] = [], over: Partial<Page<E2eeConversationSummary>> = {}) =>
  pageOf(items, over);

const devicePage = (items: E2eeDeviceRosterEntry[] = []): Page<E2eeDeviceRosterEntry> => pageOf(items);

const renderPage = ({ lang = 'en' }: { lang?: 'en' | 'vi' } = {}) => {
  sessionStorage.setItem('admin.accessToken', 'tok');
  localStorage.setItem('admin.lang', lang);
  return render(
    <MemoryRouter>
      <I18nProvider>
        <SessionProvider>
          <E2eePage />
        </SessionProvider>
      </I18nProvider>
    </MemoryRouter>,
  );
};

beforeEach(() => {
  apiMock.mockReset();
  localStorage.clear();
  sessionStorage.clear();
});

describe('E2eePage', () => {
  it('blocks MODERATOR without requesting E2EE endpoints', async () => {
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ userId: 'mod-1', role: 'MODERATOR', displayName: 'Mod' });
      }
      return Promise.reject(new ApiException(403, 'FORBIDDEN', 'no'));
    });
    renderPage();

    expect(await screen.findByText('Admin access required')).toBeInTheDocument();
    expect(apiMock).not.toHaveBeenCalledWith('/api/v1/admin/e2ee');
  });

  it('shows zero-backdoor notice, KPIs, and updates policy with required reason', async () => {
    const user = userEvent.setup();
    let current = snapshot();
    apiMock.mockImplementation((path: string, opts?: { method?: string; body?: Record<string, unknown> }) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ userId: 'admin-1', role: 'ADMIN', displayName: 'Root' });
      }
      if (path === '/api/v1/admin/e2ee') {
        return Promise.resolve(current);
      }
      if (path.startsWith('/api/v1/admin/e2ee/conversations?')) {
        return Promise.resolve(convPage());
      }
      if (path.startsWith('/api/v1/admin/e2ee/devices?')) {
        return Promise.resolve(devicePage());
      }
      if (path === '/api/v1/admin/e2ee/settings' && opts?.method === 'PATCH') {
        current = snapshot({
          revision: 4,
          activationEnabled: true,
          activationOverride: true,
          requireV2: true,
          settingsUiEnabled: true,
          settingsUiOverride: true,
          maxActiveDevices: 12,
        });
        return Promise.resolve(current);
      }
      if (path.startsWith('/api/v1/admin/e2ee/over-cap?')) {
        return Promise.resolve({ maxActiveDevices: 10, items: [], page: 0, size: 25, total: 0, hasMore: false });
      }
      if (path.startsWith('/api/v1/admin/e2ee/policy/history?')) {
        return Promise.resolve(convPage());
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });

    renderPage();
    expect(await screen.findByText('Zero-backdoor end-to-end encryption')).toBeInTheDocument();
    expect(screen.getByText('75% of active devices')).toBeInTheDocument();
    expect(screen.getByText('3 v2 · 1 v1')).toBeInTheDocument();

    await user.selectOptions(screen.getByLabelText('Allow new E2EE activations'), 'on');
    await user.selectOptions(screen.getByLabelText('Android encryption settings UI'), 'on');
    await user.click(screen.getByRole('checkbox', { name: /Require signed E2EE v2/i }));
    const maxInput = screen.getByLabelText('Max active devices per user');
    await user.clear(maxInput);
    await user.type(maxInput, '12');
    await user.click(screen.getByRole('button', { name: 'Save policy' }));

    const reason = await screen.findByLabelText(/Reason/i);
    await user.type(reason, 'Enable signed v2 pilot');
    await user.click(screen.getByRole('button', { name: 'Confirm' }));

    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/e2ee/settings', {
        method: 'PATCH',
        body: {
          expectedRevision: 3,
          activationEnabled: true,
          requireV2: true,
          settingsUiEnabled: true,
          maxActiveDevices: 12,
          reason: 'Enable signed v2 pilot',
        },
      }),
    );
    expect(await screen.findByText('Encryption policy updated')).toBeInTheDocument();
    expect(screen.getByText('Revision #4')).toBeInTheDocument();
  });

  it('surfaces conflict banner and reloads on E2EE_SETTINGS_CONFLICT', async () => {
    const user = userEvent.setup();
    let getCount = 0;
    apiMock.mockImplementation((path: string, opts?: { method?: string }) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ userId: 'admin-1', role: 'ADMIN', displayName: 'Root' });
      }
      if (path === '/api/v1/admin/e2ee') {
        getCount += 1;
        return Promise.resolve(getCount > 1 ? snapshot({ revision: 5 }) : snapshot({ revision: 3 }));
      }
      if (path.startsWith('/api/v1/admin/e2ee/conversations?')) {
        return Promise.resolve(convPage());
      }
      if (path.startsWith('/api/v1/admin/e2ee/devices?')) {
        return Promise.resolve(devicePage());
      }
      if (path === '/api/v1/admin/e2ee/settings' && opts?.method === 'PATCH') {
        return Promise.reject(new ApiException(409, 'E2EE_SETTINGS_CONFLICT', 'stale'));
      }
      if (path.startsWith('/api/v1/admin/e2ee/over-cap?')) {
        return Promise.resolve({ maxActiveDevices: 10, items: [], page: 0, size: 25, total: 0, hasMore: false });
      }
      if (path.startsWith('/api/v1/admin/e2ee/policy/history?')) {
        return Promise.resolve(convPage());
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });

    renderPage();
    await screen.findByText('Revision #3');
    await user.click(screen.getByRole('checkbox', { name: /Require signed E2EE v2/i }));
    await user.click(screen.getByRole('button', { name: 'Save policy' }));
    await user.type(await screen.findByLabelText(/Reason/i), 'test conflict');
    await user.click(screen.getByRole('button', { name: 'Confirm' }));

    expect(await screen.findByText(/Another administrator updated encryption settings first/)).toBeInTheDocument();
    expect(await screen.findByText('Revision #5')).toBeInTheDocument();
  });

  it('disables an encrypted conversation with required reason', async () => {
    const user = userEvent.setup();
    const conv: E2eeConversationSummary = {
      conversationId: 'conv-1',
      members: [{ id: 'u1', displayName: 'An' }, { id: 'u2', displayName: 'Binh' }],
      e2eeEnabled: true,
      e2eeVersion: 2,
      encryptedMessageCount: 42,
      createdAt: '2026-12-20T00:00:00Z',
      lastMessageAt: '2026-12-22T07:00:00Z',
    };
    apiMock.mockImplementation((path: string, opts?: { method?: string }) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ userId: 'admin-1', role: 'ADMIN', displayName: 'Root' });
      }
      if (path === '/api/v1/admin/e2ee') return Promise.resolve(snapshot());
      if (path.startsWith('/api/v1/admin/e2ee/conversations?')) {
        return Promise.resolve(convPage([conv]));
      }
      if (path.startsWith('/api/v1/admin/e2ee/devices?')) {
        return Promise.resolve(devicePage());
      }
      if (path === '/api/v1/admin/e2ee/conversations/conv-1/disable' && opts?.method === 'POST') {
        return Promise.resolve(undefined);
      }
      if (path.startsWith('/api/v1/admin/e2ee/over-cap?')) {
        return Promise.resolve({ maxActiveDevices: 10, items: [], page: 0, size: 25, total: 0, hasMore: false });
      }
      if (path.startsWith('/api/v1/admin/e2ee/policy/history?')) {
        return Promise.resolve(convPage());
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });

    renderPage();
    expect(await screen.findByText('An · Binh')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /Disable E2EE/ }));
    await user.type(await screen.findByLabelText(/Reason/i), 'Emergency incident');
    await user.click(screen.getByRole('button', { name: 'Confirm' }));

    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/e2ee/conversations/conv-1/disable', {
        method: 'POST',
        body: { reason: 'Emergency incident' },
      }),
    );
    expect(await screen.findByText('Encryption disabled for conversation')).toBeInTheDocument();
  });

  it('filters conversations by state, version, and debounced search and resets page', async () => {
    const user = userEvent.setup();
    const enabled: E2eeConversationSummary = {
      conversationId: 'conv-1',
      members: [{ id: 'u1', displayName: 'An' }, { id: 'u2', displayName: 'Binh' }],
      e2eeEnabled: true,
      e2eeVersion: 2,
      encryptedMessageCount: 5,
      createdAt: '2026-12-20T00:00:00Z',
      lastMessageAt: '2026-12-22T07:00:00Z',
    };
    const disabled: E2eeConversationSummary = {
      conversationId: '22222222-2222-2222-2222-222222222222',
      members: [{ id: 'u3', displayName: 'Alice' }],
      e2eeEnabled: false,
      e2eeVersion: 2,
      encryptedMessageCount: 3,
      createdAt: '2026-12-19T00:00:00Z',
      lastMessageAt: '2026-12-21T00:00:00Z',
    };
    const convCalls: string[] = [];
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ userId: 'admin-1', role: 'ADMIN', displayName: 'Root' });
      }
      if (path === '/api/v1/admin/e2ee') return Promise.resolve(snapshot());
      if (path.startsWith('/api/v1/admin/e2ee/devices?')) return Promise.resolve(devicePage());
      if (path.startsWith('/api/v1/admin/e2ee/conversations?')) {
        convCalls.push(path);
        if (path.includes('state=DISABLED')) return Promise.resolve(convPage([disabled]));
        return Promise.resolve(convPage([enabled], { total: 60, hasMore: true }));
      }
      if (path.startsWith('/api/v1/admin/e2ee/over-cap?')) {
        return Promise.resolve({ maxActiveDevices: 10, items: [], page: 0, size: 25, total: 0, hasMore: false });
      }
      if (path.startsWith('/api/v1/admin/e2ee/policy/history?')) {
        return Promise.resolve(convPage());
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });

    renderPage();
    expect(await screen.findByText('An · Binh')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Next' }));
    await waitFor(() => expect(convCalls.some((p) => p.includes('page=1'))).toBe(true));

    await user.selectOptions(screen.getByLabelText('State'), 'DISABLED');
    expect(await screen.findByText('Alice')).toBeInTheDocument();
    expect(screen.getByText('Disabled')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Disable E2EE' })).not.toBeInTheDocument();
    await waitFor(() => {
      const last = convCalls[convCalls.length - 1];
      expect(last).toContain('state=DISABLED');
      expect(last).toContain('page=0');
    });

    await user.selectOptions(screen.getByLabelText('Protocol'), '2');
    await waitFor(() =>
      expect(convCalls.some((p) => p.includes('state=DISABLED') && p.includes('version=2'))).toBe(true),
    );

    await user.type(screen.getByLabelText('Search conversations'), 'ali');
    await waitFor(
      () => expect(convCalls.some((p) => p.includes('q=ali') && p.includes('page=0'))).toBe(true),
      { timeout: 3000 },
    );
  });

  it('shows an inline error with retry when a filtered conversation request fails over previous rows', async () => {
    const user = userEvent.setup();
    const enabled: E2eeConversationSummary = {
      conversationId: 'conv-1',
      members: [{ id: 'u1', displayName: 'An' }],
      e2eeEnabled: true,
      e2eeVersion: 2,
      encryptedMessageCount: 5,
      createdAt: '2026-12-20T00:00:00Z',
      lastMessageAt: '2026-12-22T07:00:00Z',
    };
    let fail = false;
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ userId: 'admin-1', role: 'ADMIN', displayName: 'Root' });
      }
      if (path === '/api/v1/admin/e2ee') return Promise.resolve(snapshot());
      if (path.startsWith('/api/v1/admin/e2ee/devices?')) return Promise.resolve(devicePage());
      if (path.startsWith('/api/v1/admin/e2ee/conversations?')) {
        return fail
          ? Promise.reject(new ApiException(500, 'X', 'boom'))
          : Promise.resolve(convPage([enabled]));
      }
      if (path.startsWith('/api/v1/admin/e2ee/over-cap?')) {
        return Promise.resolve({ maxActiveDevices: 10, items: [], page: 0, size: 25, total: 0, hasMore: false });
      }
      if (path.startsWith('/api/v1/admin/e2ee/policy/history?')) {
        return Promise.resolve(convPage());
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderPage();
    expect(await screen.findByText('An')).toBeInTheDocument();

    fail = true;
    await user.selectOptions(screen.getByLabelText('State'), 'DISABLED');
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'NexaChat could not complete the request. Try again in a moment.',
    );
    // Stale row remains labelled by the inline error, not silently presented as filtered data.
    expect(screen.getByText('An')).toBeInTheDocument();

    fail = false;
    await user.click(screen.getByRole('button', { name: 'Retry' }));
    await waitFor(() => expect(screen.queryByRole('alert')).toBeNull());
  });

  it('does not snap a failed new filter back to the previous filter page', async () => {
    const user = userEvent.setup();
    let failDisabled = false;
    const convCalls: string[] = [];
    const conv: E2eeConversationSummary = {
      conversationId: 'conv-1',
      members: [{ id: 'u1', displayName: 'An' }],
      e2eeEnabled: true,
      e2eeVersion: 2,
      encryptedMessageCount: 5,
      createdAt: '2026-12-20T00:00:00Z',
      lastMessageAt: '2026-12-22T07:00:00Z',
    };
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ userId: 'admin-1', role: 'ADMIN', displayName: 'Root' });
      }
      if (path === '/api/v1/admin/e2ee') return Promise.resolve(snapshot());
      if (path.startsWith('/api/v1/admin/e2ee/devices?')) return Promise.resolve(devicePage());
      if (path.startsWith('/api/v1/admin/e2ee/conversations?')) {
        convCalls.push(path);
        if (failDisabled && path.includes('state=DISABLED')) {
          return Promise.reject(new ApiException(500, 'X', 'boom'));
        }
        const page = path.includes('page=1') ? 1 : 0;
        return Promise.resolve(convPage([conv], { total: 60, hasMore: true, page }));
      }
      if (path.startsWith('/api/v1/admin/e2ee/over-cap?')) {
        return Promise.resolve({ maxActiveDevices: 10, items: [], page: 0, size: 25, total: 0, hasMore: false });
      }
      if (path.startsWith('/api/v1/admin/e2ee/policy/history?')) {
        return Promise.resolve(convPage());
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderPage();
    expect(await screen.findByText('An')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Next' }));
    expect(await screen.findByText('2 / 3')).toBeInTheDocument();

    failDisabled = true;
    await user.selectOptions(screen.getByLabelText('State'), 'DISABLED');
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'NexaChat could not complete the request. Try again in a moment.',
    );
    // Let any mistaken page snap-back request start before asserting.
    await new Promise((resolve) => setTimeout(resolve, 50));
    expect(convCalls.some((p) => p.includes('state=DISABLED') && p.includes('page=0'))).toBe(true);
    expect(
      convCalls.some((p) => p.includes('state=DISABLED') && p.includes('page=1')),
    ).toBe(false);
  });

  it('lists global E2EE devices with filters, public fingerprints, and user links', async () => {
    const user = userEvent.setup();
    const userId = '11111111-1111-1111-1111-111111111111';
    const device: E2eeDeviceRosterEntry = {
      id: 'dev-1',
      userId,
      userName: 'Alice',
      fingerprint: 'AAAA:BBBB:CCCC:DDDD:EEEE:FFFF',
      signingKeyFingerprint: '1111:2222:3333:4444:5555:6666',
      supportsV2: true,
      createdAt: '2026-12-20T00:00:00Z',
      revokedAt: null,
    };
    const deviceCalls: string[] = [];
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ userId: 'admin-1', role: 'ADMIN', displayName: 'Root' });
      }
      if (path === '/api/v1/admin/e2ee') return Promise.resolve(snapshot());
      if (path.startsWith('/api/v1/admin/e2ee/conversations?')) return Promise.resolve(convPage());
      if (path.startsWith('/api/v1/admin/e2ee/devices?')) {
        deviceCalls.push(path);
        return Promise.resolve(devicePage([device]));
      }
      if (path.startsWith('/api/v1/admin/e2ee/over-cap?')) {
        return Promise.resolve({ maxActiveDevices: 10, items: [], page: 0, size: 25, total: 0, hasMore: false });
      }
      if (path.startsWith('/api/v1/admin/e2ee/policy/history?')) {
        return Promise.resolve(convPage());
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });

    renderPage();
    const link = await screen.findByRole('link', { name: 'Alice' });
    expect(link).toHaveAttribute('href', `/users?userId=${userId}`);
    expect(screen.getByText('AAAA:BBBB:CCCC:DDDD:EEEE:FFFF')).toBeInTheDocument();
    expect(screen.getByText('1111:2222:3333:4444:5555:6666')).toBeInTheDocument();
    expect(screen.getAllByText('v2 signed').length).toBeGreaterThan(0);
    expect(screen.getByText('All registered devices')).toBeInTheDocument();

    await user.selectOptions(screen.getByLabelText('Device status'), 'REVOKED');
    await waitFor(() => expect(deviceCalls.some((p) => p.includes('status=REVOKED'))).toBe(true));
    await user.selectOptions(screen.getByLabelText('Protocol support'), 'false');
    await waitFor(() =>
      expect(deviceCalls.some((p) => p.includes('status=REVOKED') && p.includes('supportsV2=false'))).toBe(true),
    );

    const userIdInput = screen.getByLabelText('User ID');
    await user.type(userIdInput, userId);
    await waitFor(() => expect(deviceCalls.some((p) => p.includes(`userId=${userId}`))).toBe(true), {
      timeout: 3000,
    });

    await user.clear(userIdInput);
    await user.type(userIdInput, 'not-a-uuid');
    expect(await screen.findByText('Enter a full user ID (UUID).')).toBeInTheDocument();
    await new Promise((resolve) => setTimeout(resolve, 400));
    expect(deviceCalls.some((p) => p.includes('not-a-uuid'))).toBe(false);
  });

  it('shows the over-cap users notice on the policy card', async () => {
    const base = snapshot({ maxActiveDevices: 10 });
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ userId: 'admin-1', role: 'ADMIN', displayName: 'Root' });
      }
      if (path === '/api/v1/admin/e2ee') {
        return Promise.resolve({ ...base, overview: { ...base.overview, overCapUsers: 2 } });
      }
      if (path.startsWith('/api/v1/admin/e2ee/conversations?')) return Promise.resolve(convPage());
      if (path.startsWith('/api/v1/admin/e2ee/devices?')) return Promise.resolve(devicePage());
      if (path.startsWith('/api/v1/admin/e2ee/over-cap?')) {
        return Promise.resolve({ maxActiveDevices: 10, items: [], page: 0, size: 25, total: 0, hasMore: false });
      }
      if (path.startsWith('/api/v1/admin/e2ee/policy/history?')) {
        return Promise.resolve(convPage());
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });

    renderPage();
    expect(await screen.findByText('2 user(s) exceed the current limit of 10 active devices.')).toBeInTheDocument();
    expect(screen.getByText('Over cap: 2')).toBeInTheDocument();
  });

  it('renders the new E2EE filter and roster labels in Vietnamese', async () => {
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ userId: 'admin-1', role: 'ADMIN', displayName: 'Root' });
      }
      if (path === '/api/v1/admin/e2ee') return Promise.resolve(snapshot());
      if (path.startsWith('/api/v1/admin/e2ee/conversations?')) return Promise.resolve(convPage());
      if (path.startsWith('/api/v1/admin/e2ee/devices?')) return Promise.resolve(devicePage());
      if (path.startsWith('/api/v1/admin/e2ee/over-cap?')) {
        return Promise.resolve({ maxActiveDevices: 10, items: [], page: 0, size: 25, total: 0, hasMore: false });
      }
      if (path.startsWith('/api/v1/admin/e2ee/policy/history?')) {
        return Promise.resolve(convPage());
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });

    renderPage({ lang: 'vi' });
    expect(await screen.findByText('Tất cả thiết bị đã đăng ký')).toBeInTheDocument();
    expect(screen.getByText('ID người dùng')).toBeInTheDocument();
    expect(screen.getByLabelText('Trạng thái')).toBeInTheDocument();
    expect(screen.getByLabelText('Hỗ trợ giao thức')).toBeInTheDocument();
  });

  it('keeps unsaved policy edits across Refresh and recovers a failed page turn', async () => {
    const user = userEvent.setup();
    let failNextPage = false;
    let e2eeGets = 0;
    let convPages: string[] = [];
    const conv: E2eeConversationSummary = {
      conversationId: 'conv-1',
      members: [{ id: 'u1', displayName: 'An' }],
      e2eeEnabled: true,
      e2eeVersion: 2,
      encryptedMessageCount: 5,
      createdAt: '2026-12-20T00:00:00Z',
      lastMessageAt: '2026-12-22T07:00:00Z',
    };
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ userId: 'admin-1', role: 'ADMIN', displayName: 'Root' });
      }
      if (path === '/api/v1/admin/e2ee') {
        e2eeGets += 1;
        return Promise.resolve(snapshot({ revision: 3 + e2eeGets - 1 }));
      }
      if (path.startsWith('/api/v1/admin/e2ee/conversations?')) {
        convPages.push(path);
        if (failNextPage && path.includes('page=1')) {
          return Promise.reject(new ApiException(500, 'X', 'boom'));
        }
        return Promise.resolve(convPage([conv], { total: 60, hasMore: true }));
      }
      if (path.startsWith('/api/v1/admin/e2ee/devices?')) {
        return Promise.resolve(devicePage());
      }
      if (path.startsWith('/api/v1/admin/e2ee/over-cap?')) {
        return Promise.resolve({ maxActiveDevices: 10, items: [], page: 0, size: 25, total: 0, hasMore: false });
      }
      if (path.startsWith('/api/v1/admin/e2ee/policy/history?')) {
        return Promise.resolve(convPage());
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });

    renderPage();
    await screen.findByText('An');
    const activation = screen.getByLabelText('Allow new E2EE activations') as HTMLSelectElement;
    await user.selectOptions(activation, 'on');
    expect(activation.value).toBe('on');

    await user.click(screen.getByRole('button', { name: 'Refresh' }));
    await waitFor(() => expect(e2eeGets).toBe(2));
    expect(activation.value).toBe('on');
    expect(screen.getByText('Revision #4')).toBeInTheDocument();

    failNextPage = true;
    await user.click(screen.getByRole('button', { name: 'Next' }));
    await waitFor(() => expect(convPages.filter((p) => p.includes('page=1')).length).toBe(1));
    // The pager snaps back to page 1 (loaded rows), so a second Next click issues a new request.
    await waitFor(() => expect(convPages[convPages.length - 1]).toContain('page=0'));
    failNextPage = false;
    await user.click(screen.getByRole('button', { name: 'Next' }));
    await waitFor(() => expect(convPages.filter((p) => p.includes('page=1')).length).toBe(2));
  });
});

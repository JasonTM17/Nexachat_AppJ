import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, useLocation } from 'react-router-dom';
import E2eePage from '../../src/pages/E2eePage';
import { I18nProvider } from '../../src/i18n';
import { SessionProvider } from '../../src/auth';
import {
  ApiException,
  type E2eeAdminSnapshot,
  type E2eeConversationDetail,
  type E2eeConversationSummary,
  type E2eeDeviceRosterEntry,
  type E2eeOverCapPage,
  type E2eePolicyHistoryEntry,
  type Page,
} from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;

function LocationProbe() {
  const location = useLocation();
  return <span data-testid="location">{location.pathname + location.search}</span>;
}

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
    updatedReason: 'Enable signed v2 pilot',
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
    overCapUsers: 1,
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

const CONV_ID = '11111111-1111-4111-8111-111111111111';

const conv = (over: Partial<E2eeConversationSummary> = {}): E2eeConversationSummary => ({
  conversationId: CONV_ID,
  members: [{ id: 'u1', displayName: 'An' }, { id: 'u2', displayName: 'Binh' }],
  e2eeEnabled: true,
  e2eeVersion: 2,
  encryptedMessageCount: 42,
  createdAt: '2026-12-20T00:00:00Z',
  lastMessageAt: '2026-12-22T07:00:00Z',
  ...over,
});

const emptyOverCap = (): E2eeOverCapPage => ({
  maxActiveDevices: 10,
  items: [],
  page: 0,
  size: 25,
  total: 0,
  hasMore: false,
});

const activeDevice: E2eeDeviceRosterEntry = {
  id: 'dev-active',
  userId: 'user-1',
  userName: 'Alice',
  fingerprint: 'AAAA:BBBB:CCCC:DDDD:EEEE:FFFF',
  signingKeyFingerprint: '1111:2222:3333:4444:5555:6666',
  supportsV2: true,
  createdAt: '2026-12-20T00:00:00Z',
  revokedAt: null,
  revokedBy: null,
  revokeReason: null,
};

const revokedDevice: E2eeDeviceRosterEntry = {
  id: 'dev-revoked',
  userId: 'user-2',
  userName: 'Bob',
  fingerprint: '9999:8888:7777:6666:5555:4444',
  signingKeyFingerprint: null,
  supportsV2: false,
  createdAt: '2026-12-18T00:00:00Z',
  revokedAt: '2026-12-21T09:00:00Z',
  revokedBy: 'admin-9',
  revokeReason: 'Lost device',
};

const overCapPage = (): E2eeOverCapPage => ({
  maxActiveDevices: 10,
  items: [
    {
      userId: 'u-over',
      userName: 'Over User',
      activeDeviceCount: 12,
      overBy: 2,
      devices: [
        {
          id: 'd-over-1',
          fingerprint: 'FP-OVER-1',
          signingKeyFingerprint: 'SIG-OVER-1',
          supportsV2: true,
          createdAt: '2026-12-19T00:00:00Z',
        },
        {
          id: 'd-over-2',
          fingerprint: 'FP-OVER-2',
          signingKeyFingerprint: null,
          supportsV2: false,
          createdAt: '2026-12-18T00:00:00Z',
        },
      ],
    },
  ],
  page: 0,
  size: 25,
  total: 1,
  hasMore: false,
});

const detail = (over: Partial<E2eeConversationDetail> = {}): E2eeConversationDetail => ({
  conversationId: CONV_ID,
  type: 'DIRECT',
  title: 'An & Binh',
  e2eeEnabled: true,
  e2eeVersion: 2,
  memberCount: 2,
  members: [
    {
      userId: 'u1',
      displayName: 'An',
      activeDeviceCount: 1,
      revokedDeviceCount: 1,
      hasActiveDevice: true,
      allActiveSupportV2: true,
      devices: [
        {
          id: 'd-a1',
          fingerprint: 'FP-A-ACTIVE',
          signingKeyFingerprint: 'SIG-A-ACTIVE',
          supportsV2: true,
          createdAt: '2026-12-20T00:00:00Z',
          revokedAt: null,
          revokedBy: null,
          revokeReason: null,
        },
        {
          id: 'd-a2',
          fingerprint: 'FP-A-REVOKED',
          signingKeyFingerprint: null,
          supportsV2: false,
          createdAt: '2026-12-10T00:00:00Z',
          revokedAt: '2026-12-21T00:00:00Z',
          revokedBy: 'admin-1',
          revokeReason: 'Old install',
        },
      ],
    },
    {
      userId: 'u2',
      displayName: 'Binh',
      activeDeviceCount: 2,
      revokedDeviceCount: 0,
      hasActiveDevice: true,
      allActiveSupportV2: false,
      devices: [
        {
          id: 'd-b1',
          fingerprint: 'FP-B-1',
          signingKeyFingerprint: null,
          supportsV2: false,
          createdAt: '2026-12-19T00:00:00Z',
          revokedAt: null,
          revokedBy: null,
          revokeReason: null,
        },
        {
          id: 'd-b2',
          fingerprint: 'FP-B-2',
          signingKeyFingerprint: 'SIG-B-2',
          supportsV2: true,
          createdAt: '2026-12-18T00:00:00Z',
          revokedAt: null,
          revokedBy: null,
          revokeReason: null,
        },
      ],
    },
  ],
  deviceSummary: {
    activeDevices: 3,
    revokedDevices: 1,
    v2CapableActiveDevices: 2,
    allMembersHaveActiveDevice: true,
    allActiveDevicesSupportV2: false,
  },
  revocationSummary: {
    revokedDevices: 1,
    activeDevices: 3,
    membersWithRevokedDevices: 1,
    lastRevokedAt: '2026-12-21T00:00:00Z',
  },
  encryptedMessageCount: 42,
  createdAt: '2026-12-20T00:00:00Z',
  lastMessageAt: '2026-12-22T07:00:00Z',
  ...over,
});

const historyEntry = (over: Partial<E2eePolicyHistoryEntry> = {}): E2eePolicyHistoryEntry => ({
  id: 10,
  revision: 4,
  actorId: 'admin-1',
  actorName: 'Root',
  actorRole: 'ADMIN',
  before: {
    revision: 3,
    activationEnabled: false,
    activationOverride: null,
    requireV2: false,
    settingsUiEnabled: false,
    settingsUiOverride: null,
    maxActiveDevices: 10,
  },
  after: {
    revision: 4,
    activationEnabled: true,
    activationOverride: true,
    requireV2: true,
    settingsUiEnabled: false,
    settingsUiOverride: null,
    maxActiveDevices: 12,
  },
  reason: 'Initial rollout',
  createdAt: '2026-12-22T08:05:00Z',
  ...over,
});

const renderPage = (entry = '/e2ee') => {
  sessionStorage.setItem('admin.accessToken', 'tok');
  return render(
    <I18nProvider>
      <MemoryRouter initialEntries={[entry]}>
        <SessionProvider>
          <E2eePage />
          <LocationProbe />
        </SessionProvider>
      </MemoryRouter>
    </I18nProvider>,
  );
};

type Routes = {
  snapshot?: () => E2eeAdminSnapshot;
  conversations?: string[];
  devices?: string[];
  overCap?: string[];
  history?: string[];
  devicePage?: Page<E2eeDeviceRosterEntry>;
  convPage?: Page<E2eeConversationSummary>;
  overCapPage?: () => E2eeOverCapPage;
  historyPage?: () => Page<E2eePolicyHistoryEntry>;
  conversationDetail?: () => E2eeConversationDetail | Promise<E2eeConversationDetail>;
  patchSettings?: (body: Record<string, unknown>) => E2eeAdminSnapshot;
  revokeDevice?: (id: string, body: Record<string, unknown>) => Promise<unknown> | unknown;
  revokeAll?: (userId: string, body: Record<string, unknown>) => Promise<unknown> | unknown;
};

function stubRoutes(routes: Routes = {}) {
  const state = {
    snapshot: routes.snapshot ?? (() => snapshot()),
  };
  apiMock.mockImplementation((path: string, opts?: { method?: string; body?: Record<string, unknown> }) => {
    if (path === '/api/v1/admin/me') {
      return Promise.resolve({ userId: 'admin-1', role: 'ADMIN', displayName: 'Root' });
    }
    if (path === '/api/v1/admin/e2ee') return Promise.resolve(state.snapshot());
    if (path.startsWith('/api/v1/admin/e2ee/conversations?')) {
      routes.conversations?.push(path);
      return Promise.resolve(routes.convPage ?? pageOf([conv()]));
    }
    if (path.startsWith('/api/v1/admin/e2ee/devices?')) {
      routes.devices?.push(path);
      return Promise.resolve(routes.devicePage ?? pageOf([activeDevice, revokedDevice]));
    }
    if (path.startsWith('/api/v1/admin/e2ee/over-cap?')) {
      routes.overCap?.push(path);
      return Promise.resolve(routes.overCapPage ? routes.overCapPage() : emptyOverCap());
    }
    if (path.startsWith('/api/v1/admin/e2ee/policy/history?')) {
      routes.history?.push(path);
      return Promise.resolve(routes.historyPage ? routes.historyPage() : pageOf<E2eePolicyHistoryEntry>([]));
    }
    if (/^\/api\/v1\/admin\/e2ee\/conversations\/[^/]+$/.test(path)) {
      try {
        const result = routes.conversationDetail ? routes.conversationDetail() : detail();
        return Promise.resolve(result);
      } catch (err) {
        return Promise.reject(err);
      }
    }
    if (path === '/api/v1/admin/e2ee/settings' && opts?.method === 'PATCH') {
      const body = opts.body ?? {};
      if (routes.patchSettings) {
        const next = routes.patchSettings(body);
        state.snapshot = () => next;
        return Promise.resolve(next);
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    }
    const revokeMatch = /^\/api\/v1\/admin\/e2ee\/devices\/([^/]+)\/revoke$/.exec(path);
    if (revokeMatch && opts?.method === 'POST') {
      try {
        const out = routes.revokeDevice ? routes.revokeDevice(revokeMatch[1], opts.body ?? {}) : undefined;
        return Promise.resolve(out);
      } catch (err) {
        return Promise.reject(err);
      }
    }
    const revokeAllMatch = /^\/api\/v1\/admin\/e2ee\/users\/([^/]+)\/revoke-all$/.exec(path);
    if (revokeAllMatch && opts?.method === 'POST') {
      try {
        const out = routes.revokeAll ? routes.revokeAll(revokeAllMatch[1], opts.body ?? {}) : { userId: revokeAllMatch[1], revokedCount: 0, revokedDeviceIds: [], revokedAt: '2026-12-22T09:00:00Z' };
        return Promise.resolve(out);
      } catch (err) {
        return Promise.reject(err);
      }
    }
    return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
  });
  return state;
}

beforeEach(() => {
  apiMock.mockReset();
  localStorage.clear();
  sessionStorage.clear();
});

describe('E2EE fleet: device roster filters, provenance, and revoke', () => {
  it('supports deviceId/q/user filters, shows revokedBy/revokeReason, and revokes active devices with a required reason', async () => {
    const user = userEvent.setup();
    const deviceCalls: string[] = [];
    stubRoutes({ devices: deviceCalls });
    renderPage();

    expect(await screen.findByText('Alice')).toBeInTheDocument();
    expect(screen.getByText('AAAA:BBBB:CCCC:DDDD:EEEE:FFFF')).toBeInTheDocument();
    expect(screen.getByText('admin-9')).toBeInTheDocument();
    expect(screen.getByText('Lost device')).toBeInTheDocument();

    const activeRow = screen.getByText('AAAA:BBBB:CCCC:DDDD:EEEE:FFFF').closest('tr') as HTMLElement;
    const revokedRow = screen.getByText('9999:8888:7777:6666:5555:4444').closest('tr') as HTMLElement;
    const revokeActive = within(activeRow).getByRole('button', { name: /Revoke device/ });
    const revokeRevoked = within(revokedRow).getByRole('button', { name: /Revoke device/ });
    expect(revokeActive).toBeEnabled();
    expect(revokeRevoked).toBeDisabled();

    const deviceIdInput = screen.getByLabelText('Device ID');
    await user.type(deviceIdInput, '11111111-1111-4111-8111-111111111111');
    await waitFor(() => expect(deviceCalls.some(
      (p) => p.includes('deviceId=11111111-1111-4111-8111-111111111111') && p.includes('page=0'),
    )).toBe(true), { timeout: 3000 });

    await user.clear(deviceIdInput);
    await user.type(deviceIdInput, 'not-a-uuid');
    expect(await screen.findByText('Enter a full device ID (UUID).')).toBeInTheDocument();
    await new Promise((resolve) => setTimeout(resolve, 350));
    expect(deviceCalls.some((p) => p.includes('not-a-uuid'))).toBe(false);

    await user.clear(deviceIdInput);
    const searchInput = screen.getByLabelText('Search devices');
    await user.type(searchInput, 'alice');
    await waitFor(() => expect(deviceCalls.some((p) => p.includes('q=alice'))).toBe(true), { timeout: 3000 });

    const refreshedRow = (await screen.findByText('AAAA:BBBB:CCCC:DDDD:EEEE:FFFF')).closest('tr') as HTMLElement;
    await user.click(within(refreshedRow).getByRole('button', { name: /Revoke device/ }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Revoke this device key?' });
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    expect(await within(dialog).findByText('A reason is required')).toBeInTheDocument();
    await user.type(within(dialog).getByLabelText(/Reason/), 'Lost phone');
    const beforeRevoke = deviceCalls.length;
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));

    await waitFor(() => expect(apiMock).toHaveBeenCalledWith(
      '/api/v1/admin/e2ee/devices/dev-active/revoke',
      { method: 'POST', body: { reason: 'Lost phone' } },
    ));
    expect(await screen.findByText('E2EE device revoked')).toBeInTheDocument();
    await waitFor(() => expect(deviceCalls.length).toBeGreaterThan(beforeRevoke));
  });

  it('surfaces 404 on revoke and refreshes the roster', async () => {
    const user = userEvent.setup();
    const deviceCalls: string[] = [];
    stubRoutes({
      devices: deviceCalls,
      revokeDevice: () => {
        throw new ApiException(404, 'NOT_FOUND', 'E2EE device not found');
      },
    });
    renderPage();
    await screen.findByText('Alice');
    const activeRow = screen.getByText('AAAA:BBBB:CCCC:DDDD:EEEE:FFFF').closest('tr') as HTMLElement;
    const before = deviceCalls.length;
    await user.click(within(activeRow).getByRole('button', { name: /Revoke device/ }));
    await user.type(await screen.findByLabelText(/Reason/), 'cleanup');
    await user.click(screen.getByRole('button', { name: 'Confirm' }));
    expect(await screen.findByText('The item is no longer available. Refresh and try again.')).toBeInTheDocument();
    await waitFor(() => expect(deviceCalls.length).toBeGreaterThan(before));
  });
});

describe('E2EE fleet: over-cap users', () => {
  it('lists over-cap users with safe fingerprints, searches, revokes one device, and revokes all with a reason showing revokedCount', async () => {
    const user = userEvent.setup();
    const overCalls: string[] = [];
    const overPage = overCapPage();
    stubRoutes({
      devicePage: pageOf([]),
      overCap: overCalls,
      overCapPage: () => overPage,
      revokeAll: (userId, body) => {
        expect(userId).toBe('u-over');
        expect(body).toEqual({ reason: 'Quota cleanup' });
        return {
          userId,
          revokedCount: 2,
          revokedDeviceIds: ['d-over-1', 'd-over-2'],
          revokedAt: '2026-12-22T10:00:00Z',
        };
      },
    });
    renderPage();

    expect(await screen.findByText('Over User')).toBeInTheDocument();
    expect(screen.getByText('Current limit: 10 active devices')).toBeInTheDocument();
    expect(screen.getByText('1 user(s) over cap')).toBeInTheDocument();
    expect(screen.getByText('FP-OVER-1')).toBeInTheDocument();
    expect(screen.getByText('SIG-OVER-1')).toBeInTheDocument();
    expect(screen.getByText('FP-OVER-2')).toBeInTheDocument();
    expect(screen.getByText('Active devices: 12')).toBeInTheDocument();
    expect(screen.getByText('Over by: +2')).toBeInTheDocument();

    const search = screen.getByLabelText('Search over-cap users');
    await user.type(search, 'over');
    await waitFor(() => expect(overCalls.some(
      (p) => p.includes('q=over') && p.includes('page=0') && p.includes('size=25'),
    )).toBe(true), { timeout: 3000 });

    // Revoke a single device from the over-cap list.
    const overArticle = screen.getByRole('article', { name: 'Over User' });
    await user.click(within(overArticle).getByRole('button', { name: /Revoke device · d-over-1/ }));
    await user.type(await screen.findByLabelText(/Reason/), 'Excess device');
    await user.click(screen.getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(apiMock).toHaveBeenCalledWith(
      '/api/v1/admin/e2ee/devices/d-over-1/revoke',
      { method: 'POST', body: { reason: 'Excess device' } },
    ));

    // Revoke all devices for the user.
    const beforeAll = overCalls.length;
    await user.click(within(overArticle).getByRole('button', { name: 'Revoke all devices · u-over' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Revoke all active devices for this user?' });
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    expect(await within(dialog).findByText('A reason is required')).toBeInTheDocument();
    await user.type(within(dialog).getByLabelText(/Reason/), 'Quota cleanup');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(apiMock).toHaveBeenCalledWith(
      '/api/v1/admin/e2ee/users/u-over/revoke-all',
      { method: 'POST', body: { reason: 'Quota cleanup' } },
    ));
    expect(await screen.findByText('Revoked 2 device(s)')).toBeInTheDocument();
    await waitFor(() => expect(overCalls.length).toBeGreaterThan(beforeAll));
  });

  it('shows an empty state when nobody is over the cap', async () => {
    stubRoutes({ devicePage: pageOf([]), overCapPage: () => emptyOverCap() });
    renderPage();
    expect(await screen.findByText('No users exceed the active device limit.')).toBeInTheDocument();
  });
});

describe('E2EE fleet: conversation detail drawer', () => {
  it('opens URL-backed detail with metadata, summaries, member devices, and no key material', async () => {
    const user = userEvent.setup();
    stubRoutes({
      devicePage: pageOf([]),
      convPage: pageOf([conv()]),
      conversationDetail: () => detail(),
    });
    renderPage();
    const details = await screen.findByRole('button', { name: `Details · ${CONV_ID}` });
    await user.click(details);

    await waitFor(() => expect(apiMock).toHaveBeenCalledWith(
      `/api/v1/admin/e2ee/conversations/${CONV_ID}`,
      { noStore: true },
    ));
    const drawer = await screen.findByRole('dialog', { name: 'Conversation E2EE detail' });
    await waitFor(() => expect(screen.getByTestId('location').textContent).toContain(`convDetail=${CONV_ID}`));
    expect(within(drawer).getByText('DIRECT')).toBeInTheDocument();
    expect(within(drawer).getByText('An & Binh')).toBeInTheDocument();
    expect(within(drawer).getByText('Active 3 · Revoked 1 · v2 active 2')).toBeInTheDocument();
    expect(within(drawer).getByText('Revoked 1 · Active 3 · Members with revoked devices 1')).toBeInTheDocument();
    expect(within(drawer).getByText('FP-A-ACTIVE')).toBeInTheDocument();
    expect(within(drawer).getByText('FP-A-REVOKED')).toBeInTheDocument();
    expect(within(drawer).getByText('FP-B-1')).toBeInTheDocument();
    expect(within(drawer).getByText('Old install')).toBeInTheDocument();
    expect(within(drawer).getByText('An')).toBeInTheDocument();
    expect(within(drawer).getByText('Binh')).toBeInTheDocument();
    expect(within(drawer).getByText('1 active · 1 revoked')).toBeInTheDocument();
    expect(within(drawer).getByText('2 active · 0 revoked')).toBeInTheDocument();
    expect(drawer.textContent).not.toMatch(/PRIVATE KEY/i);

    await user.click(within(drawer).getByRole('button', { name: 'Close' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(screen.getByTestId('location').textContent).not.toContain('convDetail');
  });

  it('shows a retryable error inside the drawer when detail loading fails', async () => {
    const user = userEvent.setup();
    let fail = true;
    stubRoutes({
      devicePage: pageOf([]),
      conversationDetail: () => {
        if (fail) throw new ApiException(500, 'SERVER_ERROR', 'boom');
        return detail();
      },
    });
    renderPage(`/e2ee?convDetail=${CONV_ID}`);
    const drawer = await screen.findByRole('dialog', { name: 'Conversation E2EE detail' });
    expect(await within(drawer).findByText('Something went wrong')).toBeInTheDocument();
    fail = false;
    await user.click(within(drawer).getByRole('button', { name: 'Retry' }));
    expect(await within(drawer).findByText('FP-A-ACTIVE')).toBeInTheDocument();
  });

  it('ignores non-UUID convDetail params and avoids committing invalid device UUID drafts to the URL', async () => {
    const user = userEvent.setup();
    stubRoutes({ devicePage: pageOf([]) });
    renderPage('/e2ee?convDetail=not-a-uuid');
    await screen.findByRole('heading', { name: 'All registered devices' });
    expect(screen.queryByRole('dialog', { name: 'Conversation E2EE detail' })).toBeNull();

    const userInput = screen.getByLabelText('User ID');
    await user.type(userInput, 'bad-id');
    await waitFor(() => expect(screen.getByText('Invalid device filter')).toBeInTheDocument());
    expect(screen.getByTestId('location').textContent).not.toContain('devUser=');
    expect(screen.queryByText('No E2EE devices match these filters.')).toBeNull();

    await user.click(screen.getByRole('button', { name: 'Clear ID filters' }));
    expect(userInput).toHaveValue('');
  });

  it('rejects a malformed E2EE snapshot response cleanly', async () => {
    stubRoutes({
      devicePage: pageOf([]),
      snapshot: () => ({ broken: true } as never),
    });
    renderPage();
    expect(await screen.findByText('NexaChat returned an unexpected response. Refresh and try again.')).toBeInTheDocument();
  });
});

describe('E2EE fleet: policy provenance and history', () => {
  it('shows updatedReason provenance, paginates history, and refreshes history after a policy update', async () => {
    const user = userEvent.setup();
    const historyCalls: string[] = [];
    let revision = 3;
    const before = historyEntry();
    stubRoutes({
      devicePage: pageOf([]),
      snapshot: () => snapshot(),
      history: historyCalls,
      historyPage: () => pageOf([before], { total: 60, hasMore: true }),
      patchSettings: (body) => {
        expect(body.expectedRevision).toBe(3);
        expect(body.reason).toBe('Pilot rollout');
        revision = 4;
        return snapshot({
          revision,
          requireV2: true,
          updatedReason: 'Pilot rollout',
          updatedAt: '2026-12-22T09:00:00Z',
        });
      },
    });
    renderPage();

    expect(await screen.findByText('Reason: Enable signed v2 pilot')).toBeInTheDocument();
    const historySection = screen.getByRole('heading', { name: 'Policy change history' }).closest('section') as HTMLElement;
    expect(await within(historySection).findByText('Root')).toBeInTheDocument();
    expect(within(historySection).getByText('ADMIN')).toBeInTheDocument();
    expect(within(historySection).getByText('#4')).toBeInTheDocument();
    expect(within(historySection).getByText('Initial rollout')).toBeInTheDocument();
    expect(within(historySection).getByText('Act OFF · v2 off · UI inherit · Max 10')).toBeInTheDocument();
    expect(within(historySection).getByText('Act ON · v2 on · UI inherit · Max 12')).toBeInTheDocument();

    await user.click(within(historySection).getByRole('button', { name: 'Next' }));
    await waitFor(() => expect(historyCalls.some((p) => p.includes('page=1'))).toBe(true));

    // Policy update still requires a reason and refreshes history back to page 0.
    await user.click(screen.getByRole('checkbox', { name: /Require signed E2EE v2/i }));
    await user.click(screen.getByRole('button', { name: 'Save policy' }));
    await user.type(await screen.findByLabelText(/Reason/), 'Pilot rollout');
    const historyCountBeforeSave = historyCalls.length;
    await user.click(screen.getByRole('button', { name: 'Confirm' }));

    await waitFor(() => expect(apiMock).toHaveBeenCalledWith(
      '/api/v1/admin/e2ee/settings',
      expect.objectContaining({ method: 'PATCH' }),
    ));
    expect(await screen.findByText('Encryption policy updated')).toBeInTheDocument();
    expect(await screen.findByText('Reason: Pilot rollout')).toBeInTheDocument();
    await waitFor(() => expect(historyCalls.length).toBeGreaterThan(historyCountBeforeSave));
    expect(historyCalls[historyCalls.length - 1]).toContain('page=0');
  });
});

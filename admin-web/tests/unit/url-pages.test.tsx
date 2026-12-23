import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { ReactNode } from 'react';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, useLocation, useNavigate } from 'react-router-dom';
import UsersPage from '../../src/pages/UsersPage';
import AlertsPage from '../../src/pages/AlertsPage';
import FeedPage from '../../src/pages/FeedPage';
import ReportsPage from '../../src/pages/ReportsPage';
import AuditPage from '../../src/pages/AuditPage';
import E2eePage from '../../src/pages/E2eePage';
import RulesPage from '../../src/pages/RulesPage';
import OverviewPage from '../../src/pages/OverviewPage';
import SocialPage from '../../src/pages/SocialPage';
import { I18nProvider } from '../../src/i18n';
import { SessionProvider } from '../../src/auth';
import {
  ApiException,
  type AlertDetail,
  type AlertRule,
  type AlertSummary,
  type AuditEntry,
  type E2eeAdminSnapshot,
  type FeedReport,
  type Overview,
  type Page,
  type SafetyReport,
  type SocialAdminState,
  type UserDetail,
  type UserSummary,
} from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = vi.mocked(api);

const USER_ID = '11111111-1111-4111-8111-111111111111';
const ALERT_ID = '22222222-2222-4222-8222-222222222222';
const FEED_REPORT_ID = '33333333-3333-4333-8333-333333333333';
const SAFETY_REPORT_ID = '44444444-4444-4444-8444-444444444444';
const TARGET_ID = '55555555-5555-4555-8555-555555555555';
const MISSING_ID = '99999999-9999-4999-8999-999999999999';

const adminMe = { userId: 'me-admin', role: 'ADMIN', displayName: 'Root' };
const moderatorMe = { userId: 'me-mod', role: 'MODERATOR', displayName: 'Mod' };

function LocationProbe() {
  const location = useLocation();
  const navigate = useNavigate();
  return (
    <div>
      <span data-testid="location">{location.pathname + location.search}</span>
      <button type="button" onClick={() => navigate(-1)}>history-back</button>
      <button type="button" onClick={() => navigate(1)}>history-forward</button>
    </div>
  );
}

const currentLocation = () => screen.getByTestId('location').textContent;

function renderWithSession(
  ui: ReactNode,
  entry: string | string[],
  index?: number,
  me: typeof adminMe | typeof moderatorMe = adminMe,
  routes?: (path: string, options?: unknown) => Promise<unknown> | undefined,
) {
  sessionStorage.setItem('admin.accessToken', 'tok');
  apiMock.mockReset();
  apiMock.mockImplementation(((path: string, options?: unknown) => {
    const custom = routes?.(path, options);
    if (custom) return custom;
    if (path === '/api/v1/admin/me') return Promise.resolve(me);
    return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
  }) as never);
  return render(
    <I18nProvider>
      <MemoryRouter
        initialEntries={Array.isArray(entry) ? entry : [entry]}
        initialIndex={index}
      >
        <SessionProvider>
          {ui}
          <LocationProbe />
        </SessionProvider>
      </MemoryRouter>
    </I18nProvider>,
  );
}

function renderStandalone(ui: ReactNode, entry: string) {
  return render(
    <I18nProvider>
      <MemoryRouter initialEntries={[entry]}>
        {ui}
        <LocationProbe />
      </MemoryRouter>
    </I18nProvider>,
  );
}

const pageOf = <T,>(items: T[], over: Partial<Page<T>> = {}): Page<T> => ({
  items,
  page: 0,
  size: 25,
  total: items.length,
  hasMore: false,
  ...over,
});

const userSummary = (over: Partial<UserSummary> = {}): UserSummary => ({
  id: USER_ID,
  phone: '+84901234567',
  displayName: 'Mai',
  avatarUrl: null,
  email: null,
  role: 'USER',
  suspendedAt: null,
  suspendedReason: null,
  createdAt: '2026-10-01T08:00:00Z',
  lastSeenAt: '2026-11-17T07:30:00Z',
  deletedAt: null,
  ...over,
});

const userDetail = (over: Partial<UserSummary> = {}): UserDetail => ({
  user: userSummary(over),
  deviceCount: 2,
  sessionCount: 3,
  conversationCount: 4,
  alertCount: 1,
});

const alertSummary = (over: Partial<AlertSummary> = {}): AlertSummary => ({
  id: ALERT_ID,
  messageId: 'm1',
  conversationId: 'c1',
  senderId: 'u-sender',
  messageSeq: 1,
  category: 'SCAM_PHISHING',
  severity: 'HIGH',
  ruleNames: ['phish'],
  snippet: 'send me your password',
  snippetTombstoned: false,
  status: 'OPEN',
  assigneeId: null,
  escalated: false,
  dryRun: false,
  createdAt: '2026-11-17T08:00:00Z',
  ...over,
});

const alertDetail = (over: Partial<AlertSummary> = {}): AlertDetail => ({
  alert: alertSummary(over),
  notes: [],
  senderDisplayName: 'Sender',
});

const feedReport = (over: Partial<FeedReport> = {}): FeedReport => ({
  id: FEED_REPORT_ID,
  targetType: 'POST',
  targetId: 'p1',
  reason: 'SPAM',
  details: 'full report details visible when highlighted',
  messageSnapshot: 'long body '.repeat(12),
  status: 'OPEN',
  createdAt: '2026-11-17T08:00:00Z',
  reporterId: 'u-reporter',
  reporterName: 'Reporter',
  authorId: 'u-author',
  authorName: 'Author',
  targetBody: 'long body '.repeat(12),
  targetDeleted: false,
  targetHidden: false,
  targetCreatedAt: '2026-11-17T07:00:00Z',
  ...over,
});

const safetyReport = (over: Partial<SafetyReport> = {}): SafetyReport => ({
  id: SAFETY_REPORT_ID,
  targetType: 'USER',
  targetId: TARGET_ID,
  reason: 'HARASSMENT',
  details: 'unwanted messages',
  messageSnapshot: null,
  snapshotReporterProvided: false,
  status: 'REVIEWED',
  createdAt: '2026-11-17T08:00:00Z',
  reporterId: 'u-reporter',
  reporterName: 'Mai',
  assigneeId: null,
  assigneeName: null,
  assignmentRevision: 1,
  targetUserId: TARGET_ID,
  targetUserName: 'Nam',
  targetUserDeleted: false,
  targetUserSuspended: false,
  conversationId: null,
  conversationType: null,
  conversationName: null,
  senderId: null,
  senderName: null,
  messageType: null,
  messageSeq: null,
  targetCreatedAt: null,
  targetDeleted: false,
  targetExpired: false,
  ...over,
});

const auditEntry = (over: Partial<AuditEntry> = {}): AuditEntry => ({
  id: 1,
  actorId: 'u-admin',
  actorRole: 'ADMIN',
  action: 'USER_SUSPEND',
  targetType: 'USER',
  targetId: TARGET_ID,
  reason: 'spam',
  detail: null,
  ip: '203.0.113.7',
  createdAt: '2026-11-17T08:00:00Z',
  ...over,
});

const e2eeSnapshot: E2eeAdminSnapshot = {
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
};

const overviewFixture = (days: number): Overview => ({
  kpis: {
    registrationsToday: 12,
    dau: 345,
    wau: 2100,
    messagesToday: 9876,
    activeCalls: 3,
    databaseBytes: 2 * 1024 * 1024,
    uploadsBytes: 512 * 1024,
    pendingAlerts: 7,
    errorRate: 0.015,
    queue: { depth: 4, dropped: 2, scanned: 300, alertsCreated: 7, enabled: true, dryRun: false },
  },
  days,
  series: [
    { date: '2026-11-04', registrations: 3, messages: 400 },
    { date: '2026-11-05', registrations: 9, messages: 650 },
  ],
  generatedAt: '2026-11-17T08:00:00Z',
});

const rulesFixture: AlertRule[] = [
  {
    id: 'r1',
    name: 'phish-en',
    category: 'SCAM_PHISHING',
    severity: 'HIGH',
    patternType: 'KEYWORD',
    pattern: 'password',
    locale: 'en',
    builtIn: false,
    enabled: true,
    description: 'catches phishing',
  },
  {
    id: 'r2',
    name: 'self-harm-vi',
    category: 'SELF_HARM',
    severity: 'HIGH',
    patternType: 'REGEX',
    pattern: 'tu.*sat',
    locale: 'vi',
    builtIn: true,
    enabled: false,
    description: 'vi rule',
  },
];

const socialState: SocialAdminState = {
  revision: 1,
  webEnabled: false,
  videoUploadsEnabled: false,
  draft: { titleVi: 'Tiêu đề', bodyVi: 'Nội dung', titleEn: 'Title EN', bodyEn: 'Body EN' },
  published: null,
  publishedAt: null,
};

beforeEach(() => {
  apiMock.mockReset();
  localStorage.clear();
  sessionStorage.clear();
});

describe('UsersPage URL state', () => {
  const usersRoutes = (path: string): Promise<unknown> | undefined => {
    if (path.startsWith('/api/v1/admin/users?')) {
      return Promise.resolve(pageOf([userSummary()], { total: 50, hasMore: true }));
    }
    if (path === `/api/v1/admin/users/${USER_ID}`) return Promise.resolve(userDetail());
    if (path.startsWith('/api/v1/admin/e2ee/users/') && path.endsWith('/devices')) return Promise.resolve([]);
    if (path === '/api/v1/admin/users/deleted?limit=50') return Promise.resolve([]);
    if (path.includes(`/users/${USER_ID}/notices`)) {
      return Promise.resolve({ items: [], page: 0, size: 10, total: 0, hasMore: false });
    }
    if (path.startsWith(`/api/v1/admin/users/${USER_ID}/`)) return Promise.resolve([]);
    return undefined;
  };

  it('deep-links filters and the user drawer, then closing the drawer removes only its param', async () => {
    renderWithSession(
      <UsersPage />,
      `/users?status=suspended&page=1&user=${USER_ID}`,
      undefined,
      adminMe,
      usersRoutes,
    );
    const dialog = await screen.findByRole('dialog', { name: 'Mai' });
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/users?status=suspended&page=1&size=25');
    expect(apiMock).toHaveBeenCalledWith(`/api/v1/admin/users/${USER_ID}`);
    expect(currentLocation()).toBe(`/users?status=suspended&page=1&user=${USER_ID}`);

    await userEvent.click(within(dialog).getByRole('button', { name: 'Close' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(currentLocation()).toBe('/users?status=suspended&page=1');
  });

  it('pushes filter and drawer changes to history and restores them with Back/Forward', async () => {
    const user = userEvent.setup();
    renderWithSession(<UsersPage />, ['/users?page=1', '/users'], 1, adminMe, usersRoutes);
    await screen.findByText('Mai');
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/users?page=0&size=25');

    await user.selectOptions(screen.getByLabelText('Status'), 'suspended');
    await waitFor(() => expect(currentLocation()).toBe('/users?status=suspended'));
    await waitFor(() =>
      expect(apiMock).toHaveBeenLastCalledWith('/api/v1/admin/users?status=suspended&page=0&size=25'),
    );

    await user.click(screen.getByText('Mai'));
    await screen.findByRole('dialog', { name: 'Mai' });
    await waitFor(() => expect(currentLocation()).toBe(`/users?status=suspended&user=${USER_ID}`));

    // The open drawer makes the background inert; browser Back/Forward are
    // chrome controls, so dispatch the probe's history buttons directly.
    fireEvent.click(screen.getByText('history-back'));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(currentLocation()).toBe('/users?status=suspended');
    expect(screen.getByLabelText('Status')).toHaveValue('suspended');

    fireEvent.click(screen.getByText('history-forward'));
    await screen.findByRole('dialog', { name: 'Mai' });
    expect(currentLocation()).toBe(`/users?status=suspended&user=${USER_ID}`);
  });

  it('accepts the legacy ?userId= deep link, falls back safely on invalid params, and replaces for debounced search', async () => {
    renderWithSession(
      <UsersPage />,
      `/users?page=abc&status=bogus&role=SUPER&user=not-a-uuid`,
      undefined,
      adminMe,
      usersRoutes,
    );
    await screen.findByText('Mai');
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/users?page=0&size=25');
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(screen.getByLabelText('Status')).toHaveValue('');

    // Clean up and verify the legacy deep-link alias opens the same drawer.
    cleanup();
    renderWithSession(<UsersPage />, `/users?userId=${USER_ID}`, undefined, adminMe, usersRoutes);
    expect(await screen.findByRole('dialog', { name: 'Mai' })).toBeInTheDocument();

    // Debounced search replaces the current entry and Back adopts the URL value.
    cleanup();
    const user = userEvent.setup();
    renderWithSession(
      <UsersPage />,
      ['/users?status=active', '/users'],
      1,
      adminMe,
      usersRoutes,
    );
    await screen.findByText('Mai');
    await user.type(screen.getByLabelText('Search'), 'mai');
    await waitFor(
      () => expect(apiMock).toHaveBeenLastCalledWith('/api/v1/admin/users?search=mai&page=0&size=25'),
      { timeout: 2000 },
    );
    expect(currentLocation()).toBe('/users?q=mai');
    await user.click(screen.getByRole('button', { name: 'history-back' }));
    await waitFor(() => expect(currentLocation()).toBe('/users?status=active'));
    await waitFor(() =>
      expect(apiMock).toHaveBeenLastCalledWith('/api/v1/admin/users?status=active&page=0&size=25'),
    );
    expect(screen.getByLabelText('Search')).toHaveValue('');
  });
});

describe('AlertsPage URL state', () => {
  const alertsRoutes = (path: string): Promise<unknown> | undefined => {
    if (path.startsWith('/api/v1/admin/alerts?')) return Promise.resolve(pageOf([alertSummary()]));
    if (path === `/api/v1/admin/alerts/${ALERT_ID}`) return Promise.resolve(alertDetail());
    return undefined;
  };

  it('deep-links the alert drawer and removes the param on close', async () => {
    renderWithSession(
      <AlertsPage />,
      `/alerts?alert=${ALERT_ID}&severity=HIGH`,
      undefined,
      adminMe,
      alertsRoutes,
    );
    const dialog = await screen.findByRole('dialog', { name: 'Scams & phishing · HIGH' });
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/alerts?status=OPEN&severity=HIGH&page=0&size=25');
    expect(apiMock).toHaveBeenCalledWith(`/api/v1/admin/alerts/${ALERT_ID}`);
    expect(currentLocation()).toBe(`/alerts?alert=${ALERT_ID}&severity=HIGH`);

    await userEvent.click(within(dialog).getByRole('button', { name: 'Close' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(currentLocation()).toBe('/alerts?severity=HIGH');
  });

  it('writes filter changes to the URL and restores them with Back', async () => {
    const user = userEvent.setup();
    renderWithSession(<AlertsPage />, '/alerts', undefined, adminMe, alertsRoutes);
    await screen.findByText('send me your password');
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/alerts?status=OPEN&page=0&size=25');

    await user.selectOptions(screen.getByLabelText('Status'), 'DISMISSED');
    await waitFor(() => expect(currentLocation()).toBe('/alerts?status=DISMISSED'));
    await waitFor(() =>
      expect(apiMock).toHaveBeenLastCalledWith('/api/v1/admin/alerts?status=DISMISSED&page=0&size=25'),
    );

    await user.click(screen.getByRole('button', { name: 'history-back' }));
    await waitFor(() => expect(currentLocation()).toBe('/alerts'));
    await waitFor(() =>
      expect(apiMock).toHaveBeenLastCalledWith('/api/v1/admin/alerts?status=OPEN&page=0&size=25'),
    );
    expect(screen.getByLabelText('Status')).toHaveValue('OPEN');
  });
});

describe('FeedPage and ReportsPage URL deep links', () => {
  it('expands and highlights a deep-linked feed report and shows a hint when it is not on the page', async () => {
    const feedRoutes = (path: string): Promise<unknown> | undefined => {
      if (path === '/api/v1/admin/feed/assignees') return Promise.resolve([]);
      if (path.startsWith('/api/v1/admin/feed/reports?')) return Promise.resolve(pageOf([feedReport()]));
      return undefined;
    };
    const first = renderWithSession(<FeedPage />, `/feed?report=${FEED_REPORT_ID}`, undefined, adminMe, feedRoutes);
    await screen.findByRole('link', { name: 'Author' });
    const row = first.container.querySelector(`tr[data-report-id="${FEED_REPORT_ID}"]`) as HTMLElement;
    expect(row).toHaveClass('row-highlight');
    expect(await within(row).findByRole('button', { name: 'Show less' })).toHaveAttribute(
      'aria-expanded',
      'true',
    );
    expect(within(row).getByText('full report details visible when highlighted')).toBeInTheDocument();

    cleanup();
    renderWithSession(<FeedPage />, `/feed?report=${MISSING_ID}`, undefined, adminMe, feedRoutes);
    await screen.findByRole('link', { name: 'Author' });
    const hint = await screen.findByText(`Report ${MISSING_ID} is not listed on this page. It may be under another status or filter.`);
    const banner = hint.closest('.deep-link-banner') as HTMLElement;
    await userEvent.click(within(banner).getByRole('button', { name: 'Close' }));
    expect(currentLocation()).toBe('/feed');
    expect(screen.queryByText(new RegExp(MISSING_ID))).toBeNull();
  });

  it('hydrates feed filters from the URL and resets page on filter changes', async () => {
    const feedRoutes = (path: string): Promise<unknown> | undefined => {
      if (path === '/api/v1/admin/feed/assignees') return Promise.resolve([]);
      if (path.startsWith('/api/v1/admin/feed/reports?')) return Promise.resolve(pageOf([feedReport()]));
      return undefined;
    };
    renderWithSession(
      <FeedPage />,
      '/feed?status=DISMISSED&content=POST&assignee=UNASSIGNED&page=1',
      undefined,
      adminMe,
      feedRoutes,
    );
    await screen.findByRole('link', { name: 'Author' });
    expect(apiMock).toHaveBeenCalledWith(
      '/api/v1/admin/feed/reports?status=DISMISSED&page=1&size=25&content=POST&assignee=UNASSIGNED',
    );
    expect(screen.getByLabelText('Status')).toHaveValue('DISMISSED');

    fireEvent.change(screen.getByLabelText('Status'), { target: { value: 'OPEN' } });
    await waitFor(() => expect(currentLocation()).toBe('/feed?content=POST&assignee=UNASSIGNED'));
    await waitFor(() =>
      expect(apiMock).toHaveBeenLastCalledWith(
        '/api/v1/admin/feed/reports?status=OPEN&page=0&size=25&content=POST&assignee=UNASSIGNED',
      ),
    );
  });

  it('highlights a deep-linked safety report and hydrates ReportsPage filters/pages', async () => {
    const reportRoutes = (path: string): Promise<unknown> | undefined => {
      if (path === '/api/v1/admin/reports/assignees') return Promise.resolve([]);
      if (path.startsWith('/api/v1/admin/reports?')) return Promise.resolve(pageOf([safetyReport()]));
      return undefined;
    };
    const first = renderWithSession(
      <ReportsPage />,
      `/reports?status=REVIEWED&targetType=USER&assignee=UNASSIGNED&page=1&report=${SAFETY_REPORT_ID}`,
      undefined,
      adminMe,
      reportRoutes,
    );
    await screen.findByText('Nam');
    const row = first.container.querySelector(`tr[data-report-id="${SAFETY_REPORT_ID}"]`) as HTMLElement;
    expect(row).toHaveClass('row-highlight');
    expect(apiMock).toHaveBeenCalledWith(
      '/api/v1/admin/reports?status=REVIEWED&page=1&size=25&targetType=USER&assignee=UNASSIGNED',
    );
    expect(screen.getByLabelText('Target type')).toHaveValue('USER');

    cleanup();
    renderWithSession(
      <ReportsPage />,
      `/reports?report=${MISSING_ID}`,
      undefined,
      adminMe,
      reportRoutes,
    );
    await screen.findByText('Nam');
    const hint = await screen.findByText(`Report ${MISSING_ID} is not listed on this page. It may be under another status or filter.`);
    const banner = hint.closest('.deep-link-banner') as HTMLElement;
    await userEvent.click(within(banner).getByRole('button', { name: 'Close' }));
    expect(currentLocation()).toBe('/reports');
  });
});

describe('AuditPage URL state', () => {
  const auditRoutes = (path: string): Promise<unknown> | undefined => {
    if (path.startsWith('/api/v1/admin/audit?')) return Promise.resolve(pageOf([auditEntry()]));
    if (path.startsWith('/api/v1/admin/users/')) return Promise.resolve({ items: [], page: 0, size: 10, total: 0, hasMore: false });
    return undefined;
  };

  it('hydrates tab and filters from the URL (legacy ?action= deep link included)', async () => {
    renderWithSession(
      <AuditPage />,
      `/audit?tab=history&target=${TARGET_ID}&action=USER_SUSPEND&targetType=USER&ip=1.2.3.4&page=1`,
      undefined,
      adminMe,
      auditRoutes,
    );
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith(
        `/api/v1/admin/audit?action=USER_SUSPEND&targetType=USER&targetId=${TARGET_ID}&ip=1.2.3.4&page=1&size=25&purpose=routine_review`,
      ),
    );
    expect(screen.getByRole('tab', { name: 'User history' })).toHaveAttribute('aria-selected', 'true');
    expect(screen.getByLabelText('User ID')).toHaveValue(TARGET_ID);
    expect(screen.getByLabelText('Action')).toHaveValue('USER_SUSPEND');

    cleanup();
    renderWithSession(<AuditPage />, '/audit?action=E2EE_SETTINGS_UPDATE', undefined, adminMe, auditRoutes);
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/audit?action=E2EE_SETTINGS_UPDATE&page=0&size=25&purpose=routine_review'),
    );
    expect(screen.getByLabelText('Action')).toHaveValue('E2EE_SETTINGS_UPDATE');
    expect(screen.getByRole('tab', { name: 'Admin audit' })).toHaveAttribute('aria-selected', 'true');
  });

  it('drops the admin-only history tab for moderators with a safe URL fallback', async () => {
    renderWithSession(<AuditPage />, '/audit?tab=history', undefined, moderatorMe, auditRoutes);
    await screen.findByText('u-admin');
    expect(screen.queryByRole('tab', { name: 'User history' })).toBeNull();
    expect(screen.getByRole('tab', { name: 'Admin audit' })).toHaveAttribute('aria-selected', 'true');
    await waitFor(() => expect(currentLocation()).toBe('/audit'));
  });

  it('pushes select filter changes and restores them with Back', async () => {
    const user = userEvent.setup();
    renderWithSession(<AuditPage />, '/audit', undefined, adminMe, auditRoutes);
    await screen.findByText('u-admin');
    await user.selectOptions(screen.getByLabelText('Target type'), 'USER');
    await waitFor(() => expect(currentLocation()).toBe('/audit?targetType=USER'));
    await waitFor(() =>
      expect(apiMock).toHaveBeenLastCalledWith('/api/v1/admin/audit?targetType=USER&page=0&size=25&purpose=routine_review'),
    );
    await user.click(screen.getByRole('button', { name: 'history-back' }));
    await waitFor(() => expect(currentLocation()).toBe('/audit'));
    expect(screen.getByLabelText('Target type')).toHaveValue('');
  });
});

describe('E2eePage, RulesPage, OverviewPage and SocialPage URL state', () => {
  it('hydrates E2EE conversation/device filters and pagers from the URL', async () => {
    const e2eeRoutes = (path: string): Promise<unknown> | undefined => {
      if (path === '/api/v1/admin/e2ee') return Promise.resolve(e2eeSnapshot);
      if (path.startsWith('/api/v1/admin/e2ee/conversations?')) return Promise.resolve(pageOf([], { total: 60 }));
      if (path.startsWith('/api/v1/admin/e2ee/devices?')) return Promise.resolve(pageOf([], { total: 60 }));
      return undefined;
    };
    renderWithSession(
      <E2eePage />,
      `/e2ee?convState=DISABLED&convVersion=2&convQ=ali&convPage=1&devStatus=REVOKED&devV2=false&devUser=${USER_ID}&devPage=2`,
      undefined,
      adminMe,
      e2eeRoutes,
    );
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith(
        '/api/v1/admin/e2ee/conversations?page=1&size=25&state=DISABLED&version=2&q=ali',
      ),
    );
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith(
        `/api/v1/admin/e2ee/devices?page=2&size=25&status=REVOKED&supportsV2=false&userId=${USER_ID}`,
      ),
    );
    expect(screen.getByLabelText('State')).toHaveValue('DISABLED');
    expect(screen.getByLabelText('Search conversations')).toHaveValue('ali');
    expect(screen.getByLabelText('User ID')).toHaveValue(USER_ID);

    fireEvent.change(screen.getByLabelText('State'), { target: { value: 'ENABLED' } });
    await waitFor(() =>
      expect(currentLocation()).toBe(`/e2ee?convVersion=2&convQ=ali&devStatus=REVOKED&devV2=false&devUser=${USER_ID}&devPage=2`),
    );
    await waitFor(() =>
      expect(apiMock).toHaveBeenLastCalledWith(
        '/api/v1/admin/e2ee/conversations?page=0&size=25&state=ENABLED&version=2&q=ali',
      ),
    );
  });

  it('filters RulesPage from the URL and clears URL params with Clear filters', async () => {
    const rulesRoutes = (path: string): Promise<unknown> | undefined => {
      if (path === '/api/v1/admin/rules') return Promise.resolve(rulesFixture);
      return undefined;
    };
    renderWithSession(
      <RulesPage />,
      '/rules?q=self&category=SELF_HARM&type=REGEX&enabled=off',
      undefined,
      adminMe,
      rulesRoutes,
    );
    await screen.findByText('self-harm-vi');
    expect(screen.queryByText('phish-en')).toBeNull();
    expect(screen.getByPlaceholderText('Search rules')).toHaveValue('self');

    fireEvent.click(screen.getByRole('button', { name: 'Clear filters' }));
    await waitFor(() => expect(currentLocation()).toBe('/rules'));
    expect(screen.getByText('phish-en')).toBeInTheDocument();
    expect(screen.getByPlaceholderText('Search rules')).toHaveValue('');
  });

  it('hydrates the Overview series window from ?days= and writes changes to the URL', async () => {
    apiMock.mockReset();
    apiMock.mockImplementation(((path: string) => {
      const match = /^\/api\/v1\/admin\/overview(?:\?days=(\d+))?$/.exec(path);
      if (match) return Promise.resolve(overviewFixture(Number(match[1] ?? 7)));
      return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
    }) as never);
    renderStandalone(<OverviewPage />, '/overview?days=30');
    await screen.findByText('Signups today');
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/overview?days=30');
    expect(screen.getByRole('button', { name: '30 days' })).toHaveAttribute('aria-pressed', 'true');

    fireEvent.click(screen.getByRole('button', { name: '7 days' }));
    await waitFor(() => expect(currentLocation()).toBe('/overview'));
    await waitFor(() => expect(apiMock).toHaveBeenLastCalledWith('/api/v1/admin/overview'));
    expect(screen.getByRole('button', { name: '7 days' })).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByRole('button', { name: '90 days' })).toHaveAttribute('aria-pressed', 'false');
  });

  it('hydrates the Social preview language from the URL without putting draft text there', async () => {
    const socialRoutes = (path: string): Promise<unknown> | undefined => {
      if (path === '/api/v1/admin/social/settings') return Promise.resolve(socialState);
      return undefined;
    };
    renderWithSession(<SocialPage />, '/social?preview=vi', undefined, adminMe, socialRoutes);
    const select = await screen.findByLabelText('Preview language');
    expect(screen.getByDisplayValue('Title EN')).toBeInTheDocument();
    expect(select).toHaveValue('vi');
    expect(currentLocation()).toBe('/social?preview=vi');

    fireEvent.change(select, { target: { value: 'en' } });
    await waitFor(() => expect(currentLocation()).toBe('/social?preview=en'));
    expect(select).toHaveValue('en');
    expect(currentLocation()).not.toContain('Title');
  });
});

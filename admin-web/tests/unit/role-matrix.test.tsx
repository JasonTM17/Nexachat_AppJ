import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import Layout from '../../src/components/Layout';
import { I18nProvider, ROLE_KEYS, labelFromMap } from '../../src/i18n';
import { en as EN_STRINGS } from '../../src/locales/en';
import VI_STRINGS from '../../src/locales/vi';
import { SessionProvider } from '../../src/auth';
import { ApiException } from '../../src/api';
import { ADMIN_NAV, ROUTE_BLURBS, ROUTE_TITLES } from '../../src/lib/navigation';
import {
  canAddAlertNote,
  canModerateTarget,
  canOperate,
  canRevokeSessionsFor,
  isAdmin,
  isReadOnlyRole,
  isStaffRole,
} from '../../src/lib/roles';
import UsersPage from '../../src/pages/UsersPage';
import AlertsPage from '../../src/pages/AlertsPage';
import FeedPage from '../../src/pages/FeedPage';
import ReportsPage from '../../src/pages/ReportsPage';
import AuditPage from '../../src/pages/AuditPage';
import OpsPage from '../../src/pages/OpsPage';
import RulesPage from '../../src/pages/RulesPage';
import ModerationPage from '../../src/pages/ModerationPage';
import type {
  AlertDetail,
  AlertSummary,
  AuditEntry,
  FeedReport,
  OpsStatus,
  SafetyReport,
  UserDetail,
  UserSummary,
} from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;

beforeEach(() => {
  apiMock.mockReset();
  localStorage.clear();
  sessionStorage.clear();
});

const renderWithSession = (_role: string, element: React.ReactElement, entry = '/') => {
  sessionStorage.setItem('admin.accessToken', 'tok');
  return render(
    <I18nProvider>
      <MemoryRouter initialEntries={[entry]}>
        <SessionProvider>
          {element}
        </SessionProvider>
      </MemoryRouter>
    </I18nProvider>,
  );
};

const user = (over: Partial<UserSummary> = {}): UserSummary => ({
  id: 'u-user',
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

const userDetail = (u: UserSummary): UserDetail => ({
  user: u,
  deviceCount: 1,
  e2eeDeviceCount: 0,
  sessionCount: 1,
  conversationCount: 0,
  alertCount: 0,
});

const listPage = <T,>(items: T[]) => ({
  items,
  page: 0,
  size: 25,
  total: items.length,
  hasMore: false,
});

describe('role helpers mirror the backend matrix', () => {
  it('classifies staff, operators, admins, and support capabilities', () => {
    for (const role of ['ADMIN', 'MODERATOR', 'AUDITOR', 'SUPPORT']) {
      expect(isStaffRole(role)).toBe(true);
    }
    expect(isStaffRole('USER')).toBe(false);
    expect(isAdmin('ADMIN')).toBe(true);
    expect(isAdmin('MODERATOR')).toBe(false);
    expect(canOperate('ADMIN')).toBe(true);
    expect(canOperate('MODERATOR')).toBe(true);
    expect(canOperate('AUDITOR')).toBe(false);
    expect(canOperate('SUPPORT')).toBe(false);
    expect(isReadOnlyRole('AUDITOR')).toBe(true);
    expect(isReadOnlyRole('SUPPORT')).toBe(true);
    expect(isReadOnlyRole('MODERATOR')).toBe(false);
    expect(canAddAlertNote('ADMIN')).toBe(true);
    expect(canAddAlertNote('MODERATOR')).toBe(true);
    expect(canAddAlertNote('SUPPORT')).toBe(true);
    expect(canAddAlertNote('AUDITOR')).toBe(false);
    expect(canRevokeSessionsFor('ADMIN', 'ADMIN')).toBe(true);
    expect(canRevokeSessionsFor('MODERATOR', 'USER')).toBe(true);
    expect(canRevokeSessionsFor('MODERATOR', 'MODERATOR')).toBe(false);
    expect(canRevokeSessionsFor('SUPPORT', 'USER')).toBe(true);
    expect(canRevokeSessionsFor('SUPPORT', 'AUDITOR')).toBe(false);
    expect(canRevokeSessionsFor('AUDITOR', 'USER')).toBe(false);
    expect(canModerateTarget('MODERATOR', 'USER')).toBe(true);
    expect(canModerateTarget('MODERATOR', 'ADMIN')).toBe(false);
    expect(canModerateTarget('ADMIN', 'ADMIN')).toBe(true);
  });

  it('registers labels and the Security route for every staff role', () => {
    expect(ROLE_KEYS.AUDITOR).toBe('role.AUDITOR');
    expect(ROLE_KEYS.SUPPORT).toBe('role.SUPPORT');
    expect(EN_STRINGS['role.AUDITOR']).toBe('AUDITOR');
    expect(EN_STRINGS['role.SUPPORT']).toBe('SUPPORT');
    expect(VI_STRINGS['role.AUDITOR']).toBeTruthy();
    expect(VI_STRINGS['role.SUPPORT']).toBeTruthy();
    const security = ADMIN_NAV.find((item) => item.to === '/security');
    expect(security).toBeTruthy();
    expect(security?.adminOnly).toBeFalsy();
    expect(ROUTE_TITLES['/security']).toBe('nav.security');
    expect(ROUTE_BLURBS['/security']).toBe('page.security');
    expect(EN_STRINGS['nav.security']).toBe('Security');
    expect(VI_STRINGS['nav.security']).toBeTruthy();
  });
});

describe('Layout role-aware navigation', () => {
  for (const role of ['AUDITOR', 'SUPPORT'] as const) {
    it(`shows read-only pages and Security to ${role} while hiding ADMIN-only Social/E2EE`, async () => {
      sessionStorage.setItem('admin.accessToken', 'tok');
      apiMock.mockImplementation((path: string) => {
        if (path === '/api/v1/admin/me') return Promise.resolve({ userId: 'me-1', role, displayName: 'Me' });
        return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
      });
      render(
        <I18nProvider>
          <MemoryRouter initialEntries={['/overview']}>
            <SessionProvider>
              <Routes>
                <Route element={<Layout />}>
                  <Route path="/overview" element={<div>overview-page</div>} />
                </Route>
              </Routes>
            </SessionProvider>
          </MemoryRouter>
        </I18nProvider>,
      );
      await screen.findByText('overview-page', {}, { timeout: 4000 });
      expect(await screen.findByText(labelFromMap(ROLE_KEYS, role, (key) => EN_STRINGS[key]), {}, { timeout: 4000 })).toBeInTheDocument();
      expect(screen.getByRole('link', { name: 'Security' })).toBeInTheDocument();
      expect(screen.getByRole('link', { name: 'Audit' })).toBeInTheDocument();
      expect(screen.getByRole('link', { name: 'Ops' })).toBeInTheDocument();
      expect(screen.getByRole('link', { name: 'System' })).toBeInTheDocument();
      expect(screen.queryByRole('link', { name: 'Social' })).toBeNull();
      expect(screen.queryByRole('link', { name: 'Encryption' })).toBeNull();
    });
  }
});

function stubUsersPage(role: string, options: { rejectList?: ApiException } = {}) {
  const users = [
    user({ id: 'u-user', displayName: 'Mai', role: 'USER' }),
    user({ id: 'u-mod', displayName: 'Mod One', role: 'MODERATOR' }),
  ];
  apiMock.mockImplementation((path: string, opts?: { method?: string; body?: Record<string, unknown> }) => {
    if (path === '/api/v1/admin/me') return Promise.resolve({ userId: 'me-1', role, displayName: 'Me' });
    if (path.startsWith('/api/v1/admin/users?')) {
      if (options.rejectList) return Promise.reject(options.rejectList);
      return Promise.resolve(listPage(users));
    }
    if (path === '/api/v1/admin/users/deleted?limit=50') return Promise.resolve([]);
    if (/\/api\/v1\/admin\/users\/[^/]+\/notices\?/.test(path)) {
      return Promise.resolve({ items: [], page: 0, size: 10, total: 0, hasMore: false });
    }
    if (path.startsWith('/api/v1/admin/e2ee/users/')) return Promise.resolve([]);
    if (/^\/api\/v1\/admin\/users\/u-(user|mod)$/.test(path)) {
      const id = path.endsWith('u-mod') ? 'u-mod' : 'u-user';
      return Promise.resolve(userDetail(users.find((u) => u.id === id)!));
    }
    if (path.endsWith('/role') && opts?.method === 'PATCH') {
      return Promise.reject(new ApiException(409, 'LAST_ADMIN', 'Cannot demote the last admin'));
    }
    return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
  });
}

describe('UsersPage role gating', () => {
  it('renders AUDITOR read-only: no bulk selection, no moderation actions, no admin panels', async () => {
    const userEvt = userEvent.setup();
    stubUsersPage('AUDITOR');
    renderWithSession('AUDITOR', <UsersPage />, '/users');

    expect(await screen.findByText('Mai')).toBeInTheDocument();
    expect(screen.queryAllByRole('checkbox')).toHaveLength(0);
    expect(screen.queryByRole('group', { name: /bulk/i })).toBeNull();
    // Role filter still exposes the new roles for audits.
    expect(within(screen.getByLabelText('Role')).getByRole('option', { name: 'AUDITOR' })).toBeInTheDocument();
    expect(within(screen.getByLabelText('Role')).getByRole('option', { name: 'SUPPORT' })).toBeInTheDocument();

    await userEvt.click(screen.getByText('Mai'));
    const drawer = await screen.findByRole('dialog', { name: 'Mai' });
    expect(within(drawer).queryByRole('button', { name: 'Suspend' })).toBeNull();
    expect(within(drawer).queryByRole('button', { name: 'Revoke sessions' })).toBeNull();
    expect(within(drawer).queryByRole('button', { name: 'Warn user' })).toBeNull();
    expect(within(drawer).queryByLabelText('Change role')).toBeNull();
    expect(within(drawer).queryByRole('heading', { name: 'User history' })).toBeNull();
    expect(within(drawer).getByRole('heading', { name: 'Warnings and notices' })).toBeInTheDocument();
  });

  it('gives SUPPORT only Revoke sessions for plain USER targets and no actions on staff targets', async () => {
    const userEvt = userEvent.setup();
    stubUsersPage('SUPPORT');
    renderWithSession('SUPPORT', <UsersPage />, '/users');

    expect(await screen.findByText('Mai')).toBeInTheDocument();
    expect(screen.queryAllByRole('checkbox')).toHaveLength(0);

    await userEvt.click(screen.getByText('Mai'));
    let drawer = await screen.findByRole('dialog', { name: 'Mai' });
    expect(within(drawer).getByRole('button', { name: 'Revoke sessions' })).toBeInTheDocument();
    expect(within(drawer).queryByRole('button', { name: 'Suspend' })).toBeNull();
    expect(within(drawer).queryByRole('button', { name: 'Warn user' })).toBeNull();
    expect(within(drawer).queryByLabelText('Change role')).toBeNull();
    await userEvt.click(within(drawer).getByRole('button', { name: 'Close' }));

    await userEvt.click(screen.getByText('Mod One'));
    drawer = await screen.findByRole('dialog', { name: 'Mod One' });
    expect(within(drawer).queryByRole('button', { name: 'Revoke sessions' })).toBeNull();
    expect(within(drawer).queryByRole('button', { name: 'Suspend' })).toBeNull();
    expect(within(drawer).queryByRole('button', { name: 'Warn user' })).toBeNull();
  });

  it('limits MODERATOR bulk selection and actions to plain USER accounts', async () => {
    const userEvt = userEvent.setup();
    stubUsersPage('MODERATOR');
    renderWithSession('MODERATOR', <UsersPage />, '/users');

    expect(await screen.findByText('Mai')).toBeInTheDocument();
    const maiRow = screen.getByText('Mai').closest('tr') as HTMLElement;
    const modRow = screen.getByText('Mod One').closest('tr') as HTMLElement;
    expect(within(maiRow).getByRole('checkbox')).toBeEnabled();
    expect(within(modRow).getByRole('checkbox')).toBeDisabled();

    await userEvt.click(screen.getByText('Mai'));
    const drawer = await screen.findByRole('dialog', { name: 'Mai' });
    expect(within(drawer).getByRole('button', { name: 'Suspend' })).toBeInTheDocument();
    expect(within(drawer).getByRole('button', { name: 'Revoke sessions' })).toBeInTheDocument();
    expect(within(drawer).getByRole('button', { name: 'Warn user' })).toBeInTheDocument();
    expect(within(drawer).queryByLabelText('Change role')).toBeNull();
    expect(within(drawer).queryByRole('heading', { name: 'Push notification devices' })).toBeNull();
    expect(within(drawer).queryByRole('button', { name: 'View devices' })).toBeNull();
  });

  it('lets ADMIN assign every role, excluding the current one, and surfaces LAST_ADMIN errors', async () => {
    const userEvt = userEvent.setup();
    stubUsersPage('ADMIN');
    renderWithSession('ADMIN', <UsersPage />, '/users');

    expect(await screen.findByText('Mod One')).toBeInTheDocument();
    await userEvt.click(screen.getByText('Mod One'));
    const drawer = await screen.findByRole('dialog', { name: 'Mod One' });
    const roleSelect = within(drawer).getByLabelText('Change role');
    const options = within(roleSelect).getAllByRole('option').map((o) => o.getAttribute('value'));
    expect(options).toEqual(['', 'USER', 'AUDITOR', 'SUPPORT', 'ADMIN']);

    await userEvt.selectOptions(roleSelect, 'AUDITOR');
    const dialog = await screen.findByRole('alertdialog', { name: /Change role/ });
    await userEvt.type(within(dialog).getByLabelText(/Reason/), 'team change');
    await userEvt.click(within(dialog).getByRole('button', { name: 'Confirm' }));

    await waitFor(() => expect(apiMock).toHaveBeenCalledWith(
      '/api/v1/admin/users/u-mod/role',
      { method: 'PATCH', body: { role: 'AUDITOR', reason: 'team change' } },
    ));
    expect(await within(drawer).findByText(
      'This is the last active administrator. Give another active account administrator access first.',
    )).toBeInTheDocument();
  });

  it('shows a clear forbidden error when a page request is rejected with 403', async () => {
    stubUsersPage('AUDITOR', { rejectList: new ApiException(403, 'NOT_ADMIN', 'Admin role required') });
    renderWithSession('AUDITOR', <UsersPage />, '/users');
    expect(await screen.findByText(
      'You do not have permission for this action. Contact an administrator if you need access.',
    )).toBeInTheDocument();
  });
});

const ALERT_ID = '11111111-1111-4111-8111-111111111111';
const alertSummary: AlertSummary = {
  id: ALERT_ID,
  messageId: 'm1',
  conversationId: 'c1',
  senderId: 'u-sender',
  messageSeq: 1,
  category: 'SCAM_PHISHING',
  severity: 'HIGH',
  ruleNames: ['phish'],
  snippet: 'suspicious snippet',
  snippetTombstoned: false,
  status: 'OPEN',
  assigneeId: null,
  escalated: false,
  dryRun: false,
  createdAt: '2026-12-20T00:00:00Z',
  resolutionReason: null,
  assignmentRevision: 0,
  assigneeName: null,
};

const alertDetail: AlertDetail = {
  alert: alertSummary,
  notes: [{ id: 1, alertId: ALERT_ID, authorId: 'u-mod', authorName: 'Mod', body: 'Existing note', createdAt: '2026-12-20T01:00:00Z' }],
  senderDisplayName: 'Sender',
};

function stubAlerts(role: string) {
  apiMock.mockImplementation((path: string, opts?: { method?: string; body?: Record<string, unknown> }) => {
    if (path === '/api/v1/admin/me') return Promise.resolve({ userId: 'me-1', role, displayName: 'Me' });
    if (path === '/api/v1/admin/alerts/assignees') {
      return Promise.resolve([{ userId: 'u-mod', displayName: 'Mod', role: 'MODERATOR' }]);
    }
    if (path.startsWith('/api/v1/admin/alerts?')) {
      return Promise.resolve({
        ...listPage([alertSummary]),
        safetySignals: [],
        contentSignals: [],
        legacyRevealEnabled: true,
      });
    }
    if (path === `/api/v1/admin/alerts/${ALERT_ID}`) return Promise.resolve(alertDetail);
    if (path === `/api/v1/admin/alerts/${ALERT_ID}/notes` && opts?.method === 'POST') {
      expect(opts.body).toEqual({ body: 'Support note' });
      return Promise.resolve(undefined);
    }
    return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
  });
}

describe('AlertsPage role gating', () => {
  it('keeps AUDITOR read-only: no status actions, no note form, no reveal, no selection', async () => {
    const userEvt = userEvent.setup();
    stubAlerts('AUDITOR');
    renderWithSession('AUDITOR', <AlertsPage />, `/alerts?alert=${ALERT_ID}`);

    expect(await screen.findByText('Existing note')).toBeInTheDocument();
    const drawer = screen.getByRole('dialog');
    for (const name of ['Assign to me', 'Acknowledge', 'Resolve', 'Dismiss', 'Escalate', 'Warn user', 'Reveal context']) {
      expect(within(drawer).queryByRole('button', { name }), name).toBeNull();
    }
    expect(within(drawer).queryByLabelText('Add a note')).toBeNull();
    expect(within(drawer).queryByRole('button', { name: 'Add' })).toBeNull();
    expect(screen.queryByRole('checkbox', { name: /^Select / })).toBeNull();
    expect(screen.queryByRole('button', { name: /Dismiss selected/ })).toBeNull();
    void userEvt;
  });

  it('lets SUPPORT add alert notes while hiding operator status/assignment/reveal actions', async () => {
    const userEvt = userEvent.setup();
    stubAlerts('SUPPORT');
    renderWithSession('SUPPORT', <AlertsPage />, `/alerts?alert=${ALERT_ID}`);

    expect(await screen.findByText('Existing note')).toBeInTheDocument();
    const drawer = screen.getByRole('dialog');
    for (const name of ['Assign to me', 'Acknowledge', 'Resolve', 'Dismiss', 'Escalate', 'Warn user', 'Reveal context']) {
      expect(within(drawer).queryByRole('button', { name }), name).toBeNull();
    }
    expect(within(drawer).queryByRole('combobox', { name: 'Assignee' })).toBeNull();
    const note = within(drawer).getByLabelText('Add a note');
    await userEvt.type(note, 'Support note');
    await userEvt.click(within(drawer).getByRole('button', { name: 'Add' }));
    await waitFor(() => expect(apiMock).toHaveBeenCalledWith(
      `/api/v1/admin/alerts/${ALERT_ID}/notes`,
      { method: 'POST', body: { body: 'Support note' } },
    ));
  });
});

const FEED_REPORT_ID = '22222222-2222-4222-8222-222222222222';
const feedReport: FeedReport = {
  id: FEED_REPORT_ID,
  targetType: 'POST',
  targetId: 'p1',
  reason: 'SPAM',
  details: 'looks like an ad',
  messageSnapshot: 'Buy now',
  status: 'OPEN',
  createdAt: '2026-11-17T08:00:00Z',
  reporterId: 'u-reporter',
  reporterName: 'Reporter',
  authorId: 'u-author',
  authorName: 'Mai',
  targetBody: 'Buy now',
  targetDeleted: false,
  targetHidden: false,
  targetHasVideo: true,
  targetCreatedAt: '2026-11-17T07:00:00Z',
  assignmentRevision: 0,
  assigneeId: null,
  assigneeName: null,
};

function stubFeed(role: string) {
  apiMock.mockImplementation((path: string) => {
    if (path === '/api/v1/admin/me') return Promise.resolve({ userId: 'me-1', role, displayName: 'Me' });
    if (path === '/api/v1/admin/feed/assignees') {
      return Promise.resolve([{ userId: 'u-mod', displayName: 'Mod', role: 'MODERATOR' }]);
    }
    if (path.startsWith('/api/v1/admin/feed/reports?')) return Promise.resolve(listPage([feedReport]));
    if (path === `/api/v1/admin/feed/reports/${FEED_REPORT_ID}/timeline`) {
      return Promise.resolve({ events: [], notes: [] });
    }
    return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
  });
}

describe('FeedPage and ReportsPage role gating', () => {
  it('hides all feed moderation controls from AUDITOR while keeping the queue and case timeline readable', async () => {
    const userEvt = userEvent.setup();
    stubFeed('AUDITOR');
    renderWithSession('AUDITOR', <FeedPage />, '/feed');

    expect(await screen.findByText('Mai')).toBeInTheDocument();
    expect(screen.queryByRole('checkbox', { name: 'Select all' })).toBeNull();
    expect(screen.queryByRole('checkbox', { name: /^Select / })).toBeNull();
    for (const name of ['Hide', 'Dismiss', 'Mark reviewed', 'Load reported video', 'Assign report', 'Claim report']) {
      expect(screen.queryByRole('button', { name }), name).toBeNull();
    }
    await userEvt.click(screen.getByRole('button', { name: 'Case' }));
    expect(await screen.findByText('No events yet.')).toBeInTheDocument();
    expect(screen.queryByLabelText('Add a note')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Add note' })).toBeNull();
  });

  it('hides all feed moderation controls from SUPPORT as well', async () => {
    stubFeed('SUPPORT');
    renderWithSession('SUPPORT', <FeedPage />, '/feed');
    expect(await screen.findByText('Mai')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Hide' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Dismiss' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Load reported video' })).toBeNull();
    expect(screen.queryByRole('checkbox', { name: 'Select all' })).toBeNull();
    expect(screen.queryByRole('checkbox', { name: /^Select / })).toBeNull();
  });

  it('keeps MODERATOR operator actions but hides ADMIN-only assignment', async () => {
    stubFeed('MODERATOR');
    renderWithSession('MODERATOR', <FeedPage />, '/feed');
    expect(await screen.findByText('Mai')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Hide' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Dismiss' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Claim report' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Assign report' })).toBeNull();
  });

  const safetyReport: SafetyReport = {
    id: 'sr1',
    targetType: 'MESSAGE',
    targetId: 'm1',
    reason: 'HARASSMENT',
    details: 'detail',
    messageSnapshot: 'snapshot',
    snapshotReporterProvided: false,
    status: 'OPEN',
    createdAt: '2026-11-17T08:00:00Z',
    reporterId: 'u-reporter',
    reporterName: 'Reporter',
    assigneeId: null,
    assigneeName: null,
    assignmentRevision: 0,
    targetUserId: 'u-target',
    targetUserName: 'Target',
    targetUserDeleted: false,
    targetUserSuspended: false,
    conversationId: 'c1',
    conversationType: null,
    conversationName: null,
    senderId: 'u-sender',
    senderName: 'Sender',
    messageType: 'TEXT',
    messageSeq: 1,
    targetCreatedAt: '2026-11-17T07:00:00Z',
    targetDeleted: false,
    targetExpired: false,
  };

  it('hides report resolve/assign/bulk/evidence/note controls from AUDITOR and SUPPORT', async () => {
    for (const role of ['AUDITOR', 'SUPPORT'] as const) {
      apiMock.mockReset();
      apiMock.mockImplementation((path: string) => {
        if (path === '/api/v1/admin/me') return Promise.resolve({ userId: 'me-1', role, displayName: 'Me' });
        if (path.startsWith('/api/v1/admin/reports?')) return Promise.resolve(listPage([safetyReport]));
        if (path === '/api/v1/admin/reports/sr1/timeline') return Promise.resolve({ events: [], notes: [] });
        return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
      });
      const view = renderWithSession(role, <ReportsPage />, '/reports');
      expect(await screen.findByText(/Sender/)).toBeInTheDocument();
      expect(screen.queryByRole('checkbox', { name: 'Select all' })).toBeNull();
      expect(screen.queryByRole('checkbox', { name: /^Select / })).toBeNull();
      for (const name of ['Dismiss', 'Mark reviewed', 'Assign report', 'Claim report', 'View evidence']) {
        expect(screen.queryByRole('button', { name }), `${role} ${name}`).toBeNull();
      }
      view.unmount();
    }
  });
});

const auditEntry: AuditEntry = {
  id: 1,
  actorId: 'u-admin',
  actorName: 'Root',
  actorRole: 'ADMIN',
  action: 'USER_SUSPEND',
  targetType: 'USER',
  targetId: 'u1',
  reason: 'audit',
  detail: null,
  ip: '127.0.0.1',
  createdAt: '2026-12-20T00:00:00Z',
};

describe('AuditPage and OpsPage read-only access for AUDITOR', () => {
  it('AUDITOR can read audit rows but cannot export or mutate saved views', async () => {
    const userEvt = userEvent.setup();
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve({ userId: 'me-1', role: 'AUDITOR', displayName: 'Me' });
      if (path.startsWith('/api/v1/admin/audit?')) return Promise.resolve(listPage([auditEntry]));
      if (path === '/api/v1/admin/audit/views') {
        return Promise.resolve([{
          id: 'v1',
          userId: 'u-admin',
          name: 'Saved view A',
          filters: {},
          createdAt: '2026-12-20T00:00:00Z',
          updatedAt: '2026-12-20T00:00:00Z',
        }]);
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderWithSession('AUDITOR', <AuditPage />, '/audit');
    expect(await screen.findByText('USER_SUSPEND')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Export CSV' })).toBeNull();
    expect(screen.queryByText('Async exports')).toBeNull();
    expect(screen.queryByText('Expected release')).toBeNull();

    await userEvt.click(screen.getByText('Saved views'));
    expect(await screen.findByText('Saved view A', { selector: 'option' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Apply' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Update' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Save current filters' })).toBeNull();
    expect(screen.queryByLabelText('View name')).toBeNull();
  });

  it('AUDITOR sees Ops status but no runtime editors or admin pipeline reads', async () => {
    const opsStatus: OpsStatus = {
      checkedAt: '2026-11-17T09:00:00Z',
      release: { releaseSha: '1111111', version: '1.2.3', builtAt: '2026-11-17T07:00:00Z' },
      expectedRelease: { sha: null, version: null, tag: null, revision: 0, source: 'default', updatedBy: null, updatedAt: null },
      flyway: { status: 'UP', currentVersion: '91', appliedCount: 91, failedCount: 0, detail: 'ok' },
      database: { status: 'UP', latencyMs: 12, detail: 'primary' },
      appUpdate: { enabled: true, latestVersionName: '1.2.4', latestVersionCode: 124, minSupportedVersionCode: 100, gracePeriodDays: 7 },
      alertPipeline: {
        enabled: true,
        dryRun: false,
        referenceOnly: true,
        revision: 2,
        source: 'runtime',
        overrides: null,
        defaults: null,
        updatedBy: null,
        updatedAt: null,
      },
      alertPipelineQueue: {
        depth: 0,
        capacity: 500,
        dropped: 0,
        scanned: 0,
        alertsCreated: 0,
        optOutSkips: 0,
        failures: 0,
        retentionEnabled: true,
        retentionDryRun: false,
        retentionDays: 30,
      },
      peers: [],
      backup: {
        configured: false,
        status: 'NOT_CONFIGURED',
        latestBundle: null,
        latestManifestAt: null,
        ageHours: null,
        stale: false,
        staleAfterHours: 24,
        restoreDrill: null,
        detail: null,
      },
      driftFlags: [],
      healthy: true,
    };
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve({ userId: 'me-1', role: 'AUDITOR', displayName: 'Me' });
      if (path === '/api/v1/admin/ops/status') return Promise.resolve(opsStatus);
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderWithSession('AUDITOR', <OpsPage />, '/ops');
    expect(await screen.findByRole('heading', { name: 'Drift' })).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'Release' })).toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'Runtime alert pipeline' })).toBeNull();
    expect(screen.queryByRole('heading', { name: 'Expected release' })).toBeNull();
    expect(apiMock).not.toHaveBeenCalledWith('/api/v1/admin/ops/alert-pipeline');
    expect(apiMock).not.toHaveBeenCalledWith('/api/v1/admin/ops/release-expectation');
  });
});

describe('RulesPage and ModerationPage read-only gating for AUDITOR', () => {
  it('AUDITOR sees rules and moderation queue but no rule mutations, rescan, or test tool', async () => {
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve({ userId: 'me-1', role: 'AUDITOR', displayName: 'Me' });
      if (path === '/api/v1/admin/rules') {
        return Promise.resolve([{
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
        }]);
      }
      if (path === '/api/v1/admin/alerts/assignees') return Promise.resolve([]);
      if (path.startsWith('/api/v1/admin/moderation/queue?')) return Promise.resolve(listPage([]));
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });

    const rulesView = renderWithSession('AUDITOR', <RulesPage />, '/rules');
    expect(await screen.findByText('phish-en')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /New rule/i })).toBeNull();
    expect(screen.queryByRole('button', { name: /Test phish-en/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /Edit phish-en/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /Delete phish-en/ })).toBeNull();
    expect(screen.getByRole('checkbox', { name: /Enabled phish-en/ })).toBeDisabled();
    expect(screen.queryByRole('heading', { name: 'Test a rule' })).toBeNull();
    rulesView.unmount();

    apiMock.mockClear();
    renderWithSession('AUDITOR', <ModerationPage />, '/moderation');
    await waitFor(() => expect(apiMock).toHaveBeenCalledWith(expect.stringContaining('/moderation/queue?')));
    expect(screen.queryByRole('button', { name: 'Rescan content' })).toBeNull();
    expect(await screen.findByText('Nothing here')).toBeInTheDocument();
  });
});

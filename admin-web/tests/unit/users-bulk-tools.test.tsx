import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import UsersPage from '../../src/pages/UsersPage';
import { I18nProvider } from '../../src/i18n';
import { SessionProvider } from '../../src/auth';
import {
  ApiException,
  type Page,
  type UserBulkResult,
  type UserDetail,
  type UserSummary,
} from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;
const adminMe = { userId: 'me-admin', role: 'ADMIN', displayName: 'Root' };
const modMe = { userId: 'mod-1', role: 'MODERATOR', displayName: 'Mod' };

const userRow = (over: Partial<UserSummary> = {}): UserSummary => ({
  id: 'u1',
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

const detail = (over: Partial<UserSummary> = {}): UserDetail => ({
  user: userRow(over),
  deviceCount: 2,
  sessionCount: 3,
  conversationCount: 4,
  alertCount: 1,
});

const pageOf = (items: UserSummary[]): Page<UserSummary> => ({
  items,
  page: 0,
  size: 25,
  total: items.length,
  hasMore: false,
});

function renderPage() {
  sessionStorage.setItem('admin.accessToken', 'tok');
  return render(
    <I18nProvider>
      <MemoryRouter initialEntries={['/users']}>
        <SessionProvider>
          <UsersPage />
        </SessionProvider>
      </MemoryRouter>
    </I18nProvider>,
  );
}

type Handlers = {
  me?: typeof adminMe | typeof modMe;
  list?: UserSummary[];
  bulk?: (body: unknown) => Promise<UserBulkResult>;
  exportBundle?: unknown;
  deletion?: unknown;
  deletionStatus?: number;
};

const stub = (handlers: Handlers = {}) =>
  apiMock.mockImplementation((path: string, opts?: { method?: string; body?: unknown }) => {
    if (path === '/api/v1/admin/me') return Promise.resolve(handlers.me ?? adminMe);
    if (path.startsWith('/api/v1/admin/users?')) {
      return Promise.resolve(pageOf(handlers.list ?? [userRow()]));
    }
    if (path === '/api/v1/admin/users/bulk' && opts?.method === 'POST') {
      return handlers.bulk
        ? handlers.bulk(opts.body)
        : Promise.resolve({ bulkId: 'b1', action: 'SUSPEND', total: 1, succeeded: 1, failed: 0, results: [] });
    }
    if (path === '/api/v1/admin/users/u1/data-export' && opts?.method === 'POST') {
      return Promise.resolve(handlers.exportBundle ?? {
        generatedAt: '2026-11-17T10:00:00Z',
        subjectUserId: 'u1',
        requestedBy: 'me-admin',
        reason: 'subject request',
        purpose: null,
        profile: { displayName: 'Mai' },
        counts: { notices: 1 },
        notices: [],
        feedPosts: [],
        conversations: [],
        limits: {},
        excluded: ['message_bodies'],
      });
    }
    if (path === '/api/v1/admin/users/u1/deletion-status') {
      if (handlers.deletionStatus === 429) {
        return Promise.reject(new ApiException(429, 'RATE_LIMITED', 'slow', 15));
      }
      return Promise.resolve(handlers.deletion ?? {
        userId: 'u1',
        deletedAt: '2026-11-10T10:00:00Z',
        deleted: true,
        passed: false,
        checks: [
          { name: 'messages_removed', passed: false, expected: '0', actual: 2, note: 'still present' },
          { name: 'sessions_revoked', passed: true, expected: '0', actual: 0, note: null },
        ],
        checkedAt: '2026-11-17T10:05:00Z',
      });
    }
    if (path === '/api/v1/admin/users/u1') return Promise.resolve(detail());
    if (/^\/api\/v1\/admin\/users\/[^/]+\/notices\?/.test(path)) {
      return Promise.resolve({ items: [], page: 0, size: 10, total: 0, hasMore: false });
    }
    if (path.startsWith('/api/v1/admin/e2ee/users/') && path.endsWith('/devices')) {
      return Promise.resolve([]);
    }
    return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
  });

let anchorClickMock: ReturnType<typeof vi.spyOn>;
let createObjectURLMock: ReturnType<typeof vi.fn>;
let revokeObjectURLMock: ReturnType<typeof vi.fn>;
let clickedDownload = '';
const originalCreateObjectURL = URL.createObjectURL;
const originalRevokeObjectURL = URL.revokeObjectURL;

beforeEach(() => {
  apiMock.mockReset();
  localStorage.clear();
  sessionStorage.clear();
  clickedDownload = '';
  createObjectURLMock = vi.fn().mockReturnValue('blob:https://admin.test/export');
  revokeObjectURLMock = vi.fn();
  Object.defineProperty(URL, 'createObjectURL', { configurable: true, writable: true, value: createObjectURLMock });
  Object.defineProperty(URL, 'revokeObjectURL', { configurable: true, writable: true, value: revokeObjectURLMock });
  anchorClickMock = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (this: HTMLAnchorElement) {
    clickedDownload = this.download;
  });
});

afterEach(() => {
  anchorClickMock.mockRestore();
  if (originalCreateObjectURL) {
    Object.defineProperty(URL, 'createObjectURL', { configurable: true, writable: true, value: originalCreateObjectURL });
  } else {
    delete (URL as unknown as Record<string, unknown>).createObjectURL;
  }
  if (originalRevokeObjectURL) {
    Object.defineProperty(URL, 'revokeObjectURL', { configurable: true, writable: true, value: originalRevokeObjectURL });
  } else {
    delete (URL as unknown as Record<string, unknown>).revokeObjectURL;
  }
});

describe('UsersPage bulk moderation', () => {
  it('selects a page with indeterminate state and posts a reasoned bulk suspend with per-target results', async () => {
    const user = userEvent.setup();
    const list = [
      userRow({ id: 'u1', displayName: 'Mai' }),
      userRow({ id: 'u2', displayName: 'Lan' }),
      userRow({ id: 'u3', displayName: 'Gone', deletedAt: '2026-11-01T00:00:00Z' }),
    ];
    let bulkBody: unknown = null;
    let closed = false;
    apiMock.mockImplementation((path: string, opts?: { method?: string; body?: unknown }) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(adminMe);
      if (path.startsWith('/api/v1/admin/users?')) return Promise.resolve(pageOf(closed ? list : list));
      if (path === '/api/v1/admin/users/bulk' && opts?.method === 'POST') {
        bulkBody = opts.body;
        closed = true;
        return Promise.resolve({
          bulkId: 'bulk-1',
          action: 'SUSPEND',
          total: 2,
          succeeded: 1,
          failed: 1,
          results: [
            { userId: 'u1', success: true, code: null, message: null, noticeId: null },
            { userId: 'u2', success: false, code: 'FORBIDDEN', message: 'You cannot perform this action on yourself', noticeId: null },
          ],
        });
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderPage();
    await screen.findByText('Mai');

    const selectAll = screen.getByRole('checkbox', { name: 'Select all' });
    expect(screen.getByRole('checkbox', { name: 'Select u3' })).toBeDisabled();
    await user.click(screen.getByRole('checkbox', { name: 'Select u1' }));
    expect(selectAll).toBePartiallyChecked();
    expect(screen.getByText('1 selected')).toBeInTheDocument();
    await user.click(selectAll);
    expect(selectAll).toBeChecked();
    expect(screen.getByText('2 selected')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Suspend' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Suspend' });
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    expect(within(dialog).getByText('A reason is required')).toBeInTheDocument();
    expect(bulkBody).toBeNull();
    await user.type(within(dialog).getByLabelText(/Reason/), 'spam ring');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));

    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/users/bulk', {
        method: 'POST',
        body: { action: 'SUSPEND', userIds: ['u1', 'u2'], reason: 'spam ring' },
      }),
    );
    expect(bulkBody).toEqual({ action: 'SUSPEND', userIds: ['u1', 'u2'], reason: 'spam ring' });
    const result = await screen.findByRole('region', { name: 'Bulk action results' });
    expect(within(result).getByText('1 succeeded, 1 failed of 2')).toBeInTheDocument();
    expect(within(result).getByText(/You cannot perform this action on yourself/)).toBeInTheDocument();
    expect(within(result).getByText(/Not permitted/)).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByText('2 selected')).toBeNull());
  });

  it('omits the optional reason for bulk unsuspend and keeps the dialog open on rate limit', async () => {
    const user = userEvent.setup();
    stub({
      bulk: (body) => {
        const b = body as { action: string };
        if (b.action === 'UNSUSPEND') {
          return Promise.reject(new ApiException(429, 'RATE_LIMITED', 'slow', 20));
        }
        return Promise.resolve({ bulkId: 'b', action: 'REVOKE_SESSIONS', total: 1, succeeded: 1, failed: 0, results: [] });
      },
    });
    renderPage();
    await screen.findByText('Mai');
    await user.click(screen.getByRole('checkbox', { name: 'Select u1' }));

    await user.click(screen.getByRole('button', { name: 'Unsuspend' }));
    let dialog = screen.getByRole('alertdialog', { name: 'Unsuspend' });
    expect(within(dialog).getByLabelText('Reason')).not.toBeRequired();
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/users/bulk', {
        method: 'POST',
        body: { action: 'UNSUSPEND', userIds: ['u1'] },
      }),
    );
    expect(await within(dialog).findByRole('alert')).toHaveTextContent(/Too many requests/);
    await user.click(within(dialog).getByRole('button', { name: 'Cancel' }));

    await user.click(screen.getByRole('button', { name: 'Revoke sessions' }));
    dialog = screen.getByRole('alertdialog', { name: 'Revoke sessions' });
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/users/bulk', {
        method: 'POST',
        body: { action: 'REVOKE_SESSIONS', userIds: ['u1'] },
      }),
    );
  });

  it('requires a reason for bulk warn and clears the selection on filter change', async () => {
    const user = userEvent.setup();
    stub();
    renderPage();
    await screen.findByText('Mai');
    await user.click(screen.getByRole('checkbox', { name: 'Select u1' }));
    expect(screen.getByText('1 selected')).toBeInTheDocument();
    await user.selectOptions(screen.getByLabelText('Status'), 'active');
    await waitFor(() => expect(screen.queryByText('1 selected')).toBeNull());

    await user.click(await screen.findByRole('checkbox', { name: 'Select u1' }));
    await user.click(screen.getByRole('button', { name: 'Warn user' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Warn user' });
    expect(within(dialog).getByLabelText(/Reason/)).toBeRequired();
    expect(within(dialog).getByLabelText('Warning type')).toHaveValue('ACCOUNT');
    expect(within(dialog).getByText(
      'Internal only — recorded in the audit log and never shown to the user.',
    )).toBeInTheDocument();
    await user.type(within(dialog).getByLabelText(/Reason/), 'warning');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/users/bulk', {
        method: 'POST',
        body: { action: 'WARN', userIds: ['u1'], reason: 'warning', category: 'ACCOUNT' },
      }),
    );
  });

  it('sends category and custom message only for bulk WARN', async () => {
    const user = userEvent.setup();
    const bodies: unknown[] = [];
    stub({
      bulk: (body) => {
        bodies.push(body);
        return Promise.resolve({
          bulkId: 'b1',
          action: 'WARN',
          total: 1,
          succeeded: 1,
          failed: 0,
          results: [],
        });
      },
    });
    renderPage();
    await screen.findByText('Mai');
    await user.click(screen.getByRole('checkbox', { name: 'Select u1' }));
    await user.click(screen.getByRole('button', { name: 'Warn user' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Warn user' });
    await user.selectOptions(within(dialog).getByLabelText('Warning type'), 'MESSAGE');
    await user.type(
      within(dialog).getByLabelText(/User-facing message/),
      '  Please review the rules  ',
    );
    await user.type(within(dialog).getByLabelText(/Reason/), 'repeat spam');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(bodies).toEqual([{
        action: 'WARN',
        userIds: ['u1'],
        reason: 'repeat spam',
        category: 'MESSAGE',
        message: 'Please review the rules',
      }]),
    );

    await user.click(await screen.findByRole('checkbox', { name: 'Select u1' }));
    await user.click(screen.getByRole('button', { name: 'Unsuspend' }));
    const unsuspendDialog = screen.getByRole('alertdialog', { name: 'Unsuspend' });
    await user.click(within(unsuspendDialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(bodies[1]).toEqual({ action: 'UNSUSPEND', userIds: ['u1'] }),
    );
  });
});

describe('UsersPage data tools', () => {
  it('exports user data with a required reason, previews JSON and downloads it', async () => {
    const user = userEvent.setup();
    stub();
    renderPage();
    await user.click(await screen.findByText('Mai'));
    await screen.findByRole('dialog');
    expect(await screen.findByRole('heading', { name: 'Data tools' })).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Export data' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Export data' });
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    expect(within(dialog).getByText('A reason is required')).toBeInTheDocument();
    expect(apiMock).not.toHaveBeenCalledWith(
      '/api/v1/admin/users/u1/data-export',
      expect.anything(),
    );
    await user.type(within(dialog).getByLabelText(/Reason/), 'subject request');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));

    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/users/u1/data-export', {
        method: 'POST',
        body: { reason: 'subject request' },
        noStore: true,
      }),
    );
    expect(await screen.findByText(/subjectUserId/)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Download JSON' }));
    expect(createObjectURLMock).toHaveBeenCalledTimes(1);
    expect(clickedDownload).toBe('user-u1-data-export.json');
    expect(revokeObjectURLMock).toHaveBeenCalledWith('blob:https://admin.test/export');

    await user.click(screen.getByRole('button', { name: 'Hide export' }));
    expect(screen.queryByText('JSON preview')).toBeNull();
  });

  it('shows deletion status checks with pass/fail', async () => {
    const user = userEvent.setup();
    stub();
    renderPage();
    await user.click(await screen.findByText('Mai'));
    await screen.findByRole('dialog');
    await screen.findByRole('heading', { name: 'Data tools' });

    await user.click(screen.getByRole('button', { name: 'Deletion status' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/users/u1/deletion-status', { noStore: true }),
    );
    expect(await screen.findByText('messages_removed')).toBeInTheDocument();
    expect(screen.getByText('sessions_revoked')).toBeInTheDocument();
    expect(screen.getByText('still present')).toBeInTheDocument();
    expect(screen.getAllByText('Failed').length).toBeGreaterThanOrEqual(2);
    expect(screen.getAllByText('Passed').length).toBeGreaterThanOrEqual(1);
  });

  it('maps deletion status rate limits inside the drawer', async () => {
    const user = userEvent.setup();
    stub({ deletionStatus: 429 });
    renderPage();
    await user.click(await screen.findByText('Mai'));
    await screen.findByRole('dialog');
    await screen.findByRole('heading', { name: 'Data tools' });
    await user.click(screen.getByRole('button', { name: 'Deletion status' }));
    expect(await screen.findByRole('alert')).toHaveTextContent(/Too many requests/);
    expect(screen.queryByText('messages_removed')).toBeNull();
  });

  it('hides data tools from moderators', async () => {
    const user = userEvent.setup();
    stub({ me: modMe });
    renderPage();
    await user.click(await screen.findByText('Mai'));
    await screen.findByRole('dialog');
    expect(screen.queryByRole('heading', { name: 'Data tools' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Export data' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Deletion status' })).toBeNull();
  });
});

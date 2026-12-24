import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, useNavigate } from 'react-router-dom';
import UsersPage from '../../src/pages/UsersPage';
import { I18nProvider } from '../../src/i18n';
import { SessionProvider } from '../../src/auth';
import {
  ApiException,
  type Page,
  type UserDetail,
  type UserSummary,
} from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;

const me = { userId: 'me-admin', role: 'ADMIN', displayName: 'Root' };

const user = (over: Partial<UserSummary> = {}): UserSummary => ({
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
  user: user(over),
  deviceCount: 2,
  sessionCount: 3,
  conversationCount: 4,
  alertCount: 1,
});

const page = (items: UserSummary[]): Page<UserSummary> => ({
  items,
  page: 0,
  size: 25,
  total: items.length,
  hasMore: false,
});

// Route api calls by path so the page's list/detail/deleted endpoints and the
// SessionProvider /me lookup can each be stubbed independently of call order.
// NOTE: UsersPage refetches continuously (its `latest` callback identity is
// unstable), so one-shot mocks are unsafe — every path needs a stable route.
const stubRoutes = ({
  list = page([user()]),
  userDetail = detail(),
  deleted = [] as UserSummary[],
  fail = [] as string[],
}: {
  list?: Page<UserSummary>;
  userDetail?: UserDetail;
  deleted?: UserSummary[];
  fail?: string[];
} = {}) =>
  apiMock.mockImplementation((path: string) => {
    if (fail.includes(path)) {
      return Promise.reject(new ApiException(500, 'X', 'boom'));
    }
    if (path === '/api/v1/admin/me') return Promise.resolve(me);
    if (path.startsWith('/api/v1/admin/e2ee/users/') && path.endsWith('/devices')) {
      return Promise.resolve([]);
    }
    if (path === '/api/v1/admin/users/deleted?limit=50') {
      return Promise.resolve(deleted);
    }
    if (path.startsWith('/api/v1/admin/users?')) return Promise.resolve(list);
    if (/^\/api\/v1\/admin\/users\/[^/]+\/notices\?/.test(path)) {
      return Promise.resolve({ items: [], page: 0, size: 10, total: 0, hasMore: false });
    }
    if (path.startsWith('/api/v1/admin/users/')) return Promise.resolve(userDetail);
    return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
  });

const renderPage = ({
  withSession = true,
  initialEntry = '/users',
}: { withSession?: boolean; initialEntry?: string } = {}) => {
  if (withSession) sessionStorage.setItem('admin.accessToken', 'tok');
  return render(
    <I18nProvider>
      <MemoryRouter initialEntries={[initialEntry]}>
        <SessionProvider>
          <UsersPage />
        </SessionProvider>
      </MemoryRouter>
    </I18nProvider>,
  );
};

beforeEach(() => {
  apiMock.mockReset();
  localStorage.clear();
  sessionStorage.clear();
});

describe('UsersPage', () => {
  it('lists users with name, role and resolved status labels', async () => {
    stubRoutes({ list: page([user(), user({ id: 'u2', displayName: null, phone: null, suspendedAt: '2026-11-01T00:00:00Z' })]) });
    const { container } = renderPage();

    const row = (await screen.findByText('Mai')).closest('tr') as HTMLElement;
    const rows = container.querySelectorAll('tbody tr');
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/users?page=0&size=25');
    expect(within(row).getByText('+84901234567')).toBeInTheDocument();
    expect(within(row).getByText('USER')).toBeInTheDocument();
    expect(within(row).getByText('Active')).toBeInTheDocument();

    // displayName/phone fall back to a dash, suspended status resolves
    const row2 = rows[1] as HTMLElement;
    expect(within(row2).getByText('Suspended')).toBeInTheDocument();
    expect(within(row2).getAllByText('—').length).toBeGreaterThan(0);
    // i18n keys are resolved, not leaked raw
    expect(screen.getByRole('columnheader', { name: 'User' })).toBeInTheDocument();
    expect(container.textContent).not.toMatch(/\b(users|common)\.[a-z]/);
  });

  it('shows email for email-only accounts in the list and detail drawer', async () => {
    const userEvt = userEvent.setup();
    const emailUser = user({
      id: 'u-email',
      displayName: 'Email Only',
      phone: null,
      email: 'only.email@example.com',
    });
    stubRoutes({
      list: page([emailUser]),
      userDetail: detail({
        id: 'u-email',
        displayName: 'Email Only',
        phone: null,
        email: 'only.email@example.com',
      }),
    });
    renderPage();
    const row = (await screen.findByText('Email Only')).closest('tr') as HTMLElement;
    expect(within(row).getByText('only.email@example.com')).toBeInTheDocument();
    await userEvt.click(within(row).getByText('Email Only'));
    const drawer = await screen.findByRole('dialog', { name: 'Email Only' });
    expect(await within(drawer).findByText('only.email@example.com')).toBeInTheDocument();
    expect(within(drawer).getByText('Email')).toBeInTheDocument();
  });

  it('lets an admin send a warning with category and optional user-facing message', async () => {
    const userEvt = userEvent.setup();
    stubRoutes();
    renderPage();
    await userEvt.click(await screen.findByText('Mai'));
    const drawer = await screen.findByRole('dialog', { name: 'Mai' });
    await userEvt.click(within(drawer).getByRole('button', { name: 'Warn user' }));

    const dialog = await screen.findByRole('alertdialog', { name: 'Warn user' });
    expect(within(dialog).getByLabelText('Warning type')).toHaveValue('ACCOUNT');
    expect(within(dialog).getByText(
      'Internal only — recorded in the audit log and never shown to the user.',
    )).toBeInTheDocument();
    await userEvt.type(within(dialog).getByLabelText(/Reason/), 'community rules');
    await userEvt.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/users/u1/actions', {
        method: 'POST',
        body: { reason: 'community rules', category: 'ACCOUNT' },
      }),
    );
  });

  it('validates and sends a custom message warning for the MESSAGE category', async () => {
    const userEvt = userEvent.setup();
    stubRoutes();
    renderPage();
    await userEvt.click(await screen.findByText('Mai'));
    const drawer = await screen.findByRole('dialog', { name: 'Mai' });
    await userEvt.click(within(drawer).getByRole('button', { name: 'Warn user' }));

    const dialog = await screen.findByRole('alertdialog', { name: 'Warn user' });
    const messageInput = within(dialog).getByLabelText(/User-facing message/);
    fireEvent.change(messageInput, { target: { value: 'x'.repeat(501) } });
    await userEvt.type(within(dialog).getByLabelText(/Reason/), 'warning review');
    await userEvt.click(within(dialog).getByRole('button', { name: 'Confirm' }));

    expect(await within(dialog).findByText(
      'Keep the user-facing message to 500 characters or fewer.',
    )).toBeInTheDocument();
    expect(apiMock).not.toHaveBeenCalledWith(
      '/api/v1/admin/users/u1/actions',
      expect.anything(),
    );

    fireEvent.change(messageInput, { target: { value: '  Please review the rules  ' } });
    await userEvt.selectOptions(within(dialog).getByLabelText('Warning type'), 'MESSAGE');
    await userEvt.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/users/u1/actions', {
        method: 'POST',
        body: {
          reason: 'warning review',
          category: 'MESSAGE',
          message: 'Please review the rules',
        },
      }),
    );
  });

  it('refreshes the notice list after a warning is sent', async () => {
    const userEvt = userEvent.setup();
    stubRoutes();
    const noticeCalls = () =>
      apiMock.mock.calls.filter(([p]) => /^\/api\/v1\/admin\/users\/u1\/notices\?/.test(String(p))).length;
    renderPage();
    await userEvt.click(await screen.findByText('Mai'));
    const drawer = await screen.findByRole('dialog', { name: 'Mai' });
    await waitFor(() => expect(noticeCalls()).toBe(1));

    await userEvt.click(within(drawer).getByRole('button', { name: 'Warn user' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Warn user' });
    await userEvt.type(within(dialog).getByLabelText(/Reason/), 'community rules');
    await userEvt.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(noticeCalls()).toBe(2));
  });

  it('renders the ADMIN-only push device tools in the drawer without fetching until asked', async () => {
    const userEvt = userEvent.setup();
    stubRoutes();
    renderPage();
    await userEvt.click(await screen.findByText('Mai'));
    const drawer = await screen.findByRole('dialog', { name: 'Mai' });
    expect(await within(drawer).findByRole('heading', {
      name: 'Push notification devices',
    })).toBeInTheDocument();
    expect(within(drawer).getByRole('button', { name: 'View devices' })).toBeDisabled();
    expect(apiMock).not.toHaveBeenCalledWith(
      '/api/v1/admin/users/u1/devices',
      expect.anything(),
    );
  });

  it('shows email in the deleted accounts view', async () => {
    const userEvt = userEvent.setup();
    stubRoutes({
      list: page([]),
      deleted: [
        user({
          id: 'u-deleted-email',
          displayName: 'Deleted Email',
          phone: null,
          email: 'deleted@example.com',
          deletedAt: '2026-11-02T00:00:00Z',
        }),
      ],
    });
    renderPage();
    await screen.findByText('No users found');
    await userEvt.click(screen.getByRole('button', { name: 'Deleted accounts' }));
    expect(await screen.findByText('deleted@example.com')).toBeInTheDocument();
  });

  it('shows the empty state', async () => {
    stubRoutes({ list: page([]) });
    renderPage();
    expect(await screen.findByText('No users found')).toBeInTheDocument();
  });

  it('shows an action error inside the open drawer and refetches the detail', async () => {
    const userEvt = userEvent.setup();
    stubRoutes({ fail: ['/api/v1/admin/users/u1/suspend'] });
    renderPage();

    await userEvt.click(await screen.findByText('Mai'));
    const drawer = await screen.findByRole('dialog', { name: 'Mai' });
    const detailCalls = () =>
      apiMock.mock.calls.filter(([p]) => p === '/api/v1/admin/users/u1').length;
    expect(detailCalls()).toBe(1);

    await userEvt.click(within(drawer).getByRole('button', { name: 'Suspend' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Suspend' });
    await userEvt.type(within(dialog).getByLabelText(/Reason/), 'spam farm');
    await userEvt.click(within(dialog).getByRole('button', { name: 'Confirm' }));

    // The failure renders inside the drawer (the page-top alert sits behind
    // the scrim); the confirm dialog closed but the drawer stayed open.
    expect(await within(drawer).findByRole('alert')).toHaveTextContent('NexaChat could not complete the request. Try again in a moment.');
    expect(screen.queryByRole('alertdialog')).toBeNull();
    // The detail is refetched after the failed action instead of going stale.
    await waitFor(() => expect(detailCalls()).toBeGreaterThan(1));
  });

  it('opens the detail drawer and suspends with a required reason', async () => {
    const userEvt = userEvent.setup();
    stubRoutes();
    renderPage();

    await userEvt.click(await screen.findByText('Mai'));
    const drawer = await screen.findByRole('dialog', { name: 'Mai' });
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/users/u1');
    expect(within(drawer).getByText('Sessions')).toBeInTheDocument();
    expect(within(drawer).getByText('3')).toBeInTheDocument();

    await userEvt.click(within(drawer).getByRole('button', { name: 'Suspend' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Suspend' });

    // empty reason is rejected locally, no POST is made
    await userEvt.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('A reason is required');
    expect(apiMock).not.toHaveBeenCalledWith(
      '/api/v1/admin/users/u1/suspend',
      expect.anything(),
    );

    await userEvt.type(within(dialog).getByLabelText(/Reason/), 'spam farm');
    await userEvt.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/users/u1/suspend', {
        method: 'POST',
        body: { reason: 'spam farm' },
      }),
    );
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
  });

  it('allows an optional reason when revoking sessions', async () => {
    const userEvt = userEvent.setup();
    stubRoutes();
    renderPage();

    await userEvt.click(await screen.findByText('Mai'));
    const drawer = await screen.findByRole('dialog', { name: 'Mai' });
    await userEvt.click(within(drawer).getByRole('button', { name: 'Revoke sessions' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Revoke sessions' });
    const reason = within(dialog).getByLabelText(/Reason/);
    expect(reason).not.toBeRequired();
    await userEvt.type(reason, 'shared device');
    await userEvt.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith(
        '/api/v1/admin/users/u1/revoke-sessions',
        expect.objectContaining({ method: 'POST', body: { reason: 'shared device' } }),
      ),
    );
  });

  it('hides the role picker from non-admin moderators', async () => {
    stubRoutes();
    renderPage({ withSession: false });

    await userEvent.setup().click(await screen.findByText('Mai'));
    const drawer = await screen.findByRole('dialog', { name: 'Mai' });
    expect(within(drawer).getByRole('button', { name: 'Suspend' })).toBeInTheDocument();
    expect(within(drawer).queryByLabelText('Change role')).toBeNull();
  });

  it('opens the row with Space and marks it busy while the detail loads', async () => {
    let resolveDetail: (d: UserDetail) => void = () => {};
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(me);
    if (path.startsWith('/api/v1/admin/e2ee/users/') && path.endsWith('/devices')) {
      return Promise.resolve([]);
    }
      if (path === '/api/v1/admin/users/deleted?limit=50') return Promise.resolve([]);
      if (path.startsWith('/api/v1/admin/users?')) return Promise.resolve(page([user()]));
      if (path === '/api/v1/admin/users/u1') {
        return new Promise<UserDetail>((res) => (resolveDetail = res));
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
    });
    renderPage();
    const row = (await screen.findByText('Mai')).closest('tr') as HTMLElement;

    // Space activates the row like Enter, with immediate busy feedback
    row.focus();
    await userEvent.keyboard(' ');
    expect(row).toHaveAttribute('aria-busy', 'true');

    resolveDetail(detail());
    expect(await screen.findByRole('dialog', { name: 'Mai' })).toBeInTheDocument();
    await waitFor(() => expect(row).not.toHaveAttribute('aria-busy'));
  });

  it('filters by status and reloads from page 0', async () => {
    const userEvt = userEvent.setup();
    stubRoutes();
    renderPage();
    await screen.findByText('Mai');

    await userEvt.selectOptions(screen.getByLabelText('Status'), 'suspended');
    await waitFor(() =>
      expect(apiMock).toHaveBeenLastCalledWith(
        '/api/v1/admin/users?status=suspended&page=0&size=25',
      ),
    );
  });

  it('lists deleted accounts on toggle', async () => {
    const userEvt = userEvent.setup();
    stubRoutes({ deleted: [user({ id: 'u9', displayName: 'Gone', deletedAt: '2026-11-10T00:00:00Z' })] });
    renderPage();
    await screen.findByText('Mai');

    await userEvt.click(screen.getByRole('button', { name: 'Deleted accounts' }));
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/users/deleted?limit=50');
    const row = (await screen.findByText('Gone')).closest('tr') as HTMLElement;
    expect(within(row).getByText('Deleted')).toBeInTheDocument();
  });

  it('drops an in-flight deleted-accounts response when a filter changes', async () => {
    const userEvt = userEvent.setup();
    let resolveDeleted!: (rows: UserSummary[]) => void;
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(me);
      if (path === '/api/v1/admin/users/deleted?limit=50') {
        return new Promise<UserSummary[]>((resolve) => {
          resolveDeleted = resolve;
        });
      }
      if (path.startsWith('/api/v1/admin/users?')) return Promise.resolve(page([user()]));
      return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
    });
    renderPage();
    await screen.findByText('Mai');

    await userEvt.click(screen.getByRole('button', { name: 'Deleted accounts' }));
    expect(screen.getByRole('button', { name: 'Loading…' })).toBeDisabled();
    await userEvt.selectOptions(screen.getByLabelText('Status'), 'suspended');
    await waitFor(() =>
      expect(screen.getByRole('button', { name: 'Deleted accounts' })).toBeEnabled(),
    );

    resolveDeleted([user({ id: 'u9', displayName: 'Gone', deletedAt: '2026-11-10T00:00:00Z' })]);
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/users?status=suspended&page=0&size=25'),
    );
    await waitFor(() => expect(screen.queryByText('Gone')).toBeNull());
    expect(screen.getByText('Mai')).toBeInTheDocument();
  });

  it('closes an open action confirmation when browser Back closes the user drawer', async () => {
    const userEvt = userEvent.setup();
    let goBack: (() => void) | null = null;
    function BackBridge() {
      const navigate = useNavigate();
      goBack = () => navigate(-1);
      return null;
    }
    stubRoutes();
    sessionStorage.setItem('admin.accessToken', 'tok');
    render(
      <I18nProvider>
        <MemoryRouter
          initialEntries={['/users', '/users?user=11111111-1111-4111-8111-111111111111']}
          initialIndex={1}
        >
          <SessionProvider>
            <UsersPage />
            <BackBridge />
          </SessionProvider>
        </MemoryRouter>
      </I18nProvider>,
    );
    const suspend = await screen.findByRole('button', { name: 'Suspend' });
    await userEvt.click(suspend);
    expect(await screen.findByRole('alertdialog')).toBeInTheDocument();

    act(() => goBack?.());
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    expect(screen.queryByRole('dialog')).toBeNull();
  });

  it('shows the failure on the clicked row when the detail request fails', async () => {
    const userEvt = userEvent.setup();
    stubRoutes({ fail: ['/api/v1/admin/users/u1'] });
    renderPage();

    const row = (await screen.findByText('Mai')).closest('tr') as HTMLElement;
    await userEvt.click(row);
    expect(await within(row).findByRole('alert')).toHaveTextContent('NexaChat could not complete the request. Try again in a moment.');
    // the drawer never opens and no banner duplicates the row-level error
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(screen.getAllByRole('alert')).toHaveLength(1);
  });

  it('does not reopen the drawer when a dismissed detail fetch resolves late', async () => {
    const userEvt = userEvent.setup();
    const resolvers = new Map<string, (d: UserDetail) => void>();
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(me);
    if (path.startsWith('/api/v1/admin/e2ee/users/') && path.endsWith('/devices')) {
      return Promise.resolve([]);
    }
      if (path === '/api/v1/admin/users/deleted?limit=50') return Promise.resolve([]);
      if (path.startsWith('/api/v1/admin/users?')) return Promise.resolve(page([user()]));
      const match = /^\/api\/v1\/admin\/users\/([^/]+)$/.exec(path);
      if (match) {
        return new Promise<UserDetail>((res) => resolvers.set(match[1], res));
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
    });
    renderPage();
    const row = (await screen.findByText('Mai')).closest('tr') as HTMLElement;

    await userEvt.click(row);
    resolvers.get('u1')!(detail());
    await screen.findByRole('dialog', { name: 'Mai' });

    // A second fetch for the same row (e.g. the post-action refetch) is in
    // flight when the user dismisses the drawer; its late response must not
    // resurrect the drawer or leave the row marked busy.
    await userEvt.click(row);
    await userEvt.click(screen.getByRole('button', { name: 'Close' }));
    expect(screen.queryByRole('dialog')).toBeNull();

    await act(async () => {
      resolvers.get('u1')!(detail());
    });
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(row).not.toHaveAttribute('aria-busy');
  });

  it('opens the drawer from the keyboard with Enter and Space', async () => {
    const userEvt = userEvent.setup();
    stubRoutes();
    renderPage();

    const row = (await screen.findByText('Mai')).closest('tr') as HTMLElement;
    row.focus();
    await userEvt.keyboard('{Enter}');
    const drawer = await screen.findByRole('dialog', { name: 'Mai' });
    // the drawer carries the fields dropped from narrow-screen tables
    expect(within(drawer).getByText('Joined')).toBeInTheDocument();
    expect(within(drawer).getByText('Last seen')).toBeInTheDocument();
    await userEvt.click(screen.getByRole('button', { name: 'Close' }));

    // Space also activates the row (userEvent needs the [Space] code
    // reference — {Space} maps to a literal 'Space' key name)
    row.focus();
    await userEvt.keyboard('[Space]');
    expect(await screen.findByRole('dialog', { name: 'Mai' })).toBeInTheDocument();
  });

  it('renders deleted user status chip as low tone and omits mutation buttons in the drawer', async () => {
    const userEvt = userEvent.setup();
    const deletedUser = user({
      id: 'u-del',
      displayName: 'Deleted User',
      deletedAt: '2026-11-12T00:00:00Z',
    });
    stubRoutes({
      list: page([deletedUser]),
      userDetail: detail(deletedUser),
    });
    renderPage();

    await userEvt.click(await screen.findByText('Deleted User'));
    const drawer = await screen.findByRole('dialog', { name: 'Deleted User' });
    const deletedChip = within(drawer).getByText('Deleted');
    expect(deletedChip).toHaveClass('chip low');
    expect(deletedChip).not.toHaveClass('success');
    expect(within(drawer).queryByRole('button', { name: 'Suspend' })).toBeNull();
    expect(within(drawer).queryByRole('button', { name: 'Revoke sessions' })).toBeNull();
    expect(within(drawer).queryByLabelText('Change role')).toBeNull();
    expect(within(drawer).queryByRole('button', { name: 'Warn user' })).toBeNull();
    // Soft-deleted accounts remain investigable through the read-only activity history.
    expect(within(drawer).getByRole('heading', { name: 'User history' })).toBeInTheDocument();
    expect(within(drawer).queryByRole('heading', { name: 'Login history' })).toBeNull();
  });

  it('hides moderation buttons when viewing own user account', async () => {
    const userEvt = userEvent.setup();
    const selfUser = user({
      id: me.userId,
      displayName: 'Root',
      role: 'ADMIN',
    });
    stubRoutes({
      list: page([selfUser]),
      userDetail: detail(selfUser),
    });
    renderPage();

    await userEvt.click(await screen.findByText('Root'));
    const drawer = await screen.findByRole('dialog', { name: 'Root' });
    expect(within(drawer).queryByRole('button', { name: 'Suspend' })).toBeNull();
    expect(within(drawer).queryByRole('button', { name: 'Revoke sessions' })).toBeNull();
    expect(within(drawer).queryByLabelText('Change role')).toBeNull();
    expect(within(drawer).queryByRole('button', { name: 'Warn user' })).toBeNull();
  });

  it('resets to page=0 atomically when filter changes from page > 0 without fetching page=1 (WD-20)', async () => {
    const userEvt = userEvent.setup();
    stubRoutes({
      list: { items: [user()], page: 0, size: 25, total: 50, hasMore: true },
    });
    renderPage();

    await screen.findByText('Mai');
    await userEvt.click(screen.getByRole('button', { name: 'Next' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/users?page=1&size=25'),
    );

    await userEvt.type(screen.getByLabelText('Search'), 'mai');
    await waitFor(
      () =>
        expect(apiMock).toHaveBeenLastCalledWith(
          '/api/v1/admin/users?search=mai&page=0&size=25',
        ),
      { timeout: 2000 },
    );

    const calledPaths = apiMock.mock.calls.map((c) => c[0]);
    expect(calledPaths).not.toContain('/api/v1/admin/users?search=mai&page=1&size=25');
  });

  it('shows the user history monitor in the ADMIN drawer without fetching until started', async () => {
    const userEvt = userEvent.setup();
    stubRoutes();
    renderPage();

    await userEvt.click(await screen.findByText('Mai'));
    const drawer = await screen.findByRole('dialog', { name: 'Mai' });
    expect(within(drawer).getByRole('heading', { name: 'User history' })).toBeInTheDocument();
    expect(within(drawer).getByLabelText('Activity review purpose')).toBeInTheDocument();
    expect(within(drawer).getByRole('button', { name: 'Start' })).toBeDisabled();
    expect(apiMock.mock.calls.some(([path]) => String(path).includes('/activity'))).toBe(false);
  });

  it('hides the user history monitor from moderators', async () => {
    const userEvt = userEvent.setup();
    const moderator = { userId: 'me-mod', role: 'MODERATOR', displayName: 'Mod' };
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(moderator);
      if (path.startsWith('/api/v1/admin/users?')) return Promise.resolve(page([user()]));
      if (path === '/api/v1/admin/users/u1') return Promise.resolve(detail());
      return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
    });
    renderPage();

    await userEvt.click(await screen.findByText('Mai'));
    const drawer = await screen.findByRole('dialog', { name: 'Mai' });
    expect(within(drawer).queryByRole('heading', { name: 'User history' })).toBeNull();
    expect(within(drawer).queryByLabelText('Activity review purpose')).toBeNull();
  });
});

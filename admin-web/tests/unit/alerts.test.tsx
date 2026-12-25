import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import AlertsPage from '../../src/pages/AlertsPage';
import { I18nProvider } from '../../src/i18n';
import { SessionProvider } from '../../src/auth';
import {
  ApiException,
  type AlertDetail,
  type AlertSummary,
  type Page,
} from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;

const me = { userId: 'me-admin', role: 'ADMIN', displayName: 'Admin' };

const alert = (over: Partial<AlertSummary> = {}): AlertSummary => ({
  id: 'a1',
  messageId: 'm1',
  conversationId: 'c1',
  senderId: 'u-sender',
  messageSeq: 42,
  category: 'SCAM_PHISHING',
  severity: 'HIGH',
  ruleNames: ['phish-en'],
  snippet: 'send me your password',
  snippetTombstoned: false,
  status: 'OPEN',
  assigneeId: null,
  escalated: false,
  dryRun: false,
  createdAt: '2026-11-17T08:00:00Z',
  ...over,
});

const detail = (over: Partial<AlertSummary> = {}): AlertDetail => ({
  alert: alert(over),
  notes: [
    {
      id: 1,
      alertId: 'a1',
      authorId: 'me-admin',
      body: 'looking into it',
      createdAt: '2026-11-17T08:30:00Z',
    },
  ],
  senderDisplayName: 'Quân',
});

const page = (items: AlertSummary[]): Page<AlertSummary> => ({
  items,
  page: 0,
  size: 25,
  total: items.length,
  hasMore: false,
});

// Route api calls by path so the list, detail drawer and the SessionProvider
// /me lookup can each be stubbed independently of call order.
type AlertList = Page<AlertSummary> & {
  safetySignals?: { reference: string; category: string }[];
  contentSignals?: unknown;
  legacyRevealEnabled?: boolean;
};
const stubRoutes = ({
  list = page([alert()]),
  alertDetail = detail(),
  failDetail = false,
  currentUser = me,
}: {
  list?: AlertList;
  alertDetail?: AlertDetail;
  failDetail?: boolean;
  currentUser?: typeof me;
} = {}) =>
  apiMock.mockImplementation((path: string) => {
    if (path === '/api/v1/admin/me') return Promise.resolve(currentUser);
    if (path.startsWith('/api/v1/admin/alerts?')) return Promise.resolve(list);
    if (path === '/api/v1/admin/alerts/a1') {
      return failDetail
        ? Promise.reject(new ApiException(500, 'X', 'boom'))
        : Promise.resolve(alertDetail);
    }
    return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
  });

const renderPage = () => {
  sessionStorage.setItem('admin.accessToken', 'tok');
  return render(
    <I18nProvider>
      <MemoryRouter>
        <SessionProvider>
          <AlertsPage />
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

afterEach(() => {
  vi.useRealTimers();
  delete (document as unknown as Record<string, unknown>).visibilityState;
});

const revealedReply = () => ({
  messages: [
    {
      id: 'm1',
      seq: 42,
      senderId: 'u-sender',
      content: 'full unredacted body',
      createdAt: '2026-11-17T08:00:00Z',
    },
  ],
});

describe('AlertsPage', () => {
  it('lists open alerts with severity, category and resolved labels', async () => {
    stubRoutes();
    const { container } = renderPage();

    expect(await screen.findByText('send me your password')).toBeInTheDocument();
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/alerts?status=OPEN&page=0&size=25');
    const row = screen.getByText('send me your password').closest('tr') as HTMLElement;
    expect(within(row).getByText('HIGH')).toBeInTheDocument();
    expect(within(row).getByText('Scams & phishing')).toBeInTheDocument();
    expect(within(row).getByText('Open')).toBeInTheDocument();
    // i18n keys are resolved, not leaked raw
    expect(screen.getByRole('columnheader', { name: 'Snippet' })).toBeInTheDocument();
    expect(container.textContent).not.toMatch(/\b(alerts|common)\.[a-z]/);
  });

  it('shows the tombstone placeholder instead of a removed snippet', async () => {
    stubRoutes({ list: page([alert({ snippet: null, snippetTombstoned: true })]) });
    renderPage();
    expect(await screen.findByText('Snippet removed')).toBeInTheDocument();
    expect(screen.queryByText('send me your password')).toBeNull();
  });

  it('shows the empty state', async () => {
    stubRoutes({ list: page([]) });
    renderPage();
    expect(await screen.findByText('No open alerts')).toBeInTheDocument();
  });

  it('opens the row with Space and marks it busy while the detail loads', async () => {
    let resolveDetail: (d: AlertDetail) => void = () => {};
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(me);
      if (path.startsWith('/api/v1/admin/alerts?')) return Promise.resolve(page([alert()]));
      if (path === '/api/v1/admin/alerts/a1') {
        return new Promise<AlertDetail>((res) => (resolveDetail = res));
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
    });
    renderPage();
    const row = (await screen.findByText('send me your password')).closest('tr') as HTMLElement;

    // Space activates the row like Enter, with immediate busy feedback
    row.focus();
    await userEvent.keyboard(' ');
    expect(row).toHaveAttribute('aria-busy', 'true');

    resolveDetail(detail());
    expect(await screen.findByRole('dialog', { name: 'Scams & phishing · HIGH' })).toBeInTheDocument();
    await waitFor(() => expect(row).not.toHaveAttribute('aria-busy'));
  });

  it('does not reopen the drawer when a dismissed detail fetch resolves late', async () => {
    const user = userEvent.setup();
    const resolvers: Array<(d: AlertDetail) => void> = [];
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(me);
      if (path.startsWith('/api/v1/admin/alerts?')) return Promise.resolve(page([alert()]));
      if (path === '/api/v1/admin/alerts/a1') {
        return new Promise<AlertDetail>((res) => resolvers.push(res));
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
    });
    renderPage();
    const row = (await screen.findByText('send me your password')).closest('tr') as HTMLElement;

    await user.click(row);
    resolvers[0](detail());
    await screen.findByRole('dialog', { name: 'Scams & phishing · HIGH' });

    // A second fetch for the same alert (e.g. the post-action refetch) is in
    // flight when the user dismisses the drawer; its late response must not
    // resurrect the drawer or leave the row marked busy.
    await user.click(row);
    await user.click(screen.getByRole('button', { name: 'Close' }));
    expect(screen.queryByRole('dialog')).toBeNull();

    await act(async () => {
      resolvers[resolvers.length - 1](detail());
    });
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(row).not.toHaveAttribute('aria-busy');
  });

  it('filters by severity and reloads from page 0', async () => {
    const user = userEvent.setup();
    stubRoutes();
    renderPage();
    await screen.findByText('send me your password');

    await user.selectOptions(screen.getByLabelText('Severity'), 'HIGH');
    await waitFor(() =>
      expect(apiMock).toHaveBeenLastCalledWith(
        '/api/v1/admin/alerts?status=OPEN&severity=HIGH&page=0&size=25',
      ),
    );
  });

  it('keeps the freshest filter results when an older response resolves late', async () => {
    const user = userEvent.setup();
    const unfiltered = page([alert({ snippet: 'unfiltered row' })]);
    const filtered = page([alert({ snippet: 'high severity row' })]);
    const stale: { resolve?: (value: Page<AlertSummary>) => void } = {};
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(me);
      if (path.startsWith('/api/v1/admin/alerts?')) {
        return path.includes('severity=HIGH')
          ? Promise.resolve(filtered)
          : new Promise<Page<AlertSummary>>((resolve) => {
              stale.resolve = resolve;
            });
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
    });
    renderPage();

    // The unfiltered request is still in flight when the moderator narrows
    // the filter; the filtered response must win even though it lands first.
    await user.selectOptions(screen.getByLabelText('Severity'), 'HIGH');
    expect(await screen.findByText('high severity row')).toBeInTheDocument();

    // Let the stale response land and any wrong re-render settle first.
    stale.resolve?.(unfiltered);
    await act(async () => {
      await new Promise((r) => setTimeout(r, 0));
    });
    expect(screen.queryByText('unfiltered row')).toBeNull();
    expect(screen.getByText('high severity row')).toBeInTheDocument();
  });

  it('opens the drawer and assigns the alert to the signed-in admin', async () => {
    const user = userEvent.setup();
    stubRoutes();
    renderPage();

    await user.click(await screen.findByText('send me your password'));
    const drawer = await screen.findByRole('dialog', { name: 'Scams & phishing · HIGH' });
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/alerts/a1');
    // detail renders sender, rule chip and existing note
    expect(within(drawer).getByText('Quân')).toBeInTheDocument();
    expect(within(drawer).getByText('phish-en')).toBeInTheDocument();
    expect(within(drawer).getByText('looking into it')).toBeInTheDocument();
    // the drawer carries the raised time (dropped from narrow-screen tables)
    expect(within(drawer).getByText(/^Raised/)).toBeInTheDocument();

    apiMock.mockResolvedValueOnce(undefined);
    await user.click(within(drawer).getByRole('button', { name: 'Assign to me' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/alerts/a1/assignment', {
        method: 'PATCH',
        body: { assigneeId: 'me-admin', expectedRevision: 0 },
      }),
    );
  });

  it('shows a failed status change inside the open drawer and refetches detail and list', async () => {
    const user = userEvent.setup();
    // Only the PATCH fails; the detail GET and the list keep working.
    apiMock.mockImplementation((path: string, opts?: { method?: string }) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(me);
      if (path === '/api/v1/admin/alerts/a1' && opts?.method === 'PATCH') {
        return Promise.reject(new ApiException(500, 'X', 'boom'));
      }
      if (path.startsWith('/api/v1/admin/alerts?')) return Promise.resolve(page([alert()]));
      if (path === '/api/v1/admin/alerts/a1') return Promise.resolve(detail());
      return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
    });
    renderPage();

    await user.click(await screen.findByText('send me your password'));
    const drawer = await screen.findByRole('dialog', { name: 'Scams & phishing · HIGH' });
    const detailCalls = () =>
      apiMock.mock.calls.filter(([p]) => p === '/api/v1/admin/alerts/a1').length;
    const listCalls = () =>
      apiMock.mock.calls.filter(([p]) => String(p).startsWith('/api/v1/admin/alerts?')).length;
    expect(detailCalls()).toBe(1);
    expect(listCalls()).toBe(1);

    await user.click(within(drawer).getByRole('button', { name: 'Resolve' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Resolved' });
    await user.type(within(dialog).getByLabelText(/Reason/), 'handled offline');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));

    // The failure renders inside the drawer (the page-top alert sits behind
    // the scrim); the confirm dialog closed but the drawer stayed open.
    expect(await within(drawer).findByRole('alert')).toHaveTextContent('NexaChat could not complete the request. Try again in a moment.');
    expect(screen.queryByRole('alertdialog')).toBeNull();
    // Both the detail and the list are refetched after the failed action.
    await waitFor(() => expect(detailCalls()).toBe(3));
    await waitFor(() => expect(listCalls()).toBe(2));
  });

  it('requires a reason for a status change and sends it with the resolution', async () => {
    const user = userEvent.setup();
    stubRoutes();
    renderPage();

    await user.click(await screen.findByText('send me your password'));
    const drawer = await screen.findByRole('dialog', { name: 'Scams & phishing · HIGH' });
    await user.click(within(drawer).getByRole('button', { name: 'Resolve' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Resolved' });
    const reason = within(dialog).getByLabelText(/Reason/);
    expect(reason).toBeRequired();

    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    expect(within(dialog).getByText('A reason is required')).toBeInTheDocument();
    expect(apiMock).not.toHaveBeenCalledWith(
      '/api/v1/admin/alerts/a1',
      expect.objectContaining({ method: 'PATCH' }),
    );

    await user.type(reason, 'confirmed scam');
    apiMock.mockResolvedValueOnce(undefined);
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/alerts/a1', {
        method: 'PATCH',
        body: { status: 'RESOLVED', reason: 'confirmed scam' },
      }),
    );
  });

  it('reveals message context with a required reason', async () => {
    const user = userEvent.setup();
    stubRoutes();
    renderPage();

    await user.click(await screen.findByText('send me your password'));
    const drawer = await screen.findByRole('dialog', { name: 'Scams & phishing · HIGH' });
    await user.click(within(drawer).getByRole('button', { name: 'Reveal context' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Reveal context' });
    await user.type(within(dialog).getByLabelText(/Reason/), 'active investigation');

    apiMock.mockResolvedValueOnce({
      messages: [
        {
          id: 'm1',
          seq: 42,
          senderId: 'u-sender',
          content: 'full unredacted body',
          createdAt: '2026-11-17T08:00:00Z',
        },
      ],
    });
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/alerts/a1/reveal', {
        method: 'POST',
        body: { reason: 'active investigation' },
      }),
    );
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    expect(await within(drawer).findByText('full unredacted body')).toBeInTheDocument();
  });

  it('announces and focuses revealed context, then auto-hides it after 30 seconds', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const user = userEvent.setup({ advanceTimers: (ms) => vi.advanceTimersByTime(ms) });
    stubRoutes();
    renderPage();

    await user.click(await screen.findByText('send me your password'));
    const drawer = await screen.findByRole('dialog', { name: 'Scams & phishing · HIGH' });
    await user.click(within(drawer).getByRole('button', { name: 'Reveal context' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Reveal context' });
    await user.type(within(dialog).getByLabelText(/Reason/), 'active investigation');
    apiMock.mockResolvedValueOnce(revealedReply());
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));

    const region = await within(drawer).findByRole('status', { name: 'Revealed context' });
    expect(region).toHaveAttribute('aria-live', 'polite');
    expect(region).toHaveTextContent('full unredacted body');
    expect(region).toHaveTextContent('Hides automatically after 30 seconds.');
    await waitFor(() => expect(region).toHaveFocus());

    act(() => {
      vi.advanceTimersByTime(20_000);
    });
    expect(within(drawer).getByText('full unredacted body')).toBeInTheDocument();
    act(() => {
      vi.advanceTimersByTime(10_000);
    });
    expect(within(drawer).queryByText('full unredacted body')).toBeNull();
    expect(within(drawer).queryByRole('status', { name: 'Revealed context' })).toBeNull();
    // Focus must not be lost to document.body when the focused reveal section
    // disappears on auto-hide.
    expect(drawer).toHaveFocus();
  });

  it('clears revealed context when the tab becomes hidden or the page unloads', async () => {
    const user = userEvent.setup();
    stubRoutes();
    renderPage();

    await user.click(await screen.findByText('send me your password'));
    const drawer = await screen.findByRole('dialog', { name: 'Scams & phishing · HIGH' });
    const reveal = async () => {
      await user.click(within(drawer).getByRole('button', { name: 'Reveal context' }));
      const dialog = screen.getByRole('alertdialog', { name: 'Reveal context' });
      await user.type(within(dialog).getByLabelText(/Reason/), 'active investigation');
      apiMock.mockResolvedValueOnce(revealedReply());
      await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
      await within(drawer).findByText('full unredacted body');
    };

    await reveal();
    Object.defineProperty(document, 'visibilityState', {
      configurable: true,
      get: () => 'hidden',
    });
    act(() => {
      fireEvent(document, new Event('visibilitychange'));
    });
    expect(within(drawer).queryByText('full unredacted body')).toBeNull();

    delete (document as unknown as Record<string, unknown>).visibilityState;
    await reveal();
    act(() => {
      window.dispatchEvent(new Event('pagehide'));
    });
    expect(within(drawer).queryByText('full unredacted body')).toBeNull();
  });

  it('clears revealed context when the drawer closes or another alert is opened', async () => {
    const user = userEvent.setup();
    const alertA = alert({ id: 'a1', snippet: 'first alert' });
    const alertB = alert({ id: 'a2', snippet: 'second alert' });
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(me);
      if (path.startsWith('/api/v1/admin/alerts?')) return Promise.resolve(page([alertA, alertB]));
      if (path === '/api/v1/admin/alerts/a1') return Promise.resolve(detail(alertA));
      if (path === '/api/v1/admin/alerts/a2') return Promise.resolve(detail(alertB));
      return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
    });
    renderPage();

    await user.click(await screen.findByText('first alert'));
    let drawer = await screen.findByRole('dialog', { name: 'Scams & phishing · HIGH' });
    const reveal = async () => {
      await user.click(within(drawer).getByRole('button', { name: 'Reveal context' }));
      const dialog = screen.getByRole('alertdialog', { name: 'Reveal context' });
      await user.type(within(dialog).getByLabelText(/Reason/), 'active investigation');
      apiMock.mockResolvedValueOnce(revealedReply());
      await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
      await within(drawer).findByText('full unredacted body');
    };

    await reveal();
    // Opening a different alert's detail must drop the previous plaintext.
    await user.click(screen.getByText('second alert'));
    await waitFor(() => expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/alerts/a2'));
    expect(within(drawer).queryByText('full unredacted body')).toBeNull();

    await reveal();
    await user.click(within(drawer).getByRole('button', { name: 'Close' }));
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(screen.queryByText('full unredacted body')).toBeNull();

    // Reopening the same alert after close must not resurrect the reveal.
    await user.click(screen.getByText('first alert'));
    drawer = await screen.findByRole('dialog', { name: 'Scams & phishing · HIGH' });
    expect(within(drawer).queryByText('full unredacted body')).toBeNull();
  });

  it('adds a note from the drawer', async () => {
    const user = userEvent.setup();
    stubRoutes();
    renderPage();

    await user.click(await screen.findByText('send me your password'));
    const drawer = await screen.findByRole('dialog', { name: 'Scams & phishing · HIGH' });
    const add = within(drawer).getByRole('button', { name: 'Add' });
    expect(add).toBeDisabled();

    await user.type(within(drawer).getByLabelText('Add a note'), 'contacted sender');
    expect(add).toBeEnabled();

    apiMock.mockResolvedValueOnce(undefined);
    await user.click(add);
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/alerts/a1/notes', {
        method: 'POST',
        body: { body: 'contacted sender' },
      }),
    );
  });

  it('clamps the pager back when a bulk-dismiss empties the current page', async () => {
    const user = userEvent.setup();
    let dismissed = false;
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(me);
      if (path === '/api/v1/admin/alerts/bulk-dismiss') {
        dismissed = true;
        return Promise.resolve(undefined);
      }
      if (path.startsWith('/api/v1/admin/alerts?')) {
        if (path.includes('page=1')) {
          // after the dismiss, the last page is gone: 25 items remain on page 0
          if (dismissed) {
            return Promise.resolve({ items: [], page: 1, size: 25, total: 25, hasMore: false });
          }
          return Promise.resolve({
            items: [alert({ id: 'a2' })],
            page: 1,
            size: 25,
            total: 26,
            hasMore: false,
          });
        }
        return Promise.resolve({
          items: [alert()],
          page: 0,
          size: 25,
          total: dismissed ? 25 : 26,
          hasMore: false,
        });
      }
      if (path === '/api/v1/admin/alerts/a1') return Promise.resolve(detail());
      return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
    });
    renderPage();
    await screen.findByText('send me your password');

    await user.click(screen.getByRole('button', { name: 'Next' }));
    await screen.findByRole('checkbox', { name: 'Select a2' });
    await user.click(screen.getByRole('checkbox', { name: 'Select a2' }));
    await user.click(screen.getByRole('button', { name: /Dismiss selected · 1 selected/ }));
    const dialog = screen.getByRole('alertdialog', { name: 'Dismiss selected' });
    await user.type(within(dialog).getByLabelText(/Reason/), 'duplicates');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));

    // the emptied page=1 response clamps the pager to page 0 and refetches
    await waitFor(() => {
      const page0Calls = apiMock.mock.calls.filter(
        ([p]) => p === '/api/v1/admin/alerts?status=OPEN&page=0&size=25',
      );
      expect(page0Calls.length).toBe(2);
    });
    expect(await screen.findByText('send me your password')).toBeInTheDocument();
    // total is now 25 -> a single page -> no pager at all
    expect(screen.queryByRole('navigation', { name: 'Pagination' })).toBeNull();
  });

  it('clears the bulk selection as soon as a filter changes', async () => {
    const user = userEvent.setup();
    stubRoutes();
    renderPage();
    await screen.findByText('send me your password');

    await user.click(screen.getByRole('checkbox', { name: /Select a1/ }));
    expect(screen.getByRole('button', { name: /Dismiss selected/ })).toBeInTheDocument();

    await user.selectOptions(screen.getByLabelText('Severity'), 'HIGH');
    expect(screen.queryByRole('button', { name: /Dismiss selected/ })).toBeNull();
    expect(screen.getByRole('checkbox', { name: /Select a1/ })).not.toBeChecked();
  });

  it('bulk-dismisses selected alerts with a required reason', async () => {
    const user = userEvent.setup();
    stubRoutes();
    renderPage();
    await screen.findByText('send me your password');

    await user.click(screen.getByRole('checkbox', { name: 'Select a1' }));
    await user.click(screen.getByRole('button', { name: /Dismiss selected · 1 selected/ }));
    const dialog = screen.getByRole('alertdialog', { name: 'Dismiss selected' });

    // empty reason is rejected locally
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('A reason is required');

    await user.type(within(dialog).getByLabelText(/Reason/), 'duplicates');
    apiMock.mockResolvedValueOnce(undefined);
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/alerts/bulk-dismiss', {
        method: 'POST',
        body: { ids: ['a1'], reason: 'duplicates' },
      }),
    );
  });

  it('opens the drawer from the keyboard with Enter and Space', async () => {
    const user = userEvent.setup();
    stubRoutes();
    renderPage();

    const row = (await screen.findByText('send me your password')).closest(
      'tr',
    ) as HTMLElement;
    row.focus();
    await user.keyboard('{Enter}');
    expect(
      await screen.findByRole('dialog', { name: 'Scams & phishing · HIGH' }),
    ).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Close' }));

    // Space also activates the row without scrolling the page
    // (userEvent needs the [Space] code reference — {Space} maps to a
    // literal 'Space' key name that no browser produces).
    row.focus();
    await user.keyboard('[Space]');
    expect(
      await screen.findByRole('dialog', { name: 'Scams & phishing · HIGH' }),
    ).toBeInTheDocument();
  });

  it('keeps Space for the row checkbox instead of opening the drawer', async () => {
    const user = userEvent.setup();
    stubRoutes();
    renderPage();
    await screen.findByText('send me your password');

    const check = screen.getByRole('checkbox', { name: 'Select a1' });
    check.focus();
    await user.keyboard('[Space]');
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(apiMock).not.toHaveBeenCalledWith('/api/v1/admin/alerts/a1');
  });

  it('shows the failure on the clicked row when the detail request fails', async () => {
    const user = userEvent.setup();
    stubRoutes({ failDetail: true });
    renderPage();

    const row = (await screen.findByText('send me your password')).closest(
      'tr',
    ) as HTMLElement;
    await user.click(row);
    expect(await within(row).findByRole('alert')).toHaveTextContent(
      'NexaChat could not complete the request. Try again in a moment.',
    );
    // the drawer never opens and no banner duplicates the row-level error
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(screen.getAllByRole('alert')).toHaveLength(1);
  });

  it('guards the add-note button while the request is in flight', async () => {
    const user = userEvent.setup();
    stubRoutes();
    renderPage();

    await user.click(await screen.findByText('send me your password'));
    const drawer = await screen.findByRole('dialog', { name: 'Scams & phishing · HIGH' });
    await user.type(within(drawer).getByLabelText('Add a note'), 'contacted sender');

    let resolveNote!: () => void;
    apiMock.mockImplementationOnce(
      () => new Promise<void>((res) => { resolveNote = res; }),
    );
    const add = within(drawer).getByRole('button', { name: 'Add' });
    await user.dblClick(add);
    expect(add).toBeDisabled();

    resolveNote();
    await waitFor(() => {
      const notes = apiMock.mock.calls.filter(
        ([p, o]) => p === '/api/v1/admin/alerts/a1/notes' && o?.method === 'POST',
      );
      expect(notes).toHaveLength(1);
    });
  });

  it('guards the assign button while the request is in flight', async () => {
    const user = userEvent.setup();
    stubRoutes();
    renderPage();

    await user.click(await screen.findByText('send me your password'));
    const drawer = await screen.findByRole('dialog', { name: 'Scams & phishing · HIGH' });
    const assign = within(drawer).getByRole('button', { name: 'Assign to me' });

    let resolveAssign!: () => void;
    apiMock.mockImplementationOnce(
      () => new Promise<void>((res) => { resolveAssign = res; }),
    );
    await user.dblClick(assign);
    expect(assign).toBeDisabled();

    resolveAssign();
    await waitFor(() => {
      const assigns = apiMock.mock.calls.filter(
        ([p, o]) => p === '/api/v1/admin/alerts/a1/assignment' && o?.method === 'PATCH',
      );
      expect(assigns).toHaveLength(1);
    });
  });

  it('clears the action error banner when the filters change', async () => {
    const user = userEvent.setup();
    stubRoutes();
    renderPage();
    await screen.findByText('send me your password');

    await user.click(screen.getByText('send me your password'));
    const drawer = await screen.findByRole('dialog', { name: 'Scams & phishing · HIGH' });
    apiMock.mockRejectedValueOnce(new ApiException(500, 'X', 'boom'));
    await user.click(within(drawer).getByRole('button', { name: 'Resolve' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Resolved' });
    await user.type(within(dialog).getByLabelText(/Reason/), 'handled offline');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('NexaChat could not complete the request. Try again in a moment.');

    // Close the drawer and change the query; a banner for a failed action on
    // the previous view must not linger over the new one.
    await user.click(within(drawer).getByRole('button', { name: 'Close' }));
    await user.selectOptions(screen.getByLabelText('Severity'), 'HIGH');
    await act(async () => {
      await new Promise((r) => setTimeout(r, 0));
    });
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('clears unsent noteText when switching alerts and applies maxLength=1000', async () => {
    const user = userEvent.setup();
    const alertA = alert({ id: 'a1', snippet: 'first alert' });
    const alertB = alert({ id: 'a2', snippet: 'second alert' });
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(me);
      if (path.startsWith('/api/v1/admin/alerts?')) return Promise.resolve(page([alertA, alertB]));
      if (path === '/api/v1/admin/alerts/a1') return Promise.resolve(detail(alertA));
      if (path === '/api/v1/admin/alerts/a2') return Promise.resolve(detail(alertB));
      return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
    });
    renderPage();

    await user.click(await screen.findByText('first alert'));
    let drawer = await screen.findByRole('dialog', { name: 'Scams & phishing · HIGH' });
    const noteBox = within(drawer).getByLabelText('Add a note');
    expect(noteBox).toHaveAttribute('maxLength', '1000');
    await user.type(noteBox, 'unsent note for a1');
    expect(noteBox).toHaveValue('unsent note for a1');

    await user.click(within(drawer).getByRole('button', { name: 'Close' }));
    await user.click(screen.getByText('second alert'));
    drawer = await screen.findByRole('dialog', { name: 'Scams & phishing · HIGH' });
    expect(within(drawer).getByLabelText('Add a note')).toHaveValue('');
  });

  it('does not reopen the drawer if closed while assignMe is in flight', async () => {
    const user = userEvent.setup();
    let resolveAssign!: () => void;
    apiMock.mockImplementation((path: string, opts?: { method?: string }) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(me);
      if (path.startsWith('/api/v1/admin/alerts?')) return Promise.resolve(page([alert()]));
      if (path === '/api/v1/admin/alerts/a1/assignment' && opts?.method === 'PATCH') {
        return new Promise<void>((res) => { resolveAssign = res; });
      }
      if (path === '/api/v1/admin/alerts/a1') return Promise.resolve(detail());
      return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
    });
    renderPage();

    await user.click(await screen.findByText('send me your password'));
    const drawer = await screen.findByRole('dialog', { name: 'Scams & phishing · HIGH' });
    await user.click(within(drawer).getByRole('button', { name: 'Assign to me' }));

    await user.click(within(drawer).getByRole('button', { name: 'Close' }));
    expect(screen.queryByRole('dialog')).toBeNull();

    await act(async () => {
      resolveAssign();
      await Promise.resolve();
    });
    expect(screen.queryByRole('dialog')).toBeNull();
  });

  it('disables row checkboxes for RESOLVED/DISMISSED alerts and selects all actionable rows via header checkbox', async () => {
    const user = userEvent.setup();
    const openAlert = alert({ id: 'a1', status: 'OPEN', snippet: 'open one' });
    const resolvedAlert = alert({ id: 'a2', status: 'RESOLVED', snippet: 'done one' });
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(me);
      if (path.startsWith('/api/v1/admin/alerts?')) return Promise.resolve(page([openAlert, resolvedAlert]));
      return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
    });
    renderPage();

    const openCheck = await screen.findByRole('checkbox', { name: 'Select a1' });
    const resolvedCheck = screen.getByRole('checkbox', { name: 'Select a2' });
    expect(openCheck).not.toBeDisabled();
    expect(resolvedCheck).toBeDisabled();

    await user.click(screen.getByRole('checkbox', { name: 'Select all' }));
    expect(openCheck).toBeChecked();
    expect(resolvedCheck).not.toBeChecked();
  });

  it('renders public content safety signals with author, source, snippet and time', async () => {
    const list: AlertList = {
      ...page([alert()]),
      contentSignals: [
        {
          reference: 'content-ref-1',
          category: 'SCAM_PHISHING',
          createdAt: '2026-12-18T09:30:00Z',
          sourceType: 'POST',
          sourceId: 'post-9',
          userId: 'user-9',
          userName: 'Mai',
          snippet: 'buy crypto now',
        },
        {
          reference: 'content-ref-2',
          category: 'THREAT_VIOLENCE',
          createdAt: '2026-12-18T09:31:00Z',
          sourceType: 'COMMENT',
          sourceId: 'comment-7',
          userId: 'user-7',
          userName: ' ',
          snippet: '',
        },
      ],
    };
    stubRoutes({ list });
    renderPage();

    const section = (
      await screen.findByRole('heading', { name: 'Content safety signals' })
    ).closest('section') as HTMLElement;
    const first = within(section).getByText('buy crypto now').closest('li') as HTMLElement;
    expect(within(first).getByText('Scams & phishing')).toBeInTheDocument();
    expect(within(first).getByText('Post')).toBeInTheDocument();
    expect(within(first).getByText(/Mai/)).toBeInTheDocument();
    expect(within(first).getByText('content-ref-1')).toBeInTheDocument();
    expect(first.querySelector('time[datetime="2026-12-18T09:30:00Z"]')).not.toBeNull();

    // Empty author name falls back to the user id; empty snippet falls back
    // to the reference.
    const second = within(section).getByText(/user-7/).closest('li') as HTMLElement;
    expect(within(second).getByText('Comment')).toBeInTheDocument();
    expect(within(second).getByText('Threats & violence')).toBeInTheDocument();
    expect(within(second).getAllByText(/content-ref-2/).length).toBe(1);
    // Content signals link to the author and offer the matching hide action.
    expect(within(first).getByRole('link', { name: 'Open author' })).toHaveAttribute(
      'href',
      '/users?userId=user-9',
    );
    expect(within(first).getByRole('button', { name: 'Hide post' })).toBeInTheDocument();
    expect(within(second).getByRole('link', { name: 'Open author' })).toHaveAttribute(
      'href',
      '/users?userId=user-7',
    );
    expect(within(second).getByRole('button', { name: 'Hide comment' })).toBeInTheDocument();
    // Message safety signals stay reference-only.
    expect(screen.queryByRole('heading', { name: 'High-risk signals' })).toBeNull();
  });

  it('accepts a nullable content-signal snippet instead of marking the page malformed', async () => {
    const list: AlertList = {
      ...page([alert()]),
      contentSignals: [
        {
          reference: 'content-ref-null',
          category: 'SCAM_PHISHING',
          createdAt: '2026-12-18T09:35:00Z',
          sourceType: 'POST',
          sourceId: 'post-null',
          userId: 'user-null',
          userName: 'Null Snippet',
          snippet: null,
        },
      ],
    };
    stubRoutes({ list });
    renderPage();

    const section = (
      await screen.findByRole('heading', { name: 'Content safety signals' })
    ).closest('section') as HTMLElement;
    expect(within(section).getByText(/content-ref-null/)).toBeInTheDocument();
    expect(screen.queryByText('NexaChat could not read the response from the server.')).toBeNull();
  });

  it('hides a post from a content signal with a required reason and reloads', async () => {
    const user = userEvent.setup();
    const signal = {
      reference: 'content-ref-1',
      category: 'SCAM_PHISHING',
      createdAt: '2026-12-18T09:30:00Z',
      sourceType: 'POST' as const,
      sourceId: 'post-9',
      userId: 'user-9',
      userName: 'Mai',
      snippet: 'buy crypto now',
    };
    let hidden = false;
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(me);
      if (path === '/api/v1/admin/feed/posts/post-9/hide') {
        hidden = true;
        return Promise.resolve(undefined);
      }
      if (path.startsWith('/api/v1/admin/alerts?')) {
        return Promise.resolve({
          ...page([alert()]),
          contentSignals: hidden ? [] : [signal],
        });
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
    });
    renderPage();

    const section = (
      await screen.findByRole('heading', { name: 'Content safety signals' })
    ).closest('section') as HTMLElement;
    await user.click(within(section).getByRole('button', { name: 'Hide post' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Hide post' });

    // Hiding content requires an audit reason.
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    expect(await within(dialog).findByRole('alert')).toHaveTextContent('A reason is required');

    await user.type(within(dialog).getByLabelText(/Reason/), 'spam post');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/feed/posts/post-9/hide', {
        method: 'POST',
        body: { reason: 'spam post' },
      }),
    );
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    expect(await screen.findByText('Content hidden')).toBeInTheDocument();
    await waitFor(() =>
      expect(screen.queryByRole('heading', { name: 'Content safety signals' })).toBeNull(),
    );
    const listCalls = apiMock.mock.calls.filter(([path]) =>
      String(path).startsWith('/api/v1/admin/alerts?'),
    );
    expect(listCalls).toHaveLength(2);
  });

  it('shows a not-found banner and reloads when hiding a stale comment signal fails', async () => {
    const user = userEvent.setup();
    const signal = {
      reference: 'content-ref-2',
      category: 'THREAT_VIOLENCE',
      createdAt: '2026-12-18T09:31:00Z',
      sourceType: 'COMMENT' as const,
      sourceId: 'comment-7',
      userId: 'user-7',
      userName: 'Minh',
      snippet: 'stale comment',
    };
    let listCalls = 0;
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(me);
      if (path === '/api/v1/admin/feed/comments/comment-7/hide') {
        return Promise.reject(new ApiException(404, 'NOT_FOUND', 'gone'));
      }
      if (path.startsWith('/api/v1/admin/alerts?')) {
        listCalls += 1;
        return Promise.resolve({
          ...page([alert()]),
          contentSignals: listCalls > 1 ? [] : [signal],
        });
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
    });
    renderPage();

    const section = (
      await screen.findByRole('heading', { name: 'Content safety signals' })
    ).closest('section') as HTMLElement;
    await user.click(within(section).getByRole('button', { name: 'Hide comment' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Hide comment' });
    await user.type(within(dialog).getByLabelText(/Reason/), 'stale row');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));

    expect(await screen.findByRole('alert')).toHaveTextContent(
      'The item is no longer available. Refresh and try again.',
    );
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    await waitFor(() =>
      expect(screen.queryByRole('heading', { name: 'Content safety signals' })).toBeNull(),
    );
    expect(
      apiMock.mock.calls.filter(([path]) => path === '/api/v1/admin/feed/comments/comment-7/hide'),
    ).toHaveLength(1);
    expect(listCalls).toBe(2);
  });

  it('keeps content signals absent for older servers without breaking the list', async () => {
    stubRoutes();
    renderPage();
    await screen.findByText('send me your password');
    expect(screen.queryByRole('heading', { name: 'Content safety signals' })).toBeNull();
  });

  it('shows both message and public content safety sections when both are present', async () => {
    const list: AlertList = {
      ...page([]),
      safetySignals: [{ reference: 'msg-ref-1', category: 'SCAM_PHISHING' }],
      contentSignals: [
        {
          reference: 'content-ref-1',
          category: 'SCAM_PHISHING',
          createdAt: '2026-12-18T09:30:00Z',
          sourceType: 'POST',
          sourceId: 'post-9',
          userId: 'user-9',
          userName: 'Mai',
          snippet: 'public post text',
        },
      ],
    };
    stubRoutes({ list });
    renderPage();

    const messageSection = (
      await screen.findByRole('heading', { name: 'High-risk signals' })
    ).closest('section') as HTMLElement;
    expect(within(messageSection).getByText('msg-ref-1')).toBeInTheDocument();
    // Message signals keep the exact reference + category shape.
    expect(within(messageSection).queryByText(/Mai/)).toBeNull();
    expect(within(messageSection).queryByText('public post text')).toBeNull();

    const contentSection = screen
      .getByRole('heading', { name: 'Content safety signals' })
      .closest('section') as HTMLElement;
    expect(within(contentSection).getByText('public post text')).toBeInTheDocument();
    expect(within(contentSection).getByText(/Mai/)).toBeInTheDocument();
  });
});

it('gates legacy reveal on the server capability flag, not signal presence', async () => {
  const user = userEvent.setup();
  const list = {
    ...page([alert()]),
    safetySignals: [],
    contentSignals: [],
    legacyRevealEnabled: true,
  };
  stubRoutes({ list });
  renderPage();
  await user.click(await screen.findByText('send me your password'));
  const drawer = await screen.findByRole('dialog', { name: 'Scams & phishing · HIGH' });
  expect(within(drawer).getByRole('button', { name: 'Reveal context' })).toBeInTheDocument();
});

it('hides legacy reveal from moderators because plaintext disclosure is ADMIN-only', async () => {
  const user = userEvent.setup();
  stubRoutes({
    list: {
      ...page([alert()]),
      safetySignals: [],
      contentSignals: [],
      legacyRevealEnabled: true,
    },
    currentUser: { userId: 'me-mod', role: 'MODERATOR', displayName: 'Mod' },
  });
  renderPage();
  await user.click(await screen.findByText('send me your password'));
  const drawer = await screen.findByRole('dialog', { name: 'Scams & phishing · HIGH' });
  expect(within(drawer).queryByRole('button', { name: 'Reveal context' })).toBeNull();
});

it('hides legacy reveal when the server reports reference-only mode', async () => {
  const user = userEvent.setup();
  const list = {
    ...page([alert()]),
    safetySignals: [{ reference: 'msg-ref-1', category: 'SCAM_PHISHING' }],
    contentSignals: [],
    legacyRevealEnabled: false,
  };
  stubRoutes({ list });
  renderPage();
  await user.click(await screen.findByText('send me your password'));
  const drawer = await screen.findByRole('dialog', { name: 'Scams & phishing · HIGH' });
  expect(within(drawer).queryByRole('button', { name: 'Reveal context' })).toBeNull();
});

it('keeps private signals separate from the details and reveal workflow', async () => {
  const reference = 'bac91a6c-64f7-43ee-87bc-054ddd2e3605';
  const list = { ...page([]), safetySignals: [{ reference, category: 'SCAM_PHISHING' }] };
  stubRoutes({ list });
  renderPage();
  const code = await screen.findByText(reference);
  const item = code.closest('li')!;
  expect(within(item).queryByRole('button')).toBeNull();
  expect(within(item).queryByRole('link')).toBeNull();
  expect(item.textContent).not.toContain(alert().senderId);
});

it('shows the ADMIN-only safety signals browser without fetching until opened', async () => {
  const user = userEvent.setup();
  let panelCalls = 0;
  apiMock.mockImplementation((path: string) => {
    if (path === '/api/v1/admin/me') return Promise.resolve(me);
    if (path.startsWith('/api/v1/admin/alerts?')) return Promise.resolve(page([alert()]));
    if (path.startsWith('/api/v1/admin/safety-signals')) {
      panelCalls += 1;
      return Promise.resolve({ items: [], page: 0, size: 25, total: 0, hasMore: false });
    }
    return Promise.reject(new ApiException(404, 'NO_ROUTE', `unstubbed ${path}`));
  });
  renderPage();
  await screen.findByText('send me your password');
  expect(panelCalls).toBe(0);

  await user.click(screen.getByText('Browse safety signals'));
  await waitFor(() => expect(panelCalls).toBe(1));
  expect(await screen.findByText('No active safety signals')).toBeInTheDocument();
});

it('hides the safety signals browser from moderators', async () => {
  stubRoutes({
    list: { ...page([alert()]), safetySignals: [], contentSignals: [], legacyRevealEnabled: true },
    currentUser: { userId: 'me-mod', role: 'MODERATOR', displayName: 'Mod' },
  });
  renderPage();
  await screen.findByText('send me your password');
  expect(screen.queryByText('Browse safety signals')).toBeNull();
});

it('does not reopen the alert drawer when a mutation settles after closing', async () => {
  const user = userEvent.setup();
  let resolvePatch!: () => void;
  apiMock.mockImplementation((path: string, opts?: { method?: string }) => {
    if (path === '/api/v1/admin/me') return Promise.resolve(me);
    if (path.startsWith('/api/v1/admin/alerts/assignees')) return Promise.resolve([]);
    if (path.startsWith('/api/v1/admin/alerts?')) return Promise.resolve(page([alert()]));
    if (path === '/api/v1/admin/alerts/a1' && (!opts?.method || opts.method === 'GET')) {
      return Promise.resolve(detail());
    }
    if (path === '/api/v1/admin/alerts/a1' && opts?.method === 'PATCH') {
      return new Promise<void>((resolve) => { resolvePatch = resolve; });
    }
    return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
  });
  renderPage();
  await user.click(await screen.findByText('send me your password'));
  const drawer = await screen.findByRole('dialog');
  await user.click(within(drawer).getByRole('button', { name: 'Acknowledge' }));
  const dialog = await screen.findByRole('alertdialog');
  await user.type(within(dialog).getByLabelText(/Reason/), 'checking');
  await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
  await waitFor(() => expect(resolvePatch).toBeTypeOf('function'));

  const detailCallsBefore = apiMock.mock.calls.filter(([p, o]) => p === '/api/v1/admin/alerts/a1' && !o?.method).length;
  // While ConfirmDialog is open the Drawer is inert; clicking the hidden Close
  // button via fireEvent matches the URL-driven close caused by browser Back.
  fireEvent.click(within(drawer).getByRole('button', { name: 'Close', hidden: true }));
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());

  resolvePatch();
  await waitFor(() => expect(screen.queryByText('Alert updated')).not.toBeNull());
  expect(apiMock.mock.calls.filter(([p, o]) => p === '/api/v1/admin/alerts/a1' && !o?.method).length).toBe(detailCallsBefore);
  expect(screen.queryByRole('dialog')).toBeNull();
});

import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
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
const me = { userId: 'me-admin', role: 'ADMIN', displayName: 'Root' };
const other = { userId: 'mod-2', displayName: 'Mod Two', role: 'MODERATOR' };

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
  assignmentRevision: 3,
  assigneeName: null,
  resolutionReason: null,
  ...over,
});

const detail = (over: Partial<AlertSummary> = {}): AlertDetail => ({
  alert: alert(over),
  notes: [
    {
      id: 1,
      alertId: 'a1',
      authorId: 'mod-1',
      authorName: 'Mod One',
      body: 'looking into it',
      createdAt: '2026-11-17T08:30:00Z',
    },
  ],
  senderDisplayName: 'Sender',
});

const pageOf = (items: AlertSummary[]): Page<AlertSummary> => ({
  items,
  page: 0,
  size: 25,
  total: items.length,
  hasMore: false,
});

function renderPage(entry = '/alerts') {
  sessionStorage.setItem('admin.accessToken', 'tok');
  return render(
    <I18nProvider>
      <MemoryRouter initialEntries={[entry]}>
        <SessionProvider>
          <AlertsPage />
        </SessionProvider>
      </MemoryRouter>
    </I18nProvider>,
  );
}

beforeEach(() => {
  apiMock.mockReset();
  localStorage.clear();
  sessionStorage.clear();
});

const baseStub = (handlers: {
  list?: AlertSummary[];
  detail?: AlertDetail;
  onPatch?: (path: string, body: unknown) => Promise<unknown>;
} = {}) =>
  apiMock.mockImplementation((path: string, opts?: { method?: string; body?: unknown }) => {
    if (path === '/api/v1/admin/me') return Promise.resolve(me);
    if (path === '/api/v1/admin/alerts/assignees') {
      return Promise.resolve([
        { userId: 'me-admin', displayName: 'Root', role: 'ADMIN' },
        other,
      ]);
    }
    if (path.startsWith('/api/v1/admin/alerts?')) {
      return Promise.resolve(pageOf(handlers.list ?? [alert()]));
    }
    if (path === '/api/v1/admin/alerts/a1' && opts?.method === 'PATCH') {
      return handlers.onPatch ? handlers.onPatch(path, opts.body) : Promise.resolve(undefined);
    }
    if (path === '/api/v1/admin/alerts/a1/assignment' && opts?.method === 'PATCH') {
      return handlers.onPatch ? handlers.onPatch(path, opts.body) : Promise.resolve(detail());
    }
    if (path === '/api/v1/admin/alerts/a1') return Promise.resolve(handlers.detail ?? detail());
    return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
  });

describe('AlertsPage triage additions', () => {
  it('converts datetime-local range filters to ISO and blocks inverted ranges', async () => {
    const user = userEvent.setup();
    baseStub();
    const rendered = renderPage();
    await screen.findByText('send me your password');
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/alerts?status=OPEN&page=0&size=25');

    fireEvent.change(screen.getByLabelText('From'), { target: { value: '2026-11-17T08:00' } });
    const expectedFrom = encodeURIComponent(new Date(2026, 10, 17, 8, 0, 0).toISOString());
    await waitFor(() =>
      expect(apiMock).toHaveBeenLastCalledWith(
        `/api/v1/admin/alerts?status=OPEN&from=${expectedFrom}&page=0&size=25`,
      ),
    );
    fireEvent.change(screen.getByLabelText('To'), { target: { value: '2026-11-17T09:30' } });
    const expectedTo = encodeURIComponent(new Date(2026, 10, 17, 9, 30, 0).toISOString());
    await waitFor(() =>
      expect(apiMock).toHaveBeenLastCalledWith(
        `/api/v1/admin/alerts?status=OPEN&from=${expectedFrom}&to=${expectedTo}&page=0&size=25`,
      ),
    );
    rendered.unmount();
    apiMock.mockReset();
    sessionStorage.clear();

    baseStub();
    renderPage('/alerts?from=2026-11-18T08:00&to=2026-11-17T08:00');
    expect(await screen.findByRole('alert')).toHaveTextContent('Check the date range.');
    expect(apiMock.mock.calls.some(([p]) => String(p).startsWith('/api/v1/admin/alerts?'))).toBe(false);
    // The blocked range must be a recoverable state, not a permanent spinner.
    expect(screen.queryByText('Loading…')).toBeNull();
    expect(screen.getByText('Invalid date range')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Clear dates' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/alerts?status=OPEN&page=0&size=25'),
    );
    expect(await screen.findByText('send me your password')).toBeInTheDocument();
  });

  it('assigns staff, unassigns, uses revision guards and shows conflict errors', async () => {
    const user = userEvent.setup();
    let failAssign = false;
    baseStub({
      onPatch: (path, _body) => {
        if (failAssign && path === '/api/v1/admin/alerts/a1/assignment') {
          return Promise.reject(new ApiException(409, 'REPORT_ASSIGNMENT_CONFLICT', 'stale'));
        }
        return Promise.resolve(detail());
      },
    });
    renderPage();
    await user.click(await screen.findByText('send me your password'));
    const drawer = await screen.findByRole('dialog', { name: 'Scams & phishing · HIGH' });
    expect(within(drawer).getByText(/Assignee: Unassigned/)).toBeInTheDocument();
    expect(within(drawer).getByText(/rev 3/)).toBeInTheDocument();

    await user.selectOptions(within(drawer).getByLabelText('Assignee'), 'mod-2');
    await user.click(within(drawer).getByRole('button', { name: 'Assign' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/alerts/a1/assignment', {
        method: 'PATCH',
        body: { assigneeId: 'mod-2', expectedRevision: 3 },
      }),
    );

    await user.click(within(drawer).getByRole('button', { name: 'Assign to me' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/alerts/a1/assignment', {
        method: 'PATCH',
        body: { assigneeId: 'me-admin', expectedRevision: 3 },
      }),
    );

    failAssign = true;
    await user.click(within(drawer).getByRole('button', { name: 'Assign to me' }));
    expect(await within(drawer).findByRole('alert')).toHaveTextContent(
      'Review the refreshed queue before trying again',
    );
  });

  it('shows assignee name, resolution reason and note author names; requires a reason to reopen', async () => {
    const user = userEvent.setup();
    const resolved = detail({
      status: 'RESOLVED',
      assigneeId: 'mod-1',
      assigneeName: 'Mod One',
      assignmentRevision: 4,
      resolutionReason: 'resolved earlier',
    });
    baseStub({ list: [alert({ status: 'RESOLVED', assigneeId: 'mod-1', assigneeName: 'Mod One' })], detail: resolved });
    renderPage('/alerts?status=RESOLVED');
    await user.click(await screen.findByText('send me your password'));
    const drawer = await screen.findByRole('dialog', { name: 'Scams & phishing · HIGH' });
    expect(within(drawer).getByText(/Mod One · rev 4/)).toBeInTheDocument();
    expect(within(drawer).getByText(/Resolution reason: resolved earlier/)).toBeInTheDocument();
    expect(within(drawer).getAllByText(/Mod One · /).length).toBeGreaterThanOrEqual(2);
    expect(within(drawer).queryByText(/mod-1 · /)).toBeNull();
    expect(within(drawer).getByRole('button', { name: 'Unassign' })).toBeInTheDocument();

    baseStub({
      list: [alert({ status: 'RESOLVED' })],
      detail: resolved,
      onPatch: () => Promise.resolve(resolved),
    });
    await user.click(within(drawer).getByRole('button', { name: 'Reopen' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Reopen' });
    const reason = within(dialog).getByLabelText(/Reason/);
    expect(reason).toBeRequired();
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    expect(within(dialog).getByText('A reason is required')).toBeInTheDocument();
    await user.type(reason, 'new evidence');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/alerts/a1', {
        method: 'PATCH',
        body: { status: 'OPEN', reason: 'new evidence' },
      }),
    );
  });

  it('unassigns an assigned alert via the assignment endpoint', async () => {
    const user = userEvent.setup();
    baseStub({
      list: [alert({ assigneeId: 'mod-2', assigneeName: 'Mod Two' })],
      detail: detail({ assigneeId: 'mod-2', assigneeName: 'Mod Two' }),
    });
    renderPage();
    await user.click(await screen.findByText('send me your password'));
    const drawer = await screen.findByRole('dialog', { name: 'Scams & phishing · HIGH' });
    await user.click(within(drawer).getByRole('button', { name: 'Unassign' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/alerts/a1/assignment', {
        method: 'PATCH',
        body: { assigneeId: null, expectedRevision: 3 },
      }),
    );
  });

  it('filters loaded alerts by the URL-backed assignee filter', async () => {
    baseStub({
      list: [
        alert({ id: 'a1', snippet: 'unassigned alert', assigneeId: null }),
        alert({ id: 'a2', snippet: 'assigned alert', assigneeId: 'mod-2', assigneeName: 'Mod Two' }),
      ],
    });
    renderPage('/alerts?assignee=UNASSIGNED');
    expect(await screen.findByText('unassigned alert')).toBeInTheDocument();
    expect(screen.queryByText('assigned alert')).toBeNull();
    expect(screen.getByLabelText('Assignee')).toHaveValue('UNASSIGNED');
  });
});

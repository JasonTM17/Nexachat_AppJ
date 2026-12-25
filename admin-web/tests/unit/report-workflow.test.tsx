import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, useLocation } from 'react-router-dom';
import ReportsPage from '../../src/pages/ReportsPage';
import FeedPage from '../../src/pages/FeedPage';
import { I18nProvider } from '../../src/i18n';
import { SessionProvider } from '../../src/auth';
import {
  ApiException,
  type FeedReport,
  type ReportPage,
  type ReportQueueSummary,
  type SafetyReport,
} from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;

const adminMe = { userId: 'me-admin', role: 'ADMIN', displayName: 'Root' };
const modMe = { userId: 'mod-1', role: 'MODERATOR', displayName: 'Mod' };
const mod2 = { userId: 'mod-2', displayName: 'Second Mod', role: 'MODERATOR' };

const summary = (over: Partial<ReportQueueSummary> = {}): ReportQueueSummary => ({
  open: 2,
  reviewed: 1,
  dismissed: 3,
  overdue: 1,
  unassigned: 1,
  total: 6,
  slaHours: 24,
  ...over,
});

const safetyReport = (over: Partial<SafetyReport> = {}): SafetyReport => ({
  id: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa',
  targetType: 'MESSAGE',
  targetId: 'm1',
  reason: 'HARASSMENT',
  details: null,
  messageSnapshot: 'stop messaging me',
  snapshotReporterProvided: false,
  status: 'OPEN',
  createdAt: '2026-11-17T08:00:00Z',
  reporterId: 'u-reporter',
  reporterName: 'Mai',
  assigneeId: null,
  assigneeName: null,
  assignmentRevision: 0,
  targetUserId: 'u-sender',
  targetUserName: 'Nam',
  targetUserDeleted: false,
  targetUserSuspended: false,
  conversationId: 'c1',
  conversationType: null,
  conversationName: null,
  senderId: 'u-sender',
  senderName: 'Nam',
  messageType: 'TEXT',
  messageSeq: 42,
  targetCreatedAt: '2026-11-17T07:00:00Z',
  targetDeleted: false,
  targetExpired: false,
  resolutionRevision: 0,
  ...over,
});

const safetyPage = (
  items: SafetyReport[],
  over: Partial<ReportPage<SafetyReport>> = {},
): ReportPage<SafetyReport> => ({
  items,
  page: 0,
  size: 25,
  total: items.length,
  hasMore: false,
  summary: summary(),
  ...over,
});

const feedReport = (over: Partial<FeedReport> = {}): FeedReport => ({
  id: 'eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee',
  targetType: 'POST',
  targetId: 'p1',
  reason: 'SPAM',
  details: null,
  messageSnapshot: 'Buy now',
  status: 'OPEN',
  createdAt: '2026-11-17T08:00:00Z',
  reporterId: 'u-reporter',
  reporterName: 'Mai',
  authorId: 'u-author',
  authorName: 'An',
  targetBody: 'Buy now',
  targetDeleted: false,
  targetHidden: false,
  targetCreatedAt: '2026-11-17T07:00:00Z',
  assignmentRevision: 0,
  resolutionRevision: 0,
  ...over,
});

const feedPage = (
  items: FeedReport[],
  over: Partial<ReportPage<FeedReport>> = {},
): ReportPage<FeedReport> => ({
  items,
  page: 0,
  size: 25,
  total: items.length,
  hasMore: false,
  summary: summary(),
  ...over,
});

function LocationProbe() {
  const location = useLocation();
  return <span data-testid="location">{location.pathname + location.search}</span>;
}

const currentLocation = () => screen.getByTestId('location').textContent;

function renderWith(
  ui: React.ReactNode,
  entry: string,
) {
  sessionStorage.setItem('admin.accessToken', 'tok');
  return render(
    <I18nProvider>
      <MemoryRouter initialEntries={[entry]}>
        <SessionProvider>
          {ui}
          <LocationProbe />
        </SessionProvider>
      </MemoryRouter>
    </I18nProvider>,
  );
}

const meRoute = (role: typeof adminMe | typeof modMe) => (path: string) =>
  path === '/api/v1/admin/me' ? Promise.resolve(role) : undefined;

beforeEach(() => {
  apiMock.mockReset();
  localStorage.clear();
  sessionStorage.clear();
});

describe('ReportsPage workflow', () => {
  it('shows SLA summary cards, overdue badge, resolved metadata and URL-backed SLA filters', async () => {
    const resolved = safetyReport({
      id: 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb',
      status: 'REVIEWED',
      resolutionRevision: 1,
      resolvedBy: 'me-admin',
      resolvedByName: 'Root Admin',
      resolvedAt: '2026-11-18T09:00:00Z',
      resolutionReason: 'handled',
    });
    const overdue = safetyReport({ id: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa', overdue: true, slaDueAt: '2026-11-18T08:00:00Z' });
    apiMock.mockImplementation((path: string) => {
      const me = meRoute(adminMe)(path);
      if (me) return me;
      if (path === '/api/v1/admin/reports/assignees') return Promise.resolve([mod2]);
      if (path.startsWith('/api/v1/admin/reports?')) {
        return Promise.resolve(safetyPage([overdue, resolved], {
          items: [overdue, resolved],
          summary: summary({ slaHours: 12 }),
        }));
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderWith(<ReportsPage />, '/reports?overdue=true&slaHours=12');

    expect((await screen.findAllByText('Overdue')).length).toBeGreaterThanOrEqual(2);
    expect(apiMock).toHaveBeenCalledWith(
      '/api/v1/admin/reports?status=OPEN&page=0&size=25&overdue=true&slaHours=12',
    );
    const summaryRegion = screen.getByRole('region', { name: 'Report summary' });
    expect(within(summaryRegion).getByText('SLA window: 12h')).toBeInTheDocument();
    expect(within(summaryRegion).getByText('Unassigned')).toBeInTheDocument();
    expect(screen.getAllByText('Overdue').length).toBeGreaterThanOrEqual(2);
    expect(screen.getByText(/Root Admin/)).toBeInTheDocument();
    expect(screen.getByText('handled')).toBeInTheDocument();
    expect(screen.getByLabelText('Overdue only')).toBeChecked();
    expect(screen.getByLabelText('SLA hours')).toHaveValue(12);
  });

  it('keeps an invalid Reports SLA draft explicit and reverts it on blur without a silent stale filter', async () => {
    apiMock.mockImplementation((path: string) => {
      const me = meRoute(adminMe)(path);
      if (me) return me;
      if (path === '/api/v1/admin/reports/assignees') return Promise.resolve([]);
      if (path.startsWith('/api/v1/admin/reports?')) {
        return Promise.resolve(safetyPage([safetyReport()], { summary: summary({ slaHours: 24 }) }));
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderWith(<ReportsPage />, '/reports?overdue=true&slaHours=24');
    await screen.findAllByText(/Nam/);
    const sla = screen.getByLabelText('SLA hours');
    expect(sla).toHaveValue(24);
    const listCalls = apiMock.mock.calls.filter(([p]) => String(p).startsWith('/api/v1/admin/reports?')).length;

    fireEvent.change(sla, { target: { value: '1000' } });
    expect(sla).toHaveValue(1000);
    expect(sla).toHaveAttribute('aria-invalid', 'true');
    expect(screen.getByText('Still filtering by 24h until this is valid.')).toBeInTheDocument();
    expect(currentLocation()).toBe('/reports?overdue=true&slaHours=24');
    expect(apiMock.mock.calls.filter(([p]) => String(p).startsWith('/api/v1/admin/reports?')).length)
      .toBe(listCalls);

    fireEvent.blur(sla);
    expect(sla).toHaveValue(24);
    expect(screen.queryByText(/Still filtering/)).toBeNull();
    expect(currentLocation()).toBe('/reports?overdue=true&slaHours=24');
  });

  it('sends revision guards on resolve and refetches while preserving filters on 409 conflict', async () => {
    const user = userEvent.setup();
    let resolveCalls = 0;
    apiMock.mockImplementation((path: string, opts?: { method?: string }) => {
      const me = meRoute(adminMe)(path);
      if (me) return me;
      if (path === '/api/v1/admin/reports/assignees') return Promise.resolve([]);
      if (path.startsWith('/api/v1/admin/reports?')) {
        return Promise.resolve(safetyPage([safetyReport({ resolutionRevision: 2 })]));
      }
      if (path === '/api/v1/admin/reports/aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa/resolve' && opts?.method === 'POST') {
        resolveCalls += 1;
        return Promise.reject(new ApiException(409, 'REPORT_RESOLUTION_CONFLICT', 'stale'));
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderWith(<ReportsPage />, '/reports?status=OPEN&targetType=MESSAGE&assignee=UNASSIGNED');

    await screen.findByText(/Nam/);
    const listCallsBefore = apiMock.mock.calls.filter(([p]) => String(p).startsWith('/api/v1/admin/reports?')).length;
    await user.click(screen.getByRole('button', { name: 'Dismiss' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Dismiss' });
    await user.type(within(dialog).getByLabelText(/Reason/), 'duplicate');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));

    await waitFor(() => expect(resolveCalls).toBe(1));
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/reports/aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa/resolve', {
      method: 'POST',
      body: { status: 'DISMISSED', reason: 'duplicate', expectedRevision: 2, expectedStatus: 'OPEN' },
    });
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'This report changed or was already resolved. The queue was refreshed; review it again.',
    );
    await waitFor(() =>
      expect(apiMock.mock.calls.filter(([p]) => String(p).startsWith('/api/v1/admin/reports?')).length)
        .toBeGreaterThan(listCallsBefore),
    );
    expect(currentLocation()).toBe('/reports?status=OPEN&targetType=MESSAGE&assignee=UNASSIGNED');
    expect(screen.queryByRole('alertdialog')).toBeNull();
  });

  it('opens the case timeline and adds a note', async () => {
    const user = userEvent.setup();
    let notes = [
      { id: 2, actorId: 'mod-1', actorName: 'Mod One', body: 'existing note', createdAt: '2026-11-17T09:00:00Z' },
    ];
    apiMock.mockImplementation((path: string, opts?: { method?: string; body?: { body?: string } }) => {
      const me = meRoute(adminMe)(path);
      if (me) return me;
      if (path === '/api/v1/admin/reports/assignees') return Promise.resolve([]);
      if (path.startsWith('/api/v1/admin/reports?')) return Promise.resolve(safetyPage([safetyReport()]));
      if (path === '/api/v1/admin/reports/aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa/timeline') {
        return Promise.resolve({
          events: [
            {
              id: 1,
              kind: 'RESOLVED',
              actorId: 'mod-1',
              actorName: 'Mod One',
              body: 'previous reason',
              detail: { status: 'REVIEWED' },
              createdAt: '2026-11-17T08:30:00Z',
            },
          ],
          notes,
        });
      }
      if (path === '/api/v1/admin/reports/aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa/notes' && opts?.method === 'POST') {
        notes = [...notes, {
          id: 3,
          actorId: 'me-admin',
          actorName: 'Root',
          body: opts.body?.body ?? '',
          createdAt: '2026-11-17T10:00:00Z',
        }];
        return Promise.resolve(notes[notes.length - 1]);
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderWith(<ReportsPage />, '/reports');
    await screen.findByText(/Nam/);

    await user.click(screen.getByRole('button', { name: 'Case' }));
    expect(currentLocation()).toBe('/reports?report=aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa');
    expect(await screen.findByText('existing note')).toBeInTheDocument();
    expect(screen.getByText('previous reason')).toBeInTheDocument();
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/reports/aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa/timeline');

    const noteBox = screen.getByLabelText('Add a note');
    const add = screen.getByRole('button', { name: 'Add note' });
    expect(add).toBeDisabled();
    await user.type(noteBox, 'follow up with reporter');
    await user.click(add);
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/reports/aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa/notes', {
        method: 'POST',
        body: { body: 'follow up with reporter' },
      }),
    );
    expect(await screen.findByText('follow up with reporter')).toBeInTheDocument();
    expect(noteBox).toHaveValue('');
  });

  it('bulk-selects actionable reports, requires a dismiss reason, and shows per-target results', async () => {
    const user = userEvent.setup();
    const r1 = safetyReport({ id: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa' });
    const r2 = safetyReport({ id: 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', targetUserName: 'Lan' });
    const r3 = safetyReport({ id: 'cccccccc-cccc-4ccc-8ccc-cccccccccccc', status: 'REVIEWED' });
    let closed = false;
    apiMock.mockImplementation((path: string, opts?: { method?: string; body?: unknown }) => {
      const me = meRoute(adminMe)(path);
      if (me) return me;
      if (path === '/api/v1/admin/reports/assignees') return Promise.resolve([mod2]);
      if (path.startsWith('/api/v1/admin/reports?')) {
        return Promise.resolve(
          safetyPage(
            closed
              ? [safetyReport({ id: 'dddddddd-dddd-4ddd-8ddd-dddddddddddd', targetUserName: 'New', senderName: 'Someone' })]
              : [r1, r2, r3],
          ),
        );
      }
      if (path === '/api/v1/admin/reports/bulk/resolve' && opts?.method === 'POST') {
        closed = true;
        return Promise.resolve({
          succeeded: 1,
          failed: 1,
          results: [
            { reportId: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa', success: true, outcome: 'RESOLVED', errorCode: null, message: null },
            {
              reportId: 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb',
              success: false,
              outcome: 'CONFLICT',
              errorCode: 'REPORT_RESOLUTION_CONFLICT',
              message: 'Report is already resolved',
            },
          ],
        });
      }
      if (path === '/api/v1/admin/reports/bulk/assign' && opts?.method === 'POST') {
        return Promise.resolve({ succeeded: 2, failed: 0, results: [] });
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderWith(<ReportsPage />, '/reports');
    await screen.findAllByText(/Nam/);

    const selectAll = screen.getByRole('checkbox', { name: 'Select all' });
    const r1Box = screen.getByRole('checkbox', { name: 'Select aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa' });
    const r3Box = screen.getByRole('checkbox', { name: 'Select cccccccc-cccc-4ccc-8ccc-cccccccccccc' });
    expect(r3Box).toBeDisabled();
    expect(selectAll).not.toBePartiallyChecked();

    await user.click(r1Box);
    expect(selectAll).toBePartiallyChecked();
    expect(screen.getByText('1 selected')).toBeInTheDocument();

    await user.click(selectAll);
    expect(selectAll).toBeChecked();
    expect(screen.getByRole('checkbox', { name: 'Select bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb' })).toBeChecked();

    await user.click(screen.getByRole('button', { name: 'Resolve selected' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Resolve selected' });
    await user.selectOptions(within(dialog).getByLabelText('Resolution'), 'DISMISSED');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    expect(within(dialog).getByText('A reason is required')).toBeInTheDocument();
    await user.type(within(dialog).getByLabelText(/Reason/), 'cleanup');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));

    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/reports/bulk/resolve', {
        method: 'POST',
        body: { reportIds: ['aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa', 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb'], status: 'DISMISSED', reason: 'cleanup' },
      }),
    );
    const result = await screen.findByRole('region', { name: 'Bulk action results' });
    expect(within(result).getByText('1 succeeded, 1 failed')).toBeInTheDocument();
    expect(within(result).getByText(/Report is already resolved/)).toBeInTheDocument();
    expect(within(result).getByText(/Already resolved or changed/)).toBeInTheDocument();
    expect(within(result).queryByText(/REPORT_RESOLUTION_CONFLICT/)).toBeNull();
    await waitFor(() => expect(screen.queryByText('2 selected')).toBeNull());
    await waitFor(() => expect(screen.queryByText(/Nam/)).toBeNull());

    // Selection clears on filter change.
    await user.click(screen.getByRole('button', { name: 'Close' }));
    await user.click(await screen.findByRole('checkbox', { name: 'Select dddddddd-dddd-4ddd-8ddd-dddddddddddd' }));
    expect(screen.getByText('1 selected')).toBeInTheDocument();
    await user.selectOptions(screen.getByLabelText('Status'), 'REVIEWED');
    await waitFor(() => expect(screen.queryByText('1 selected')).toBeNull());
  });

  it('supports admin bulk assign, claim and release requests', async () => {
    const user = userEvent.setup();
    apiMock.mockImplementation((path: string, opts?: { method?: string; body?: unknown }) => {
      const me = meRoute(adminMe)(path);
      if (me) return me;
      if (path === '/api/v1/admin/reports/assignees') return Promise.resolve([mod2]);
      if (path.startsWith('/api/v1/admin/reports?')) return Promise.resolve(safetyPage([safetyReport()]));
      if (path === '/api/v1/admin/reports/bulk/assign' && opts?.method === 'POST') {
        return Promise.resolve({ succeeded: 1, failed: 0, results: [] });
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderWith(<ReportsPage />, '/reports');
    await screen.findByText(/Nam/);
    await user.click(screen.getByRole('checkbox', { name: 'Select aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa' }));

    await user.selectOptions(screen.getByLabelText('Assign to'), 'mod-2');
    await user.click(screen.getByRole('button', { name: 'Assign selected' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/reports/bulk/assign', {
        method: 'POST',
        body: { reportIds: ['aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa'], assigneeId: 'mod-2', release: false },
      }),
    );
    expect(await screen.findByRole('region', { name: 'Bulk action results' })).toBeInTheDocument();

    await user.click(screen.getByRole('checkbox', { name: 'Select aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa' }));
    await user.click(screen.getByRole('button', { name: 'Claim selected' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/reports/bulk/assign', {
        method: 'POST',
        body: { reportIds: ['aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa'], release: false },
      }),
    );

    await user.click(screen.getByRole('checkbox', { name: 'Select aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa' }));
    await user.click(screen.getByRole('button', { name: 'Release selected' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/reports/bulk/assign', {
        method: 'POST',
        body: { reportIds: ['aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa'], release: true },
      }),
    );
  });

  it('localizes bulk report conflict codes and never prints unknown server codes raw', async () => {
    const user = userEvent.setup();
    const r1 = safetyReport({ id: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa' });
    const r2 = safetyReport({ id: 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', targetUserName: 'Lan' });
    apiMock.mockImplementation((path: string, opts?: { method?: string }) => {
      const me = meRoute(adminMe)(path);
      if (me) return me;
      if (path === '/api/v1/admin/reports/assignees') return Promise.resolve([mod2]);
      if (path.startsWith('/api/v1/admin/reports?')) return Promise.resolve(safetyPage([r1, r2]));
      if (path === '/api/v1/admin/reports/bulk/assign' && opts?.method === 'POST') {
        return Promise.resolve({
          succeeded: 0,
          failed: 2,
          results: [
            {
              reportId: r1.id,
              success: false,
              outcome: 'CONFLICT',
              errorCode: 'REPORT_ASSIGNMENT_CONFLICT',
              message: 'Assignment changed',
            },
            {
              reportId: r2.id,
              success: false,
              outcome: 'CONFLICT',
              errorCode: 'FUTURE_SERVER_CODE',
              message: 'Try again',
            },
          ],
        });
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderWith(<ReportsPage />, '/reports');
    await screen.findAllByText(/Nam/);
    await user.click(screen.getByRole('checkbox', { name: 'Select all' }));
    await user.click(screen.getByRole('button', { name: 'Claim selected' }));
    const result = await screen.findByRole('region', { name: 'Bulk action results' });
    expect(within(result).getByText(/Assignment changed elsewhere/)).toBeInTheDocument();
    expect(within(result).queryByText(/REPORT_ASSIGNMENT_CONFLICT/)).toBeNull();
    // Unknown server codes fall back to the localized outcome label.
    expect(within(result).getAllByText(/Already updated/).length).toBeGreaterThanOrEqual(2);
    expect(within(result).queryByText(/FUTURE_SERVER_CODE/)).toBeNull();
  });

  it('hides evidence from moderators and only fetches evidence on explicit admin request', async () => {
    const user = userEvent.setup();
    const routes = (role: typeof adminMe | typeof modMe) =>
      (path: string, opts?: { method?: string; body?: unknown }) => {
        const me = meRoute(role)(path);
        if (me) return me;
        if (path === '/api/v1/admin/reports/assignees') return Promise.resolve([]);
        if (path.startsWith('/api/v1/admin/reports?')) return Promise.resolve(safetyPage([safetyReport()]));
        if (path === '/api/v1/admin/reports/aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa/evidence' && opts?.method === 'POST') {
          return Promise.resolve({
            reportId: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa',
            messageId: 'm1',
            senderId: 'u-sender',
            conversationId: 'c1',
            purpose: 'FRAUD',
            content: 'secret evidence body',
            expiresAt: '2099-11-17T12:00:00Z',
          });
        }
        return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
      };

    apiMock.mockImplementation(routes(modMe) as never);
    const modRender = renderWith(<ReportsPage />, '/reports');
    await screen.findByText(/Nam/);
    expect(screen.queryByRole('button', { name: 'View evidence' })).toBeNull();
    modRender.unmount();
    apiMock.mockReset();
    sessionStorage.clear();

    apiMock.mockImplementation(routes(adminMe) as never);
    renderWith(<ReportsPage />, '/reports');
    await screen.findByText(/Nam/);
    const evidenceCalls = () =>
      apiMock.mock.calls.filter(([p]) => p === '/api/v1/admin/reports/aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa/evidence').length;
    expect(evidenceCalls()).toBe(0);

    await user.click(screen.getByRole('button', { name: 'View evidence' }));
    const dialog = await screen.findByRole('dialog', { name: 'Report evidence' });
    expect(evidenceCalls()).toBe(0);
    await user.click(within(dialog).getByRole('button', { name: 'View evidence' }));
    expect(within(dialog).getByText('Select a purpose')).toBeInTheDocument();
    expect(within(dialog).getByText('A reason is required')).toBeInTheDocument();
    expect(evidenceCalls()).toBe(0);

    await user.selectOptions(within(dialog).getByLabelText(/Purpose/), 'FRAUD');
    await user.type(within(dialog).getByLabelText(/Reason/), 'fraud investigation');
    await user.click(within(dialog).getByRole('button', { name: 'View evidence' }));
    await waitFor(() => expect(evidenceCalls()).toBe(1));
    expect(await within(dialog).findByText('secret evidence body')).toBeInTheDocument();
    expect(within(dialog).getByRole('alert')).toHaveTextContent('Sensitive content');
    expect(within(dialog).getByText('Fraud')).toBeInTheDocument();
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/reports/aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa/evidence', {
      method: 'POST',
      body: { purpose: 'FRAUD', reason: 'fraud investigation' },
      noStore: true,
    });

    await user.click(within(dialog).getByRole('button', { name: 'Close' }));
    expect(screen.queryByRole('dialog', { name: 'Report evidence' })).toBeNull();
    expect(screen.queryByText('secret evidence body')).toBeNull();
  });

  it('maps evidence rate limits and does not show evidence for non-message reports', async () => {
    const user = userEvent.setup();
    const userReport = safetyReport({ id: 'abababab-abab-4bab-8bab-abababababab', targetType: 'USER', targetId: 'u-target' });
    apiMock.mockImplementation((path: string) => {
      const me = meRoute(adminMe)(path);
      if (me) return me;
      if (path === '/api/v1/admin/reports/assignees') return Promise.resolve([]);
      if (path.startsWith('/api/v1/admin/reports?')) return Promise.resolve(safetyPage([userReport]));
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    const rendered = renderWith(<ReportsPage />, '/reports');
    await screen.findByText(/Nam/);
    expect(screen.queryByRole('button', { name: 'View evidence' })).toBeNull();
    rendered.unmount();
    apiMock.mockReset();
    sessionStorage.clear();

    apiMock.mockImplementation((path: string, opts?: { method?: string }) => {
      const me = meRoute(adminMe)(path);
      if (me) return me;
      if (path === '/api/v1/admin/reports/assignees') return Promise.resolve([]);
      if (path.startsWith('/api/v1/admin/reports?')) return Promise.resolve(safetyPage([safetyReport()]));
      if (path === '/api/v1/admin/reports/aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa/evidence' && opts?.method === 'POST') {
        return Promise.reject(new ApiException(429, 'RATE_LIMITED', 'slow', 30));
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderWith(<ReportsPage />, '/reports');
    await screen.findByText(/Nam/);
    await user.click(screen.getByRole('button', { name: 'View evidence' }));
    const dialog = await screen.findByRole('dialog', { name: 'Report evidence' });
    await user.selectOptions(within(dialog).getByLabelText(/Purpose/), 'SECURITY');
    await user.type(within(dialog).getByLabelText(/Reason/), 'security check');
    await user.click(within(dialog).getByRole('button', { name: 'View evidence' }));
    expect(await within(dialog).findByRole('alert')).toHaveTextContent(/Too many requests/);
    expect(within(dialog).queryByText('secret evidence body')).toBeNull();
  });
});

describe('FeedPage workflow', () => {
  it('shows hidden provenance, resolution metadata, case timeline and feed note path', async () => {
    const user = userEvent.setup();
    const report = feedReport({
      status: 'REVIEWED',
      targetHidden: true,
      hiddenByName: 'Hidden By Mod',
      hiddenAt: '2026-11-17T11:00:00Z',
      hiddenReason: 'spam removal',
      resolvedByName: 'Resolver Mod',
      resolvedAt: '2026-11-17T12:00:00Z',
      resolutionReason: 'confirmed spam',
      overdue: false,
      resolutionRevision: 1,
    });
    apiMock.mockImplementation((path: string, opts?: { method?: string; body?: unknown }) => {
      const me = meRoute(adminMe)(path);
      if (me) return me;
      if (path === '/api/v1/admin/feed/assignees') return Promise.resolve([]);
      if (path.startsWith('/api/v1/admin/feed/reports?')) return Promise.resolve(feedPage([report]));
      if (path === '/api/v1/admin/feed/reports/eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee/timeline') {
        return Promise.resolve({
          events: [{ id: 1, kind: 'RESOLVED', actorId: 'a', actorName: 'Resolver Mod', body: 'confirmed spam', detail: null, createdAt: '2026-11-17T12:00:00Z' }],
          notes: [],
        });
      }
      if (path === '/api/v1/admin/feed/reports/eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee/notes' && opts?.method === 'POST') {
        return Promise.resolve({ id: 9, actorId: 'me-admin', actorName: 'Root', body: 'feed follow up', createdAt: '2026-11-17T13:00:00Z' });
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderWith(<FeedPage />, '/feed?status=REVIEWED');
    await screen.findAllByText('An');

    expect(screen.getByText(/Hidden by Hidden By Mod/)).toBeInTheDocument();
    expect(screen.getByText('spam removal')).toBeInTheDocument();
    expect(screen.getByText(/Resolver Mod/)).toBeInTheDocument();
    expect(screen.getByText('confirmed spam')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Case' }));
    expect(await screen.findByText('Case timeline')).toBeInTheDocument();
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/feed/reports/eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee/timeline');
    // Timeline event kinds are localized instead of printing the raw enum.
    expect(await screen.findByText('Event: Resolved')).toBeInTheDocument();
    expect(screen.queryByText(/Event: RESOLVED/)).toBeNull();
    await user.type(screen.getByLabelText('Add a note'), 'feed follow up');
    await user.click(screen.getByRole('button', { name: 'Add note' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/feed/reports/eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee/notes', {
        method: 'POST',
        body: { body: 'feed follow up' },
      }),
    );
  });

  it('keeps an invalid Feed SLA draft explicit and reverts it on blur without a silent stale filter', async () => {
    apiMock.mockImplementation((path: string) => {
      const me = meRoute(adminMe)(path);
      if (me) return me;
      if (path === '/api/v1/admin/feed/assignees') return Promise.resolve([]);
      if (path.startsWith('/api/v1/admin/feed/reports?')) {
        return Promise.resolve(feedPage([feedReport()], { summary: summary({ slaHours: 24 }) }));
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderWith(<FeedPage />, '/feed?content=POST&slaHours=24');
    await screen.findAllByText('An');
    const sla = screen.getByLabelText('SLA hours');
    expect(sla).toHaveValue(24);
    const listCalls = apiMock.mock.calls.filter(([p]) => String(p).startsWith('/api/v1/admin/feed/reports?')).length;

    fireEvent.change(sla, { target: { value: '0' } });
    expect(sla).toHaveAttribute('aria-invalid', 'true');
    expect(screen.getByText('Still filtering by 24h until this is valid.')).toBeInTheDocument();
    expect(currentLocation()).toBe('/feed?content=POST&slaHours=24');
    expect(apiMock.mock.calls.filter(([p]) => String(p).startsWith('/api/v1/admin/feed/reports?')).length)
      .toBe(listCalls);

    fireEvent.blur(sla);
    expect(sla).toHaveValue(24);
    expect(screen.queryByText(/Still filtering/)).toBeNull();
    expect(currentLocation()).toBe('/feed?content=POST&slaHours=24');
  });

  it('reports a feed resolution conflict and refreshes the queue', async () => {
    const user = userEvent.setup();
    let listCalls = 0;
    apiMock.mockImplementation((path: string, opts?: { method?: string }) => {
      const me = meRoute(adminMe)(path);
      if (me) return me;
      if (path === '/api/v1/admin/feed/assignees') return Promise.resolve([]);
      if (path.startsWith('/api/v1/admin/feed/reports?')) {
        listCalls += 1;
        return Promise.resolve(feedPage([feedReport()]));
      }
      if (path === '/api/v1/admin/feed/reports/eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee/resolve' && opts?.method === 'POST') {
        return Promise.reject(new ApiException(409, 'REPORT_RESOLUTION_CONFLICT', 'stale'));
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderWith(<FeedPage />, '/feed?content=POST');
    await screen.findAllByText('An');
    const before = listCalls;
    await user.click(screen.getByRole('button', { name: 'Mark reviewed' }));
    await user.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: 'Confirm' }));
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'This report changed or was already resolved. The queue was refreshed; review it again.',
    );
    await waitFor(() => expect(listCalls).toBeGreaterThan(before));
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/feed/reports/eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee/resolve', {
      method: 'POST',
      body: { status: 'REVIEWED', expectedRevision: 0, expectedStatus: 'OPEN' },
    });
    expect(currentLocation()).toBe('/feed?content=POST');
  });

  it('requires a reason to bulk-resolve selected NOTE reports and shows per-target results', async () => {
    const user = userEvent.setup();
    const note = feedReport({ id: 'f0f0f0f0-f0f0-4f0f-8f0f-f0f0f0f0f0f0', targetType: 'NOTE', targetId: 'n1' });
    const post = feedReport({ id: 'eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee', targetType: 'POST', targetId: 'p1' });
    apiMock.mockImplementation((path: string, opts?: { method?: string }) => {
      const me = meRoute(adminMe)(path);
      if (me) return me;
      if (path === '/api/v1/admin/feed/assignees') return Promise.resolve([]);
      if (path.startsWith('/api/v1/admin/feed/reports?')) return Promise.resolve(feedPage([note, post]));
      if (path === '/api/v1/admin/feed/reports/bulk/resolve' && opts?.method === 'POST') {
        return Promise.resolve({ succeeded: 2, failed: 0, results: [
          { reportId: 'f0f0f0f0-f0f0-4f0f-8f0f-f0f0f0f0f0f0', success: true, outcome: 'RESOLVED', errorCode: null, message: null },
          { reportId: 'eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee', success: true, outcome: 'RESOLVED', errorCode: null, message: null },
        ] });
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderWith(<FeedPage />, '/feed');
    await screen.findAllByText('An');
    await user.click(screen.getByRole('checkbox', { name: 'Select all' }));
    await user.click(screen.getByRole('button', { name: 'Resolve selected' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Resolve selected' });
    const reason = within(dialog).getByLabelText(/Reason/);
    expect(reason).toBeRequired();
    await user.type(reason, 'note cleanup');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/feed/reports/bulk/resolve', {
        method: 'POST',
        body: { reportIds: ['f0f0f0f0-f0f0-4f0f-8f0f-f0f0f0f0f0f0', 'eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee'], status: 'REVIEWED', reason: 'note cleanup' },
      }),
    );
    expect(await screen.findByText('2 succeeded, 0 failed')).toBeInTheDocument();
  });

  it('clears selection when a feed filter changes and exposes indeterminate select-all', async () => {
    const user = userEvent.setup();
    apiMock.mockImplementation((path: string) => {
      const me = meRoute(adminMe)(path);
      if (me) return me;
      if (path === '/api/v1/admin/feed/assignees') return Promise.resolve([]);
      if (path.startsWith('/api/v1/admin/feed/reports?')) {
        return Promise.resolve(feedPage([feedReport({ id: 'eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee' }), feedReport({ id: 'f2' })]));
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderWith(<FeedPage />, '/feed');
    await screen.findAllByText('An');
    const selectAll = screen.getByRole('checkbox', { name: 'Select all' });
    await user.click(screen.getByRole('checkbox', { name: 'Select eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee' }));
    expect(selectAll).toBePartiallyChecked();
    await user.selectOptions(screen.getByLabelText('Status'), 'REVIEWED');
    await waitFor(() => expect(screen.queryByText('1 selected')).toBeNull());
    expect(screen.getByRole('checkbox', { name: 'Select all' })).not.toBeChecked();
  });

  it('keeps FeedPage assignment dialog open on non-conflict errors and ignores stale ReportCasePanel addNote results', async () => {
    const user = userEvent.setup();
    const r1 = feedReport({ id: '11111111-1111-4111-8111-111111111111', assignmentRevision: 0 });
    const r2 = feedReport({ id: '22222222-2222-4222-8222-222222222222', authorName: 'Binh' });
    let resolveNote!: () => void;
    let r2TimelineCalls = 0;
    apiMock.mockImplementation((path: string, opts?: { method?: string }) => {
      const me = meRoute(adminMe)(path);
      if (me) return me;
      if (path === '/api/v1/admin/feed/assignees') return Promise.resolve([mod2]);
      if (path.startsWith('/api/v1/admin/feed/reports?')) return Promise.resolve(feedPage([r1, r2]));
      if (path.endsWith('/assignment') && opts?.method === 'PATCH') {
        return Promise.reject(new ApiException(500, 'INTERNAL', 'boom'));
      }
      if (path.endsWith('/timeline')) {
        if (path.includes(r2.id)) r2TimelineCalls += 1;
        return Promise.resolve({ events: [], notes: [] });
      }
      if (path.endsWith('/notes') && opts?.method === 'POST') {
        return new Promise<void>((resolve) => { resolveNote = resolve; });
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderWith(<FeedPage />, '/feed');
    await screen.findByText('Binh');

    const r1Row = document.querySelector(`[data-report-id="${r1.id}"]`) as HTMLElement;
    await user.click(within(r1Row).getByRole('button', { name: 'Assign report' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Assign report' });
    await user.selectOptions(within(dialog).getByLabelText('Assignee'), mod2.userId);
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    expect(await within(dialog).findByRole('alert')).toHaveTextContent('NexaChat could not complete the request.');
    expect(screen.getByRole('alertdialog', { name: 'Assign report' })).toBeInTheDocument();
    await user.click(within(dialog).getByRole('button', { name: 'Cancel' }));

    await user.click(within(r1Row).getByRole('button', { name: 'Case' }));
    await user.type(await screen.findByLabelText('Add a note'), 'first report note');
    await user.click(screen.getByRole('button', { name: 'Add note' }));
    await waitFor(() => expect(resolveNote).toBeTypeOf('function'));

    const r2Row = document.querySelector(`[data-report-id="${r2.id}"]`) as HTMLElement;
    await user.click(within(r2Row).getByRole('button', { name: 'Case' }));
    await waitFor(() => expect(r2TimelineCalls).toBe(1));
    resolveNote();
    await Promise.resolve();
    expect(r2TimelineCalls).toBe(1);
  });
});

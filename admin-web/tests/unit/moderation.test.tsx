import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, useLocation } from 'react-router-dom';
import ModerationPage from '../../src/pages/ModerationPage';
import { I18nProvider } from '../../src/i18n';
import { SessionProvider } from '../../src/auth';
import {
  ApiException,
  moderationQueuePath,
  type ModerationQueueItem,
} from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;

const SAFETY_ID = '11111111-1111-4111-8111-111111111111';
const FEED_ID = '22222222-2222-4222-8222-222222222222';
const ALERT_ID = '33333333-3333-4333-8333-333333333333';
const TARGET_ID = '44444444-4444-4444-8444-444444444444';
const moderator = { userId: 'mod-1', role: 'MODERATOR', displayName: 'Mod' };

const item = (over: Partial<ModerationQueueItem> = {}): ModerationQueueItem => ({
  source: 'SAFETY_REPORT',
  id: SAFETY_ID,
  kind: 'MESSAGE',
  status: 'OPEN',
  severity: null,
  category: 'HARASSMENT',
  createdAt: '2026-11-17T08:00:00Z',
  updatedAt: '2026-11-17T08:00:00Z',
  assigneeId: null,
  assigneeName: null,
  overdue: false,
  summary: 'SAFETY_REPORT MESSAGE',
  ...over,
});

const queue = (items: ModerationQueueItem[]) => ({
  items,
  page: 0,
  size: 25,
  total: items.length,
  hasMore: false,
});

const items = [
  item(),
  item({ source: 'FEED_REPORT', id: FEED_ID, kind: 'POST', category: 'SPAM', summary: 'FEED_REPORT POST', overdue: true }),
  item({ source: 'ALERT', id: ALERT_ID, kind: 'MESSAGE', severity: 'HIGH', category: 'SCAM_PHISHING', summary: 'ALERT MESSAGE', assigneeName: 'Mod' }),
  item({ source: 'CONTENT_SAFETY', id: 'sig-ref-1', kind: 'POST', category: 'SPAM', summary: 'CONTENT_SAFETY POST' }),
];

function LocationProbe() {
  const location = useLocation();
  return <span data-testid="location">{location.pathname + location.search}</span>;
}

function renderPage(entry = '/moderation') {
  sessionStorage.setItem('admin.accessToken', 'tok');
  return render(
    <I18nProvider>
      <MemoryRouter initialEntries={[entry]}>
        <SessionProvider>
          <ModerationPage />
          <LocationProbe />
        </SessionProvider>
      </MemoryRouter>
    </I18nProvider>,
  );
}

const currentLocation = () => screen.getByTestId('location').textContent;

describe('moderation queue api helper', () => {
  it('encodes repeated sources, filters, paging and SLA params', () => {
    expect(moderationQueuePath({
      sources: ['ALERT', 'FEED_REPORT'],
      status: 'OPEN',
      assignee: 'UNASSIGNED',
      from: '2026-11-17T00:00:00.000Z',
      overdue: true,
      slaHours: 12,
      page: 2,
      size: 25,
    })).toBe(
      '/api/v1/admin/moderation/queue?source=ALERT&source=FEED_REPORT&status=OPEN&assignee=UNASSIGNED&from=2026-11-17T00%3A00%3A00.000Z&overdue=true&slaHours=12&page=2&size=25',
    );
  });
});

beforeEach(() => {
  apiMock.mockReset();
  localStorage.clear();
  sessionStorage.clear();
});

describe('ModerationPage', () => {
  const stub = (overrides: {
    onRescan?: (body: unknown) => Promise<unknown>;
  } = {}) =>
    apiMock.mockImplementation((path: string, opts?: { method?: string; body?: unknown }) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(moderator);
      if (path === '/api/v1/admin/alerts/assignees') {
        return Promise.resolve([{ userId: 'mod-1', displayName: 'Mod', role: 'MODERATOR' }]);
      }
      if (path === '/api/v1/admin/content-safety/rescan' && opts?.method === 'POST') {
        return overrides.onRescan
          ? overrides.onRescan(opts.body)
          : Promise.resolve({ status: 'ACCEPTED', targetType: 'MESSAGE', targetId: TARGET_ID });
      }
      if (path.startsWith('/api/v1/admin/moderation/queue?')) return Promise.resolve(queue(items));
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });

  it('lists metadata rows and deep-links each source to its page', async () => {
    stub();
    renderPage();
    expect(await screen.findByText('SAFETY_REPORT MESSAGE')).toBeInTheDocument();
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/moderation/queue?page=0&size=25');
    const links = screen.getAllByRole('link', { name: 'Open' });
    expect(links.map((link) => link.getAttribute('href'))).toEqual([
      `/reports?report=${SAFETY_ID}`,
      `/feed?report=${FEED_ID}`,
      `/alerts?alert=${ALERT_ID}`,
    ]);
    expect(screen.getByText('CONTENT_SAFETY POST')).toBeInTheDocument();
    expect(screen.getAllByText('Overdue').length).toBeGreaterThanOrEqual(1);
  });

  it('hydrates URL-backed filters and refetches when filters change', async () => {
    const user = userEvent.setup();
    stub();
    renderPage('/moderation?status=OPEN');
    await screen.findByText('SAFETY_REPORT MESSAGE');

    await user.click(screen.getByRole('checkbox', { name: 'Alert' }));
    await waitFor(() =>
      expect(currentLocation()).toBe('/moderation?status=OPEN&sources=ALERT'),
    );
    await waitFor(() =>
      expect(apiMock).toHaveBeenLastCalledWith(
        '/api/v1/admin/moderation/queue?source=ALERT&status=OPEN&page=0&size=25',
      ),
    );

    await user.selectOptions(screen.getByLabelText('Assignee'), 'UNASSIGNED');
    await user.click(screen.getByLabelText('Overdue only'));
    const sla = screen.getByLabelText('SLA hours');
    await user.type(sla, '12');
    await waitFor(() =>
      expect(apiMock).toHaveBeenLastCalledWith(
        '/api/v1/admin/moderation/queue?source=ALERT&status=OPEN&assignee=UNASSIGNED&overdue=true&slaHours=12&page=0&size=25',
      ),
    );

    const from = screen.getByLabelText('From');
    fireEvent.change(from, { target: { value: '2026-11-17T08:00' } });
    await waitFor(() =>
      expect(currentLocation()).toContain('from=2026-11-17T08%3A00'),
    );
    await waitFor(() => {
      const last = apiMock.mock.calls[apiMock.mock.calls.length - 1][0] as string;
      expect(last).toContain('from=');
      expect(last).toContain(encodeURIComponent(new Date(2026, 10, 17, 8, 0, 0).toISOString()));
    });
  });

  it('keeps an invalid Moderation SLA draft explicit and reverts it on blur without refetching', async () => {
    stub();
    renderPage('/moderation?slaHours=24');
    await screen.findByText('SAFETY_REPORT MESSAGE');
    const sla = screen.getByLabelText('SLA hours');
    expect(sla).toHaveValue(24);
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/moderation/queue?slaHours=24&page=0&size=25');
    const callsBefore = apiMock.mock.calls.length;

    fireEvent.change(sla, { target: { value: '1000' } });
    expect(sla).toHaveValue(1000);
    expect(sla).toHaveAttribute('aria-invalid', 'true');
    expect(screen.getByText('Still filtering by 24h until this is valid.')).toBeInTheDocument();
    expect(currentLocation()).toBe('/moderation?slaHours=24');
    expect(apiMock.mock.calls.length).toBe(callsBefore);

    fireEvent.blur(sla);
    expect(sla).toHaveValue(24);
    expect(screen.queryByText(/Still filtering/)).toBeNull();
    expect(currentLocation()).toBe('/moderation?slaHours=24');
  });

  it('rejects an inverted date range before requesting the queue and lets the operator clear it', async () => {
    const user = userEvent.setup();
    stub();
    renderPage('/moderation?from=2026-11-18T08:00&to=2026-11-17T08:00');
    expect(await screen.findByRole('alert')).toHaveTextContent('Check the date range.');
    expect(apiMock.mock.calls.some(([p]) => String(p).startsWith('/api/v1/admin/moderation/queue?'))).toBe(false);
    expect(screen.queryByText('Loading…')).toBeNull();
    expect(screen.getByText('Invalid date range')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Clear dates' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/moderation/queue?page=0&size=25'),
    );
    expect(await screen.findByText('SAFETY_REPORT MESSAGE')).toBeInTheDocument();
  });

  it('replaces loaded queue rows with the blocked state when the range turns invalid', async () => {
    const user = userEvent.setup();
    stub();
    renderPage('/moderation');
    expect(await screen.findByText('SAFETY_REPORT MESSAGE')).toBeInTheDocument();

    fireEvent.change(screen.getByLabelText('From'), { target: { value: '2026-11-18T08:00' } });
    await waitFor(() => expect(currentLocation()).toContain('from=2026-11-18T08%3A00'));
    fireEvent.change(screen.getByLabelText('To'), { target: { value: '2026-11-17T08:00' } });

    expect(await screen.findByText('Invalid date range')).toBeInTheDocument();
    expect(screen.queryByText('SAFETY_REPORT MESSAGE')).toBeNull();
    await user.click(screen.getByRole('button', { name: 'Clear dates' }));
    expect(await screen.findByText('SAFETY_REPORT MESSAGE')).toBeInTheDocument();
  });

  it('shows the error state instead of previous rows when a new filter fails', async () => {
    const user = userEvent.setup();
    let failReviewed = false;
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(moderator);
      if (path === '/api/v1/admin/alerts/assignees') return Promise.resolve([]);
      if (path.startsWith('/api/v1/admin/moderation/queue?')) {
        return failReviewed && path.includes('status=REVIEWED')
          ? Promise.reject(new ApiException(500, 'X', 'boom'))
          : Promise.resolve(queue(items));
      }
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderPage('/moderation');
    expect(await screen.findByText('SAFETY_REPORT MESSAGE')).toBeInTheDocument();

    failReviewed = true;
    await user.selectOptions(screen.getByLabelText('Status'), 'REVIEWED');
    expect(await screen.findByText('Something went wrong')).toBeInTheDocument();
    expect(screen.queryByText('SAFETY_REPORT MESSAGE')).toBeNull();
    expect(screen.getByRole('button', { name: 'Retry' })).toBeInTheDocument();
  });

  it('localizes and tones the alert severity on queue rows', async () => {
    stub();
    localStorage.setItem('admin.lang', 'vi');
    renderPage('/moderation');
    const summary = await screen.findByText('ALERT MESSAGE');
    const row = summary.closest('tr') as HTMLElement;
    const severity = within(row).getByText('Cao');
    expect(severity).toHaveClass('chip', 'high');
    expect(within(row).queryByText('HIGH')).toBeNull();
  });

  it('collapses phone filters behind a counted toggle and keeps rescan outside the panel', async () => {
    const user = userEvent.setup();
    stub();
    renderPage('/moderation?status=OPEN&overdue=true');
    await screen.findByText('SAFETY_REPORT MESSAGE');

    const toggle = screen.getByRole('button', { name: 'Filters (2)' });
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    expect(toggle).toHaveAttribute('aria-controls', 'moderation-filters');
    const panel = document.getElementById('moderation-filters');
    expect(panel).toHaveClass('filters', 'filters-collapsed');
    // Rescan is a page action and must stay reachable while the panel is collapsed.
    const rescan = screen.getByRole('button', { name: 'Rescan content' });
    expect(rescan.closest('#moderation-filters')).toBeNull();

    await user.click(toggle);
    expect(toggle).toHaveAttribute('aria-expanded', 'true');
    expect(panel).not.toHaveClass('filters-collapsed');
    await user.click(screen.getByRole('checkbox', { name: 'Alert' }));
    await waitFor(() => expect(toggle).toHaveAccessibleName('Filters (3)'));

    await user.click(toggle);
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    expect(toggle).toHaveAccessibleName('Filters (3)');
    expect(panel).toHaveClass('filters-collapsed');
  });

  it('hydrates multi-source filters from the URL', async () => {
    stub();
    renderPage(
      `/moderation?sources=FEED_REPORT,ALERT&status=REVIEWED&assignee=ME&overdue=true&slaHours=6&page=1`,
    );
    await screen.findByText('SAFETY_REPORT MESSAGE');
    expect(apiMock).toHaveBeenCalledWith(
      '/api/v1/admin/moderation/queue?source=ALERT&source=FEED_REPORT&status=REVIEWED&assignee=ME&overdue=true&slaHours=6&page=1&size=25',
    );
    expect(screen.getByRole('checkbox', { name: 'Alert' })).toBeChecked();
    expect(screen.getByRole('checkbox', { name: 'Feed report' })).toBeChecked();
    expect(screen.getByRole('checkbox', { name: 'Safety report' })).not.toBeChecked();
    expect(screen.getByLabelText('Status')).toHaveValue('REVIEWED');
    expect(screen.getByLabelText('Assignee')).toHaveValue('ME');
  });

  it('validates the rescan form, submits the request and shows the result toast', async () => {
    const user = userEvent.setup();
    let rescanBody: unknown = null;
    stub({
      onRescan: (body) => {
        rescanBody = body;
        return Promise.resolve({ status: 'ACCEPTED', targetType: 'MESSAGE', targetId: TARGET_ID });
      },
    });
    renderPage();
    await screen.findByText('SAFETY_REPORT MESSAGE');

    await user.click(screen.getByRole('button', { name: 'Rescan content' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Rescan content' });
    const confirm = within(dialog).getByRole('button', { name: 'Confirm' });
    expect(confirm).toBeDisabled();

    const targetInput = within(dialog).getByLabelText('Target ID');
    await user.type(targetInput, 'not-a-uuid');
    expect(within(dialog).getByText('Enter a valid target ID.')).toBeInTheDocument();
    expect(confirm).toBeDisabled();

    await user.clear(targetInput);
    await user.type(targetInput, TARGET_ID);
    await user.selectOptions(within(dialog).getByLabelText('Target type'), 'MESSAGE');
    await user.click(confirm);
    expect(within(dialog).getByText('A reason is required')).toBeInTheDocument();

    await user.type(within(dialog).getByLabelText(/Reason/), 'user report follow-up');
    await user.click(confirm);
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/content-safety/rescan', {
        method: 'POST',
        body: { targetType: 'MESSAGE', targetId: TARGET_ID, reason: 'user report follow-up' },
      }),
    );
    expect(rescanBody).toEqual({
      targetType: 'MESSAGE',
      targetId: TARGET_ID,
      reason: 'user report follow-up',
    });
    expect(await screen.findByText('Rescan queued for Message.')).toBeInTheDocument();
    expect(screen.queryByText(/Rescan queued for MESSAGE/)).toBeNull();
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
  });

  it('keeps the rescan dialog open and maps a validation error', async () => {
    const user = userEvent.setup();
    stub({
      onRescan: () => Promise.reject(new ApiException(400, 'VALIDATION_FAILED', 'Post is hidden')),
    });
    renderPage();
    await screen.findByText('SAFETY_REPORT MESSAGE');
    await user.click(screen.getByRole('button', { name: 'Rescan content' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Rescan content' });
    await user.type(within(dialog).getByLabelText('Target ID'), TARGET_ID);
    await user.type(within(dialog).getByLabelText(/Reason/), 'check');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    expect(await within(dialog).findByRole('alert')).toHaveTextContent(
      'Check the information you entered and try again.',
    );
    expect(screen.getByRole('alertdialog', { name: 'Rescan content' })).toBeInTheDocument();
  });

  it('maps rescan rate limits with retry-after and forbidden errors while keeping the dialog open', async () => {
    const user = userEvent.setup();
    let attempts = 0;
    stub({
      onRescan: () => {
        attempts += 1;
        return attempts === 1
          ? Promise.reject(new ApiException(429, 'RATE_LIMITED', 'Too many rescan requests', 27))
          : Promise.reject(new ApiException(403, 'NOT_ADMIN', 'Admin or moderator role required'));
      },
    });
    renderPage();
    await screen.findByText('SAFETY_REPORT MESSAGE');
    await user.click(screen.getByRole('button', { name: 'Rescan content' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Rescan content' });
    await user.type(within(dialog).getByLabelText('Target ID'), TARGET_ID);
    await user.type(within(dialog).getByLabelText(/Reason/), 'follow-up');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));

    expect(await within(dialog).findByRole('alert')).toHaveTextContent(
      'Too many requests. Wait 27 seconds and try again.',
    );
    const confirm = within(dialog).getByRole('button', { name: 'Confirm' });
    expect(confirm).toBeEnabled();
    await user.click(confirm);
    expect(await within(dialog).findByRole('alert')).toHaveTextContent(
      'You do not have permission for this action. Contact an administrator if you need access.',
    );
    expect(screen.getByRole('alertdialog', { name: 'Rescan content' })).toBeInTheDocument();
    expect(attempts).toBe(2);
  });

  it('links invalid rescan target ID error via aria-describedby and surfaces assignee load failures with retry', async () => {
    const user = userEvent.setup();
    let failAssignees = true;
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve({ ...moderator, role: 'ADMIN' });
      if (path === '/api/v1/admin/alerts/assignees') {
        return failAssignees
          ? Promise.reject(new ApiException(503, 'DOWN', 'down'))
          : Promise.resolve([{ userId: 'mod-2', displayName: 'Mod Two', role: 'MODERATOR' }]);
      }
      if (path.startsWith('/api/v1/admin/moderation/queue?')) return Promise.resolve(queue([item()]));
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderPage();
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('NexaChat could not complete the request.');
    failAssignees = false;
    await user.click(within(alert).getByRole('button', { name: 'Retry' }));
    await waitFor(() => expect(screen.queryByRole('alert')).toBeNull());

    await user.click(screen.getByRole('button', { name: 'Rescan content' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Rescan content' });
    const input = within(dialog).getByLabelText('Target ID');
    await user.type(input, 'not-a-uuid');
    expect(input).toHaveAttribute('aria-describedby', 'rescan-target-id-error');
    expect(dialog.querySelector('#rescan-target-id-error')).toHaveTextContent('Enter a valid target ID.');
  });
});

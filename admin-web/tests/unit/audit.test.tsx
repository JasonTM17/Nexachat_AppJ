import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import userEvent from '@testing-library/user-event';
import AuditPage from '../../src/pages/AuditPage';
import { I18nProvider } from '../../src/i18n';
import { SessionProvider } from '../../src/auth';
import { type AuditEntry, type Page, ApiException } from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn(), exportAuditCsv: vi.fn() };
});

import { api, exportAuditCsv } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;
const exportMock = exportAuditCsv as ReturnType<typeof vi.fn>;

const entry = (over: Partial<AuditEntry> = {}): AuditEntry => ({
  id: 1,
  actorId: 'u-admin',
  actorRole: 'ADMIN',
  action: 'USER_SUSPEND',
  targetType: 'USER',
  targetId: 'u-1',
  reason: 'spam farm',
  detail: { before: null, after: 'suspended' },
  ip: '203.0.113.7',
  createdAt: '2026-11-17T08:00:00Z',
  ...over,
});

const page = (items: AuditEntry[]): Page<AuditEntry> => ({
  items,
  page: 0,
  size: 25,
  total: items.length,
  hasMore: false,
});

const renderPage = (initialEntry = '/') =>
  render(
    <MemoryRouter initialEntries={[initialEntry]}>
      <I18nProvider>
        <AuditPage />
      </I18nProvider>
    </MemoryRouter>,
  );

let originalCreateObjectURL: typeof URL.createObjectURL | undefined;
let originalRevokeObjectURL: typeof URL.revokeObjectURL | undefined;
let createObjectURLMock: ReturnType<typeof vi.fn>;
let revokeObjectURLMock: ReturnType<typeof vi.fn>;
let clickedDownload = '';
let clickedHref = '';
let anchorClicks = 0;
let anchorClickMock: ReturnType<typeof vi.spyOn>;

beforeEach(() => {
  apiMock.mockReset();
  exportMock.mockReset();
  localStorage.clear();
  sessionStorage.clear();
  clickedDownload = '';
  clickedHref = '';
  anchorClicks = 0;
  originalCreateObjectURL = URL.createObjectURL;
  originalRevokeObjectURL = URL.revokeObjectURL;
  createObjectURLMock = vi.fn().mockReturnValue('blob:https://admin.test/audit-export');
  revokeObjectURLMock = vi.fn();
  Object.defineProperty(URL, 'createObjectURL', {
    configurable: true,
    writable: true,
    value: createObjectURLMock,
  });
  Object.defineProperty(URL, 'revokeObjectURL', {
    configurable: true,
    writable: true,
    value: revokeObjectURLMock,
  });
  anchorClickMock = vi
    .spyOn(HTMLAnchorElement.prototype, 'click')
    .mockImplementation(function (this: HTMLAnchorElement) {
      anchorClicks += 1;
      clickedDownload = this.download;
      clickedHref = this.href;
    });
});

afterEach(() => {
  cleanup();
  anchorClickMock.mockRestore();
  if (originalCreateObjectURL) {
    Object.defineProperty(URL, 'createObjectURL', {
      configurable: true,
      writable: true,
      value: originalCreateObjectURL,
    });
  } else {
    delete (URL as unknown as Record<string, unknown>).createObjectURL;
  }
  if (originalRevokeObjectURL) {
    Object.defineProperty(URL, 'revokeObjectURL', {
      configurable: true,
      writable: true,
      value: originalRevokeObjectURL,
    });
  } else {
    delete (URL as unknown as Record<string, unknown>).revokeObjectURL;
  }
});

describe('AuditPage', () => {
  it('lists entries with actor, action chip and resolved labels', async () => {
    apiMock.mockResolvedValue(page([entry()]));
    const { container } = renderPage();

    const row = (await screen.findByText('u-admin')).closest('tr') as HTMLElement;
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/audit?page=0&size=25&purpose=routine_review');
    expect(within(row).getByText('ADMIN')).toBeInTheDocument();
    expect(within(row).getByText('USER_SUSPEND')).toBeInTheDocument();
    expect(within(row).getByText('u-1')).toBeInTheDocument();
    expect(within(row).getByText('spam farm')).toBeInTheDocument();
    // i18n keys are resolved, not leaked raw
    expect(screen.getByRole('columnheader', { name: 'Action' })).toBeInTheDocument();
    expect(container.textContent).not.toMatch(/\b(audit|common)\.[a-z]/);
  });

  it('marks denied actions distinctly', async () => {
    apiMock.mockResolvedValue(page([entry({ action: 'EXPORT_DENIED' })]));
    renderPage();
    const chip = await screen.findByText('EXPORT_DENIED');
    expect(chip.className).toContain('high');
  });

  it('shows the empty state', async () => {
    apiMock.mockResolvedValue(page([]));
    renderPage();
    expect(await screen.findByText('No audit events')).toBeInTheDocument();
    // no filters are set: generic hint, nothing to clear
    expect(screen.getByText('Admin actions will appear here.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Clear filters' })).toBeNull();
  });

  it('stays in the loading state while the request is pending', () => {
    // A pending promise keeps `data` null — the page renders the spinner.
    apiMock.mockImplementation(() => new Promise(() => {}));
    renderPage();
    expect(screen.getByRole('status')).toHaveTextContent('Loading…');
  });

  it('does not send an incomplete actor id to the server', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(page([entry()]));
    renderPage();
    await screen.findByText('u-admin');
    const initialCalls = apiMock.mock.calls.length;

    await user.type(screen.getByLabelText('Actor ID'), 'u-9');
    // the filter only reaches the query once it is a whole UUID
    await waitFor(() => expect(apiMock.mock.calls.length).toBe(initialCalls));
    expect(apiMock).not.toHaveBeenLastCalledWith(expect.stringContaining('actorId'));
    expect(screen.getByText('Enter the full 36-character UUID')).toBeInTheDocument();
    expect(screen.getByText('Invalid actor ID filter')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Export CSV' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Refresh' })).toBeDisabled();
    expect(apiMock).toHaveBeenCalledTimes(initialCalls);

    await user.click(screen.getByRole('button', { name: 'Clear actor ID' }));
    await waitFor(() => expect(screen.getByLabelText('Actor ID')).toHaveValue(''));
    expect(await screen.findByText('u-admin')).toBeInTheDocument();
  });

  it('blocks refresh and CSV export while the date range is invalid', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(page([entry()]));
    exportMock.mockResolvedValue(new Blob(['id,createdAt\r\n'], { type: 'text/csv;charset=utf-8' }));
    renderPage();
    await screen.findByText('u-admin');

    fireEvent.change(screen.getByLabelText('From'), { target: { value: '2026-12-22T12:00' } });
    fireEvent.change(screen.getByLabelText('To'), { target: { value: '2026-12-21T12:00' } });

    expect(await screen.findByRole('alert')).toHaveTextContent('Enter a valid time range.');
    // The previous range's rows must not remain on screen as if they matched.
    expect(screen.getByText('Invalid date range')).toBeInTheDocument();
    expect(screen.queryByText('u-admin')).toBeNull();
    const callsWhileInvalid = apiMock.mock.calls.length;
    expect(screen.getByRole('button', { name: 'Export CSV' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Refresh' })).toBeDisabled();
    await user.click(screen.getByRole('button', { name: 'Export CSV' }));
    await user.click(screen.getByRole('button', { name: 'Refresh' }));
    expect(exportMock).not.toHaveBeenCalled();
    expect(apiMock.mock.calls.length).toBe(callsWhileInvalid);
    await user.click(screen.getByRole('button', { name: 'Clear dates' }));
    expect(await screen.findByText('u-admin')).toBeInTheDocument();
  });

  it('shows a recoverable blocked state when a deep-linked date range is inverted', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(page([entry()]));
    renderPage('/audit?from=2026-12-22T12:00&to=2026-12-21T12:00');
    expect(await screen.findByText('Invalid date range')).toBeInTheDocument();
    expect(screen.queryByText('Loading…')).toBeNull();
    expect(apiMock.mock.calls.some(([p]) => String(p).startsWith('/api/v1/admin/audit?'))).toBe(false);

    await user.click(screen.getByRole('button', { name: 'Clear dates' }));
    expect(await screen.findByText('u-admin')).toBeInTheDocument();
    expect(apiMock).toHaveBeenLastCalledWith('/api/v1/admin/audit?page=0&size=25&purpose=routine_review');
    expect(screen.getByLabelText('From')).toHaveValue('');
    expect(screen.getByLabelText('To')).toHaveValue('');
  });

  it('debounces a complete actor UUID into the query', async () => {
    const user = userEvent.setup();
    const actorId = '9f8e7d6c-5b4a-4321-8fed-0123456789ab';
    apiMock.mockResolvedValue(page([entry()]));
    renderPage();
    await screen.findByText('u-admin');

    await user.type(screen.getByLabelText('Actor ID'), actorId);
    await waitFor(
      () =>
        expect(apiMock).toHaveBeenLastCalledWith(
          `/api/v1/admin/audit?actorId=${actorId}&page=0&size=25&purpose=routine_review`,
        ),
      { timeout: 2000 },
    );
  });

  it('clears filters from the empty state', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(page([]));
    renderPage();
    await screen.findByText('No audit events');

    await user.type(screen.getByLabelText('Action'), 'EXPORT');
    await waitFor(
      () =>
        expect(apiMock).toHaveBeenLastCalledWith(
          '/api/v1/admin/audit?action=EXPORT&page=0&size=25&purpose=routine_review',
        ),
      { timeout: 2000 },
    );
    // filters are active, so the empty state says so instead of "no data"
    expect(await screen.findByText('No results match the current filters.')).toBeInTheDocument();

    await user.click(await screen.findByRole('button', { name: 'Clear filters' }));
    await waitFor(
      () =>
        expect(apiMock).toHaveBeenLastCalledWith('/api/v1/admin/audit?page=0&size=25&purpose=routine_review'),
      { timeout: 2000 },
    );
  });

  it('uses dedicated hint and wrappable time cell classes for narrow cards', async () => {
    apiMock.mockResolvedValue(page([entry()]));
    const { container } = renderPage();
    await screen.findByText('u-admin');

    const hint = container.querySelector('#audit-actor-hint');
    expect(hint).toHaveClass('filter-field-hint');
    const timeCell = container.querySelector('tbody td.col-time') as HTMLElement | null;
    expect(timeCell).not.toBeNull();
    expect(timeCell?.style.whiteSpace).toBe('');
  });

  it('resets to page=0 atomically when filter changes from page > 0 without fetching page=1 (WD-20)', async () => {
    const user = userEvent.setup();
    apiMock.mockImplementation((path: string) => {
      const p = new URLSearchParams(path.split('?')[1] || '');
      const pageNum = Number(p.get('page') || 0);
      return Promise.resolve({ items: [entry()], page: pageNum, size: 25, total: 50, hasMore: pageNum === 0 });
    });
    renderPage();

    await screen.findByText('u-admin');
    await user.click(screen.getByRole('button', { name: 'Next' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/audit?page=1&size=25&purpose=routine_review'),
    );

    await user.type(screen.getByLabelText('Action'), 'EXPORT');
    await waitFor(
      () =>
        expect(apiMock).toHaveBeenLastCalledWith(
          '/api/v1/admin/audit?action=EXPORT&page=0&size=25&purpose=routine_review',
        ),
      { timeout: 2000 },
    );

    const calledPaths = apiMock.mock.calls.map((c) => c[0]);
    expect(calledPaths).not.toContain('/api/v1/admin/audit?action=EXPORT&page=1&size=25&purpose=routine_review');
  });

  it('keeps loaded rows visible with an inline retry banner when a refresh fails', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValueOnce(page([entry()]));
    renderPage();
    expect(await screen.findByText('u-admin')).toBeInTheDocument();

    apiMock.mockRejectedValueOnce(new ApiException(500, 'X', 'boom'));
    await user.click(screen.getByRole('button', { name: 'Refresh' }));

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('NexaChat could not complete the request. Try again in a moment.');
    // The rows the operator was reading stay in place instead of being
    // swapped for the full error block.
    expect(screen.getByText('u-admin')).toBeInTheDocument();
    expect(screen.queryByText('Something went wrong')).not.toBeInTheDocument();

    apiMock.mockResolvedValueOnce(page([entry({ id: 2, actorId: 'u-moderator' })]));
    await user.click(within(alert).getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText('u-moderator')).toBeInTheDocument();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });

  it('defaults to admin audit and switches to user history with a prefilled UUID', async () => {
    const user = userEvent.setup();
    const targetId = '9f8e7d6c-5b4a-4321-8fed-0123456789ab';
    apiMock.mockResolvedValue(page([entry()]));
    renderPage();
    await screen.findByText('u-admin');

    const auditTab = screen.getByRole('tab', { name: 'Admin audit' });
    const historyTab = screen.getByRole('tab', { name: 'User history' });
    expect(auditTab).toHaveAttribute('aria-selected', 'true');
    expect(historyTab).toHaveAttribute('aria-selected', 'false');
    expect(screen.getByRole('tabpanel', { name: 'Admin audit' })).toBeInTheDocument();

    await user.type(screen.getByLabelText('Target'), targetId);
    await user.click(historyTab);
    expect(historyTab).toHaveAttribute('aria-selected', 'true');
    expect(screen.getByRole('tabpanel', { name: 'User history' })).toBeInTheDocument();
    expect(screen.getByText('u-admin')).not.toBeVisible();
    expect(screen.getByRole('heading', { name: 'User history' })).toBeInTheDocument();
    expect(screen.getByLabelText('User ID')).toHaveValue(targetId);
    // Viewing history still requires a purpose and an explicit start.
    expect(apiMock.mock.calls.some(([path]) => String(path).includes('/activity'))).toBe(false);
    expect(screen.getByRole('button', { name: 'Start' })).toBeDisabled();

    // Arrow keys move between tabs and the audit table returns.
    historyTab.focus();
    await user.keyboard('{ArrowLeft}');
    expect(auditTab).toHaveAttribute('aria-selected', 'true');
    expect(auditTab).toHaveFocus();
    expect(await screen.findByText('u-admin')).toBeInTheDocument();
  });

  it('sends target type and time range filters and renders the actor IP column', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(page([entry()]));
    const { container } = renderPage();
    await screen.findByText('u-admin');

    expect(screen.getByRole('columnheader', { name: 'IP' })).toBeInTheDocument();
    expect(screen.getByText('203.0.113.7')).toBeInTheDocument();

    await user.selectOptions(screen.getByLabelText('Target type'), 'USER');
    await waitFor(() =>
      expect(apiMock).toHaveBeenLastCalledWith(
        '/api/v1/admin/audit?targetType=USER&page=0&size=25&purpose=routine_review',
      ),
    );

    const fromInput = screen.getByLabelText('From');
    await user.type(fromInput, '2026-11-17T08:00');
    const expectedIso = new Date('2026-11-17T08:00').toISOString();
    await waitFor(() =>
      expect(apiMock).toHaveBeenLastCalledWith(
        `/api/v1/admin/audit?targetType=USER&from=${encodeURIComponent(expectedIso)}&page=0&size=25&purpose=routine_review`,
      ),
    );
    expect(container.querySelector('td.mono.micro-copy')).not.toBeNull();
  });

  it('does not prefill user history with a non-UUID target filter', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(page([entry()]));
    renderPage();
    await screen.findByText('u-admin');

    await user.type(screen.getByLabelText('Target'), 'not-a-uuid');
    await user.click(screen.getByRole('tab', { name: 'User history' }));
    expect(screen.getByLabelText('User ID')).toHaveValue('');
  });

  it('filters by actor IP and renders the actor display name when available', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(page([entry({ actorName: 'Root Admin', ip: '198.51.100.9' })]));
    renderPage();

    await screen.findByText('Root Admin');
    expect(screen.getByText('u-admin')).toBeInTheDocument();
    await user.type(screen.getByLabelText('Actor IP'), '198.51.100.9');
    await waitFor(
      () =>
        expect(apiMock).toHaveBeenLastCalledWith(
          '/api/v1/admin/audit?ip=198.51.100.9&page=0&size=25&purpose=routine_review',
        ),
      { timeout: 2000 },
    );
  });

  it('quick-picks the real role-change action and the expanded target types', async () => {
    const user = userEvent.setup();
    apiMock.mockResolvedValue(page([entry()]));
    renderPage();
    await screen.findByText('u-admin');

    await user.selectOptions(screen.getByLabelText('Quick action'), 'USER_CHANGE_ROLE');
    await waitFor(() =>
      expect(apiMock).toHaveBeenLastCalledWith(
        '/api/v1/admin/audit?action=USER_CHANGE_ROLE&page=0&size=25&purpose=routine_review',
      ),
    );
    const presetValues = Array.from(
      (screen.getByLabelText('Quick action') as HTMLSelectElement).options,
    ).map((option) => option.value);
    expect(presetValues).toContain('USER_CHANGE_ROLE');
    expect(presetValues).not.toContain('USER_ROLE_CHANGE');
    expect(presetValues).toContain('SAFETY_REPORT_ASSIGN');
    expect(presetValues).toContain('USER_SESSION_REVOKE');
    expect(presetValues).toContain('AUDIT_EXPORT');
    expect(presetValues).toContain('USER_DEVICES_VIEW');
    expect(presetValues).toContain('USER_DEVICE_REVOKE');
    expect(presetValues).toContain('CONTENT_SAFETY_RESCAN');
    expect(presetValues).toContain('ADMIN_OPS_ALERT_PIPELINE_UPDATE');
    expect(presetValues).toContain('ADMIN_OPS_ALERT_PIPELINE_RESET');
    expect(presetValues).toContain('ADMIN_OPS_RELEASE_EXPECTATION_UPDATE');
    expect(presetValues).toContain('ADMIN_OPS_RELEASE_EXPECTATION_RESET');
    expect(presetValues).toContain('AUDIT_READ');
    expect(presetValues).toContain('AUDIT_EXPORT_REQUEST');
    expect(presetValues).toContain('ALERT_ASSIGN');
    expect(presetValues).toContain('MFA_TOTP_SETUP');
    expect(presetValues).toContain('MFA_TOTP_CONFIRM');
    expect(presetValues).toContain('MFA_TOTP_DISABLE');
    expect(presetValues).toContain('RETENTION_PREVIEW');
    expect(presetValues).toContain('RETENTION_STATUS_VIEW');

    const targetValues = Array.from(
      (screen.getByLabelText('Target type') as HTMLSelectElement).options,
    ).map((option) => option.value);
    expect(targetValues).toContain('E2EE_SETTINGS');
    expect(targetValues).toContain('SOCIAL_SETTINGS');
    expect(targetValues).toContain('ALERT_RULE');
    expect(targetValues).toContain('AUDIT');
    expect(targetValues).toContain('ADMIN_RUNTIME_SETTINGS');
    expect(targetValues).toContain('RETENTION');
  });

  it('exports CSV with current filters (no page/size) and triggers an authenticated download', async () => {
    const user = userEvent.setup();
    const blob = new Blob(['id,createdAt\r\n'], { type: 'text/csv;charset=utf-8' });
    exportMock.mockResolvedValue(blob);
    apiMock.mockResolvedValue(page([entry()]));
    renderPage();
    await screen.findByText('u-admin');

    await user.selectOptions(screen.getByLabelText('Target type'), 'USER');
    await user.type(screen.getByLabelText('Action'), 'AUDIT_EXPORT');
    await waitFor(() =>
      expect(apiMock).toHaveBeenLastCalledWith(
        '/api/v1/admin/audit?action=AUDIT_EXPORT&targetType=USER&page=0&size=25&purpose=routine_review',
      ),
      { timeout: 2000 },
    );

    await user.click(screen.getByRole('button', { name: 'Export CSV' }));

    await waitFor(() => expect(exportMock).toHaveBeenCalledTimes(1));
    const filters = exportMock.mock.calls[0][0] as URLSearchParams;
    expect(filters.toString()).toBe('action=AUDIT_EXPORT&targetType=USER&purpose=routine_review');
    expect(filters.has('page')).toBe(false);
    expect(filters.has('size')).toBe(false);
    expect(filters.toString()).not.toContain('token');
    await waitFor(() => expect(createObjectURLMock).toHaveBeenCalledWith(blob));
    expect(revokeObjectURLMock).toHaveBeenCalledWith('blob:https://admin.test/audit-export');
    expect(anchorClicks).toBe(1);
    expect(clickedHref).toBe('blob:https://admin.test/audit-export');
    expect(clickedDownload).toMatch(/^admin-audit-\d{8}T\d{6}Z\.csv$/);
  });

  it('exports the raw filter controls immediately, before the list debounce catches up', async () => {
    const user = userEvent.setup();
    exportMock.mockResolvedValue(new Blob(['id,createdAt\r\n'], { type: 'text/csv' }));
    apiMock.mockResolvedValue(page([entry()]));
    renderPage();
    await screen.findByText('u-admin');

    const ipInput = screen.getByLabelText('Actor IP');
    await user.type(ipInput, '198.51.100.9');
    await waitFor(
      () => expect(apiMock).toHaveBeenLastCalledWith(
        '/api/v1/admin/audit?ip=198.51.100.9&page=0&size=25&purpose=routine_review',
      ),
      { timeout: 2000 },
    );
    await user.clear(ipInput);
    await user.click(screen.getByRole('button', { name: 'Export CSV' }));

    await waitFor(() => expect(exportMock).toHaveBeenCalledTimes(1));
    const filters = exportMock.mock.calls[0][0] as URLSearchParams;
    expect(filters.has('ip')).toBe(false);
  });

  it('hides CSV export from moderators because the endpoint requires ADMIN', async () => {
    sessionStorage.setItem('admin.accessToken', 'tok');
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ userId: 'mod-1', role: 'MODERATOR', displayName: 'Mod' });
      }
      return Promise.resolve(page([entry()]));
    });
    render(
      <MemoryRouter>
        <I18nProvider>
          <SessionProvider>
            <AuditPage />
          </SessionProvider>
        </I18nProvider>
      </MemoryRouter>,
    );
    expect(await screen.findByText('u-admin')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Export CSV' })).toBeNull();
  });

  it('shows busy state while exporting and a localized error when the export fails', async () => {
    const user = userEvent.setup();
    let rejectExport!: (error: unknown) => void;
    exportMock.mockImplementation(() => new Promise((_resolve, reject) => {
      rejectExport = reject;
    }));
    apiMock.mockResolvedValue(page([entry()]));
    renderPage();
    await screen.findByText('u-admin');

    await user.click(screen.getByRole('button', { name: 'Export CSV' }));
    const busy = await screen.findByRole('button', { name: 'Exporting…' });
    expect(busy).toBeDisabled();
    expect(busy).toHaveAttribute('aria-busy', 'true');
    await user.click(busy);
    expect(exportMock).toHaveBeenCalledTimes(1);

    rejectExport(new ApiException(403, 'NOT_ADMIN', 'Admin role required'));
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent(
      'You do not have permission for this action. Contact an administrator if you need access.',
    );
    expect(screen.getByRole('button', { name: 'Export CSV' })).toBeEnabled();
    expect(createObjectURLMock).not.toHaveBeenCalled();
    expect(anchorClicks).toBe(0);
  });

  it('hides the ADMIN-only user history tab from moderators', async () => {
    sessionStorage.setItem('admin.accessToken', 'tok');
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') {
        return Promise.resolve({ userId: 'mod-1', role: 'MODERATOR', displayName: 'Mod' });
      }
      return Promise.resolve(page([entry()]));
    });
    render(
      <MemoryRouter>
        <I18nProvider>
          <SessionProvider>
            <AuditPage />
          </SessionProvider>
        </I18nProvider>
      </MemoryRouter>,
    );
    expect(await screen.findByText('u-admin')).toBeInTheDocument();
    expect(screen.queryByRole('tab', { name: 'User history' })).toBeNull();
    expect(screen.queryByRole('tabpanel', { name: 'User history' })).toBeNull();
  });
});

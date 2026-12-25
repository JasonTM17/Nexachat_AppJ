import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, useLocation } from 'react-router-dom';
import AuditPage from '../../src/pages/AuditPage';
import { I18nProvider } from '../../src/i18n';
import { SessionProvider } from '../../src/auth';
import { ApiException, type AuditEntry, type AuditSavedView, type Page } from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn(), exportAuditCsv: vi.fn() };
});

import { api, exportAuditCsv } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;
const exportMock = exportAuditCsv as ReturnType<typeof vi.fn>;
const adminMe = { userId: 'me-admin', role: 'ADMIN', displayName: 'Root' };
const modMe = { userId: 'mod-1', role: 'MODERATOR', displayName: 'Mod' };
const ACTOR_ID = '11111111-1111-4111-8111-111111111111';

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

const pageOf = (items: AuditEntry[], over: Partial<Page<AuditEntry>> = {}) => ({
  items,
  page: 0,
  size: 25,
  total: items.length,
  hasMore: false,
  ...over,
});

const view = (over: Record<string, unknown> = {}): AuditSavedView => ({
  id: 'v1',
  userId: 'me-admin',
  name: 'Suspicious',
  filters: {
    action: 'USER_SUSPEND',
    targetType: 'USER',
    actorId: ACTOR_ID,
    from: '2026-11-17T08:00:00.000Z',
    to: '2026-11-17T09:00:00.000Z',
  },
  createdAt: '2026-11-17T08:00:00Z',
  updatedAt: '2026-11-17T08:00:00Z',
  ...over,
}) as AuditSavedView;

const job = (over: Record<string, unknown> = {}) => ({
  id: 'exp1',
  requestedBy: 'me-admin',
  filters: {},
  purpose: 'routine_review',
  status: 'READY',
  rowCount: 10,
  totalRows: 10,
  processedRows: 10,
  maxRows: 5000,
  byteSize: 123,
  error: null,
  createdAt: '2026-11-17T08:00:00Z',
  startedAt: '2026-11-17T08:00:01Z',
  finishedAt: '2026-11-17T08:00:02Z',
  expiresAt: '2026-11-18T08:00:00Z',
  ...over,
});

function LocationProbe() {
  const location = useLocation();
  return <span data-testid="location">{location.pathname + location.search}</span>;
}

function renderAudit(entryUrl = '/audit') {
  sessionStorage.setItem('admin.accessToken', 'tok');
  return render(
    <I18nProvider>
      <MemoryRouter initialEntries={[entryUrl]}>
        <SessionProvider>
          <AuditPage />
          <LocationProbe />
        </SessionProvider>
      </MemoryRouter>
    </I18nProvider>,
  );
}

const currentLocation = () => screen.getByTestId('location').textContent;

let anchorClickMock: ReturnType<typeof vi.spyOn>;
let createObjectURLMock: ReturnType<typeof vi.fn>;
let revokeObjectURLMock: ReturnType<typeof vi.fn>;
let clickedDownload = '';
const originalCreateObjectURL = URL.createObjectURL;
const originalRevokeObjectURL = URL.revokeObjectURL;

beforeEach(() => {
  apiMock.mockReset();
  exportMock.mockReset();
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

describe('AuditPage compliance UI', () => {
  const baseStub = (extra: (path: string, opts?: { method?: string; body?: unknown }) => Promise<unknown> | undefined) =>
    apiMock.mockImplementation((path: string, opts?: { method?: string; body?: unknown }) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(adminMe);
      if (path.startsWith('/api/v1/admin/audit?')) return Promise.resolve(pageOf([entry()]));
      const handled = extra(path, opts);
      if (handled) return handled;
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });

  it('edits the URL-backed purpose and includes it in list and export queries', async () => {
    const user = userEvent.setup();
    baseStub(() => undefined);
    renderAudit();
    await screen.findByText('u-admin');
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/audit?page=0&size=25&purpose=routine_review');
    expect(screen.getByLabelText('Purpose')).toHaveValue('routine_review');

    await user.clear(screen.getByLabelText('Purpose'));
    await user.type(screen.getByLabelText('Purpose'), 'incident_42');
    await waitFor(
      () => expect(apiMock).toHaveBeenLastCalledWith('/api/v1/admin/audit?page=0&size=25&purpose=incident_42'),
      { timeout: 2000 },
    );
    expect(currentLocation()).toBe('/audit?purpose=incident_42');

    exportMock.mockResolvedValue(new Blob(['id']));
    await user.click(screen.getByRole('button', { name: 'Export CSV' }));
    await waitFor(() => expect(exportMock).toHaveBeenCalledTimes(1));
    const filters = exportMock.mock.calls[0][0] as URLSearchParams;
    expect(filters.get('purpose')).toBe('incident_42');
  });

  it('paginates with nextCursor and returns to the first page with previous', async () => {
    const user = userEvent.setup();
    let cursorCalls = 0;
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(adminMe);
      if (path === '/api/v1/admin/audit?page=0&size=25&purpose=routine_review') {
        return Promise.resolve({
          ...pageOf([entry({ id: 1 })], { total: 60, hasMore: true }),
          nextCursor: 'djE6MTA',
          nextAfterId: 10,
        });
      }
      if (path === '/api/v1/admin/audit?cursor=djE6MTA&size=25&purpose=routine_review') {
        cursorCalls += 1;
        return Promise.resolve({
          ...pageOf([entry({ id: 2, action: 'ALERT_UPDATE' })], { total: 60, hasMore: false }),
          nextCursor: null,
          nextAfterId: null,
        });
      }
      if (path.startsWith('/api/v1/admin/audit/views')) return Promise.resolve([]);
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderAudit();
    await screen.findByRole('cell', { name: 'USER_SUSPEND' });

    const next = screen.getByRole('button', { name: 'Next' });
    const prev = screen.getByRole('button', { name: 'Previous' });
    expect(prev).toBeDisabled();
    expect(next).toBeEnabled();

    await user.click(next);
    await waitFor(() => expect(cursorCalls).toBe(1));
    expect(await screen.findByRole('cell', { name: 'ALERT_UPDATE' })).toBeInTheDocument();
    expect(screen.getByText('Cursor page 2')).toBeInTheDocument();
    expect(currentLocation()).toBe('/audit?cursor=djE6MTA');

    await user.click(screen.getByRole('button', { name: 'Previous' }));
    await waitFor(() => expect(screen.getByRole('cell', { name: 'USER_SUSPEND' })).toBeInTheDocument());
    expect(screen.getByText('1 / 3')).toBeInTheDocument();
    expect(currentLocation()).toBe('/audit');
  });

  it('drops a malformed or oversized cursor deep link and starts from the first page', async () => {
    const user = userEvent.setup();
    baseStub(() => undefined);
    renderAudit('/audit?cursor=not-a-cursor');
    expect(await screen.findByRole('cell', { name: 'USER_SUSPEND' })).toBeInTheDocument();
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/audit?page=0&size=25&purpose=routine_review');
    expect(apiMock.mock.calls.some(([p]) => String(p).includes('cursor='))).toBe(false);
    expect(currentLocation()).toBe('/audit');
    expect(screen.getByRole('status')).toHaveTextContent(
      'That page link was invalid, so the audit log started from the first page.',
    );
    await user.click(screen.getByRole('button', { name: 'Close' }));
    expect(screen.queryByText(/That page link was invalid/)).toBeNull();
  });

  it('rejects an oversized cursor deep link instead of sending it to the server', async () => {
    baseStub(() => undefined);
    renderAudit(`/audit?cursor=${'A'.repeat(180)}`);
    expect(await screen.findByRole('cell', { name: 'USER_SUSPEND' })).toBeInTheDocument();
    expect(apiMock.mock.calls.some(([p]) => String(p).includes('cursor='))).toBe(false);
    expect(currentLocation()).toBe('/audit');
  });

  it('offers a first-page reset when the server rejects a cursor page', async () => {
    const user = userEvent.setup();
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(adminMe);
      if (path.startsWith('/api/v1/admin/audit?cursor=')) {
        return Promise.reject(new ApiException(400, 'VALIDATION_FAILED', 'Invalid cursor'));
      }
      if (path.startsWith('/api/v1/admin/audit?')) return Promise.resolve(pageOf([entry()]));
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderAudit('/audit?cursor=djE6NDI');
    expect(await screen.findByText('Something went wrong')).toBeInTheDocument();
    const reset = screen.getByRole('button', { name: 'Start from first page' });
    await user.click(reset);
    expect(await screen.findByRole('cell', { name: 'USER_SUSPEND' })).toBeInTheDocument();
    expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/audit?page=0&size=25&purpose=routine_review');
    expect(currentLocation()).toBe('/audit');
  });

  it('applies, saves, updates and deletes saved views and handles 409 conflicts', async () => {
    const user = userEvent.setup();
    let views = [view()];
    let saveCalls = 0;
    let rejectConflict = true;
    baseStub((path, opts) => {
      if (path === '/api/v1/admin/audit/views' && !opts?.method) {
        return Promise.resolve(views);
      }
      if (path === '/api/v1/admin/audit/views' && opts?.method === 'POST') {
        saveCalls += 1;
        if (rejectConflict) {
          rejectConflict = false;
          return Promise.reject(new ApiException(409, 'CONFLICT', 'duplicate'));
        }
        const body = opts.body as { name: string; filters: Record<string, unknown> };
        const created = view({ id: 'v2', name: body.name, filters: body.filters });
        views = [created, ...views];
        return Promise.resolve(created);
      }
      if (path === '/api/v1/admin/audit/views/v1' && opts?.method === 'PUT') {
        const body = opts.body as { name: string; filters: Record<string, unknown> };
        views = views.map((v) => (v.id === 'v1' ? { ...v, name: body.name, filters: body.filters } : v));
        return Promise.resolve(views.find((v) => v.id === 'v1'));
      }
      if (path === '/api/v1/admin/audit/views/v1' && opts?.method === 'DELETE') {
        views = views.filter((v) => v.id !== 'v1');
        return Promise.resolve(undefined);
      }
      return undefined;
    });
    renderAudit();
    await screen.findByText('u-admin');

    await user.click(screen.getByText('Saved views'));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/audit/views'),
    );
    await user.selectOptions(await screen.findByLabelText('Saved view'), 'v1');
    await user.click(screen.getByRole('button', { name: 'Apply' }));
    await waitFor(() =>
      expect(currentLocation()).toContain('action=USER_SUSPEND'),
    );
    expect(currentLocation()).toContain(`actor=${ACTOR_ID}`);
    expect(currentLocation()).toContain('targetType=USER');
    expect(currentLocation()).toContain('from=2026-11-17T');
    await waitFor(() =>
      expect(apiMock).toHaveBeenLastCalledWith(
        expect.stringContaining('/api/v1/admin/audit?actorId='),
      ),
    );

    const nameInput = screen.getByLabelText('View name');
    await user.clear(nameInput);
    await user.type(nameInput, 'My view');
    await user.click(screen.getByRole('button', { name: 'Save current filters' }));
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'A saved view with this name already exists.',
    );
    expect(saveCalls).toBe(1);

    await user.click(screen.getByRole('button', { name: 'Save current filters' }));
    await waitFor(() => expect(saveCalls).toBe(2));
    const postCall = apiMock.mock.calls.find(
      ([p, o]) => p === '/api/v1/admin/audit/views' && o?.method === 'POST',
    );
    expect(postCall?.[1]?.body).toEqual({
      name: 'My view',
      filters: {
        actorId: ACTOR_ID,
        action: 'USER_SUSPEND',
        targetType: 'USER',
        from: '2026-11-17T08:00:00.000Z',
        to: '2026-11-17T09:00:00.000Z',
      },
    });
    expect(await screen.findByText('View saved.')).toBeInTheDocument();

    await user.selectOptions(screen.getByLabelText('Saved view'), 'v1');
    await waitFor(() => expect(screen.getByLabelText('View name')).toHaveValue('Suspicious'));
    await user.click(screen.getByRole('button', { name: 'Update' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/audit/views/v1', {
        method: 'PUT',
        body: {
          name: 'Suspicious',
          filters: {
            actorId: ACTOR_ID,
            action: 'USER_SUSPEND',
            targetType: 'USER',
            from: '2026-11-17T08:00:00.000Z',
            to: '2026-11-17T09:00:00.000Z',
          },
        },
      }),
    );
    expect(await screen.findByText('View updated.')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Delete' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Delete saved view' });
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/audit/views/v1', { method: 'DELETE' }),
    );
    expect(await screen.findByText('View deleted.')).toBeInTheDocument();
  });

  it('creates, lists and downloads async exports for admins only', async () => {
    const user = userEvent.setup();
    let jobs = [
      job(),
      job({ id: 'exp2', status: 'FAILED', error: 'boom', rowCount: 0, totalRows: 0, processedRows: 0 }),
      job({ id: 'exp3', status: 'RUNNING', rowCount: 0, totalRows: 50, processedRows: 10 }),
    ];
    let listCalls = 0;
    baseStub((path, opts) => {
      if (path === '/api/v1/admin/audit/exports' && !opts?.method) {
        listCalls += 1;
        return Promise.resolve(jobs);
      }
      if (path === '/api/v1/admin/audit/exports' && opts?.method === 'POST') {
        const created = job({ id: 'exp-new', status: 'QUEUED', rowCount: 0, totalRows: 0, processedRows: 0 });
        jobs = [created, ...jobs];
        return Promise.resolve(created);
      }
      if (path === '/api/v1/admin/audit/exports/exp1/download') {
        return Promise.resolve(new Blob(['id,createdAt\r\n'], { type: 'text/csv' }));
      }
      return undefined;
    });
    renderAudit('/audit?targetType=USER');
    await screen.findByText('u-admin');
    expect(apiMock).not.toHaveBeenCalledWith('/api/v1/admin/audit/exports');

    await user.click(screen.getByText('Async exports'));
    await waitFor(() => expect(listCalls).toBe(1));
    expect(await screen.findByText('Running')).toBeInTheDocument();
    expect(screen.getByText('Ready')).toBeInTheDocument();
    expect(screen.getByText('Failed')).toBeInTheDocument();
    expect(screen.getByText('boom')).toBeInTheDocument();
    expect(screen.getByText(/10 \/ 50 rows \(max 5,000\)/)).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'New export' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/audit/exports', {
        method: 'POST',
        body: { purpose: 'routine_review', targetType: 'USER' },
      }),
    );
    expect(await screen.findByText('Export queued.')).toBeInTheDocument();
    expect(await screen.findByText('Queued')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Refresh exports' }));
    await waitFor(() => expect(listCalls).toBe(2));

    await user.click(screen.getByRole('button', { name: 'Download CSV' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/audit/exports/exp1/download', { asBlob: true }),
    );
    expect(createObjectURLMock).toHaveBeenCalledTimes(1);
    expect(clickedDownload).toBe('admin-audit-export-exp1.csv');
    expect(revokeObjectURLMock).toHaveBeenCalled();
  });

  it('hides async exports and governance from moderators', async () => {
    apiMock.mockImplementation((path: string) => {
      if (path === '/api/v1/admin/me') return Promise.resolve(modMe);
      if (path.startsWith('/api/v1/admin/audit?')) return Promise.resolve(pageOf([entry()]));
      if (path === '/api/v1/admin/audit/views') return Promise.resolve([]);
      return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
    });
    renderAudit('/audit');
    await screen.findByText('u-admin');
    expect(screen.queryByText('Async exports')).toBeNull();
    expect(screen.queryByText('Governance & archive')).toBeNull();
    expect(screen.getByText('Saved views')).toBeInTheDocument();
  });

  it('recovers failed saved-view and governance loads with retry', async () => {
    const user = userEvent.setup();
    let viewLoads = 0;
    let policyLoads = 0;
    let batchLoads = 0;
    baseStub((path, opts) => {
      if (path === '/api/v1/admin/audit/views' && !opts?.method) {
        viewLoads += 1;
        return viewLoads === 1
          ? Promise.reject(new ApiException(503, 'UNAVAILABLE', 'down'))
          : Promise.resolve([view()]);
      }
      if (path === '/api/v1/admin/audit/governance' && !opts?.method) {
        policyLoads += 1;
        return policyLoads === 1
          ? Promise.reject(new ApiException(503, 'UNAVAILABLE', 'down'))
          : Promise.resolve({
              retentionDays: 365,
              archiveEnabled: true,
              archiveAfterDays: 30,
              revision: 2,
              updatedBy: 'me-admin',
              updatedAt: '2026-11-17T08:00:00Z',
            });
      }
      if (path === '/api/v1/admin/audit/archive/batches?limit=25') {
        batchLoads += 1;
        return batchLoads === 1
          ? Promise.reject(new ApiException(503, 'UNAVAILABLE', 'down'))
          : Promise.resolve([
              {
                id: 'batch-1',
                requestedBy: 'me-admin',
                fromId: 1,
                toId: 50,
                rowCount: 50,
                manifestHash: 'abcdef1234567890abcdef1234567890',
                createdAt: '2026-11-17T08:00:00Z',
                expiresAt: null,
              },
            ]);
      }
      return undefined;
    });
    renderAudit();
    await screen.findByText('u-admin');

    const viewsPanel = screen.getByText('Saved views').closest('details') as HTMLElement;
    await user.click(screen.getByText('Saved views'));
    expect(await within(viewsPanel).findByRole('alert')).toHaveTextContent(
      'NexaChat could not complete the request',
    );
    await user.click(within(viewsPanel).getByRole('button', { name: 'Retry' }));
    await waitFor(() => expect(viewLoads).toBe(2));
    expect(await within(viewsPanel).findByLabelText('Saved view')).toBeInTheDocument();
    expect(within(viewsPanel).getByRole('option', { name: 'Suspicious' })).toBeInTheDocument();

    const govPanel = screen.getByText('Governance & archive').closest('details') as HTMLElement;
    await user.click(screen.getByText('Governance & archive'));
    await waitFor(() => expect(policyLoads).toBe(1));
    await waitFor(() => expect(batchLoads).toBe(1));
    await waitFor(() => expect(within(govPanel).getAllByRole('alert')).toHaveLength(2));
    await user.click(within(govPanel).getAllByRole('button', { name: 'Retry' })[0]);
    expect(await within(govPanel).findByRole('heading', { name: 'Retention policy' })).toBeInTheDocument();
    await waitFor(() => expect(policyLoads).toBe(2));
    await user.click(within(govPanel).getByRole('button', { name: 'Retry' }));
    await waitFor(() => expect(batchLoads).toBe(2));
    expect((await within(govPanel).findAllByText('abcdef1234567890…')).length).toBeGreaterThanOrEqual(1);
  });

  it('edits governance with revision guard and reloads on conflict, archives and verifies chain', async () => {
    const user = userEvent.setup();
    let policy = {
      retentionDays: 365,
      archiveEnabled: true,
      archiveAfterDays: 30,
      revision: 2,
      updatedBy: 'me-admin',
      updatedAt: '2026-11-17T08:00:00Z',
    };
    let policyGets = 0;
    let conflict = false;
    let chainValid = true;
    let batches = [
      { id: 'batch-1', requestedBy: 'me-admin', fromId: 1, toId: 50, rowCount: 50, manifestHash: 'abcdef1234567890abcdef1234567890', createdAt: '2026-11-17T08:00:00Z', expiresAt: null },
    ];
    let batchGets = 0;
    const chainCalls: string[] = [];
    baseStub((path, opts) => {
      if (path === '/api/v1/admin/audit/governance' && !opts?.method) {
        policyGets += 1;
        return Promise.resolve(policy);
      }
      if (path === '/api/v1/admin/audit/governance' && opts?.method === 'PUT') {
        if (conflict) return Promise.reject(new ApiException(409, 'CONFLICT', 'stale'));
        const body = opts.body as { retentionDays: number; archiveEnabled: boolean; archiveAfterDays: number; expectedRevision: number; reason: string };
        expect(body.expectedRevision).toBe(policy.revision);
        expect(body.reason).toBe('annual policy');
        policy = { ...policy, retentionDays: body.retentionDays, archiveEnabled: body.archiveEnabled, archiveAfterDays: body.archiveAfterDays, revision: policy.revision + 1 };
        return Promise.resolve(policy);
      }
      if (path === '/api/v1/admin/audit/archive/batches?limit=25') {
        batchGets += 1;
        return Promise.resolve(batches);
      }
      if (path === '/api/v1/admin/audit/archive/preview' && opts?.method === 'POST') {
        return Promise.resolve({
          archiveAfterDays: 30,
          cutoff: '2026-10-18T08:00:00Z',
          eligibleRows: 12,
          minId: 1,
          maxId: 12,
          oldestCreatedAt: '2025-01-01T00:00:00Z',
          newestCreatedAt: '2026-01-01T00:00:00Z',
          archiveEnabled: true,
          maxRowsPerBatch: 5000,
          sourceRetentionNote: 'immutable snapshots',
        });
      }
      if (path === '/api/v1/admin/audit/archive' && opts?.method === 'POST') {
        batches = [...batches, { ...batches[0], id: 'batch-2', rowCount: 100 }];
        return Promise.resolve({
          batchId: 'batch-2',
          rowCount: 100,
          fromId: 1,
          toId: 100,
          manifestHash: 'hash',
          createdAt: '2026-11-17T09:00:00Z',
          note: 'snapshot stored',
        });
      }
      if (path.startsWith('/api/v1/admin/audit/chain/verify?')) {
        chainCalls.push(path);
        return Promise.resolve(chainValid
          ? { valid: true, checked: 50, fromId: 1, toId: 50, breakId: null, reason: null }
          : { valid: false, checked: 50, fromId: 1, toId: 50, breakId: 7, reason: 'hash mismatch' });
      }
      return undefined;
    });
    renderAudit();
    await screen.findByText('u-admin');
    await user.click(screen.getByText('Governance & archive'));
    await waitFor(() => expect(policyGets).toBe(1));
    await waitFor(() => expect(batchGets).toBe(1));

    const policySection = (await screen.findByRole('heading', { name: 'Retention policy' })).closest('.audit-gov-section') as HTMLElement;
    expect(within(policySection).getByLabelText('Retention days')).toHaveValue(365);
    expect(within(policySection).getByLabelText('Archive after days')).toHaveValue(30);
    expect(within(policySection).getByText(/Revision 2/)).toBeInTheDocument();
    await user.clear(within(policySection).getByLabelText('Retention days'));
    await user.type(within(policySection).getByLabelText('Retention days'), '200');
    await user.clear(within(policySection).getByLabelText('Archive after days'));
    await user.type(within(policySection).getByLabelText('Archive after days'), '20');
    await user.click(within(policySection).getByRole('button', { name: 'Save' }));
    expect(await within(policySection).findByRole('alert')).toHaveTextContent('A reason is required');
    await user.type(within(policySection).getByLabelText('Reason'), 'annual policy');
    await user.click(within(policySection).getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/audit/governance', {
        method: 'PUT',
        body: {
          retentionDays: 200,
          archiveEnabled: true,
          archiveAfterDays: 20,
          expectedRevision: 2,
          reason: 'annual policy',
        },
      }),
    );
    expect(await within(policySection).findByText('Policy saved.')).toBeInTheDocument();
    expect(within(policySection).getByText(/Revision 3/)).toBeInTheDocument();

    conflict = true;
    await user.type(within(policySection).getByLabelText('Reason'), 'another change');
    await user.click(within(policySection).getByRole('button', { name: 'Save' }));
    expect(await within(policySection).findByRole('alert')).toHaveTextContent(
      'Policy changed elsewhere. Reloaded the latest values; review and try again.',
    );
    await waitFor(() => expect(policyGets).toBe(2));

    const archiveSection = screen.getByRole('heading', { name: 'Archive snapshots' }).closest('.audit-gov-section') as HTMLElement;
    await user.click(within(archiveSection).getByRole('button', { name: 'Preview archive' }));
    expect(await within(archiveSection).findByRole('alert')).toHaveTextContent('A reason is required');
    await user.type(within(archiveSection).getByLabelText('Reason'), 'archive old');
    await user.type(within(archiveSection).getByLabelText('Max rows'), '100');
    await user.click(within(archiveSection).getByRole('button', { name: 'Preview archive' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/audit/archive/preview', {
        method: 'POST',
        body: { reason: 'archive old' },
      }),
    );
    expect(await within(archiveSection).findByText('12 rows eligible')).toBeInTheDocument();
    const batchBefore = batchGets;
    const archiveCalls = () =>
      apiMock.mock.calls.filter(
        ([p, o]) => p === '/api/v1/admin/audit/archive' && (o as { method?: string } | undefined)?.method === 'POST',
      );
    await user.click(within(archiveSection).getByRole('button', { name: 'Run archive' }));
    const archiveConfirm = await screen.findByRole('alertdialog', { name: 'Archive audit rows?' });
    expect(archiveConfirm).toHaveTextContent('12 rows eligible');
    expect(archiveCalls()).toHaveLength(0);
    await user.click(within(archiveConfirm).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/audit/archive', {
        method: 'POST',
        body: { reason: 'archive old', maxRows: 100 },
      }),
    );
    expect(archiveCalls()).toHaveLength(1);
    expect(await within(archiveSection).findByText(/Archived 100 rows/)).toBeInTheDocument();
    await waitFor(() => expect(batchGets).toBeGreaterThan(batchBefore));
    expect((await within(archiveSection).findAllByText('abcdef1234567890…')).length).toBeGreaterThanOrEqual(1);

    const chainSection = screen.getByRole('heading', { name: 'Chain verification' }).closest('.audit-gov-section') as HTMLElement;
    await user.type(within(chainSection).getByLabelText('From ID'), '50');
    await user.type(within(chainSection).getByLabelText('To ID'), '10');
    await user.click(within(chainSection).getByRole('button', { name: 'Verify chain' }));
    expect(await within(chainSection).findByRole('alert')).toHaveTextContent('Enter a valid ID range.');
    expect(chainCalls).toHaveLength(0);

    await user.clear(within(chainSection).getByLabelText('From ID'));
    await user.type(within(chainSection).getByLabelText('From ID'), '1');
    await user.clear(within(chainSection).getByLabelText('To ID'));
    await user.type(within(chainSection).getByLabelText('To ID'), '50');
    await user.click(within(chainSection).getByRole('button', { name: 'Verify chain' }));
    await waitFor(() => expect(chainCalls).toHaveLength(1));
    expect(chainCalls[0]).toBe('/api/v1/admin/audit/chain/verify?purpose=routine_review&fromId=1&toId=50');
    expect(await within(chainSection).findByText('Chain valid')).toBeInTheDocument();
    expect(within(chainSection).getByText('50 rows checked')).toBeInTheDocument();

    chainValid = false;
    await user.click(within(chainSection).getByRole('button', { name: 'Verify chain' }));
    expect(await within(chainSection).findByText('Break detected')).toBeInTheDocument();
    expect(within(chainSection).getByText(/Break at ID 7/)).toBeInTheDocument();
    expect(within(chainSection).getByText(/hash mismatch/)).toBeInTheDocument();
  });

  it('clears a previous chain verdict when inputs change or a new verification fails', async () => {
    const user = userEvent.setup();
    let failChain = false;
    baseStub((path, opts) => {
      if (path === '/api/v1/admin/audit/governance' && !opts?.method) {
        return Promise.resolve({
          retentionDays: 365,
          archiveEnabled: true,
          archiveAfterDays: 30,
          revision: 2,
          updatedBy: null,
          updatedAt: null,
        });
      }
      if (path === '/api/v1/admin/audit/archive/batches?limit=25') return Promise.resolve([]);
      if (path.startsWith('/api/v1/admin/audit/chain/verify?')) {
        return failChain
          ? Promise.reject(new ApiException(500, 'SERVER_ERROR', 'boom'))
          : Promise.resolve({ valid: true, checked: 10, fromId: 1, toId: 10, breakId: null, reason: null });
      }
      return undefined;
    });
    renderAudit();
    await screen.findByText('u-admin');
    await user.click(screen.getByText('Governance & archive'));
    const chainSection = (await screen.findByRole('heading', { name: 'Chain verification' })).closest('.audit-gov-section') as HTMLElement;

    await user.click(within(chainSection).getByRole('button', { name: 'Verify chain' }));
    expect(await within(chainSection).findByText('Chain valid')).toBeInTheDocument();
    await user.type(within(chainSection).getByLabelText('From ID'), '5');
    expect(within(chainSection).queryByText('Chain valid')).toBeNull();

    failChain = true;
    await user.click(within(chainSection).getByRole('button', { name: 'Verify chain' }));
    expect(await within(chainSection).findByRole('alert')).toHaveTextContent(
      'NexaChat could not complete the request. Try again in a moment.',
    );
    expect(within(chainSection).queryByText('Chain valid')).toBeNull();
  });

  it('syncs the chain verification purpose with the page purpose until manually edited', async () => {
    const user = userEvent.setup();
    const chainCalls: string[] = [];
    baseStub((path) => {
      if (path === '/api/v1/admin/audit/governance') {
        return Promise.resolve({
          retentionDays: 365,
          archiveEnabled: true,
          archiveAfterDays: 30,
          revision: 2,
          updatedBy: null,
          updatedAt: null,
        });
      }
      if (path === '/api/v1/admin/audit/archive/batches?limit=25') return Promise.resolve([]);
      if (path.startsWith('/api/v1/admin/audit/chain/verify?')) {
        chainCalls.push(path);
        return Promise.resolve({
          valid: true,
          checked: 10,
          fromId: null,
          toId: null,
          breakId: null,
          reason: null,
        });
      }
      return undefined;
    });
    renderAudit();
    await screen.findByText('u-admin');
    const pagePurpose = screen.getByLabelText('Purpose');
    await user.click(screen.getByText('Governance & archive'));
    const chainSection = (await screen.findByRole('heading', { name: 'Chain verification' }))
      .closest('.audit-gov-section') as HTMLElement;
    const chainPurpose = within(chainSection).getByLabelText('Verification purpose');
    expect(chainPurpose).toHaveValue('routine_review');

    await user.clear(pagePurpose);
    await user.type(pagePurpose, 'incident_42');
    await waitFor(() => expect(chainPurpose).toHaveValue('incident_42'));
    await user.click(within(chainSection).getByRole('button', { name: 'Verify chain' }));
    await waitFor(() => expect(chainCalls).toHaveLength(1));
    expect(chainCalls[0]).toBe('/api/v1/admin/audit/chain/verify?purpose=incident_42');

    // A purpose typed for the chain check is kept when the page filter moves.
    await user.clear(chainPurpose);
    await user.type(chainPurpose, 'case_7');
    await user.clear(pagePurpose);
    await user.type(pagePurpose, 'quarterly_review');
    await waitFor(() => expect(currentLocation()).toBe('/audit?purpose=quarterly_review'));
    expect(chainPurpose).toHaveValue('case_7');
  });

  it('previews an archive with a reason even when the unused max-rows field is invalid', async () => {
    const user = userEvent.setup();
    baseStub((path, opts) => {
      if (path === '/api/v1/admin/audit/governance' && !opts?.method) {
        return Promise.resolve({
          retentionDays: 365,
          archiveEnabled: true,
          archiveAfterDays: 30,
          revision: 2,
          updatedBy: null,
          updatedAt: null,
        });
      }
      if (path === '/api/v1/admin/audit/archive/batches?limit=25') return Promise.resolve([]);
      if (path === '/api/v1/admin/audit/archive/preview' && opts?.method === 'POST') {
        return Promise.resolve({
          archiveAfterDays: 30,
          cutoff: '2026-10-18T08:00:00Z',
          eligibleRows: 12,
          minId: 1,
          maxId: 12,
          oldestCreatedAt: '2025-01-01T00:00:00Z',
          newestCreatedAt: '2026-01-01T00:00:00Z',
          archiveEnabled: true,
          maxRowsPerBatch: 5000,
          sourceRetentionNote: 'immutable snapshots',
        });
      }
      return undefined;
    });
    renderAudit();
    await screen.findByText('u-admin');
    await user.click(screen.getByText('Governance & archive'));
    const archiveSection = (await screen.findByRole('heading', { name: 'Archive snapshots' })).closest('.audit-gov-section') as HTMLElement;

    await user.type(within(archiveSection).getByLabelText('Reason'), 'archive old');
    await user.type(within(archiveSection).getByLabelText('Max rows'), '200000');
    await user.click(within(archiveSection).getByRole('button', { name: 'Preview archive' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/audit/archive/preview', {
        method: 'POST',
        body: { reason: 'archive old' },
      }),
    );
    expect(await within(archiveSection).findByText('12 rows eligible')).toBeInTheDocument();

    // Run still validates the Max rows value it actually sends.
    await user.click(within(archiveSection).getByRole('button', { name: 'Run archive' }));
    expect(await within(archiveSection).findByRole('alert')).toBeInTheDocument();
    expect(screen.queryByRole('alertdialog')).toBeNull();
  });

  it('handles archive batches with missing manifestHash without throwing', async () => {
    const user = userEvent.setup();
    baseStub((path, opts) => {
      if (path === '/api/v1/admin/audit/governance' && !opts?.method) {
        return Promise.resolve({
          retentionDays: 365,
          archiveEnabled: true,
          archiveAfterDays: 30,
          revision: 1,
          updatedBy: null,
          updatedAt: null,
        });
      }
      if (path === '/api/v1/admin/audit/archive/batches?limit=25') {
        return Promise.resolve([
          {
            id: 'batch-null',
            requestedBy: 'me-admin',
            fromId: 1,
            toId: 5,
            rowCount: 5,
            manifestHash: null,
            createdAt: '2026-11-17T08:00:00Z',
            expiresAt: null,
          },
        ]);
      }
      return undefined;
    });
    renderAudit();
    await screen.findByText('u-admin');
    await user.click(screen.getByText('Governance & archive'));
    expect(await screen.findByText('1-5')).toBeInTheDocument();
  });
});

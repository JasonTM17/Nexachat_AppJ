import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import OpsPage from '../../src/pages/OpsPage';
import { I18nProvider } from '../../src/i18n';
import { SessionProvider } from '../../src/auth';
import {
  ApiException,
  type OpsAlertPipelineSettings,
  type OpsReleaseExpectation,
  type OpsStatus,
} from '../../src/api';

vi.mock('../../src/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../src/api')>();
  return { ...actual, api: vi.fn() };
});

import { api } from '../../src/api';

const apiMock = api as ReturnType<typeof vi.fn>;
const adminMe = { userId: 'me-admin', role: 'ADMIN', displayName: 'Root' };
const modMe = { userId: 'mod-1', role: 'MODERATOR', displayName: 'Mod' };

const pipeline = (over: Partial<OpsAlertPipelineSettings> = {}): OpsAlertPipelineSettings => ({
  enabled: true,
  dryRun: false,
  referenceOnly: true,
  revision: 2,
  source: 'runtime',
  overrides: { enabled: true, dryRun: false, referenceOnly: true },
  defaults: { enabled: true, dryRun: true, referenceOnly: true },
  updatedBy: 'me-admin',
  updatedAt: '2026-11-17T08:00:00Z',
  ...over,
});

const expectation = (over: Partial<OpsReleaseExpectation> = {}): OpsReleaseExpectation => ({
  sha: 'abcdef1234567890abcdef1234567890abcdef12',
  version: '1.2.3',
  tag: 'v1.2.3',
  revision: 1,
  source: 'runtime',
  updatedBy: 'me-admin',
  updatedAt: '2026-11-17T08:00:00Z',
  ...over,
});

const statusFixture = (over: Partial<OpsStatus> = {}): OpsStatus => ({
  checkedAt: '2026-11-17T09:00:00Z',
  release: { releaseSha: '1111111', version: '1.2.3', builtAt: '2026-11-17T07:00:00Z' },
  expectedRelease: expectation(),
  flyway: { status: 'UP', currentVersion: '91', appliedCount: 91, failedCount: 0, detail: 'ok' },
  database: { status: 'UP', latencyMs: 12, detail: 'primary' },
  appUpdate: {
    enabled: true,
    latestVersionName: '1.2.4',
    latestVersionCode: 124,
    minSupportedVersionCode: 100,
    gracePeriodDays: 7,
  },
  alertPipeline: pipeline(),
  alertPipelineQueue: {
    depth: 2,
    capacity: 500,
    dropped: 0,
    scanned: 120,
    alertsCreated: 4,
    optOutSkips: 1,
    failures: 0,
    retentionEnabled: true,
    retentionDryRun: false,
    retentionDays: 30,
  },
  peers: [
    {
      name: 'api-render',
      role: 'api',
      url: 'https://internal.render.example',
      status: 'UP',
      runtime: { releaseSha: 'abcdef1', version: '1.2.3', builtAt: '2026-11-17T07:00:00Z' },
      tls: { status: 'OK', notAfter: '2027-01-01T00:00:00Z', daysRemaining: 45, expiringSoon: false },
      webReleaseVersion: null,
      appUpdate: null,
      matchesExpected: true,
      detail: null,
    },
    {
      name: 'site-vercel',
      role: 'web',
      url: 'https://internal.vercel.example',
      status: 'DOWN',
      runtime: null,
      tls: { status: 'WARN', notAfter: null, daysRemaining: 5, expiringSoon: true },
      webReleaseVersion: 'web-9',
      appUpdate: { latestVersionName: '1.2.4', latestVersionCode: 124 },
      matchesExpected: false,
      detail: 'timeout',
    },
  ],
  backup: {
    configured: true,
    status: 'STALE',
    latestBundle: 'bundle-2026-11-16',
    latestManifestAt: '2026-11-16T00:00:00Z',
    ageHours: 33.5,
    stale: true,
    staleAfterHours: 24,
    restoreDrill: {
      configured: true,
      status: 'OK',
      drilledAt: '2026-11-10T00:00:00Z',
      ageDays: 7,
      stale: false,
    },
    detail: 'manifest_older_than_threshold',
  },
  driftFlags: ['WEB_RELEASE_MISMATCH', 'BACKUP_STALE'],
  healthy: false,
  ...over,
});

function renderPage() {
  sessionStorage.setItem('admin.accessToken', 'tok');
  return render(
    <I18nProvider>
      <MemoryRouter initialEntries={['/ops']}>
        <SessionProvider>
          <OpsPage />
        </SessionProvider>
      </MemoryRouter>
    </I18nProvider>,
  );
}

const stub = (handlers: {
  me?: typeof adminMe | typeof modMe;
  status?: () => Promise<OpsStatus>;
  pipelineGet?: () => Promise<OpsAlertPipelineSettings>;
  pipelinePut?: (body: unknown) => Promise<OpsAlertPipelineSettings>;
  pipelineDelete?: (body: unknown) => Promise<OpsAlertPipelineSettings>;
  expectationGet?: () => Promise<OpsReleaseExpectation>;
  expectationPut?: (body: unknown) => Promise<OpsReleaseExpectation>;
  expectationDelete?: (body: unknown) => Promise<OpsReleaseExpectation>;
} = {}) =>
  apiMock.mockImplementation((path: string, opts?: { method?: string; body?: unknown }) => {
    if (path === '/api/v1/admin/me') return Promise.resolve(handlers.me ?? adminMe);
    if (path === '/api/v1/admin/ops/status') {
      return handlers.status ? handlers.status() : Promise.resolve(statusFixture());
    }
    if (path === '/api/v1/admin/ops/alert-pipeline' && (!opts?.method || opts.method === 'GET')) {
      return handlers.pipelineGet ? handlers.pipelineGet() : Promise.resolve(pipeline());
    }
    if (path === '/api/v1/admin/ops/alert-pipeline' && opts?.method === 'PUT') {
      return handlers.pipelinePut ? handlers.pipelinePut(opts.body) : Promise.resolve(pipeline({ revision: 3 }));
    }
    if (path === '/api/v1/admin/ops/alert-pipeline' && opts?.method === 'DELETE') {
      return handlers.pipelineDelete
        ? handlers.pipelineDelete(opts.body)
        : Promise.resolve(pipeline({ revision: 0, source: 'defaults' }));
    }
    if (path === '/api/v1/admin/ops/release-expectation' && (!opts?.method || opts.method === 'GET')) {
      return handlers.expectationGet ? handlers.expectationGet() : Promise.resolve(expectation());
    }
    if (path === '/api/v1/admin/ops/release-expectation' && opts?.method === 'PUT') {
      return handlers.expectationPut ? handlers.expectationPut(opts.body) : Promise.resolve(expectation({ revision: 2 }));
    }
    if (path === '/api/v1/admin/ops/release-expectation' && opts?.method === 'DELETE') {
      return handlers.expectationDelete
        ? handlers.expectationDelete(opts.body)
        : Promise.resolve(expectation({
          sha: '1111111', version: null, tag: null, revision: 0, source: 'own_instance', updatedBy: null, updatedAt: null,
        }));
    }
    return Promise.reject(new ApiException(404, 'NO_ROUTE', path));
  });

beforeEach(() => {
  apiMock.mockReset();
  localStorage.clear();
  sessionStorage.clear();
});

describe('OpsPage', () => {
  it('renders release, drift, database, queue, peers and backup status with severity badges', async () => {
    const user = userEvent.setup();
    let calls = 0;
    stub({
      status: () => {
        calls += 1;
        return Promise.resolve(statusFixture());
      },
    });
    renderPage();
    expect(await screen.findByRole('heading', { name: 'Drift' })).toBeInTheDocument();
    expect(screen.getByText('Needs attention')).toBeInTheDocument();
    expect(screen.getByText('WEB_RELEASE_MISMATCH')).toBeInTheDocument();
    expect(screen.getByText('BACKUP_STALE')).toBeInTheDocument();
    expect(screen.getAllByText('1111111').length).toBeGreaterThanOrEqual(1);
    expect(screen.getByText('abcdef1234567890abcdef1234567890abcdef12')).toBeInTheDocument();
    expect(screen.getAllByText('91').length).toBeGreaterThanOrEqual(2);
    expect(screen.getByText('12 ms')).toBeInTheDocument();
    expect(screen.getByText('api-render')).toBeInTheDocument();
    expect(screen.getByText('site-vercel')).toBeInTheDocument();
    expect(screen.getByText(/45 d/)).toBeInTheDocument();
    expect(screen.getByText(/expiring soon/)).toBeInTheDocument();
    expect(screen.getByText('Down')).toBeInTheDocument();
    expect(screen.getByText('bundle-2026-11-16')).toBeInTheDocument();
    expect(screen.getByText('Stale')).toBeInTheDocument();
    expect(screen.getByText('Manifest older than threshold')).toBeInTheDocument();
    expect(screen.getByText('Restore drill')).toBeInTheDocument();
    expect(screen.queryByText('https://internal.render.example')).toBeNull();

    expect(calls).toBe(1);
    await user.click(screen.getByRole('button', { name: 'Refresh' }));
    await waitFor(() => expect(calls).toBe(2));
  });

  it('marks peer rows as responsive cards with per-cell labels', async () => {
    stub({});
    renderPage();
    const peerCell = await screen.findByText('api-render');
    const table = peerCell.closest('table');
    expect(table?.closest('.table-wrap')).toHaveClass('responsive-cards');
    expect(peerCell.closest('td')).toHaveAttribute('data-label', 'Name');
    const rowEl = peerCell.closest('tr');
    expect(rowEl?.querySelector('[data-label="Role"]')).toHaveTextContent('api');
    expect(rowEl?.querySelector('[data-label="Status"]')).toHaveTextContent('Up');
    expect(rowEl?.querySelector('[data-label="Release"]')).toHaveTextContent('abcdef1');
    expect(rowEl?.querySelector('[data-label="TLS"]')).toHaveTextContent('OK');
    expect(rowEl?.querySelector('[data-label="Matches expected"]')).toHaveTextContent('Yes');
  });

  it('handles unknown and missing status fields gracefully and retries after failure', async () => {
    const user = userEvent.setup();
    let fail = true;
    stub({
      status: () => {
        if (fail) return Promise.reject(new ApiException(503, 'DOWN', 'down'));
        return Promise.resolve(statusFixture({
          healthy: true,
          driftFlags: [],
          peers: [{
            name: 'azure-api',
            role: 'api',
            url: 'https://hidden.example',
            status: 'UNKNOWN',
            runtime: null,
            tls: null,
            webReleaseVersion: null,
            appUpdate: null,
            matchesExpected: null,
            detail: null,
          }],
          backup: {
            configured: false,
            status: 'UNKNOWN',
            latestBundle: null,
            latestManifestAt: null,
            ageHours: null,
            stale: false,
            staleAfterHours: 24,
            restoreDrill: { configured: false, status: 'UNKNOWN', drilledAt: null, ageDays: null, stale: false },
            detail: 'not_configured',
          },
        }));
      },
    });
    renderPage();
    expect(await screen.findByText('Something went wrong')).toBeInTheDocument();
    fail = false;
    await user.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText('Healthy')).toBeInTheDocument();
    expect(screen.getByText('No drift detected.')).toBeInTheDocument();
    expect(screen.getByText('azure-api')).toBeInTheDocument();
    expect(screen.getAllByText('Unknown').length).toBeGreaterThanOrEqual(2);
  });

  it('hides runtime settings editors from moderators and does not fetch them', async () => {
    stub({ me: modMe });
    renderPage();
    expect(await screen.findByRole('heading', { name: 'Drift' })).toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'Runtime alert pipeline' })).toBeNull();
    expect(screen.queryByRole('heading', { name: 'Expected release' })).toBeNull();
    expect(apiMock).not.toHaveBeenCalledWith('/api/v1/admin/ops/alert-pipeline');
    expect(apiMock).not.toHaveBeenCalledWith('/api/v1/admin/ops/release-expectation');
  });

  it('edits the alert pipeline with a reason and revision guard, reloading on 409 conflict', async () => {
    const user = userEvent.setup();
    let putBody: unknown = null;
    let reloaded = 0;
    let conflict = false;
    stub({
      pipelineGet: () => {
        reloaded += 1;
        return Promise.resolve(pipeline({ revision: conflict ? 5 : 2, dryRun: conflict ? true : false }));
      },
      pipelinePut: (body) => {
        putBody = body;
        if (conflict) return Promise.reject(new ApiException(409, 'ADMIN_OPS_SETTINGS_CONFLICT', 'stale'));
        return Promise.resolve(pipeline({ revision: 3, dryRun: true, enabled: false }));
      },
    });
    renderPage();
    const region = await screen.findByRole('region', { name: 'Runtime alert pipeline' });
    await waitFor(() => expect(reloaded).toBe(1));
    const enabled = within(region).getByRole('checkbox', { name: 'Enabled' });
    const dryRun = within(region).getByRole('checkbox', { name: 'Dry run' });
    const referenceOnly = within(region).getByRole('checkbox', { name: 'Reference only' });
    expect(enabled).toBeChecked();
    expect(dryRun).not.toBeChecked();
    expect(referenceOnly).toBeChecked();

    await user.click(enabled);
    await user.click(dryRun);
    await user.click(within(region).getByRole('button', { name: 'Save' }));
    expect(await within(region).findByRole('alert')).toHaveTextContent('A reason is required');
    expect(putBody).toBeNull();

    await user.type(within(region).getByLabelText('Reason'), 'maintenance window');
    await user.click(within(region).getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/ops/alert-pipeline', {
        method: 'PUT',
        body: {
          enabled: false,
          dryRun: true,
          referenceOnly: true,
          expectedRevision: 2,
          reason: 'maintenance window',
        },
      }),
    );
    expect(putBody).toEqual({
      enabled: false,
      dryRun: true,
      referenceOnly: true,
      expectedRevision: 2,
      reason: 'maintenance window',
    });
    expect(await within(region).findByText('Saved.')).toBeInTheDocument();
    expect(within(region).getByText(/Revision: 3/)).toBeInTheDocument();

    conflict = true;
    await user.click(within(region).getByRole('checkbox', { name: 'Dry run' }));
    await user.type(within(region).getByLabelText('Reason'), 'second change');
    await user.click(within(region).getByRole('button', { name: 'Save' }));
    expect(await within(region).findByRole('alert')).toHaveTextContent(
      'Settings changed elsewhere. Reloaded the latest values; review and try again.',
    );
    await waitFor(() => expect(reloaded).toBe(2));
    await waitFor(() => expect(within(region).getByText(/Revision: 5/)).toBeInTheDocument());
  });

  it('merges Ops pipeline conflict reloads per field, clears the stale reason, and retries with the new revision', async () => {
    const user = userEvent.setup();
    const putBodies: unknown[] = [];
    let server = pipeline({ revision: 2, enabled: true, dryRun: false, referenceOnly: true });
    stub({
      pipelineGet: () => Promise.resolve(server),
      pipelinePut: (body) => {
        putBodies.push(body);
        if ((body as { expectedRevision: number }).expectedRevision !== server.revision) {
          return Promise.reject(new ApiException(409, 'ADMIN_OPS_SETTINGS_CONFLICT', 'stale'));
        }
        return Promise.resolve(pipeline({ revision: 8, enabled: false, dryRun: true, referenceOnly: true }));
      },
    });
    renderPage();
    const region = await screen.findByRole('region', { name: 'Runtime alert pipeline' });
    await waitFor(() => expect(within(region).getByText(/Revision: 2/)).toBeInTheDocument());

    // Local edit: turn dry-run on. Another admin disables the pipeline and
    // saves first, bumping the revision.
    await user.click(within(region).getByRole('checkbox', { name: 'Dry run' }));
    const reason = within(region).getByLabelText('Reason');
    await user.type(reason, 'maintenance window');
    server = pipeline({ revision: 7, enabled: false, dryRun: false, referenceOnly: true });
    await user.click(within(region).getByRole('button', { name: 'Save' }));

    expect(await within(region).findByRole('alert')).toHaveTextContent(
      'Settings changed elsewhere. Reloaded the latest values; review and try again.',
    );
    await waitFor(() => expect(within(region).getByText(/Revision: 7/)).toBeInTheDocument());
    // The untouched field adopts the server value; the operator's edit stays.
    expect(within(region).getByRole('checkbox', { name: 'Enabled' })).not.toBeChecked();
    expect(within(region).getByRole('checkbox', { name: 'Dry run' })).toBeChecked();
    expect(within(region).getByRole('checkbox', { name: 'Reference only' })).toBeChecked();
    expect(reason).toHaveValue('');

    await user.click(within(region).getByRole('button', { name: 'Save' }));
    expect(await within(region).findByRole('alert')).toHaveTextContent('A reason is required');
    await user.type(reason, 'retry after conflict');
    await user.click(within(region).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(putBodies).toHaveLength(2));
    expect(putBodies[1]).toEqual({
      enabled: false,
      dryRun: true,
      referenceOnly: true,
      expectedRevision: 7,
      reason: 'retry after conflict',
    });
  });

  it('merges Ops release-expectation conflict reloads per field and clears the stale reason', async () => {
    const user = userEvent.setup();
    const putBodies: unknown[] = [];
    const firstSha = 'abcdef1234567890abcdef1234567890abcdef12';
    const otherSha = '1111111111111111111111111111111111111111';
    let server = expectation({ revision: 1, sha: firstSha, version: '1.2.3', tag: 'v1.2.3' });
    stub({
      expectationGet: () => Promise.resolve(server),
      expectationPut: (body) => {
        putBodies.push(body);
        if ((body as { expectedRevision: number }).expectedRevision !== server.revision) {
          return Promise.reject(new ApiException(409, 'ADMIN_OPS_SETTINGS_CONFLICT', 'stale'));
        }
        return Promise.resolve(expectation({
          revision: 5,
          sha: otherSha,
          version: '1.2.3',
          tag: 'v1.2.4',
        }));
      },
    });
    renderPage();
    const region = await screen.findByRole('region', { name: 'Expected release' });
    await waitFor(() => expect(within(region).getByText(/Revision: 1/)).toBeInTheDocument());
    const tag = within(region).getByLabelText('Tag');
    const reason = within(region).getByLabelText('Reason');
    await user.clear(tag);
    await user.type(tag, 'v1.2.4');
    await user.type(reason, 'cut release');
    server = expectation({ revision: 4, sha: otherSha, version: '1.2.3', tag: 'v1.2.3' });
    await user.click(within(region).getByRole('button', { name: 'Save' }));

    expect(await within(region).findByRole('alert')).toHaveTextContent(
      'Settings changed elsewhere. Reloaded the latest values; review and try again.',
    );
    await waitFor(() => expect(within(region).getByText(/Revision: 4/)).toBeInTheDocument());
    expect(tag).toHaveValue('v1.2.4');
    expect(within(region).getByLabelText('Release SHA')).toHaveValue('1111111111111111111111111111111111111111');
    expect(within(region).getByLabelText('Version')).toHaveValue('1.2.3');
    expect(reason).toHaveValue('');

    await user.type(reason, 'retry tag');
    await user.click(within(region).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(putBodies).toHaveLength(2));
    expect(putBodies[1]).toEqual({
      sha: otherSha,
      version: '1.2.3',
      tag: 'v1.2.4',
      expectedRevision: 4,
      reason: 'retry tag',
    });
  });

  it('validates and saves the expected release with a revision guard and reloads on conflict', async () => {
    const user = userEvent.setup();
    let putBody: unknown = null;
    let conflict = false;
    let reloads = 0;
    stub({
      expectationGet: () => {
        reloads += 1;
        return Promise.resolve(expectation({ revision: conflict ? 4 : 1 }));
      },
      expectationPut: (body) => {
        putBody = body;
        if (conflict) return Promise.reject(new ApiException(409, 'ADMIN_OPS_SETTINGS_CONFLICT', 'stale'));
        return Promise.resolve(expectation({
          sha: '2222222222222222222222222222222222222222',
          version: '2.0.0',
          tag: 'v2.0.0',
          revision: 2,
        }));
      },
    });
    renderPage();
    const region = await screen.findByRole('region', { name: 'Expected release' });
    await waitFor(() => expect(reloads).toBe(1));
    const sha = within(region).getByLabelText('Release SHA');
    const version = within(region).getByLabelText('Version');
    const tag = within(region).getByLabelText('Tag');
    const reason = within(region).getByLabelText('Reason');
    const save = within(region).getByRole('button', { name: 'Save' });

    await user.clear(sha);
    await user.type(sha, 'xyz');
    await user.type(reason, 'release cut');
    await user.click(save);
    expect(await within(region).findByRole('alert')).toHaveTextContent(
      'SHA must be 7-64 hex characters.',
    );
    expect(putBody).toBeNull();

    await user.clear(sha);
    await user.clear(version);
    await user.clear(tag);
    await user.click(save);
    expect(await within(region).findByRole('alert')).toHaveTextContent(
      'Enter at least one of SHA, version, or tag.',
    );

    await user.clear(reason);
    const newSha = '2222222222222222222222222222222222222222';
    await user.type(sha, newSha);
    await user.type(version, '2.0.0');
    await user.type(tag, 'v2.0.0');
    await user.click(save);
    expect(await within(region).findByRole('alert')).toHaveTextContent('A reason is required');
    expect(putBody).toBeNull();

    await user.type(reason, 'release cut');
    await user.click(save);
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/ops/release-expectation', {
        method: 'PUT',
        body: {
          sha: newSha,
          version: '2.0.0',
          tag: 'v2.0.0',
          expectedRevision: 1,
          reason: 'release cut',
        },
      }),
    );
    expect(putBody).toEqual({
      sha: newSha,
      version: '2.0.0',
      tag: 'v2.0.0',
      expectedRevision: 1,
      reason: 'release cut',
    });
    expect(await within(region).findByText('Saved.')).toBeInTheDocument();
    expect(within(region).getByText(/Revision: 2/)).toBeInTheDocument();

    conflict = true;
    await user.clear(tag);
    await user.type(tag, 'v2.0.1');
    await user.type(reason, 'retry tag');
    await user.click(save);
    expect(await within(region).findByRole('alert')).toHaveTextContent(
      'Settings changed elsewhere. Reloaded the latest values; review and try again.',
    );
    await waitFor(() => expect(reloads).toBe(2));
    await waitFor(() => expect(within(region).getByText(/Revision: 4/)).toBeInTheDocument());
  });

  it('renders the content safety queue card and new drift flags with localized labels', async () => {
    stub({
      status: () => Promise.resolve(statusFixture({
        healthy: false,
        driftFlags: [
          'alert_queue_dropped',
          'alert_queue_failures',
          'content_safety_queue_dropped',
          'content_safety_queue_failures',
        ],
        contentSafetyQueue: {
          depth: 5,
          dropped: 2,
          scanned: 80,
          signalsChanged: 4,
          failures: 1,
          enabled: true,
          dryRun: true,
        },
      })),
    });
    renderPage();
    const region = await screen.findByRole('region', { name: 'Content safety queue' });
    expect(within(region).getByText('5')).toBeInTheDocument();
    expect(within(region).getByText('Signals changed')).toBeInTheDocument();
    expect(within(region).getByText('Dry run')).toBeInTheDocument();

    const dropped = screen.getByText('The alert queue dropped work');
    expect(dropped).toHaveClass('chip', 'high');
    expect(dropped).toHaveAttribute('title', 'alert_queue_dropped');
    expect(screen.getByText('The content safety queue recorded failures')).toHaveAttribute(
      'title',
      'content_safety_queue_failures',
    );
  });

  it('resets the alert pipeline override with a reasoned confirmation and refreshes status', async () => {
    const user = userEvent.setup();
    let deleteBody: unknown = null;
    let statusCalls = 0;
    stub({
      status: () => {
        statusCalls += 1;
        return Promise.resolve(statusFixture());
      },
      pipelineDelete: (body) => {
        deleteBody = body;
        return Promise.resolve(pipeline({
          enabled: true,
          dryRun: true,
          referenceOnly: true,
          revision: 0,
          source: 'defaults',
          overrides: null,
          updatedBy: null,
          updatedAt: null,
        }));
      },
    });
    renderPage();
    const region = await screen.findByRole('region', { name: 'Runtime alert pipeline' });
    await waitFor(() => expect(within(region).getByText(/Revision: 2/)).toBeInTheDocument());
    expect(statusCalls).toBe(1);

    await user.click(within(region).getByRole('button', { name: 'Reset to defaults' }));
    const dialog = await screen.findByRole('alertdialog', {
      name: 'Reset alert pipeline to defaults?',
    });
    expect(dialog).toHaveTextContent('Removes the stored runtime override');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    expect(within(dialog).getByText('A reason is required')).toBeInTheDocument();
    expect(deleteBody).toBeNull();

    await user.type(within(dialog).getByLabelText(/Reason/), 'restore defaults');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/ops/alert-pipeline', {
        method: 'DELETE',
        body: { expectedRevision: 2, reason: 'restore defaults' },
      }),
    );
    expect(deleteBody).toEqual({ expectedRevision: 2, reason: 'restore defaults' });
    expect(await within(region).findByText('Override reset.')).toBeInTheDocument();
    expect(within(region).getByRole('checkbox', { name: 'Dry run' })).toBeChecked();
    expect(within(region).getByRole('button', { name: 'Reset to defaults' })).toBeDisabled();
    await waitFor(() => expect(statusCalls).toBeGreaterThanOrEqual(2));
  });

  it('reloads pipeline and status when an alert pipeline reset hits a stale revision', async () => {
    const user = userEvent.setup();
    let gets = 0;
    let statusCalls = 0;
    let stale = true;
    stub({
      status: () => {
        statusCalls += 1;
        return Promise.resolve(statusFixture());
      },
      pipelineGet: () => {
        gets += 1;
        return Promise.resolve(pipeline({ revision: stale ? 2 : 5 }));
      },
      pipelineDelete: () => {
        stale = false;
        return Promise.reject(new ApiException(409, 'ADMIN_OPS_SETTINGS_CONFLICT', 'stale'));
      },
    });
    renderPage();
    const region = await screen.findByRole('region', { name: 'Runtime alert pipeline' });
    await waitFor(() => expect(gets).toBe(1));

    await user.click(within(region).getByRole('button', { name: 'Reset to defaults' }));
    const dialog = await screen.findByRole('alertdialog', {
      name: 'Reset alert pipeline to defaults?',
    });
    await user.type(within(dialog).getByLabelText(/Reason/), 'reset');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));

    expect(await within(region).findByRole('alert')).toHaveTextContent(
      'Settings changed elsewhere. Reloaded the latest values; review and try again.',
    );
    expect(screen.queryByRole('alertdialog')).toBeNull();
    await waitFor(() => expect(gets).toBe(2));
    await waitFor(() => expect(within(region).getByText(/Revision: 5/)).toBeInTheDocument());
    await waitFor(() => expect(statusCalls).toBeGreaterThanOrEqual(2));
  });

  it('resets the expected release override with a reasoned confirmation', async () => {
    const user = userEvent.setup();
    let deleteBody: unknown = null;
    let statusCalls = 0;
    stub({
      status: () => {
        statusCalls += 1;
        return Promise.resolve(statusFixture());
      },
      expectationDelete: (body) => {
        deleteBody = body;
        return Promise.resolve(expectation({
          sha: '1111111',
          version: null,
          tag: null,
          revision: 0,
          source: 'own_instance',
          updatedBy: null,
          updatedAt: null,
        }));
      },
    });
    renderPage();
    const region = await screen.findByRole('region', { name: 'Expected release' });
    await waitFor(() => expect(within(region).getByText(/Revision: 1/)).toBeInTheDocument());

    await user.click(within(region).getByRole('button', { name: 'Reset to instance release' }));
    const dialog = await screen.findByRole('alertdialog', {
      name: 'Reset expected release to this instance?',
    });
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    expect(within(dialog).getByText('A reason is required')).toBeInTheDocument();
    await user.type(within(dialog).getByLabelText(/Reason/), 'use own release');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));

    await waitFor(() =>
      expect(apiMock).toHaveBeenCalledWith('/api/v1/admin/ops/release-expectation', {
        method: 'DELETE',
        body: { expectedRevision: 1, reason: 'use own release' },
      }),
    );
    expect(deleteBody).toEqual({ expectedRevision: 1, reason: 'use own release' });
    expect(await within(region).findByText('Override reset.')).toBeInTheDocument();
    expect(within(region).getByLabelText('Release SHA')).toHaveValue('1111111');
    expect(within(region).getByLabelText('Version')).toHaveValue('');
    expect(within(region).getByLabelText('Tag')).toHaveValue('');
    expect(within(region).getByRole('button', { name: 'Reset to instance release' })).toBeDisabled();
    await waitFor(() => expect(statusCalls).toBeGreaterThanOrEqual(2));
  });

  it('localizes Ops enums, roles, sources, TLS, details, and booleans in VI and updates status on save', async () => {
    const user = userEvent.setup();
    localStorage.setItem('admin.lang', 'vi');
    let statusCalls = 0;
    let conflict = false;
    stub({
      status: () => {
        statusCalls += 1;
        return Promise.resolve(statusFixture({
          database: { status: 'DOWN', latencyMs: null, detail: 'query_failed' },
          flyway: { status: 'DEGRADED', currentVersion: '91', appliedCount: 91, failedCount: 1, detail: 'applied=91 latest=91 failed=1' },
          backup: {
            configured: true,
            status: 'MISSING',
            latestBundle: null,
            latestManifestAt: null,
            ageHours: null,
            stale: true,
            staleAfterHours: 24,
            restoreDrill: { configured: true, status: 'ABSENT', drilledAt: null, ageDays: null, stale: false },
            detail: 'no_complete_manifest',
          },
          peers: [
            {
              name: 'azure',
              role: 'primary',
              url: 'https://hidden.azure',
              status: 'UNREACHABLE',
              runtime: { releaseSha: 'unknown', version: 'unknown', builtAt: 'unknown' },
              tls: { status: 'TLS_ERROR', notAfter: null, daysRemaining: null, expiringSoon: false },
              webReleaseVersion: null,
              appUpdate: null,
              matchesExpected: null,
              detail: 'transport_error',
            },
            {
              name: 'render',
              role: 'backup',
              url: 'https://hidden.render',
              status: 'DOWN',
              runtime: null,
              tls: { status: 'NO_CERTIFICATE', notAfter: null, daysRemaining: null, expiringSoon: false },
              webReleaseVersion: null,
              appUpdate: null,
              matchesExpected: false,
              detail: 'http_502',
            },
            {
              name: 'vercel',
              role: 'site',
              url: 'https://hidden.vercel',
              status: 'UP',
              runtime: null,
              tls: { status: 'UNAVAILABLE', notAfter: null, daysRemaining: null, expiringSoon: false },
              webReleaseVersion: '1.0.0',
              appUpdate: null,
              matchesExpected: true,
              detail: 'update_script_unavailable',
            },
          ],
          driftFlags: ['peer_down', 'restore_drill_missing'],
        }));
      },
      pipelinePut: () => {
        if (conflict) return Promise.reject(new ApiException(409, 'ADMIN_OPS_SETTINGS_CONFLICT', 'stale'));
        return Promise.resolve(pipeline({ revision: 3, dryRun: true }));
      },
      expectationPut: () => {
        if (conflict) return Promise.reject(new ApiException(409, 'ADMIN_OPS_SETTINGS_CONFLICT', 'stale'));
        return Promise.resolve(expectation({ revision: 2 }));
      },
    });
    renderPage();
    expect(await screen.findByText('API chính')).toBeInTheDocument();
    expect(screen.getByText('API dự phòng')).toBeInTheDocument();
    expect(screen.getByText('Trang web')).toBeInTheDocument();
    expect(screen.getByText('Không thể kết nối')).toHaveClass('chip', 'critical');
    expect(screen.getByText('Không có')).toHaveClass('chip', 'high');
    expect(screen.getByText(/Lỗi TLS/)).toBeInTheDocument();
    expect(screen.getByText(/Không có chứng chỉ/)).toBeInTheDocument();
    expect(screen.getByText(/Không khả dụng/)).toBeInTheDocument();
    expect(screen.getByText('HTTP 502')).toBeInTheDocument();
    expect(screen.getByText('Lỗi kết nối')).toBeInTheDocument();
    expect(screen.getByText('Truy vấn cơ sở dữ liệu thất bại')).toBeInTheDocument();
    expect(screen.getByText('Đã áp dụng 91, mới nhất 91, lỗi 1')).toBeInTheDocument();
    expect(screen.getByText(/Mặc định: bật: Bật, chạy thử: Bật, chỉ tham chiếu: Bật/)).toBeInTheDocument();
    expect(statusCalls).toBe(1);

    const pipeRegion = screen.getByRole('region', { name: 'Luồng cảnh báo runtime' });
    await user.type(within(pipeRegion).getByLabelText('Lý do'), 'cap nhat');
    await user.click(within(pipeRegion).getByRole('button', { name: 'Lưu' }));
    await waitFor(() => expect(statusCalls).toBe(2));

    conflict = true;
    await user.type(within(pipeRegion).getByLabelText('Lý do'), 'xung dot');
    await user.click(within(pipeRegion).getByRole('button', { name: 'Lưu' }));
    await waitFor(() => expect(statusCalls).toBe(3));

    const expRegion = screen.getByRole('region', { name: 'Bản phát hành mong đợi' });
    await user.type(within(expRegion).getByLabelText('Lý do'), 'xung dot 2');
    await user.click(within(expRegion).getByRole('button', { name: 'Lưu' }));
    await waitFor(() => expect(statusCalls).toBe(4));
  });

  it('shows the refresh-error banner when a polling/manual refresh fails with stale data', async () => {
    const user = userEvent.setup();
    let fail = false;
    stub({
      status: () => (fail ? Promise.reject(new ApiException(503, 'DOWN', 'down')) : Promise.resolve(statusFixture())),
    });
    renderPage();
    expect(await screen.findByRole('heading', { name: 'Drift' })).toBeInTheDocument();
    fail = true;
    await user.click(screen.getByRole('button', { name: 'Refresh' }));
    await waitFor(() => {
      const alerts = screen.getAllByRole('alert');
      expect(alerts.some((el) => /NexaChat could not complete the request\./.test(el.textContent ?? ''))).toBe(true);
    });
  });
});

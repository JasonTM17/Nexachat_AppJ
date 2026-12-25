import { expect, test, type Page, type Route } from '@playwright/test';

const ADMIN_ME = { userId: 'staff-1', role: 'ADMIN', displayName: 'Admin QA' };
const RULES: unknown[] = [];

function json(route: Route, status: number, body?: unknown) {
  return route.fulfill(
    body === undefined
      ? { status }
      : { status, contentType: 'application/json', body: JSON.stringify(body) },
  );
}

function encodeJwt(payload: Record<string, unknown>): string {
  const b64url = (value: string) => Buffer.from(value).toString('base64url');
  return `${b64url(JSON.stringify({ alg: 'HS256', typ: 'JWT' }))}.${b64url(JSON.stringify(payload))}.sig`;
}

async function seedExpiredAccessToken(page: Page) {
  await page.addInitScript(() => {
    const b64url = (value: string) => btoa(value).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
    const now = Math.floor(Date.now() / 1000);
    const expired = `${b64url(JSON.stringify({ alg: 'HS256', typ: 'JWT' }))}.${b64url(
      JSON.stringify({ sub: 'staff-1', exp: now - 60 }),
    )}.sig`;
    sessionStorage.setItem('admin.accessToken', expired);
    sessionStorage.setItem('admin.refreshToken', 'refresh-1');
  });
}

function tokenExpired(authorization: string | undefined): boolean {
  const token = (authorization ?? '').replace(/^Bearer\s+/i, '');
  const payload = token.split('.')[1];
  if (!payload) return true;
  try {
    const parsed = JSON.parse(Buffer.from(payload, 'base64url').toString('utf8')) as { exp?: number };
    return typeof parsed.exp !== 'number' || parsed.exp * 1000 <= Date.now();
  } catch {
    return true;
  }
}

test.describe('session refresh regressions', () => {
  test('keeps the operator signed in when access exp passed and rotates the token on 401', async ({
    page,
  }) => {
    await seedExpiredAccessToken(page);
    let refreshCalls = 0;
    let refreshedMeCalls = 0;
    let expiredMeCalls = 0;
    await page.route('**/api/v1/**', async (route) => {
      const request = route.request();
      const url = new URL(request.url());
      const path = url.pathname;
      if (path === '/api/v1/admin/me') {
        if (tokenExpired(request.headers().authorization)) {
          expiredMeCalls += 1;
          return json(route, 401, { error: { code: 'TOKEN_EXPIRED', message: 'token expired' } });
        }
        refreshedMeCalls += 1;
        return json(route, 200, ADMIN_ME);
      }
      if (path === '/api/v1/auth/refresh' && request.method() === 'POST') {
        refreshCalls += 1;
        const body = request.postDataJSON() as { refreshToken?: string };
        if (body.refreshToken !== 'refresh-1') {
          return json(route, 401, { error: { code: 'INVALID_REFRESH', message: 'invalid refresh' } });
        }
        return json(route, 200, {
          accessToken: encodeJwt({ sub: 'staff-1', exp: Math.floor(Date.now() / 1000) + 900 }),
          refreshToken: 'refresh-2',
        });
      }
      if (path === '/api/v1/admin/rules') return json(route, 200, RULES);
      return json(route, 404, { error: { code: 'NOT_FOUND', message: 'unmocked' } });
    });

    await page.goto('/rules');
    await expect(page.getByRole('heading', { name: 'Rules', level: 1 })).toBeVisible();
    await expect(page.getByText('Admin QA')).toBeVisible();
    await expect(page).toHaveURL(/\/rules$/);
    await expect(page.getByLabel('Email or phone')).toHaveCount(0);
    await expect(page.getByRole('timer')).toBeVisible();
    expect(expiredMeCalls).toBeGreaterThan(0);
    expect(refreshedMeCalls).toBeGreaterThan(0);
    expect(refreshCalls).toBe(1);

    const stored = await page.evaluate(() => ({
      access: sessionStorage.getItem('admin.accessToken'),
      refresh: sessionStorage.getItem('admin.refreshToken'),
      expiredFlag: sessionStorage.getItem('admin.sessionExpired'),
    }));
    expect(stored.refresh).toBe('refresh-2');
    expect(stored.access && !tokenExpired(`Bearer ${stored.access}`)).toBe(true);
    expect(stored.expiredFlag).toBeNull();
  });

  test('ends the session cleanly with the login notice when the refresh token is rejected', async ({
    page,
  }) => {
    await seedExpiredAccessToken(page);
    let refreshCalls = 0;
    await page.route('**/api/v1/**', async (route) => {
      const request = route.request();
      const url = new URL(request.url());
      const path = url.pathname;
      if (path === '/api/v1/admin/me') {
        return json(route, 401, { error: { code: 'TOKEN_EXPIRED', message: 'token expired' } });
      }
      if (path === '/api/v1/auth/refresh' && request.method() === 'POST') {
        refreshCalls += 1;
        return json(route, 401, { error: { code: 'INVALID_REFRESH', message: 'revoked' } });
      }
      return json(route, 404, { error: { code: 'NOT_FOUND', message: 'unmocked' } });
    });

    await page.goto('/rules');
    await expect(page.getByLabel('Email or phone')).toBeVisible();
    await expect(page).toHaveURL(/\/login$/);
    await expect(page.getByRole('status')).toContainText(
      'NexaChat could not verify your session. Sign in again to continue.',
    );
    expect(refreshCalls).toBe(1);
    const tokens = await page.evaluate(() => ({
      access: sessionStorage.getItem('admin.accessToken'),
      refresh: sessionStorage.getItem('admin.refreshToken'),
    }));
    expect(tokens).toEqual({ access: null, refresh: null });
  });
});

test.describe('Ops conflict merge', () => {
  test('preserves the locally edited pipeline field, adopts the server field, and clears the stale reason', async ({
    page,
  }) => {
    await page.addInitScript(() => {
      sessionStorage.setItem('admin.accessToken', 'test-access');
      sessionStorage.setItem('admin.refreshToken', 'test-refresh');
    });
    let serverPipeline = {
      enabled: true,
      dryRun: false,
      referenceOnly: true,
      revision: 2,
      source: 'runtime',
      overrides: { enabled: true, dryRun: false, referenceOnly: true },
      defaults: { enabled: true, dryRun: true, referenceOnly: true },
      updatedBy: 'Admin QA',
      updatedAt: '2026-12-25T08:00:00Z',
    };
    const expectation = {
      sha: '1111111111111111111111111111111111111111',
      version: '1.2.120',
      tag: 'v1.2.120',
      revision: 1,
      source: 'runtime',
      updatedBy: 'Admin QA',
      updatedAt: '2026-12-25T08:00:00Z',
    };
    const status = {
      checkedAt: '2026-12-25T09:00:00Z',
      release: { releaseSha: '1111111', version: '1.2.120', builtAt: '2026-12-25T07:00:00Z' },
      expectedRelease: expectation,
      flyway: { status: 'UP', currentVersion: '103', appliedCount: 103, failedCount: 0, detail: 'ok' },
      database: { status: 'UP', latencyMs: 8, detail: 'ok' },
      appUpdate: {
        enabled: true,
        latestVersionName: '1.2.120',
        latestVersionCode: 120,
        minSupportedVersionCode: 100,
        gracePeriodDays: 7,
      },
      alertPipeline: serverPipeline,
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
      backup: {
        configured: true,
        status: 'OK',
        latestBundle: 'bundle',
        latestManifestAt: '2026-12-25T00:00:00Z',
        ageHours: 9,
        stale: false,
        staleAfterHours: 24,
        restoreDrill: {
          configured: true,
          status: 'OK',
          drilledAt: '2026-12-20T00:00:00Z',
          ageDays: 5,
          stale: false,
        },
        detail: 'ok',
      },
      peers: [],
      driftFlags: [],
      healthy: true,
    };
    const puts: unknown[] = [];
    await page.route('**/api/v1/admin/**', async (route) => {
      const request = route.request();
      const url = new URL(request.url());
      const path = url.pathname;
      if (path === '/api/v1/admin/me') return json(route, 200, ADMIN_ME);
      if (path === '/api/v1/admin/ops/status') {
        return json(route, 200, { ...status, alertPipeline: serverPipeline });
      }
      if (path === '/api/v1/admin/ops/alert-pipeline' && request.method() === 'GET') {
        return json(route, 200, serverPipeline);
      }
      if (path === '/api/v1/admin/ops/alert-pipeline' && request.method() === 'PUT') {
        const body = request.postDataJSON() as Record<string, unknown>;
        puts.push(body);
        if (body.expectedRevision !== serverPipeline.revision) {
          return json(route, 409, {
            error: { code: 'ADMIN_OPS_SETTINGS_CONFLICT', message: 'stale revision' },
          });
        }
        serverPipeline = {
          ...serverPipeline,
          revision: serverPipeline.revision + 1,
          enabled: Boolean(body.enabled),
          dryRun: Boolean(body.dryRun),
          referenceOnly: Boolean(body.referenceOnly),
        };
        return json(route, 200, serverPipeline);
      }
      if (path === '/api/v1/admin/ops/release-expectation' && request.method() === 'GET') {
        return json(route, 200, expectation);
      }
      return json(route, 404, { error: { code: 'NOT_FOUND', message: 'unmocked' } });
    });

    await page.goto('/ops');
    const region = page.getByRole('region', { name: 'Runtime alert pipeline' });
    await expect(region.getByText(/Revision: 2/)).toBeVisible();
    const enabled = region.getByRole('checkbox', { name: 'Enabled' });
    const dryRun = region.getByRole('checkbox', { name: 'Dry run' });
    await expect(enabled).toBeChecked();
    await expect(dryRun).not.toBeChecked();

    await dryRun.check();
    const reason = region.getByLabel('Reason');
    await reason.fill('maintenance window');
    // Another admin disables the pipeline and saves first.
    serverPipeline = { ...serverPipeline, revision: 7, enabled: false };
    await region.getByRole('button', { name: 'Save' }).click();

    await expect(region.getByRole('alert')).toContainText(
      'Settings changed elsewhere. Reloaded the latest values; review and try again.',
    );
    await expect(region.getByText(/Revision: 7/)).toBeVisible();
    await expect(enabled).not.toBeChecked();
    await expect(dryRun).toBeChecked();
    await expect(region.getByRole('checkbox', { name: 'Reference only' })).toBeChecked();
    await expect(reason).toHaveValue('');

    await reason.fill('retry after conflict');
    await region.getByRole('button', { name: 'Save' }).click();
    await expect(region.getByText('Saved.')).toBeVisible();
    expect(puts[1]).toEqual({
      enabled: false,
      dryRun: true,
      referenceOnly: true,
      expectedRevision: 7,
      reason: 'retry after conflict',
    });
  });
});

test.describe('Audit cursor recovery', () => {
  test('resets a malformed cursor deep link and offers a first-page recovery on a server 400', async ({
    page,
  }) => {
    await page.addInitScript(() => {
      sessionStorage.setItem('admin.accessToken', 'test-access');
      sessionStorage.setItem('admin.refreshToken', 'test-refresh');
    });
    const entry = {
      id: 1,
      actorId: '11111111-1111-4111-8111-111111111111',
      actorRole: 'ADMIN',
      action: 'USER_SUSPEND',
      targetType: 'USER',
      targetId: 'u-1',
      reason: 'spam farm',
      detail: null,
      ip: '203.0.113.7',
      createdAt: '2026-12-25T08:00:00Z',
    };
    const listCalls: string[] = [];
    await page.route('**/api/v1/admin/**', async (route) => {
      const request = route.request();
      const url = new URL(request.url());
      const path = url.pathname;
      if (path === '/api/v1/admin/me') return json(route, 200, ADMIN_ME);
      if (path === '/api/v1/admin/audit') {
        listCalls.push(url.search);
        if (url.searchParams.get('cursor')) {
          return json(route, 400, { error: { code: 'VALIDATION_FAILED', message: 'Invalid cursor' } });
        }
        return json(route, 200, {
          items: [entry],
          page: 0,
          size: 25,
          total: 1,
          hasMore: false,
          nextCursor: null,
          nextAfterId: null,
        });
      }
      if (path === '/api/v1/admin/audit/views') return json(route, 200, []);
      return json(route, 404, { error: { code: 'NOT_FOUND', message: 'unmocked' } });
    });

    await page.goto('/audit?cursor=not-a-real-cursor');
    await expect(page.getByRole('cell', { name: 'USER_SUSPEND' })).toBeVisible();
    await expect(page.getByText('That page link was invalid, so the audit log started from the first page.')).toBeVisible();
    await expect(page).toHaveURL(/\/audit$/);
    expect(listCalls.some((search) => search.includes('cursor='))).toBe(false);

    // A canonical-shaped cursor the server still rejects shows a clear reset.
    await page.goto('/audit?cursor=djE6NDI');
    await expect(page.getByText('Something went wrong')).toBeVisible();
    await page.getByRole('button', { name: 'Start from first page' }).click();
    await expect(page.getByRole('cell', { name: 'USER_SUSPEND' })).toBeVisible();
    await expect(page).toHaveURL(/\/audit$/);
    expect(listCalls[listCalls.length - 1]).not.toContain('cursor=');
  });
});

import { expect, test, type Page, type Route } from '@playwright/test';

// Layout-polish regressions measured against the real stylesheet in Chromium.
// Each test pins a visual defect that jsdom cannot observe: mid-word breaks
// inside squeezed table cells, collapsed disclosure panels without a chevron,
// overlapping command-palette rows on phones, a stranded 16th KPI tile, a
// clipped Sign out button on 768px-tall laptops, and stretched metric cards.

const ME = { userId: 'staff-1', role: 'ADMIN', displayName: 'Nguyễn An' };
const ASSIGNEES = [
  { userId: 'staff-1', displayName: 'Nguyễn An', role: 'ADMIN' },
  { userId: 'staff-2', displayName: 'Trần Linh QA', role: 'MODERATOR' },
];
const NOW = '2026-12-25T08:30:00Z';

const overview = {
  kpis: {
    registrationsToday: 148,
    dau: 12480,
    wau: 38210,
    messagesToday: 98234,
    activeCalls: 57,
    databaseBytes: 1288490188,
    uploadsBytes: 9876543210,
    pendingAlerts: 12,
    errorRate: 0.0123,
    queue: { depth: 4, dropped: 0, scanned: 15432, alertsCreated: 12, enabled: true, dryRun: false },
    contentSafetyQueue: {
      depth: 2, dropped: 0, scanned: 8701, signalsChanged: 3, failures: 0, enabled: true, dryRun: false,
    },
    // Five optional KPIs + contentSafetyQueue make the live overview 16 tiles.
    openSafetyReports: 7,
    openFeedReports: 15,
    overdueReports: 3,
    activeContentSignals: 21,
    activeSafetySignals: 5,
  },
  days: 7,
  series: [
    { date: '2026-12-24', registrations: 142, messages: 93100 },
    { date: '2026-12-25', registrations: 148, messages: 98234 },
  ],
  generatedAt: NOW,
};

const e2eeSnapshot = {
  settings: {
    revision: 4, activationEnabled: true, activationOverride: null, envActivationDefault: true,
    requireV2: false, settingsUiEnabled: true, settingsUiOverride: null, maxActiveDevices: 5,
    updatedBy: 'staff-1', updatedAt: '2026-12-10T05:00:00Z', updatedReason: 'Pilot rollout',
  },
  overview: {
    activeDevices: 18442, v2CapableDevices: 17600, revokedDevices: 231, usersWithActiveDevice: 9120,
    enabledConversations: 4321, v2Conversations: 3980, v1Conversations: 341, overCapUsers: 1,
  },
};

const alertRow = {
  id: 'a-1', messageId: 'm-1001', conversationId: 'c-1', senderId: 'u-2', messageSeq: 42,
  category: 'SPAM', severity: 'HIGH', ruleNames: ['Spam links'],
  snippet: 'Cheap followers, tap the link in my profile', snippetTombstoned: false,
  status: 'OPEN', assigneeId: null, assigneeName: null, escalated: false, dryRun: false,
  createdAt: '2026-12-25T06:12:00Z', assignmentRevision: 1,
};

const moderationItems = [
  {
    source: 'ALERT', id: 'a-2', kind: 'MESSAGE', status: 'ACKNOWLEDGED', severity: 'CRITICAL',
    category: 'HARASSMENT', createdAt: '2026-12-24T22:00:00Z', updatedAt: '2026-12-24T22:10:00Z',
    assigneeId: null, assigneeName: null, overdue: false, summary: 'Nobody wants you in this group',
  },
  {
    source: 'SAFETY_REPORT', id: 'sr-1', kind: 'USER', status: 'OPEN', severity: 'HIGH',
    category: 'IMPERSONATION', createdAt: '2026-12-25T01:00:00Z', updatedAt: '2026-12-25T01:00:00Z',
    assigneeId: null, assigneeName: null, overdue: true, summary: 'Fake profile using a friend\'s photos',
  },
];

const auditEntries = [
  {
    id: 1040, actorId: 'staff-1', actorName: 'Nguyễn An', actorRole: 'ADMIN', action: 'ALERT_RESOLVE',
    targetType: 'ALERT', targetId: 'a-1', reason: 'Resolved as spam',
    detail: { note: 'Resolved as spam', previousStatus: 'ACKNOWLEDGED' },
    ip: '2001:db8:1234:5678:9abc:def0:1234:5678', createdAt: '2026-12-25T07:15:00Z',
  },
];

const opsStatus = {
  checkedAt: NOW,
  release: { releaseSha: 'e4cee8770abcdef1234567890abcdef12345678', version: '1.2.117', builtAt: NOW },
  expectedRelease: { sha: 'e4cee8770abcdef1234567890abcdef12345678', version: '1.2.117', tag: 'v1.2.117', revision: 12, source: 'DB', updatedBy: 'staff-1', updatedAt: NOW },
  flyway: { status: 'OK', currentVersion: '20261224120000', appliedCount: 142, failedCount: 0, detail: null },
  database: { status: 'OK', latencyMs: 4, detail: null },
  appUpdate: { enabled: true, latestVersionName: '1.2.117', latestVersionCode: 1170, minSupportedVersionCode: 1100, gracePeriodDays: 14 },
  alertPipeline: {
    enabled: true, dryRun: false, referenceOnly: true, revision: 7, source: 'DB',
    overrides: { enabled: null, dryRun: null, referenceOnly: true },
    defaults: { enabled: true, dryRun: true, referenceOnly: true },
    updatedBy: 'staff-1', updatedAt: NOW,
  },
  alertPipelineQueue: {
    depth: 3, capacity: 500, dropped: 0, scanned: 15432, alertsCreated: 12, optOutSkips: 9, failures: 0,
    retentionEnabled: true, retentionDryRun: false, retentionDays: 30,
  },
  peers: [],
  backup: {
    configured: true, status: 'OK', latestBundle: 'backup-2026-12-25.tar.gz', latestManifestAt: NOW,
    ageHours: 6.5, stale: false, staleAfterHours: 26,
    restoreDrill: { configured: true, status: 'STALE', drilledAt: '2026-11-20T02:00:00Z', ageDays: 35, stale: true },
    detail: 'Latest restore drill is older than 30 days',
  },
  driftFlags: ['MEDIA_PEER_VERSION_MISMATCH', 'RESTORE_DRILL_STALE'],
  healthy: false,
};

const systemHealth = {
  status: 'OK', checkedAt: NOW, uptimeSeconds: 432000,
  app: { name: 'NexaChat Server', version: '1.2.117', build: 'e4cee8770' },
  storage: { provider: 'S3', status: 'OK', detail: 'Bucket reachable', usableMiB: 51200 },
  services: [{ name: 'database', status: 'OK', detail: '4 ms' }],
};

const ragStats = {
  requests: 12840, cacheHits: 3120, notFound: 210, extractive: 7020, llmCalls: 2490, llmFallbackCalls: 48,
  llmFailures: 6, llmBulkheadRejections: 2, inputChars: 982340, meanInputChars: 76.5, embeddingCalls: 9110,
  embeddingFailures: 4, indexedMessages: 512034, promptTokens: 812340, completionTokens: 102300,
  totalTokens: 914640, totalLatencyMs: 912340, meanLatencyMs: 71.1, totalChunksRetrieved: 38910,
  meanChunksRetrieved: 3.03, providerFirstRequests: 2100, providerFirstRejected: 12,
  providerFirstAbstained: 340, providerFirstGroundingRejected: 8, providerFirstDegraded: 20,
  promptInjectionBlocked: 14, queryExpansionCalls: 820, queryExpansionFailures: 3,
};

async function mockAdmin(page: Page) {
  await page.addInitScript(() => {
    sessionStorage.setItem('admin.accessToken', 'test-access');
    sessionStorage.setItem('admin.refreshToken', 'test-refresh');
  });
  const json = (route: Route, body: unknown, status = 200) =>
    route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });

  await page.route('**/api/v1/admin/**', async (route) => {
    const request = route.request();
    const url = new URL(request.url());
    const path = url.pathname;
    const tail = path.replace('/api/v1/admin/', '');

    if (tail === 'me') return json(route, ME);
    if (tail === 'overview') return json(route, overview);
    if (tail === 'e2ee') return json(route, e2eeSnapshot);
    if (tail === 'alerts/assignees' || tail === 'feed/assignees' || tail === 'reports/assignees') {
      return json(route, ASSIGNEES);
    }
    if (tail === 'alerts') {
      return json(route, { items: [alertRow], page: 0, size: 25, total: 1, hasMore: false });
    }
    if (tail === 'safety-signals') {
      return json(route, { items: [], page: 0, size: 25, total: 0, hasMore: false });
    }
    if (tail === 'moderation/queue') {
      return json(route, { items: moderationItems, page: 0, size: 25, total: 2, hasMore: false });
    }
    if (tail === 'audit') {
      return json(route, { items: auditEntries, page: 0, size: 25, total: 1, hasMore: false });
    }
    if (tail === 'audit/exports' || tail === 'audit/views' || tail === 'audit/archive/batches') {
      return json(route, []);
    }
    if (tail === 'ops/status') return json(route, opsStatus);
    if (tail === 'ops/alert-pipeline') return json(route, opsStatus.alertPipeline);
    if (tail === 'ops/release-expectation') return json(route, opsStatus.expectedRelease);
    if (tail === 'system/health') return json(route, systemHealth);
    if (tail === 'rag/stats') return json(route, ragStats);
    if (tail === 'notifications/history') return json(route, []);
    return json(route, {});
  });
}

// A chip overflows its own box when CSS forces a mid-word break in a column
// that is too narrow (the old `overflow-wrap: anywhere`): a single-line chip
// has scrollHeight === clientHeight. Compact buttons additionally carry an
// absolutely positioned 44px hit-area pseudo-element, so their check is the
// rendered height: a single-line `.btn.sm` is 36px tall, wrapped text exceeds
// it. Both would fail on the pre-fix stylesheet ("Ope n", "HARAS SMENT").
async function chipOverflow(page: Page, selector: string) {
  return page.locator(selector).evaluateAll((nodes) =>
    nodes
      .filter((el) => {
        const rect = el.getBoundingClientRect();
        return rect.width > 0 && rect.height > 0;
      })
      .map((el) => ({
        text: (el.textContent ?? '').trim(),
        height: Math.round(el.getBoundingClientRect().height),
        overflows: el.scrollHeight > el.clientHeight + 1,
      })),
  );
}

async function buttonHeights(page: Page, selector: string) {
  return page.locator(selector).evaluateAll((nodes) =>
    nodes
      .filter((el) => {
        const rect = el.getBoundingClientRect();
        return rect.width > 0 && rect.height > 0;
      })
      .map((el) => ({ text: (el.textContent ?? '').trim(), height: Math.round(el.getBoundingClientRect().height) })),
  );
}

async function gridShape(page: Page, selector: string) {
  return page.locator(selector).evaluate((grid) => {
    const styles = getComputedStyle(grid);
    const tiles = Array.from(grid.children) as HTMLElement[];
    const tops = tiles.map((tile) => Math.round(tile.getBoundingClientRect().top));
    return {
      columns: styles.gridTemplateColumns.split(' ').filter(Boolean).length,
      rows: new Set(tops).size,
      lastRowCount: tops.filter((top) => top === tops[tops.length - 1]).length,
      tileCount: tiles.length,
    };
  });
}

test('table chips and row buttons keep short labels on one line at 1440px', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 });
  await mockAdmin(page);

  await page.goto('/moderation');
  await expect(page.getByText('IMPERSONATION', { exact: true })).toBeVisible();
  const moderationChips = await chipOverflow(page, '.table-wrap .chip');
  expect(moderationChips.map((c) => c.text)).toEqual(
    expect.arrayContaining(['Acknowledged', 'Open', 'HIGH', 'CRITICAL']),
  );
  for (const chip of moderationChips) {
    expect(chip.overflows, `chip "${chip.text}" broke mid-word (${chip.height}px)`).toBe(false);
  }
  const openLinks = await buttonHeights(page, '.table-wrap .col-actions .btn');
  expect(openLinks.length).toBeGreaterThan(0);
  for (const link of openLinks) {
    expect(link.text).toBe('Open');
    expect(link.height, `"Open" action wrapped inside its button (${link.height}px)`).toBeLessThanOrEqual(40);
  }

  await page.goto('/audit');
  await expect(page.getByText('ALERT_RESOLVE', { exact: true })).toBeVisible();
  for (const chip of await chipOverflow(page, '.table-wrap .chip')) {
    expect(chip.overflows, `audit chip "${chip.text}" broke mid-word (${chip.height}px)`).toBe(false);
  }
});

test('collapsible audit and safety-signal panels show a rotating chevron', async ({ page }) => {
  await mockAdmin(page);

  await page.goto('/alerts');
  const signals = page.locator('.safety-signals-browser > summary');
  await expect(signals).toHaveText('Browse safety signals');
  const closedSignals = await signals.evaluate((el) => {
    const style = getComputedStyle(el, '::before');
    return { content: style.content, width: style.width, transform: style.transform };
  });
  expect(closedSignals.content).not.toBe('none');
  expect(closedSignals.width).toBe('7px');
  await signals.click();
  await expect(page.locator('.safety-signals-browser')).toHaveAttribute('open', '');
  // The chevron rotates via a 150ms CSS transition; poll until it settles
  // instead of reading the computed transform at the first frame.
  await expect.poll(
    () => signals.evaluate((el) => getComputedStyle(el, '::before').transform),
    { timeout: 3_000 },
  ).not.toBe(closedSignals.transform);

  await page.goto('/audit');
  const summaries = page.locator('details.audit-panel > summary');
  await expect(summaries).toHaveCount(3);
  const auditChevrons = await summaries.evaluateAll((nodes) => nodes.map((el) => {
    const style = getComputedStyle(el, '::before');
    return { content: style.content, width: style.width };
  }));
  for (const chevron of auditChevrons) {
    expect(chevron.content).not.toBe('none');
    expect(chevron.width).toBe('7px');
  }
});

test('command palette options never overlap on a 320px phone', async ({ page }) => {
  await page.setViewportSize({ width: 320, height: 568 });
  await mockAdmin(page);
  await page.goto('/overview');
  await page.locator('.palette-trigger').click();
  await expect(page.getByRole('dialog', { name: 'Command palette' })).toBeVisible();

  const layout = await page.evaluate(() => {
    const list = document.querySelector('.palette-list') as HTMLElement;
    const options = Array.from(document.querySelectorAll('.palette-option')) as HTMLElement[];
    return {
      optionCount: options.length,
      overflowing: options.filter((el) => el.scrollHeight > el.clientHeight + 1).map((el) => (el.textContent ?? '').trim().slice(0, 30)),
      minHeight: Math.min(...options.map((el) => Math.round(el.getBoundingClientRect().height))),
      listClientHeight: list.clientHeight,
      listScrollHeight: list.scrollHeight,
    };
  });
  expect(layout.optionCount).toBe(14);
  // Wrapped two-line options must grow their row instead of spilling into the
  // next option; the capped list then scrolls to the remaining destinations.
  expect(layout.overflowing).toEqual([]);
  expect(layout.minHeight).toBeGreaterThanOrEqual(44);
  expect(layout.listScrollHeight).toBeGreaterThan(layout.listClientHeight);
});

test('overview KPI grid balances all 16 tiles and keeps link arrows attached', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 });
  await mockAdmin(page);
  await page.goto('/overview');
  const grid = page.locator('.overview-metrics');
  await expect(grid.locator(':scope > .kpi')).toHaveCount(16);

  // 16 tiles previously auto-fit into 5+5+5+1, stranding the content-safety
  // queue tile alone on its own row at laptop widths.
  expect(await gridShape(page, '.overview-metrics')).toEqual({
    columns: 4, rows: 4, lastRowCount: 4, tileCount: 16,
  });

  const arrow = page.locator('.overview-metrics a.kpi .label span[aria-hidden="true"]').first();
  const arrowText = await arrow.textContent();
  expect(arrowText).toBe('\u00A0→');

  await page.setViewportSize({ width: 1920, height: 1080 });
  expect(await gridShape(page, '.overview-metrics')).toEqual({
    columns: 8, rows: 2, lastRowCount: 8, tileCount: 16,
  });

  await page.setViewportSize({ width: 390, height: 844 });
  expect(await gridShape(page, '.overview-metrics')).toEqual({
    columns: 2, rows: 8, lastRowCount: 2, tileCount: 16,
  });
});

test('short laptop viewports keep every destination and Sign out on screen', async ({ page }) => {
  await page.setViewportSize({ width: 1366, height: 768 });
  await mockAdmin(page);
  await page.goto('/overview');
  await expect(page.getByRole('heading', { level: 1, name: 'Overview' })).toBeVisible();

  const rail = await page.evaluate(() => {
    const sidebar = document.querySelector('.sidebar') as HTMLElement;
    const signOut = sidebar.querySelector(':scope > button') as HTMLElement;
    return {
      scrollHeight: sidebar.scrollHeight,
      clientHeight: sidebar.clientHeight,
      signOutBottom: Math.round(signOut.getBoundingClientRect().bottom),
      viewportHeight: window.innerHeight,
      links: sidebar.querySelectorAll('nav a').length,
    };
  });
  expect(rail.links).toBe(14);
  expect(rail.scrollHeight).toBeLessThanOrEqual(rail.clientHeight);
  expect(rail.signOutBottom).toBeLessThanOrEqual(rail.viewportHeight);
});

test('narrow 320px header keeps search and operator together on the first line', async ({ page }) => {
  await page.setViewportSize({ width: 320, height: 568 });
  await mockAdmin(page);
  await page.goto('/overview');
  await expect(page.locator('.who')).toBeVisible();
  const header = await page.evaluate(() => {
    const rect = (selector: string) => {
      const box = (document.querySelector(selector) as HTMLElement).getBoundingClientRect();
      return {
        left: Math.round(box.left),
        right: Math.round(box.right),
        top: Math.round(box.top),
        centerY: Math.round((box.top + box.bottom) / 2),
      };
    };
    return { trigger: rect('.palette-trigger'), who: rect('.who'), prefs: rect('.admin-preferences') };
  });
  // The wrapped line must not push the operator to the opposite edge, and
  // the wrapped preferences line starts where the search trigger starts.
  expect(header.who.left - header.trigger.right).toBeLessThanOrEqual(16);
  expect(Math.abs(header.who.centerY - header.trigger.centerY)).toBeLessThanOrEqual(1);
  expect(header.prefs.left).toBe(header.trigger.left);
  expect(header.prefs.top).toBeGreaterThan(header.trigger.top);
});

test('long drift codes wrap inside their chips at 200% text on a 320px phone', async ({ page }) => {
  await page.setViewportSize({ width: 320, height: 568 });
  await mockAdmin(page);
  await page.goto('/ops');
  const chip = page.locator('.ops-drift-list .chip', { hasText: 'MEDIA_PEER_VERSION_MISMATCH' });
  await expect(chip).toBeVisible();
  await page.addStyleTag({ content: 'html { font-size: 200% !important; }' });

  // The chip is wider than the phone card at 200% text, so the unbroken drift
  // code must wrap inside the chip instead of spilling out of its background
  // or widening the document.
  const chipBox = await chip.evaluate((el) => ({
    text: (el.textContent ?? '').trim(),
    scrollWidth: el.scrollWidth,
    clientWidth: el.clientWidth,
  }));
  expect(chipBox.text).toBe('MEDIA_PEER_VERSION_MISMATCH');
  expect(chipBox.scrollWidth).toBeLessThanOrEqual(chipBox.clientWidth + 1);
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(320);
});

test('ops and RAG metric grids hug their content instead of stretching cards', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 });
  await mockAdmin(page);

  await page.goto('/ops');
  const ops = await page.locator('.ops-grid').evaluate((grid) => {
    const cards = Array.from(grid.children) as HTMLElement[];
    return {
      align: getComputedStyle(grid).alignItems,
      firstRowHeights: cards.slice(0, 4).map((card) => Math.round(card.getBoundingClientRect().height)),
    };
  });
  expect(ops.align).toBe('start');
  expect(new Set(ops.firstRowHeights).size).toBeGreaterThan(1);

  await page.goto('/system');
  const rag = await page.locator('.rag-grid').evaluate((grid) => {
    const cards = Array.from(grid.children) as HTMLElement[];
    return {
      align: getComputedStyle(grid).alignItems,
      firstRowHeights: cards.slice(0, 5).map((card) => Math.round(card.getBoundingClientRect().height)),
    };
  });
  expect(rag.align).toBe('start');
  expect(new Set(rag.firstRowHeights).size).toBeGreaterThan(1);
});

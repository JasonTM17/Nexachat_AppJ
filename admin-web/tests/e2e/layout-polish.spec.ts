import { expect, test, type Page, type Route } from '@playwright/test';

// Layout-polish regressions measured against the real stylesheet in Chromium.
// Each test pins a visual defect that jsdom cannot observe: mid-word breaks
// inside squeezed table cells, collapsed disclosure panels without a chevron,
// overlapping command-palette rows on phones, a stranded 16th KPI tile, a
// clipped Sign out button on 768px-tall laptops, stretched metric cards,
// tall moderation filter blocks and row-action stacks, sub-24px row links,
// and sideways-scrolling queue tables on 1025–1279px desktops.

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

const usersRows = [
  {
    id: '11111111-1111-4111-8111-111111111111', phone: '+84901234567', displayName: 'Nguyễn Minh Anh',
    avatarUrl: null, email: 'minhanh@example.test', role: 'USER', suspendedAt: null, suspendedReason: null,
    createdAt: '2026-11-02T08:15:00Z', lastSeenAt: '2026-12-25T08:10:00Z', deletedAt: null,
  },
  {
    id: '22222222-2222-4222-8222-222222222222', phone: null, displayName: 'Trần Linh QA',
    avatarUrl: null, email: 'linh.qa@example.test', role: 'MODERATOR', suspendedAt: null, suspendedReason: null,
    createdAt: '2026-10-19T03:40:00Z', lastSeenAt: '2026-12-25T07:55:00Z', deletedAt: null,
  },
  {
    id: '33333333-3333-4333-8333-333333333333', phone: '+84987654321', displayName: 'Lê Quốc Bảo',
    avatarUrl: null, email: null, role: 'USER', suspendedAt: '2026-12-21T09:00:00Z',
    suspendedReason: 'Repeated spam links', createdAt: '2026-09-05T12:00:00Z',
    lastSeenAt: '2026-12-21T08:30:00Z', deletedAt: null,
  },
  {
    id: '44444444-4444-4444-8444-444444444444', phone: '+84911112222', displayName: 'Phạm Thu Hà',
    avatarUrl: null, email: 'thuha@example.test', role: 'ADMIN', suspendedAt: null, suspendedReason: null,
    createdAt: '2026-08-11T05:30:00Z', lastSeenAt: '2026-12-25T08:29:00Z', deletedAt: null,
  },
];

const pageOf = <T,>(items: T[]) => ({ items, page: 0, size: 25, total: items.length, hasMore: false });

const feedReportRows = [
  {
    id: 'fr-1', targetType: 'POST', targetId: 'p-spam-123456', reason: 'SPAM',
    details: 'Posted the same link five times',
    messageSnapshot: 'Cheap followers, tap the link in my profile', status: 'OPEN',
    createdAt: '2026-12-25T06:30:00Z', reporterId: 'staff-2', reporterName: 'Trần Linh QA',
    authorId: 'user-1', authorName: 'Mai', targetBody: 'Cheap followers, tap the link in my profile',
    targetDeleted: false, targetHidden: false, targetCreatedAt: '2026-12-25T06:00:00Z',
    targetHasVideo: false, shortVideo: false, targetChanged: false,
    assigneeId: null, assigneeName: null, assignmentRevision: 0,
  },
];

const safetyReportRows = [
  {
    id: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa', targetType: 'MESSAGE', targetId: 'm-1',
    reason: 'HARASSMENT', details: 'Repeated insult',
    messageSnapshot: 'Nobody wants you in this group', snapshotReporterProvided: true,
    status: 'OPEN', createdAt: '2026-12-25T06:30:00Z', reporterId: 'staff-2',
    reporterName: 'Trần Linh QA', assigneeId: null, assigneeName: null, assignmentRevision: 0,
    targetUserId: 'user-1', targetUserName: 'Mai', targetUserDeleted: false,
    targetUserSuspended: false, conversationId: 'c-1', conversationType: 'GROUP',
    conversationName: 'Team', senderId: 'user-1', senderName: 'Mai', messageType: 'TEXT',
    messageSeq: 42, targetCreatedAt: '2026-12-25T06:00:00Z', targetDeleted: false,
    targetExpired: false, overdue: true, slaDueAt: '2026-12-26T06:30:00Z',
  },
];

const botRows = [
  {
    id: '11111111-1111-4111-8111-111111111111', username: 'alpha_bot', displayName: 'Alpha Bot',
    description: 'Answers support questions', kind: 'EXTERNAL', enabled: true,
    adminDisabled: false, deleted: false, adminDisabledAt: null, adminDisabledReason: null,
    ownerId: 'user-1', ownerDisplayName: 'Owner One', ownerEmail: null,
    createdAt: '2026-12-23T10:00:00Z', commandCount: 2, installCount: 3,
    credentialActive: true, credentialGeneration: 1,
    delivery: {
      mode: 'WEBHOOK', webhookEndpoint: 'https://bot.example.test/hook', secretConfigured: true,
      pendingUpdateCount: 2, inFlightUpdateCount: 0, lastSuccessAt: '2026-12-23T09:55:00Z',
      lastErrorAt: null, lastErrorCode: null, nextRetryAt: null, generation: 4,
    },
  },
];

const e2eeConversationRows = [
  {
    conversationId: '11111111-1111-4111-8111-111111111111',
    members: [
      { id: 'user-1', displayName: 'An' },
      { id: 'user-2', displayName: 'Binh' },
    ],
    e2eeEnabled: true, e2eeVersion: 2, encryptedMessageCount: 42,
    createdAt: '2026-12-20T00:00:00Z', lastMessageAt: '2026-12-22T07:00:00Z',
  },
];

const e2eeDeviceRows = [
  {
    id: '99999999-9999-4999-8999-999999999999', userId: 'user-1', userName: 'Alice',
    fingerprint: 'AAAA:BBBB:CCCC:DDDD:EEEE:FFFF',
    signingKeyFingerprint: '1111:2222:3333:4444:5555:6666',
    supportsV2: true, createdAt: '2026-12-20T00:00:00Z',
    revokedAt: null, revokedBy: null, revokeReason: null,
  },
  {
    id: '88888888-8888-4888-8888-888888888888', userId: 'user-2', userName: 'Bob',
    fingerprint: '9999:8888:7777:6666:5555:4444', signingKeyFingerprint: null,
    supportsV2: false, createdAt: '2026-12-18T00:00:00Z',
    revokedAt: '2026-12-21T09:00:00Z', revokedBy: 'admin-9', revokeReason: 'Lost device',
  },
];

const e2eeHistoryRows = [
  {
    id: 10, revision: 4, actorId: 'staff-1', actorName: 'Nguyễn An', actorRole: 'ADMIN',
    before: { revision: 3, activationEnabled: false, activationOverride: null, requireV2: false, settingsUiEnabled: false, settingsUiOverride: null, maxActiveDevices: 10 },
    after: { revision: 4, activationEnabled: true, activationOverride: true, requireV2: true, settingsUiEnabled: false, settingsUiOverride: null, maxActiveDevices: 12 },
    reason: 'Initial rollout', createdAt: '2026-12-22T08:05:00Z',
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
    if (tail === 'users') {
      return json(route, { ...pageOf(usersRows), summary: { total: 4, active: 3, suspended: 1, deleted: 0 } });
    }
    if (tail === 'users/deleted') return json(route, []);
    if (/^users\/[0-9a-f-]+$/.test(tail)) {
      return json(route, {
        user: usersRows[0], deviceCount: 3, e2eeDeviceCount: 2, sessionCount: 2, conversationCount: 14, alertCount: 1,
      });
    }
    if (tail === 'e2ee') return json(route, e2eeSnapshot);
    if (tail === 'e2ee/conversations') return json(route, pageOf(e2eeConversationRows));
    if (tail === 'e2ee/devices') return json(route, pageOf(e2eeDeviceRows));
    if (tail === 'e2ee/over-cap') {
      return json(route, { maxActiveDevices: 5, ...pageOf([]) });
    }
    if (tail === 'e2ee/policy/history') return json(route, pageOf(e2eeHistoryRows));
    if (tail === 'feed/reports') {
      return json(route, {
        ...pageOf(feedReportRows),
        summary: { open: 15, reviewed: 3, dismissed: 2, overdue: 4, unassigned: 9, total: 20, slaHours: 24 },
      });
    }
    if (tail === 'reports') {
      return json(route, {
        ...pageOf(safetyReportRows),
        summary: { open: 7, reviewed: 1, dismissed: 0, overdue: 2, unassigned: 5, total: 8, slaHours: 24 },
      });
    }
    if (tail === 'bots') {
      return json(route, {
        ...pageOf(botRows),
        summary: {
          total: 1, builtin: 0, external: 1, enabled: 1, disabled: 0, adminDisabled: 0,
          deleted: 0, webhook: 1, polling: 0, pendingUpdates: 2, inFlightUpdates: 0,
          deliveryErrors: 0,
        },
      });
    }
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
  await page.evaluate(async () => {
    const palette = document.querySelector('.palette');
    if (palette) {
      await Promise.all(palette.getAnimations().map((a) => a.finished.catch(() => {})));
    }
  });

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

test('overview leads with four headline KPIs, groups the 12 counters compactly and keeps charts above the fold', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 });
  await mockAdmin(page);
  await page.goto('/overview');
  const grid = page.locator('.overview-metrics');
  // Every metric is still rendered exactly once: 4 headline + 12 counters.
  await expect(grid.locator('.kpi')).toHaveCount(16);
  await expect(page.locator('.overview-headline > .kpi')).toHaveCount(4);
  await expect(page.locator('.overview-counters > .kpi')).toHaveCount(12);
  for (const label of ['Signups today', 'Active today', 'Messages today', 'Open alerts']) {
    await expect(page.locator('.overview-headline')).toContainText(label);
  }
  for (const label of ['Active 7 days', 'Calls now', 'Database', 'Content safety queue']) {
    await expect(page.locator('.overview-counters')).toContainText(label);
    await expect(page.locator('.overview-headline')).not.toContainText(label);
  }

  // The headline row spans the width once; the counter strip forms two even
  // rows of six instead of four identical rows of KPI cards.
  expect(await gridShape(page, '.overview-headline')).toEqual({
    columns: 4, rows: 1, lastRowCount: 4, tileCount: 4,
  });
  expect(await gridShape(page, '.overview-counters')).toEqual({
    columns: 6, rows: 2, lastRowCount: 6, tileCount: 12,
  });

  const arrow = page.locator('.overview-headline a.kpi .label span[aria-hidden="true"]').first();
  const arrowText = await arrow.textContent();
  expect(arrowText).toBe('\u00A0→');

  // Headline numbers are materially larger than the compact counters, and
  // both trend chart cards sit fully above the fold at 1440x900.
  const fold = await page.evaluate(() => {
    const valueSize = (selector: string) =>
      parseFloat(getComputedStyle(document.querySelector(selector) as Element).fontSize);
    const charts = Array.from(document.querySelectorAll('.chart-row .chart-card')) as HTMLElement[];
    return {
      heroValue: valueSize('.overview-headline .kpi .value'),
      compactValue: valueSize('.overview-counters .kpi .value'),
      chartTops: charts.map((chart) => Math.round(chart.getBoundingClientRect().top)),
      chartBottoms: charts.map((chart) => Math.round(chart.getBoundingClientRect().bottom)),
      sparks: charts.map((chart) => Math.round((chart.querySelector('svg.spark') as Element).getBoundingClientRect().top)),
    };
  });
  expect(fold.heroValue).toBeGreaterThanOrEqual(fold.compactValue * 1.5);
  expect(fold.chartTops.every((top) => top < 650), `chart tops ${fold.chartTops}`).toBe(true);
  expect(fold.chartBottoms.every((bottom) => bottom <= 900), `chart bottoms ${fold.chartBottoms}`).toBe(true);

  // 1366x768 laptops still see the chart headings and sparklines start in view.
  await page.setViewportSize({ width: 1366, height: 768 });
  const laptop = await page.evaluate(() => {
    const charts = Array.from(document.querySelectorAll('.chart-row .chart-card')) as HTMLElement[];
    return {
      tops: charts.map((chart) => Math.round(chart.getBoundingClientRect().top)),
      sparks: charts.map((chart) => Math.round((chart.querySelector('svg.spark') as Element).getBoundingClientRect().top)),
    };
  });
  expect(laptop.tops.every((top) => top < 700), `1366 chart tops ${laptop.tops}`).toBe(true);
  expect(laptop.sparks.every((top) => top < 768), `1366 spark tops ${laptop.sparks}`).toBe(true);

  // Wide monitors keep the same calm two-tier hierarchy.
  await page.setViewportSize({ width: 1920, height: 1080 });
  expect(await gridShape(page, '.overview-headline')).toEqual({
    columns: 4, rows: 1, lastRowCount: 4, tileCount: 4,
  });
  expect(await gridShape(page, '.overview-counters')).toEqual({
    columns: 6, rows: 2, lastRowCount: 6, tileCount: 12,
  });

  // Narrow desktops reflow the counter strip to 4 x 3 instead of overflowing.
  await page.setViewportSize({ width: 1025, height: 768 });
  expect(await gridShape(page, '.overview-counters')).toEqual({
    columns: 4, rows: 3, lastRowCount: 4, tileCount: 12,
  });
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(1025);

  await page.setViewportSize({ width: 390, height: 844 });
  expect(await gridShape(page, '.overview-headline')).toEqual({
    columns: 2, rows: 2, lastRowCount: 2, tileCount: 4,
  });
  expect(await gridShape(page, '.overview-counters')).toEqual({
    columns: 2, rows: 6, lastRowCount: 2, tileCount: 12,
  });
});

test('audit table fits 1025-1440px without sideways scroll, keeps IPv6 readable and never splits Show full', async ({ page }) => {
  await mockAdmin(page);
  const measure = () => page.evaluate(() => {
    const wrap = document.querySelector('.table-wrap.responsive-cards') as HTMLElement;
    const rows = Array.from(wrap.querySelectorAll('tbody tr')) as HTMLElement[];
    const first = rows[0];
    const detail = first.querySelector('td.audit-detail-col') as HTMLElement;
    const ipCell = first.querySelector('td.audit-ip-col') as HTMLElement;
    const toggle = detail.querySelector('.btn') as HTMLElement | null;
    const lineTops = (el: Element | null) => {
      if (!el) return [] as number[];
      const range = document.createRange();
      range.selectNodeContents(el);
      return Array.from(new Set(
        Array.from(range.getClientRects())
          .filter((r) => r.width > 0 && r.height > 0)
          .map((r) => Math.round(r.top)),
      ));
    };
    return {
      wrapOverflow: wrap.scrollWidth - wrap.clientWidth,
      docWidth: document.documentElement.scrollWidth,
      maxRowH: Math.max(...rows.map((r) => Math.round(r.getBoundingClientRect().height))),
      ipVisible: getComputedStyle(ipCell).display !== 'none',
      ipLines: lineTops(ipCell).length,
      ipOverflow: ipCell.scrollWidth - ipCell.clientWidth,
      detailVisible: getComputedStyle(detail).display !== 'none',
      toggle: toggle
        ? {
            lines: lineTops(toggle).length,
            height: Math.round(toggle.getBoundingClientRect().height),
            right: toggle.getBoundingClientRect().right,
            cellRight: detail.getBoundingClientRect().right,
          }
        : null,
    };
  });

  for (const width of [1025, 1100, 1180, 1280, 1366, 1440]) {
    await page.setViewportSize({ width, height: 768 });
    await page.goto('/audit');
    await expect(page.getByText('ALERT_RESOLVE', { exact: true })).toBeVisible();
    const m = await measure();
    expect(m.wrapOverflow, `audit table scrolls sideways at ${width}px`).toBeLessThanOrEqual(1);
    expect(m.docWidth, `audit page overflows at ${width}px`).toBeLessThanOrEqual(width);
    expect(m.maxRowH, `audit row height at ${width}px`).toBeLessThan(160);
    expect(m.ipVisible, `IP column hidden at ${width}px`).toBe(true);
    // IPv6 wraps only at colon boundaries (2-4 readable chunks), never as a
    // near-vertical character stack and never wider than its cell.
    expect(m.ipLines, `IPv6 chunk lines at ${width}px`).toBeLessThanOrEqual(width <= 1100 ? 4 : width < 1280 ? 2 : 3);
    expect(m.ipOverflow).toBeLessThanOrEqual(1);
    if (width < 1280) {
      // Narrow desktops fold away the wide JSON detail column; cards at
      // <=1024 still show it and 1440 restores it.
      await expect(page.getByRole('columnheader', { name: 'Detail', exact: true })).toBeHidden();
      expect(m.detailVisible, `Detail still shown at ${width}px`).toBe(false);
    } else {
      await expect(page.getByRole('columnheader', { name: 'Detail', exact: true })).toBeVisible();
      expect(m.detailVisible, `Detail hidden at ${width}px`).toBe(true);
      expect(m.toggle, `Show full missing at ${width}px`).not.toBeNull();
      expect(m.toggle!.lines, `Show full wrapped mid-token at ${width}px`).toBe(1);
      expect(m.toggle!.height).toBeLessThanOrEqual(40);
      expect(m.toggle!.right).toBeLessThanOrEqual(m.toggle!.cellRight + 1);
    }
  }

  // Every audit column, including Detail and IP, stays visible on 1440.
  await page.setViewportSize({ width: 1440, height: 900 });
  await page.goto('/audit');
  for (const name of ['Time', 'Actor', 'Action', 'Target', 'Reason', 'IP', 'Detail']) {
    await expect(page.getByRole('columnheader', { name, exact: true })).toBeVisible();
  }

  // Phone cards surface the folded IP and Detail cells in full.
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto('/audit');
  const card = page.locator('.table-wrap.responsive-cards tbody tr').first();
  await expect(card.locator('td[data-label="IP"]')).toBeVisible();
  await expect(card.locator('td[data-label="Detail"]')).toBeVisible();
  await expect(card.locator('td[data-label="IP"]')).toContainText('2001:db8:1234:5678:9abc:def0:1234:5678');
});

test('audit card reflow keeps IPv6 in one flowing block at 1024px and 390px', async ({ page }) => {
  await mockAdmin(page);

  // Card mode turns every direct child of a <td> into its own grid row. The
  // IPv6 colon chunks used to be eight direct <span> children, so the address
  // stacked as eight one-chunk rows and the first card inflated to ~620px at
  // 1024px and ~702px at 390px. The wrapper must keep the cell at one value
  // child whose text flows across at most a couple of lines.
  const measureCard = () => page.evaluate(() => {
    const wrap = document.querySelector('.table-wrap.responsive-cards') as HTMLElement;
    const first = wrap.querySelector('tbody tr') as HTMLElement;
    const ipCell = first.querySelector('td.audit-ip-col') as HTMLElement;
    const value = ipCell.querySelector('.audit-ip-value') as HTMLElement | null;
    const parts = Array.from(ipCell.querySelectorAll('.audit-ip-value > span')) as HTMLElement[];
    const clusterLines = (tops: number[]) => {
      const sorted = [...tops].sort((a, b) => a - b);
      let lines = 0;
      let anchor: number | null = null;
      for (const top of sorted) {
        if (anchor === null || top - anchor > 3) {
          lines += 1;
          anchor = top;
        }
      }
      return lines;
    };
    let valueLineCount = 0;
    if (value) {
      const range = document.createRange();
      range.selectNodeContents(value);
      const rects = Array.from(range.getClientRects()).filter((r) => r.width > 0 && r.height > 0);
      valueLineCount = clusterLines(rects.map((r) => r.top));
    }
    const cells = Array.from(first.children).map((td) => ({
      label: td.getAttribute('data-label'),
      visible: td.getBoundingClientRect().width > 1 && td.getBoundingClientRect().height > 1,
    }));
    return {
      cardH: Math.round(first.getBoundingClientRect().height),
      wrapOverflow: wrap.scrollWidth - wrap.clientWidth,
      docWidth: document.documentElement.scrollWidth,
      cells,
      ipDisplay: getComputedStyle(ipCell).display,
      ipText: (ipCell.textContent ?? '').replace(/\s+/g, ' ').trim(),
      ipCellH: Math.round(ipCell.getBoundingClientRect().height),
      ipOverflow: ipCell.scrollWidth - ipCell.clientWidth,
      ipChildCount: ipCell.children.length,
      valueCount: ipCell.querySelectorAll('.audit-ip-value').length,
      valueTag: value ? value.tagName : null,
      valueText: value ? (value.textContent ?? '').trim() : null,
      valueLines: valueLineCount,
      partCount: parts.length,
      partLines: clusterLines(parts.map((part) => part.getBoundingClientRect().top)),
    };
  });

  for (const [width, height, maxCardH] of [[1024, 768, 470], [390, 844, 600]] as const) {
    await page.setViewportSize({ width, height });
    await page.goto('/audit');
    await expect(page.getByText('ALERT_RESOLVE', { exact: true })).toBeVisible();
    const m = await measureCard();
    // All seven cards keep their label and stay visible at <=1024px.
    expect(m.cells.map((cell) => cell.label)).toEqual(
      ['Time', 'Actor', 'Action', 'Target', 'Reason', 'IP', 'Detail'],
    );
    expect(m.cells.every((cell) => cell.visible), `card cells hidden at ${width}px`).toBe(true);
    expect(m.ipDisplay).toBe('grid');
    // The IP cell has exactly one value child: the wrapper, not eight spans.
    expect(m.valueCount, `IPv6 wrappers at ${width}px`).toBe(1);
    expect(m.valueTag, `IPv6 wrapper tag at ${width}px`).toBe('SPAN');
    expect(m.ipChildCount, `IP cell grid children at ${width}px`).toBe(1);
    expect(m.ipText).toBe('2001:db8:1234:5678:9abc:def0:1234:5678');
    expect(m.valueText).toBe('2001:db8:1234:5678:9abc:def0:1234:5678');
    // Eight colon chunks still exist, but they share 1-2 flowing lines instead
    // of eight stacked grid rows.
    expect(m.partCount, `IPv6 colon parts at ${width}px`).toBe(8);
    expect(m.partLines, `IPv6 stacked part rows at ${width}px`).toBeLessThanOrEqual(2);
    expect(m.valueLines, `IPv6 flowing lines at ${width}px`).toBeGreaterThan(0);
    expect(m.valueLines, `IPv6 flowing lines at ${width}px`).toBeLessThanOrEqual(3);
    expect(m.ipOverflow, `IPv6 overflows its cell at ${width}px`).toBeLessThanOrEqual(1);
    expect(m.ipCellH, `IP card cell height at ${width}px`).toBeLessThan(100);
    expect(m.cardH, `first audit card height at ${width}px`).toBeLessThan(maxCardH);
    expect(m.wrapOverflow, `audit card wrap scrolls sideways at ${width}px`).toBeLessThanOrEqual(1);
    expect(m.docWidth, `audit page overflows at ${width}px`).toBeLessThanOrEqual(width);
  }

  // Desktop 1280 keeps the Detail column, the non-wrapping "Show full" and the
  // colon-chunk IPv6 wrapping inside a zero-overflow table.
  await page.setViewportSize({ width: 1280, height: 768 });
  await page.goto('/audit');
  await expect(page.getByText('ALERT_RESOLVE', { exact: true })).toBeVisible();
  await expect(page.getByRole('columnheader', { name: 'Detail', exact: true })).toBeVisible();
  const desktop = await page.evaluate(() => {
    const wrap = document.querySelector('.table-wrap.responsive-cards') as HTMLElement;
    const first = wrap.querySelector('tbody tr') as HTMLElement;
    const ipCell = first.querySelector('td.audit-ip-col') as HTMLElement;
    const detail = first.querySelector('td.audit-detail-col') as HTMLElement;
    const toggle = detail.querySelector('.btn') as HTMLElement;
    const range = document.createRange();
    range.selectNodeContents(ipCell);
    const ipTops = Array.from(range.getClientRects())
      .filter((r) => r.width > 0 && r.height > 0)
      .map((r) => Math.round(r.top));
    return {
      wrapOverflow: wrap.scrollWidth - wrap.clientWidth,
      rowH: Math.round(first.getBoundingClientRect().height),
      ipValueCount: ipCell.querySelectorAll('.audit-ip-value').length,
      ipLines: new Set(ipTops).size,
      ipOverflow: ipCell.scrollWidth - ipCell.clientWidth,
      detailVisible: getComputedStyle(detail).display !== 'none',
      toggleHeight: Math.round(toggle.getBoundingClientRect().height),
      toggleLines: (() => {
        const toggleRange = document.createRange();
        toggleRange.selectNodeContents(toggle);
        return new Set(
          Array.from(toggleRange.getClientRects())
            .filter((r) => r.width > 0 && r.height > 0)
            .map((r) => Math.round(r.top)),
        ).size;
      })(),
    };
  });
  expect(desktop.wrapOverflow, 'audit table scrolls sideways at 1280px').toBeLessThanOrEqual(1);
  expect(desktop.rowH, 'audit row height at 1280px').toBeLessThan(160);
  expect(desktop.detailVisible, 'Detail column hidden at 1280px').toBe(true);
  expect(desktop.ipValueCount).toBe(1);
  expect(desktop.ipLines, 'IPv6 lines at 1280px').toBeLessThanOrEqual(3);
  expect(desktop.ipOverflow).toBeLessThanOrEqual(1);
  expect(desktop.toggleLines, '"Show full" wrapped at 1280px').toBe(1);
  expect(desktop.toggleHeight).toBeLessThanOrEqual(40);
});

test('reports summary balances 3x2 at 1025 and users keeps emails whole with grouped timestamps', async ({ page }) => {
  await mockAdmin(page);
  await page.setViewportSize({ width: 1025, height: 768 });
  await page.goto('/reports');
  await expect(page.locator('.summary-grid')).toBeVisible();
  // Six counters previously wrapped 5 + 1, stranding "Total" on its own row.
  expect(await gridShape(page, '.summary-grid')).toEqual({
    columns: 3, rows: 2, lastRowCount: 3, tileCount: 6,
  });
  const reportWrap = await page.locator('.table-wrap').first().evaluate((el) => el.scrollWidth - el.clientWidth);
  expect(reportWrap).toBeLessThanOrEqual(1);

  await page.setViewportSize({ width: 1180, height: 768 });
  await page.goto('/reports');
  await expect(page.locator('.summary-grid')).toBeVisible();
  expect(await gridShape(page, '.summary-grid')).toEqual({
    columns: 6, rows: 1, lastRowCount: 6, tileCount: 6,
  });

  await page.setViewportSize({ width: 1025, height: 768 });
  await page.goto('/users');
  await expect(page.getByText('Nguyễn Minh Anh')).toBeVisible();
  const users = await page.evaluate(() => {
    const linesOf = (el: Element) => {
      const node = el.firstChild;
      if (!node || node.nodeType !== Node.TEXT_NODE) return [] as string[];
      const text = node.textContent ?? '';
      const range = document.createRange();
      const lines: string[] = [];
      let top: number | null = null;
      let current = '';
      for (let i = 0; i < text.length; i += 1) {
        range.setStart(node, i);
        range.setEnd(node, i + 1);
        const t = Math.round(range.getBoundingClientRect().top);
        if (top === null || Math.abs(t - top) > 2) {
          if (current) lines.push(current);
          current = text[i];
          top = t;
        } else {
          current += text[i];
        }
      }
      if (current) lines.push(current);
      return lines;
    };
    const wrap = document.querySelector('.table-wrap.responsive-cards') as HTMLElement;
    const rows = Array.from(wrap.querySelectorAll('tbody tr')) as HTMLElement[];
    return {
      wrapOverflow: wrap.scrollWidth - wrap.clientWidth,
      maxRowH: Math.max(...rows.map((r) => Math.round(r.getBoundingClientRect().height))),
      emails: Array.from(wrap.querySelectorAll('.user-email')).map((el) => linesOf(el)),
      times: Array.from(wrap.querySelectorAll('td.col-joined, td.col-seen')).map((el) => linesOf(el)),
    };
  });
  expect(users.wrapOverflow).toBeLessThanOrEqual(1);
  expect(users.maxRowH).toBeLessThan(120);
  expect(users.emails.length).toBeGreaterThan(0);
  for (const email of users.emails) {
    expect(email.length, `email "${email.join('')}" splits mid-token`).toBe(1);
  }
  // Timestamps may wrap after the date at 1025px, but the clock and zone stay
  // together: no line may start with the AM/PM marker or the zone name.
  for (const lines of users.times) {
    expect(lines.length).toBeGreaterThan(0);
    for (const line of lines) {
      expect(line.trim(), `timestamp fragment "${line.trim()}" stranded`).not.toMatch(/^(AM|PM|GMT|UTC)/);
    }
  }

  // Phone cards still surface every cell for the same accounts.
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto('/users');
  await expect(page.locator('.users-table .user-email').first()).toBeVisible();
  await expect(page.locator('.users-table .user-email').first()).toHaveText('minhanh@example.test');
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

test('moderation filters collapse behind a counted 44px toggle on phones', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await mockAdmin(page);
  await page.goto('/moderation');
  await expect(page.getByText('IMPERSONATION', { exact: true })).toBeVisible();

  // Matches both "Filters" and the counted "Filters (1)" label after a filter is applied.
  const toggle = page.getByRole('button', { name: /^Filters( \(\d+\))?$/ });
  await expect(toggle).toBeVisible();
  await expect(toggle).toHaveAccessibleName('Filters');
  await expect(toggle).toHaveAttribute('aria-expanded', 'false');
  await expect(toggle).toHaveAttribute('aria-controls', 'moderation-filters');
  const toggleBox = await toggle.boundingBox();
  expect(toggleBox).not.toBeNull();
  expect(toggleBox!.height).toBeGreaterThanOrEqual(44);

  const controls = page.locator('#moderation-filters');
  await expect(controls).toBeHidden();
  // Collapsed by default, so the first queue card already sits in the phone viewport.
  const firstRowTop = await page.locator('.moderation-table tbody tr').first()
    .evaluate((el) => el.getBoundingClientRect().top);
  expect(firstRowTop).toBeLessThan(844);

  const chevron = await toggle.evaluate((el) => {
    const style = getComputedStyle(el, '::after');
    return { content: style.content, width: style.width, transform: style.transform };
  });
  expect(chevron.content).not.toBe('none');
  expect(chevron.width).toBe('7px');

  await toggle.click();
  await expect(toggle).toHaveAttribute('aria-expanded', 'true');
  await expect(controls).toBeVisible();
  await expect(toggle).toBeFocused();
  await expect.poll(
    () => toggle.evaluate((el) => getComputedStyle(el, '::after').transform),
    { timeout: 3_000 },
  ).not.toBe(chevron.transform);

  // A filter applied while open is counted on the toggle once it collapses again.
  const alertSource = controls.getByRole('checkbox', { name: 'Alert', exact: true });
  await alertSource.click();
  await expect(alertSource).toBeChecked();
  await expect(page).toHaveURL(/sources=ALERT/);
  await toggle.click();
  await expect(toggle).toHaveAccessibleName('Filters (1)');
  await expect(toggle).toHaveAttribute('aria-expanded', 'false');
  await expect(controls).toBeHidden();
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);

  // 200% text on a 320px phone keeps the toggle target and the page width intact.
  await page.setViewportSize({ width: 320, height: 700 });
  await page.addStyleTag({ content: 'html { font-size: 200% !important; }' });
  await expect(toggle).toBeVisible();
  expect((await toggle.boundingBox())!.height).toBeGreaterThanOrEqual(44);
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(320);
});

test('moderation filters stay expanded without a toggle on desktop', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 });
  await mockAdmin(page);
  await page.goto('/moderation');
  await expect(page.getByText('IMPERSONATION', { exact: true })).toBeVisible();
  await expect(page.locator('.filters-toggle')).toBeHidden();
  await expect(page.locator('#moderation-filters')).toBeVisible();
  await expect(page.getByRole('checkbox', { name: 'Alert', exact: true })).toBeVisible();
  // Rescan is a page action, not a filter, so it stays visible outside the panel.
  await expect(page.getByRole('button', { name: 'Rescan content' })).toBeVisible();
});

test('feed and report row actions form a compact two-up grid on desktop and cards', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 });
  await mockAdmin(page);

  for (const [path, actionCount, rowLimit] of [
    ['/feed', 5, 170],
    ['/reports', 6, 200],
  ] as const) {
    await page.goto(path);
    const actionRow = page.locator('.feed-table tbody td.col-actions .action-row').first();
    await expect(actionRow).toBeVisible();
    const desktop = await actionRow.evaluate((row) => {
      const styles = getComputedStyle(row);
      const buttons = Array.from(row.children) as HTMLElement[];
      const primary = row.querySelector('.btn.primary') as HTMLElement | null;
      return {
        display: styles.display,
        columns: styles.gridTemplateColumns.split(' ').filter(Boolean).length,
        buttons: buttons.length,
        heights: buttons.map((button) => Math.round(button.getBoundingClientRect().height)),
        primaryWidth: primary ? Math.round(primary.getBoundingClientRect().width) : null,
        rowWidth: Math.round(row.getBoundingClientRect().width),
        rowHeight: Math.round(row.getBoundingClientRect().height),
      };
    });
    expect(desktop.display).toBe('grid');
    expect(desktop.columns).toBe(2);
    expect(desktop.buttons).toBe(actionCount);
    // Compact buttons keep every label on one line at desktop width.
    expect(desktop.heights.every((height) => height <= 40)).toBe(true);
    // The primary decision spans the full row, ending on a clean bottom edge.
    expect(desktop.primaryWidth).toBeGreaterThanOrEqual(desktop.rowWidth - 2);
    // At most four grid rows (two pairs, one leftover secondary, one primary).
    expect(desktop.rowHeight).toBeLessThanOrEqual(actionCount >= 6 ? 170 : 130);
    const firstRowHeight = await page.locator('.feed-table tbody tr').first()
      .evaluate((tr) => Math.round(tr.getBoundingClientRect().height));
    expect(firstRowHeight).toBeLessThan(rowLimit);
  }

  await page.setViewportSize({ width: 390, height: 844 });
  for (const [path, actionCount] of [['/feed', 5], ['/reports', 6]] as const) {
    await page.goto(path);
    const actionRow = page.locator('.feed-table tbody td.col-actions .action-row').first();
    await actionRow.scrollIntoViewIfNeeded();
    const mobile = await actionRow.evaluate((row) => {
      const buttons = Array.from(row.children) as HTMLElement[];
      const rects = buttons.map((button) => button.getBoundingClientRect());
      return {
        count: buttons.length,
        columns: getComputedStyle(row).gridTemplateColumns.split(' ').filter(Boolean).length,
        firstRowCount: rects.filter((rect) => Math.round(rect.top) === Math.round(rects[0].top)).length,
        heights: rects.map((rect) => Math.round(rect.height)),
        firstWidth: Math.round(rects[0].width),
      };
    });
    expect(mobile.count).toBe(actionCount);
    expect(mobile.columns).toBe(2);
    expect(mobile.firstRowCount).toBe(2);
    expect(mobile.heights.every((height) => height <= 44)).toBe(true);
    expect(mobile.firstWidth).toBeGreaterThanOrEqual(140);
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
  }
});

test('inline row links in tables and cards keep a 24px pointer target', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 });
  await mockAdmin(page);
  const routes = ['/feed', '/reports', '/bots', '/e2ee'];

  for (const path of routes) {
    await page.goto(path);
    const links = page.locator('.row-link');
    await expect(links.first()).toBeVisible();
    const heights = await links.evaluateAll((nodes) => nodes
      .filter((el) => {
        const rect = el.getBoundingClientRect();
        return rect.width > 0 && rect.height > 0;
      })
      .map((el) => ({ text: (el.textContent ?? '').trim(), height: el.getBoundingClientRect().height })));
    expect(heights.length, `${path} row links`).toBeGreaterThan(0);
    for (const link of heights) {
      expect(link.height, `${path} link "${link.text}" at 1440px`).toBeGreaterThanOrEqual(24);
    }
  }

  await page.setViewportSize({ width: 390, height: 844 });
  for (const path of routes) {
    await page.goto(path);
    const links = page.locator('.row-link');
    await expect(links.first()).toBeVisible();
    const minHeight = await links.evaluateAll((nodes) => Math.min(
      ...nodes
        .filter((el) => el.getBoundingClientRect().height > 0)
        .map((el) => el.getBoundingClientRect().height),
    ));
    expect(minHeight, `${path} card link at 390px`).toBeGreaterThanOrEqual(24);
    const heightOf = await page.locator('.row-link').first().evaluate((el) => el.getBoundingClientRect().height);
    expect(heightOf, `${path} card link at 390px`).toBeGreaterThanOrEqual(24);
  }
});

test('wide queues fit without sideways scroll from 1025px and keep every column at 1440px', async ({ page }) => {
  await mockAdmin(page);
  const routes = ['/feed', '/reports', '/moderation', '/e2ee', '/bots', '/audit'];

  for (const width of [1440, 1366, 1280, 1180, 1025]) {
    await page.setViewportSize({ width, height: 900 });
    for (const path of routes) {
      await page.goto(path);
      await expect(page.locator('.table-wrap').first()).toBeVisible();
      const wraps = await page.locator('.table-wrap').evaluateAll((nodes) => nodes.map((el) => ({
        client: el.clientWidth,
        scroll: el.scrollWidth,
      })));
      expect(wraps.length, `${path} tables`).toBeGreaterThan(0);
      for (const wrap of wraps) {
        expect(wrap.scroll, `${path} at ${width}px scrolls sideways`).toBeLessThanOrEqual(wrap.client + 1);
      }
    }
  }

  // 1440 keeps every column, including the ones that fold away on narrow desktops.
  await page.setViewportSize({ width: 1440, height: 900 });
  await page.goto('/feed');
  for (const name of ['Type', 'Reporter', 'Target ID', 'State']) {
    await expect(page.getByRole('columnheader', { name, exact: true })).toBeVisible();
  }
  await page.goto('/e2ee');
  for (const name of ['Registered', 'Revoked', 'Revoked by', 'Revoke reason']) {
    await expect(page.getByRole('columnheader', { name, exact: true })).toBeVisible();
  }

  // At 1180 the lowest-priority columns fold away instead of scrolling the table...
  await page.setViewportSize({ width: 1180, height: 900 });
  await page.goto('/feed');
  await expect(page.getByRole('columnheader', { name: 'Content', exact: true })).toBeVisible();
  await expect(page.getByRole('columnheader', { name: 'Reporter', exact: true })).toBeHidden();
  await page.goto('/moderation');
  await expect(page.getByRole('columnheader', { name: 'Summary', exact: true })).toBeVisible();
  await expect(page.getByRole('columnheader', { name: 'Category', exact: true })).toBeHidden();
  await expect(page.getByRole('columnheader', { name: 'Status', exact: true })).toBeVisible();

  // ...while phone cards still surface those folded cells.
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto('/feed');
  await expect(page.locator('.feed-table tbody tr').first().locator('td[data-label="Reporter"]')).toBeVisible();
  await page.goto('/moderation');
  await expect(page.locator('.moderation-table tbody tr').first().locator('td[data-label="Category"]')).toBeVisible();
});

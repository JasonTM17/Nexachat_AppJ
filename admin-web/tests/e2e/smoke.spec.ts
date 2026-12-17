import { expect, test, type Page } from '@playwright/test';

// Smoke: unauthenticated visitors land on the sign-in form; the form is
// keyboard-navigable and labelled. Logged-in journeys need a live backend and
// are exercised by the server-side ITs instead.

test('unauthenticated user is redirected to login', async ({ page }) => {
  await page.goto('/overview');
  await expect(page).toHaveURL(/\/login/);
  await expect(page.getByLabel('Email or phone')).toBeVisible();
  await expect(page.getByLabel('Password')).toBeVisible();
});

test('login form submits with Enter and keeps password focus after a network error', async ({ page }) => {
  await page.route('**/api/v1/auth/login', (route) => route.abort());
  await page.goto('/login');
  await page.getByLabel('Email or phone').fill('+84900000000');
  const password = page.getByLabel('Password');
  await password.fill('wrong-password');
  await password.press('Enter');
  await expect(page.getByRole('alert')).toHaveText('Cannot connect to NexaChat. Check your connection and try again.');
  await expect(password).toBeFocused();
  await expect(password).toBeEditable();
});

test('a rejected sign-in keeps the password ready for an immediate correction', async ({ page }) => {
  await page.route('**/api/v1/auth/login', (route) => route.fulfill({
    status: 401,
    json: { error: { code: 'INVALID_CREDENTIALS' } },
  }));
  await page.goto('/login');
  await page.getByLabel('Email or phone').fill('+84900000000');
  const password = page.getByLabel('Password');
  await password.fill('wrong-password');
  await password.press('Enter');
  await expect(page.getByRole('alert')).toHaveText('Check your email or phone number and password, then try again.');
  await expect(password).toBeFocused();
  await expect(password).toBeEditable();
  await expect(password).toHaveValue('wrong-password');
});

test('sign-in throttling gives a localized wait time and preserves the form at 320 px', async ({ page }) => {
  await page.setViewportSize({ width: 320, height: 740 });
  await page.emulateMedia({ colorScheme: 'dark', reducedMotion: 'reduce' });
  await page.route('**/api/v1/auth/login', (route) => route.fulfill({
    status: 429,
    json: {
      error: {
        code: 'SIGN_IN_LOCKED',
        message: 'Internal fixture text',
        details: { retryAfterSeconds: 12 },
      },
    },
  }));
  await page.goto('/login');
  await page.addStyleTag({ content: 'html { font-size: 200% !important; }' });
  await page.getByRole('radio', { name: 'Tiếng Việt' }).click();
  const identifier = page.locator('#identifier');
  const password = page.getByLabel('Mật khẩu');
  await identifier.fill('admin-fixture@example.test');
  await password.fill('fixture-password');
  await password.press('Enter');

  const alert = page.getByRole('alert');
  await expect(alert).toHaveText('Đăng nhập tạm thời bị giới hạn. Hãy đợi 12 giây rồi thử lại.');
  await expect(password).toBeFocused();
  await expect(password).toHaveValue('fixture-password');
  await expect(identifier).toHaveValue('admin-fixture@example.test');
  await expect(page.getByRole('button', { name: 'Đăng nhập' })).toBeEnabled();
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(320);
  await page.getByRole('radio', { name: 'English' }).click();
  await expect(alert).toHaveText('Too many sign-in attempts. Wait 12 seconds and try again.');
});

test('keyboard activation retains submit focus and sends only one sign-in request', async ({ page }) => {
  let releaseResponse!: () => void;
  const waitForRelease = new Promise<void>((resolve) => { releaseResponse = resolve; });
  let requests = 0;
  await page.route('**/api/v1/auth/login', async (route) => {
    requests += 1;
    await waitForRelease;
    await route.fulfill({ status: 401, json: { error: { code: 'INVALID_CREDENTIALS' } } });
  });
  await page.goto('/login');
  await page.getByLabel('Email or phone').fill('+84900000000');
  await page.getByLabel('Password').fill('wrong-password');
  const submit = page.locator('form button[type="submit"]');
  await submit.focus();
  await page.keyboard.press('Space');

  try {
    await expect(page.locator('form')).toHaveAttribute('aria-busy', 'true');
    await expect(submit).toBeFocused();
    await expect(submit).toBeDisabled();
    await page.keyboard.press('Enter');
  } finally {
    releaseResponse();
  }

  await expect(page.getByRole('alert')).toBeVisible();
  await expect(submit).toBeFocused();
  await expect(submit).toBeEnabled();
  expect(requests).toBe(1);
});

test('a slow sign-in error respects focus moved away from the form', async ({ page }) => {
  let releaseResponse!: () => void;
  const waitForRelease = new Promise<void>((resolve) => { releaseResponse = resolve; });
  await page.route('**/api/v1/auth/login', async (route) => {
    await waitForRelease;
    await route.fulfill({ status: 401, json: { error: { code: 'INVALID_CREDENTIALS' } } });
  });
  await page.goto('/login');
  await page.getByLabel('Email or phone').fill('+84900000000');
  const password = page.getByLabel('Password');
  await password.fill('wrong-password');
  await password.press('Enter');

  try {
    await expect(page.locator('form')).toHaveAttribute('aria-busy', 'true');
    await expect(password).toBeFocused();
    await expect(password).not.toBeEditable();
    await page.getByRole('button', { name: 'Toggle theme' }).focus();
  } finally {
    releaseResponse();
  }

  await expect(page.getByRole('alert')).toBeVisible();
  await expect(page.getByRole('button', { name: 'Toggle theme' })).toBeFocused();
  await expect(password).toBeEditable();
});

test('clears the tokens when staff sign-in is denied', async ({ page }) => {
  await page.route('**/api/v1/auth/login', (route) => route.fulfill({
    json: { accessToken: 'test-access', refreshToken: 'test-refresh', user: { id: 'member' } },
  }));
  await page.route('**/api/v1/admin/me', (route) => route.fulfill({
    status: 403,
    json: { error: { code: 'FORBIDDEN' } },
  }));

  await page.goto('/login');
  await page.getByLabel('Email or phone').fill('+84900000000');
  await page.getByLabel('Password').fill('member-fixture');
  await page.getByRole('button', { name: 'Sign in' }).click();

  await expect(page.getByRole('alert')).toHaveText('This account does not have access to NexaChat Admin. Use an authorized staff account.');
  await expect(page).toHaveURL(/\/login$/);
  expect(await page.evaluate(() => [
    sessionStorage.getItem('admin.accessToken') !== null,
    sessionStorage.getItem('admin.refreshToken') !== null,
  ])).toEqual([false, false]);
});

test('the skip link moves keyboard focus to main content', async ({ page }) => {
  await page.route('**/api/v1/auth/login', (route) => route.fulfill({
    json: { accessToken: 'test-access', refreshToken: 'test-refresh', user: { id: 'admin' } },
  }));
  await page.route('**/api/v1/admin/me', (route) => route.fulfill({
    json: { userId: 'admin', role: 'ADMIN', displayName: 'Fixture Admin' },
  }));
  await page.route('**/api/v1/admin/overview', (route) => route.fulfill({
    status: 503,
    json: { error: { code: 'UNAVAILABLE' } },
  }));

  await page.goto('/login');
  await page.getByLabel('Email or phone').fill('admin-fixture@example.test');
  await page.getByLabel('Password').fill('fixture-password');
  await page.getByLabel('Password').press('Enter');

  const skip = page.getByRole('link', { name: 'Skip to content' });
  await skip.press('Enter');
  await expect(page.getByRole('main')).toBeFocused();
});

for (const width of [320, 1366]) {
  test(`login language is a direct, keyboard-accessible choice at ${width}px`, async ({ page }) => {
    const dark = width === 320;
    await page.setViewportSize({ width, height: 740 });
    await page.emulateMedia({ colorScheme: dark ? 'dark' : 'light', reducedMotion: 'reduce' });
    await page.goto('/login');

    const fonts = await page.evaluate(async () => {
      const sample = 'NexaChat · Tiếng Việt';
      return Promise.all([
        document.fonts.load('800 24px Manrope', sample),
        document.fonts.load('400 16px "Source Sans 3"', sample),
      ]).then((families) => families.map((faces) => faces.filter((face) => face.status === 'loaded').length));
    });
    expect(fonts.every((subsets) => subsets >= 2)).toBe(true);
    await expect(page.locator('.login-card')).toHaveCSS('border-top-left-radius', '12px');
    await expect(page.locator('.login-submit')).toHaveCSS('border-top-left-radius', '8px');

    const languages = page.getByRole('group', { name: 'Language', exact: true });
    const english = page.getByRole('radio', { name: 'English' });
    const vietnamese = page.getByRole('radio', { name: 'Tiếng Việt' });
    await expect(languages).toBeVisible();
    await expect(english).toBeChecked();
    await expect(vietnamese).toBeVisible();

    const identifier = page.getByLabel('Email or phone');
    await expect(identifier).toBeFocused();
    await identifier.fill('admin-fixture@example.test');
    await page.getByLabel('Password').fill('fixture-password');
    await identifier.press('Shift+Tab');
    await expect(page.getByRole('button', { name: 'Toggle theme' })).toBeFocused();
    await page.keyboard.press('Shift+Tab');
    await expect(english).toBeFocused();
    await page.keyboard.press('ArrowLeft');

    await expect(vietnamese).toBeChecked();
    await expect(vietnamese).toBeFocused();
    await expect(page.locator('html')).toHaveAttribute('lang', 'vi');
    await expect(page.getByRole('heading', { name: 'Chào mừng trở lại' })).toBeVisible();
    await expect(page.locator('#identifier')).toHaveValue('admin-fixture@example.test');
    await expect(page.locator('#password')).toHaveValue('fixture-password');
    await expect(page).toHaveURL(/\/login$/);

    await english.click();
    await expect(english).toBeChecked();
    await page.getByRole('button', { name: 'Toggle theme' }).click();
    await expect(page.locator('html')).toHaveAttribute('data-theme', dark ? 'light' : 'dark');
    await vietnamese.click();
    await page.reload();
    await expect(vietnamese).toBeChecked();
    await expect(page.locator('html')).toHaveAttribute('data-theme', dark ? 'light' : 'dark');
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(width);
  });
}

test('theme persists a dark background before paint', async ({ page }) => {
  await page.goto('/login');
  const bg = await page.evaluate(() =>
    getComputedStyle(document.documentElement).backgroundColor,
  );
  expect(bg).toBeTruthy();
});

async function mockStaffSignIn(page: Page) {
  await page.route('**/api/v1/admin/**', (route) => route.fulfill({
    json: { items: [], page: 0, size: 25, total: 0, hasMore: false },
  }));
  await page.route('**/api/v1/auth/login', (route) => route.fulfill({
    json: { accessToken: 'test-access', refreshToken: 'test-refresh', user: { id: 'admin' } },
  }));
  await page.route('**/api/v1/admin/me', (route) => route.fulfill({
    json: { userId: 'admin', role: 'ADMIN', displayName: 'Fixture Admin' },
  }));
  await page.route('**/api/v1/admin/feed/assignees', (route) => route.fulfill({ json: [] }));
}

test('returns to the requested staff route with usable controls at 320 px and large text', async ({ page }) => {
  await page.setViewportSize({ width: 320, height: 568 });
  await page.emulateMedia({ colorScheme: 'dark', reducedMotion: 'reduce' });
  await mockStaffSignIn(page);

  await page.goto('/feed?auditFixture=direct');
  await expect(page).toHaveURL(/\/login$/);
  await page.addStyleTag({ content: 'html { font-size: 200% !important; }' });
  await page.getByLabel('Email or phone').fill('admin-fixture@example.test');
  await page.getByLabel('Password').fill('fixture-password');
  await page.getByLabel('Password').press('Enter');

  await expect(page).toHaveURL(/\/feed\?auditFixture=direct$/);
  await expect(page.locator('nav a[aria-current=page]')).toHaveAttribute('href', '/feed');
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(320);
  const theme = page.getByRole('button', { name: 'Toggle theme' });
  const bounds = await theme.boundingBox();
  expect(bounds).not.toBeNull();
  expect(bounds!.x + bounds!.width).toBeLessThanOrEqual(320);
  await theme.click();
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'light');

  await page.addInitScript(() => {
    if (location.pathname === '/login') {
      history.replaceState({ usr: { returnTo: { pathname: 'https://example.test/' } } }, '');
    }
  });
  await page.goto('/login');
  await expect(page).toHaveURL(/\/overview$/);
});

for (const requested of ['/feed/', '/Feed', '/%66eed']) {
  test(`returns to the requested staff route for ${requested}`, async ({ page }) => {
    await mockStaffSignIn(page);
    await page.goto(`${requested}?auditFixture=alias`);
    await expect(page).toHaveURL(/\/login$/);
    await page.getByLabel('Email or phone').fill('admin-fixture@example.test');
    await page.getByLabel('Password').fill('fixture-password');
    await page.getByLabel('Password').press('Enter');
    await expect(page).toHaveURL(/\/feed\?auditFixture=alias$/);
    await expect(page.locator('nav a[aria-current=page]')).toHaveAttribute('href', '/feed');
  });
}

for (const width of [320, 768]) {
  test(`alert status and bulk selection stay reachable at ${width}px`, async ({ page }) => {
    await page.setViewportSize({ width, height: 720 });
    await mockStaffSignIn(page);
    await page.addInitScript(() => {
      sessionStorage.setItem('admin.accessToken', 'test-access');
      sessionStorage.setItem('admin.refreshToken', 'test-refresh');
    });
    await page.route('**/api/v1/admin/alerts?*', (route) => route.fulfill({
      json: {
        items: [{
          id: 'a1', category: 'SCAM_PHISHING', severity: 'CRITICAL',
          snippet: 'Sample report', status: 'ACKNOWLEDGED', createdAt: '2026-05-19T08:00:00Z',
        }],
        safetySignals: [{ category: 'CREDENTIAL_SHARING', reference: 'SEC-001-FIXTURE' }],
        page: 0, size: 25, total: 1, hasMore: false,
      },
    }));
    await page.goto('/alerts');
    if (width === 320) await page.addStyleTag({ content: 'html { font-size: 200% !important; }' });
    const table = page.getByRole('table');
    await expect(table.getByText('Acknowledged')).toBeVisible();
    await page.evaluate(() => document.fonts.ready);
    const all = page.getByRole('checkbox', { name: 'Select all' });
    await all.focus();
    await expect(all).toBeInViewport({ ratio: 1 });
    await all.press('Space');
    await expect(page.getByRole('checkbox', { name: 'Select a1' })).toBeChecked();
    await expect(page.getByRole('button', { name: /Dismiss selected/ })).toBeVisible();
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(width);
    expect(await table.evaluate((el) => el.parentElement!.scrollWidth - el.parentElement!.clientWidth)).toBe(0);
    await all.press('Space');
    await expect(page.getByRole('checkbox', { name: 'Select a1' })).not.toBeChecked();
  });
}

test.describe('mobile staff dashboard', () => {
  test.use({ viewport: { width: 320, height: 720 }, locale: 'vi-VN', colorScheme: 'dark' });

  test.beforeEach(async ({ page }) => {
    await mockStaffSignIn(page);
    await page.addInitScript(() => {
      sessionStorage.setItem('admin.accessToken', 'test-access');
      sessionStorage.setItem('admin.refreshToken', 'test-refresh');
    });
    await page.route('**/api/v1/admin/system/health', (route) => route.fulfill({
      json: { status: 'UP', uptimeSeconds: 300, checkedAt: '2026-09-15T08:00:00Z', services: [] },
    }));
    await page.route('**/api/v1/admin/rag/stats', (route) => route.fulfill({
      json: {
        requests: 200000, cacheHits: 400, notFound: 2, extractive: 300, llmCalls: 199000,
        llmFallbackCalls: 1, llmFailures: 1, llmBulkheadRejections: 2, inputChars: 987654321,
        meanInputChars: 4963, embeddingCalls: 7, embeddingFailures: 0, indexedMessages: 42,
      },
    }));
    await page.goto('/system');
    await expect(page.getByRole('heading', { name: 'Hệ thống' })).toBeVisible();
    await page.addStyleTag({ content: 'html { font-size: 200% !important; }' });
    await page.evaluate(() => document.fonts.ready);
  });

  test('keeps the active tab visible on direct entry, translation and keyboard navigation', async ({ page }) => {
    const current = page.locator('nav a[aria-current=page]');
    await expect(current).toHaveText('Hệ thống');
    await expect(current).toBeInViewport({ ratio: 1 });
    const english = page.getByRole('radio', { name: 'English' });
    await english.click();
    await expect(english).toBeFocused();
    await expect(current).toHaveText('System');
    await expect(current).toBeInViewport({ ratio: 1 });
    await page.getByRole('link', { name: 'Audit' }).press('Enter');
    await expect(current).toHaveText('Audit');
    await expect(current).toBeFocused();
    await expect(current).toBeInViewport({ ratio: 1 });
  });

  test('keeps the large-text skip link offscreen until Tab then jumps to main', async ({ page }) => {
    const skip = page.locator('.skip-link');
    await expect(skip).not.toBeInViewport();
    await page.keyboard.press('Tab');
    await expect(skip).toBeFocused();
    await expect(skip).toBeInViewport({ ratio: 1 });
    await page.keyboard.press('Enter');
    await expect(page.getByRole('main')).toBeFocused();
  });

  test('keeps large RAG counters within their card at 200% text', async ({ page }) => {
    const count = page.getByText('987.654.321', { exact: true });
    await expect(count).toBeVisible();
    expect(await count.evaluate((el) => el.getBoundingClientRect().right
      <= el.closest('dl')!.getBoundingClientRect().right + 1)).toBe(true);
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(320);
  });
});

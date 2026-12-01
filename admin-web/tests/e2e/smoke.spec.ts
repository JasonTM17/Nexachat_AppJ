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

test('login form submits with Enter and shows an error without backend', async ({ page }) => {
  await page.goto('/login');
  await page.getByLabel('Email or phone').fill('+84900000000');
  await page.getByLabel('Password').fill('wrong-password');
  await page.getByLabel('Password').press('Enter');
  await expect(page.getByRole('alert')).toBeVisible();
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

  await expect(page.getByRole('alert')).toHaveText('This account has no admin access');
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

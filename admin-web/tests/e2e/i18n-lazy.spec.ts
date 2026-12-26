import { expect, test } from '@playwright/test';

// Vietnamese lives in a lazily imported chunk: English is the inline default,
// and the Vietnamese dictionary is fetched only when it is selected.
test.describe('lazy Vietnamese locale', () => {
  test.use({ locale: 'en-US' });

  const VI_CHUNK = /\/locales\/vi\.ts(\?|$)|\/assets\/vi-[^/]+\.js(\?|$)/;

  test('loads Vietnamese on demand and keeps it across reload and navigation', async ({ page }) => {
    const viRequests: string[] = [];
    page.on('request', (request) => {
      const { pathname } = new URL(request.url());
      if (VI_CHUNK.test(pathname)) viRequests.push(pathname);
    });
    await page.route('**/api/v1/auth/login', (route) => route.fulfill({
      json: { accessToken: 'test-access', refreshToken: 'test-refresh', user: { id: 'admin' } },
    }));
    await page.route('**/api/v1/admin/**', (route) => {
      const path = new URL(route.request().url()).pathname;
      if (path.endsWith('/me')) {
        return route.fulfill({
          json: { userId: 'admin', role: 'ADMIN', displayName: 'Fixture Admin' },
        });
      }
      if (path.endsWith('/overview')) {
        return route.fulfill({ status: 503, json: { error: { code: 'UNAVAILABLE' } } });
      }
      return route.fulfill({ json: { items: [], page: 0, size: 25, total: 0, hasMore: false } });
    });

    await page.goto('/login');
    await expect(page.getByRole('heading', { name: 'Welcome back' })).toBeVisible();
    await expect(page.getByRole('radio', { name: 'English' })).toBeChecked();
    expect(viRequests).toEqual([]);
    expect(await page.evaluate(() => localStorage.getItem('admin.lang'))).toBeNull();

    await page.getByRole('radio', { name: 'Tiếng Việt' }).click();
    await expect(page.getByRole('heading', { name: 'Chào mừng trở lại' })).toBeVisible();
    await expect(page.locator('html')).toHaveAttribute('lang', 'vi');
    await expect(page.getByRole('radio', { name: 'Tiếng Việt' })).toBeChecked();
    expect(await page.evaluate(() => localStorage.getItem('admin.lang'))).toBe('vi');
    expect(viRequests.length).toBeGreaterThan(0);

    await page.reload();
    await expect(page.getByRole('heading', { name: 'Chào mừng trở lại' })).toBeVisible();
    await expect(page.locator('html')).toHaveAttribute('lang', 'vi');
    await expect(page.getByRole('radio', { name: 'Tiếng Việt' })).toBeChecked();

    await page.getByLabel('Email hoặc số điện thoại').fill('admin-fixture@example.test');
    await page.getByLabel('Mật khẩu').fill('fixture-password');
    await page.getByRole('button', { name: 'Đăng nhập' }).click();
    await expect(page).toHaveURL(/\/overview$/);
    await expect(page.getByRole('heading', { level: 1, name: 'Tổng quan' })).toBeVisible();

    await page.getByRole('link', { name: 'Tài khoản' }).click();
    await expect(page).toHaveURL(/\/users$/);
    await expect(page.getByRole('heading', { level: 1, name: 'Tài khoản' })).toBeVisible();
    await expect(page.getByText('Tìm tài khoản, rồi đình chỉ, khôi phục hoặc xem chi tiết.')).toBeVisible();

    await page.reload();
    await expect(page.getByRole('heading', { level: 1, name: 'Tài khoản' })).toBeVisible();
    await expect(page.locator('html')).toHaveAttribute('lang', 'vi');

    await page.getByRole('radio', { name: 'English' }).click();
    await expect(page.getByRole('heading', { level: 1, name: 'Users' })).toBeVisible();
    await expect(page.locator('html')).toHaveAttribute('lang', 'en');
    expect(await page.evaluate(() => localStorage.getItem('admin.lang'))).toBe('en');
  });

  test('falls back to English with an alert when the Vietnamese chunk fails', async ({ page }) => {
    await page.route(VI_CHUNK, (route) => route.abort());
    await page.goto('/login');
    await expect(page.getByRole('heading', { name: 'Welcome back' })).toBeVisible();

    await page.getByRole('radio', { name: 'Tiếng Việt' }).click();
    await expect(page.getByRole('alert')).toHaveText(
      'Could not load the selected language. Still showing English.',
    );
    await expect(page.getByRole('radio', { name: 'English' })).toBeChecked();
    await expect(page.locator('html')).toHaveAttribute('lang', 'en');
    await expect(page.getByRole('heading', { name: 'Welcome back' })).toBeVisible();
    expect(await page.evaluate(() => localStorage.getItem('admin.lang'))).toBeNull();
  });
});

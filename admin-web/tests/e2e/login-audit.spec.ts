import { expect, test } from '@playwright/test';

for (const role of ['ADMIN', 'MODERATOR']) {
  test(role + ' login investigation on mobile', async ({ page }) => {
    await page.setViewportSize({ width: 360, height: 780 });
    await page.addInitScript(() => {
      sessionStorage.setItem('admin.accessToken', 'test-access');
      sessionStorage.setItem('admin.refreshToken', 'test-refresh');
      localStorage.setItem('admin.lang', 'vi');
    });
    const target = { id: 'target', role: 'USER', displayName: 'Mai' };
    const other = { id: 'other', role: 'USER', displayName: 'Minh' };
    const ip = '2001:db8:1234:1234:1234:1234:1234:abcd';
    const now = new Date().toISOString();
    let reads = 0;
    let release!: () => void;
    const switching = new Promise<void>((resolve) => { release = resolve; });
    await page.route('**/api/v1/admin/**', async (route) => {
      const req = route.request();
      const path = new URL(req.url()).pathname;
      if (path.endsWith('/me')) return route.fulfill({ json: { userId: 'me', role, displayName: 'Staff' } });
      if (path.endsWith('/users')) return route.fulfill({ json: { items: [target], page: 0, size: 25, total: 1 } });
      if (path.includes('/login-history')) {
        reads++;
        expect(req.method()).toBe('POST');
        expect(req.postDataJSON()).toMatchObject({ purpose: 'FRAUD', days: 7, page: 0 });
        if (reads === 1) return route.fulfill({ status: 503, json: {} });
        const item = path.endsWith('/e1/shared-ip')
          ? { userId: other.id, displayName: other.displayName, registeredHere: true, firstSeen: now, lastSeen: now, occurrences: 2 }
          : { id: 'e1', occurredAt: now, method: 'GOOGLE', registration: false, ip };
        return route.fulfill({ json: { items: [item], hasMore: false } });
      }
      if (path.endsWith('/other')) await switching;
      return route.fulfill({ json: { user: path.endsWith('/other') ? other : target, deviceCount: 1,
        sessionCount: 1, conversationCount: 2, alertCount: 0 } });
    });
    await page.goto('/users');
    await page.getByText('Mai', { exact: true }).click();
    const drawer = page.locator('.drawer');
    await expect(drawer).toBeVisible();
    expect(reads).toBe(0);
    if (role === 'MODERATOR') {
      await expect(drawer.getByText('Lịch sử đăng nhập')).toHaveCount(0);
      return;
    }
    const show = drawer.getByText('Xem lịch sử');
    await expect(show).toBeDisabled();
    await drawer.getByLabel('Chọn lý do tra cứu').selectOption('FRAUD');
    await show.click();
    await drawer.getByRole('button', { name: 'Thử lại' }).click();
    await expect(drawer.getByText(ip)).toBeVisible();
    await expect(drawer.getByText('Google')).toBeVisible();
    expect(await drawer.evaluate((el) => el.scrollWidth <= el.clientWidth)).toBeTruthy();
    await drawer.getByText('Tài khoản khác dùng IP này').click();
    await expect(drawer.getByText('Đăng ký từ IP này')).toBeVisible();
    await drawer.getByText('Xem tài khoản').click();
    await expect(drawer.getByRole('status')).toBeVisible();
    await expect(drawer.locator('.action-row')).toHaveCount(0);
    await expect(drawer.getByText(ip)).toHaveCount(0);
    release();
    await expect(drawer.getByRole('heading', { name: 'Minh' })).toBeVisible();
    await expect(drawer.getByText(ip)).toHaveCount(0);
    await expect(show).toBeDisabled();
    expect(reads).toBe(3);
  });
}

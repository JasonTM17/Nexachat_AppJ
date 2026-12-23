import { expect, test } from '@playwright/test';

for (const role of ['ADMIN', 'MODERATOR']) {
  test(role + ' message timeline access', async ({ page }) => {
    await page.setViewportSize({ width: 320, height: 740 });
    await page.clock.install();
    await page.addInitScript(() => {
      sessionStorage.setItem('admin.accessToken', 'test-access');
      sessionStorage.setItem('admin.refreshToken', 'test-refresh');
      localStorage.setItem('admin.lang', 'vi');
    });
    const target = { id: 'target', role: 'USER', displayName: 'Mai' };
    const row = { id: 'msg', seq: '56', conversationId: '11111111-1111-4111-8111-111111111111',
      conversationType: 'DIRECT', type: 'TEXT', state: 'AVAILABLE', createdAt: new Date().toISOString() };
    const content = '<b>Only this message</b>';
    let reads = 0;
    let reveals = 0;
    await page.route('**/api/v1/admin/**', async (route) => {
      const req = route.request();
      const path = new URL(req.url()).pathname;
      if (path.endsWith('/me')) return route.fulfill({ json: { userId: 'me', role, displayName: 'Staff' } });
      if (path.includes('/e2ee/users/') && path.endsWith('/devices')) return route.fulfill({ json: [] });
      if (path.endsWith('/users')) return route.fulfill({ json: { items: [target], page: 0, size: 25, total: 1 } });
      if (path.endsWith('/target/messages')) {
        reads++;
        expect(req.method()).toBe('POST');
        expect(req.postDataJSON().purpose).toBe('FRAUD');
        if (req.postDataJSON().before) {
          expect(req.postDataJSON().before).toBe('55');
          return route.fulfill({ json: { items: [{ ...row, id: 'old', seq: '54', state: 'REMOVED' }], hasMore: false } });
        }
        return route.fulfill({ json: { items: [
          ...(reads > 1 ? [{ ...row, id: 'new', seq: '57', state: 'EXPIRED' }] : []),
          row, { ...row, id: 'secure', seq: '55', state: 'ENCRYPTED' },
        ], hasMore: true } });
      }
      if (path.endsWith('/target/messages/msg/reveal')) {
        reveals++;
        expect(req.method()).toBe('POST');
        expect(req.postDataJSON()).toEqual({ purpose: 'FRAUD', reason: 'Case 12' });
        return route.fulfill({ json: { content } });
      }
      return route.fulfill({ json: { user: target, deviceCount: 1, sessionCount: 1, conversationCount: 2, alertCount: 0 } });
    });
    await page.goto('/users');
    await page.getByText('Mai', { exact: true }).click();
    const drawer = page.locator('.drawer');
    await expect(drawer.getByRole('heading', { name: 'Mai' })).toBeVisible();
    const box = drawer.locator('.message-monitor');
    expect(reads).toBe(0);
    if (role === 'MODERATOR') {
      await expect(box).toHaveCount(0);
      return;
    }
    const start = box.getByRole('button', { name: 'Theo dõi' });
    await expect(start).toBeDisabled();
    await box.locator('select').selectOption('FRAUD');
    await start.click();
    await expect(box.getByText('Mã hóa đầu cuối')).toBeVisible();
    await expect(box.getByText('Kiểm tra tin này')).toHaveCount(1);
    await page.clock.fastForward(10100);
    await expect(box.getByText('#57')).toBeVisible();
    await box.getByText('Kiểm tra tin này').click();
    const reveal = box.getByText('Ghi lý do và xem');
    await box.locator('textarea').fill('  ');
    await expect(reveal).toBeDisabled();
    expect(reveals).toBe(0);
    await box.locator('textarea').fill('Case 12');
    await reveal.click();
    await expect(box.getByText(content)).toBeVisible();
    await expect(box.locator('b')).toHaveCount(0);
    expect(await drawer.evaluate((el) => el.scrollWidth <= el.clientWidth)).toBeTruthy();
    await page.screenshot({ path: test.info().outputPath('monitor.png') });
    await page.clock.fastForward(31000);
    await expect(box.getByText(content)).toHaveCount(0);
    expect(reveals).toBe(1);
    await box.getByText('Xem tin cũ hơn').click();
    await expect(box.getByText('Đã thu hồi')).toBeVisible();
    const count = reads;
    await page.clock.fastForward(11000);
    expect(reads).toBe(count);
    await box.getByText('Về tin mới nhất').click();
    await expect(box.getByText('#57')).toBeVisible();
    await box.getByRole('button', { name: 'Dừng', exact: true }).click();
    await expect(box.locator('article')).toHaveCount(0);
    await page.clock.fastForward(11000);
    expect(reads).toBe(count + 1);
  });
}

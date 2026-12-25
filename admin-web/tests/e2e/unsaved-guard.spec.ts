import { expect, test, type Page, type Route } from '@playwright/test';

const ADMIN_ME = { userId: 'staff-1', role: 'ADMIN', displayName: 'Admin QA' };

const RULES = [
  {
    id: 'r1',
    name: 'phish-en',
    category: 'SCAM_PHISHING',
    severity: 'HIGH',
    patternType: 'KEYWORD',
    pattern: 'password',
    locale: 'en',
    builtIn: false,
    enabled: true,
    description: 'catches phishing',
  },
  {
    id: 'r2',
    name: 'otp-rule',
    category: 'SCAM_PHISHING',
    severity: 'HIGH',
    patternType: 'KEYWORD',
    pattern: 'otp',
    locale: 'en',
    builtIn: false,
    enabled: true,
    description: 'catches otp sharing',
  },
];

async function mockConsole(page: Page) {
  await page.addInitScript(() => {
    sessionStorage.setItem('admin.accessToken', 'test-access');
    sessionStorage.setItem('admin.refreshToken', 'test-refresh');
  });
  const json = (route: Route, status: number, body?: unknown) =>
    route.fulfill(
      body === undefined
        ? { status }
        : { status, contentType: 'application/json', body: JSON.stringify(body) },
    );
  await page.route('**/api/v1/admin/**', async (route) => {
    const request = route.request();
    const url = new URL(request.url());
    const path = url.pathname;
    if (path === '/api/v1/admin/me') return json(route, 200, ADMIN_ME);
    if (path === '/api/v1/admin/social/settings') {
      return json(route, 200, {
        revision: 1,
        webEnabled: false,
        videoUploadsEnabled: false,
        shortVideosVisible: true,
        draft: null,
        published: null,
        publishedAt: null,
      });
    }
    if (path === '/api/v1/admin/social/settings/email-broadcasts') {
      return json(route, 200, {
        mailAvailable: false,
        autoReleaseEmailEnabled: false,
        eligibleRecipientCount: 0,
        emailAnnouncedVersionCode: 0,
        emailAnnouncedAt: null,
        currentAppUpdate: null,
        history: [],
      });
    }
    if (path === '/api/v1/admin/users') {
      return json(route, 200, { items: [], page: 0, size: 25, total: 0, hasMore: false });
    }
    if (path === '/api/v1/admin/users/deleted') return json(route, 200, []);
    if (path === '/api/v1/admin/rules') return json(route, 200, RULES);
    return json(route, 404, { error: { code: 'NOT_FOUND', message: 'unmocked' } });
  });
}

test.describe('unsaved changes guard', () => {
  test('sidebar navigation warns, keeps the Social draft on stay, and leaves on discard', async ({
    page,
  }) => {
    await mockConsole(page);
    await page.goto('/social');
    await expect(page.getByRole('button', { name: 'Save switches' })).toBeVisible();
    const en = page.getByRole('group', { name: 'English' });
    await en.locator('input').fill('Draft title');
    await en.locator('textarea').fill('Draft body');

    await page.getByRole('link', { name: 'Users' }).click();
    const dialog = page.getByRole('alertdialog', { name: 'Discard unsaved changes?' });
    await expect(dialog).toBeVisible();
    await expect(dialog).toContainText('Your unsaved edits will be lost if you leave this page.');
    await expect(page.getByRole('button', { name: 'Keep editing' })).toBeFocused();
    await expect(page).toHaveURL(/\/social$/);

    await dialog.getByRole('button', { name: 'Keep editing' }).click();
    await expect(dialog).toHaveCount(0);
    await expect(page).toHaveURL(/\/social$/);
    await expect(en.locator('input')).toHaveValue('Draft title');
    await expect(en.locator('textarea')).toHaveValue('Draft body');

    await page.getByRole('link', { name: 'Users' }).click();
    await page
      .getByRole('alertdialog', { name: 'Discard unsaved changes?' })
      .getByRole('button', { name: 'Discard changes' })
      .click();
    await expect(page).toHaveURL(/\/users$/);
    await expect(page.getByRole('heading', { name: 'Users', level: 1 })).toBeVisible();
  });

  test('browser Back warns while a Social draft is dirty and stays when cancelled', async ({ page }) => {
    await mockConsole(page);
    await page.goto('/users');
    await expect(page.getByRole('heading', { name: 'Users', level: 1 })).toBeVisible();
    await page.getByRole('link', { name: 'Social' }).click();
    await expect(page).toHaveURL(/\/social$/);
    await expect(page.getByRole('button', { name: 'Save switches' })).toBeVisible();
    const en = page.getByRole('group', { name: 'English' });
    await en.locator('input').fill('Back draft');

    await page.goBack();
    const dialog = page.getByRole('alertdialog', { name: 'Discard unsaved changes?' });
    await expect(dialog).toBeVisible();
    await expect(page).toHaveURL(/\/social$/);
    await dialog.getByRole('button', { name: 'Keep editing' }).click();
    await expect(dialog).toHaveCount(0);
    await expect(page).toHaveURL(/\/social$/);
    await expect(en.locator('input')).toHaveValue('Back draft');

    await page.goBack();
    await page
      .getByRole('alertdialog', { name: 'Discard unsaved changes?' })
      .getByRole('button', { name: 'Discard changes' })
      .click();
    await expect(page).toHaveURL(/\/users$/);
  });

  test('switching to another rule on the Rules page warns before discarding edits', async ({ page }) => {
    await mockConsole(page);
    await page.goto('/rules');
    await expect(page.getByText('phish-en')).toBeVisible();
    await page.getByRole('button', { name: 'Edit phish-en' }).click();
    const card = page.getByRole('region', { name: 'Edit rule phish-en' });
    await card.getByLabel('Description').fill('local unsaved edit');

    await page.getByRole('button', { name: 'Edit otp-rule' }).click();
    const dialog = page.getByRole('alertdialog', { name: 'Discard unsaved changes?' });
    await expect(dialog).toBeVisible();
    await dialog.getByRole('button', { name: 'Keep editing' }).click();
    await expect(dialog).toHaveCount(0);
    await expect(card.getByLabel('Description')).toHaveValue('local unsaved edit');

    await page.getByRole('button', { name: 'Edit otp-rule' }).click();
    await page
      .getByRole('alertdialog', { name: 'Discard unsaved changes?' })
      .getByRole('button', { name: 'Discard changes' })
      .click();
    const nextCard = page.getByRole('region', { name: 'Edit rule otp-rule' });
    await expect(nextCard).toBeVisible();
    await expect(nextCard.getByLabel('Description')).toHaveValue('catches otp sharing');
    await expect(page.getByRole('region', { name: 'Edit rule phish-en' })).toHaveCount(0);
  });
});

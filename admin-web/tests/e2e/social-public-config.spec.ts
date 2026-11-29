import { fileURLToPath } from 'node:url';
import { expect, test, type Page } from '@playwright/test';

type SocialConfig = {
  webEnabled: boolean;
  videoUploadsEnabled: boolean;
  shortVideosVisible?: boolean;
  announcement: { titleVi: string; bodyVi: string; titleEn: string; bodyEn: string } | null;
};

declare global {
  interface Window {
    socialConfigFixture: {
      requestCount: () => number;
      respond: (index: number, config: SocialConfig | null) => Promise<void>;
    };
  }
}

const origin = 'https://nexachat-social.test';
const site = new URL('../../../site/', import.meta.url);
const enabled: SocialConfig = {
  webEnabled: true,
  videoUploadsEnabled: true,
  announcement: { titleVi: 'Thông báo', bodyVi: 'Nội dung thử', titleEn: 'Notice', bodyEn: 'Fixture body' },
};
const disabled: SocialConfig = { webEnabled: false, videoUploadsEnabled: false, announcement: null };

async function openSocialWithControlledConfig(page: Page) {
  await page.route('**/*', async (route) => {
    const url = new URL(route.request().url());
    if (url.origin !== origin) return route.abort();
    const path = url.pathname === '/social/' ? '/social/index.html' : url.pathname;
    try {
      await route.fulfill({ path: fileURLToPath(new URL(path.slice(1), site)) });
    } catch {
      await route.fulfill({ status: 404, body: '' });
    }
  });
  await page.addInitScript(() => {
    const pending: Array<(response: Response) => void> = [];
    const fetch = window.fetch.bind(window);
    window.fetch = (input, init) => {
      if (input === '/api/social/v1/config') {
        return new Promise<Response>((resolve) => pending.push(resolve));
      }
      return fetch(input, init);
    };
    window.socialConfigFixture = {
      requestCount: () => pending.length,
      respond: (index, config) => new Promise<void>((done) => {
        if (config === null) {
          pending[index](new Response(null, { status: 503 }));
          window.setTimeout(done, 0);
          return;
        }
        const response = Response.json(config);
        const text = response.text.bind(response);
        response.text = async () => {
          const body = await text();
          // Wait for the app to consume the response and take its UI update turn.
          window.setTimeout(done, 0);
          return body;
        };
        pending[index](response);
      }),
    };
  });
  await page.goto(origin + '/social/');
  await page.waitForFunction(() => window.socialConfigFixture.requestCount() === 1);
}

function respond(page: Page, index: number, config: SocialConfig | null) {
  return page.evaluate(({ index, config }) => window.socialConfigFixture.respond(index, config), { index, config });
}

async function requestConfigOnReturn(page: Page) {
  await page.evaluate(() => document.dispatchEvent(new Event('visibilitychange')));
  await page.waitForFunction(() => window.socialConfigFixture.requestCount() === 2);
}

test('an older enabled response cannot reopen a disabled Social page or restore its announcement', async ({ page }) => {
  await openSocialWithControlledConfig(page);
  await requestConfigOnReturn(page);
  await respond(page, 1, disabled);
  await expect(page.locator('#unavailable-panel')).toBeVisible();

  await respond(page, 0, enabled);
  await expect(page.locator('#unavailable-panel')).toBeVisible();
  await expect(page.locator('#signed-out-panel')).toBeHidden();
  await expect(page.locator('#announcement-card')).toBeHidden();
});

test('an older config failure cannot hide a page enabled by the latest response', async ({ page }) => {
  await openSocialWithControlledConfig(page);
  await requestConfigOnReturn(page);
  await respond(page, 1, enabled);
  await expect(page.locator('#signed-out-panel')).toBeVisible();

  await respond(page, 0, null);
  await expect(page.locator('#signed-out-panel')).toBeVisible();
  await expect(page.locator('#announcement-card')).toBeVisible();
  await expect(page.locator('#unavailable-panel')).toBeHidden();
});

test('a config read older than a server denial cannot reopen the signed-in surface', async ({ page }) => {
  await openSocialWithControlledConfig(page);
  await page.route(origin + '/api/social/v1/session/login', (route) => route.fulfill({
    json: { accessToken: 'fixture-access', refreshToken: 'fixture-refresh', accessTokenExpiresIn: 1800,
      user: { id: 'fixture-user', displayName: 'QA Social' } },
  }));
  await page.route((url) => url.origin === origin && url.pathname === '/api/social/v1/posts', (route) => route.fulfill({
    status: 403, json: { error: { code: 'SOCIAL_FEATURE_DISABLED' } },
  }));

  await respond(page, 0, enabled);
  await expect(page.locator('#signed-out-panel')).toBeVisible();
  await requestConfigOnReturn(page);
  await page.locator('#login-identifier').fill('qa@example.test');
  await page.locator('#login-password').fill('synthetic-credential');
  await page.locator('#login-button').click();
  await expect(page.locator('#unavailable-panel')).toBeVisible();

  await respond(page, 1, enabled);
  await expect(page.locator('#session-panel')).toBeHidden();
  await expect(page.locator('#announcement-card')).toBeHidden();
  await respond(page, 2, disabled);
  await expect(page.locator('#unavailable-panel')).toBeVisible();
});

test('reports the exact note without sending the draft and closes a paused short-video viewer', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 780 });
  const noteId = 'c3b077cc-04a5-45ab-91c6-ae90865aeb7c';
  const postId = 'c1b21033-0942-4509-aded-231123db8adb';
  const mediaId = '5b5317e1-d3e3-4c08-8c01-18aa369a813a';
  const originalVersion = '3b43a6a9-3520-442e-a18a-5b5b64c4f80b';
  const editedVersion = '8de24765-e2b0-4255-ba0b-b01be41794e1';
  let reportVersion = originalVersion;
  const author = { id: 'fixture-author', displayName: 'QA Author' };
  const clip = { id: postId, body: 'QA Short clip', author, commentCount: 0, createdAt: '2026-11-29T09:00:00Z',
    video: { durationMs: 1000, mimeType: 'video/mp4', url: `/api/v1/feed/videos/${mediaId}` } };
  const ordinary = { ...clip, id: 'c1b21033-0942-4509-aded-231123db8ade', body: 'QA Text post', video: null };
  const reportBodies: unknown[] = [];
  let replyRequests = 0;
  await openSocialWithControlledConfig(page);
  await page.route(origin + '/api/social/v1/**', async (route) => {
    const url = new URL(route.request().url());
    const prefix = '/api/social/v1/';
    switch (url.pathname.slice(prefix.length)) {
      case 'session/login': return route.fulfill({ json: {
        accessToken: 'fixture-access', refreshToken: 'fixture-refresh', accessTokenExpiresIn: 1800,
        user: { id: 'fixture-user', displayName: 'QA Social' },
      } });
      case 'notes': return route.fulfill({ json: { serverNow: '2026-11-29T09:00:00Z', own: null,
        notes: [{ id: noteId, displayName: author.displayName,
          text: reportVersion === originalVersion ? 'QA Note' : 'QA Note edited',
          expiresAt: '2026-11-30T08:55:00Z', canReply: true, reportVersion }] } });
      case 'posts': return route.fulfill({ json: { items: url.searchParams.has('media') ? [clip] : [clip, ordinary] } });
      case `posts/${postId}`: return route.fulfill({ json: clip });
      case `videos/${mediaId}`: return route.fulfill({ contentType: 'video/mp4', path: fileURLToPath(
        new URL('../../../server/src/test/resources/fixtures/feed_video_h264_64x48.mp4', import.meta.url),
      ) });
      case 'reports': {
        const body = route.request().postDataJSON();
        reportBodies.push(body);
        if (body.expectedNoteVersion !== reportVersion) {
          return route.fulfill({ status: 409, json: { error: { code: 'NOTE_CONFLICT' } } });
        }
        return route.fulfill({ status: 201, json: { id: 'fixture-report' } });
      }
      case `notes/${noteId}/reply`: replyRequests += 1; break;
    }
    return route.fulfill({ status: 404, json: {} });
  });
  await respond(page, 0, { ...enabled, shortVideosVisible: true });
  await page.locator('#login-identifier').fill('qa@example.test');
  await page.locator('#login-password').fill('synthetic-credential');
  await page.locator('#login-button').click();
  await page.locator('#notes-list').getByText('QA Note', { exact: true }).click();
  const input = page.locator('#note-input');
  await input.fill('Unsent reply');
  await page.locator('#note-report').click();
  await expect(page.locator('#report-dialog')).toBeVisible();
  await page.locator('#report-cancel').click();
  await expect(page.locator('#note-report')).toBeFocused();
  await expect(input).toHaveValue('Unsent reply');
  await page.locator('#note-report').click();
  await page.locator('#report-reason').selectOption('HARASSMENT');
  reportVersion = editedVersion;
  await page.locator('#report-submit').click();
  await expect(page.locator('#report-status')).toHaveText(/Ghi chú đã thay đổi|This note changed/);
  await expect(page.locator('#report-submit')).toBeDisabled();
  await page.locator('#report-cancel').click();
  await expect(page.locator('#note-quote')).toHaveText('QA Note edited');
  await page.locator('#note-report').click();
  await page.locator('#report-reason').selectOption('HARASSMENT');
  await page.locator('#report-submit').click();
  await expect(page.locator('#note-dialog-status')).toHaveText(/Đã gửi báo cáo|Report sent/);
  await expect(input).toHaveValue('Unsent reply');
  expect(reportBodies).toEqual([originalVersion, editedVersion].map((version) => ({
    targetType: 'NOTE', targetId: noteId, reason: 'HARASSMENT', expectedNoteVersion: version,
  })));
  expect(replyRequests).toBe(0);
  await page.locator('#note-cancel').click();

  await page.locator('#shorts-button').click();
  await expect(page.locator('#shorts-player')).toHaveAttribute('src', /^blob:/);
  await requestConfigOnReturn(page);
  await respond(page, 1, { ...enabled, shortVideosVisible: false });
  await expect(page.locator('#shorts-dialog')).toBeHidden();
  await expect(page.locator('#shorts-button')).toBeHidden();
  await expect(page.locator('#shorts-player')).not.toHaveAttribute('src', /^blob:/);
  await expect(page.locator('#feed-list').getByText('QA Short clip', { exact: true })).toHaveCount(0);
  await expect(page.locator('#feed-list').getByText('QA Text post', { exact: true })).toBeVisible();

  await page.evaluate(() => document.dispatchEvent(new Event('visibilitychange')));
  await page.waitForFunction(() => window.socialConfigFixture.requestCount() === 3);
  await respond(page, 2, { ...enabled, shortVideosVisible: true });
  await expect(page.locator('#shorts-button')).toBeVisible();
  await expect(page.locator('#feed-list').getByText('QA Short clip', { exact: true })).toBeVisible();
});

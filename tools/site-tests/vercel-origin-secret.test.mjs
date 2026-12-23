import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const SITE = fileURLToPath(new URL('../../site/', import.meta.url));

test('Vercel API rewrites strip and set the origin-secret header for client-IP recovery', () => {
  const config = JSON.parse(readFileSync(`${SITE}vercel.json`, 'utf8'));
  const route = (config.routes || []).find((entry) =>
    entry.transforms?.some((t) => t.target?.key === 'x-nexachat-origin-secret'));
  assert.ok(route, 'routes must include a case-insensitive /api transform route');
  const pattern = new RegExp(route.src);
  for (const path of ['/api/v1', '/API/v1', '/ApI/social/v1/config']) {
    assert.match(path, pattern);
  }
  for (const path of ['/apix/v1', '/other/api/v1', '/admin/']) {
    assert.doesNotMatch(path, pattern);
  }
  assert.equal(route.continue, true);
  const transforms = route.transforms || [];
  const deleted = transforms.find((t) => t.type === 'request.headers'
    && t.op === 'delete' && t.target?.key === 'x-nexachat-origin-secret');
  const set = transforms.find((t) => t.type === 'request.headers'
    && t.op === 'set' && t.target?.key === 'x-nexachat-origin-secret');
  assert.ok(deleted, 'a visitor-supplied origin-secret header must be deleted');
  assert.ok(set, 'the configured origin-secret header must be set');
  assert.equal(set.args, '$NEXACHAT_VERCEL_ORIGIN_SECRET');
  assert.deepEqual(set.env, ['NEXACHAT_VERCEL_ORIGIN_SECRET']);
  assert.equal(transforms.indexOf(deleted) < transforms.indexOf(set), true,
    'delete must run before set so a visitor cannot pre-empt the configured value');
  for (const header of ['x-real-ip', 'x-forwarded-for']) {
    const stripped = transforms.find((t) => t.type === 'request.headers'
      && t.op === 'delete' && t.target?.key === header);
    assert.ok(stripped, `visitor-supplied ${header} must be stripped on the proxy route`);
  }
  const vercelVisitor = transforms.find((t) => t.target?.key === 'x-vercel-forwarded-for');
  assert.equal(vercelVisitor, undefined,
    'x-vercel-forwarded-for is set by Vercel and must not be overwritten by a static transform');
});

test('Vercel API proxies keep origin Cache-Control while blocking indexing and edge caching', () => {
  const config = JSON.parse(readFileSync(`${SITE}vercel.json`, 'utf8'));
  const rules = config.headers || [];
  const bySource = new Map(rules.map((entry) => [
    entry.source,
    Object.fromEntries((entry.headers || []).map(({ key, value }) => [key, value])),
  ]));

  for (const source of ['/api/social/v1/(.*)', '/api/v1/files/(.*)']) {
    const headers = bySource.get(source);
    assert.ok(headers, `missing header rule for ${source}`);
    assert.equal(Object.hasOwn(headers, 'Cache-Control'), false,
      `${source} must not override the browser Cache-Control sent by the API`);
    assert.equal(headers['X-Robots-Tag'], 'noindex, nofollow, noai, noimageai');
    assert.equal(headers['CDN-Cache-Control'], 'no-store');
    assert.equal(headers['Vercel-CDN-Cache-Control'], 'no-store');
  }

  // No header rule (catch-all, exact, or regex) may re-add a browser
  // Cache-Control override on proxied API JSON, media, attachments or files.
  const apiPaths = [
    '/api/social/v1/config',
    '/api/social/v1/session/restore',
    '/api/social/v1/posts',
    '/api/social/v1/images/11111111-1111-4111-8111-111111111111',
    '/api/social/v1/videos/11111111-1111-4111-8111-111111111111',
    '/api/social/v1/chat/attachments/11111111-1111-4111-8111-111111111111/content',
    '/api/v1/files/avatars/11111111-1111-4111-8111-111111111111.jpg',
  ];
  for (const rule of rules) {
    const pattern = new RegExp(`^${rule.source}$`);
    for (const path of apiPaths.filter((candidate) => pattern.test(candidate))) {
      const override = (rule.headers || []).find(({ key }) => key.toLowerCase() === 'cache-control');
      assert.equal(override, undefined, `${rule.source} overrides Cache-Control for ${path}`);
    }
  }

  // Catch-all security headers on proxied API responses stay intact.
  const catchAll = bySource.get('/(.*)');
  assert.ok(catchAll?.['Content-Security-Policy']);
  assert.equal(catchAll?.['X-Content-Type-Options'], 'nosniff');
  assert.equal(catchAll?.['X-Frame-Options'], 'DENY');
  assert.equal(catchAll?.['Referrer-Policy'], 'no-referrer');
  assert.equal(catchAll?.['X-Robots-Tag'], 'noai, noimageai');
  assert.ok(bySource.get('/social(.*)')?.['Content-Security-Policy']);
});

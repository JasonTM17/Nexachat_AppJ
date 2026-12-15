import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const SITE = fileURLToPath(new URL('../../site/', import.meta.url));

test('Vercel API rewrites strip and set the origin-secret header for client-IP recovery', () => {
  const config = JSON.parse(readFileSync(`${SITE}vercel.json`, 'utf8'));
  const route = (config.routes || []).find((entry) => entry.src === '(?i)^/api/(.*)$');
  assert.ok(route, 'routes must include a case-insensitive /api transform route');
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

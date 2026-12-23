import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';

const canonical = readFileSync(new URL('../../site/.well-known/security.txt', import.meta.url), 'utf8');
assert.equal(canonical.trim(), readFileSync(new URL('../../site/security.txt', import.meta.url), 'utf8').trim());
const expiry = Date.parse(/^Expires:\s*(\S+)/m.exec(canonical)?.[1] ?? '');
assert.ok(expiry - Date.now() > 45 * 86400000,
  'Review the contact and policy, then renew both security.txt copies. Expiry is missing or within 45 days.');

import test from 'node:test';
import assert from 'node:assert/strict';
import { createBackground } from '../../site/social/personal-background.js';

test('account change cancels read and ignores a late private response', async () => {
  let deliver, signal;
  const paints = [];
  const owner = createBackground({ request(path, options) {
    signal = options.signal;
    return new Promise(resolve => { deliver = resolve; });
  } }, 'first', value => paints.push(value));
  const load = owner.refresh();
  owner.dispose();
  assert.equal(signal.aborted, true);
  deliver({ revision: 'old', preset: 'ocean' });
  await load;
  assert.deepEqual(paints, []);
});

test('a reset on a second device clears synced data but retains the new write revision', async () => {
  let data = { revision: 'r1', preset: 'mint' };
  const paints = [];
  const owner = createBackground({ async request(path, options) {
    assert.equal(path, '/account/wallpaper');
    if (options.method === 'GET') return data;
    assert.deepEqual(options.body, { revision: 'r2', preset: 'ocean' });
    return { revision: 'r3', preset: 'ocean' };
  } }, 'first', value => paints.push(value));
  await owner.refresh();
  data = { revision: 'r2' };
  await owner.refresh(true);
  assert.equal(owner.synced, false);
  await owner.save('ocean', true);
  assert.deepEqual(paints, ['mint', undefined, 'ocean']);
});

test('disposal while converting a photo cannot send it to a new account', async () => {
  let requests = 0;
  const owner = createBackground({ request() { requests++; } }, 'first', () => {});
  const save = owner.save(new Blob(['synthetic']), true);
  owner.dispose();
  await save;
  assert.equal(requests, 0);
});

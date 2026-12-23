import test from 'node:test';
import assert from 'node:assert/strict';
import {
  readClipPrefetchPolicy,
  readFeedVideoPolicy,
  readMediaSignals,
  resolveClipPrefetchPolicy,
  resolveFeedVideoPolicy,
} from '../../site/social/media-data-policy.js';

test('capable or unknown environments allow Shorts adjacency prefetch and feed video autoplay', () => {
  for (const signals of [
    {},
    { effectiveType: '4g' },
    { effectiveType: '4G', deviceMemory: 8, onLine: true },
    { effectiveType: 'wifi-unknown-future', deviceMemory: 4 },
    { saveData: false, reducedData: false, reducedMotion: false, onLine: true, deviceMemory: 0, effectiveType: '' },
  ]) {
    assert.deepEqual(resolveClipPrefetchPolicy(signals), { allow: true, reason: 'capable' }, JSON.stringify(signals));
    assert.deepEqual(
      resolveFeedVideoPolicy(signals),
      { autoLoad: true, autoPlay: true, reason: 'capable' },
      JSON.stringify(signals),
    );
  }
});

test('constrained, reduced-motion and offline environments skip heavy video autoload and Shorts warmth', () => {
  const cases = [
    [{ saveData: true, effectiveType: '4g' }, 'save-data'],
    [{ reducedData: true, effectiveType: '4g' }, 'reduced-data'],
    [{ reducedMotion: true, effectiveType: '4g' }, 'reduced-motion'],
    [{ onLine: false, effectiveType: '4g' }, 'offline'],
    [{ effectiveType: 'slow-2g' }, 'slow-network'],
    [{ effectiveType: '2g' }, 'slow-network'],
    [{ effectiveType: ' 2G ' }, 'slow-network'],
    [{ effectiveType: '3g' }, 'constrained-network'],
    [{ deviceMemory: 0.5 }, 'low-memory'],
    [{ deviceMemory: 1 }, 'low-memory'],
    [{ deviceMemory: 2, effectiveType: '4g' }, 'low-memory'],
  ];
  for (const [signals, reason] of cases) {
    const clip = resolveClipPrefetchPolicy(signals);
    assert.equal(clip.allow, false, JSON.stringify(signals));
    assert.equal(clip.reason, reason, JSON.stringify(signals));
    const feed = resolveFeedVideoPolicy(signals);
    assert.equal(feed.autoLoad, false, JSON.stringify(signals));
    assert.equal(feed.autoPlay, false, JSON.stringify(signals));
    assert.equal(feed.reason, reason, JSON.stringify(signals));
  }
  // Precedence stays deterministic when several constraints apply.
  assert.equal(resolveClipPrefetchPolicy({ saveData: true, reducedMotion: true, effectiveType: '2g' }).reason, 'save-data');
  assert.equal(resolveClipPrefetchPolicy({ effectiveType: '3g', deviceMemory: 1 }).reason, 'constrained-network');
});

test('readMediaSignals reads connection, memory, online and reduced-motion preferences safely', () => {
  const queries = [];
  const signals = readMediaSignals({
    navigator: {
      connection: { saveData: true, effectiveType: '3G' },
      deviceMemory: 2,
      onLine: false,
    },
    matchMedia: (query) => {
      queries.push(query);
      return { matches: query === '(prefers-reduced-motion: reduce)' };
    },
  });
  assert.deepEqual(signals, {
    saveData: true,
    effectiveType: '3g',
    deviceMemory: 2,
    onLine: false,
    reducedData: false,
    reducedMotion: true,
  });
  assert.deepEqual(queries, ['(prefers-reduced-data: reduce)', '(prefers-reduced-motion: reduce)']);
  assert.equal(resolveClipPrefetchPolicy(signals).reason, 'offline');
  assert.equal(readMediaSignals({ navigator: { mozConnection: { effectiveType: '2g' } } }).effectiveType, '2g');
  assert.equal(readMediaSignals({ navigator: { webkitConnection: { saveData: true } } }).saveData, true);
  assert.equal(readMediaSignals({ navigator: { onLine: 'no' } }).onLine, true, 'malformed onLine stays online');

  const malformed = readMediaSignals({
    navigator: { connection: { saveData: 'yes', effectiveType: 42 }, deviceMemory: Number.NaN, onLine: undefined },
    matchMedia: () => { throw new Error('unsupported query'); },
  });
  assert.deepEqual(malformed, {
    saveData: false,
    effectiveType: '',
    deviceMemory: null,
    onLine: true,
    reducedData: false,
    reducedMotion: false,
  });
  assert.equal(resolveClipPrefetchPolicy(null).allow, true);
  assert.equal(resolveFeedVideoPolicy(null).autoLoad, true);
  assert.equal(readMediaSignals(null).reducedMotion, false);
  assert.equal(readMediaSignals().reducedMotion, false);
  assert.equal(readClipPrefetchPolicy({}).allow, true);
  assert.equal(readFeedVideoPolicy({}).autoLoad, true);
});

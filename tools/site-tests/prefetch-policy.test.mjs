import test from 'node:test';
import assert from 'node:assert/strict';
import {
  IDLE_PREFETCH_FALLBACK_MS,
  IDLE_PREFETCH_SETTLE_MS,
  IDLE_PREFETCH_TIMEOUT_MS,
  PREFETCH_FEATURES,
  PREFETCH_PRIORITY_FEATURES,
  allowIntentPrefetch,
  readPrefetchSignals,
  resolveIdlePrefetchPolicy,
  resolvePrefetchPolicy,
} from '../../site/social/prefetch-policy.js';

test('unknown or capable environments default to the full idle prefetch tier without the Chat graph', () => {
  const unknown = resolvePrefetchPolicy({});
  assert.equal(unknown.tier, 'full');
  assert.equal(unknown.reason, 'capable');
  assert.equal(unknown.allowIdle, true);
  assert.deepEqual(unknown.features, ['notes', 'shorts', 'account', 'authors', 'reports', 'bots']);
  assert.equal(unknown.features, PREFETCH_FEATURES);
  assert.ok(!unknown.features.includes('chat'), 'Chat loads only on intent or click on every tier');
  assert.deepEqual(PREFETCH_FEATURES, PREFETCH_PRIORITY_FEATURES);

  for (const signals of [
    { effectiveType: '4g' },
    { effectiveType: '4G', deviceMemory: 8 },
    { effectiveType: 'wifi-unknown-future', deviceMemory: 4 },
    { saveData: false, reducedData: false, onLine: true, deviceMemory: 0, effectiveType: '' },
  ]) {
    const policy = resolvePrefetchPolicy(signals);
    assert.equal(policy.tier, 'full', JSON.stringify(signals));
    assert.equal(policy.allowIdle, true, JSON.stringify(signals));
  }
});

test('save-data, reduced-data, offline, 2g and very low memory disable the idle wave', () => {
  const cases = [
    [{ saveData: true, effectiveType: '4g' }, 'save-data'],
    [{ reducedData: true, effectiveType: '4g' }, 'reduced-data'],
    [{ onLine: false, effectiveType: '4g' }, 'offline'],
    [{ effectiveType: 'slow-2g' }, 'slow-network'],
    [{ effectiveType: '2g' }, 'slow-network'],
    [{ effectiveType: ' 2G ' }, 'slow-network'],
    [{ deviceMemory: 1 }, 'low-memory'],
    [{ deviceMemory: 0.5 }, 'low-memory'],
  ];
  for (const [signals, reason] of cases) {
    const policy = resolvePrefetchPolicy(signals);
    assert.equal(policy.tier, 'off', JSON.stringify(signals));
    assert.equal(policy.reason, reason, JSON.stringify(signals));
    assert.equal(policy.allowIdle, false, JSON.stringify(signals));
    assert.deepEqual(policy.features, [], JSON.stringify(signals));
  }
  // Precedence: save-data stays the reported reason even on 3g.
  assert.equal(resolvePrefetchPolicy({ saveData: true, effectiveType: '3g' }).reason, 'save-data');
  // A very low-memory device is off even on 4g/unknown networks.
  assert.equal(resolvePrefetchPolicy({ deviceMemory: 1, effectiveType: '4g' }).reason, 'low-memory');
});

test('constrained connections warm the lightweight priority set without the Chat graph', () => {
  for (const signals of [{ effectiveType: '3g' }, { deviceMemory: 2 }]) {
    assert.ok(!resolvePrefetchPolicy(signals).features.includes('chat'));
  }
  for (const signals of [
    { effectiveType: '3g' },
    { effectiveType: '3g', deviceMemory: 4 },
    { deviceMemory: 2, effectiveType: '4g' },
    { deviceMemory: 2 },
  ]) {
    const policy = resolvePrefetchPolicy(signals);
    assert.equal(policy.tier, 'priority', JSON.stringify(signals));
    assert.equal(policy.allowIdle, true, JSON.stringify(signals));
    assert.deepEqual(policy.features, ['notes', 'shorts', 'account', 'authors', 'reports', 'bots']);
    assert.equal(policy.features, PREFETCH_PRIORITY_FEATURES);
    assert.ok(!policy.features.includes('chat'), 'Chat loads on intent or click on constrained devices');
    assert.equal(policy.reason, signals.effectiveType === '3g' ? 'constrained-network' : 'low-memory');
  }
});

test('unknown coarse-pointer mobile browsers stay on the priority tier', () => {
  const policy = resolvePrefetchPolicy({ coarsePointer: true });
  assert.equal(policy.tier, 'priority');
  assert.equal(policy.reason, 'unknown-mobile');
  assert.deepEqual(policy.features, PREFETCH_PRIORITY_FEATURES);
  const knownCapable = resolvePrefetchPolicy({ coarsePointer: true, effectiveType: '4g', deviceMemory: 8 });
  assert.equal(knownCapable.tier, 'full');
});

test('hidden documents defer the idle wave without disabling intent loading', () => {
  const hidden = resolvePrefetchPolicy({ hidden: true, effectiveType: '4g' });
  assert.equal(hidden.tier, 'full');
  assert.equal(hidden.hidden, true);
  assert.equal(hidden.allowIdle, false, 'scheduling waits for visibilitychange before arming idle work');
  assert.equal(hidden.features, PREFETCH_FEATURES);

  const hiddenOff = resolvePrefetchPolicy({ hidden: true, saveData: true });
  assert.equal(hiddenOff.tier, 'off');
  assert.equal(hiddenOff.allowIdle, false);
});

test('readPrefetchSignals safely reads connection, memory, visibility and reduced-data preferences', () => {
  const matches = [];
  const signals = readPrefetchSignals({
    navigator: {
      connection: { saveData: true, effectiveType: '3G' },
      deviceMemory: 2,
      onLine: true,
    },
    document: { visibilityState: 'hidden', hidden: false },
    matchMedia: (query) => {
      matches.push(query);
      return { matches: query === '(prefers-reduced-data: reduce)' };
    },
  });
  assert.deepEqual(signals, {
    saveData: true, effectiveType: '3g', deviceMemory: 2, onLine: true, hidden: true, reducedData: true, coarsePointer: false,
  });
  assert.deepEqual(matches, ['(prefers-reduced-data: reduce)', '(pointer: coarse)']);
  const policy = resolvePrefetchPolicy(signals);
  assert.equal(policy.tier, 'off');
  assert.equal(policy.reason, 'save-data');

  // mozConnection / webkitConnection fallbacks and document.hidden fallback.
  assert.equal(readPrefetchSignals({ navigator: { mozConnection: { effectiveType: '2g' } } }).effectiveType, '2g');
  assert.equal(readPrefetchSignals({ navigator: { webkitConnection: { saveData: true } } }).saveData, true);
  assert.equal(readPrefetchSignals({ document: { hidden: true } }).hidden, true);
  assert.equal(readPrefetchSignals({ document: { visibilityState: 'visible', hidden: true } }).hidden, false);

  // Malformed values fall back to capable defaults; a throwing matchMedia never breaks startup.
  const malformed = readPrefetchSignals({
    navigator: { connection: { saveData: 'yes', effectiveType: 42 }, deviceMemory: Number.NaN, onLine: 'no' },
    document: null,
    matchMedia: () => { throw new Error('unsupported query'); },
  });
  assert.deepEqual(malformed, {
    saveData: false, effectiveType: '', deviceMemory: null, onLine: true, hidden: false, reducedData: false, coarsePointer: false,
  });
  assert.equal(resolvePrefetchPolicy(malformed).tier, 'full');
  assert.equal(resolvePrefetchPolicy(null).tier, 'full');
  assert.equal(readPrefetchSignals(null).hidden, false);
  assert.equal(readPrefetchSignals().reducedData, false);
});

test('intent prefetch ignores connection tier but respects offline', () => {
  assert.equal(allowIntentPrefetch(readPrefetchSignals({})), true);
  assert.equal(allowIntentPrefetch(readPrefetchSignals({
    navigator: { connection: { saveData: true, effectiveType: '2g' }, deviceMemory: 1 },
  })), true, 'user intent still warms the hovered/focused/tapped feature');
  assert.equal(allowIntentPrefetch(readPrefetchSignals({ navigator: { onLine: false } })), false);
});

test('resolveIdlePrefetchPolicy composes signal reading and tier resolution; timing stays polite', () => {
  const policy = resolveIdlePrefetchPolicy({
    navigator: { connection: { effectiveType: '3g' }, deviceMemory: 4 },
    document: { visibilityState: 'visible' },
    matchMedia: () => ({ matches: false }),
  });
  assert.equal(policy.tier, 'priority');
  assert.equal(policy.allowIdle, true);
  assert.ok(IDLE_PREFETCH_SETTLE_MS >= 300, 'settle delay lets first feed media start');
  assert.ok(IDLE_PREFETCH_TIMEOUT_MS >= 2500, 'idle callback waits for a genuine idle window');
  assert.ok(IDLE_PREFETCH_TIMEOUT_MS <= 4000, 'idle callback timeout stays bounded');
  assert.ok(IDLE_PREFETCH_FALLBACK_MS >= 1000, 'non-rIC browsers still get a polite delay');
});

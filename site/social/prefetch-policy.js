// Pure, side-effect-free policy for the signed-in web feature prefetch.
//
// Warming the lazy features after the first feed page makes their first open
// instant, but the full wave pulls 65 modules plus 8 stylesheets. On save-data,
// slow networks or low-memory devices that competes with the feed's visible
// media, so this module classifies the environment into three tiers:
//   full     - capable or unknown desktop; warm every lazy feature.
//   priority - constrained (3g, <= 2 GB memory); warm everything except the
//              heavy Chat graph, which stays on intent or click.
//   off      - save-data, reduced-data, offline, 2g, <= 1 GB memory; no idle
//              prefetch, explicit opens and user intent still load features.
// It never touches browser globals directly; callers pass the environment.

export const IDLE_PREFETCH_SETTLE_MS = 400;
export const IDLE_PREFETCH_TIMEOUT_MS = 3000;
export const IDLE_PREFETCH_FALLBACK_MS = 1200;

export const PREFETCH_FEATURES = Object.freeze([
  'notes', 'chat', 'shorts', 'account', 'authors', 'reports',
]);

// Chat imports 56 of the 65 lazy modules (call, STOMP, ask, clip comments), so
// constrained devices warm the lightweight set and load Chat on intent/click.
export const PREFETCH_PRIORITY_FEATURES = Object.freeze([
  'notes', 'shorts', 'account', 'authors', 'reports',
]);

const EMPTY_FEATURES = Object.freeze([]);
const SLOW_EFFECTIVE_TYPES = new Set(['slow-2g', '2g']);

function normalizeEffectiveType(value) {
  return typeof value === 'string' ? value.trim().toLowerCase() : '';
}

function finitePositive(value) {
  return typeof value === 'number' && Number.isFinite(value) && value > 0 ? value : null;
}

export function readPrefetchSignals(input = {}) {
  const { navigator, document, matchMedia } = input || {};
  const nav = navigator || {};
  const connection = nav.connection || nav.mozConnection || nav.webkitConnection || null;
  const saveData = connection?.saveData === true;
  const effectiveType = normalizeEffectiveType(connection?.effectiveType);
  const deviceMemory = finitePositive(nav.deviceMemory);
  const onLine = nav.onLine !== false;
  const hidden = typeof document?.visibilityState === 'string'
    ? document.visibilityState === 'hidden'
    : document?.hidden === true;
  let reducedData = false;
  let coarsePointer = false;
  if (typeof matchMedia === 'function') {
    try {
      reducedData = Boolean(matchMedia('(prefers-reduced-data: reduce)')?.matches);
    } catch {
      reducedData = false;
    }
    try {
      coarsePointer = Boolean(matchMedia('(pointer: coarse)')?.matches);
    } catch {
      coarsePointer = false;
    }
  }
  return { saveData, effectiveType, deviceMemory, onLine, hidden, reducedData, coarsePointer };
}

export function resolvePrefetchPolicy(signals = {}) {
  const source = signals || {};
  const saveData = source.saveData === true;
  const reducedData = source.reducedData === true;
  const onLine = source.onLine !== false;
  const effectiveType = normalizeEffectiveType(source.effectiveType);
  const deviceMemory = finitePositive(source.deviceMemory);
  const hidden = source.hidden === true;
  const coarsePointer = source.coarsePointer === true;

  let tier = 'full';
  let reason = 'capable';
  if (!onLine) {
    tier = 'off';
    reason = 'offline';
  } else if (saveData) {
    tier = 'off';
    reason = 'save-data';
  } else if (reducedData) {
    tier = 'off';
    reason = 'reduced-data';
  } else if (SLOW_EFFECTIVE_TYPES.has(effectiveType)) {
    tier = 'off';
    reason = 'slow-network';
  } else if (deviceMemory !== null && deviceMemory <= 1) {
    tier = 'off';
    reason = 'low-memory';
  } else if (effectiveType === '3g') {
    tier = 'priority';
    reason = 'constrained-network';
  } else if (deviceMemory !== null && deviceMemory <= 2) {
    tier = 'priority';
    reason = 'low-memory';
  } else if (effectiveType === '' && deviceMemory === null && coarsePointer) {
    // iOS Safari/Firefox expose neither Network Information nor deviceMemory;
    // treat a coarse-pointer device with unknown capabilities conservatively.
    tier = 'priority';
    reason = 'unknown-mobile';
  }

  const features = tier === 'full'
    ? PREFETCH_FEATURES
    : tier === 'priority' ? PREFETCH_PRIORITY_FEATURES : EMPTY_FEATURES;
  return Object.freeze({
    tier,
    reason,
    hidden,
    allowIdle: tier !== 'off' && !hidden,
    features,
  });
}

export function resolveIdlePrefetchPolicy(input = {}) {
  return resolvePrefetchPolicy(readPrefetchSignals(input));
}

// User intent (hover/focus/touch) toward one feature is honored even when the
// idle wave is off or reduced; only offline skips it because the import cannot
// succeed. Click handlers still load the feature on demand either way.
export function allowIntentPrefetch(signals = {}) {
  return signals?.onLine !== false;
}

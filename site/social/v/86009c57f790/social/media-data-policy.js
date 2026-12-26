// Pure, side-effect-free data policy for heavy video media (feed videos and
// Shorts adjacency prefetch). It follows the same connection/device signals as
// prefetch-policy.js, plus prefers-reduced-motion, so constrained or
// motion-sensitive visitors never silently download or autoplay large clips.
// It never touches browser globals directly; callers pass the environment.

const SLOW_EFFECTIVE_TYPES = new Set(['slow-2g', '2g']);
const CONSTRAINED_EFFECTIVE_TYPES = new Set(['slow-2g', '2g', '3g']);
const LOW_MEMORY_GB = 2;

function normalizeEffectiveType(value) {
  return typeof value === 'string' ? value.trim().toLowerCase() : '';
}

function finitePositive(value) {
  return typeof value === 'number' && Number.isFinite(value) && value > 0 ? value : null;
}

function mediaMatches(matchMedia, query) {
  if (typeof matchMedia !== 'function') return false;
  try {
    return Boolean(matchMedia(query)?.matches);
  } catch {
    return false;
  }
}

export function readMediaSignals(input = {}) {
  const { navigator, matchMedia } = input || {};
  const nav = navigator || {};
  const connection = nav.connection || nav.mozConnection || nav.webkitConnection || null;
  return {
    saveData: connection?.saveData === true,
    effectiveType: normalizeEffectiveType(connection?.effectiveType),
    deviceMemory: finitePositive(nav.deviceMemory),
    onLine: nav.onLine !== false,
    reducedData: mediaMatches(matchMedia, '(prefers-reduced-data: reduce)'),
    reducedMotion: mediaMatches(matchMedia, '(prefers-reduced-motion: reduce)'),
  };
}

// Returns the denial reason for constrained environments, or null when media
// may load automatically. Shared by both policies so they stay consistent.
function mediaConstraint(signals) {
  const source = signals || {};
  if (source.onLine === false) return 'offline';
  if (source.saveData === true) return 'save-data';
  if (source.reducedData === true) return 'reduced-data';
  if (source.reducedMotion === true) return 'reduced-motion';
  const effectiveType = normalizeEffectiveType(source.effectiveType);
  if (SLOW_EFFECTIVE_TYPES.has(effectiveType)) return 'slow-network';
  if (CONSTRAINED_EFFECTIVE_TYPES.has(effectiveType)) return 'constrained-network';
  const deviceMemory = finitePositive(source.deviceMemory);
  if (deviceMemory !== null && deviceMemory <= LOW_MEMORY_GB) return 'low-memory';
  return null;
}

// Shorts warmth: never prefetch adjacent clips (up to 25 MiB each) unless the
// environment is unconstrained and the visitor has not asked for reduced motion.
export function resolveClipPrefetchPolicy(signals = {}) {
  const reason = mediaConstraint(signals);
  if (reason) return Object.freeze({ allow: false, reason });
  return Object.freeze({ allow: true, reason: 'capable' });
}

// Feed video: auto-load near the viewport and auto-play when visible are both
// skipped under the same constraints. Manual Load/native Play controls remain.
export function resolveFeedVideoPolicy(signals = {}) {
  const reason = mediaConstraint(signals);
  if (reason) return Object.freeze({ autoLoad: false, autoPlay: false, reason });
  return Object.freeze({ autoLoad: true, autoPlay: true, reason: 'capable' });
}

export function readClipPrefetchPolicy(input = {}) {
  return resolveClipPrefetchPolicy(readMediaSignals(input));
}

export function readFeedVideoPolicy(input = {}) {
  return resolveFeedVideoPolicy(readMediaSignals(input));
}

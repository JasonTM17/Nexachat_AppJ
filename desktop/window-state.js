const path = require('node:path');

const WINDOW_STATE_FILE = 'window-state.json';
const MIN_WIDTH = 420;
const MIN_HEIGHT = 600;
const MAX_DIMENSION = 100000;
const MAX_OFFSET = 1000000;
const MAX_STATE_BYTES = 4096;
const DEFAULT_BOUNDS = Object.freeze({ width: 1220, height: 820 });

function isFiniteNumber(value) {
  return typeof value === 'number' && Number.isFinite(value);
}

function sanitizeWindowBounds(value) {
  if (!value || typeof value !== 'object') return null;
  const { x, y, width, height } = value;
  if (![x, y, width, height].every(isFiniteNumber)) return null;
  const bounds = {
    x: Math.round(x),
    y: Math.round(y),
    width: Math.round(width),
    height: Math.round(height),
  };
  if (bounds.width < MIN_WIDTH || bounds.height < MIN_HEIGHT) return null;
  if (bounds.width > MAX_DIMENSION || bounds.height > MAX_DIMENSION) return null;
  if (Math.abs(bounds.x) > MAX_OFFSET || Math.abs(bounds.y) > MAX_OFFSET) return null;
  return bounds;
}

function sanitizeWindowState(value) {
  const source = value && typeof value === 'object' ? value : {};
  return {
    bounds: sanitizeWindowBounds(source.bounds),
    maximized: source.maximized === true,
  };
}

function stateFilePath(app) {
  try {
    if (!app || typeof app.getPath !== 'function') return null;
    const directory = app.getPath('userData');
    return typeof directory === 'string' && directory.trim()
      ? path.join(directory, WINDOW_STATE_FILE)
      : null;
  } catch {
    return null;
  }
}

function loadWindowState(input = {}) {
  const { app, fs } = input || {};
  const empty = { bounds: null, maximized: false };
  const file = stateFilePath(app);
  if (!file || !fs || typeof fs.readFileSync !== 'function') return empty;
  try {
    const raw = fs.readFileSync(file, 'utf8');
    if (typeof raw !== 'string' || raw.length > MAX_STATE_BYTES) return empty;
    return sanitizeWindowState(JSON.parse(raw));
  } catch {
    // Missing, unreadable or corrupt state falls back to the default window.
    return empty;
  }
}

function saveWindowState(input = {}) {
  const { app, fs, state } = input || {};
  const file = stateFilePath(app);
  if (!file || !fs || typeof fs.writeFileSync !== 'function') return false;
  const safe = sanitizeWindowState(state);
  if (!safe.bounds) return false;
  const payload = JSON.stringify({ bounds: safe.bounds, maximized: safe.maximized });
  try {
    if (typeof fs.mkdirSync === 'function') fs.mkdirSync(path.dirname(file), { recursive: true });
    if (typeof fs.renameSync === 'function') {
      const temporary = `${file}.tmp`;
      try {
        fs.writeFileSync(temporary, payload, 'utf8');
        fs.renameSync(temporary, file);
        return true;
      } catch {
        try { fs.unlinkSync?.(temporary); } catch { /* Best-effort cleanup. */ }
      }
    }
    fs.writeFileSync(file, payload, 'utf8');
    return true;
  } catch {
    return false;
  }
}

function workAreaOf(display) {
  const area = display && typeof display === 'object' ? (display.workArea || display.bounds) : null;
  if (!area || typeof area !== 'object') return null;
  const { x, y, width, height } = area;
  if (![x, y, width, height].every(isFiniteNumber) || width <= 0 || height <= 0) return null;
  return { x, y, width, height };
}

function overlapArea(a, b) {
  const width = Math.min(a.x + a.width, b.x + b.width) - Math.max(a.x, b.x);
  const height = Math.min(a.y + a.height, b.y + b.height) - Math.max(a.y, b.y);
  return width > 0 && height > 0 ? width * height : 0;
}

function boundsFittedToWorkArea(bounds, target) {
  const width = Math.min(bounds.width, target.width);
  const height = Math.min(bounds.height, target.height);
  return {
    x: Math.round(target.x + (target.width - width) / 2),
    y: Math.round(target.y + (target.height - height) / 2),
    width: Math.round(width),
    height: Math.round(height),
  };
}

// First launch (or corrupt state) uses the default 1220x820 window, but small
// or heavily scaled laptop displays may have a work area below that size.
// Fit and center the default on the primary display so no edge starts off-screen.
function defaultWindowBounds(displays, primaryDisplay = null) {
  const areas = (Array.isArray(displays) ? displays : []).map(workAreaOf).filter(Boolean);
  if (areas.length === 0) return { ...DEFAULT_BOUNDS };
  const target = workAreaOf(primaryDisplay) || areas[0];
  if (!target) return { ...DEFAULT_BOUNDS };
  return boundsFittedToWorkArea(DEFAULT_BOUNDS, target);
}

function clampWindowBounds(bounds, displays, primaryDisplay = null) {
  const safe = sanitizeWindowBounds(bounds);
  if (!safe) return null;
  const areas = (Array.isArray(displays) ? displays : []).map(workAreaOf).filter(Boolean);
  if (areas.length === 0) return safe;
  let target = null;
  let bestOverlap = 0;
  for (const area of areas) {
    const score = overlapArea(safe, area);
    if (score > bestOverlap) {
      bestOverlap = score;
      target = area;
    }
  }
  const visible = Boolean(target);
  if (!target) target = workAreaOf(primaryDisplay) || areas[0];
  if (!visible) return boundsFittedToWorkArea(safe, target);
  const width = Math.min(safe.width, target.width);
  const height = Math.min(safe.height, target.height);
  const x = Math.min(Math.max(safe.x, target.x), target.x + target.width - width);
  const y = Math.min(Math.max(safe.y, target.y), target.y + target.height - height);
  return { x: Math.round(x), y: Math.round(y), width, height };
}

function clampWindowStateToDisplays(state, displays, primaryDisplay = null) {
  const safe = sanitizeWindowState(state);
  if (!safe.bounds) return safe;
  return {
    bounds: clampWindowBounds(safe.bounds, displays, primaryDisplay) || safe.bounds,
    maximized: safe.maximized,
  };
}

module.exports = {
  DEFAULT_BOUNDS,
  MIN_HEIGHT,
  MIN_WIDTH,
  WINDOW_STATE_FILE,
  clampWindowBounds,
  clampWindowStateToDisplays,
  defaultWindowBounds,
  loadWindowState,
  sanitizeWindowBounds,
  sanitizeWindowState,
  saveWindowState,
  stateFilePath,
};

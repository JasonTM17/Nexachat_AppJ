const path = require('node:path');

const PREFERENCES_FILE = 'preferences.json';
const MAX_PREFERENCES_BYTES = 4096;

function normalizeLanguage(value) {
  const raw = typeof value === 'string' ? value.trim().toLowerCase() : '';
  if (!raw) return null;
  if (raw === 'vi' || raw.startsWith('vi-') || raw.startsWith('vi_')) return 'vi';
  if (raw === 'en' || raw.startsWith('en-') || raw.startsWith('en_')) return 'en';
  return null;
}

function normalizeTheme(value) {
  const raw = typeof value === 'string' ? value.trim().toLowerCase() : '';
  return raw === 'dark' || raw === 'light' || raw === 'system' ? raw : null;
}

function sanitizePreferences(value) {
  const source = value && typeof value === 'object' ? value : {};
  const normalizedTheme = normalizeTheme(source.theme);
  return {
    language: normalizeLanguage(source.language),
    theme: normalizedTheme === 'system' ? null : normalizedTheme,
  };
}

function preferencesPath(app) {
  try {
    if (!app || typeof app.getPath !== 'function') return null;
    const directory = app.getPath('userData');
    return typeof directory === 'string' && directory.trim()
      ? path.join(directory, PREFERENCES_FILE)
      : null;
  } catch {
    return null;
  }
}

function loadPreferences(input = {}) {
  const { app, fs } = input || {};
  const empty = { language: null, theme: null };
  const file = preferencesPath(app);
  if (!file || !fs || typeof fs.readFileSync !== 'function') return empty;
  try {
    const raw = fs.readFileSync(file, 'utf8');
    if (typeof raw !== 'string' || raw.length > MAX_PREFERENCES_BYTES) return empty;
    return sanitizePreferences(JSON.parse(raw));
  } catch {
    // Missing, unreadable or corrupt preferences fall back to OS defaults.
    return empty;
  }
}

function savePreferences(input = {}) {
  const { app, fs, preferences } = input || {};
  const file = preferencesPath(app);
  if (!file || !fs || typeof fs.writeFileSync !== 'function') return false;
  const safe = sanitizePreferences(preferences);
  const payload = JSON.stringify({
    ...(safe.language ? { language: safe.language } : {}),
    ...(safe.theme ? { theme: safe.theme } : {}),
  });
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

module.exports = {
  PREFERENCES_FILE,
  loadPreferences,
  normalizeLanguage,
  normalizeTheme,
  preferencesPath,
  sanitizePreferences,
  savePreferences,
};

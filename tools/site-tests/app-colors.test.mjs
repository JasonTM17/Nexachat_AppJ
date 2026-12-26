import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const read = (path) => readFileSync(new URL('../../' + path, import.meta.url), 'utf8');

function createThemeContext({ storage = {}, isDark = () => false, landing = true, bridge = null, hash = '' } = {}) {
  const listeners = {};
  const mediaListeners = [];
  const root = {
    setAttribute(key, value) { root[key] = value; },
    removeAttribute(key) { delete root[key]; },
    hasAttribute(key) { return landing && key === 'data-landing'; },
  };
  const toggle = {
    hidden: true,
    click: null,
    setAttribute(key, value) { toggle[key] = value; },
    addEventListener(type, callback) { if (type === 'click') toggle.click = callback; },
  };
  const sources = [{ media: 'not all' }, { media: 'not all' }];
  const store = new Map(Object.entries(storage));
  const context = {
    location: { hash },
    document: {
      documentElement: root,
      addEventListener: (event, callback) => { listeners[event] = callback; },
      querySelector: () => null,
      querySelectorAll: (selector) => (selector === '.hero__social-preview source' ? sources : []),
      getElementById: (id) => (id === 'home-theme' ? toggle : null),
    },
    window: {
      addEventListener: (event, callback) => { listeners['window:' + event] = callback; },
      ...(bridge ? { nexachatDesktop: bridge } : {}),
    },
    localStorage: {
      getItem: (key) => (store.has(key) ? store.get(key) : null),
      setItem: (key, value) => { store.set(key, String(value)); },
      removeItem: (key) => { store.delete(key); },
    },
    matchMedia: (query) => ({
      matches: query === '(prefers-color-scheme: dark)' && isDark(),
      addEventListener: (type, callback) => { if (type === 'change') mediaListeners.push(callback); },
    }),
  };
  vm.runInNewContext(read('site/assets/app-color.js'), context);
  return { root, toggle, sources, store, listeners, mediaListeners, context };
}

test('app color ignores unknown stored values and still works without writable storage', () => {
  const listeners = {};
  const on = (event, callback) => { listeners[event] = callback; };
  const root = {
    removeAttribute: (key) => delete root[key],
    setAttribute: (key, value) => { root[key] = value; },
  };
  const context = {
    document: { documentElement: root, addEventListener: on, querySelector: () => null,
      getElementById: () => ({ addEventListener: on }) },
    window: { addEventListener: on },
    localStorage: { getItem: () => 'invalid', setItem: () => { throw Error('restricted'); } },
  };
  vm.runInNewContext(read('site/assets/app-color.js'), context);
  assert.equal(root['data-app-color'], undefined, 'apply before DOMContentLoaded');
  listeners.DOMContentLoaded();
  assert.equal(root['data-app-color'], undefined);
  listeners.change({ target: { name: 'app-color', value: 'teal', checked: true } });
  assert.equal(root['data-app-color'], 'teal');
  listeners.storage({ key: 'nexa.appColor', newValue: 'plum' });
  assert.equal(root['data-app-color'], undefined, 'keep explicit plum');
  listeners.storage({ key: 'nexa.appColor', newValue: 'unknown' });
  assert.equal(root['data-app-color'], undefined);
  root['data-app-color'] = 'teal';
  context.localStorage.getItem = () => { throw Error('blocked'); };
  vm.runInNewContext(read('site/assets/app-color.js'), context);
  assert.equal(root['data-app-color'], undefined, 'blocked reads still apply plum before paint');
  assert.equal(root['data-theme'], 'light');
});

test('landing and public pages follow the OS dark preference before defaulting to light', () => {
  const dark = createThemeContext({ isDark: () => true });
  assert.equal(dark.root['data-theme'], 'dark', 'pre-paint dark when no preference is stored');
  assert.equal(dark.root['data-theme-toggle'], '', 'landing exposes theme toggle slot before DOMContentLoaded');
  assert.equal(dark.sources[0].media, 'all');
  dark.listeners.DOMContentLoaded();
  assert.equal(dark.toggle.hidden, false);
  assert.equal(dark.toggle['aria-pressed'], 'true');
  assert.equal(dark.toggle['aria-label'], 'Chuyển sang giao diện sáng');
  assert.equal(dark.toggle.title, 'Chuyển sang giao diện sáng');
  dark.toggle.click();
  assert.equal(dark.root['data-theme'], 'light');
  assert.equal(dark.toggle['aria-pressed'], 'false');
  assert.equal(dark.toggle['aria-label'], 'Chuyển sang giao diện tối');
  assert.equal(dark.toggle.title, 'Chuyển sang giao diện tối');
  assert.equal(dark.sources[0].media, 'not all');
  assert.equal(dark.store.get('social.theme.v2'), 'light', 'toggle writes the shared canonical key');
  assert.equal(dark.store.has('nexa.homeTheme'), false, 'landing no longer writes the legacy key');

  const publicPage = createThemeContext({ landing: false, isDark: () => true });
  assert.equal(publicPage.root['data-theme'], 'dark');
  assert.equal(publicPage.root['data-theme-toggle'], undefined, 'non-landing pages must not set data-theme-toggle');
  const lightSystem = createThemeContext({ landing: false, isDark: () => false });
  assert.equal(lightSystem.root['data-theme'], 'light');
  assert.match(read('site/style.css'), /html\[data-theme-toggle\] \.home-theme/);
});

test('landing theme toggle labels follow the stored language and keep aria-pressed in sync', () => {
  const english = createThemeContext({
    storage: { 'nexachat-lang': 'en', 'social.theme.v2': 'light' },
  });
  assert.equal(english.root.lang, 'en');
  assert.equal(english.root['data-lang'], 'en');
  assert.equal(english.toggle['aria-pressed'], 'false');
  assert.equal(english.toggle['aria-label'], 'Switch to dark theme');
  english.listeners.DOMContentLoaded();
  assert.equal(english.toggle['aria-label'], 'Switch to dark theme');
  assert.equal(english.toggle.title, 'Switch to dark theme');
  english.toggle.click();
  assert.equal(english.root['data-theme'], 'dark');
  assert.equal(english.toggle['aria-pressed'], 'true');
  assert.equal(english.toggle['aria-label'], 'Switch to light theme');
  english.toggle.click();
  assert.equal(english.toggle['aria-label'], 'Switch to dark theme');
});

test('SITE-1: landing section anchors hint their pane language before first paint', () => {
  const english = createThemeContext({ hash: '#features-en' });
  assert.equal(english.root['data-lang'], 'en', 'an English section anchor reveals the EN pane pre-paint');
  assert.equal(english.root.lang, 'en');

  const vietnamese = createThemeContext({ hash: '#features-vi', storage: { 'nexachat-lang': 'en' } });
  assert.equal(vietnamese.root['data-lang'], 'vi', 'a Vietnamese section anchor beats a stored EN preference');

  const languageHash = createThemeContext({ hash: '#lang-en' });
  assert.equal(languageHash.root['data-lang'], 'en');

  const neutral = createThemeContext({ hash: '#main', storage: { 'nexachat-lang': 'en' } });
  assert.equal(neutral.root['data-lang'], undefined, 'non-suffixed anchors keep resolving in lang.js');
});

test('legacy landing theme is migrated to social.theme.v2 and canonical choice wins', () => {
  const migrated = createThemeContext({ landing: false, storage: { 'nexa.homeTheme': 'dark' } });
  assert.equal(migrated.root['data-theme'], 'dark');
  assert.equal(migrated.store.get('social.theme.v2'), 'dark', 'legacy choice is migrated on read');
  migrated.listeners.DOMContentLoaded();
  assert.equal(migrated.root['data-theme'], 'dark');

  const landingMigrated = createThemeContext({ storage: { 'nexa.homeTheme': 'dark' } });
  assert.equal(landingMigrated.root['data-theme'], 'dark');
  landingMigrated.listeners.DOMContentLoaded();
  assert.equal(landingMigrated.toggle['aria-pressed'], 'true');
  assert.equal(landingMigrated.store.get('social.theme.v2'), 'dark');

  const canonicalWins = createThemeContext({
    storage: { 'nexa.homeTheme': 'dark', 'social.theme.v2': 'light' },
  });
  assert.equal(canonicalWins.root['data-theme'], 'light', 'canonical key takes precedence over legacy');

  const explicitWins = createThemeContext({ isDark: () => true, storage: { 'social.theme.v2': 'light' } });
  assert.equal(explicitWins.root['data-theme'], 'light', 'explicit preference overrides the OS dark preference');
});

test('storage events and live OS scheme changes keep the theme in sync without writing on OS changes', () => {
  let dark = true;
  const page = createThemeContext({ isDark: () => dark });
  page.listeners.DOMContentLoaded();
  assert.equal(page.root['data-theme'], 'dark');

  page.store.set('nexa.homeTheme', 'light');
  page.listeners['window:storage']({ key: 'nexa.homeTheme', newValue: 'light' });
  assert.equal(page.root['data-theme'], 'light');
  assert.equal(page.store.get('social.theme.v2'), 'light');

  page.store.clear();
  page.listeners['window:storage']({ key: 'social.theme.v2', newValue: null });
  assert.equal(page.root['data-theme'], 'dark', 'clearing the stored choice returns to the OS preference');

  dark = false;
  for (const callback of page.mediaListeners) callback({ matches: false });
  assert.equal(page.root['data-theme'], 'light');
  assert.equal(page.store.has('social.theme.v2'), false, 'following the OS never persists a choice');

  page.store.set('social.theme.v2', 'dark');
  page.listeners['window:storage']({ key: 'social.theme.v2', newValue: 'dark' });
  assert.equal(page.root['data-theme'], 'dark');
  dark = true;
  for (const callback of page.mediaListeners) callback({ matches: true });
  assert.equal(page.root['data-theme'], 'dark', 'an explicit stored choice ignores later OS changes');
});

test('desktop bridge receives the resolved theme on boot and when toggled', () => {
  const reported = [];
  const page = createThemeContext({
    isDark: () => true,
    bridge: { setTheme: (theme) => reported.push(theme) },
  });
  page.listeners.DOMContentLoaded();
  assert.equal(reported.at(-1), 'system');
  page.toggle.click();
  assert.equal(reported.at(-1), 'light');
});

test('public pages and install manifest share the first-paint plum before restoring preferences', () => {
  const manifest = JSON.parse(read('site/manifest.webmanifest'));
  assert.equal(manifest.theme_color, '#733f68');
  for (const name of ['index', 'social/index', '404', 'download', 'join/index', 'privacy', 'terms', 'delete-account']) {
    const html = read('site/' + name + '.html');
    assert.ok(html.includes(`<meta name="theme-color" content="${manifest.theme_color}">`), name);
    assert.match(html, /<script src="(?:\/social\/v\/[0-9a-f]+)?\/assets\/app-color\.js"><\/script>[\s\S]*href="(?:\/social\/v\/[0-9a-f]+)?\/assets\/app-color\.css"/);
  }
});

function luminance(hex) {
  const rgb = hex.match(/../g).map((pair) => Number.parseInt(pair, 16) / 255)
    .map((x) => x <= .04045 ? x / 12.92 : ((x + .055) / 1.055) ** 2.4);
  return .2126 * rgb[0] + .7152 * rgb[1] + .0722 * rgb[2];
}

test('eight palettes align with Android and maintain contrast for filled and tonal controls', () => {
  const css = read('site/assets/app-color.css');
  const names = [...read('site/social/index.html').matchAll(/data-swatch="(\w+)"/g)].map((m) => m[1]);
  assert.equal(new Set(names).size, 8);
  const colors = read('android/app/src/main/java/com/nexachat/data/model/ChatColor.java').toLowerCase();
  const android = (mode) => read('android/app/src/main/res/values' + mode + '/colors_app_accent.xml');
  for (const name of names) {
    const swatch = css.match(new RegExp('data-swatch="' + name + '"\\] \\{ --swatch: #([a-f0-9]{6})'))[1];
    assert.ok(colors.includes(name + '(0xff' + swatch));
    if (name === 'plum') continue;
    const rule = css.split('data-app-color="' + name + '"] {')[1].split('}')[0];
    const [fill, pressed, bright, pale, deep] = [...rule.matchAll(/#([0-9a-f]{6})/g)].map((m) => m[1]);
    assert.equal(fill, swatch);
    assert.ok(android('').includes('accent_' + name + '_primary">#' + fill));
    assert.ok(android('-night').includes('accent_' + name + '_primary">#' + bright));
    for (const [light, dark] of [['ffffff', fill], ['ffffff', pressed], [bright, '11151b'],
      [pale, '141921'], ['ffffff', deep]]) {
      assert.ok((luminance(light) + .05) / (luminance(dark) + .05) >= 4.5, name);
    }
  }
});

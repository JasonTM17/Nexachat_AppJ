import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, existsSync } from 'node:fs';
import vm from 'node:vm';
import { readSocialManifest } from './social-assets.mjs';

const SITE = new URL('../../site/', import.meta.url);
const read = (rel) => readFileSync(new URL(rel, SITE), 'utf8');
const HTML = read('social/index.html');
const SOCIAL_CSS = read('social/social.css');
const HOME_CSS = read('social/home.css');
const BOOT_JS = read('social/social-boot.js');
const APP_JS = read('social/social-app.js');
const NAV_CSS = read('social/styles/navigation.css');
const VERCEL = JSON.parse(read('vercel.json'));
const MANIFEST = readSocialManifest();
const VERSION = MANIFEST.version;
const PREFIX = `/social/v/${VERSION}/`;

const REVALIDATE = 'public, max-age=0, must-revalidate';
const IMMUTABLE = 'public, max-age=31536000, immutable';
const STATIC_PATHS = [
  '/style.css', '/lang.js', '/download.js', '/delete-account.js', '/favicon.svg', '/favicon-32x32.png',
  '/apple-touch-icon.png', '/icon-192.png', '/icon-512.png', '/og-image.png', '/og-image.svg',
  '/assets/app-color.js', '/assets/app-color.css', '/assets/fonts/nexa-fonts.css', '/assets/fonts/manrope-latin.woff2',
  '/assets/social-preview-vi-light.webp', '/assets/social-preview-vi-light-640.webp', '/assets/social-preview-vi-light-960.webp',
  '/social/social-app.js', '/social/social.css', '/social/home.css', '/social/styles/feed.css',
  '/social/assets/chat-empty-icon.svg', '/social/chat/stickers/gc-capybara/hi.webp', '/social/sw.js',
];
// Versioned copies of the Social runtime assets are content-hashed under
// /social/v/<hash>/ and are the only static paths allowed to be immutable.
const VERSIONED_STATIC_PATHS = [
  'social/social-app.js', 'social/social.css', 'social/home.css', 'social/styles/feed.css',
  'social/styles/navigation.css', 'social/chat/domain/emojis.js', 'social/assets/chat-empty-icon.svg',
  'assets/app-color.js', 'assets/app-color.css', 'assets/fonts/nexa-fonts.css',
  'assets/fonts/manrope-latin.woff2', 'assets/social-preview-vi-light.webp',
  'favicon.svg', 'favicon-32x32.png', 'apple-touch-icon.png',
];
const NON_TARGET_PATHS = [
  '/', '/index.html', '/404.html', '/privacy.html', '/terms.html', '/download.html', '/delete-account.html',
  '/social/', '/social/index.html', '/social/clip/11111111-1111-4111-8111-111111111111', '/manifest.webmanifest',
  '/sitemap.xml', '/structured-data.json', '/admin/index.html', '/api/social/v1/posts',
  '/api/social/v1/images/11111111-1111-4111-8111-111111111111',
  '/api/v1/files/avatars/11111111-1111-4111-8111-111111111111.jpg',
  '/social/v/manifest.json', `${PREFIX}`, `${PREFIX}index.html`, '/social/v/not-a-version/social/social-app.js',
];

function headerRules() {
  return (VERCEL.headers || []).map((entry) => ({
    source: entry.source,
    pattern: new RegExp(`^${entry.source}$`),
    headers: Object.fromEntries((entry.headers || []).map(({ key, value }) => [key.toLowerCase(), value])),
  }));
}

function cacheFor(path) {
  let value;
  for (const rule of headerRules()) {
    if (rule.pattern.test(path) && rule.headers['cache-control'] !== undefined) {
      value = rule.headers['cache-control'];
    }
  }
  return value;
}

function headersFor(path) {
  const merged = {};
  for (const rule of headerRules()) {
    if (rule.pattern.test(path)) Object.assign(merged, rule.headers);
  }
  return merged;
}

test('unversioned static assets revalidate, only the hashed /social/v/<hash>/ tree and /admin/assets are immutable, and HTML/API stay untouched', () => {
  for (const path of STATIC_PATHS) {
    assert.equal(cacheFor(path), REVALIDATE, `${path} must revalidate before reuse`);
  }
  for (const path of VERSIONED_STATIC_PATHS) {
    const entry = MANIFEST.files.find((file) => file.path === path);
    assert.ok(entry, `${path} must be part of the versioned asset manifest`);
    assert.equal(entry.url, `${PREFIX}${path}`);
    assert.equal(cacheFor(entry.url), IMMUTABLE, `${entry.url} must be immutable`);
    assert.ok(existsSync(new URL(`social/v/${VERSION}/${path}`, SITE)), `${entry.url} must exist on disk`);
  }
  for (const path of NON_TARGET_PATHS) {
    assert.equal(cacheFor(path), undefined, `${path} must keep platform default or origin-managed Cache-Control`);
  }
  assert.equal(cacheFor('/join/1111111111111111111111111111111111111111111'), 'no-store');
  assert.equal(cacheFor('/join/index.html'), 'no-store');
  assert.equal(cacheFor('/robots.txt'), 'public, max-age=3600');
  assert.equal(cacheFor('/admin/assets/index-Bwnh6PxJ.js'), IMMUTABLE);

  const revalidateRules = (VERCEL.headers || []).filter((entry) =>
    (entry.headers || []).some(({ key, value }) => key.toLowerCase() === 'cache-control' && value === REVALIDATE));
  assert.equal(revalidateRules.length, 3, 'root, /assets and /social static rules are the only revalidate rules');
  for (const rule of revalidateRules) {
    assert.doesNotMatch(rule.source, /admin|api|html/);
    assert.doesNotMatch(rule.source, /\(\.\*\)$/, 'no catch-all cache rule may match documents or HTML');
  }
  const socialRevalidate = revalidateRules.find((rule) => rule.source.startsWith('/social/'));
  assert.ok(socialRevalidate, '/social/ unversioned static rule must exist');
  assert.match(socialRevalidate.source, /^\/social\/\(\(\?!v\/\)\.\*\)/, 'the revalidate rule must exclude the /social/v/ tree');

  const immutableRules = (VERCEL.headers || []).filter((entry) =>
    (entry.headers || []).some(({ key, value }) => key.toLowerCase() === 'cache-control' && value === IMMUTABLE));
  assert.deepEqual(immutableRules.map((rule) => rule.source).sort(), [
    '/admin/assets/(.*)',
    '/social/v/([0-9a-f]+)/(.*)\\.(js|css|woff2|webp|png|svg)',
  ].sort(), 'only the hex-versioned /social/v/<hash>/ asset tree and /admin/assets may be immutable');
  for (const rule of immutableRules) {
    assert.doesNotMatch(rule.source, /^\/\(/, 'immutable rules must not be root catch-alls');
    assert.doesNotMatch(rule.source, /html/);
  }
  for (const entry of VERCEL.headers || []) {
    for (const header of entry.headers || []) {
      assert.doesNotMatch(
        header.value || '',
        /stale-while-revalidate/,
        `${entry.source} must not serve unversioned assets or cached 404s through stale-while-revalidate`,
      );
    }
  }

  // The /social CSP rule and global security headers still cover the
  // versioned tree, and the versioned rule only adds Cache-Control.
  const versionedHeaders = headersFor(`${PREFIX}social/social-app.js`);
  assert.equal(versionedHeaders['cache-control'], IMMUTABLE);
  assert.match(versionedHeaders['content-security-policy'] || '', /script-src 'self'/);
  assert.match(versionedHeaders['content-security-policy'] || '', /img-src 'self' blob:/);
  assert.doesNotMatch(versionedHeaders['content-security-policy'] || '', /img-src[^;]*data:/, 'CSP must not be weakened to allow data: masks');
  assert.equal(versionedHeaders['x-content-type-options'], 'nosniff');
  assert.equal(versionedHeaders['x-frame-options'], 'DENY');
  const versionedFontHeaders = headersFor(`${PREFIX}assets/fonts/manrope-latin.woff2`);
  assert.equal(versionedFontHeaders['cache-control'], IMMUTABLE);
  assert.match(versionedFontHeaders['content-security-policy'] || '', /font-src 'self'/);
  const htmlHeaders = headersFor('/social/');
  assert.equal(htmlHeaders['cache-control'], undefined, 'HTML must keep the platform default revalidation');
  assert.match(htmlHeaders['content-security-policy'] || '', /script-src 'self'/);

  const bySource = new Map((VERCEL.headers || []).map((entry) => [entry.source, entry]));
  const socialHeaders = Object.fromEntries((bySource.get('/social(.*)')?.headers || []).map(({ key, value }) => [key.toLowerCase(), value]));
  assert.match(socialHeaders['content-security-policy'], /img-src 'self' blob:/);
  assert.doesNotMatch(socialHeaders['content-security-policy'], /img-src[^;]*data:/, 'CSP must not be weakened to allow data: masks');
  assert.equal(socialHeaders['cache-control'], undefined, '/social(.*) CSP rule must not add a Cache-Control override');
  for (const apiSource of ['/api/social/v1/(.*)', '/api/v1/files/(.*)']) {
    const headers = Object.fromEntries((bySource.get(apiSource)?.headers || []).map(({ key, value }) => [key.toLowerCase(), value]));
    assert.equal(headers['cache-control'], undefined, `${apiSource} must keep origin Cache-Control`);
    assert.equal(headers['cdn-cache-control'], 'no-store');
    assert.equal(headers['vercel-cdn-cache-control'], 'no-store');
  }
});

test('signed-out welcome reserves the auth column height and only applies feed padding to a visible workspace', () => {
  assert.match(
    HOME_CSS,
    /\.social-layout:has\(\.workspace\[data-active-view="feed"\]:not\(\[hidden\]\)\)\s*\{\s*padding-block-start:\s*clamp\(8px,\s*1\.3vw,\s*22px\);/,
  );
  assert.doesNotMatch(
    HOME_CSS,
    /\.social-layout:has\(\.workspace\[data-active-view="feed"\]\)\s*\{/,
    'hidden workspace must not change the welcome layout padding',
  );
  const desktopWelcome = SOCIAL_CSS.match(/@media \(min-width:\s*56rem\)\s*\{([\s\S]*?)\n\}/);
  assert.ok(desktopWelcome, 'desktop welcome media query must exist');
  assert.match(desktopWelcome[1], /\.welcome-auth-column\s*\{[^}]*min-block-size:\s*34rem;/);
  assert.match(SOCIAL_CSS, /\.welcome-auth-column\s*\{[^}]*align-content:\s*start;[^}]*min-width:\s*0;/);
  assert.match(
    SOCIAL_CSS,
    /html:not\(\[data-signed-in-hint\]\) body:has\(\.welcome:not\(\[hidden\]\)\)\s*\{[^}]*font-family:\s*var\(--social-welcome-font\);/,
  );
  assert.match(
    SOCIAL_CSS,
    /html:not\(\[data-signed-in-hint\]\) \.social-layout:has\(\.welcome:not\(\[hidden\]\)\)\s*\{[^}]*width:\s*min\(100%,\s*80rem\);/,
  );
});

test('signed-in hint pre-paint guard and static workspace skeleton carry no private data or controls', () => {
  const bootIndex = HTML.indexOf(`<script src="${PREFIX}social/social-boot.js"></script>`);
  const entryIndex = HTML.indexOf(`<script type="module" src="${PREFIX}social/social-app.js"></script>`);
  assert.ok(bootIndex > 0 && bootIndex < entryIndex, 'social-boot.js must run before the module entry');
  assert.ok(HTML.indexOf(`<link rel="stylesheet" href="${PREFIX}social/social.css">`) > bootIndex,
    'the hint attribute must be set before the render-blocking social stylesheets');

  const skeletonStart = HTML.indexOf('id="workspace-skeleton"');
  const skeletonEnd = HTML.indexOf('<div class="workspace" id="workspace"', skeletonStart);
  assert.ok(skeletonStart > 0 && skeletonEnd > skeletonStart, 'workspace skeleton must precede #workspace');
  const skeleton = HTML.slice(HTML.lastIndexOf('<div', skeletonStart), skeletonEnd);
  assert.match(skeleton, /class="workspace-skeleton" id="workspace-skeleton" aria-hidden="true" hidden>/);
  assert.doesNotMatch(skeleton, /<(?:img|script|button|input|a|textarea|select|form)\b/i, 'skeleton must be inert and fetch nothing');
  assert.doesNotMatch(skeleton, /data-i18n|data-account-i18n|session-user|home-name|welcome-social-preview/,
    'skeleton must not reuse private or copy-bearing regions');
  assert.equal(skeleton.replace(/<[^>]+>/g, '').trim(), '', 'skeleton has no text content');
  assert.ok(HTML.indexOf('id="welcome"') < skeletonStart, 'skeleton sits outside the welcome shell');

  assert.match(SOCIAL_CSS, /html\[data-signed-in-hint\] \.welcome \{ display: none !important; \}/);
  assert.match(HOME_CSS, /html\[data-signed-in-hint\] \.workspace-skeleton \{ display: grid !important; \}/);
  assert.match(HOME_CSS, /html\[data-signed-in-hint\],\s*body:has\(\.workspace\[data-active-view="feed"\]:not\(\[hidden\]\)\)\s*\{\s*--site-width:\s*88rem;/);
  assert.match(HOME_CSS, /html\[data-signed-in-hint\] \.social-layout\s*\{\s*padding-block-start:\s*clamp\(8px,\s*1\.3vw,\s*22px\);/);
  assert.match(HOME_CSS, /@media \(max-width:\s*55\.99rem\)\s*\{[\s\S]*?\.workspace\[data-active-view="feed"\]\[data-feed-loading="true"\] \.context-panel \{ display: none; \}/);

  // The skeleton mirrors the feed workspace grid (site width, three columns on
  // wide desktops, right rail) and reserves the signed-in header chrome so the
  // restore swap happens at identical geometry.
  assert.match(HOME_CSS, /html\[data-signed-in-hint\] \.workspace \{ display: none !important; \}/);
  assert.match(HOME_CSS, /html\[data-signed-in-hint\] \.header-nav-tabs\[hidden\] \{ display: inline-flex !important; \}/);
  assert.match(HOME_CSS, /@media \(max-width:\s*860px\)\s*\{\s*html\[data-signed-in-hint\] \.header-nav-tabs\[hidden\] \{ display: grid !important; \}/);
  assert.match(HOME_CSS, /html\[data-signed-in-hint\] \.header-session\[hidden\] \{\s*display: inline-flex !important;\s*visibility: hidden;\s*\}/);
  assert.match(HOME_CSS, /\.header-actions::before \{ content: none; \}/);
  assert.match(HOME_CSS, /html\[data-signed-in-hint\] \.header-actions::before,\s*body:has\(\.header-session:not\(\[hidden\]\)\) \.header-actions::before \{\s*content: "";\s*flex: 0 0 auto;\s*inline-size: 48px;\s*block-size: 48px;\s*\}/);
  assert.match(HOME_CSS, /body:has\(\.header-session:not\(\[hidden\]\)\) \.header-actions:has\(\.activity-disclosure:not\(\[hidden\]\)\)::before \{ content: none; \}/);
  assert.match(HOME_CSS, /@media \(min-width:\s*56rem\)\s*\{\s*\.workspace-skeleton \{\s*grid-template-areas: "banner banner" "controls notes" "composer notes" "stream notes";\s*grid-template-columns: minmax\(0, 43rem\) minmax\(17rem, 20rem\);/);
  assert.match(HOME_CSS, /@media \(min-width:\s*72rem\)\s*\{\s*\.workspace-skeleton \{\s*grid-template-areas: "banner banner banner" "nav controls notes" "nav composer notes" "nav stream notes";\s*grid-template-columns: minmax\(13\.5rem, 1fr\) minmax\(31rem, 2\.35fr\) minmax\(18rem, 1\.17fr\);/);
  assert.match(SOCIAL_CSS, /@media \(min-width:\s*1081px\)\s*\{\s*\.header-session \{ inline-size: 17rem; \}\s*\}/);
  assert.match(SOCIAL_CSS, /@media \(min-width:\s*861px\) and \(max-width:\s*1080px\)\s*\{\s*\.header-session \{ inline-size: 12rem; \}\s*\}/);
  assert.match(HOME_CSS, /\.skeleton-nav \{ display: none; \}/);
  assert.match(HOME_CSS, /\.skeleton-rail \{ display: none; grid-area: notes;/);
  for (const marker of ['skeleton-nav', 'skeleton-rail', 'skeleton-notes', 'skeleton-friends']) {
    assert.ok(skeleton.includes(marker), `skeleton markup includes ${marker}`);
  }
  assert.doesNotMatch(skeleton, /data-home|home-online|notes-panel|feed-controls/, 'skeleton stays inert and never reuses live regions');

  const previewTag = HTML.match(/<img class="welcome-preview-web" id="welcome-social-preview"[^>]*>/)?.[0] ?? '';
  assert.ok(previewTag.includes(`src="${PREFIX}assets/social-preview-vi-light.webp"`), 'preview src must use the versioned tree');
  assert.ok(previewTag.includes(
    `srcset="${PREFIX}assets/social-preview-vi-light-640.webp 640w, ${PREFIX}assets/social-preview-vi-light-960.webp 960w, ${PREFIX}assets/social-preview-vi-light.webp 1600w"`,
  ), 'preview srcset candidates must all use the same versioned prefix');
  assert.match(previewTag, /sizes="\(max-width: 720px\) 90vw, \(max-width: 1080px\) 55vw, 768px"/);
  assert.match(previewTag, /width="1600" height="1080" fetchpriority="high" decoding="async"/);
});

test('social-boot.js sets the pre-paint hint only from the boolean "1" flag and tolerates missing storage', () => {
  const runBoot = (storage) => {
    const attrs = new Map();
    const context = {
      window: { localStorage: storage },
      document: {
        documentElement: {
          setAttribute: (name, value) => attrs.set(name, value),
        },
      },
    };
    vm.runInNewContext(BOOT_JS, context);
    return attrs;
  };

  const reads = [];
  const store = {
    getItem: (key) => { reads.push(key); return '1'; },
    setItem: () => { throw new Error('must not write'); },
    removeItem: () => { throw new Error('must not remove'); },
  };
  const attrs = runBoot(store);
  assert.deepEqual([...attrs.entries()], [['data-signed-in-hint', '']]);
  assert.deepEqual(reads, ['social.signedInHint'], 'boot guard reads only the boolean hint key');

  assert.equal(runBoot({ getItem: () => null }).size, 0);
  assert.equal(runBoot({ getItem: () => '0' }).size, 0);
  assert.equal(runBoot({ getItem: () => 'user@example.com' }).size, 0);
  assert.equal(runBoot({ getItem: () => { throw new Error('blocked'); } }).size, 0);
  assert.equal(runBoot(undefined).size, 0);
});

test('social-app.js persists only "1", clears it on sign-out/failure paths, and syncs preview srcset variants', () => {
  assert.match(APP_JS, /const SIGNED_IN_HINT_KEY = 'social\.signedInHint';/);
  const remember = APP_JS.match(/function rememberSignedInHint\(\) \{[\s\S]*?\n\}/)?.[0] ?? '';
  assert.match(remember, /setItem\(SIGNED_IN_HINT_KEY, '1'\)/);
  assert.doesNotMatch(remember, /account|user|token|email|displayName/i, 'hint storage is boolean-only');
  const forget = APP_JS.match(/function forgetSignedInHint\(\) \{[\s\S]*?\n\}/)?.[0] ?? '';
  assert.match(forget, /removeItem\?\.\(SIGNED_IN_HINT_KEY\)/);

  const clearState = APP_JS.match(/function clearSocialState\(\) \{[\s\S]*?\n\}/)?.[0] ?? '';
  assert.match(clearState, /forgetSignedInHint\(\)/);
  const setSignedIn = APP_JS.match(/function setSignedIn\(user, options = \{\}\) \{[\s\S]*?\n\}/)?.[0] ?? '';
  assert.match(setSignedIn, /setStartupHintPending\(false\);/);
  assert.match(setSignedIn, /if \(account\) rememberSignedInHint\(\);/);
  assert.match(setSignedIn, /else forgetSignedInHint\(\);/);
  const restore = APP_JS.match(/async function restoreOnStartup\(\) \{[\s\S]*?\n\}/)?.[0] ?? '';
  assert.match(restore, /if \(startupHintPending\) return;/);
  const bootstrap = APP_JS.match(/async function bootstrapConfig\(\{ attemptRestore = false \} = \{\}\) \{[\s\S]*?\n\}/)?.[0] ?? '';
  assert.ok((bootstrap.match(/forgetSignedInHint\(\);/g) || []).length >= 2, 'restore failure and disabled/unavailable config clear the hint');
  assert.ok((bootstrap.match(/setStartupHintPending\(false\);/g) || []).length >= 2, 'restore failure and disabled config drop the hint attribute');
  const init = APP_JS.match(/export function initSocialApp\(overrides = \{\}\) \{[\s\S]*?\n\}/)?.[0] ?? '';
  assert.match(init, /setStartupHintPending\(readSignedInHint\(\)\);/);
  assert.doesNotMatch(init, /removeAttribute\?\.\('data-signed-in-hint'\)/,
    'the hint attribute must stay on <html> until setSignedIn or a restore failure settles the shell');
  const hintSync = APP_JS.match(/function setStartupHintPending\(value\) \{[\s\S]*?\n\}/)?.[0] ?? '';
  assert.match(hintSync, /documentElement\?\.setAttribute\?\.\('data-signed-in-hint', ''\)/);
  assert.match(hintSync, /documentElement\?\.removeAttribute\?\.\('data-signed-in-hint'\)/);

  const preview = APP_JS.match(/function updateWelcomePreviewImage\(\) \{[\s\S]*?\n\}/)?.[0] ?? '';
  assert.match(preview, /if \(startupHintPending && !account\) \{\s*return;/);
  assert.match(preview, /const nextSrcset = `\$\{base\}-640\.webp 640w, \$\{base\}-960\.webp 960w, \$\{nextSrc\} 1600w`;/);
  assert.match(preview, /setAttribute\('srcset', nextSrcset\)/);
  assert.match(preview, /setAttribute\('src', nextSrc\)/);

  const loadFeed = APP_JS.match(/async function loadFeed\(reset\) \{[\s\S]*?\n\}/)?.[0] ?? '';
  assert.match(loadFeed, /setAttribute\('data-feed-loading', 'true'\)/);
  assert.match(loadFeed, /removeAttribute\('data-feed-loading'\)/);
});

test('chat empty icon mask uses a same-origin SVG asset allowed by the /social CSP', () => {
  assert.doesNotMatch(NAV_CSS, /data:image\/svg\+xml/);
  const glyphStart = NAV_CSS.indexOf('.chat-empty-icon::before');
  const iconGlyph = NAV_CSS.slice(glyphStart, NAV_CSS.indexOf('}', glyphStart));
  assert.match(iconGlyph, /mask:\s*url\("\/social\/assets\/chat-empty-icon\.svg"\)\s*center\s*\/\s*contain\s+no-repeat;/);
  assert.match(iconGlyph, /-webkit-mask:\s*url\("\/social\/assets\/chat-empty-icon\.svg"\)\s*center\s*\/\s*contain\s+no-repeat;/);
  const svgPath = new URL('social/assets/chat-empty-icon.svg', SITE);
  assert.ok(existsSync(svgPath), 'mask SVG asset must exist');
  const svg = readFileSync(svgPath, 'utf8');
  assert.match(svg, /^<svg xmlns="http:\/\/www\.w3\.org\/2000\/svg" viewBox="0 0 24 24"/);
  assert.equal(cacheFor('/social/assets/chat-empty-icon.svg'), REVALIDATE);
});

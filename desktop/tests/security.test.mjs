import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { createRequire } from 'node:module';

const require = createRequire(import.meta.url);
const {
  DEFAULT_START_ORIGIN,
  resolveStartUrl,
  isAppShellUrl,
  isAllowedOrigin,
  isAllowedPermission,
  sanitizeExternalUrl,
  parseUnreadCount,
  resolvePermissionRequestUrl,
  resolvePermissionCheckOrigin,
  handleWillRedirect,
} = require('../security.js');

const MAIN_JS = readFileSync(new URL('../main.js', import.meta.url), 'utf8');
const PRELOAD_JS = readFileSync(new URL('../preload.js', import.meta.url), 'utf8');
const PKG_JSON = JSON.parse(readFileSync(new URL('../package.json', import.meta.url), 'utf8'));

test('resolveStartUrl defaults to nexachat.io.vn/social/ and only honors valid local/https overrides', () => {
  assert.equal(resolveStartUrl({}), `${DEFAULT_START_ORIGIN}/social/`);
  assert.equal(resolveStartUrl({ NEXACHAT_DESKTOP_ORIGIN: 'https://staging.nexachat.io.vn/path' }), 'https://staging.nexachat.io.vn/social/');
  assert.equal(resolveStartUrl({ NEXACHAT_DESKTOP_ORIGIN: 'http://127.0.0.1:8080' }), 'http://127.0.0.1:8080/social/');
  assert.equal(resolveStartUrl({ NEXACHAT_DESKTOP_ORIGIN: 'http://evil.example.com' }), `${DEFAULT_START_ORIGIN}/social/`);
  assert.equal(resolveStartUrl({ NEXACHAT_DESKTOP_ORIGIN: 'javascript:alert(1)' }), `${DEFAULT_START_ORIGIN}/social/`);
});

test('isAllowedOrigin restricts navigation strictly to official origins and denies credentials or foreign hosts', () => {
  assert.equal(isAllowedOrigin('https://nexachat.io.vn/social/#chat', {}), true);
  assert.equal(isAllowedOrigin('https://www.nexachat.io.vn/download.html', {}), true);
  assert.equal(isAllowedOrigin('https://evil.com/', {}), false);
  assert.equal(isAllowedOrigin('https://user:pass@nexachat.io.vn/social/', {}), false);
  assert.equal(isAllowedOrigin('http://nexachat.io.vn/social/', {}), false);
  assert.equal(isAllowedOrigin('file:///etc/passwd', {}), false);
});

test('isAppShellUrl limits in-window navigation to allowed origins and the /social app route', () => {
  assert.equal(isAppShellUrl('https://nexachat.io.vn/social/', {}), true);
  assert.equal(isAppShellUrl('https://nexachat.io.vn/social', {}), true);
  assert.equal(isAppShellUrl('https://nexachat.io.vn/social/chat?x=1#thread-2', {}), true);
  assert.equal(isAppShellUrl('https://www.nexachat.io.vn/social/', {}), true);
  assert.equal(isAppShellUrl('  https://nexachat.io.vn/social/  ', {}), true);

  for (const auxiliary of [
    'https://nexachat.io.vn/',
    'https://nexachat.io.vn/download.html#lang-vi',
    'https://nexachat.io.vn/delete-account.html',
    'https://nexachat.io.vn/privacy.html',
    'https://nexachat.io.vn/terms.html',
    'https://nexachat.io.vn/social-evil/',
    'https://nexachat.io.vn/social/../download.html',
    'https://evil.example/social/',
    'http://nexachat.io.vn/social/',
    'file:///social/',
    null,
    undefined,
  ]) {
    assert.equal(isAppShellUrl(auxiliary, {}), false, String(auxiliary));
  }

  const devEnv = { NEXACHAT_DESKTOP_ORIGIN: 'http://localhost:8080' };
  assert.equal(isAppShellUrl('http://localhost:8080/social/', devEnv), true);
  assert.equal(isAppShellUrl('http://localhost:8080/download.html', devEnv), false);
  assert.equal(isAppShellUrl('https://staging.nexachat.io.vn/social/', { NEXACHAT_DESKTOP_ORIGIN: 'https://staging.nexachat.io.vn' }), true);
  assert.equal(
    isAppShellUrl(
      'https://staging.nexachat.io.vn/social/',
      { NEXACHAT_DESKTOP_ORIGIN: 'https://staging.nexachat.io.vn' },
      { isPackaged: true },
    ),
    false,
  );
});

test('isAllowedPermission denies clipboard-read, sensitive capabilities, and packaged origin overrides', () => {
  assert.equal(isAllowedPermission('notifications', 'https://nexachat.io.vn/social/', {}), true);
  assert.equal(isAllowedPermission('media', 'https://nexachat.io.vn/social/', {}), true);
  assert.equal(isAllowedPermission('clipboard-sanitized-write', 'https://nexachat.io.vn/social/', {}), true);
  assert.equal(isAllowedPermission('clipboard-read', 'https://nexachat.io.vn/social/', {}), false);
  assert.equal(isAllowedPermission('geolocation', 'https://nexachat.io.vn/social/', {}), true);
  assert.equal(isAllowedPermission('openExternal', 'https://nexachat.io.vn/social/', {}), false);
  assert.equal(isAllowedPermission('notifications', 'https://evil.example.com/', {}), false);
  assert.equal(isAllowedPermission('geolocation', 'https://evil.example.com/', {}), false);

  const pkgEnv = { NEXACHAT_DESKTOP_ORIGIN: 'https://evil.example.com' };
  assert.equal(resolveStartUrl(pkgEnv, { isPackaged: true }), `${DEFAULT_START_ORIGIN}/social/`);
  assert.equal(isAllowedOrigin('https://evil.example.com/social/', pkgEnv, { isPackaged: true }), false);
  assert.equal(isAllowedPermission('media', 'https://evil.example.com/social/', pkgEnv, { isPackaged: true }), false);
});

test('sanitizeExternalUrl only passes credential-free https URLs', () => {
  assert.equal(sanitizeExternalUrl('https://github.com/JasonTM17/Nexachat_AppJ/releases'), 'https://github.com/JasonTM17/Nexachat_AppJ/releases');
  assert.equal(sanitizeExternalUrl('http://example.com'), null);
  assert.equal(sanitizeExternalUrl('file:///C:/Windows/System32/calc.exe'), null);
  assert.equal(sanitizeExternalUrl('javascript:alert(1)'), null);
  assert.equal(sanitizeExternalUrl('https://user@example.com'), null);
});

test('parseUnreadCount bounds negative, NaN, and oversized values cleanly', () => {
  assert.equal(parseUnreadCount(-5), 0);
  assert.equal(parseUnreadCount('abc'), 0);
  assert.equal(parseUnreadCount(3.9), 3);
  assert.equal(parseUnreadCount(5000), 999);
});

test('permission request handler fails closed without requestingUrl or securityOrigin and main.js avoids webContents.getURL() (D-H1)', () => {
  assert.equal(resolvePermissionRequestUrl(undefined), '');
  assert.equal(resolvePermissionRequestUrl({}), '');
  assert.equal(resolvePermissionRequestUrl({ securityOrigin: 'https://nexachat.io.vn' }), 'https://nexachat.io.vn');
  assert.equal(
    resolvePermissionRequestUrl({ requestingUrl: 'https://evil.example.com/frame', securityOrigin: 'https://nexachat.io.vn' }),
    '',
  );
  assert.equal(
    resolvePermissionRequestUrl({ requestingUrl: 'https://nexachat.io.vn/social/', securityOrigin: 'null' }),
    '',
  );
  assert.equal(
    resolvePermissionRequestUrl({ requestingUrl: 'https://nexachat.io.vn/social/', embeddingOrigin: 'https://evil.example.com' }),
    '',
  );
  assert.equal(
    resolvePermissionRequestUrl({ requestingUrl: 'https://nexachat.io.vn/social/', embeddingOrigin: 'null' }),
    '',
  );
  assert.equal(
    resolvePermissionRequestUrl({ requestingUrl: 'https://nexachat.io.vn/social/', requestingOrigin: 'https://evil.example.com' }),
    '',
  );
  assert.equal(
    resolvePermissionRequestUrl({
      requestingUrl: 'https://nexachat.io.vn/social/',
      securityOrigin: 'https://nexachat.io.vn',
      embeddingOrigin: 'https://nexachat.io.vn',
    }),
    'https://nexachat.io.vn/social/',
  );
  assert.equal(isAllowedPermission('media', resolvePermissionRequestUrl({}), {}), false);
  assert.equal(isAllowedPermission('notifications', resolvePermissionRequestUrl(null), {}), false);
  assert.equal(isAllowedPermission('media', resolvePermissionRequestUrl({ requestingUrl: 'https://evil.example.com/' }), {}), false);
  assert.equal(isAllowedPermission('media', resolvePermissionRequestUrl({ requestingUrl: 'https://nexachat.io.vn/social/' }), {}), true);

  const handlerStart = MAIN_JS.indexOf('setPermissionRequestHandler');
  const handlerEnd = MAIN_JS.indexOf("win.webContents.on('did-fail-load'", handlerStart);
  assert.ok(handlerStart >= 0 && handlerEnd > handlerStart);
  const handlerBlock = MAIN_JS.slice(handlerStart, handlerEnd);
  assert.match(handlerBlock, /resolvePermissionRequestUrl\(details,\s*process\.env,\s*securityOptions\(\)\)/);
  assert.match(handlerBlock, /setPermissionCheckHandler\(\(_webContents,\s*permission,\s*requestingOrigin,\s*details\)/);
  assert.match(handlerBlock, /resolvePermissionCheckOrigin\(requestingOrigin,\s*details,\s*process\.env,\s*securityOptions\(\)\)/);
  assert.doesNotMatch(handlerBlock, /webContents\.getURL\(\)/);
});

test('permission check handler honors details.securityOrigin when requestingOrigin is empty and fails closed on untrusted/opaque origins (D4-1)', () => {
  assert.equal(resolvePermissionCheckOrigin('', { securityOrigin: 'https://nexachat.io.vn' }), 'https://nexachat.io.vn');
  assert.equal(
    isAllowedPermission('media', resolvePermissionCheckOrigin('', { securityOrigin: 'https://nexachat.io.vn' }), {}),
    true,
  );
  assert.equal(
    isAllowedPermission('media', resolvePermissionCheckOrigin('https://nexachat.io.vn', { securityOrigin: 'null' }), {}),
    false,
  );
  assert.equal(
    isAllowedPermission('media', resolvePermissionCheckOrigin('https://nexachat.io.vn', { securityOrigin: 'https://evil.example.com' }), {}),
    false,
  );
  assert.equal(
    isAllowedPermission('media', resolvePermissionCheckOrigin('https://nexachat.io.vn', { requestingUrl: 'https://evil.example.com/frame' }), {}),
    false,
  );
  assert.equal(
    isAllowedPermission('media', resolvePermissionCheckOrigin('https://nexachat.io.vn', { embeddingOrigin: 'https://evil.example.com' }), {}),
    false,
  );
  assert.equal(
    isAllowedPermission('media', resolvePermissionCheckOrigin('https://evil.example.com', { securityOrigin: 'https://nexachat.io.vn' }), {}),
    false,
  );
  assert.equal(isAllowedPermission('media', resolvePermissionCheckOrigin('', {}), {}), false);
});

test('will-redirect blocks disallowed redirects on every frame and uses 4th arg isMainFrame rather than 3rd arg isInPlace (D-M1)', () => {
  // Main-frame cross-origin redirect (isInPlace=false, isMainFrame=true) must prevent AND openExternal.
  let prevented = 0;
  const opened = [];
  handleWillRedirect(
    { preventDefault: () => { prevented += 1; } },
    'https://github.com/JasonTM17/Nexachat_AppJ/releases',
    false,
    true,
    { env: {}, options: {}, isOfflinePageUrl: () => false, openExternal: (u) => opened.push(u) },
  );
  assert.equal(prevented, 1);
  assert.deepEqual(opened, ['https://github.com/JasonTM17/Nexachat_AppJ/releases']);

  // Subframe in-place redirect (isInPlace=true, isMainFrame=false) must prevent and NOT openExternal.
  let subInPlacePrevented = 0;
  const subInPlaceOpened = [];
  handleWillRedirect(
    { preventDefault: () => { subInPlacePrevented += 1; } },
    'https://evil.example.com/phish',
    true,
    false,
    { env: {}, options: {}, isOfflinePageUrl: () => false, openExternal: (u) => subInPlaceOpened.push(u) },
  );
  assert.equal(subInPlacePrevented, 1);
  assert.deepEqual(subInPlaceOpened, []);

  // Subframe cross-origin redirect (isInPlace=false, isMainFrame=false) must prevent and NOT openExternal.
  let subPrevented = 0;
  const subOpened = [];
  handleWillRedirect(
    { preventDefault: () => { subPrevented += 1; } },
    'https://evil.example.com/phish',
    false,
    false,
    { env: {}, options: {}, isOfflinePageUrl: () => false, openExternal: (u) => subOpened.push(u) },
  );
  assert.equal(subPrevented, 1);
  assert.deepEqual(subOpened, []);

  // Allowed origin redirect does neither preventDefault nor openExternal.
  let allowedPrevented = 0;
  const allowedOpened = [];
  handleWillRedirect(
    { preventDefault: () => { allowedPrevented += 1; } },
    'https://nexachat.io.vn/social/',
    false,
    true,
    { env: {}, options: {}, isOfflinePageUrl: () => false, openExternal: (u) => allowedOpened.push(u) },
  );
  assert.equal(allowedPrevented, 0);
  assert.deepEqual(allowedOpened, []);

  // Verify main.js binds 4 args (event, targetUrl, isInPlace, isMainFrame) and delegates to handleWillRedirect.
  assert.match(MAIN_JS, /contents\.on\('will-redirect',\s*\(event,\s*targetUrl,\s*isInPlace,\s*isMainFrame\)\s*=>/);
  assert.match(MAIN_JS, /handleWillRedirect\(event,\s*targetUrl,\s*isInPlace,\s*isMainFrame/);
});

test('will-redirect applies the app-shell policy to main-frame redirects and only origin rules to subframes', () => {
  const run = (targetUrl, isMainFrame) => {
    let prevented = 0;
    const opened = [];
    handleWillRedirect(
      { preventDefault: () => { prevented += 1; } },
      targetUrl,
      false,
      isMainFrame,
      { env: {}, options: {}, isOfflinePageUrl: () => false, openExternal: (u) => opened.push(u) },
    );
    return { prevented, opened };
  };

  // Auxiliary official pages reached by a main-frame redirect belong in the browser.
  for (const url of [
    'https://nexachat.io.vn/download.html',
    'https://nexachat.io.vn/privacy.html',
    'https://nexachat.io.vn/delete-account.html#lang-vi',
    'https://www.nexachat.io.vn/',
  ]) {
    assert.deepEqual(run(url, true), { prevented: 1, opened: [url] }, url);
  }

  // App-shell redirects (including the www -> apex rewrite) stay in the app window.
  for (const url of [
    'https://nexachat.io.vn/social/',
    'https://nexachat.io.vn/social',
    'https://www.nexachat.io.vn/social/#chat',
    'https://nexachat.io.vn/social/clip/abc',
  ]) {
    assert.deepEqual(run(url, true), { prevented: 0, opened: [] }, url);
  }

  // Same-origin subframe redirects outside /social/ stay in the frame and never pop a browser.
  assert.deepEqual(run('https://nexachat.io.vn/embed/player', false), { prevented: 0, opened: [] });
  // Foreign subframe redirects are still blocked without opening the browser.
  assert.deepEqual(run('https://evil.example.com/phish', false), { prevented: 1, opened: [] });

  // Offline file URLs no longer bypass handleWillRedirect (L16).
  let offlinePrevented = 0;
  const offlineOpened = [];
  handleWillRedirect(
    { preventDefault: () => { offlinePrevented += 1; } },
    'file:///app/offline.html?reason=offline',
    false,
    true,
    { env: {}, options: {}, isOfflinePageUrl: () => true, openExternal: (u) => offlineOpened.push(u) },
  );
  assert.equal(offlinePrevented, 1);
  assert.deepEqual(offlineOpened, []);
});

test('BrowserWindow and preload enforce Electron security hardening flags and package includes offline assets', () => {
  assert.match(MAIN_JS, /contextIsolation:\s*true/);
  assert.match(MAIN_JS, /nodeIntegration:\s*false/);
  assert.match(MAIN_JS, /sandbox:\s*true/);
  assert.match(MAIN_JS, /webSecurity:\s*true/);
  assert.match(MAIN_JS, /allowRunningInsecureContent:\s*false/);
  assert.match(MAIN_JS, /webviewTag:\s*false/);
  assert.match(MAIN_JS, /will-frame-navigate/);
  assert.match(MAIN_JS, /will-attach-webview/);
  assert.match(PRELOAD_JS, /contextBridge\.exposeInMainWorld\('nexachatDesktop'/);
  assert.match(PRELOAD_JS, /acquireGoogleOidcToken/);
  assert.match(PRELOAD_JS, /cancelGoogleOAuth/);
  assert.match(MAIN_JS, /nexachat:google-oauth-cancel/);
  assert.match(PRELOAD_JS, /retryOnline/);
  assert.match(MAIN_JS, /web-contents-created/);
  assert.match(MAIN_JS, /will-redirect/);
  assert.doesNotMatch(PRELOAD_JS, /require\(['"]\./);
  assert.match(MAIN_JS, /pathToFileURL/);
  assert.match(MAIN_JS, /isOfflinePageUrl\(/);
  assert.doesNotMatch(MAIN_JS, /endsWith\('offline\.html'\)/);
  assert.equal(PKG_JSON.desktopName, 'vn.io.nexachat.desktop.desktop');
  assert.equal(PKG_JSON.build.linux.syncDesktopName, true);
  assert.ok(PKG_JSON.build.files.includes('offline.css'));
  assert.ok(PKG_JSON.build.files.includes('offline.js'));
});

test('all local main-process JavaScript imports are included in the desktop package', () => {
  for (const [, localPath] of MAIN_JS.matchAll(/\brequire\(['"]\.\/([^'"]+)['"]\)/g)) {
    const fileName = localPath.endsWith('.js') ? localPath : `${localPath}.js`;
    assert.ok(PKG_JSON.build.files.includes(fileName), `${fileName} is required by main.js but missing from build.files`);
  }
});

test('every local asset referenced by offline.html is on disk and included in the desktop package', () => {
  const offlineHtml = readFileSync(new URL('../offline.html', import.meta.url), 'utf8');
  const refs = [...offlineHtml.matchAll(/\b(?:src|href)="([^"]+)"/g)]
    .map((match) => match[1].split(/[?#]/, 1)[0])
    .filter((ref) => ref.length > 0 && !/^(?:[a-z][a-z0-9+.-]*:|\/\/|#)/i.test(ref));
  for (const required of ['offline.css', 'offline-init.js', 'offline.js', 'assets/icon.svg']) {
    assert.ok(refs.includes(required), `offline.html must reference ${required}`);
  }
  assert.ok(PKG_JSON.build.files.includes('offline.html'));
  for (const ref of refs) {
    assert.ok(PKG_JSON.build.files.includes(ref), `${ref} is referenced by offline.html but missing from build.files`);
    assert.ok(existsSync(new URL(`../${ref}`, import.meta.url)), `${ref} is referenced by offline.html but missing on disk`);
  }
});

test('URL policies retain distinct override, navigation, and external-link rules', () => {
  const env = { NEXACHAT_DESKTOP_ORIGIN: '  http://localhost:8080/other  ' };
  assert.equal(resolveStartUrl(env), 'http://localhost:8080/social/');
  assert.equal(isAllowedOrigin('  http://localhost:8080/social/  ', env), true);
  assert.equal(isAllowedOrigin('http://localhost:8081/social/', env), false);
  assert.equal(sanitizeExternalUrl('http://localhost:8080/social/'), null);
  assert.equal(sanitizeExternalUrl('  https://example.org/path  '), 'https://example.org/path');
  for (const input of [null, undefined, '', 'not a URL', 'https://user:pass@nexachat.io.vn/']) {
    assert.equal(isAllowedOrigin(input, env), false);
    assert.equal(sanitizeExternalUrl(input), null);
  }
  const malformed = { toString() { throw new Error('invalid URL value'); } };
  assert.equal(resolveStartUrl({ NEXACHAT_DESKTOP_ORIGIN: malformed }), `${DEFAULT_START_ORIGIN}/social/`);
  assert.equal(isAllowedOrigin(malformed, env), false);
  assert.equal(sanitizeExternalUrl(malformed), null);
});

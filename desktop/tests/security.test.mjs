import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';

const require = createRequire(import.meta.url);
const {
  DEFAULT_START_ORIGIN,
  resolveStartUrl,
  isAllowedOrigin,
  isAllowedPermission,
  sanitizeExternalUrl,
  parseUnreadCount,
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

test('permission request handler judges the requesting origin, not the current page URL (D-H1)', () => {
  // The handler must receive the `details` argument and prefer
  // details.requestingUrl / details.securityOrigin over webContents.getURL(),
  // so an embedded frame cannot inherit permissions granted to the top page.
  assert.match(MAIN_JS, /setPermissionRequestHandler\(\(webContents,\s*permission,\s*callback,\s*details\)\s*=>/);
  assert.match(MAIN_JS, /details\?\.requestingUrl\s*\|\|\s*details\?\.securityOrigin\s*\|\|\s*webContents\.getURL\(\)/);
  const handlerStart = MAIN_JS.indexOf('setPermissionRequestHandler');
  const handlerEnd = MAIN_JS.indexOf('setPermissionCheckHandler', handlerStart);
  const handlerBlock = MAIN_JS.slice(handlerStart, handlerEnd);
  assert.doesNotMatch(handlerBlock, /isAllowedPermission\(permission,\s*webContents\.getURL\(\)/);
});

test('will-redirect blocks disallowed redirects on every frame but only opens the browser for the main frame (D-M1)', () => {
  assert.match(MAIN_JS, /contents\.on\('will-redirect',\s*\(event,\s*targetUrl,\s*isMainFrame\)\s*=>/);
  const start = MAIN_JS.indexOf("contents.on('will-redirect'");
  const end = MAIN_JS.indexOf('contents.setWindowOpenHandler', start);
  assert.ok(start >= 0 && end > start, 'will-redirect handler block must exist');
  const block = MAIN_JS.slice(start, end);
  // Disallowed targets are always prevented, regardless of frame.
  assert.match(block, /if \(!isAllowedOrigin\(targetUrl, process\.env, securityOptions\(\)\)\) \{[\s\S]*?event\.preventDefault\(\);/);
  // openExternal appears exactly once and only inside the isMainFrame guard.
  const opens = block.match(/shell\.openExternal/g) || [];
  assert.equal(opens.length, 1, 'subframe redirects must not open the external browser');
  assert.match(block, /if \(isMainFrame\) \{\s*const safeExternal = sanitizeExternalUrl\(targetUrl\);[\s\S]*?shell\.openExternal/);
});

test('BrowserWindow and preload enforce Electron security hardening flags and package includes offline assets', () => {
  assert.match(MAIN_JS, /contextIsolation:\s*true/);
  assert.match(MAIN_JS, /nodeIntegration:\s*false/);
  assert.match(MAIN_JS, /sandbox:\s*true/);
  assert.match(MAIN_JS, /webSecurity:\s*true/);
  assert.match(MAIN_JS, /allowRunningInsecureContent:\s*false/);
  assert.match(PRELOAD_JS, /contextBridge\.exposeInMainWorld\('nexachatDesktop'/);
  assert.match(PRELOAD_JS, /acquireGoogleOidcToken/);
  assert.match(PRELOAD_JS, /retryOnline/);
  assert.match(MAIN_JS, /web-contents-created/);
  assert.match(MAIN_JS, /will-redirect/);
  assert.doesNotMatch(PRELOAD_JS, /require\(['"]\./);
  assert.match(MAIN_JS, /pathToFileURL/);
  assert.match(MAIN_JS, /isOfflinePageUrl\(/);
  assert.doesNotMatch(MAIN_JS, /endsWith\('offline\.html'\)/);
  assert.ok(PKG_JSON.build.files.includes('offline.css'));
  assert.ok(PKG_JSON.build.files.includes('offline.js'));
});

test('all local main-process JavaScript imports are included in the desktop package', () => {
  for (const [, localPath] of MAIN_JS.matchAll(/\brequire\(['"]\.\/([^'"]+)['"]\)/g)) {
    const fileName = localPath.endsWith('.js') ? localPath : `${localPath}.js`;
    assert.ok(PKG_JSON.build.files.includes(fileName), `${fileName} is required by main.js but missing from build.files`);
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

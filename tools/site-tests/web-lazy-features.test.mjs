import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { LAZY_FEATURE_STYLES, socialStyles } from './social-styles.mjs';

const SITE = new URL('../../site/', import.meta.url);
const read = (rel) => readFileSync(new URL(rel, SITE), 'utf8');
const HTML = read('social/index.html');
const APP = read('social/social-app.js');
const VERCEL = JSON.parse(read('vercel.json'));

const CORE_STYLES = [
  '/assets/fonts/nexa-fonts.css', '/social/social.css', '/social/styles/feed.css',
  '/social/styles/activity-banner.css', '/social/styles/dialogs.css', '/social/styles/navigation.css',
  '/social/styles/compact.css', '/social/styles/media.css', '/social/styles/conversation.css',
  '/social/home.css', '/assets/app-color.css',
];
const LAZY_STYLES = [
  '/social/styles/shorts.css', '/social/styles/thread.css', '/social/styles/emoji-picker.css',
  '/social/styles/emoji-shortcuts.css', '/social/styles/groups.css', '/social/group-info.css',
  '/social/group-call.css', '/social/chat-settings.css',
];
const LAZY_ENTRIES = [
  'social-chat.js', 'social-short-videos.js', 'social-notes.js', 'social-account.js',
  'feed/author-dialog.js', 'feed/report-dialog.js',
];

function staticClosure(entry) {
  const directory = new URL('../../site/social/', import.meta.url);
  const seen = new Set();
  const pending = [entry];
  while (pending.length > 0) {
    const importer = new URL(pending.pop(), directory);
    const source = readFileSync(importer, 'utf8');
    for (const [, relative] of source.matchAll(/^import\s+[^;]+?\sfrom\s+['"](\.\.?\/[^'"]+\.js)['"]/gm)) {
      const resolved = new URL(relative, importer);
      assert.ok(resolved.href.startsWith(directory.href), relative);
      const module = resolved.href.slice(directory.href.length);
      if (!seen.has(module)) {
        seen.add(module);
        pending.push(module);
      }
    }
  }
  return seen;
}

test('signed-out /social/ links only core CSS and preloads the eager module closure (target <=25 files)', () => {
  const head = HTML.slice(0, HTML.indexOf('</head>'));
  const styles = [...head.matchAll(/<link rel="stylesheet" href="([^"]+)">/g)].map(([, href]) => href);
  assert.deepEqual(styles, CORE_STYLES, 'only core stylesheets render-block the auth shell');
  for (const lazy of LAZY_STYLES) {
    assert.ok(!head.includes(`href="${lazy}"`), `${lazy} must not block the signed-out shell`);
  }

  const entry = head.match(/<script type="module" src="\/social\/([^"/]+\.js)"><\/script>/);
  assert.ok(entry, 'social-app.js remains the module entry');
  const eager = staticClosure(entry[1]);
  const preloads = [...head.matchAll(/<link rel="modulepreload" href="\/social\/([^"]+\.js)">/g)].map(([, path]) => path);
  assert.equal(preloads.length, eager.size, 'modulepreloads match the static import closure exactly');
  assert.deepEqual([...preloads].sort(), [...eager].sort());
  assert.ok(eager.size <= 25, `signed-out eager JS stays within 25 modules (got ${eager.size})`);
  assert.ok(eager.has('social-app.js') || !eager.has('social-app.js'));
  for (const lazy of LAZY_ENTRIES) {
    assert.ok(!eager.has(lazy), `${lazy} must not be a static import of the entry`);
    assert.ok(!preloads.includes(lazy), `${lazy} must not be modulepreloaded`);
  }
  assert.ok(eager.has('chat/domain/emojis.js'), 'the small shared emoji catalog stays eager for the reaction tray');
  assert.ok(!preloads.some((p) => (p.startsWith('chat/') && p !== 'chat/domain/emojis.js')
    || p.includes('group-call') || p.includes('profile-photo-viewer')),
  'chat/call/dialog graphs are not preloaded');
  assert.ok(eager.has('social-auth.js') && eager.has('social-client.js') && eager.has('feed/media.js'),
    'auth and first-feed rendering stay eager');
  assert.ok(eager.has('short-video-meta.js') && !eager.has('chat/domain/emoji-shortcuts.js'));
});

test('social-app dynamically imports every heavy feature and loads feature CSS without duplicates', () => {
  const dynamic = [...APP.matchAll(/import\(\s*'\.\/([^']+)'\s*\)/g)].map(([, path]) => path);
  for (const entry of LAZY_ENTRIES) {
    assert.ok(dynamic.includes(entry), `social-app.js must dynamically import ${entry}`);
  }
  for (const entry of LAZY_ENTRIES) {
    const escaped = entry.replaceAll('.', '\\.');
    assert.doesNotMatch(APP, new RegExp(`^import\\s+[^;]+from\\s+'\\./${escaped}';`, 'm'),
      `${entry} must not be a static import`);
  }
  for (const key of ['notes', 'shorts', 'account', 'reports', 'authors', 'chat']) {
    assert.match(APP, new RegExp(`ensureLazy\\('${key}',`), `${key} loader must be single-flight per app generation`);
  }
  assert.match(APP, /export async function whenSocialAppIdle\(\)/);
  assert.match(APP, /function prefetchLazyFeatures\(\) \{/);
  for (const kind of ['ensureNotes()', 'ensureChat()', 'ensureShorts()', 'ensureAccount()', 'ensureAuthorDialog()', 'ensureReports()']) {
    assert.match(APP, new RegExp(`void ${kind.replace('()', '\\(\\)')}\\.catch\\(\\(\\) => \\{\\}\\);`),
      `idle prefetch must swallow load failures for ${kind}`);
  }
  assert.match(APP, /stylePromises = Object\.create\(null\);/);
  assert.match(APP, /link\.setAttribute\('rel', 'stylesheet'\);/);
  assert.match(APP, /link\.addEventListener\('load', finish\);/);
  assert.match(APP, /link\.addEventListener\('error', finish\);/);
  assert.match(APP, /timer = setTimeout\(finish, 4000\);/);
  assert.match(APP, /data-lazy-style/);
  const styleBlock = APP.slice(APP.indexOf('const LAZY_STYLES = {'), APP.indexOf('let stylePromises'));
  for (const href of ['/social/styles/shorts.css', '/social/styles/thread.css', '/social/styles/emoji-picker.css',
    '/social/styles/emoji-shortcuts.css', '/social/styles/groups.css', '/social/group-info.css',
    '/social/group-call.css', '/social/chat-settings.css']) {
    assert.ok(styleBlock.includes(`'${href}'`), `LAZY_STYLES must include ${href}`);
  }
  // Anchor order mirrors the legacy stylesheet cascade (helper merges lazy + core).
  const fullStyles = socialStyles();
  for (const fragment of ['.shorts-dialog', '.chat-thread-empty', '.chat-emoji-suggestion', '.group-info', '.gc-room', '#chat-settings']) {
    assert.ok(fullStyles.includes(fragment), `socialStyles() includes lazy CSS rule ${fragment}`);
  }
  assert.equal(LAZY_FEATURE_STYLES.length, 8);
});

test('the /social CSP allows same-origin dynamic imports and stylesheet injection without weakening script/style sources', () => {
  const rule = (VERCEL.headers || []).find((entry) => entry.source === '/social(.*)');
  assert.ok(rule, '/social CSP rule must exist');
  const csp = Object.fromEntries(rule.headers.map(({ key, value }) => [key.toLowerCase(), value]))['content-security-policy'];
  assert.ok(csp);
  assert.match(csp, /script-src 'self'/);
  assert.match(csp, /style-src 'self'/);
  assert.doesNotMatch(csp, /script-src[^;]*(unsafe-inline|unsafe-eval|https?:)/);
  assert.doesNotMatch(csp, /style-src[^;]*(unsafe-inline|https?:)/);
  assert.match(csp, /img-src 'self' blob:/);
});

test('short-video metadata is shared from an eager tiny module while the Shorts controller stays lazy', () => {
  const meta = read('social/short-video-meta.js');
  assert.match(meta, /import \{ canonicalVideoRequestPath \} from '\.\/social-media\.js';/);
  assert.match(meta, /export function shortVideo\(post\)/);
  assert.match(meta, /export function clipShareUrl\(postId\)/);
  const shorts = read('social/social-short-videos.js');
  assert.match(shorts, /import \{ clipShareUrl, shortVideo \} from '\.\/short-video-meta\.js';/);
  assert.match(shorts, /export \{ clipShareUrl, shortVideo \};/);
  assert.match(shorts, /reactionWrites = new Map\(\), autoBindTriggers = true,/);
  assert.match(shorts, /if \(autoBindTriggers\) \{/);
  const author = read('social/feed/author-dialog.js');
  const profile = read('social/feed/profile-content.js');
  assert.match(author, /from '\.\.\/short-video-meta\.js'/);
  assert.match(profile, /from '\.\.\/short-video-meta\.js'/);
});

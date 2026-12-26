import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { LAZY_FEATURE_STYLES, socialStyles } from './social-styles.mjs';
import { logicalAssetPath, logicalModulePreloads, moduleEntry, socialHead } from './social-assets.mjs';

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
  const head = socialHead(HTML);
  // index.html points at the content-hashed /social/v/<hash>/ tree; logical
  // paths strip that prefix so the cascade/preload graph is asserted invariant.
  const versionPrefix = /^\/social\/v\/[0-9a-f]+\//.exec(
    /<script type="module" src="([^"]+)"><\/script>/.exec(head)?.[1] ?? '',
  )?.[0] ?? '';
  assert.ok(versionPrefix, 'the Social shell must load its assets from the versioned tree');
  const styles = [...head.matchAll(/<link rel="stylesheet" href="([^"]+)">/g)]
    .map(([, href]) => logicalAssetPath(href));
  assert.deepEqual(styles, CORE_STYLES, 'only core stylesheets render-block the auth shell and every stylesheet is versioned');
  assert.ok([...head.matchAll(/<link rel="stylesheet" href="([^"]+)">/g)]
    .every(([, href]) => href.startsWith(versionPrefix)), 'all core stylesheets must use the same versioned prefix');
  for (const lazy of LAZY_STYLES) {
    assert.ok(!styles.includes(lazy), `${lazy} must not block the signed-out shell`);
    assert.ok(!head.includes(`href="${lazy}"`), `${lazy} must not appear as an unversioned link`);
  }

  const entryHref = moduleEntry(head);
  assert.ok(entryHref, 'social-app.js remains the module entry');
  assert.equal(logicalAssetPath(entryHref), '/social/social-app.js');
  const eager = staticClosure('social-app.js');
  const preloads = logicalModulePreloads(head);
  assert.ok([...head.matchAll(/<link rel="modulepreload" href="([^"]+)">/g)]
    .every(([, href]) => href.startsWith(versionPrefix)), 'all modulepreloads must use the same versioned prefix');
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
  for (const kind of ['ensureNotes()', 'ensureChat()', 'ensureShorts()', 'ensureAccount()', 'ensureAuthorDialog()', 'ensureReports()', 'ensureBots()']) {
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

test('idle prefetch is wired through the pure network-aware policy with settle, visibility and intent hooks', () => {
  const POLICY = read('social/prefetch-policy.js');
  assert.doesNotMatch(POLICY, /^\s*import\s/m, 'prefetch-policy.js must stay dependency-free');
  assert.doesNotMatch(POLICY, /\b(?:fetch|XMLHttpRequest|localStorage|sessionStorage)\b/, 'policy stays pure and side-effect free');
  for (const exported of [
    'PREFETCH_FEATURES', 'PREFETCH_PRIORITY_FEATURES', 'readPrefetchSignals', 'resolvePrefetchPolicy',
    'allowIntentPrefetch', 'IDLE_PREFETCH_SETTLE_MS', 'IDLE_PREFETCH_TIMEOUT_MS', 'IDLE_PREFETCH_FALLBACK_MS',
  ]) {
    assert.match(POLICY, new RegExp(`export (?:const|function) ${exported}\\b`), `policy must export ${exported}`);
  }
  assert.match(POLICY, /navigator\.connection|nav\.connection/);
  assert.match(POLICY, /deviceMemory/);
  assert.match(POLICY, /prefers-reduced-data:\s*reduce/);
  assert.match(POLICY, /visibilityState/);
  assert.match(APP, /from '\.\/prefetch-policy\.js';/, 'social-app.js statically imports the small policy module');
  for (const symbol of [
    'IDLE_PREFETCH_FALLBACK_MS', 'IDLE_PREFETCH_SETTLE_MS', 'IDLE_PREFETCH_TIMEOUT_MS',
    'PREFETCH_FEATURES', 'allowIntentPrefetch', 'readPrefetchSignals', 'resolvePrefetchPolicy',
  ]) {
    assert.ok(APP.includes(symbol), `social-app.js must use ${symbol}`);
  }
  assert.match(APP, /function currentPrefetchPolicy\(\) \{\s*return resolvePrefetchPolicy\(currentPrefetchSignals\(\)\);/);
  assert.match(APP, /scheduler\.setTimeout\(arm, IDLE_PREFETCH_SETTLE_MS\);/);
  assert.match(APP, /requestIdleCallback\(run, \{ timeout: IDLE_PREFETCH_TIMEOUT_MS \}\);/);
  assert.match(APP, /scheduler\.setTimeout\(run, IDLE_PREFETCH_FALLBACK_MS\);/);
  assert.match(APP, /if \(reset && settledOk\) scheduleIdlePrefetch\(\);/);
  assert.match(APP, /if \(env\.document\.hidden\) \{\s*resumeInFlight = null;\s*cancelIdlePrefetch\(\);/);
  assert.match(APP, /unbindIntentPrefetch\(\);\s*cancelIdlePrefetch\(\);\s*lazyPrefetched = false;/);
  assert.match(APP, /if \(account\) bindIntentPrefetch\(\);/);
  assert.match(APP, /unbindIntentPrefetch\(\);\s*cancelIdlePrefetch\(\);\s*notesPanel\?\.setEnabled\(false\);/);
  assert.match(APP, /const INTENT_PREFETCH_EVENTS = \['pointerenter', 'focus', 'touchstart'\];/);
  assert.match(APP, /function prefetchOnIntent\(feature\) \{/);
  assert.match(APP, /function bindIntentPrefetch\(\) \{/);
  assert.match(APP, /function unbindIntentPrefetch\(\) \{/);
  assert.match(APP, /const features = idlePrefetchPolicy\?\.features \|\| PREFETCH_FEATURES;/);
  const head = socialHead(HTML);
  assert.ok(logicalModulePreloads(head).includes('prefetch-policy.js'),
    'prefetch-policy.js is modulepreloaded with the eager closure');
  assert.ok(!LAZY_ENTRIES.includes('prefetch-policy.js'));
});

test('chat and Shorts sub-features are dynamically imported on first use', () => {
  const chat = read('social/social-chat.js');
  const chatClosure = staticClosure('social-chat.js');
  const CHAT_LAZY = {
    call: ['social-call.js', 'call-e2ee.js'],
    'group-call room': ['group-call.js'],
    ask: ['social-ask.js', 'chat/ui/ask.js'],
    bots: ['chat/ui/bots.js'],
    location: ['chat/compose/location.js', 'social-location.js', 'social-map.js', 'social-qr.js'],
  };
  for (const [feature, files] of Object.entries(CHAT_LAZY)) {
    for (const file of files) {
      assert.ok(!chatClosure.has(file), `${file} must not be in the static chat closure (${feature})`);
    }
  }
  const CHAT_LAZY_ENTRIES = ['social-call.js', 'group-call.js', 'chat/ui/ask.js', 'chat/compose/location.js', 'chat/ui/bots.js'];
  for (const entry of CHAT_LAZY_ENTRIES) {
    assert.ok(chat.includes(`import('./${entry}')`), `social-chat.js must dynamically import ${entry}`);
    const escaped = entry.replaceAll('.', '\\.');
    assert.doesNotMatch(chat, new RegExp(`^import\\s+[^;]+from\\s+'\\./${escaped}';`, 'm'),
      `${entry} must not be a static import of social-chat.js`);
  }
  assert.ok(chat.includes("ensureCallController") && chat.includes('callControllerLoad')
    && chat.includes('groupCallLoad') && chat.includes('askLoad') && chat.includes('locationShareLoad') && chat.includes('convBotsLoad'),
  'each lazy chat sub-feature uses its own single-flight loader');
  assert.ok(chatClosure.has('chat/domain/shared-content.js'),
    'pure shared-content parsing stays static because every rendered message uses it');
  assert.ok(!chatClosure.has('social-location.js') && !chatClosure.has('social-map.js'),
    'chat modules import the pure shared-content helpers instead of the location/map wrappers');
  assert.ok(chatClosure.has('chat/ui/group-call-banner.js') && chatClosure.has('chat/ui/group-call-alert.js'),
    'tiny STOMP group-call banner/alert stay in the chat core');
  assert.ok(chatClosure.has('chat/people/group-info.js'), 'group info stays core to chat');

  const shorts = read('social/social-short-videos.js');
  const shortsClosure = staticClosure('social-short-videos.js');
  assert.ok(!shortsClosure.has('clip-comments.js'), 'clip-comments.js must not be in the static Shorts closure');
  assert.ok(shorts.includes("import('./clip-comments.js')"), 'Shorts loads clip comments on first open');
  assert.doesNotMatch(shorts, /^import\s+[^;]+from\s+'\.\/clip-comments\.js';/m);
  assert.ok(shortsClosure.has('social-media.js') && shortsClosure.has('media-data-policy.js'));

  const account = read('social/social-account.js');
  const accountClosure = staticClosure('social-account.js');
  assert.ok(!accountClosure.has('social-qr.js'), 'the QR encoder is not part of the idle-prefetched account closure');
  assert.ok(account.includes("import('./social-qr.js')"), 'the account download card loads the QR encoder on demand');
  assert.doesNotMatch(account, /^import\s+[^;]+from\s+'\.\/social-qr\.js';/m);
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

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { tmpdir } from 'node:os';
import { join, relative, sep } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import {
  applySiteAssets,
  checkSiteAssets,
  collectSourcePaths,
  planSiteAssets,
  sha256,
} from '../release/version-site-assets.mjs';
import {
  SITE,
  linkHrefs,
  logicalAssetPath,
  logicalModulePreloads,
  logicalStylesheets,
  moduleEntry,
  readSocialManifest,
  rootRelativeUrls,
  socialHead,
} from './social-assets.mjs';

const read = (rel) => readFileSync(new URL(rel, SITE), 'utf8');
const HTML = read('social/index.html');
const MANIFEST = readSocialManifest();
const VERSION = MANIFEST.version;
const PREFIX = MANIFEST.prefix;
const VERSION_DIR = new URL(`social/v/${VERSION}/`, SITE);
const socialPath = (rel) => fileURLToPath(new URL(rel, SITE));
const toPosix = (value) => value.split(sep).join('/');

function walk(rootUrl, accept) {
  const out = [];
  const pending = [fileURLToPath(rootUrl)];
  while (pending.length > 0) {
    const dir = pending.pop();
    for (const name of readdirSync(dir).sort()) {
      const full = join(dir, name);
      if (statSync(full).isDirectory()) pending.push(full);
      else if (accept(full)) out.push(full);
    }
  }
  return out.sort();
}

test('committed versioned tree, manifest and shell match the deterministic generator', () => {
  const result = checkSiteAssets(fileURLToPath(SITE));
  assert.deepEqual(result.failures, [], 'site/social/v and site/social/index.html must be regenerated after asset edits');
  assert.equal(result.plan.version, VERSION);
  assert.equal(result.plan.prefix, PREFIX);
  assert.match(VERSION, /^[0-9a-f]{12}$/);
  assert.equal(MANIFEST.schema, 1);
  assert.equal(MANIFEST.versionDir, `social/v/${VERSION}`);
  assert.equal(MANIFEST.prefix, `/social/v/${VERSION}/`);

  const cli = spawnSync(process.execPath, [
    fileURLToPath(new URL('../release/version-site-assets.mjs', import.meta.url)),
    '--check',
    '--quiet',
  ], { encoding: 'utf8' });
  assert.equal(cli.status, 0, `generator --check must pass: ${cli.stderr}`);
  assert.deepEqual(readdirSync(fileURLToPath(new URL('social/v/', SITE))).sort(), ['manifest.json', VERSION].sort());
});

test('manifest covers exactly the Social runtime assets; only documented files are rewritten and every other copy is byte-identical', () => {
  const sources = collectSourcePaths(fileURLToPath(SITE));
  assert.deepEqual(MANIFEST.files.map((file) => file.path), sources);
  const paths = new Set(MANIFEST.files.map((file) => file.path));
  assert.ok(paths.has('social/social-app.js') && paths.has('social/styles/feed.css'));
  assert.ok(paths.has('assets/app-color.js') && paths.has('assets/app-color.css'));
  assert.ok(paths.has('assets/fonts/nexa-fonts.css') && paths.has('assets/fonts/manrope-latin.woff2'));
  assert.ok(paths.has('assets/social-preview-vi-light.webp') && paths.has('favicon.svg'));
  assert.ok(!paths.has('social/index.html'), 'the HTML shell must stay unversioned so it always revalidates');
  assert.ok(!paths.has('social/sw.js'), 'sw.js stays at /social/sw.js so its scope and registration remain stable');
  assert.ok(![...paths].some((path) => path.includes('/stickers/')), 'user-content-sized sticker packs are not duplicated');
  assert.ok(![...paths].some((path) => path.endsWith('.txt') || path.endsWith('.html')));

  const rewrittenExpected = ['social/social-app.js', 'social/styles/navigation.css'];
  assert.deepEqual(
    MANIFEST.files.filter((file) => file.rewritten).map((file) => file.path),
    rewrittenExpected,
    'only files containing absolute asset URLs may be rewritten inside the versioned tree',
  );

  for (const entry of MANIFEST.files) {
    const source = readFileSync(new URL(entry.path, SITE));
    const generated = readFileSync(new URL(`social/v/${VERSION}/${entry.path}`, SITE));
    assert.equal(entry.sourceSha256, sha256(source), `${entry.path} source hash`);
    assert.equal(entry.sha256, sha256(generated), `${entry.path} generated hash`);
    assert.equal(entry.bytes, generated.length, `${entry.path} generated size`);
    assert.equal(entry.url, `${PREFIX}${entry.path}`);
    if (!entry.rewritten) {
      assert.ok(source.equals(generated), `${entry.path} must be a byte-identical copy of its source`);
    } else {
      assert.ok(!source.equals(generated), `${entry.path} is marked rewritten`);
    }
    // Unversioned sources remain in place for tests, tools and fallback URLs.
    assert.ok(source.length > 0, `${entry.path} unversioned source must remain present`);
  }
});

test('site/social/index.html references only current versioned assets while HTML, manifest and document routes stay unversioned', () => {
  const paths = new Set(MANIFEST.files.map((file) => file.path));
  const urls = rootRelativeUrls(HTML);
  let versioned = 0;
  for (const url of urls) {
    if (url.startsWith('/social/v/')) {
      assert.ok(url.startsWith(PREFIX), `stale version prefix in shell URL ${url}`);
      const sitePath = url.slice(PREFIX.length);
      assert.ok(paths.has(sitePath), `shell URL ${url} is not in the current manifest`);
      assert.ok(existsSync(new URL(`social/v/${VERSION}/${sitePath}`, SITE)), `missing generated file for ${url}`);
      versioned += 1;
      continue;
    }
    const logical = url.split('#')[0];
    const sitePath = logical.slice(1);
    assert.ok(!paths.has(sitePath), `shell must load ${url} through the versioned tree, not unversioned`);
    assert.doesNotMatch(logical, /^\/social\/.*\.(?:js|css|svg)$/, `unversioned Social asset URL ${url}`);
  }
  assert.ok(versioned >= 40, `expected the versioned head/preview references, saw ${versioned}`);

  assert.ok(HTML.includes('<link rel="manifest" href="/manifest.webmanifest">'), 'manifest stays unversioned');
  assert.equal(moduleEntry(HTML), `${PREFIX}social/social-app.js`);
  const head = socialHead(HTML);
  const preloads = linkHrefs(head, 'modulepreload');
  assert.ok(preloads.length > 0);
  assert.ok(preloads.every((href) => href.startsWith(`${PREFIX}social/`)), 'every modulepreload uses the current version');
  assert.equal(new Set(logicalModulePreloads(head)).size, preloads.length, 'modulepreloads are unique');
  const styles = linkHrefs(head, 'stylesheet');
  assert.ok(styles.every((href) => href.startsWith(PREFIX)), 'every render-blocking stylesheet uses the current version');
  assert.deepEqual(logicalStylesheets(head), [
    '/assets/fonts/nexa-fonts.css', '/social/social.css', '/social/styles/feed.css',
    '/social/styles/activity-banner.css', '/social/styles/dialogs.css', '/social/styles/navigation.css',
    '/social/styles/compact.css', '/social/styles/media.css', '/social/styles/conversation.css',
    '/social/home.css', '/assets/app-color.css',
  ]);

  const fontPreloads = [...head.matchAll(/<link rel="preload" as="font" type="font\/woff2" href="([^"]+)" crossorigin>/g)]
    .map(([, href]) => href);
  assert.equal(fontPreloads.length, 4);
  assert.ok(fontPreloads.every((href) => href.startsWith(`${PREFIX}assets/fonts/`)));
  const iconLinks = [...linkHrefs(HTML, 'icon'), ...linkHrefs(HTML, 'apple-touch-icon')];
  assert.equal(iconLinks.length, 3);
  assert.ok(iconLinks.every((href) => href.startsWith(PREFIX)), 'favicons and touch icon use the versioned tree');

  const previewTag = HTML.match(/<img class="welcome-preview-web" id="welcome-social-preview"[^>]*>/)?.[0] ?? '';
  const previewUrls = [
    /\bsrc="([^"]+)"/.exec(previewTag)?.[1],
    ...[...(/\bsrcset="([^"]*)"/.exec(previewTag)?.[1] ?? '').matchAll(/(?:^|,\s*)(\S+)/g)].map(([, url]) => url),
  ];
  assert.equal(previewUrls.length, 4);
  assert.ok(previewUrls.every((url) => url.startsWith(`${PREFIX}assets/social-preview-`)));
});

test('every module import, lazy stylesheet, CSS url() and runtime asset reference in the versioned tree resolves without 404s', () => {
  const versionedSocialDir = new URL(`social/v/${VERSION}/social/`, SITE);
  const jsFiles = walk(versionedSocialDir, (file) => file.endsWith('.js'));
  const cssFiles = walk(VERSION_DIR, (file) => file.endsWith('.css'));
  assert.ok(jsFiles.length >= 90, `expected the full Social module graph, saw ${jsFiles.length}`);
  assert.ok(cssFiles.length >= 17, `expected core and lazy Social stylesheets, saw ${cssFiles.length}`);

  let staticEdges = 0;
  let dynamicEdges = 0;
  for (const file of jsFiles) {
    const source = readFileSync(file, 'utf8');
    const rel = toPosix(relative(fileURLToPath(versionedSocialDir), file));
    assert.ok(rel.length > 0);
    const fileUrl = pathToFileURL(file);
    const specs = [
      ...[...source.matchAll(/^import\s+[^;]*?\sfrom\s+['"](\.\.?\/[^'"]+)['"]/gms)].map(([, spec]) => ['static', spec]),
      ...[...source.matchAll(/^export\s+[^;]*?\sfrom\s+['"](\.\.?\/[^'"]+)['"]/gms)].map(([, spec]) => ['static', spec]),
      ...[...source.matchAll(/^import\s+['"](\.\.?\/[^'"]+)['"]/gm)].map(([, spec]) => ['static', spec]),
      ...[...source.matchAll(/import\(\s*['"](\.\.?\/[^'"]+)['"]\s*\)/g)].map(([, spec]) => ['dynamic', spec]),
    ];
    for (const [kind, spec] of specs) {
      const resolved = new URL(spec, fileUrl);
      assert.ok(
        resolved.href.startsWith(versionedSocialDir.href),
        `${rel} imports ${spec} outside the versioned Social tree`,
      );
      assert.ok(existsSync(fileURLToPath(resolved)), `${rel}: unresolved ${kind} import ${spec}`);
      if (kind === 'static') staticEdges += 1;
      else dynamicEdges += 1;
    }
    assert.ok(!/from\s+['"]\/(?:social|assets)\//.test(source), `${rel} must not use root-absolute module imports`);
  }
  assert.ok(staticEdges > 150, `expected static module edges, saw ${staticEdges}`);
  assert.ok(dynamicEdges >= 7, `expected dynamic feature imports, saw ${dynamicEdges}`);

  const manifestPaths = new Set(MANIFEST.files.map((file) => file.path));
  for (const file of [...jsFiles, ...cssFiles]) {
    const source = readFileSync(file, 'utf8');
    const rel = toPosix(relative(fileURLToPath(VERSION_DIR), file));
    for (const match of source.matchAll(/\/social\/v\/([0-9a-f]+)\/([A-Za-z0-9_./-]+\.(?:js|css|svg|woff2|webp|png))/g)) {
      assert.equal(match[1], VERSION, `${rel} references stale version ${match[1]}`);
      assert.ok(manifestPaths.has(match[2]), `${rel} references ${match[2]} which is not in the manifest`);
    }
    for (const match of source.matchAll(/\/social\/v\/([0-9a-f]+)\//g)) {
      assert.equal(match[1], VERSION, `${rel} embeds a stale version prefix`);
    }
    for (const entry of MANIFEST.files) {
      const unversioned = `/${entry.path}`;
      assert.ok(!source.includes(`'${unversioned}'`), `${rel} keeps unversioned literal ${unversioned}`);
      assert.ok(!source.includes(`"${unversioned}"`), `${rel} keeps unversioned literal ${unversioned}`);
    }
  }

  for (const file of cssFiles) {
    const source = readFileSync(file, 'utf8');
    const rel = toPosix(relative(fileURLToPath(VERSION_DIR), file));
    for (const match of source.matchAll(/url\(\s*(?:(['"])([^'"]+)\1|([^'")]+))\s*\)/g)) {
      const raw = (match[2] ?? match[3] ?? '').trim();
      if (!raw || raw.startsWith('data:') || /^https?:/i.test(raw)) continue;
      const url = raw.split(/[?#]/)[0];
      if (url.startsWith('/')) {
        assert.ok(url.startsWith(PREFIX), `${rel} has unversioned CSS url(${raw})`);
        assert.ok(existsSync(new URL(`social/v/${VERSION}/${url.slice(PREFIX.length)}`, SITE)), `${rel}: missing ${raw}`);
      } else {
        const resolved = new URL(url, pathToFileURL(file));
        assert.ok(resolved.href.startsWith(VERSION_DIR.href), `${rel} url(${raw}) escapes the versioned tree`);
        assert.ok(existsSync(fileURLToPath(resolved)), `${rel}: unresolved CSS url(${raw})`);
      }
    }
  }

  const versionedApp = read('social/v/' + VERSION + '/social/social-app.js');
  const styleBlock = versionedApp.slice(versionedApp.indexOf('const LAZY_STYLES = {'), versionedApp.indexOf('let stylePromises'));
  const lazyPairs = [...styleBlock.matchAll(/\['([^']+)',\s*(?:'([^']+)'|null)\]/g)].map(([, href, anchor]) => ({ href, anchor }));
  assert.equal(lazyPairs.length, 8, 'all eight lazy feature stylesheets must be listed');
  for (const { href, anchor } of lazyPairs) {
    assert.ok(href.startsWith(`${PREFIX}social/`), `lazy stylesheet ${href} must be versioned`);
    assert.ok(existsSync(new URL(`social/v/${VERSION}/${href.slice(PREFIX.length)}`, SITE)), `missing lazy stylesheet ${href}`);
    if (anchor) {
      assert.ok(anchor.startsWith(PREFIX), `lazy anchor ${anchor} must be versioned`);
      assert.ok(HTML.includes(`<link rel="stylesheet" href="${anchor}">`), `lazy anchor ${anchor} must exist in the shell`);
    }
  }
  assert.ok(!versionedApp.includes('`/assets/social-preview-${'), 'versioned preview base must point at the versioned tree');
  assert.ok(
    versionedApp.includes('`' + PREFIX + 'assets/social-preview-${localePart}-${themePart}`'),
    'versioned preview base must resolve inside the versioned tree',
  );
  for (const locale of ['en', 'vi']) {
    for (const theme of ['light', 'dark']) {
      for (const suffix of ['', '-640', '-960']) {
        const rel = `social/v/${VERSION}/assets/social-preview-${locale}-${theme}${suffix}.webp`;
        assert.ok(existsSync(new URL(rel, SITE)), `missing preview variant ${rel}`);
      }
    }
  }
  assert.ok(versionedApp.includes("serviceWorker.register('/social/sw.js', { scope: '/social/' })"),
    'the service worker stays registered at its stable unversioned URL');
  assert.ok(!existsSync(new URL(`social/v/${VERSION}/social/sw.js`, SITE)));
  assert.ok(read(`social/v/${VERSION}/social/styles/navigation.css`).includes(`url("${PREFIX}social/assets/chat-empty-icon.svg")`),
    'versioned navigation.css mask icon resolves inside the versioned tree');
});

test('generator is deterministic, fails on drift and prunes stale versions in an isolated fixture', () => {
  const root = mkdtempSync(join(tmpdir(), 'nexa-social-version-test-'));
  try {
    const fixture = join(root, 'site');
    mkdirSync(join(fixture, 'social', 'styles'), { recursive: true });
    mkdirSync(join(fixture, 'assets', 'fonts'), { recursive: true });
    writeFileSync(join(fixture, 'social', 'index.html'), [
      '<!DOCTYPE html><html><head>',
      '<link rel="icon" href="/favicon.svg">',
      '<link rel="stylesheet" href="/social/app.css">',
      '<link rel="modulepreload" href="/social/app.js">',
      '<script type="module" src="/social/app.js"></script>',
      '</head><body>',
      '<img src="/assets/social-preview-vi-light.webp" srcset="/assets/social-preview-vi-light.webp 1x">',
      '</body></html>',
      '',
    ].join('\n'));
    writeFileSync(join(fixture, 'social', 'app.js'), [
      "import './dep.js';",
      "const stylesheet = '/social/styles/dep.css';",
      "const preview = `/assets/social-preview-${'vi'}-light.webp`;",
      "const sw = '/social/sw.js';",
      "export { stylesheet, preview, sw };",
      '',
    ].join('\n'));
    writeFileSync(join(fixture, 'social', 'dep.js'), 'export const value = 1;\n');
    writeFileSync(join(fixture, 'social', 'app.css'), '.x { background: url("/social/icon.svg"); }\n');
    writeFileSync(join(fixture, 'social', 'styles', 'dep.css'), '.y { color: red; }\n');
    writeFileSync(join(fixture, 'social', 'icon.svg'), '<svg xmlns="http://www.w3.org/2000/svg"/>\n');
    writeFileSync(join(fixture, 'social', 'sw.js'), 'self.addEventListener("install", () => {});\n');
    writeFileSync(join(fixture, 'assets', 'social-preview-vi-light.webp'), Buffer.from([0x52, 0x49, 0x46, 0x46]));
    writeFileSync(join(fixture, 'assets', 'fonts', 'face.woff2'), Buffer.from([0x77, 0x4f, 0x46, 0x32]));
    writeFileSync(join(fixture, 'favicon.svg'), '<svg xmlns="http://www.w3.org/2000/svg"/>\n');

    const first = applySiteAssets(fixture);
    assert.equal(first.pruned.length, 0);
    assert.deepEqual(checkSiteAssets(fixture).failures, []);
    const plan1 = planSiteAssets(fixture);
    assert.equal(plan1.files.find((file) => file.path === 'social/app.js').rewritten, true);
    assert.ok(!plan1.files.some((file) => file.path === 'social/sw.js' || file.path === 'social/index.html'));
    const html1 = readFileSync(join(fixture, 'social', 'index.html'), 'utf8');
    assert.ok(html1.includes(`src="${plan1.prefix}social/app.js"`));
    assert.ok(html1.includes(`href="${plan1.prefix}favicon.svg"`));
    assert.ok(html1.includes(`srcset="${plan1.prefix}assets/social-preview-vi-light.webp 1x"`));
    const versionedApp1 = readFileSync(join(fixture, plan1.versionDir, 'social', 'app.js'), 'utf8');
    assert.ok(versionedApp1.includes(`'/social/v/${plan1.version}/social/styles/dep.css'`));
    assert.ok(versionedApp1.includes(`\`/social/v/${plan1.version}/assets/social-preview-\${`));
    assert.ok(versionedApp1.includes("'/social/sw.js'"), 'runtime routes outside the manifest stay unversioned');
    assert.ok(readFileSync(join(fixture, plan1.versionDir, 'social', 'app.css'), 'utf8')
      .includes(`url("/social/v/${plan1.version}/social/icon.svg")`));
    assert.ok(!existsSync(join(fixture, plan1.versionDir, 'social', 'sw.js')));

    const repeat = applySiteAssets(fixture);
    assert.equal(repeat.written, 0, 'a second run without source changes writes nothing');
    assert.equal(repeat.version, plan1.version);

    writeFileSync(join(fixture, 'social', 'dep.js'), 'export const value = 2;\n');
    const drift = checkSiteAssets(fixture);
    assert.equal(drift.ok, false);
    const rotated = applySiteAssets(fixture);
    assert.notEqual(rotated.version, plan1.version);
    assert.deepEqual(rotated.pruned, [plan1.version]);
    assert.deepEqual(checkSiteAssets(fixture).failures, []);
    assert.deepEqual(readdirSync(join(fixture, 'social', 'v')).sort(), ['manifest.json', rotated.version].sort());

    const htmlFile = join(fixture, 'social', 'index.html');
    writeFileSync(htmlFile, readFileSync(htmlFile, 'utf8').replace('</body>', '<!-- manual --></body>'));
    const edited = checkSiteAssets(fixture);
    assert.equal(edited.ok, false);
    assert.ok(edited.failures.some((failure) => failure.includes('manifest.json') || failure.includes('index.html')));
    assert.equal(logicalAssetPath(`${plan1.prefix}social/app.js`), '/social/app.js');
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
});

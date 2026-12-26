#!/usr/bin/env node
// Deterministic content-hash versioning for the static /social/ asset graph.
//
// Production serves site/ as a plain static Vercel site with no build step.
// To let browsers keep the Social JS/CSS/fonts/preview images without a
// conditional revalidation on every visit, this script mirrors the Social
// runtime assets under site/social/v/<hash>/ (preserving their site-relative
// layout so every relative ES module import and CSS url() resolves inside the
// versioned tree) and rewrites site/social/index.html plus the few absolute
// asset URLs embedded in the copied JS/CSS to that prefix.
//
//   site/social/social-app.js        -> /social/v/<hash>/social/social-app.js
//   site/social/styles/feed.css      -> /social/v/<hash>/social/styles/feed.css
//   site/assets/app-color.css        -> /social/v/<hash>/assets/app-color.css
//   site/assets/fonts/*.woff2        -> /social/v/<hash>/assets/fonts/*.woff2
//   site/assets/social-preview-*.webp-> /social/v/<hash>/assets/social-preview-*.webp
//   site/favicon.svg                 -> /social/v/<hash>/favicon.svg
//
// Unversioned source files stay in place (they are the source of truth for
// tests, tools and the unversioned fallback URLs) and keep revalidating. HTML
// stays at /social/index.html with must-revalidate so a deploy always points
// at the new version prefix.
//
// Usage:
//   node tools/release/version-site-assets.mjs            # regenerate in place
//   node tools/release/version-site-assets.mjs --check    # verify committed output
//   node tools/release/version-site-assets.mjs --site <dir> [--check]
//
// Anyone changing files under site/social/ (JS/CSS/SVG) or the shared assets
// it versions must run the generator before committing; site/check.py and the
// site tests fail when the committed tree, manifest or HTML drift.

import { createHash } from 'node:crypto';
import {
  existsSync,
  mkdirSync,
  readdirSync,
  readFileSync,
  rmSync,
  statSync,
  writeFileSync,
} from 'node:fs';
import { dirname, join, relative, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));

export const DEFAULT_SITE_DIR = resolve(HERE, '../../site');
// Bump this token whenever the rewrite rules or source selection change so a
// logic change can never reuse an already-cached version prefix for different
// bytes.
export const HASH_RULE = 'nexa-social-assets-v1';
export const VERSION_LENGTH = 12;
export const VERSION_ROOT = 'social/v';
export const MANIFEST_PATH = 'social/v/manifest.json';
export const HTML_PATH = 'social/index.html';
// Runtime routes that are intentionally NOT versioned: index.html is the
// revalidating shell, sw.js is registered at /social/sw.js with scope /social/
// and must stay at a stable URL, and sticker WebPs are user-content-sized
// assets referenced by a runtime template literal.
const UNVERSIONED_SOCIAL_FILES = new Set(['index.html', 'sw.js']);
const TEXT_ASSET_EXTENSIONS = new Set(['.js', '.css']);

export function sha256(data) {
  return createHash('sha256').update(data).digest('hex');
}

function toPosix(path) {
  return path.split(sep).join('/');
}

function walkFiles(root, { skipDirs = new Set() } = {}) {
  const out = [];
  if (!existsSync(root)) return out;
  const pending = [root];
  while (pending.length > 0) {
    const dir = pending.pop();
    for (const name of readdirSync(dir).sort()) {
      const full = join(dir, name);
      const stat = statSync(full);
      if (stat.isDirectory()) {
        if (skipDirs.has(name)) continue;
        pending.push(full);
      } else if (stat.isFile()) {
        out.push(full);
      }
    }
  }
  return out.sort();
}

function directFiles(dir, accept) {
  if (!existsSync(dir)) return [];
  return readdirSync(dir)
    .sort()
    .filter((name) => accept(name) && statSync(join(dir, name)).isFile())
    .map((name) => join(dir, name));
}

// Stable, explicit source selection. Order is sorted by site-relative POSIX
// path so the content hash never depends on filesystem enumeration order.
export function collectSourcePaths(siteDir = DEFAULT_SITE_DIR) {
  const found = [];
  const push = (full) => found.push(toPosix(relative(siteDir, full)));

  const socialRoot = join(siteDir, 'social');
  for (const full of walkFiles(socialRoot, { skipDirs: new Set(['v']) })) {
    const rel = toPosix(relative(socialRoot, full));
    if (UNVERSIONED_SOCIAL_FILES.has(rel)) continue;
    const ext = rel.slice(rel.lastIndexOf('.'));
    if (ext === '.js' || ext === '.css' || ext === '.svg') push(full);
  }
  for (const rel of ['assets/app-color.js', 'assets/app-color.css', 'favicon.svg', 'favicon-32x32.png', 'apple-touch-icon.png']) {
    const full = join(siteDir, rel);
    if (existsSync(full) && statSync(full).isFile()) push(full);
  }
  for (const full of directFiles(join(siteDir, 'assets', 'fonts'), (name) => name.endsWith('.css') || name.endsWith('.woff2'))) {
    push(full);
  }
  for (const full of directFiles(join(siteDir, 'assets'), (name) => /^social-preview-.+\.webp$/.test(name))) {
    push(full);
  }
  return [...new Set(found)].sort();
}

export function computeVersion(sourcePaths, sourceHashes) {
  const aggregate = sourcePaths.map((path) => `${path}\0${sourceHashes.get(path)}\n`).join('');
  return sha256(`${HASH_RULE}\n${aggregate}`).slice(0, VERSION_LENGTH);
}

// Accepts both the current versioned URL and the unversioned URL for a
// site-relative manifest path so the generator is idempotent across deploys.
function sitePathFromUrl(url) {
  const stripped = url.replace(/^\/social\/v\/[0-9a-f]+\//, '/');
  return stripped.startsWith('/') ? stripped.slice(1) : null;
}

function versionUrl(url, manifestSet, prefix) {
  const sitePath = sitePathFromUrl(url);
  if (sitePath && manifestSet.has(sitePath)) return prefix + sitePath;
  return url;
}

// Rewrites root-absolute asset URLs that correspond to versioned files inside
// copied JS/CSS. Only exact manifest targets are rewritten; runtime routes
// (/social/sw.js, /social/, /social/clip/..., /social/#..., stickers, API
// paths) never match and stay untouched.
export function rewriteAssetText(text, manifestSet, prefix) {
  let output = text.replace(/(['"])(\/(?:social|assets)\/[^'"\s\\?#]*)\1/g, (match, quote, url) => {
    const next = versionUrl(url, manifestSet, prefix);
    return next === url ? match : `${quote}${next}${quote}`;
  });
  output = output.replace(/(`)(\/(?:social|assets)\/[^`$\s]*)\$\{/g, (match, tick, urlPrefix) => {
    const sitePrefix = sitePathFromUrl(urlPrefix);
    if (!sitePrefix || !sitePrefix.includes('/')) return match;
    for (const candidate of manifestSet) {
      if (candidate.startsWith(sitePrefix)) return `${tick}${prefix}${sitePrefix}\${`;
    }
    return match;
  });
  output = output.replace(/url\(\s*(\/(?:social|assets)\/[^'")\s?#]+)\s*\)/g, (match, url) => {
    const next = versionUrl(url, manifestSet, prefix);
    return next === url ? match : `url(${next})`;
  });
  return output;
}

// Rewrites href/src/srcset attributes that resolve to versioned files.
export function rewriteHtmlAssets(html, manifestSet, prefix) {
  let output = html.replace(/(\s(?:href|src)=")([^"]*)(")/g, (match, head, value) => {
    if (!value.startsWith('/')) return match;
    const next = versionUrl(value, manifestSet, prefix);
    return next === value ? match : `${head}${next}${'"'}`;
  });
  output = output.replace(/(\ssrcset=")([^"]*)(")/g, (match, head, value) => {
    const next = value.split(',').map((part) => {
      const candidate = /^(\s*)(\S+)(.*)$/.exec(part);
      if (!candidate) return part;
      const [, lead, url, rest] = candidate;
      if (!url.startsWith('/')) return part;
      return `${lead}${versionUrl(url, manifestSet, prefix)}${rest}`;
    }).join(',');
    return next === value ? match : `${head}${next}${'"'}`;
  });
  return output;
}

// Pure planning step: computes the version, every generated file and the
// rewritten shell HTML without touching the filesystem.
export function planSiteAssets(siteDir = DEFAULT_SITE_DIR) {
  const sourcePaths = collectSourcePaths(siteDir);
  if (sourcePaths.length === 0) throw new Error(`no versioned Social assets found under ${siteDir}`);
  const sourceHashes = new Map();
  const sourceBytes = new Map();
  for (const path of sourcePaths) {
    const bytes = readFileSync(join(siteDir, path));
    sourceBytes.set(path, bytes);
    sourceHashes.set(path, sha256(bytes));
  }
  const version = computeVersion(sourcePaths, sourceHashes);
  const prefix = `/${VERSION_ROOT}/${version}/`;
  const manifestSet = new Set(sourcePaths);
  const files = [];
  for (const path of sourcePaths) {
    const source = sourceBytes.get(path);
    const ext = path.slice(path.lastIndexOf('.'));
    let output = source;
    if (TEXT_ASSET_EXTENSIONS.has(ext)) {
      const rewritten = rewriteAssetText(source.toString('utf8'), manifestSet, prefix);
      output = Buffer.from(rewritten, 'utf8');
    }
    files.push({
      path,
      url: `${prefix}${path}`,
      bytes: output.length,
      sha256: sha256(output),
      sourceSha256: sourceHashes.get(path),
      rewritten: !output.equals(source),
      output,
    });
  }

  const htmlRaw = readFileSync(join(siteDir, HTML_PATH), 'utf8');
  const htmlOutput = rewriteHtmlAssets(htmlRaw, manifestSet, prefix);
  const htmlBuffer = Buffer.from(htmlOutput, 'utf8');

  const manifest = {
    schema: 1,
    hashRule: HASH_RULE,
    version,
    prefix,
    versionDir: `${VERSION_ROOT}/${version}`,
    html: { path: HTML_PATH, sha256: sha256(htmlBuffer) },
    files: files.map(({ output, ...entry }) => entry),
  };
  const manifestText = `${JSON.stringify(manifest, null, 2)}\n`;
  return {
    version,
    prefix,
    versionDir: manifest.versionDir,
    manifestPath: MANIFEST_PATH,
    manifestText,
    files,
    html: { path: HTML_PATH, content: htmlOutput, bytes: htmlBuffer.length, sha256: sha256(htmlBuffer) },
  };
}

function writeIfChanged(file, data) {
  if (existsSync(file)) {
    const current = readFileSync(file);
    const next = Buffer.isBuffer(data) ? data : Buffer.from(data, 'utf8');
    if (current.equals(next)) return false;
  }
  mkdirSync(dirname(file), { recursive: true });
  writeFileSync(file, data);
  return true;
}

function listTree(root) {
  if (!existsSync(root)) return [];
  return walkFiles(root).map((full) => toPosix(relative(root, full))).sort();
}

export function applySiteAssets(siteDir = DEFAULT_SITE_DIR, plan = planSiteAssets(siteDir)) {
  const versionRoot = join(siteDir, VERSION_ROOT);
  const versionDir = join(siteDir, plan.versionDir);
  let written = 0;
  for (const file of plan.files) {
    if (writeIfChanged(join(versionDir, file.path), file.output)) written += 1;
  }
  if (writeIfChanged(join(siteDir, plan.manifestPath), plan.manifestText)) written += 1;
  if (writeIfChanged(join(siteDir, plan.html.path), plan.html.content)) written += 1;

  const pruned = [];
  if (existsSync(versionRoot)) {
    for (const name of readdirSync(versionRoot).sort()) {
      if (name === 'manifest.json' || name === plan.version) continue;
      const stale = join(versionRoot, name);
      rmSync(stale, { recursive: true, force: true });
      pruned.push(name);
    }
  }
  return { written, pruned, version: plan.version };
}

export function checkSiteAssets(siteDir = DEFAULT_SITE_DIR) {
  const failures = [];
  const plan = planSiteAssets(siteDir);
  const manifestFile = join(siteDir, plan.manifestPath);
  const regenerateHint = 'run `node tools/release/version-site-assets.mjs` and commit the result';
  if (!existsSync(manifestFile)) {
    failures.push(`${MANIFEST_PATH} is missing; ${regenerateHint}`);
  } else if (readFileSync(manifestFile, 'utf8') !== plan.manifestText) {
    failures.push(`${MANIFEST_PATH} is stale; ${regenerateHint}`);
  }

  const versionDir = join(siteDir, plan.versionDir);
  const actual = listTree(versionDir);
  const expected = plan.files.map((file) => file.path).sort();
  const actualSet = new Set(actual);
  const expectedSet = new Set(expected);
  for (const path of expected) {
    if (!actualSet.has(path)) {
      failures.push(`missing versioned asset ${plan.versionDir}/${path}; ${regenerateHint}`);
      continue;
    }
    const onDisk = readFileSync(join(versionDir, path));
    const wanted = plan.files.find((file) => file.path === path).output;
    if (!onDisk.equals(wanted)) {
      failures.push(`versioned asset ${plan.versionDir}/${path} does not match its source; ${regenerateHint}`);
    }
  }
  for (const path of actual) {
    if (!expectedSet.has(path)) failures.push(`unexpected stale file ${plan.versionDir}/${path}; ${regenerateHint}`);
  }

  const versionRoot = join(siteDir, VERSION_ROOT);
  if (existsSync(versionRoot)) {
    for (const name of readdirSync(versionRoot).sort()) {
      if (name === 'manifest.json' || name === plan.version) continue;
      failures.push(`stale entry ${VERSION_ROOT}/${name} (current version is ${plan.version}); ${regenerateHint}`);
    }
  }

  const htmlFile = join(siteDir, plan.html.path);
  if (!existsSync(htmlFile)) {
    failures.push(`${HTML_PATH} is missing`);
  } else if (readFileSync(htmlFile, 'utf8') !== plan.html.content) {
    failures.push(`${HTML_PATH} does not reference the current versioned assets; ${regenerateHint}`);
  }

  return { ok: failures.length === 0, failures, plan };
}

function parseArgs(argv) {
  const options = { check: false, siteDir: DEFAULT_SITE_DIR, quiet: false };
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    if (arg === '--check') options.check = true;
    else if (arg === '--quiet') options.quiet = true;
    else if (arg === '--site') {
      i += 1;
      if (!argv[i]) throw new Error('--site requires a directory');
      options.siteDir = resolve(argv[i]);
    } else if (arg === '--print-version') options.printVersion = true;
    else if (arg === '--help' || arg === '-h') options.help = true;
    else throw new Error(`unknown argument: ${arg}`);
  }
  return options;
}

function main() {
  let options;
  try {
    options = parseArgs(process.argv.slice(2));
  } catch (error) {
    console.error(String(error.message || error));
    process.exit(2);
  }
  if (options.help) {
    console.log('Usage: node tools/release/version-site-assets.mjs [--check] [--site <dir>] [--quiet]');
    return;
  }
  if (options.printVersion) {
    console.log(planSiteAssets(options.siteDir).version);
    return;
  }
  if (options.check) {
    const result = checkSiteAssets(options.siteDir);
    if (!result.ok) {
      for (const failure of result.failures) console.error(`version-site-assets: ${failure}`);
      process.exit(1);
    }
    if (!options.quiet) {
      console.log(`version-site-assets: ${result.plan.version} (${result.plan.files.length} files) is up to date`);
    }
    return;
  }
  const plan = planSiteAssets(options.siteDir);
  const result = applySiteAssets(options.siteDir, plan);
  if (!options.quiet) {
    const rewritten = plan.files.filter((file) => file.rewritten).map((file) => file.path);
    console.log(
      `version-site-assets: ${result.version} (${plan.files.length} files, ${result.written} written, `
      + `${result.pruned.length} stale pruned${result.pruned.length ? `: ${result.pruned.join(', ')}` : ''}; `
      + `rewritten: ${rewritten.join(', ') || 'none'})`,
    );
  }
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main();
}

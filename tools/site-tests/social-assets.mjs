import { readFileSync } from 'node:fs';

// The /social/ shell links content-hashed assets under /social/v/<hash>/ (see
// tools/release/version-site-assets.mjs). Tests that assert the logical
// stylesheet/preload graph normalize the versioned URL back to the
// site-relative path so they check the same graph regardless of the hash.
export const SITE = new URL('../../site/', import.meta.url);
export const SOCIAL_VERSION_URL_RE = /^\/social\/v\/[0-9a-f]+\//;

export function logicalAssetPath(url) {
  return String(url).replace(SOCIAL_VERSION_URL_RE, '/');
}

export function readSocialManifest() {
  return JSON.parse(readFileSync(new URL('social/v/manifest.json', SITE), 'utf8'));
}

export function socialHead(html) {
  const end = html.indexOf('</head>');
  return end > 0 ? html.slice(0, end) : html;
}

export function linkHrefs(html, rel) {
  const matcher = new RegExp(`\\brel="${rel}"`);
  return [...html.matchAll(/<link\b[^>]*>/g)]
    .map(([tag]) => tag)
    .filter((tag) => matcher.test(tag))
    .map((tag) => /\bhref="([^"]+)"/.exec(tag)?.[1])
    .filter(Boolean);
}

// Stylesheet hrefs reduced to site-relative logical paths (e.g. /social/home.css).
export function logicalStylesheets(html) {
  return linkHrefs(html, 'stylesheet').map(logicalAssetPath);
}

// Modulepreload hrefs reduced to paths relative to site/social/.
export function logicalModulePreloads(html) {
  return linkHrefs(html, 'modulepreload')
    .map(logicalAssetPath)
    .filter((href) => href.startsWith('/social/'))
    .map((href) => href.slice('/social/'.length));
}

export function moduleEntry(html) {
  const match = /<script type="module" src="([^"]+)"><\/script>/.exec(html);
  return match ? match[1] : null;
}

// Every root-relative href/src URL and every srcset candidate in the document.
export function rootRelativeUrls(html) {
  const urls = [];
  for (const match of html.matchAll(/\s(?:href|src)="([^"]*)"/g)) {
    if (match[1].startsWith('/')) urls.push(match[1]);
  }
  for (const match of html.matchAll(/\ssrcset="([^"]*)"/g)) {
    for (const part of match[1].split(',')) {
      const candidate = /^\s*(\S+)/.exec(part);
      if (candidate && candidate[1].startsWith('/')) urls.push(candidate[1]);
    }
  }
  return urls;
}

/**
 * Regression tests for the "Quiet Confidence" public-site visual refresh.
 * These pin the presentational contract (CSP-safe markup, neutral palette,
 * layered hero, bento grid, download page hierarchy and offline shell) without
 * touching the functional/a11y guarantees covered by the other suites.
 */
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const SITE = new URL('../../site/', import.meta.url);
const read = (path) => readFileSync(new URL(path, SITE), 'utf8');
const INDEX = read('index.html');
const CSS = read('style.css');
const DOWNLOAD = read('download.html');
const OFFLINE_CSS = readFileSync(new URL('../../desktop/offline.css', import.meta.url), 'utf8');

function homePane(lang) {
  const start = INDEX.indexOf(`<div class="home-lang-pane" id="lang-${lang}"`);
  assert.ok(start >= 0, `missing home pane #lang-${lang}`);
  const end = INDEX.indexOf('<div class="home-lang-pane"', start + 1);
  return INDEX.slice(start, end > start ? end : undefined);
}

function downloadSection(lang) {
  const start = DOWNLOAD.indexOf(`<section id="lang-${lang}"`);
  assert.ok(start >= 0, `missing download section #lang-${lang}`);
  const end = DOWNLOAD.indexOf('</section>', start);
  assert.ok(end > start, `unterminated download section #lang-${lang}`);
  return DOWNLOAD.slice(start, end);
}

test('landing header is a glass navigation bar with localized links and 44px targets', () => {
  assert.match(CSS, /\.home-header\s*\{[^}]*position:\s*sticky;[^}]*backdrop-filter:\s*blur\(18px\)\s*saturate\(1\.5\);/);
  assert.match(CSS, /\.home-header\s*\{[^}]*-webkit-backdrop-filter:\s*blur\(18px\)\s*saturate\(1\.5\);/);
  assert.match(CSS, /@supports not \(\(backdrop-filter: blur\(1px\)\) or \(-webkit-backdrop-filter: blur\(1px\)\)\)\s*\{\s*\.home-header\s*\{\s*background-color:\s*var\(--bg-color\);/);

  for (const [lang, feature, download] of [['vi', 'Tính năng', '/download.html#lang-vi'], ['en', 'Features', '/download.html#lang-en']]) {
    assert.ok(INDEX.includes(`<a class="home-nav-link home-localized" href="#features-${lang}" lang="${lang}">${feature}</a>`), `${lang} feature link`);
    assert.ok(INDEX.includes(`<a class="home-nav-link home-localized" href="${download}" lang="${lang}">`), `${lang} download link`);
    assert.ok(INDEX.includes(`<a class="home-social-link home-localized" href="/social/#lang-${lang}" lang="${lang}">Social</a>`), `${lang} social link`);
  }
  // The header links hide on narrow viewports instead of wrapping into the hero.
  assert.match(CSS, /@media \(max-width: 56rem\)\s*\{\s*\.home-header__links\s*\{\s*display:\s*none;\s*\}\s*\}/);
  // Touch targets stay at least 44px in the header.
  const navLink = CSS.match(/\.home-nav-link\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(navLink, /min-height:\s*2\.75rem;/);
  const socialBlock = CSS.match(/\.home-lang,\s*\.home-social-link\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(socialBlock, /min-width:\s*2\.75rem;/);
  assert.match(socialBlock, /min-height:\s*2\.75rem;/);
  const toggleBlock = CSS.match(/\.home-theme:not\(\[hidden\]\),\s*html\[data-theme-toggle\] \.home-theme\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(toggleBlock, /width:\s*2\.75rem;/);
  assert.match(toggleBlock, /height:\s*2\.75rem;/);
});

test('landing hero pairs editorial typography with a layered product stage in both panes', () => {
  for (const lang of ['vi', 'en']) {
    const pane = homePane(lang);
    assert.match(pane, /<p class="eyebrow hero__eyebrow">NexaChat · Android \+ Web<\/p>/);
    assert.match(pane, /<h1 id="hero-title-(?:vi|en)" class="hero__title">[^<]+<span>[^<]+<\/span><\/h1>/);
    assert.equal((pane.match(/class="product-route"/g) || []).length, 2, `${lang} keeps two product routes`);
    assert.equal((pane.match(/class="product-route__icon"/g) || []).length, 2, `${lang} CTA icons`);
    assert.equal((pane.match(/class="product-route__arrow"/g) || []).length, 2, `${lang} CTA arrows`);
    assert.match(pane, /<ul class="hero__specs">\s*<li>Android 8\.0\+<\/li>\s*<li>macOS · Windows · Linux<\/li>\s*<li>iOS Web App<\/li>\s*<\/ul>/);
    // Product imagery stays wrapped in the layered stage: screenshot first, floating phone second.
    assert.match(pane, /<div class="hero__stage">\s*<picture class="hero__social-preview">[\s\S]*?<\/picture>\s*<div class="phone hero__phone" aria-hidden="true">/);
    // CSP-safe markup: icons are inline SVG only, never inline styles or scripts.
    assert.doesNotMatch(pane, /\sstyle=|\son[a-z]+=|<script\b/i);
  }
  assert.match(CSS, /\.hero__title span\s*\{[^}]*color:\s*var\(--home-accent\);/);
  assert.match(CSS, /\.hero::after\s*\{[^}]*linear-gradient\(to right, var\(--home-grid-line\) 1px, transparent 1px\)/);
  // Restrained monochrome CTA: the old fixed pink/purple wash is gone from the shared sheet.
  assert.match(CSS, /\.cta\s*\{[^}]*background:\s*var\(--home-cta-bg\);/);
  assert.doesNotMatch(CSS, /#a15987|linear-gradient\(116deg,\s*#4a2749/);
  assert.match(CSS, /:root:not\(\[data-theme="dark"\]\) body\.home\s*\{[^}]*--bg-color:\s*#ffffff;[^}]*--border-color:\s*#e6e6eb;/);
  assert.match(CSS, /:root\[data-theme="dark"\] body\.home\s*\{[^}]*--home-accent:\s*color-mix\(in srgb, var\(--primary\) 70%, var\(--bg-color\)\);/);
});

test('landing sections use a bento feature grid, indexed social cards and a calm showcase band', () => {
  for (const lang of ['vi', 'en']) {
    const pane = homePane(lang);
    assert.equal((pane.match(/<li class="feature-card">/g) || []).length, 6, `${lang} feature cards`);
    assert.equal((pane.match(/class="feature-card__icon"/g) || []).length, 6, `${lang} feature icons`);
    for (const index of ['01', '02', '03', '04', '05', '06']) {
      assert.ok(pane.includes(`<span class="feature-card__index" aria-hidden="true">${index}</span>`), `${lang} index ${index}`);
    }
    assert.match(pane, /<dl class="social-overview__features">\s*(?:<div><dt>[^<]+<\/dt><dd>[^<]+<\/dd><\/div>\s*){4}<\/dl>/);
    assert.match(pane, /<section class="section section--tint" aria-labelledby="shots-title-(?:vi|en)">\s*<div class="section__head">\s*<p class="eyebrow">[^<]+<\/p>/);
    assert.equal((pane.match(/<div class="phone phone--sm">/g) || []).length, 3, `${lang} showcase phones`);
    // Showcase images stay CLS-safe with explicit dimensions.
    for (const match of pane.matchAll(/<div class="phone phone--sm"><img [^>]*>/g)) {
      assert.match(match[0], /width="540" height="1200"/);
    }
  }
  assert.match(CSS, /@media \(min-width: 56rem\)\s*\{[\s\S]*?\.feature-grid\s*\{[^}]*grid-template-columns:\s*repeat\(12, minmax\(0, 1fr\)\);/);
  assert.match(CSS, /\.feature-card:nth-child\(1\) \{ grid-column: span 7; \}/);
  assert.match(CSS, /\.feature-card:last-child \{ grid-column: span 12; \}/);
  assert.match(CSS, /\.social-overview__features\s*\{[^}]*counter-reset:\s*social-feature;/);
  assert.match(CSS, /\.social-overview__features div::before\s*\{[^}]*content:\s*"0" counter\(social-feature\);/);
  assert.match(CSS, /\.section--tint\s*\{[^}]*background-color:\s*var\(--home-surface-2\);[^}]*border-block:\s*1px solid var\(--border-color\);/);
  // Neutral phone frame: no plum-tinted blob shadow behind the captures.
  assert.match(CSS, /\.phone\s*\{[^}]*background-color:\s*#101115;/);
  assert.doesNotMatch(CSS, /rgba\(115, 63, 104, 0\.45\)/);
  // Footer offers a brand row plus the locale-aware legal navigation.
  assert.match(INDEX, /<footer class="site-footer site-footer--wide">\s*<div class="site-footer__inner">\s*<div class="site-footer__brand">\s*<a class="home-brand" href="\/" aria-label="NexaChat">[\s\S]*?<p class="site-footer__note">Android · Web · Desktop<\/p>\s*<\/div>\s*<nav aria-label="Điều hướng pháp lý \/ Legal navigation">/);
});

test('download page keeps every data hook while centring its header and grouping the guides', () => {
  assert.match(CSS, /\.download-page\s*\{[^}]*background:\s*transparent;[^}]*border:\s*0;[^}]*box-shadow:\s*none;/);
  assert.match(CSS, /\.page-head\s*\{[^}]*text-align:\s*center;/);
  assert.match(CSS, /\.guide-block\s*\{[^}]*border-top:\s*1px solid var\(--border-color\);/);
  for (const [lang, eyebrow] of [['vi', 'Tải xuống'], ['en', 'Downloads']]) {
    const section = downloadSection(lang);
    assert.ok(section.includes(`<p class="eyebrow">${eyebrow}</p>`), `${lang} eyebrow`);
    assert.ok(section.includes(`<h1 id="download-title-${lang}" class="brand brand-lockup">`), `${lang} title inside page head`);
    assert.match(section, new RegExp(`<section id="lang-${lang}"[^>]*>\\s*<header class="page-head">`), `${lang} starts with the centred header`);
    // Guide groups are divs, never nested sections: section-landmark regexes rely on one </section>.
    assert.equal((section.match(/<section\b/g) || []).length, 1, `${lang} has exactly one section element`);
    assert.equal((section.match(/<div class="guide-block">/g) || []).length, 4, `${lang} guide blocks`);
    assert.equal((section.match(/<article class="platform-card" data-platform-card="/g) || []).length, 3, `${lang} platform cards`);
    for (const platform of ['android', 'desktop', 'ios']) {
      assert.match(section, new RegExp(`<article[^>]*data-platform-card="${platform}"[^>]*>\\s*<div class="platform-card__head">\\s*<span class="platform-card__icon" aria-hidden="true"><svg `), `${lang} ${platform} icon`);
    }
    assert.equal((section.match(/<div class="desktop-links">/g) || []).length, 1);
  }
  // Recommended state, badges and quiet secondary surfaces remain token-driven.
  assert.match(CSS, /\.platform-card\.is-recommended\s*\{[^}]*border-color:\s*var\(--primary\);/);
  assert.match(CSS, /\.platform-badge\s*\{[^}]*border-radius:\s*6px;[^}]*background:\s*color-mix\(in srgb, var\(--primary\) 12%, var\(--card-bg\)\);/);
  assert.match(CSS, /\.desktop-links \.btn\s*\{[^}]*background-color:\s*var\(--surface-2\);[^}]*color:\s*var\(--text-main\);/);
  // The detected platform's installer is the only solid button among desktop variants.
  assert.match(CSS, /\.desktop-links \.btn\.is-preferred\s*\{[^}]*background-color:\s*var\(--btn-bg\);[^}]*color:\s*var\(--logo-on-brand\);/);
  assert.match(read('download.js'), /classList\?\.toggle\?\.\('is-preferred', Boolean\(preferred\)\)/);
});

test('legal, account, invite and 404 pages share refined sheets, segmented language control and form rhythm', () => {
  assert.match(CSS, /\.card\s*\{[^}]*border-radius:\s*20px;[^}]*box-shadow:\s*var\(--shadow-card\);/);
  assert.match(CSS, /\.language-switch\s*\{[^}]*width:\s*fit-content;[^}]*border-radius:\s*10px;[^}]*background-color:\s*var\(--surface-2\);/);
  assert.match(CSS, /\.prose \.toc\s*\{[^}]*border-radius:\s*14px;[^}]*background-color:\s*var\(--surface-2\);/);
  assert.match(CSS, /\.prose \.toc a:not\(\.btn\)\s*\{[^}]*min-height:\s*2\.75rem;[^}]*border-radius:\s*8px;/);
  assert.match(CSS, /\.prose \.toc__title\s*\{[^}]*letter-spacing:\s*0\.08em;[^}]*text-transform:\s*uppercase;/);
  assert.match(CSS, /\.deletion-web\s*\{[^}]*border:\s*1px solid var\(--border-color\);[^}]*border-radius:\s*14px;[^}]*background-color:\s*var\(--surface-2\);/);
  assert.match(CSS, /\.error-code\s*\{[^}]*font-variant-numeric:\s*tabular-nums;/);
  assert.match(CSS, /\.form-input\s*\{[^}]*min-height:\s*2\.875rem;/);
  // Sub-pages still inherit the same neutral surfaces as the landing page.
  assert.match(CSS, /body:not\(\.home\)\s*\{[^}]*background-image:\s*radial-gradient\(/);
  for (const path of ['privacy.html', 'terms.html', 'delete-account.html', '404.html', 'join/index.html']) {
    const html = read(path);
    assert.ok(html.includes('href="/style.css"'), `${path} uses the shared stylesheet`);
    assert.doesNotMatch(html, /\sstyle=|\son[a-z]+=/i, `${path} stays inline-style/handler free`);
  }
});

test('desktop offline shell adopts the same graphite and porcelain surfaces with 44px controls', () => {
  assert.match(OFFLINE_CSS, /:root\s*\{[^}]*--bg:\s*#0e0f12;[^}]*--surface:\s*#16171b;/);
  assert.match(OFFLINE_CSS, /:root\[data-theme="light"\]\s*\{[^}]*--bg:\s*#f6f6f7;[^}]*--surface:\s*#ffffff;/);
  assert.match(OFFLINE_CSS, /\.card\s*\{[^}]*border-radius:\s*20px;[^}]*background:\s*#16171b;/);
  assert.match(OFFLINE_CSS, /\.card::before\s*\{[^}]*linear-gradient\(90deg, transparent, rgb\(244 178 226 \/ 0\.5\), transparent\);/);
  assert.match(OFFLINE_CSS, /\.tools \.theme-toggle\s*\{[^}]*border-radius:\s*10px;/);
  assert.match(OFFLINE_CSS, /\.alternatives\s*\{[^}]*border-top:\s*1px solid var\(--divider\);/);
  assert.doesNotMatch(OFFLINE_CSS, /\sstyle=|on[a-z]+=/i);
});

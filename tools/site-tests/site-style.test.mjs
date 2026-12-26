import { socialStyles } from './social-styles.mjs';
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const SOCIAL_CSS = socialStyles();
const SITE_CSS = readFileSync(new URL('../../site/style.css', import.meta.url), 'utf8');

test('Social keeps the logo at the viewport edge when feed and chat swap content widths', () => {
  const header = SOCIAL_CSS.match(/\.header-inner\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(header, /width:\s*100%;/);
  assert.doesNotMatch(header, /--site-width/);
  // UI-12: signed-in phones keep the brand wordmark visible and drop the
  // one-tap header sign-out control; sign-out lives in the Account dialog.
  assert.doesNotMatch(
    SOCIAL_CSS,
    /\.header-inner:has\(\.header-session:not\(\[hidden\]\)\) \.brand__name\s*\{[^}]*clip-path:\s*inset\(50%\);/,
  );
  assert.match(SOCIAL_CSS, /@media \(max-width:\s*860px\)\s*\{[\s\S]*?\.header-signout\s*\{\s*display:\s*none;\s*\}/);
  assert.match(SOCIAL_CSS, /@media \(max-width:\s*860px\)\s*\{[\s\S]*?\.brand__name\s*\{[^}]*text-overflow:\s*ellipsis;[^}]*white-space:\s*nowrap;/);
  const socialHtml = readFileSync(new URL('../../site/social/index.html', import.meta.url), 'utf8');
  const accountStart = socialHtml.indexOf('<dialog class="report-dialog account-dialog" id="account-dialog"');
  const accountHtml = socialHtml.slice(accountStart, socialHtml.indexOf('</dialog>', accountStart));
  assert.match(accountHtml, /<section class="account-signout" aria-labelledby="account-signout-title">/);
  assert.match(accountHtml, /id="account-logout-button"[^>]*>[\s\S]*?<span data-i18n="signout">Đăng xuất<\/span>/);
});

test('auth hero keeps one accessible heading and a crisp framed preview instead of the stale mockup', () => {
  assert.doesNotMatch(SOCIAL_CSS, /\.hero-copy\s+h1\s*\{/);
  assert.doesNotMatch(SOCIAL_CSS, /\.welcome-preview-frame::after\s*\{/);
  assert.match(SOCIAL_CSS, /\.welcome-preview-frame\s*\{[^}]*overflow:\s*hidden;[^}]*border-radius:\s*var\(--card-radius\);/);
  assert.match(SOCIAL_CSS, /\.welcome-preview-chrome\s*\{/);
  assert.match(SOCIAL_CSS, /\.welcome-preview-web\s*\{[^}]*aspect-ratio:\s*40\s*\/\s*27;[^}]*object-fit:\s*cover;/);
  assert.match(SOCIAL_CSS, /@media \(min-width:\s*56rem\)\s*\{[\s\S]*?\.welcome\s*\{[^}]*grid-template-columns:\s*minmax\(0,\s*1fr\)\s*minmax\(20rem,\s*25rem\);/);
  const social = readFileSync(new URL('../../site/social/index.html', import.meta.url), 'utf8');
  assert.match(social, /<h1 class="sr-only" id="social-title" data-i18n="title">NexaChat Social<\/h1>/);
  assert.doesNotMatch(social, /class="hero-copy"/);
  assert.match(
    social,
    /<img class="welcome-preview-web" id="welcome-social-preview" src="(?:\/social\/v\/[0-9a-f]+)?\/assets\/social-preview-vi-light\.webp" srcset="(?:\/social\/v\/[0-9a-f]+)?\/assets\/social-preview-vi-light-640\.webp 640w, (?:\/social\/v\/[0-9a-f]+)?\/assets\/social-preview-vi-light-960\.webp 960w, (?:\/social\/v\/[0-9a-f]+)?\/assets\/social-preview-vi-light\.webp 1600w" sizes="\(max-width: 720px\) 90vw, \(max-width: 1080px\) 55vw, 768px" width="1600" height="1080" fetchpriority="high" decoding="async" alt="Bảng tin NexaChat Social/,
  );
  const frame = social.slice(social.indexOf('<div class="welcome-preview-frame">'), social.indexOf('</section>', social.indexOf('<div class="welcome-preview-frame">')));
  assert.ok(!/class="welcome-preview-frame"[^>]*aria-hidden/.test(frame), 'the preview frame must expose its localized image alt');
  assert.ok(frame.includes('class="welcome-preview-chrome" aria-hidden="true"'));
  const home = readFileSync(new URL('../../site/index.html', import.meta.url), 'utf8');
  assert.equal((home.match(/width="1600" height="1080"/g) || []).length, 2);
});

test('social.css enforces responsive modal/filter wrapping, search cancel suppression, and outline input border', () => {
  assert.match(SOCIAL_CSS, /\.dialog-actions\s*\{[^}]*flex-wrap:\s*wrap;/);
  assert.match(SOCIAL_CSS, /\.header-session\s*\{[^}]*flex-wrap:\s*wrap;/);
  assert.match(SOCIAL_CSS, /\.active-filter-chip\s*\{[^}]*max-width:\s*100%;/);
  assert.match(SOCIAL_CSS, /\.active-filter-label\s*\{[^}]*text-overflow:\s*ellipsis;/);
  assert.match(SOCIAL_CSS, /\.search-input::-webkit-search-cancel-button\s*\{/);
  assert.match(SOCIAL_CSS, /\.text-input\s*\{[^}]*border:\s*1\.5px solid var\(--outline\);/);
  assert.doesNotMatch(SOCIAL_CSS, /\.text-input\s*\{[^}]*border:\s*2px solid transparent;/);
  assert.match(SOCIAL_CSS, /\.feed-list\s*\{[^}]*grid-template-columns:\s*minmax\(0,\s*1fr\);/);
  assert.match(SOCIAL_CSS, /\.comment-list\s*\{[^}]*grid-template-columns:\s*minmax\(0,\s*1fr\);/);
  assert.match(SOCIAL_CSS, /\.context-panel\s*\{[^}]*(?=[^}]*grid-template-columns:\s*minmax\(0,\s*1fr\);)(?=[^}]*min-width:\s*0;)[^}]*\}/);
  assert.doesNotMatch(SOCIAL_CSS, /\.context-panel\s*\{[^}]*grid-template-columns:\s*1fr;/);
  assert.match(SOCIAL_CSS, /\.post-card\s*\{[^}]*min-width:\s*0;/);
  assert.match(SOCIAL_CSS, /\.post-header\s*\{[^}]*min-width:\s*0;/);
  assert.match(SOCIAL_CSS, /\.comment-card\s*\{[^}]*min-width:\s*0;/);
  assert.match(SOCIAL_CSS, /\.author-trigger\s*\{[^}]*max-width:\s*100%;/);
  assert.match(SOCIAL_CSS, /\.author-name\s*\{[^}]*overflow-wrap:\s*anywhere;/);
  assert.match(SOCIAL_CSS, /\.composer-head\s*\{[^}]*flex-wrap:\s*wrap;/);
  assert.match(SOCIAL_CSS, /\.workspace-stream\s*\{[^}]*min-width:\s*0;/);
  assert.match(SOCIAL_CSS, /\.reaction-pills-group\s*\{[^}]*(?=[^}]*flex-wrap:\s*wrap;)(?=[^}]*max-width:\s*100%;)[^}]*\}/);
  assert.match(SOCIAL_CSS, /\.comments-error-text\s*\{[^}]*(?=[^}]*min-width:\s*0;)(?=[^}]*overflow-wrap:\s*anywhere;)[^}]*\}/);
  assert.match(SOCIAL_CSS, /\.author-profile-head\s*\{[^}]*min-width:\s*0;/);
});

test('home highlights both products in each language and Social applies small control corners', () => {
  const home = readFileSync(new URL('../../site/index.html', import.meta.url), 'utf8');
  for (const locale of ['vi', 'en']) {
    const [, actions] = home.match(new RegExp(`id="lang-${locale}"[\\s\\S]*?<div class="hero__actions">([\\s\\S]*?)</div>`));
    assert.equal((actions.match(/class="product-route"/g) || []).length, 2);
    assert.ok(actions.includes(`href="/download.html#lang-${locale}"`));
    assert.ok(actions.includes(`href="/social/#lang-${locale}"`));
  }
  assert.match(SOCIAL_CSS, /--control-radius:\s*8px;/);
  assert.match(SOCIAL_CSS, /--card-radius:\s*18px;/);
  assert.match(SOCIAL_CSS, /\.button\s*\{[^}]*border-radius:\s*var\(--control-radius\);/);
  assert.match(SOCIAL_CSS, /\.search-input\s*\{[^}]*border-radius:\s*var\(--control-radius\);/);
});

test('Social keeps the shared self-hosted families on the welcome screen and when signed in', () => {
  const social = readFileSync(new URL('../../site/social/index.html', import.meta.url), 'utf8');
  assert.match(social, /href="(?:\/social\/v\/[0-9a-f]+)?\/assets\/fonts\/nexa-fonts\.css"/);
  assert.match(SOCIAL_CSS, /--social-welcome-font:\s*var\(--nexa-font-text\);/);
  assert.match(SOCIAL_CSS, /body\s*\{[^}]*font-family:\s*var\(--nexa-font-text\);/);
  assert.match(SOCIAL_CSS, /h1, h2, h3\s*\{[^}]*font-family:\s*var\(--nexa-font-heading\);/);
  assert.match(SOCIAL_CSS, /body:has\(\.welcome:not\(\[hidden\]\)\)\s*\{[^}]*font-family:\s*var\(--social-welcome-font\);/);
  assert.match(SOCIAL_CSS, /body:has\(\.welcome:not\(\[hidden\]\)\) :is\(\.brand, h1, h2, h3\)\s*\{[^}]*font-family:\s*var\(--social-welcome-font\);/);
});

test('Shorts keep the split viewer out of compact landscape and let long captions scroll', () => {
  assert.match(SOCIAL_CSS, /@media \(min-width: 48rem\) and \(min-height: 30rem\) and \(orientation: landscape\)\s*\{[^@]*grid-template-areas:\s*"toolbar toolbar toolbar"\s*"stage nav side";/);
  assert.match(SOCIAL_CSS, /\.shorts-dialog\[data-comments-open="true"\] \.shorts-viewer\s*\{[^}]*grid-template-areas:\s*"toolbar toolbar toolbar"\s*"stage nav side";[^}]*grid-template-columns:\s*minmax\(0,\s*1\.05fr\)\s*2\.75rem\s*minmax\(20rem,\s*1fr\);/);
  assert.match(SOCIAL_CSS, /\.shorts-details\s*\{[^}]*overflow:\s*auto;/);
});

test('Shorts overlay the portrait toolbar only when there is room at the current text size', () => {
  const viewport = SOCIAL_CSS.indexOf('@container shorts-viewport (min-width: 22rem) and (min-height: 42rem)');
  assert.ok(viewport >= 0, 'the overlay must use a container query with text-relative limits');
  const nextSheet = SOCIAL_CSS.indexOf('/* ---------- Feed Cards & Posts ---------- */', viewport);
  const portrait = nextSheet >= 0 ? SOCIAL_CSS.slice(viewport, nextSheet) : SOCIAL_CSS.slice(viewport);
  assert.match(portrait, /grid-template-areas:\s*"stage" "meta" "actions";/);
  assert.match(portrait, /\.shorts-toolbar\s*\{[^}]*grid-area:\s*stage;/);
  assert.match(SOCIAL_CSS, /--viewer-safe-bottom:\s*env\(safe-area-inset-bottom, 0px\)/);
  assert.match(portrait, /\.shorts-actions\s*\{[^}]*var\(--viewer-safe-bottom\)/);
  assert.doesNotMatch(portrait, /\.shorts-navigation\s*\{[^}]*position:\s*absolute;/);
  assert.match(SOCIAL_CSS, /\.shorts-dialog\[data-comments-open="true"\]\s+\.shorts-meta\s*\{[^}]*background:\s*none;/);
  const socialHtml = readFileSync(new URL('../../site/social/index.html', import.meta.url), 'utf8');
  assert.doesNotMatch(socialHtml, /<video[^>]*\bid="shorts-player"[^>]*\bcontrols\b/);
  assert.match(socialHtml, /id="shorts-mute"/);
  assert.match(socialHtml, /id="shorts-progress-bar"/);
});

test('Vietnamese font faces take precedence over overlapping Latin Extended ranges', () => {
  const fonts = readFileSync(new URL('../../site/assets/fonts/nexa-fonts.css', import.meta.url), 'utf8');
  for (const family of ['manrope', 'source-sans-3']) {
    const subsetUrls = new RegExp(`${family}-(latin-ext|vietnamese|latin)\\.woff2`, 'g');
    const orderedSubsets = Array.from(fonts.matchAll(subsetUrls), ([, subset]) => subset);
    assert.deepEqual(orderedSubsets, ['latin-ext', 'vietnamese', 'latin']);
  }
});

test('public fonts use fallback display, metric-adjusted fallbacks, and landing preloads', () => {
  const fonts = readFileSync(new URL('../../site/assets/fonts/nexa-fonts.css', import.meta.url), 'utf8');
  assert.doesNotMatch(fonts, /font-display:\s*swap;/);
  assert.equal((fonts.match(/font-display:\s*fallback;/g) || []).length, 6);
  for (const family of ['Manrope Fallback', 'Source Sans 3 Fallback']) {
    const block = fonts.match(new RegExp(`font-family:\\s*'${family}';([\\s\\S]*?)\\}`))?.[1] ?? '';
    assert.ok(block, `missing @font-face for ${family}`);
    for (const prop of ['size-adjust:', 'ascent-override:', 'descent-override:', 'line-gap-override:']) {
      assert.ok(block.includes(prop), `${family} must declare ${prop}`);
    }
  }
  assert.match(fonts, /--nexa-font-heading:\s*Manrope,\s*"Manrope Fallback"/);
  assert.match(fonts, /--nexa-font-text:\s*"Source Sans 3",\s*"Source Sans 3 Fallback"/);

  const home = readFileSync(new URL('../../site/index.html', import.meta.url), 'utf8');
  const cssIndex = home.indexOf('<link rel="stylesheet" href="/assets/fonts/nexa-fonts.css">');
  assert.ok(cssIndex > 0);
  for (const file of [
    'manrope-latin.woff2',
    'manrope-vietnamese.woff2',
    'source-sans-3-latin.woff2',
    'source-sans-3-vietnamese.woff2',
  ]) {
    const tag = `<link rel="preload" as="font" type="font/woff2" href="/assets/fonts/${file}" crossorigin>`;
    const idx = home.indexOf(tag);
    assert.ok(idx > 0 && idx < cssIndex, `index.html must preload ${file} before nexa-fonts.css`);
  }
});

test('public pages use Quiet Confidence neutral tokens with plum accent, restrained corners, shared typography, and accessible links', () => {
  // Dark tokens: graphite canvas (no plum/brown wash) with the plum accent kept for links.
  assert.match(SITE_CSS, /--bg-color:\s*#0e0f12;/);
  assert.match(SITE_CSS, /--card-bg:\s*#16171b;/);
  assert.match(SITE_CSS, /--text-main:\s*#f1f2f4;/);
  assert.match(SITE_CSS, /--text-muted:\s*#a9adb7;/);
  assert.match(SITE_CSS, /--primary:\s*#f4b2e2;/);
  assert.match(SITE_CSS, /--btn-bg:\s*#733f68;/);
  assert.match(SITE_CSS, /--input-border:\s*#8b8e99;/);
  assert.match(SITE_CSS, /--error:\s*#ffb4ab;/);
  assert.match(SITE_CSS, /--radius:\s*12px;/);
  assert.match(SITE_CSS, /--control-radius:\s*8px;/);

  // Light tokens: porcelain canvas and white sheets with neutral hairlines.
  assert.match(SITE_CSS, /--bg-color:\s*#f6f6f7;/);
  assert.match(SITE_CSS, /--card-bg:\s*#ffffff;/);
  assert.match(SITE_CSS, /--text-main:\s*#141317;/);
  assert.match(SITE_CSS, /--text-muted:\s*#55555e;/);
  assert.match(SITE_CSS, /--primary:\s*#733f68;/);
  assert.match(SITE_CSS, /--input-border:\s*#77777f;/);
  assert.match(SITE_CSS, /--error:\s*#ba1a1a;/);

  // Shapes, typography, and zero-specificity link baseline rules
  assert.match(SITE_CSS, /body\s*\{[^}]*font-family:\s*var\(--nexa-font-text,/);
  for (const selector of ['btn', 'skip-link', 'form-input']) {
    assert.match(SITE_CSS, new RegExp(`\\.${selector}\\s*\\{[^}]*border-radius:\\s*var\\(--control-radius\\);`));
  }
  assert.doesNotMatch(SITE_CSS, /^a(?::hover|:focus-visible)?\s*\{/m);
  assert.match(SITE_CSS, /^:where\(a\)\s*\{[^}]*color:\s*var\(--primary\);/m);
  assert.match(SITE_CSS, /^:where\(a:hover\)\s*\{[^}]*color:\s*var\(--primary-hover\);/m);
  assert.match(SITE_CSS, /^:where\(a:focus-visible\)\s*\{[^}]*border-radius:\s*4px;/m);
  assert.match(SITE_CSS, /\.install-hint a\s*\{[^}]*color:\s*var\(--primary\);/);

  // Explicit hover/base colors on anchor-bearing controls (prevent link hover/focus bleed)
  assert.match(SITE_CSS, /^\.btn:hover\s*\{(?=[^}]*background-color:\s*var\(--btn-bg-hover\);)(?=[^}]*color:\s*var\(--logo-on-brand\);)[^}]*\}/m);
  assert.match(SITE_CSS, /^\.btn-secondary:hover\s*\{(?=[^}]*background-color:\s*var\(--secondary-hover\);)(?=[^}]*color:\s*var\(--text-main\);)[^}]*\}/m);
  assert.match(SITE_CSS, /^\.btn-light:hover\s*\{(?=[^}]*background-color:\s*#eedbea;)(?=[^}]*color:\s*var\(--btn-bg\);)[^}]*\}/m);
  assert.match(SITE_CSS, /^\.btn-danger\s*\{[^}]*color:\s*var\(--logo-on-brand\);/m);
  assert.match(SITE_CSS, /^\.btn-danger:hover\s*\{[^}]*color:\s*var\(--logo-on-brand\);/m);
  assert.match(SITE_CSS, /^\.skip-link:hover\s*\{[^}]*color:\s*var\(--text-main\);/m);
  assert.match(SITE_CSS, /^\.home-brand:hover\s*\{[^}]*color:\s*var\(--logo-ink\);/m);

  // .prose link rules must exclude .btn so <a class="btn"> in download.html keeps button styling
  assert.doesNotMatch(SITE_CSS, /^\.prose a(?::hover|:focus-visible)?\s*\{/m);
  assert.match(SITE_CSS, /^\.prose a:not\(\.btn\)\s*\{[^}]*color:\s*var\(--primary\);/m);
  assert.match(SITE_CSS, /^\.prose a:not\(\.btn\):hover\s*\{[^}]*color:\s*var\(--primary-hover\);/m);
  assert.match(SITE_CSS, /^\.prose a:not\(\.btn\):focus-visible\s*\{/m);
});

test('Social header nav stays single-line, isolates blur, and docks bottom bar on mobile', () => {
  assert.match(SOCIAL_CSS, /\.header-nav-tab\s*\{[^}]*white-space:\s*nowrap;/);
  assert.match(SOCIAL_CSS, /\.brand__name\s*\{[^}]*white-space:\s*nowrap;/);
  assert.doesNotMatch(SOCIAL_CSS, /\.social-header\s*\{[^}]*backdrop-filter:/);
  assert.match(SOCIAL_CSS, /\.social-header::before\s*\{[^}]*backdrop-filter:/);
  assert.match(SOCIAL_CSS, /@media \(max-width:\s*860px\)[\s\S]*\.header-nav-tabs\s*\{[^}]*position:\s*fixed;[^}]*inset-block-end:\s*0;/);
  assert.match(SOCIAL_CSS, /\.shorts-dialog\[data-comments-open="true"\]/);
  assert.match(SOCIAL_CSS, /\.shorts-comments-drawer\[hidden\]\s*\{[^}]*display:\s*none\s*!important;/);
});

test('settings and activity panels stay on-screen below 42rem (header popover overflow regression)', () => {
  // Split the stylesheet into @media blocks so assertions can target the
  // rules that apply at each breakpoint without leaking across blocks.
  const mediaBlocks = [];
  const mediaRe = /@media\s+([^\{]+)\{/g;
  let match;
  while ((match = mediaRe.exec(SOCIAL_CSS)) !== null) {
    let depth = 1;
    let i = mediaRe.lastIndex;
    while (i < SOCIAL_CSS.length && depth > 0) {
      if (SOCIAL_CSS[i] === '{') depth += 1;
      else if (SOCIAL_CSS[i] === '}') depth -= 1;
      i += 1;
    }
    mediaBlocks.push({ query: match[1].trim(), body: SOCIAL_CSS.slice(mediaRe.lastIndex, i - 1) });
    mediaRe.lastIndex = i;
  }

  const narrow = mediaBlocks.filter((b) => /max-width:\s*42rem/.test(b.query));
  assert.ok(narrow.length >= 1, 'expected a @media (max-width: 42rem) block');
  const narrowBody = narrow.map((b) => b.body).join('\n');

  // At <=42rem the disclosures stop establishing a positioning context so the
  // panels anchor to the sticky .social-header and stay inside the viewport.
  assert.match(
    narrowBody,
    /\.settings-disclosure\s*,\s*\.activity-disclosure\s*\{\s*position:\s*static;/,
  );
  assert.match(
    narrowBody,
    /\.settings-panel\s*,\s*\.activity-panel\s*\{\s*inset-inline-end:\s*var\(--gutter\);/,
  );

  // No breakpoint may re-anchor the disclosures to their trigger (the overflow
  // regression: panels rendered at negative left offsets on narrow screens).
  for (const block of mediaBlocks) {
    assert.doesNotMatch(
      block.body,
      /\.(settings|activity)-disclosure[^}]*\{[^}]*position:\s*relative;/,
      `@media ${block.query} re-anchors header popover to its trigger`,
    );
  }
});

test('custom rounded scrollbars apply globally, Shorts nav lives on right side, and reaction pills keep active tones', () => {
  for (const css of [SOCIAL_CSS, SITE_CSS]) {
    assert.match(css, /@supports selector\(::-webkit-scrollbar\)/);
    assert.match(css, /\*::-webkit-scrollbar-thumb\s*\{[^}]*border-radius:\s*999px;/);
    assert.match(css, /\*::-webkit-scrollbar-button\s*\{[^}]*display:\s*none;/);
    assert.match(css, /@supports not selector\(::-webkit-scrollbar\)/);
  }
  const socialHtml = readFileSync(new URL('../../site/social/index.html', import.meta.url), 'utf8');
  const navIndex = socialHtml.indexOf('class="shorts-navigation"');
  const toolbarEnd = socialHtml.indexOf('</header>', socialHtml.indexOf('class="shorts-toolbar"'));
  assert.ok(navIndex > toolbarEnd, 'Shorts previous/next navigation must live in the right-side actions container outside top toolbar');
  assert.doesNotMatch(SOCIAL_CSS, /#shorts-heart/);
  assert.match(SOCIAL_CSS, /\.shorts-reactions\s*\{/);
  assert.match(SOCIAL_CSS, /\.reaction-pill\.active\[data-reaction-tone="love"\]\s*\{/);
});

test('Stitch UI/UX polish invariants: closed disclosure hiding, desktop shorts share circle, framed single image, calm sync pill, Group Info hairlines', () => {
  assert.match(SOCIAL_CSS, /\.activity-disclosure:not\(\[open\]\)\s*>\s*\.activity-panel\s*,\s*\.settings-disclosure:not\(\[open\]\)\s*>\s*\.settings-panel\s*\{\s*display:\s*none;\s*\}/);
  assert.match(SOCIAL_CSS, /\.settings-panel\s*\{[^}]*max-block-size:\s*min\(46rem,\s*calc\(100dvh - 5\.5rem\)\);/);
  assert.match(SOCIAL_CSS, /\.post-image-wrap:not\(\.post-image-set\)\s*\{[^}]*aspect-ratio:\s*4\s*\/\s*3;/);
  assert.match(SOCIAL_CSS, /\.post-audience:not\(\[hidden\]\)\s*\{[^}]*display:\s*flex;/);
  assert.match(SOCIAL_CSS, /\.post-image-trigger\s*\{[^}]*display:\s*flex;[^}]*justify-content:\s*center;/);
  assert.match(SOCIAL_CSS, /\.post-image\s*\{[^}]*max-height:\s*clamp\(240px,\s*48dvh,\s*440px\);/);
  assert.match(SOCIAL_CSS, /\.shorts-actions #shorts-share:not\(:disabled\)\s*\{\s*background:\s*transparent;/);
  assert.match(SOCIAL_CSS, /\.shorts-actions #shorts-share:not\(:disabled\)\s+\.shorts-rail-circle\s*\{/);
  assert.match(SOCIAL_CSS, /\.chat-sync-pill\[data-sync-state="fallback"\]\s*\{[^}]*background:\s*var\(--surface-container\);[^}]*color:\s*var\(--muted\);/);
  assert.match(SOCIAL_CSS, /\.gi-block\s*,\s*\.group-info\s*:is\(\.gi-round,\s*\.gi-tile,\s*\.gi-desc,\s*\.gi-btn,\s*button\.gi-person\)\s*\{[^}]*border:\s*1px solid color-mix/);
});

test('Shorts caption collapses to 2 lines universally without text selection, and TikTok controls exist in HTML', () => {
  assert.match(SOCIAL_CSS, /\.shorts-caption\s*\{[^}]*user-select:\s*none;/);
  assert.match(SOCIAL_CSS, /\.shorts-details\[data-expanded="false"\]\s+\.shorts-caption\s*\{[^}]*-webkit-line-clamp:\s*2;/);
  assert.match(SOCIAL_CSS, /\.shorts-burst\s*\{/);
  assert.match(SOCIAL_CSS, /\.shorts-feed-tabs\s+\.shorts-feed-tab\s*\{[^}]*min-height:\s*32px;/);
  assert.match(SOCIAL_CSS, /\.shorts-author-row\s+\.shorts-follow-btn\s*\{[^}]*min-width:\s*44px;[^}]*min-height:\s*44px;[^}]*min-block-size:\s*44px;/);
  assert.match(SOCIAL_CSS, /@container shorts-viewport[\s\S]*\.shorts-toolbar\s*\{[^}]*align-self:\s*start;/);
  const socialHtml = readFileSync(new URL('../../site/social/index.html', import.meta.url), 'utf8');
  for (const id of [
    'shorts-feed-tabs',
    'shorts-tab-foryou',
    'shorts-tab-following',
    'shorts-author-button',
    'shorts-follow',
    'shorts-caption-toggle',
    'shorts-like',
    'shorts-burst',
  ]) {
    assert.ok(socialHtml.includes(`id="${id}"`), `Expected #${id} in social/index.html`);
  }
});

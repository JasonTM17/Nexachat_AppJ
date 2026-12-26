import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import test from 'node:test';

const read = (path) => readFileSync(new URL('../../' + path, import.meta.url), 'utf8');

const FEED_CSS = read('site/social/styles/feed.css');
const GROUPS_CSS = read('site/social/styles/groups.css');
const NAV_CSS = read('site/social/styles/navigation.css');
const THREAD_CSS = read('site/social/styles/thread.css');
const SITE_CSS = read('site/style.css');

const stripComments = (css) => css.replace(/\/\*[\s\S]*?\*\//g, '');

function ruleBody(css, selector) {
  const start = css.indexOf(`${selector} {`);
  assert.ok(start !== -1, `missing rule ${selector}`);
  const end = css.indexOf('}', start);
  return css.slice(start + selector.length + 2, end);
}

function rules(css) {
  const cleaned = stripComments(css);
  return [...cleaned.matchAll(/([^{}]+)\{([^{}]*)\}/g)].map((match) => ({
    selector: match[1].replace(/\s+/g, ' ').trim(),
    body: match[2].trim(),
    index: match.index,
  }));
}

function mediaBlock(css, query, mustContain) {
  const marker = `@media ${query} {`;
  let from = 0;
  for (;;) {
    const start = css.indexOf(marker, from);
    assert.notEqual(start, -1, `missing @media ${query}${mustContain ? ` containing ${mustContain}` : ''}`);
    let depth = 0;
    for (let i = css.indexOf('{', start); i < css.length; i += 1) {
      if (css[i] === '{') depth += 1;
      else if (css[i] === '}') {
        depth -= 1;
        if (depth === 0) {
          const block = css.slice(start, i + 1);
          if (!mustContain || block.includes(mustContain)) return block;
          from = i + 1;
          break;
        }
      }
    }
    if (from === 0) throw new Error(`unterminated @media ${query}`);
  }
}

test('P2-1: active Like is a rose icon + label with no persistent background slab in either theme', () => {
  // Base pressed rule must stay transparent; only icon/label/tint change.
  const activeLike = ruleBody(FEED_CSS, '.post-actions-row [data-action="like"][aria-pressed="true"]');
  assert.match(activeLike, /background:\s*transparent;/);
  assert.doesNotMatch(activeLike, /--primary-tonal|color-mix\(/);

  const lightLike = ruleBody(FEED_CSS, '.post-actions-row .post-like[aria-pressed="true"][data-emoji="❤️"]');
  assert.match(lightLike, /color:\s*#be163e;/);
  assert.doesNotMatch(lightLike, /background/);

  const darkLike = ruleBody(FEED_CSS, ':root[data-theme="dark"] .post-actions-row .post-like[aria-pressed="true"][data-emoji="❤️"]');
  assert.match(darkLike, /color:\s*#ff94a8;/);
  assert.doesNotMatch(darkLike, /background/, 'dark active Like must not paint a persistent slab');

  // Every .post-like / like-pressed rule in the Social stylesheets: no theme
  // (or base rule) may attach a non-transparent background to the resting
  // pressed state. Hover/active feedback may still tint on interaction.
  const styleDir = new URL('../../site/social/', import.meta.url);
  const cssFiles = [
    ['social.css', read('site/social/social.css')],
    ...readdirSync(new URL('styles/', styleDir))
      .filter((name) => name.endsWith('.css'))
      .map((name) => [`styles/${name}`, read(`site/social/styles/${name}`)]),
  ];
  for (const [name, css] of cssFiles) {
    for (const rule of rules(css)) {
      const targetsLike = /\.post-like\b/.test(rule.selector) && rule.selector.includes('aria-pressed="true"');
      const targetsLikeAction = /\[data-action="like"\]/.test(rule.selector) && rule.selector.includes('aria-pressed="true"');
      if (!targetsLike && !targetsLikeAction) continue;
      const interactive = /:(hover|active|focus-visible)\b/.test(rule.selector);
      const backgrounds = [...rule.body.matchAll(/background(?:-color)?\s*:\s*([^;]+);/g)].map((m) => m[1].trim());
      if (!interactive) {
        for (const value of backgrounds) {
          assert.match(value, /^(transparent|none)$/, `${name}: ${rule.selector} may not set a resting background (${value})`);
        }
      } else {
        for (const value of backgrounds) {
          assert.match(value, /transparent|currentColor/, `${name}: ${rule.selector} hover feedback must stay a light currentColor tint (${value})`);
        }
      }
    }
  }

  // Parity audit for reaction pills: active tint is a currentColor mix in both
  // themes (only the tone colour swaps in dark), and thread pills use tonal
  // tokens in both themes without a dark-only resting slab.
  const tonePill = ruleBody(FEED_CSS, '.reaction-pill.active[data-reaction-tone]');
  assert.match(tonePill, /background:\s*color-mix\(in srgb,\s*currentColor 8%,\s*var\(--surface\)\);/);
  for (const rule of rules(FEED_CSS)) {
    if (!rule.selector.includes(':root[data-theme="dark"]')) continue;
    if (!/\.reaction-pill\.active/.test(rule.selector)) continue;
    assert.doesNotMatch(rule.body, /background/, `dark active reaction tone ${rule.selector} must not override the shared background`);
  }
  assert.match(ruleBody(THREAD_CSS, '.chat-reaction-pill.is-mine > span'), /background:\s*var\(--primary-tonal\);/);
  assert.match(ruleBody(THREAD_CSS, ':root[data-theme="dark"] .chat-reaction-pill > span'), /background:\s*var\(--surface-container\);/);
});

test('P2-4: inbox controls use standard control radius, rectangular secondary actions and a neutral empty tile', () => {
  const peopleButtons = ruleBody(GROUPS_CSS, '.chat-people-actions .button');
  assert.match(peopleButtons, /border-radius:\s*var\(--control-radius\);/);
  assert.match(peopleButtons, /min-height:\s*44px;/);
  assert.match(peopleButtons, /background:\s*transparent;/);
  assert.doesNotMatch(peopleButtons, /999px/, 'inbox quick actions are rectangular controls, not pills');

  const search = ruleBody(NAV_CSS, '.chat-inbox-controls .chat-search-input,\n.chat-new-search-input');
  assert.match(search, /border-radius:\s*var\(--radius-md\);/);
  assert.match(search, /background:\s*var\(--surface-container\);/);
  assert.doesNotMatch(NAV_CSS, /\.chat-inbox-controls \.chat-search-input[\s\S]{0,200}border-radius:\s*24px;/, 'inbox search is not a 24px pill');

  const emptyIcon = ruleBody(NAV_CSS, '.chat-empty-icon');
  assert.match(emptyIcon, /background:\s*var\(--surface-container\);/);
  assert.match(emptyIcon, /color:\s*var\(--primary\);/);
  assert.match(emptyIcon, /box-shadow:\s*inset 0 0 0 1px var\(--hairline\);/);
  assert.doesNotMatch(emptyIcon, /--primary-tonal/, 'empty state medallion stays neutral instead of a pastel plum disc');
  assert.match(THREAD_CSS, /\.chat-thread-empty \.chat-empty-icon,\s*\.chat-empty-state \.chat-empty-icon\s*\{[^}]*width:\s*64px;[^}]*height:\s*64px;/);
});

test('P3-6: reaction chips reach a 44px touch target on narrow panes without bloating desktop', () => {
  // Desktop visuals stay compact.
  assert.match(ruleBody(FEED_CSS, '.reaction-pill'), /min-height:\s*32px;/);
  assert.match(ruleBody(THREAD_CSS, '.chat-reaction-pill'), /min-height:\s*36px;/);

  // Coarse pointers keep their original guarantee.
  const feedCoarse = mediaBlock(FEED_CSS, '(pointer: coarse)', '.reaction-pill { min-height: 44px; min-width: 44px; }');
  assert.match(feedCoarse, /\.reaction-pill \{ min-height: 44px; min-width: 44px; \}/);
  const threadCoarse = mediaBlock(THREAD_CSS, '(pointer: coarse)', '.chat-reaction-pill');
  assert.match(threadCoarse, /\.reaction-pill,\s*\.chat-reaction-pill,\s*\.chat-msg-action \{\s*min-height: 44px;\s*\}/);

  // Narrow/mobile panes (<=860px) meet 44x44 even when pointer media stays fine.
  assert.ok(mediaBlock(FEED_CSS, '(max-width: 860px)', '.reaction-pill'), 'feed narrow viewport chip rule missing');
  const feedChipRules = rules(mediaBlock(FEED_CSS, '(max-width: 860px)', '.reaction-pill'))
    .filter((rule) => rule.selector === '.reaction-pill');
  assert.ok(feedChipRules.some((rule) => /min-height:\s*44px;/.test(rule.body) && /min-width:\s*44px;/.test(rule.body)),
    '<=860px feed reaction pill must declare a 44x44 hit box');

  const threadMobile = mediaBlock(THREAD_CSS, '(max-width: 860px)', '.chat-reaction-pill');
  const threadChipRules = rules(threadMobile).filter((rule) => rule.selector === '.chat-reaction-pill');
  assert.ok(threadChipRules.some((rule) => /min-height:\s*44px;/.test(rule.body)),
    '<=860px thread reaction pill must declare a 44px hit box');
  // The chat chip keeps its visible badge as an inner span; only the button grows.
  const chipBadge = ruleBody(THREAD_CSS, '.chat-reaction-pill > span');
  assert.match(chipBadge, /padding:\s*4px 9px;/);
  assert.doesNotMatch(threadMobile, /\.chat-reaction-pill > span/, 'narrow hit-box rule must not inflate the visible chat badge');
  // Feed reaction pills already reserve min-width 44px on coarse pointers and
  // wrap inside their flex groups, so the extra height cannot overlap peers.
  assert.match(ruleBody(FEED_CSS, '.reaction-pills-group'), /flex-wrap:\s*wrap;/);
});

test('P3-1: download platform cards are content-height with a paired desktop link grid', () => {
  const grid = ruleBody(SITE_CSS, '.platform-grid');
  assert.match(grid, /align-items:\s*start;/, 'platform cards must not stretch to the tallest card');

  const iosAction = ruleBody(SITE_CSS, '.prose .platform-card p.page-actions');
  assert.match(iosAction, /justify-content:\s*flex-start;/);
  assert.doesNotMatch(iosAction, /margin-top:\s*auto;/, 'iOS card CTA no longer floats to a stretched bottom edge');
  const androidAction = ruleBody(SITE_CSS, '.platform-card > a.btn');
  assert.match(androidAction, /align-self:\s*flex-start;/);
  assert.doesNotMatch(androidAction, /margin-top:\s*auto;/, 'Android card CTA no longer floats to a stretched bottom edge');
  const links = ruleBody(SITE_CSS, '.desktop-links');
  assert.match(links, /flex-wrap:\s*wrap;/);
  assert.doesNotMatch(links, /margin-top:\s*auto;/, 'desktop links no longer push to a stretched bottom edge');

  const paired = mediaBlock(SITE_CSS, '(min-width: 48rem)', '.desktop-links');
  assert.match(ruleBody(paired, '.desktop-links'), /grid-template-columns:\s*repeat\(auto-fit,\s*minmax\(min\(100%,\s*9rem\),\s*1fr\)\);/);
});

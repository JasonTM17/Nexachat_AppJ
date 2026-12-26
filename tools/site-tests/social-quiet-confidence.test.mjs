import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const read = (path) => readFileSync(new URL('../../' + path, import.meta.url), 'utf8');

const SOCIAL_CSS = read('site/social/social.css');
const HOME_CSS = read('site/social/home.css');
const NAV_CSS = read('site/social/styles/navigation.css');
const THREAD_CSS = read('site/social/styles/thread.css');
const FEED_CSS = read('site/social/styles/feed.css');
const DIALOGS_CSS = read('site/social/styles/dialogs.css');
const HTML = read('site/social/index.html');

function themeTokens(selector) {
  const match = SOCIAL_CSS.match(new RegExp(selector.replace(/[.*+?^${}()|[\]\\]/g, '\\$&') + '\\s*\\{([^}]*)\\}'));
  assert.ok(match, `missing CSS block ${selector}`);
  return Object.fromEntries([...match[1].matchAll(/(--[\w-]+)\s*:\s*([^;]+);/g)].map((m) => [m[1], m[2].trim()]));
}

function rgb(hex) {
  const value = String(hex).trim().match(/^#([0-9a-f]{6})$/i);
  assert.ok(value, `expected hex colour, got ${hex}`);
  return [0, 2, 4].map((i) => parseInt(value[1].slice(i, i + 2), 16));
}

function contrast(a, b) {
  const luminance = (channels) => {
    const [r, g, b] = channels.map((v) => {
      const c = v / 255;
      return c <= 0.03928 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
    });
    return 0.2126 * r + 0.7152 * g + 0.0722 * b;
  };
  const la = luminance(rgb(a));
  const lb = luminance(rgb(b));
  return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
}

const light = themeTokens(':root');
const dark = { ...light, ...themeTokens(':root[data-theme="dark"]') };

test('Quiet Confidence palette keeps AA contrast and a neutral graphite/porcelain base in both themes', () => {
  const pairs = [
    ['ink', 'surface-lowest', 4.5],
    ['ink', 'surface-low', 4.5],
    ['ink', 'surface-container', 4.5],
    ['ink', 'canvas', 4.5],
    ['muted', 'surface-lowest', 4.5],
    ['muted', 'surface-low', 4.5],
    ['muted', 'surface-container', 4.5],
    ['primary', 'surface-lowest', 4.5],
    ['primary', 'surface-container', 4.5],
    ['primary-text', 'primary', 4.5],
    ['primary-tonal-text', 'primary-tonal', 4.5],
    ['tab-active-text', 'tab-active-bg', 4.5],
    ['accent', 'surface-lowest', 4.5],
    ['accent-text', 'accent-container', 4.5],
    ['danger', 'surface-lowest', 4.5],
    ['danger-text', 'danger-container', 4.5],
    ['danger-on-fill', 'danger-fill', 4.5],
    ['cta-text', 'cta-bg', 7],
  ];
  for (const [name, tokens] of [['light', light], ['dark', dark]]) {
    for (const [fg, bg, min] of pairs) {
      const ratio = contrast(tokens[`--${fg}`], tokens[`--${bg}`]);
      assert.ok(ratio >= min, `${name} ${fg} on ${bg} is ${ratio.toFixed(2)} (< ${min})`);
    }
  }

  // The canvas and card steps are neutral graphite/porcelain, not a plum wash.
  for (const [name, tokens] of [['light', light], ['dark', dark]]) {
    for (const token of ['--canvas', '--surface-lowest', '--surface-low', '--surface-container', '--surface-high', '--hairline']) {
      const [r, g, b] = rgb(tokens[token]);
      assert.ok(Math.max(r, g, b) - Math.min(r, g, b) <= 12, `${name} ${token} (${tokens[token]}) must stay near-neutral`);
    }
  }
  // Dark surfaces stay graphite (never brown/plum tinted) and separated by visible steps.
  assert.equal(contrast(dark['--surface-lowest'], dark['--canvas']) > 1.02, true, 'dark cards lift off the canvas');
  assert.equal(contrast(light['--surface-lowest'], light['--canvas']) > 1.02, true, 'light cards lift off the canvas');
  // The previous light muted-on-tonal regression guard stays relevant: tonal rows use --primary-tonal-text.
  assert.ok(contrast(light['--muted'], light['--primary-tonal']) < 4.5, 'light muted must not be used on the tonal fill');
});

test('radius scale, real button hierarchy and quiet header chrome replace default pills', () => {
  for (const decl of [
    '--radius-sm: 6px;',
    '--radius-md: 10px;',
    '--radius-lg: 14px;',
    '--radius-xl: 18px;',
    '--radius-2xl: 24px;',
    '--control-radius: 8px;',
    '--card-radius: 18px;',
  ]) {
    assert.ok(light && SOCIAL_CSS.includes(decl), `missing radius token ${decl}`);
  }

  const secondary = SOCIAL_CSS.match(/\.button-secondary\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(secondary, /background:\s*var\(--surface-lowest\);/);
  assert.match(secondary, /color:\s*var\(--ink\);/);
  assert.match(secondary, /box-shadow:\s*inset 0 0 0 1px var\(--hairline\)/);
  const primary = SOCIAL_CSS.match(/^\.button-primary\s*\{([^}]*)\}/m)?.[1] ?? '';
  assert.match(primary, /background:\s*var\(--cta-bg\);/);
  assert.match(primary, /color:\s*var\(--cta-text\);/);

  // Header tabs are a quiet segmented group; the selected tab uses raised surface tokens.
  const tabs = NAV_CSS.match(/\.header-nav-tabs\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(tabs, /border:\s*1px solid var\(--hairline\);/);
  assert.match(tabs, /border-radius:\s*var\(--radius-md\);/);
  assert.match(tabs, /background:\s*var\(--surface-low\);/);
  const activeTab = NAV_CSS.match(/\.header-nav-tab\.is-active\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(activeTab, /background:\s*var\(--tab-active-bg\);/);
  assert.match(activeTab, /color:\s*var\(--tab-active-text\);/);
  assert.doesNotMatch(activeTab, /--primary-tonal/);

  // Auth tabs keep the same raised neutral pattern instead of a plum fill.
  const activeAuthTab = SOCIAL_CSS.match(/\.auth-tab\[aria-selected="true"\]\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(activeAuthTab, /background:\s*var\(--tab-active-bg\);/);
  assert.match(activeAuthTab, /color:\s*var\(--tab-active-text\);/);
  assert.doesNotMatch(activeAuthTab, /--primary-tonal/);

  // Inbox selection is neutral; unread emphasis still owns its accent timing.
  const selectedRow = NAV_CSS.match(/\.chat-inbox-row\.is-active,\s*\.chat-inbox-row\.is-active:hover\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(selectedRow, /background:\s*var\(--surface-container\);/);
  assert.ok(NAV_CSS.indexOf('.chat-inbox-row.has-unread .chat-row-time') > NAV_CSS.indexOf('.chat-inbox-row.is-active .chat-row-snippet'), 'unread timing stays after the selected-row metadata rule');
});

test('chat uses 18px asymmetric bubbles with a 6px tail and a floating composer capsule', () => {
  const bubble = THREAD_CSS.match(/\.chat-msg-bubble\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(bubble, /border-radius:\s*var\(--radius-xl\);/);
  assert.match(bubble, /background:\s*var\(--bubble-in\);/);
  assert.match(bubble, /border:\s*1px solid var\(--bubble-in-border\);/);
  const own = THREAD_CSS.match(/\.chat-msg-row\.is-own \.chat-msg-bubble\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(own, /background:\s*var\(--cta-bg\);/);
  assert.match(own, /color:\s*var\(--cta-text\);/);
  assert.match(THREAD_CSS, /\.chat-msg-row\.is-peer \.chat-msg-bubble\s*\{\s*border-end-start-radius:\s*var\(--radius-sm\);\s*\}/);
  assert.match(THREAD_CSS, /\.chat-msg-row\.is-own \.chat-msg-bubble\s*\{\s*border-end-end-radius:\s*var\(--radius-sm\);\s*\}/);
  assert.match(THREAD_CSS, /\.chat-msg-row\.is-continuation\.is-peer \.chat-msg-bubble\s*\{\s*border-start-start-radius:\s*var\(--radius-sm\);\s*\}/);
  assert.match(THREAD_CSS, /\.chat-msg-row\.is-continuation\.is-own \.chat-msg-bubble\s*\{\s*border-start-end-radius:\s*var\(--radius-sm\);\s*\}/);
  assert.match(THREAD_CSS, /\.chat-msg-row\.is-peer:has\(\+ \.is-continuation\) \.chat-msg-bubble\s*\{\s*border-end-start-radius:\s*var\(--radius-xl\);\s*\}/);

  const composer = THREAD_CSS.match(/\.chat-composer-form\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(composer, /border-radius:\s*26px;/);
  assert.match(composer, /background:\s*var\(--composer-bg\);/);
  assert.match(composer, /box-shadow:\s*var\(--composer-shadow\);/);
  assert.match(THREAD_CSS, /\.chat-composer-form:focus-within\s*\{[^}]*box-shadow:\s*var\(--composer-shadow\),\s*0 0 0 3px var\(--input-focus-ring\);/);
  const input = THREAD_CSS.match(/\.chat-composer-form \.chat-message-input\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(input, /background:\s*transparent;/);
  assert.match(THREAD_CSS, /\.chat-composer-form \.chat-message-input:focus\s*\{[^}]*border-color:\s*transparent;[^}]*box-shadow:\s*none;/);

  // Messages stage uses the calm chat canvas token rather than a card-white slab.
  const stage = THREAD_CSS.match(/\.chat-messages-stage\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(stage, /background:\s*var\(--chat-canvas\);/);
  assert.match(THREAD_CSS, /\.chat-thread-active \.chat-send-btn\s*\{[^}]*background:\s*var\(--cta-bg\);[^}]*color:\s*var\(--cta-text\);/);
});

test('welcome screen is an editorial bilingual split with CSS-only atmosphere and a compact auth card', () => {
  const showcaseStart = HTML.indexOf('<section class="welcome-showcase"');
  const showcaseEnd = HTML.indexOf('<div class="welcome-auth-column">');
  assert.ok(showcaseStart > 0 && showcaseEnd > showcaseStart);
  const showcase = HTML.slice(showcaseStart, showcaseEnd);
  assert.match(showcase, /<div class="welcome-copy">/);
  assert.match(showcase, /<p class="welcome-eyebrow">[\s\S]*<span lang="vi">[^<]+<\/span>[\s\S]*<span lang="en">[^<]+<\/span>/);
  assert.match(showcase, /<p class="welcome-headline">[\s\S]*<span lang="vi">[^<]+<\/span>[\s\S]*<span lang="en">[^<]+<\/span>/);
  assert.equal((showcase.match(/<svg class="welcome-point-check"/g) || []).length, 3);
  assert.equal((showcase.match(/<li>/g) || []).length, 3);
  assert.match(showcase, /<h1 class="sr-only" id="social-title"/, 'one accessible heading stays on the showcase');
  assert.ok(showcase.indexOf('welcome-copy') < showcase.indexOf('welcome-preview-frame'));

  // Bilingual visibility is CSS-driven from the runtime html[lang] attribute.
  assert.match(SOCIAL_CSS, /html\[lang="en"\] \.welcome-copy \[lang="vi"\],\s*html:not\(\[lang="en"\]\) \.welcome-copy \[lang="en"\]\s*\{\s*display:\s*none;\s*\}/);
  const before = SOCIAL_CSS.match(/\.welcome::before\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(before, /linear-gradient\(to right, var\(--grid-line\) 1px, transparent 1px\)/);
  assert.match(before, /pointer-events:\s*none;/);
  assert.doesNotMatch(before, /url\(/);
  assert.doesNotMatch(light['--welcome-bg'], /url\(/);

  const headline = SOCIAL_CSS.match(/\.welcome-headline\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(headline, /font:\s*750 clamp\(1\.75rem, 1\.4rem \+ 1\.4vw, 2\.5rem\) \/ 1\.12 var\(--nexa-font-heading\);/);
  assert.match(SOCIAL_CSS, /--social-welcome-font:\s*var\(--nexa-font-text\);/);

  // Auth surface and inputs use the new tokens with a focus ring, not a monochrome plum wash.
  const authCard = SOCIAL_CSS.match(/\.auth-card\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(authCard, /background:\s*var\(--surface-lowest\);/);
  assert.match(authCard, /box-shadow:\s*var\(--auth-shadow\);/);
  assert.match(SOCIAL_CSS, /\.text-input:focus\s*\{[^}]*border-color:\s*var\(--primary\);[^}]*box-shadow:\s*0 0 0 3px var\(--input-focus-ring\);/);
  const privacy = SOCIAL_CSS.match(/\.auth-privacy-notice\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(privacy, /color:\s*var\(--muted\);/);
  assert.doesNotMatch(privacy, /color:\s*var\(--primary\);/);
});

test('feed and dialog refresh uses hairline surfaces, tabular timestamps and filtered chips without pink slabs', () => {
  const activeFilter = SOCIAL_CSS.match(/\.feed-filter-pill\.is-active,\s*\.feed-filter-pill\.is-active:hover\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(activeFilter, /background:\s*var\(--ink\);/);
  assert.match(activeFilter, /color:\s*var\(--surface-lowest\);/);
  assert.doesNotMatch(activeFilter, /--primary-tonal/);

  const activeLike = FEED_CSS.match(/\.post-actions-row \[data-action="like"\]\[aria-pressed="true"\]\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(activeLike, /background:\s*transparent;/);
  assert.doesNotMatch(activeLike, /--primary-tonal/);

  const postBody = FEED_CSS.match(/\.post-body\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(postBody, /max-inline-size:\s*62ch;/);
  assert.match(postBody, /font-size:\s*1\.0625rem;/);
  assert.match(FEED_CSS, /\.post-time\s*\{[^}]*font-variant-numeric:\s*tabular-nums;/);

  const photoCard = DIALOGS_CSS.match(/\.note-card\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(photoCard, /background:\s*var\(--surface-low\);/);
  assert.match(photoCard, /border-radius:\s*var\(--radius-md\);/);
  const reportCard = DIALOGS_CSS.match(/\.report-card\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(reportCard, /background:\s*var\(--surface-lowest\);/);
  assert.match(reportCard, /border-radius:\s*var\(--radius-xl\);/);
  assert.match(DIALOGS_CSS, /\.report-dialog::backdrop\s*\{[^}]*background:\s*rgb\(10 11 14 \/ 0\.56\);/);
});

test('refresh keeps reduced-motion handling and introduces no external runtime URLs', () => {
  assert.match(DIALOGS_CSS, /@media \(prefers-reduced-motion: reduce\)\s*\{\s*\*, \*::before, \*::after\s*\{\s*scroll-behavior:\s*auto !important;\s*transition:\s*none !important;\s*animation:\s*none !important;\s*\}\s*\}/);
  for (const [name, css] of [
    ['social.css', SOCIAL_CSS],
    ['home.css', HOME_CSS],
    ['navigation.css', NAV_CSS],
    ['thread.css', THREAD_CSS],
    ['feed.css', FEED_CSS],
    ['dialogs.css', DIALOGS_CSS],
  ]) {
    assert.doesNotMatch(css, /@import\b/, `${name} must not import external styles`);
    assert.doesNotMatch(css, /url\(\s*['"]?https?:/i, `${name} must not fetch external URLs`);
  }
  for (const token of ['--welcome-bg', '--grid-line', '--preview-shadow', '--auth-shadow', '--chat-canvas', '--bubble-in', '--bubble-in-border', '--composer-bg', '--composer-shadow']) {
    assert.ok(token in light, `light theme missing ${token}`);
    assert.ok(token in dark, `dark theme missing ${token}`);
  }
});

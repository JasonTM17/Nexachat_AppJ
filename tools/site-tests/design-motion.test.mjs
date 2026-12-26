/**
 * Contract tests for the "Quiet Confidence" motion, focus and state-feedback
 * layer across the public site, Social/Messenger and the Admin console.
 *
 * They pin the non-negotiable guarantees:
 * - one shared easing/duration token scale per surface;
 * - reduced-motion users get instant, static UI (no shimmer, no presses, no
 *   entrance offsets) while everything stays visible;
 * - nothing animates layout properties (width/height/top/left/margins...);
 * - keyboard focus is a two-tone :focus-visible ring, never a pointer ring;
 * - no external URLs, imports or fonts are introduced.
 */
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import test from 'node:test';

const ROOT = new URL('../../', import.meta.url);
const read = (path) => readFileSync(new URL(path, ROOT), 'utf8');

const SITE_CSS = read('site/style.css');
const ADMIN_CSS = read('admin-web/src/styles.css');
const SOCIAL_CSS = read('site/social/social.css');
const HOME_CSS = read('site/social/home.css');
const NAV_CSS = read('site/social/styles/navigation.css');
const FEED_CSS = read('site/social/styles/feed.css');
const THREAD_CSS = read('site/social/styles/thread.css');
const DIALOGS_CSS = read('site/social/styles/dialogs.css');
const COMPACT_CSS = read('site/social/styles/compact.css');
const CONVERSATION_CSS = read('site/social/styles/conversation.css');
const APP_COLOR_CSS = read('site/assets/app-color.css');

const SOCIAL_STYLES = readdirSync(new URL('site/social/styles/', ROOT))
  .filter((name) => name.endsWith('.css'))
  .map((name) => [`site/social/styles/${name}`, read(`site/social/styles/${name}`)]);

const OWNED_CSS = [
  ['site/style.css', SITE_CSS],
  ['site/assets/app-color.css', APP_COLOR_CSS],
  ['admin-web/src/styles.css', ADMIN_CSS],
  ['site/social/social.css', SOCIAL_CSS],
  ['site/social/home.css', HOME_CSS],
  ...SOCIAL_STYLES,
];

// The appended "Motion ..." section of each stylesheet, starting at its
// heading comment. New motion rules must all live inside these sections.
const MOTION_SECTIONS = [
  ['site/style.css', SITE_CSS, 'Motion, focus and state feedback.'],
  ['admin-web/src/styles.css', ADMIN_CSS, 'Motion, focus and state feedback'],
  ['site/social/social.css', SOCIAL_CSS, 'Motion & state feedback.'],
  ['site/social/home.css', HOME_CSS, 'Motion, loading and focus polish.'],
  ['site/social/styles/navigation.css', NAV_CSS, 'Motion & state feedback (navigation'],
  ['site/social/styles/feed.css', FEED_CSS, 'Motion & state feedback (post cards'],
  ['site/social/styles/thread.css', THREAD_CSS, 'Motion & state feedback (composer'],
  ['site/social/styles/dialogs.css', DIALOGS_CSS, 'Motion & state feedback (dialog'],
  ['site/social/styles/compact.css', COMPACT_CSS, 'Motion & state feedback (mobile dock'],
  ['site/social/styles/conversation.css', CONVERSATION_CSS, 'Motion & state feedback: call toast'],
];

function motionTail(css, marker) {
  const index = css.indexOf(marker);
  assert.ok(index > 0, `missing motion section marker: ${marker}`);
  return css.slice(index);
}

/** Remove balanced `@media (prefers-reduced-motion: no-preference) { ... }` blocks. */
function stripNoPreference(css) {
  const token = '@media (prefers-reduced-motion: no-preference)';
  let out = '';
  let cursor = 0;
  let index = css.indexOf(token, cursor);
  while (index >= 0) {
    out += css.slice(cursor, index);
    let i = css.indexOf('{', index);
    assert.ok(i > 0, 'unterminated no-preference media query');
    let depth = 1;
    i += 1;
    while (i < css.length && depth > 0) {
      if (css[i] === '{') depth += 1;
      else if (css[i] === '}') depth -= 1;
      i += 1;
    }
    cursor = i;
    index = css.indexOf(token, cursor);
  }
  return out + css.slice(cursor);
}

function balancedBlock(css, startBrace) {
  let depth = 1;
  let i = startBrace + 1;
  while (i < css.length && depth > 0) {
    if (css[i] === '{') depth += 1;
    else if (css[i] === '}') depth -= 1;
    i += 1;
  }
  return css.slice(startBrace + 1, i - 1);
}

/** Remove every `@keyframes name { ... }` block (definitions are inert until referenced). */
function stripKeyframes(css) {
  let out = '';
  let cursor = 0;
  let index = css.indexOf('@keyframes', cursor);
  while (index >= 0) {
    out += css.slice(cursor, index);
    const brace = css.indexOf('{', index);
    const body = balancedBlock(css, brace);
    cursor = brace + 1 + body.length + 1;
    index = css.indexOf('@keyframes', cursor);
  }
  return out + css.slice(cursor);
}

function keyframes(css) {
  const found = [];
  let i = 0;
  while ((i = css.indexOf('@keyframes', i)) >= 0) {
    const brace = css.indexOf('{', i);
    const name = css.slice(i + '@keyframes'.length, brace).trim();
    found.push({ name, body: balancedBlock(css, brace) });
    i = brace + 1;
  }
  return found;
}

/** Collect every `transition:` declaration in a stylesheet. */
function transitions(css) {
  return [...css.matchAll(/(?:^|[;{\s])transition\s*:\s*([^;}]+)/g)].map((m) => ({
    raw: m[1].trim(),
    properties: m[1]
      .split(',')
      .map((part) => part.trim().split(/\s+/)[0])
      .filter(Boolean),
  }));
}

const LAYOUT_PROPERTIES = new Set([
  'width', 'height', 'top', 'left', 'right', 'bottom', 'inset', 'inset-block', 'inset-inline',
  'inset-block-start', 'inset-block-end', 'inset-inline-start', 'inset-inline-end',
  'margin', 'margin-top', 'margin-right', 'margin-bottom', 'margin-left', 'margin-block', 'margin-inline',
  'padding', 'padding-top', 'padding-right', 'padding-bottom', 'padding-left', 'padding-block', 'padding-inline',
  'block-size', 'inline-size', 'max-height', 'max-width', 'min-height', 'min-width', 'max-block-size',
  'max-inline-size', 'min-block-size', 'min-inline-size', 'flex', 'flex-basis', 'flex-grow', 'flex-shrink',
  'font-size', 'line-height', 'gap', 'row-gap', 'column-gap', 'grid-template-columns', 'grid-template-rows',
  'border-width',
]);

// Pre-existing toggle animations explicitly allowed by the design brief
// ("no width/height/top/left animation except existing toggles").
const ALLOWED_LAYOUT_TRANSITIONS = [
  { file: 'site/social/styles/shorts.css', property: 'block-size' },
  { file: 'site/social/styles/shorts.css', property: 'inline-size' },
];

test('motion tokens share one eased-out scale across public site, Social and Admin', () => {
  for (const [name, css] of [['site', SITE_CSS], ['social', SOCIAL_CSS], ['admin', ADMIN_CSS]]) {
    const root = css.match(/:root\s*\{([^}]*)\}/)?.[1] ?? '';
    assert.ok(root, `${name} must declare a :root token block`);
    assert.match(root, /--ease-out:\s*cubic-bezier\(0\.2,\s*0\.7,\s*0\.2,\s*1\);/, `${name} --ease-out`);
    assert.match(root, /--motion-fast:\s*120ms;/, `${name} --motion-fast`);
    assert.match(root, /--motion-base:\s*160ms;/, `${name} --motion-base`);
    assert.match(root, /--motion-slow:\s*200ms;/, `${name} --motion-slow`);
  }
  // New motion rules reference the shared tokens rather than hard-coded easing.
  for (const [name, css, marker] of MOTION_SECTIONS) {
    const tail = motionTail(css, marker);
    assert.match(tail, /var\(--ease-out\)/, `${name} motion section uses --ease-out`);
  }
});

test('reduced motion neutralises transitions and animations on all three surfaces', () => {
  // Public site: global near-zero duration + instant scroll.
  const siteReduce = SITE_CSS.match(/@media \(prefers-reduced-motion: reduce\)\s*\{([\s\S]*?)\n\}/)?.[1] ?? '';
  assert.match(siteReduce, /animation-duration:\s*0\.01ms !important;/);
  assert.match(siteReduce, /animation-iteration-count:\s*1 !important;/);
  assert.match(siteReduce, /transition-duration:\s*0\.01ms !important;/);
  assert.match(siteReduce, /scroll-behavior:\s*auto !important;/);

  // Social: one global reduce rule turns every transition/animation off.
  assert.match(
    DIALOGS_CSS,
    /@media \(prefers-reduced-motion: reduce\)\s*\{\s*\*, \*::before, \*::after\s*\{\s*scroll-behavior:\s*auto !important;\s*transition:\s*none !important;\s*animation:\s*none !important;\s*\}\s*\}/,
  );

  // Admin: global near-zero duration plus explicit neutralisation of every
  // overlay/skeleton animation and interactive transition.
  assert.match(ADMIN_CSS, /@media \(prefers-reduced-motion: reduce\)\s*\{\s*\*, \*::before, \*::after\s*\{\s*animation-duration:\s*0\.01ms !important;\s*animation-iteration-count:\s*1 !important;\s*transition-duration:\s*0\.01ms !important;/);
  const adminReduce = ADMIN_CSS.slice(ADMIN_CSS.lastIndexOf('@media (prefers-reduced-motion: reduce)'));
  for (const selector of ['.drawer', '.drawer-backdrop', '.dialog', '.dialog-backdrop', '.palette', '.palette-backdrop', '.toast', '.loading::after']) {
    assert.ok(adminReduce.includes(selector), `admin reduce block must neutralise ${selector}`);
  }
  assert.match(adminReduce, /animation:\s*none !important;/);
  assert.match(adminReduce, /tbody tr, td\.col-actions, \.language-picker span, \.password-toggle \{ transition: none; \}/);
});

test('no transition or keyframe animates a layout property in owned stylesheets', () => {
  for (const [name, css] of OWNED_CSS) {
    for (const transition of transitions(css)) {
      for (const property of transition.properties) {
        if (!LAYOUT_PROPERTIES.has(property)) continue;
        const allowed = ALLOWED_LAYOUT_TRANSITIONS.some((entry) => entry.file === name && entry.property === property);
        assert.ok(allowed, `${name} transitions layout property "${property}" in: transition: ${transition.raw}`);
      }
    }
    for (const frame of keyframes(css)) {
      assert.doesNotMatch(
        frame.body,
        /\b(width|height|top|left|right|bottom|margin|padding|inset|block-size|inline-size|max-height|max-width|min-height|min-width|font-size|flex|grid-template-[a-z]+)\s*:/,
        `${name} @keyframes ${frame.name} must only animate paint/compositor properties`,
      );
    }
  }
});

test('new entrance, shimmer and press animations only run under prefers-reduced-motion: no-preference', () => {
  for (const [name, css, marker] of MOTION_SECTIONS) {
    const tail = motionTail(css, marker);
    const withoutMotion = stripNoPreference(stripKeyframes(tail));
    assert.doesNotMatch(
      withoutMotion,
      /(?:^|[;{\s])animation(?:-name)?\s*:/,
      `${name} must not apply animation outside a no-preference media query`,
    );
    assert.doesNotMatch(
      withoutMotion,
      /transform:\s*(?:translate[XY]?\(|scale\()/,
      `${name} must not apply movement transforms outside a no-preference media query`,
    );
    // Every animation name used in the section is defined in the same sheet.
    const defined = new Set(keyframes(css).map((frame) => frame.name));
    for (const [, used] of tail.matchAll(/animation:\s*([\w-]+)/g)) {
      assert.ok(defined.has(used), `${name} uses undefined @keyframes ${used}`);
    }
  }
});

test('skeleton shimmer is a neutral sweep under no-preference and a static skeleton otherwise', () => {
  // Social signed-in skeleton: base blocks stay flat, sheen only with motion.
  assert.match(HOME_CSS, /\.skeleton-bar,\s*\.skeleton-avatar,\s*\.skeleton-circle,\s*\.skeleton-media,\s*\.skeleton-pills span\s*\{[^}]*background:\s*var\(--surface-container\);/);
  const socialShimmer = HOME_CSS.match(/@media \(prefers-reduced-motion: no-preference\)\s*\{([^}]*\.skeleton-bar[\s\S]*?)\n\}/)?.[1] ?? '';
  assert.match(socialShimmer, /\.skeleton-bar,\s*\.skeleton-avatar,\s*\.skeleton-circle,\s*\.skeleton-media,\s*\.skeleton-pills span/);
  assert.match(socialShimmer, /background-image:\s*linear-gradient\(100deg,\s*transparent 24%,\s*var\(--skeleton-sheen\) 46%,\s*transparent 68%\);/);
  assert.match(socialShimmer, /animation:\s*social-skeleton-sweep 1\.5s linear infinite;/);
  assert.match(SOCIAL_CSS, /--skeleton-sheen:\s*rgb\(255 255 255 \/ 0\.65\);/);
  assert.match(SOCIAL_CSS, /:root\[data-theme="dark"\][\s\S]*?--skeleton-sheen:\s*rgb\(255 255 255 \/ 0\.07\);/);

  // Admin loading state: flat track by default, sweep only with motion.
  assert.match(ADMIN_CSS, /\.loading::after\s*\{[^}]*background-color:\s*var\(--skeleton-track\);/);
  const adminShimmer = ADMIN_CSS.match(/@media \(prefers-reduced-motion: no-preference\)\s*\{\s*\.loading::after\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(adminShimmer, /background-image:\s*linear-gradient\(100deg,\s*transparent 24%,\s*var\(--skeleton-sheen\) 46%,\s*transparent 68%\);/);
  assert.match(adminShimmer, /animation:\s*admin-skeleton-sweep 1\.5s linear infinite;/);
  assert.match(ADMIN_CSS, /--skeleton-sheen:\s*rgb\(255 255 255 \/ 0\.8\);/);
  assert.match(ADMIN_CSS, /--skeleton-sheen:\s*rgb\(255 255 255 \/ 0\.08\);/);
  // Both keyframes sweep a background position, never a layout box.
  for (const [name, css] of [['social', HOME_CSS], ['admin', ADMIN_CSS]]) {
    const sweep = keyframes(css).find((frame) => frame.name === `${name === 'social' ? 'social' : 'admin'}-skeleton-sweep`);
    assert.ok(sweep, `${name} skeleton sweep keyframes`);
    assert.match(sweep.body, /background-position/);
  }
});

test('dialogs, menus, palettes and toasts reveal with short opacity/transform entrances', () => {
  // Social: every dialog fades in with opacity only (measured geometry never
  // moves — chat_continuity asserts exact button alignment on open), viewers
  // that own their transitions stay excluded, and compact sheets add a 6px rise.
  assert.match(
    DIALOGS_CSS,
    /dialog\[open\]:not\(\.profile-photo-viewer\):not\(\.shorts-dialog\)\s*\{\s*animation:\s*social-dialog-in 140ms var\(--ease-out\);/,
  );
  assert.match(
    DIALOGS_CSS,
    /dialog\[open\]:is\(\.report-dialog, #prefs-dialog, \.bots-dialog, \.inbox-actions-dialog\)\s*\{\s*animation:\s*social-dialog-rise var\(--motion-base\) var\(--ease-out\);/,
  );
  assert.match(DIALOGS_CSS, /@keyframes social-dialog-in\s*\{\s*from\s*\{\s*opacity:\s*0;\s*\}\s*\}/);
  assert.match(DIALOGS_CSS, /@keyframes social-dialog-rise\s*\{\s*from\s*\{\s*opacity:\s*0;\s*transform:\s*translateY\(6px\);\s*\}\s*\}/);
  assert.match(DIALOGS_CSS, /dialog\[open\]::backdrop\s*\{\s*animation:\s*social-backdrop-in var\(--motion-base\) var\(--ease-out\);/);
  assert.match(DIALOGS_CSS, /\.settings-panel,\s*\.activity-panel,\s*\.post-more-dropdown\s*\{\s*animation:\s*social-popover-in 140ms var\(--ease-out\);/);
  // Social call toast slides below the safe area while keeping its centring.
  assert.match(CONVERSATION_CSS, /@keyframes chat-call-toast-in\s*\{\s*from\s*\{\s*opacity:\s*0;\s*transform:\s*translate\(-50%,\s*-6px\);\s*\}\s*to\s*\{\s*opacity:\s*1;\s*transform:\s*translateX\(-50%\);\s*\}\s*\}/);
  assert.match(CONVERSATION_CSS, /\.chat-call-toast:not\(\[hidden\]\)\s*\{\s*animation:\s*chat-call-toast-in var\(--motion-base\) var\(--ease-out\);/);
  // Social message entrance is opacity-only so geometry/scroll contracts hold.
  assert.match(THREAD_CSS, /@keyframes chat-msg-in\s*\{\s*from\s*\{\s*opacity:\s*0\.2;\s*\}\s*\}/);
  assert.match(THREAD_CSS, /\.chat-messages-list > \.chat-msg-row\s*\{\s*animation:\s*chat-msg-in var\(--motion-base\) var\(--ease-out\);/);

  // Admin: drawer already slid; backdrops, dialogs, palette and toast gain
  // matching 150-160ms entrances, all inside no-preference.
  const adminReveal = ADMIN_CSS.slice(ADMIN_CSS.lastIndexOf('@media (prefers-reduced-motion: no-preference)'));
  assert.match(adminReveal, /\.drawer-backdrop,\s*\.dialog-backdrop,\s*\.palette-backdrop\s*\{\s*animation:\s*admin-backdrop-in var\(--motion-base\) var\(--ease-out\);/);
  assert.match(adminReveal, /\.dialog\s*\{\s*animation:\s*admin-dialog-in var\(--motion-base\) var\(--ease-out\);/);
  assert.match(adminReveal, /\.palette\s*\{\s*animation:\s*admin-palette-in 150ms var\(--ease-out\);/);
  assert.match(adminReveal, /\.toast\s*\{\s*animation:\s*admin-toast-in var\(--motion-base\) var\(--ease-out\);/);
  for (const name of ['admin-backdrop-in', 'admin-dialog-in', 'admin-palette-in', 'admin-toast-in', 'drawer-in']) {
    assert.ok(keyframes(ADMIN_CSS).some((frame) => frame.name === name), `admin @keyframes ${name}`);
  }
  // Public site keeps scroll reveal off (hover polish only): no entrance
  // animation on hero/section/card content, only the header scroll elevation.
  const siteAnimations = [...motionTail(SITE_CSS, 'Motion, focus and state feedback.').matchAll(/animation:\s*([\w-]+)/g)].map((m) => m[1]);
  assert.deepEqual(siteAnimations, ['home-header-elevate']);
  assert.match(SITE_CSS, /@supports \(animation-timeline: scroll\(\)\)\s*\{\s*@media \(prefers-reduced-motion: no-preference\) and \(min-width: 42\.01rem\)/);
});

test('keyboard focus is a two-tone :focus-visible ring on every surface, never a pointer ring', () => {
  // Public site: gap ring follows the surface (and the dark CTA panel).
  assert.match(
    SITE_CSS,
    /:where\(a, button, summary, \[role="button"\]\):focus-visible,\s*\.platform-card:focus-visible\s*\{\s*outline:\s*2px solid var\(--focus-ring\);\s*outline-offset:\s*2px;\s*box-shadow:\s*0 0 0 2px var\(--bg-color\);\s*\}/,
  );
  assert.match(SITE_CSS, /\.product-route:focus-visible\s*\{\s*box-shadow:\s*0 0 0 2px var\(--bg-color\);\s*\}/);
  assert.match(SITE_CSS, /\.form-input:focus-visible,\s*\.form-field--checkbox input\[type='checkbox'\]:focus-visible\s*\{\s*box-shadow:\s*0 0 0 2px var\(--bg-color\);\s*\}/);
  assert.match(SITE_CSS, /\.cta__actions \.btn:focus-visible\s*\{\s*box-shadow:\s*0 0 0 4px var\(--home-cta-bg, #111114\);\s*\}/);

  // Social: shared outline plus an inner surface gap ring on controls/links,
  // and a dedicated companion for the high-specificity send button.
  assert.match(DIALOGS_CSS, /:focus-visible\s*\{\s*outline:\s*2px solid var\(--primary\);\s*outline-offset:\s*2px;\s*\}/);
  assert.match(HOME_CSS, /:where\(a, button, summary, \[role="button"\]\):focus-visible\s*\{\s*box-shadow:\s*0 0 0 2px var\(--surface-lowest\);\s*\}/);
  assert.match(
    THREAD_CSS,
    /\.chat-thread-active \.chat-send-btn:focus-visible\s*\{\s*outline:\s*2px solid var\(--primary\);\s*outline-offset:\s*2px;\s*box-shadow:\s*0 0 0 2px var\(--surface-lowest\);\s*\}/,
  );

  // Admin: surface gap + primary outline on controls, fields keep --focus.
  assert.match(
    ADMIN_CSS,
    /:is\(a, button, summary, \[role="tab"\], \[role="option"\], \[role="button"\]\):focus-visible,\s*:is\(input\[type="checkbox"\], input\[type="radio"\]\):focus-visible\s*\{\s*outline:\s*2px solid var\(--primary\);\s*outline-offset:\s*2px;\s*box-shadow:\s*0 0 0 2px var\(--surface\);\s*\}/,
  );
  assert.match(ADMIN_CSS, /\.btn\.primary:focus-visible,\s*\.btn\.danger:focus-visible\s*\{[^}]*box-shadow:\s*0 0 0 2px var\(--surface\);/);
  assert.doesNotMatch(ADMIN_CSS, /\.btn\.primary:focus-visible,\s*\.btn\.danger:focus-visible\s*\{[^}]*box-shadow:\s*none;/);
  assert.match(ADMIN_CSS, /\.input:focus, \.select:focus, \.textarea:focus\s*\{\s*outline:\s*2px solid transparent;\s*outline-offset:\s*2px;\s*border-color:\s*var\(--primary\);\s*box-shadow:\s*var\(--focus\);/);

  // No motion section restores a ring on pointer `:focus` (only :focus-visible).
  for (const [name, css, marker] of MOTION_SECTIONS) {
    const tail = motionTail(css, marker);
    assert.doesNotMatch(tail, /(?<!-visible)(?<!-within):focus\s*\{/, `${name} must keep focus rings keyboard-only (:focus-visible)`);
    assert.doesNotMatch(tail, /outline:\s*(?:none|0)\b/, `${name} must not remove outlines`);
  }
});

test('micro-interactions stay subtle: bounded lifts, press scales and hover polish', () => {
  // Public site
  assert.match(SITE_CSS, /\.btn:not\(:disabled\):not\(\[aria-disabled='true'\]\):active\s*\{\s*transform:\s*scale\(0\.98\);\s*\}/);
  assert.match(SITE_CSS, /\.product-route:active\s*\{\s*transform:\s*scale\(0\.985\);\s*\}/);
  assert.match(SITE_CSS, /\.feature-card:hover\s*\{\s*transform:\s*translateY\(-2px\);\s*\}/);
  assert.match(SITE_CSS, /\.platform-card:hover\s*\{\s*transform:\s*translateY\(-2px\);\s*\}/);
  assert.match(SITE_CSS, /\.feature-card:hover \.feature-card__icon\s*\{\s*transform:\s*scale\(1\.04\);\s*\}/);
  assert.match(SITE_CSS, /\.product-route:hover \.product-route__arrow\s*\{\s*transform:\s*translateX\(3px\);\s*\}/);
  assert.match(SITE_CSS, /@media \(prefers-reduced-motion: no-preference\)\s*\{[\s\S]*?\.product-route:hover \.product-route__arrow\s*\{\s*transform:\s*translateX\(3px\);\s*\}/);
  assert.match(SITE_CSS, /\.feature-card:hover \.feature-card__icon\s*\{[^}]*background-color:\s*color-mix\(in srgb, var\(--primary\) 16%, var\(--card-bg\)\);/);

  // Social
  assert.match(SOCIAL_CSS, /@media \(prefers-reduced-motion: no-preference\)\s*\{\s*\/\* Refines the pre-existing instant 0\.985 press with the 0\.98 motion scale\. \*\/\s*\.button:active:not\(:disabled\)\s*\{\s*transform:\s*scale\(0\.98\);\s*\}/);
  assert.match(FEED_CSS, /\.post-card:hover\s*\{\s*transform:\s*translateY\(-1px\);\s*\}/);
  assert.match(FEED_CSS, /\.action-pill:active:not\(:disabled\),\s*\.reaction-pill:active:not\(:disabled\)\s*\{\s*transform:\s*scale\(0\.95\);\s*\}/);
  assert.match(THREAD_CSS, /\.chat-thread-active \.chat-send-btn:not\(:disabled\):active\s*\{\s*transform:\s*scale\(0\.94\);\s*\}/);
  assert.match(THREAD_CSS, /\.chat-thread-active \.chat-send-btn:not\(:disabled\):hover\s*\{\s*transform:\s*translateY\(-1px\);\s*\}/);
  assert.match(NAV_CSS, /\.header-nav-tab:active\s*\{\s*transform:\s*scale\(0\.97\);\s*\}/);
  assert.match(NAV_CSS, /\.chat-inbox-row:active\s*\{\s*background:\s*var\(--surface-high\);\s*\}/);
  assert.match(NAV_CSS, /\.chat-inbox-row\s*\{[^}]*transition:\s*background-color var\(--motion-base\) var\(--ease-out\), border-color var\(--motion-base\) var\(--ease-out\)/);
  assert.match(FEED_CSS, /\.post-card\s*\{[^}]*transition:\s*border-color var\(--motion-base\) var\(--ease-out\)/);

  // Admin
  assert.match(ADMIN_CSS, /@media \(prefers-reduced-motion: no-preference\)\s*\{[\s\S]*?\.btn:not\(:disabled\):active\s*\{\s*transform:\s*scale\(0\.98\);\s*\}/);
  assert.match(ADMIN_CSS, /a\.kpi-link:hover\s*\{\s*transform:\s*translateY\(-2px\);\s*\}/);
  assert.match(ADMIN_CSS, /a\.kpi-link\s*\{[^}]*transition:[^}]*transform var\(--motion-base\) var\(--ease-out\);/);
  assert.match(ADMIN_CSS, /\.navlink\s*\{[^}]*transition:\s*background-color var\(--motion-base\) var\(--ease-out\), color var\(--motion-base\) var\(--ease-out\),\s*transform var\(--motion-fast\) var\(--ease-out\);/);
  assert.match(ADMIN_CSS, /\.navlink \.nav-ico\s*\{\s*transition:\s*color var\(--motion-base\) var\(--ease-out\);\s*\}/);
  // No hover/press rule in the motion layer lifts further than the 2px budget
  // (keyframe travel for overlays is checked separately above).
  for (const [name, css, marker] of MOTION_SECTIONS) {
    let tail = motionTail(css, marker);
    let index = 0;
    while ((index = tail.indexOf('@keyframes', index)) >= 0) {
      const brace = tail.indexOf('{', index);
      const body = balancedBlock(tail, brace);
      tail = tail.slice(0, index) + tail.slice(brace + 1 + body.length + 1);
    }
    for (const [, px] of stripNoPreference(tail).matchAll(/transform:\s*translateY\(-(\d+(?:\.\d+)?)px\)/g)) {
      assert.ok(Number(px) <= 2, `${name} hover lift ${px}px exceeds the 2px budget`);
    }
  }
});

test('motion layer adds no external URLs, imports or fonts', () => {
  for (const [name, css] of OWNED_CSS) {
    assert.doesNotMatch(css, /url\(\s*['"]?(?:https?:)?\/\//i, `${name} must not fetch external URLs`);
  }
  for (const [name, css, marker] of MOTION_SECTIONS) {
    const tail = motionTail(css, marker);
    assert.doesNotMatch(tail, /@import\b/, `${name} motion section must not import styles`);
    assert.doesNotMatch(tail, /@font-face\b/, `${name} motion section must not declare fonts`);
    assert.doesNotMatch(tail, /url\(/i, `${name} motion section must not reference external assets`);
  }
  // Admin keeps only its existing local font import.
  const imports = [...ADMIN_CSS.matchAll(/@import\s+([^;]+);/g)].map((m) => m[1].trim());
  assert.deepEqual(imports, ['"../../site/assets/fonts/nexa-fonts.css"']);
  for (const [name, css] of [['social.css', SOCIAL_CSS], ['home.css', HOME_CSS], ...SOCIAL_STYLES]) {
    assert.doesNotMatch(css, /@import\b/, `${name} must not import external styles`);
  }
});

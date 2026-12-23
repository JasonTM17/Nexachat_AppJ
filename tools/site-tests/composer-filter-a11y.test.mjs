import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { socialStyles } from './social-styles.mjs';

const CSS = socialStyles();
const HTML = readFileSync(new URL('../../site/social/index.html', import.meta.url), 'utf8');
const APP = readFileSync(new URL('../../site/social/social-app.js', import.meta.url), 'utf8');
const MEDIA = readFileSync(new URL('../../site/social/feed/media.js', import.meta.url), 'utf8');

test('UI-05: expanded composer hides collapsed quick actions and keeps only one attachment row', () => {
  assert.match(
    CSS,
    /\.composer-card:has\(#composer-details\[open\]\)\s+\.composer-quick-actions\s*\{\s*display:\s*none;\s*\}/,
    'quick actions must be hidden while the composer details are open',
  );
  assert.match(CSS, /\.composer-quick-actions\s*\{[^}]*display:\s*grid;/, 'collapsed quick actions stay available');

  const quickStart = HTML.indexOf('id="composer-quick-actions"');
  const quickEnd = HTML.indexOf('</section>', quickStart);
  const quickBlock = HTML.slice(quickStart, quickEnd);
  assert.ok(quickStart > 0 && quickEnd > quickStart);
  assert.match(quickBlock, /id="composer-quick-photo"/);
  assert.match(quickBlock, /id="composer-quick-video"/);
  assert.match(quickBlock, /data-i18n="quickVideo">Video</, 'quick video action must be labeled Video');
  assert.doesNotMatch(quickBlock, /Video ngắn/, 'quick attach action must not collide with Shorts naming');

  assert.equal((HTML.match(/id="post-media"/g) || []).length, 1, 'composer has a single media picker');
  assert.equal((HTML.match(/for="post-media"/g) || []).length, 1, 'composer has a single attach row');
  const detailsEnd = HTML.indexOf('</details>', HTML.indexOf('id="composer-details"'));
  assert.ok(detailsEnd > 0 && detailsEnd < quickStart, 'quick actions remain the collapsed launcher outside the form');

  // "Video ngắn" / "Clip" stays reserved for Shorts; quick attach is plain Video in both languages.
  assert.equal((APP.match(/^\s*quickVideo: 'Video',$/gm) || []).length, 2, 'quickVideo is Video in vi and en');
  assert.equal((APP.match(/^\s*navShorts: 'Video ngắn',$/gm) || []).length, 1);
  assert.equal((APP.match(/^\s*navShorts: 'Short videos',$/gm) || []).length, 1);
  assert.equal((APP.match(/\bnavClips: 'Clip',/g) || []).length, 1);
  assert.equal((APP.match(/\bnavClips: 'Clips',/g) || []).length, 1);
});

test('UI-05: audience control is a styled compact pill over the native select with intact privacy contract', () => {
  assert.match(HTML, /<span class="post-audience-pill">[\s\S]*?<svg class="post-audience-icon"[^>]*aria-hidden="true"[^>]*focusable="false">[\s\S]*?<select id="post-audience" class="text-input post-audience-select" autocomplete="off" aria-describedby="post-disclosure">/);
  assert.match(HTML, /<select id="post-audience"[\s\S]*?<option value="EVERYONE" data-i18n="postEveryone" selected>Mọi người<\/option>[\s\S]*?<option value="FRIENDS" data-i18n="postFriends">Bạn bè<\/option>[\s\S]*?<option value="ONLY_ME" data-i18n="postOnlyMe">Chỉ mình tôi<\/option>[\s\S]*?<\/select>[\s\S]*?<svg class="post-audience-chevron"[^>]*aria-hidden="true"[^>]*focusable="false">/);

  const pill = CSS.match(/\.post-audience-pill\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(pill, /min-height:\s*44px;/);
  assert.match(pill, /border-radius:\s*999px;/);
  assert.match(CSS, /\.post-audience-pill:focus-within\s*\{[^}]*box-shadow:/);
  const select = CSS.match(/\.post-audience select\.post-audience-select\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(select, /appearance:\s*none;/);
  assert.match(select, /-webkit-appearance:\s*none;/);
  assert.match(select, /min-height:\s*44px;/);
  assert.match(CSS, /\.post-audience-chevron\s*\{[^}]*pointer-events:\s*none;/);
});

test('UI-05: composer textarea is a tonal auto-growing surface with a subtle counter and anchored primary button', () => {
  assert.match(
    HTML,
    /<div class="composer-input-surface">[\s\S]*?<textarea class="text-input post-input" id="post-body" maxlength="1000" rows="3"><\/textarea>[\s\S]*?<span class="muted post-counter" id="post-counter">0\/1000<\/span>[\s\S]*?<\/div>/,
  );
  const surface = CSS.match(/\.composer-input-surface\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(surface, /background:\s*var\(--tonal\);/);
  assert.match(CSS, /\.composer-input-surface:focus-within\s*\{/);
  const input = CSS.match(/\.composer-input-surface \.post-input\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(input, /min-height:\s*104px;/);
  assert.match(input, /border:\s*0;/);
  assert.match(input, /background:\s*transparent;/);
  assert.match(input, /resize:\s*none;/);
  assert.match(input, /field-sizing:\s*content;/);
  const counter = [...CSS.matchAll(/\.composer-input-surface\s+\.post-counter\s*\{([^}]*)\}/g)]
    .map((match) => match[1])
    .find((body) => /position:\s*absolute;/.test(body)) ?? '';
  assert.match(counter, /position:\s*absolute;/);
  assert.match(counter, /inset-inline-end:\s*14px;/);
  assert.match(counter, /font-size:\s*0\.75rem;/);
  const unscopedAbsoluteCounters = [...CSS.matchAll(/(?:^|[}\n;])\s*\.post-counter\s*\{([^}]*)\}/g)]
    .filter((match) => /position:\s*absolute\b/.test(match[1]));
  assert.equal(
    unscopedAbsoluteCounters.length,
    0,
    'absolute .post-counter must stay scoped to .composer-input-surface so account/comment counters stay in flow',
  );
  const row = CSS.match(/\.composer-card \.composer-row\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(row, /flex-wrap:\s*wrap;/);
  const submit = CSS.match(/\.composer-card \.composer-submit\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(submit, /margin-inline-start:\s*auto;/);
});

test('UI-13: filter pills stay a wrapped desktop row and become one scrollable chip rail under 56rem', () => {
  const basePills = CSS.match(/\.feed-filter-pills\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(basePills, /flex-wrap:\s*wrap;/);
  assert.match(basePills, /max-width:\s*100%;/);
  const basePill = CSS.match(/\.feed-filter-pill\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(basePill, /min-height:\s*48px;/);
  assert.match(basePill, /white-space:\s*nowrap;/);

  const rail = CSS.match(/@media \(max-width: 55\.99rem\)\s*\{\s*\.feed-filter-pills\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(rail, /flex-wrap:\s*nowrap;/);
  assert.match(rail, /overflow-x:\s*auto;/);
  assert.match(rail, /overscroll-behavior-x:\s*contain;/);
  assert.match(rail, /scroll-snap-type:\s*x proximity;/);
  assert.match(rail, /scrollbar-width:\s*none;/);
  assert.match(rail, /padding:\s*4px 2px;/);
  assert.match(CSS, /\.feed-filter-pills::-webkit-scrollbar\s*\{\s*display:\s*none;\s*\}/);
  assert.match(CSS, /\.feed-filter-pills:focus-visible\s*\{[^}]*outline:\s*2px solid var\(--primary\);/);
  assert.match(CSS, /@media \(max-width: 55\.99rem\)\s*\{[\s\S]*?\.feed-filter-pill\s*\{[^}]*flex:\s*0 0 auto;[^}]*white-space:\s*nowrap;/);
  assert.doesNotMatch(CSS, /@container \(max-width: 20rem\)/, 'old ragged two-column grid must be gone');
  assert.match(HTML, /<div class="feed-filter-pills" id="feed-media-filters" role="group" aria-label="Lọc bài viết" tabindex="0">/);
});

test('UI-14: language switch localizes landmark aria-labels and refreshes loaded media labels', () => {
  for (const [id, key, vi] of [
    ['header-nav-tabs', 'navMainLabel', 'Điều hướng chính'],
    ['messenger-workspace', 'chatWorkspaceLabel', 'Tin nhắn'],
    ['chat-inbox-pane', 'chatInboxPaneLabel', 'Danh sách cuộc trò chuyện'],
  ]) {
    assert.match(HTML, new RegExp(`id="${id}"[^>]*aria-label="${vi}" data-i18n-aria-label="${key}"`));
  }
  assert.match(HTML, /<nav class="header-actions" aria-label="Cài đặt" data-i18n-aria-label="headerActionsLabel">/);
  assert.doesNotMatch(HTML, /Điều hướng chính \/ Main navigation|Cài đặt \/ Settings|Tin nhắn \/ Messenger|Danh sách cuộc trò chuyện \/ Conversations/);

  for (const key of ['navMainLabel', 'headerActionsLabel', 'chatWorkspaceLabel', 'chatInboxPaneLabel']) {
    const hits = APP.match(new RegExp(`^\\s*${key}:`, 'gm')) || [];
    assert.equal(hits.length, 2, `${key} must be defined in both vi and en dictionaries`);
  }
  assert.match(APP, /\bheaderActionsLabel: 'Settings'/);
  assert.match(APP, /\bchatInboxPaneLabel: 'Conversations'/);
  assert.match(APP, /\bnavMainLabel: 'Main navigation'/);
  assert.match(APP, /for \(const node of env\.document\.querySelectorAll\('\[data-i18n-aria-label\]'\)\) \{\s*node\.setAttribute\('aria-label', t\(node\.dataset\.i18nAriaLabel\)\);\s*\}/);
  assert.match(APP, /media\.refreshLanguageLabels\(env\.document\);/);

  assert.match(MEDIA, /function refreshLanguageLabels\(root = env\.document\)/);
  assert.match(MEDIA, /refreshLanguageLabels,/);
  for (const selector of ['.post-image-grid', '.post-image-trigger', 'video.post-video']) {
    assert.ok(MEDIA.includes(selector), `refreshLanguageLabels refreshes ${selector}`);
  }
  for (const key of ['photoSetLabel', 'photoAlt', 'viewPhoto', 'expandImage', 'imageAlt', 'videoAlt']) {
    assert.ok(MEDIA.includes(`t('${key}'`), `refreshLanguageLabels uses ${key}`);
  }
});

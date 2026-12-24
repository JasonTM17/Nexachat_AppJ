/**
 * Regression guards for public-site mobile text reflow fixes:
 * - the landing screenshot strip uses definite card widths so lazy phones do not
 *   collapse into slivers before images load and stay scrollable as a carousel;
 * - delete-account checkbox labels keep the box beside the sentence, never above;
 * - download CTA padding is viewport-capped so 200% text does not break labels
 *   mid-word inside the narrow platform cards.
 */
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const CSS = readFileSync(new URL('../../site/style.css', import.meta.url), 'utf8');

test('landing screenshot strip cards have a definite mobile width and start-aligned snap', () => {
  const mobile = CSS.slice(CSS.indexOf('@media (max-width: 45.99rem)'));
  const block = mobile.match(/\.shots > li\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(block, /flex:\s*0 0 auto;/);
  assert.match(block, /inline-size:\s*min\(13rem,\s*68vw\);/);
  assert.match(block, /scroll-snap-align:\s*start;/);
  assert.match(CSS, /\.shots\s*\{[^}]*scroll-padding-inline:\s*1\.5rem;/);
});

test('delete-account checkbox label stays inline with the sentence on phones', () => {
  const rule = CSS.match(/\.form-field--checkbox \.form-label--checkbox\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(rule, /display:\s*flex;/);
  assert.match(rule, /align-items:\s*flex-start;/);
  assert.doesNotMatch(rule, /flex-wrap:\s*wrap;/);
  const copy = CSS.match(/\.form-field--checkbox \.form-label--checkbox > span\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(copy, /flex:\s*1 1 auto;/);
  assert.match(copy, /min-inline-size:\s*0;/);
});

test('platform-card buttons cap horizontal padding inside narrow viewports', () => {
  const rule = CSS.match(/\.platform-card \.btn\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(rule, /padding-inline:\s*min\(1\.25rem,\s*6vw\);/);
});

test('landing section headings wrap long words at 200% text instead of clipping', () => {
  // At 320px, 200% text and WCAG text spacing (letter-spacing 0.12em), the
  // English "Everything a daily chat app needs" heading overflowed the viewport
  // and body overflow-x:hidden cut it off because a single word could not wrap.
  const rule = CSS.match(/\.section__title\s*\{([^}]*)\}/)?.[1] ?? '';
  assert.match(rule, /text-wrap:\s*balance;/);
  assert.match(rule, /overflow-wrap:\s*anywhere;/);
  const html = readFileSync(new URL('../../site/index.html', import.meta.url), 'utf8');
  assert.match(html, /<h2 id="features-title-en" class="section__title">Everything a daily chat app needs<\/h2>/);
});

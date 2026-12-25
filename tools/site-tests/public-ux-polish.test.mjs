/**
 * Regression tests for the public-site UX polish pass:
 * - skip link on the landing page clears the sticky header and <main> no longer
 *   draws a page-sized focus box;
 * - long legal/account pages expose an in-page contents list, anchored section
 *   headings and same-language cross-links;
 * - 404 switches language in place and offers secondary recovery links;
 * - the invite page explains invalid links and offers Home + Download actions;
 * - the web deletion form shows its two steps, links the phone format hint to
 *   the input and gives the success state a way back home;
 * - the download page presents release-check failures as a notice with Retry.
 */
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const SITE = new URL('../../site/', import.meta.url);
const read = (path) => readFileSync(new URL(path, SITE), 'utf8');
const attr = (tag, name) => tag?.match(new RegExp(`\\s${name}="([^"]*)"`))?.[1];

function pane(html, lang) {
  const start = html.indexOf(`<section id="lang-${lang}"`);
  assert.ok(start >= 0, `missing #lang-${lang}`);
  const end = lang === 'vi'
    ? html.indexOf('<section id="lang-en"', start)
    : html.indexOf('<p class="page-actions">', start);
  assert.ok(end > start, `could not delimit #lang-${lang}`);
  return html.slice(start, end);
}

test('landing skip link keeps the hero below the sticky header and main draws no page-sized focus box', () => {
  const css = read('style.css');
  const homeMain = css.match(/^\.home-main\s*\{([^}]*)\}/m)?.[1] ?? '';
  assert.match(homeMain, /scroll-margin-top:\s*5rem;/);
  assert.match(css, /#main:focus\s*\{\s*outline:\s*none;\s*\}/);
  // Status blocks still receive their visible focus ring.
  assert.match(css, /\[tabindex='-1'\]:focus\s*\{[^}]*outline:\s*2px solid var\(--focus-ring\);/);
});

for (const path of ['privacy.html', 'terms.html', 'delete-account.html']) {
  test(`${path} gives each language pane an in-page contents list with resolvable anchors`, () => {
    const html = read(path);
    const allIds = [...html.matchAll(/\bid="([^"]+)"/g)].map((match) => match[1]);
    assert.equal(new Set(allIds).size, allIds.length, `${path} has duplicate ids`);
    const ids = new Set(allIds);

    for (const lang of ['vi', 'en']) {
      const body = pane(html, lang);
      const tocStart = body.indexOf('<nav class="toc"');
      assert.ok(tocStart >= 0, `${path} ${lang} missing contents nav`);
      const tocEnd = body.indexOf('</nav>', tocStart);
      const toc = body.slice(tocStart, tocEnd);
      assert.match(toc, new RegExp(`aria-label="${lang === 'vi' ? 'Mục lục' : 'Contents'}"`));
      const links = [...toc.matchAll(/<a href="#([^"]+)">([^<]+)<\/a>/g)];
      assert.ok(links.length >= 5, `${path} ${lang} contents list is too short`);

      const headings = new Map(
        [...body.matchAll(/<h2\b[^>]*\bid="([^"]+)"[^>]*>([^<]+)<\/h2>/g)].map((match) => [match[1], match[2]]),
      );
      for (const [, id, label] of links) {
        assert.ok(ids.has(id), `${path} ${lang} broken contents anchor #${id}`);
        assert.match(id, new RegExp(`-${lang}(-|$)`), `${path} #${id} must target the ${lang} pane`);
        assert.doesNotMatch(id, /^lang-/, 'contents anchors must not be language switches');
        const heading = headings.get(id);
        assert.ok(heading, `${path} #${id} must label an h2 heading in the ${lang} pane`);
        assert.ok(
          heading.startsWith(label) || label === heading.replace(/\s*\([^)]*\)$/, ''),
          `${path} ${lang} contents label "${label}" does not match heading "${heading}"`,
        );
      }
    }
  });
}

test('privacy and terms end each language pane with same-language cross-links', () => {
  for (const [path, targets] of [
    ['privacy.html', { vi: ['/terms.html#lang-vi', '/delete-account.html#lang-vi'], en: ['/terms.html#lang-en', '/delete-account.html#lang-en'] }],
    ['terms.html', { vi: ['/privacy.html#lang-vi', '/delete-account.html#lang-vi'], en: ['/privacy.html#lang-en', '/delete-account.html#lang-en'] }],
  ]) {
    const html = read(path);
    for (const lang of ['vi', 'en']) {
      const related = pane(html, lang).match(/<p class="prose-related">([\s\S]*?)<\/p>/);
      assert.ok(related, `${path} ${lang} missing .prose-related`);
      for (const href of targets[lang]) {
        assert.ok(related[1].includes(`href="${href}"`), `${path} ${lang} missing related link ${href}`);
      }
      const other = lang === 'vi' ? 'en' : 'vi';
      assert.equal(related[1].includes(`#lang-${other}"`), false, `${path} ${lang} related links must stay in ${lang}`);
    }
  }
});

test('404 switches language in place and offers secondary recovery links in both languages', () => {
  const html = read('404.html');
  const switcher = html.match(/<nav class="language-switch"[^>]*>([\s\S]*?)<\/nav>/);
  assert.ok(switcher, '404 needs a visible language switch');
  assert.match(switcher[1], /href="#lang-vi" lang="vi">Tiếng Việt<\/a>/);
  assert.match(switcher[1], /href="#lang-en" lang="en">English<\/a>/);
  // The primary Home actions keep their existing no-JS visibility contract.
  assert.match(
    html,
    /<span class="page-actions"><a class="btn" href="\/#lang-vi" lang="vi">Trang chủ<\/a><a class="btn" href="\/#lang-en" lang="en">Home<\/a><\/span>/,
  );
  const secondary = html.match(/<div class="page-actions page-actions--secondary">([\s\S]*?)<\/div>/);
  assert.ok(secondary, '404 needs secondary recovery actions');
  for (const lang of ['vi', 'en']) {
    assert.ok(secondary[1].includes(`href="/download.html#lang-${lang}" lang="${lang}"`), `download ${lang}`);
    assert.ok(secondary[1].includes(`href="/social/#lang-${lang}" lang="${lang}"`), `social ${lang}`);
  }
  assert.match(html, /<p class="lead" lang="vi">[^<]*Liên kết có thể đã cũ hoặc bị nhập sai\.<\/p>/);
  assert.match(html, /<p class="lead" lang="en">[^<]*The link may be out of date or mistyped\.<\/p>/);
});

test('invite page explains invalid links and offers Home and Download actions in both languages', () => {
  const html = read('join/index.html');
  const start = html.indexOf('<div id="invite-invalid"');
  assert.ok(start >= 0);
  const invalid = html.slice(start, html.indexOf('<noscript>', start));
  for (const lang of ['vi', 'en']) {
    assert.ok(invalid.includes(`href="/#lang-${lang}" lang="${lang}"`), `Home ${lang}`);
    assert.ok(invalid.includes(`href="/download.html#lang-${lang}" lang="${lang}"`), `Download ${lang}`);
    assert.match(invalid, new RegExp(`<p class="state-hint" lang="${lang}">[^<]+</p>`));
  }
  assert.equal(invalid.includes('/social/'), false, 'invite recovery links stay out of Social');
  assert.match(html, /<p class="lead" lang="vi">Bạn được mời tham gia một nhóm trên NexaChat\.<\/p>/);
  assert.match(html, /<p class="lead" lang="en">You're invited to join a group on NexaChat\.<\/p>/);
});

test('invite app-fallback replaces the static install hint so only one download prompt is visible', () => {
  const html = read('join/index.html');
  const valid = html.slice(html.indexOf('<div id="invite-valid"'), html.indexOf('<div id="invite-invalid"'));
  assert.match(valid, /<p id="app-fallback"[^>]*\bhidden\b/);
  assert.match(valid, /<p class="install-hint" lang="vi">Chưa cài\? <a href="\/download\.html#lang-vi">/);
  assert.match(valid, /<p class="install-hint" lang="en">Not installed\? <a href="\/download\.html#lang-en">/);
  const css = read('style.css');
  assert.match(
    css,
    /#invite-valid:has\(#app-fallback:not\(\[hidden\]\)\) \.install-hint:not\(#app-fallback\)\s*\{\s*display:\s*none;\s*\}/,
  );
});

test('web deletion form shows both steps, links the phone format hint and offers a way home after success', () => {
  const html = read('delete-account.html');
  const vi = pane(html, 'vi');
  const en = pane(html, 'en');
  const cases = [
    {
      body: vi,
      lang: 'vi',
      step1: /<p class="deletion-step"><span class="deletion-step__count">Bước 1\/2<\/span> Xác minh số điện thoại<\/p>/,
      step2: /<div id="post-send-fields-vi" hidden>\s*<p class="deletion-step"><span class="deletion-step__count">Bước 2\/2<\/span> Nhập mã và xác nhận xóa<\/p>/,
      phoneId: 'deletion-phone-vi',
      described: 'deletion-phone-hint-vi deletion-phone-error-vi',
      hintId: 'deletion-phone-hint-vi',
      home: '<a class="btn btn-secondary" href="/#lang-vi" lang="vi">Trang chủ</a>',
    },
    {
      body: en,
      lang: 'en',
      step1: /<p class="deletion-step"><span class="deletion-step__count">Step 1 of 2<\/span> Verify your phone number<\/p>/,
      step2: /<div id="post-send-fields" hidden>\s*<p class="deletion-step"><span class="deletion-step__count">Step 2 of 2<\/span> Enter the code and confirm deletion<\/p>/,
      phoneId: 'deletion-phone',
      described: 'deletion-phone-hint deletion-phone-error',
      hintId: 'deletion-phone-hint',
      home: '<a class="btn btn-secondary" href="/#lang-en" lang="en">Home</a>',
    },
  ];
  for (const entry of cases) {
    assert.match(entry.body, entry.step1, `${entry.lang} step 1`);
    assert.match(entry.body, entry.step2, `${entry.lang} step 2 inside the hidden post-send block`);
    const phoneTag = entry.body.match(new RegExp(`<input[^>]*\\bid="${entry.phoneId}"[^>]*>`))?.[0];
    assert.ok(phoneTag, `${entry.lang} phone input`);
    assert.equal(attr(phoneTag, 'aria-describedby'), entry.described);
    assert.ok(entry.body.includes(`id="${entry.hintId}"`), `${entry.lang} hint id`);
    const success = entry.lang === 'vi'
      ? entry.body.slice(entry.body.indexOf('id="web-deletion-success-vi"'), entry.body.indexOf('id="web-deletion-success-vi"') + 400)
      : entry.body.slice(entry.body.indexOf('id="web-deletion-success"'), entry.body.indexOf('id="web-deletion-success"') + 400);
    assert.ok(success.includes(entry.home), `${entry.lang} success state needs a Home action`);
  }
});

test('download page renders release-check failures as a notice with a localized Retry button', () => {
  const html = read('download.html');
  for (const [lang, retryLabel] of [['vi', 'Thử lại'], ['en', 'Retry']]) {
    const section = html.split(`<section id="lang-${lang}"`)[1].split('</section>')[0];
    assert.ok(section.length > 0, lang);
    const notice = section.match(new RegExp(`<div class="download-status" data-download-status="${lang}" hidden>([\\s\\S]*?)</div>`));
    assert.ok(notice, `${lang} missing download status notice`);
    assert.match(notice[1], new RegExp(`<p class="download-status__text" data-download-status-text="${lang}" role="status">[^<]+</p>`));
    assert.match(notice[1], new RegExp(`<button class="btn btn-secondary" type="button" data-download-retry="${lang}">${retryLabel}</button>`));
    assert.equal(section.includes('class="install-hint" data-download-status'), false, 'old bare hint status removed');
  }
  const css = read('style.css');
  assert.match(css, /\.prose \.download-status\s*\{[^}]*display:\s*flex;/);
  assert.match(css, /\.prose \.download-status__text\s*\{[^}]*margin:\s*0;/);
});

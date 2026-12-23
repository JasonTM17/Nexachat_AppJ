import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

function page(path) {
  return readFileSync(new URL('../../site/' + path, import.meta.url), 'utf8');
}

test('Admin CSP limits connections to the site and the configured production API', () => {
  const deployments = [
    [JSON.parse(page('vercel.json')), '/admin(.*)'],
    [JSON.parse(readFileSync(new URL('../../admin-web/vercel.json', import.meta.url), 'utf8')), '/(.*)']
  ];
  for (const [config, route] of deployments) {
    const headers = config.headers.find(entry => entry.source === route)?.headers;
    const policy = headers?.find(header => header.key.toLowerCase() === 'content-security-policy')?.value;
    assert.ok(policy, route + ' must set a CSP');
    const directives = policy.split(';').map(value => value.trim().split(/\s+/));
    assert.deepEqual(directives.filter(([name]) => name === 'connect-src'), [
      ['connect-src', "'self'", 'https://api.nexachat.io.vn']
    ]);
  }
});

function openingTags(html, element) {
  return html.match(new RegExp('<' + element + '\\b[^>]*>', 'g')) ?? [];
}

function attr(tag, name) {
  return tag?.match(new RegExp('\\s' + name + '="([^"]*)"'))?.[1];
}

function skipLinks(html) {
  return openingTags(html, 'a').filter(tag => attr(tag, 'class')?.split(/\s+/).includes('skip-link'));
}

for (const path of ['download.html', 'privacy.html', 'terms.html', 'delete-account.html']) {
  test(path + ' provides a focusable skip target in each language pane', () => {
    const html = page(path);
    for (const language of ['vi', 'en']) {
      const link = skipLinks(html).find(tag => attr(tag, 'lang') === language);
      assert.equal(attr(link, 'href'), '#lang-' + language);
      const section = openingTags(html, 'section').find(tag => attr(tag, 'id') === 'lang-' + language);
      assert.equal(attr(section, 'tabindex'), '-1');
    }
  });
}

for (const path of ['join/index.html', '404.html']) {
  test(path + ' makes the shared main landmark a skip target', () => {
    const html = page(path);
    assert.equal(attr(skipLinks(html)[0], 'href'), '#main');
    const main = openingTags(html, 'main').find(tag => attr(tag, 'id') === 'main');
    assert.equal(attr(main, 'tabindex'), '-1');
  });
}

test('home preserves the visible locale labels and makes both image galleries keyboard reachable', () => {
  const html = page('index.html');
  for (const [language, visibleLabel] of [['vi', 'VI'], ['en', 'EN']]) {
    const link = openingTags(html, 'a').find(tag =>
      attr(tag, 'class') === 'home-lang' && attr(tag, 'lang') === language);
    assert.match(attr(link, 'aria-label'), new RegExp('^' + visibleLabel + '\\b'));
    const gallery = openingTags(html, 'ul').find(tag =>
      attr(tag, 'class') === 'shots' && attr(tag, 'aria-labelledby') === 'shots-title-' + language);
    assert.equal(attr(gallery, 'tabindex'), '0');
  }
});

test('the APK download link uses its visible label as its accessible name', () => {
  const links = openingTags(page('download.html'), 'a').filter(tag => attr(tag, 'data-release-link') === 'apk');
  assert.equal(links.length, 2);
  for (const link of links) {
    assert.equal(attr(link, 'aria-label'), undefined);
  }
});

test('skip-link language targets hide their programmatic outline on focus', () => {
  const css = page('style.css');
  assert.match(css, /\.language-section:focus\b[^}]*outline:\s*none\s*;/);
});

test('all public HTML footers use locale-aware Social links consistently', () => {
  for (const path of ['index.html', 'download.html', 'privacy.html', 'terms.html', 'delete-account.html', '404.html', 'join/index.html']) {
    const html = page(path);
    const footerMatch = html.match(/<footer\b[^>]*>([\s\S]*?)<\/footer>/);
    assert.ok(footerMatch, `${path} missing footer`);
    const viSocial = footerMatch[1].match(/<a\b([^>]*)>([^<]+)<\/a>/g)?.filter(link => /\slang="vi"/.test(link) && /href="\/social\//.test(link)) ?? [];
    assert.ok(viSocial.length > 0, `${path} missing vi Social footer link`);
    for (const link of viSocial) {
      assert.match(link, />Social<\/a>$/, `${path} vi footer link should use consistent Social label`);
      assert.match(link, /href="\/social\/(#lang-vi)?"/, `${path} vi footer link should target default VI Social`);
    }
    const enSocial = openingTags(footerMatch[1], 'a').filter(tag => attr(tag, 'href')?.startsWith('/social/'));
    assert.ok(enSocial.some(tag => attr(tag, 'href') === '/social/#lang-en' && attr(tag, 'lang') === 'en'), `${path} missing /social/#lang-en en link`);
  }
});

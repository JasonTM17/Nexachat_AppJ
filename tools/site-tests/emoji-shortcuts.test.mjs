import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import {
  emojiShortcuts,
  expandShortcuts,
  findShortcut,
  isShortcutBoundaryAfter,
  isShortcutBoundaryBefore,
  matchShortcutAtCaret,
} from '../../site/social/chat/domain/emoji-shortcuts.js';
import { translate } from '../../site/social/chat/ui/labels.js';

function hasLoneSurrogate(text) {
  for (let i = 0; i < text.length; i += 1) {
    const code = text.charCodeAt(i);
    if (code >= 0xd800 && code <= 0xdbff) {
      const next = text.charCodeAt(i + 1);
      if (next >= 0xdc00 && next <= 0xdfff) {
        i += 1;
        continue;
      }
      return true;
    }
    if (code >= 0xdc00 && code <= 0xdfff) return true;
  }
  return false;
}

test('emoji shortcut catalog is curated, unique, longest-first and valid unicode', () => {
  assert.ok(Array.isArray(emojiShortcuts));
  assert.ok(Object.isFrozen(emojiShortcuts));
  const expected = [
    [':))', '😂'],
    [':((', '😭'],
    [':)', '😊'],
    ['=)', '😊'],
    [':D', '😄'],
    [':>', '😆'],
    [';)', '😉'],
    [':(', '😢'],
    [':P', '😛'],
    [':o', '😮'],
    ['<3', '❤️'],
    [':3', '😗'],
    [':/', '😕'],
  ];
  assert.equal(emojiShortcuts.length, expected.length);
  assert.deepEqual(emojiShortcuts.map((entry) => [entry.shortcut, entry.emoji]), expected);
  const lowerKeys = new Set();
  let previousLength = Infinity;
  for (const entry of emojiShortcuts) {
    assert.ok(Object.isFrozen(entry));
    assert.ok(entry.shortcut.length <= previousLength, `${entry.shortcut} must stay longest-first`);
    previousLength = entry.shortcut.length;
    assert.equal(lowerKeys.has(entry.shortcut.toLowerCase()), false, `duplicate shortcut ${entry.shortcut}`);
    lowerKeys.add(entry.shortcut.toLowerCase());
    assert.match(entry.shortcut, /^[\x21-\x7e]+$/, 'shortcuts stay printable ASCII');
    assert.match(entry.emoji, /\p{Extended_Pictographic}/u);
    assert.equal(/\s/.test(entry.emoji), false);
    assert.equal(hasLoneSurrogate(entry.emoji), false, `valid unicode sequence for ${entry.shortcut}`);
  }
  // The two screenshot shortcuts and the classic Zalo set are present.
  assert.deepEqual(findShortcut(':>'), { shortcut: ':>', emoji: '😆' });
  assert.deepEqual(findShortcut(':)'), { shortcut: ':)', emoji: '😊' });
  assert.deepEqual(findShortcut('=)'), { shortcut: '=)', emoji: '😊' });
  assert.deepEqual(findShortcut('<3'), { shortcut: '<3', emoji: '❤️' });
  assert.deepEqual(findShortcut(';)'), { shortcut: ';)', emoji: '😉' });
  // Letter shortcuts are case-insensitive and resolve to their canonical entry.
  for (const [typed, canonical, emoji] of [
    [':d', ':D', '😄'],
    [':D', ':D', '😄'],
    [':p', ':P', '😛'],
    [':P', ':P', '😛'],
    [':O', ':o', '😮'],
    [':o', ':o', '😮'],
  ]) {
    assert.deepEqual(findShortcut(typed), { shortcut: canonical, emoji });
  }
  assert.equal(findShortcut(':'), null);
  assert.equal(findShortcut(':-)'), null);
  assert.equal(findShortcut(''), null);
  assert.equal(findShortcut(null), null);
  assert.equal(findShortcut(42), null);
});

test('boundary helpers accept whitespace and punctuation but reject word characters', () => {
  for (const char of [undefined, '', ' ', '\t', '\n', '\u00a0']) {
    assert.equal(isShortcutBoundaryBefore(char), true, `before ${JSON.stringify(char)}`);
  }
  for (const char of ['a', 'Z', '0', 'á', ')', ':', '/']) {
    assert.equal(isShortcutBoundaryBefore(char), false, `before ${JSON.stringify(char)}`);
  }
  for (const char of [undefined, '', ' ', '\n', '.', ',', '!', '?', ')', ':', '"', '…', '>', '=', '+', '_', '😊']) {
    assert.equal(isShortcutBoundaryAfter(char), true, `after ${JSON.stringify(char)}`);
  }
  for (const char of ['a', 'Z', '0', 'á', 'ư']) {
    assert.equal(isShortcutBoundaryAfter(char), false, `after ${JSON.stringify(char)}`);
  }
});

test('matchShortcutAtCaret returns the exact token ending at the caret', () => {
  assert.deepEqual(matchShortcutAtCaret(':>', 2), {
    start: 0, end: 2, shortcut: ':>', emoji: '😆', token: ':>',
  });
  assert.deepEqual(matchShortcutAtCaret(':)', 2), {
    start: 0, end: 2, shortcut: ':)', emoji: '😊', token: ':)',
  });
  assert.deepEqual(matchShortcutAtCaret('Xin chào :)', 11), {
    start: 9, end: 11, shortcut: ':)', emoji: '😊', token: ':)',
  });
  assert.deepEqual(matchShortcutAtCaret('dòng 1\n:D', 9), {
    start: 7, end: 9, shortcut: ':D', emoji: '😄', token: ':D',
  });
  assert.deepEqual(matchShortcutAtCaret('  :d', 4), {
    start: 2, end: 4, shortcut: ':D', emoji: '😄', token: ':d',
  });
  assert.deepEqual(matchShortcutAtCaret('hi :P', 5), {
    start: 3, end: 5, shortcut: ':P', emoji: '😛', token: ':P',
  });
  assert.deepEqual(matchShortcutAtCaret('hi :O', 5), {
    start: 3, end: 5, shortcut: ':o', emoji: '😮', token: ':O',
  });
  // Caret defaults to the end of the text.
  assert.equal(matchShortcutAtCaret('wow <3')?.emoji, '❤️');
  // A token that is complete before an existing space still matches at its own caret.
  assert.equal(matchShortcutAtCaret('hi :) there', 5)?.emoji, '😊');
  assert.equal(matchShortcutAtCaret('hi :) there', 6), null, 'the caret after the space is not on the token');
});

test('matchShortcutAtCaret uses the longest shortcut and never splits a longer one', () => {
  assert.deepEqual(matchShortcutAtCaret(':))', 3), {
    start: 0, end: 3, shortcut: ':))', emoji: '😂', token: ':))',
  });
  assert.deepEqual(matchShortcutAtCaret(':((', 3), {
    start: 0, end: 3, shortcut: ':((', emoji: '😭', token: ':((',
  });
  assert.deepEqual(matchShortcutAtCaret('cười :))', 8), {
    start: 5, end: 8, shortcut: ':))', emoji: '😂', token: ':))',
  });
  assert.deepEqual(matchShortcutAtCaret('khóc :((', 8), {
    start: 5, end: 8, shortcut: ':((', emoji: '😭', token: ':((',
  });
  // Four closing parens have no shortcut ending at the caret.
  assert.equal(matchShortcutAtCaret(':)))', 4), null);
  // Repeated colons without whitespace only match at a valid start boundary.
  assert.equal(matchShortcutAtCaret(':):)', 4), null);
  // Mid-token carets are not suggestions.
  assert.equal(matchShortcutAtCaret(':D', 1), null);
  assert.equal(matchShortcutAtCaret(':Dabc', 2), null, 'letters after the token reject the boundary');
  assert.equal(matchShortcutAtCaret(':D!', 2)?.emoji, '😄', 'punctuation after the token is a boundary');
});

test('matchShortcutAtCaret leaves words, URLs, times and emails untouched', () => {
  const untouched = [
    ['a:)', 3],
    ['vui:))', 6],
    ['x:>y', 3],
    ['(:)', 3],
    ['":)"', 3],
    ['http://', 7],
    ['https://', 8],
    ['https://a.com', 13],
    ['https://a.com/:)', 16],
    ['http://a.com/:(', 15],
    ['www.a.com/:D', 13],
    ['10:30', 5],
    ['10:3', 4],
    ['10 :30', 6],
    ['0:3', 3],
    ['an.d:3@x.com', 6],
    ['a:)@x.com', 2],
    ['www.a.com/:D', 12],
  ];
  for (const [text, caret] of untouched) {
    assert.equal(matchShortcutAtCaret(text, caret), null, `${text} @ ${caret} must not match`);
  }
  assert.equal(matchShortcutAtCaret('https://a.com nhé :)', 20)?.emoji, '😊');
  assert.equal(matchShortcutAtCaret('gửi a@b.com <3', 14)?.emoji, '❤️');
  // Invalid carets and inputs never throw.
  assert.equal(matchShortcutAtCaret(':)', -1), null);
  assert.equal(matchShortcutAtCaret(':)', 0), null);
  assert.equal(matchShortcutAtCaret(':)', Number.NaN)?.emoji, '😊');
  assert.equal(matchShortcutAtCaret(':)', 999)?.emoji, '😊');
  assert.equal(matchShortcutAtCaret('', 0), null);
  assert.equal(matchShortcutAtCaret(null, 0), null);
  assert.equal(matchShortcutAtCaret(undefined), null);
});

test('matchShortcutAtCaret supports one trailing delimiter for Zalo-style auto conversion', () => {
  assert.deepEqual(matchShortcutAtCaret('Hi :) ', 6, { trailingDelimiter: true }), {
    start: 3, end: 5, shortcut: ':)', emoji: '😊', token: ':)', delimiter: ' ',
  });
  assert.deepEqual(matchShortcutAtCaret('Hi :)) ', 7, { trailingDelimiter: true }), {
    start: 3, end: 6, shortcut: ':))', emoji: '😂', token: ':))', delimiter: ' ',
  });
  assert.deepEqual(matchShortcutAtCaret('Hi :)\n', 6, { trailingDelimiter: true }), {
    start: 3, end: 5, shortcut: ':)', emoji: '😊', token: ':)', delimiter: '\n',
  });
  // Without the delimiter option the caret sits after a space, not on a token.
  assert.equal(matchShortcutAtCaret('Hi :) ', 6), null);
  // Two trailing spaces: the single consumed delimiter is not directly after the token.
  assert.equal(matchShortcutAtCaret('Hi :)  ', 7, { trailingDelimiter: true }), null);
  // A trailing delimiter does not bypass start boundaries or URLs.
  assert.equal(matchShortcutAtCaret('a:) ', 4, { trailingDelimiter: true }), null);
  assert.equal(matchShortcutAtCaret('https://a.com/:) ', 17, { trailingDelimiter: true }), null);
  assert.equal(matchShortcutAtCaret('10 :) ', 6, { trailingDelimiter: true })?.start, 3);
});

test('expandShortcuts replaces every standalone shortcut with the longest match', () => {
  assert.equal(
    expandShortcuts('Hi :) :D :)) :(( <3 ;) :P :o :3 :/ =) :> :('),
    'Hi 😊 😄 😂 😭 ❤️ 😉 😛 😮 😗 😕 😊 😆 😢',
  );
  // Longest match: :)) is one emoji, never smile followed by a stray paren.
  assert.equal(expandShortcuts(':))'), '😂');
  assert.equal(expandShortcuts(':(( hello'), '😭 hello');
  assert.equal(expandShortcuts(':)))'), '😂)', 'an extra paren stays after the longest match');
  assert.equal(expandShortcuts(':((('), '😭(');
  // Case variants keep the same emoji.
  assert.equal(expandShortcuts(':d :p :O :o'), '😄 😛 😮 😮');
  assert.equal(expandShortcuts('=d =p'), '=d =p');
  // Multiple lines, punctuation around shortcuts and emoji already present.
  assert.equal(expandShortcuts('Dòng 1 :)\nDòng 2 :D!'), 'Dòng 1 😊\nDòng 2 😄!');
  assert.equal(expandShortcuts('Vui quá :)), đi thôi :D.'), 'Vui quá 😂, đi thôi 😄.');
  assert.equal(expandShortcuts('Ok :) :( ;)'), 'Ok 😊 😢 😉');
  assert.equal(expandShortcuts('😊 :) <3'), '😊 😊 ❤️');
  assert.equal(expandShortcuts(':)<3'), '😊<3', 'a shortcut directly before another token does not start the second');
  assert.equal(expandShortcuts(':):)'), '😊:)', 'a shortcut needs whitespace or text start before it');
  assert.equal(expandShortcuts('😊 :)'), '😊 😊');
  assert.equal(expandShortcuts(':)\t:D\n:P'), '😊\t😄\n😛');
  // Idempotent: expanded text contains no shortcuts left to expand.
  const once = expandShortcuts('Hi :) :)) :d <3 :/');
  assert.equal(once, 'Hi 😊 😂 😄 ❤️ 😕');
  assert.equal(expandShortcuts(once), once);
  // Empty and non-string inputs are safe.
  assert.equal(expandShortcuts(''), '');
  assert.equal(expandShortcuts(null), '');
  assert.equal(expandShortcuts(undefined), '');
  assert.equal(expandShortcuts(123), '');
  assert.equal(hasLoneSurrogate(expandShortcuts('👨‍👩‍👧‍👦 <3 :)')), false);
  assert.equal(expandShortcuts('👨‍👩‍👧‍👦 <3 :)'), '👨‍👩‍👧‍👦 ❤️ 😊');
});

test('expandShortcuts keeps URLs, clock times, emails, words and wire tokens intact', () => {
  const untouched = [
    'https://a.com',
    'http://a.com/path?x=1&y=2',
    'https://a.com/:)',
    'http://a.com/:D',
    'www.example.com/:(',
    'http://',
    'https://',
    '10:30',
    '10 :30',
    '0:3',
    '1:2:3',
    'a:)',
    'vui quá:))',
    'x:>y',
    '(:)',
    '":)"',
    ':)abc',
    'hello :)world',
    'an.d:3@x.com',
    'a:)@x.com',
    'nexachat:sticker:v1 gc-capybara/love',
    'nexachat:location:v1 10.5,106.7',
    'nexachat:contact:v1 user-1',
  ];
  for (const text of untouched) {
    assert.equal(expandShortcuts(text), text, `${text} must stay unchanged`);
  }
  assert.equal(expandShortcuts('Xem https://a.com nhé :)'), 'Xem https://a.com nhé 😊');
  assert.equal(expandShortcuts('Lúc 10:30 :D'), 'Lúc 10:30 😄');
  assert.equal(expandShortcuts('Lúc 10 :30 :P'), 'Lúc 10 :30 😛');
  assert.equal(expandShortcuts('gửi a@b.com <3'), 'gửi a@b.com ❤️');
});

test('expandShortcuts never leaves lone surrogates when surrounding text has emoji', () => {
  const samples = [
    '😀 :)',
    '👨‍👩‍👧‍👦 :))',
    '🇻🇳 :D',
    '❤️ <3 :(',
    ':)>',
    '1️⃣ :)',
  ];
  for (const sample of samples) {
    const result = expandShortcuts(sample);
    assert.equal(hasLoneSurrogate(result), false, `lone surrogate in ${JSON.stringify(result)}`);
  }
  assert.equal(expandShortcuts('😀 :)'), '😀 😊');
  assert.equal(expandShortcuts(':)>'), '😊>');
});

test('shortcut suggestion bar is wired in the social shell with accessible, touch-sized, theme-aware styles', () => {
  const html = readFileSync(new URL('../../site/social/index.html', import.meta.url), 'utf8');
  const css = readFileSync(new URL('../../site/social/styles/emoji-shortcuts.css', import.meta.url), 'utf8');
  const editor = readFileSync(new URL('../../site/social/chat/compose/editor.js', import.meta.url), 'utf8');
  const chat = readFileSync(new URL('../../site/social/social-chat.js', import.meta.url), 'utf8');
  const appSource = readFileSync(new URL('../../site/social/social-app.js', import.meta.url), 'utf8');
  // Chat (and its emoji shortcuts) is a lazy feature bundle, so it must not
  // block the signed-out shell with a modulepreload.
  assert.doesNotMatch(html, /<link rel="modulepreload" href="(?:\/social\/v\/[0-9a-f]+)?\/social\/chat\/domain\/emoji-shortcuts\.js">/);
  assert.match(chat, /from '\.\/chat\/compose\/editor\.js'/);
  assert.match(editor, /from '\.\.\/domain\/emoji-shortcuts\.js'/);
  // Feature stylesheets are injected at their original cascade anchors instead
  // of blocking the signed-out shell.
  assert.doesNotMatch(html, /<link rel="stylesheet" href="(?:\/social\/v\/[0-9a-f]+)?\/social\/styles\/emoji-shortcuts\.css">/);
  assert.match(appSource, /\['\/social\/styles\/emoji-picker\.css', '\/social\/styles\/media\.css'\]/);
  assert.match(appSource, /\['\/social\/styles\/emoji-shortcuts\.css', '\/social\/styles\/media\.css'\]/);
  const pickerIndex = appSource.indexOf('/social/styles/emoji-picker.css');
  const shortcutCssIndex = appSource.indexOf('/social/styles/emoji-shortcuts.css');
  assert.ok(pickerIndex > 0 && pickerIndex < shortcutCssIndex);

  assert.match(css, /\.chat-composer-form\s*\{\s*position:\s*relative;\s*\}/);
  assert.match(css, /\.chat-emoji-suggestion\[hidden\]\s*\{\s*display:\s*none;\s*\}/);
  assert.match(css, /\.chat-emoji-suggestion-chip\s*\{[^}]*min-height:\s*44px;/);
  assert.match(css, /\.chat-emoji-suggestion-chip:focus-visible\s*\{[^}]*outline:\s*2px solid var\(--primary\);/);
  assert.match(css, /@media \(prefers-reduced-motion: reduce\)/);
  for (const token of ['--surface', '--ink', '--muted', '--hairline', '--primary']) {
    assert.ok(css.includes(`var(${token})`), `stylesheet should use ${token} for light/dark theming`);
  }
  assert.ok(!/url\(/.test(css), 'the stylesheet must not load external assets');

  assert.match(editor, /setAttribute\('role', 'status'\)/);
  assert.match(editor, /setAttribute\('aria-live', 'polite'\)/);
  assert.match(editor, /setAttribute\('aria-keyshortcuts', 'Tab'\)/);
  assert.match(editor, /tr\('emojiShortcutInsert', \{ emoji: match\.emoji, shortcut: typed \}\)/);

  assert.equal(translate('vi', 'emojiShortcutInsert', { emoji: '😊', shortcut: ':)' }), 'Chèn 😊 cho :)');
  assert.equal(translate('en', 'emojiShortcutInsert', { emoji: '😊', shortcut: ':)' }), 'Insert 😊 for :)');
  assert.equal(translate('vi', 'emojiShortcutInsert', { emoji: '😂', shortcut: ':))' }), 'Chèn 😂 cho :))');
  assert.equal(translate('en', 'emojiShortcutInsert', { emoji: '😂', shortcut: ':))' }), 'Insert 😂 for :))');
});

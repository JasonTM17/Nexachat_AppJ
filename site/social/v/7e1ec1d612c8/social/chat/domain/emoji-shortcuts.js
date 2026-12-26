// Zalo-style emoji text shortcuts for the web chat composer.
// Pure data and string helpers: no DOM access, safe to import from any layer.
//
// Curated map, ordered longest first so :)) wins over :) and :(( wins over :(:
//
//   :))  -> 😂  laugh out loud
//   :((  -> 😭  loudly crying
//   :)   -> 😊  smile (the everyday Zalo shortcut)
//   =)   -> 😊  ASCII smile
//   :D   -> 😄  big grin (typed :d too)
//   :>   -> 😆  Zalo grin
//   ;)   -> 😉  wink
//   :(   -> 😢  sad
//   :P   -> 😛  tongue (typed :p too)
//   :o   -> 😮  surprised (typed :O too)
//   <3   -> ❤️  heart
//   :3   -> 😗  kissy face
//   :/   -> 😕  confused
//
// :' (the apostrophe cry variant) is intentionally left out because :(( already
// owns the crying emoji and two spellings for one glyph make suggestions noisy.
//
// Boundary contract (keeps URLs, clock times, emails and words intact):
// - A shortcut starts at the beginning of the text or right after whitespace.
// - A shortcut ends at the end of the text or right before whitespace or a
//   punctuation/symbol character (for example , . ! ? ) or a newline).
// - ASCII letters match case-insensitively (:D/:d, :P/:p, :o/:O).
// - The longest matching shortcut wins.

const SHORTCUT_ROWS = [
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

// Longest first: Array#sort is stable, so equal lengths keep the curated order.
export const emojiShortcuts = Object.freeze(
  SHORTCUT_ROWS
    .map(([shortcut, emoji]) => Object.freeze({ shortcut, emoji }))
    .sort((a, b) => b.shortcut.length - a.shortcut.length),
);

const SHORTCUT_BY_KEY = new Map(
  emojiShortcuts.map((entry) => [entry.shortcut.toLowerCase(), entry]),
);

const WHITESPACE = /^\s$/;
const BOUNDARY_AFTER = /^[\s\p{P}\p{S}]$/u;

export function isShortcutBoundaryAfter(char) {
  return char === undefined || char === '' || BOUNDARY_AFTER.test(char);
}

export function isShortcutBoundaryBefore(char) {
  return char === undefined || char === '' || WHITESPACE.test(char);
}

// Canonical entry ({ shortcut, emoji }) for a typed token, or null.
// ASCII letters are matched case-insensitively; :d resolves to :D.
export function findShortcut(token) {
  if (typeof token !== 'string' || !token) return null;
  return SHORTCUT_BY_KEY.get(token.toLowerCase()) || null;
}

// Match an exact shortcut token ending at `caret`.
// Returns { start, end, shortcut, emoji, token } or null.
// - `end` is always the exact token end (never includes a delimiter).
// - `token` is the text the user actually typed (for example :d).
// - With { trailingDelimiter: true }, one whitespace character right before
//   the caret is treated as a typed delimiter; the token still ends at `end`
//   and the consumed delimiter is returned as `delimiter`. This powers the
//   Zalo-style auto-convert when typing ":) ".
export function matchShortcutAtCaret(text, caret = text?.length, options = {}) {
  if (typeof text !== 'string' || !text) return null;
  const trailingDelimiter = Boolean(options?.trailingDelimiter);
  let end = typeof caret === 'number' && Number.isFinite(caret) ? Math.trunc(caret) : text.length;
  end = Math.max(0, Math.min(end, text.length));
  let delimiter = '';
  if (trailingDelimiter && end > 0 && WHITESPACE.test(text[end - 1])) {
    delimiter = text[end - 1];
    end -= 1;
  }
  if (end <= 0) return null;
  // The character right after the candidate token must be a valid boundary.
  // This keeps mid-token carets (":Dabc" after ":D") from offering a match.
  if (end < text.length && !isShortcutBoundaryAfter(text[end])) return null;
  for (const entry of emojiShortcuts) {
    const { shortcut, emoji } = entry;
    const start = end - shortcut.length;
    if (start < 0) continue;
    const token = text.slice(start, end);
    if (token.length !== shortcut.length) continue;
    if (token.toLowerCase() !== shortcut.toLowerCase()) continue;
    if (!isShortcutBoundaryBefore(text[start - 1])) continue;
    const match = { start, end, shortcut, emoji, token };
    if (delimiter) match.delimiter = delimiter;
    return match;
  }
  return null;
}

// Replace every standalone shortcut in a message string. Surrounding text,
// punctuation, newlines and structured tokens without boundaries are preserved.
// Longer shortcuts win, so ":))" becomes one laughing emoji, never smile + ")".
export function expandShortcuts(text) {
  if (typeof text !== 'string' || !text) return typeof text === 'string' ? text : '';
  let output = '';
  let index = 0;
  while (index < text.length) {
    if (isShortcutBoundaryBefore(text[index - 1])) {
      let matched = null;
      for (const entry of emojiShortcuts) {
        const end = index + entry.shortcut.length;
        if (end > text.length) continue;
        const token = text.slice(index, end);
        if (token.toLowerCase() !== entry.shortcut.toLowerCase()) continue;
        if (end < text.length && !isShortcutBoundaryAfter(text[end])) continue;
        matched = { ...entry, end };
        break;
      }
      if (matched) {
        output += matched.emoji;
        index = matched.end;
        continue;
      }
    }
    output += text[index];
    index += 1;
  }
  return output;
}

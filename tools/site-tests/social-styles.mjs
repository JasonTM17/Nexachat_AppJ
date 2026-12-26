import { readFileSync } from 'node:fs';
import { logicalAssetPath } from './social-assets.mjs';

// The Social shell links core CSS in index.html; chat and Shorts stylesheets
// are injected on demand by social-app.js at their original cascade anchors.
// Rebuild the full /social stylesheet order so selector tests see that cascade.
// index.html references the content-hashed /social/v/<hash>/ tree, so hrefs
// are normalized back to paths relative to site/social/ before matching.
const LAZY_FEATURE_STYLES = [
  ['styles/shorts.css', 'styles/feed.css'],
  ['styles/thread.css', 'styles/compact.css'],
  ['styles/emoji-picker.css', 'styles/media.css'],
  ['styles/emoji-shortcuts.css', 'styles/media.css'],
  ['styles/groups.css', 'home.css'],
  ['group-info.css', 'home.css'],
  ['group-call.css', 'home.css'],
  ['chat-settings.css', null],
];

export function socialStyles() {
  const root = new URL('../../site/social/', import.meta.url);
  const html = readFileSync(new URL('index.html', root), 'utf8');
  const order = [...html.matchAll(/<link rel="stylesheet" href="([^"]+)">/g)]
    .map(([, href]) => logicalAssetPath(href))
    .filter((href) => href.startsWith('/social/'))
    .map((href) => href.slice('/social/'.length));
  for (const [path, anchor] of LAZY_FEATURE_STYLES) {
    if (order.includes(path)) continue;
    const anchorIndex = anchor ? order.indexOf(anchor) : -1;
    if (anchorIndex > 0) {
      // Group-info/group-call follow the home sheet, matching the old head order.
      let insertAt = anchorIndex;
      if (path.startsWith('group-')) {
        insertAt = anchorIndex + 1;
        while (insertAt < order.length && order[insertAt].startsWith('group-')) insertAt += 1;
      }
      order.splice(insertAt, 0, path);
    } else {
      order.push(path);
    }
  }
  return order.map((path) => readFileSync(new URL(path, root), 'utf8')).join('\n');
}

export { LAZY_FEATURE_STYLES };

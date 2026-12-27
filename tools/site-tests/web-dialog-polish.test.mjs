import assert from 'node:assert/strict';
import test from 'node:test';
import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

const SHORTS_CSS = readFileSync(new URL('../../site/social/styles/shorts.css', import.meta.url), 'utf8');
const GROUPS_CSS = readFileSync(new URL('../../site/social/styles/groups.css', import.meta.url), 'utf8');
const SOCIAL_DIR = fileURLToPath(new URL('../../site/social', import.meta.url));

function block(css, start) {
  const open = css.indexOf('{', start);
  assert.ok(open !== -1, `missing { after ${css.slice(start, start + 40)}`);
  let depth = 0;
  for (let i = open; i < css.length; i += 1) {
    if (css[i] === '{') depth += 1;
    else if (css[i] === '}') {
      depth -= 1;
      if (depth === 0) return css.slice(open + 1, i);
    }
  }
  assert.fail('unbalanced braces');
}

function rule(css, selector) {
  const index = css.indexOf(selector);
  assert.notEqual(index, -1, `missing rule ${selector}`);
  return block(css, index);
}

test('narrow shorts toolbar lets enlarged feed tabs wrap inside the dialog instead of clipping', () => {
  const narrowIndex = SHORTS_CSS.indexOf('@media (max-width: 410px)');
  assert.notEqual(narrowIndex, -1, 'missing narrow shorts toolbar media query');
  const narrow = block(SHORTS_CSS, narrowIndex);
  const tabs = rule(narrow, '.shorts-feed-tabs');
  assert.match(tabs, /flex:\s*1 0 100%;/);
  assert.match(tabs, /flex-wrap:\s*wrap;/);
  assert.match(tabs, /max-inline-size:\s*100%;/);
  assert.match(tabs, /min-inline-size:\s*0;/);
  const tab = rule(narrow, '.shorts-feed-tabs .shorts-feed-tab');
  assert.match(tab, /flex:\s*1 1 auto;/);
  assert.match(tab, /min-inline-size:\s*0;/);
  assert.match(tab, /text-align:\s*center;/);
  // The toolbar itself must still allow the full-width tab row to drop below
  // the brand/close row once the tabs no longer fit on one line.
  assert.match(rule(SHORTS_CSS, '.shorts-toolbar'), /flex-wrap:\s*wrap;/);
  // The base tabs keep their intrinsic inline-flex pill on wide screens.
  assert.match(rule(SHORTS_CSS, '.shorts-feed-tabs'), /display:\s*inline-flex;/);
});

test('inbox quick actions wrap instead of clipping New group / Friends at 200% text', () => {
  const people = rule(GROUPS_CSS, '.chat-people-actions {');
  assert.match(people, /display:\s*flex;/);
  assert.match(people, /flex-wrap:\s*wrap;/);
  const buttonIndex = GROUPS_CSS.indexOf('.chat-people-actions .button {');
  assert.notEqual(buttonIndex, -1, 'missing standalone .chat-people-actions .button rule');
  const button = block(GROUPS_CSS, buttonIndex);
  // Auto basis + wrapping lets the row stack the pills when enlarged labels no
  // longer fit side by side; min-width: 0 / max-width: 100% keep each pill
  // inside the inbox content box instead of overflowing its right edge.
  assert.match(button, /flex:\s*1 1 auto;/);
  assert.match(button, /min-width:\s*0;/);
  assert.match(button, /max-width:\s*100%;/);
  assert.doesNotMatch(button, /flex:\s*1 1 0/);
  assert.match(button, /min-height:\s*44px;/);
});

test('social CSS files have no dangling commas before at-rules and shorts rail defeats .button-secondary', () => {
  function walk(dir) {
    const out = [];
    for (const entry of readdirSync(dir, { withFileTypes: true })) {
      if (entry.name === 'v') continue;
      const full = join(dir, entry.name);
      if (entry.isDirectory()) out.push(...walk(full));
      else if (entry.name.endsWith('.css')) out.push(full);
    }
    return out;
  }
  for (const file of walk(SOCIAL_DIR)) {
    const css = readFileSync(file, 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
    assert.doesNotMatch(css, /,\s*@(?:media|supports|container|keyframes|layer)\b/, `dangling comma in ${file}`);
  }
  assert.match(
    SHORTS_CSS,
    /:root \.shorts-dialog \.shorts-actions \.shorts-rail-btn\.button-secondary\s*\{[^}]*background:\s*transparent;[^}]*box-shadow:\s*none;/,
  );
  assert.match(
    SHORTS_CSS,
    /:root \.shorts-dialog \.shorts-actions \.shorts-step\.button-secondary[^{]*\{[^}]*color:\s*var\(--viewer-ink\);/,
  );
  assert.match(
    SHORTS_CSS,
    /:root \.shorts-dialog \.shorts-actions \.shorts-step\.button-secondary:disabled[^{]*\{[^}]*opacity:\s*0\.42;/,
  );
});

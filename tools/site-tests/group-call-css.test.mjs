import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const root = new URL('../../site/social/', import.meta.url);
const groupInfoCss = readFileSync(new URL('group-info.css', root), 'utf8');
const groupsCss = readFileSync(new URL('styles/groups.css', root), 'utf8');
const socialCss = readFileSync(new URL('social.css', root), 'utf8');

function findBlock(text, openIndex) {
  let depth = 0;
  for (let i = openIndex; i < text.length; i += 1) {
    if (text[i] === '{') depth += 1;
    else if (text[i] === '}') {
      depth -= 1;
      if (depth === 0) return { body: text.slice(openIndex + 1, i), end: i };
    }
  }
  throw new Error('Unbalanced CSS block');
}

function splitTop(text, separator) {
  const parts = [];
  let depth = 0;
  let quote = null;
  let start = 0;
  for (let i = 0; i < text.length; i += 1) {
    const ch = text[i];
    if (quote) {
      if (ch === quote && text[i - 1] !== '\\') quote = null;
    } else if (ch === '"' || ch === "'") quote = ch;
    else if (ch === '(') depth += 1;
    else if (ch === ')') depth -= 1;
    else if (ch === separator && depth === 0) {
      parts.push(text.slice(start, i).trim());
      start = i + 1;
    }
  }
  parts.push(text.slice(start).trim());
  return parts.filter(Boolean);
}

function parseDeclarations(body) {
  return splitTop(body, ';').map(part => {
    const index = part.indexOf(':');
    if (index < 0) return null;
    return { prop: part.slice(0, index).trim().toLowerCase(), value: part.slice(index + 1).trim() };
  }).filter(Boolean);
}

function tokenBlock(css, selectorPattern) {
  const match = selectorPattern.exec(css);
  assert.ok(match, 'missing token block ' + selectorPattern);
  const open = css.indexOf('{', match.index);
  const { body } = findBlock(css, open);
  const map = new Map();
  for (const { prop, value } of parseDeclarations(body)) {
    if (prop.startsWith('--')) map.set(prop, value);
  }
  return map;
}

function resolveTokens(map) {
  const out = new Map();
  for (const key of map.keys()) {
    let value = map.get(key);
    let guard = 0;
    while (/var\(--[\w-]+/.test(value) && guard < 12) {
      value = value.replace(/var\((--[\w-]+)(?:,\s*([^()]+))?\)/g, (_, name, fallback) => {
        if (map.has(name)) return map.get(name);
        return fallback === undefined ? '' : fallback.trim();
      });
      guard += 1;
    }
    out.set(key, value.trim());
  }
  return out;
}

const lightRaw = tokenBlock(socialCss, /^:root\s*\{/m);
const darkRaw = new Map(lightRaw);
for (const [key, value] of tokenBlock(socialCss, /^:root\[data-theme="dark"\]\s*\{/m)) darkRaw.set(key, value);
const themes = { light: resolveTokens(lightRaw), dark: resolveTokens(darkRaw) };

function parseRules(css) {
  const text = css.replace(/\/\*[\s\S]*?\*\//g, '');
  const rules = [];
  let order = 0;
  let i = 0;
  while (i < text.length) {
    while (i < text.length && /\s/.test(text[i])) i += 1;
    if (i >= text.length) break;
    let j = i;
    let depth = 0;
    let quote = null;
    while (j < text.length) {
      const ch = text[j];
      if (quote) {
        if (ch === quote && text[j - 1] !== '\\') quote = null;
      } else if (ch === '"' || ch === "'") quote = ch;
      else if (ch === '(') depth += 1;
      else if (ch === ')') depth -= 1;
      else if (ch === '{' && depth === 0) break;
      else if (ch === ';' && depth === 0) break;
      j += 1;
    }
    if (j >= text.length) break;
    const prelude = text.slice(i, j).trim();
    if (text[j] === ';') {
      i = j + 1;
      continue;
    }
    const { body, end } = findBlock(text, j);
    if (!prelude.startsWith('@')) {
      rules.push({
        selectors: splitTop(prelude, ','),
        declarations: parseDeclarations(body),
        order: order++,
      });
    }
    i = end + 1;
  }
  return rules;
}

function compareSpec(a, b) {
  for (let i = 0; i < 3; i += 1) if (a[i] !== b[i]) return a[i] - b[i];
  return 0;
}

function addSpec(a, b) {
  return [a[0] + b[0], a[1] + b[1], a[2] + b[2]];
}

function maxSpec(list) {
  return list.reduce((best, spec) => (compareSpec(spec, best) > 0 ? spec : best), [0, 0, 0]);
}

function findClosing(text, openIndex) {
  let depth = 0;
  for (let i = openIndex; i < text.length; i += 1) {
    if (text[i] === '(') depth += 1;
    else if (text[i] === ')') {
      depth -= 1;
      if (depth === 0) return i;
    }
  }
  throw new Error('Unbalanced parenthesis in ' + text);
}

function specificity(selector) {
  const text = selector.trim();
  let i = 0;
  let total = [0, 0, 0];
  function compound() {
    let spec = [0, 0, 0];
    while (i < text.length && !/[\s>+~]/.test(text[i])) {
      const ch = text[i];
      if (ch === '#') {
        const match = /^#[\w-]+/.exec(text.slice(i));
        i += match[0].length;
        spec[0] += 1;
      } else if (ch === '.') {
        const match = /^\.[\w-]+/.exec(text.slice(i));
        i += match[0].length;
        spec[1] += 1;
      } else if (ch === '[') {
        const close = text.indexOf(']', i);
        i = close + 1;
        spec[1] += 1;
      } else if (ch === ':') {
        if (text[i + 1] === ':') {
          const match = /^::[\w-]+/.exec(text.slice(i));
          i += match[0].length;
          spec[2] += 1;
          continue;
        }
        const match = /^:([\w-]+)/.exec(text.slice(i));
        const name = match[1];
        i += match[0].length;
        if (text[i] === '(') {
          const close = findClosing(text, i);
          const inner = text.slice(i + 1, close);
          i = close + 1;
          if (name === 'where') {
            // zero specificity
          } else if (['is', 'not', 'has'].includes(name)) {
            spec = addSpec(spec, maxSpec(splitTop(inner, ',').map(part => specificity(part))));
          } else {
            spec[1] += 1;
          }
        } else {
          spec[1] += 1;
        }
      } else if (ch === '*') {
        i += 1;
      } else {
        const match = /^[a-zA-Z][\w-]*/.exec(text.slice(i));
        if (!match) {
          i += 1;
          continue;
        }
        i += match[0].length;
        spec[2] += 1;
      }
    }
    return spec;
  }
  while (i < text.length) {
    while (i < text.length && /[\s>+~]/.test(text[i])) i += 1;
    if (i >= text.length) break;
    const before = i;
    total = addSpec(total, compound());
    if (i === before) i += 1;
  }
  return total;
}

function splitDescendant(selector) {
  const parts = [];
  let depth = 0;
  let current = '';
  for (const ch of selector.trim()) {
    if (ch === '(') depth += 1;
    else if (ch === ')') depth -= 1;
    if (/\s/.test(ch) && depth === 0) {
      if (current) {
        parts.push(current);
        current = '';
      }
    } else {
      current += ch;
    }
  }
  if (current) parts.push(current);
  return parts;
}

function matchesCompound(compound, element) {
  let i = 0;
  const text = compound;
  const classes = element.classes || [];
  while (i < text.length) {
    const ch = text[i];
    if (ch === '*') {
      i += 1;
    } else if (ch === '.') {
      const match = /^\.([\w-]+)/.exec(text.slice(i));
      if (!match) return false;
      if (!classes.includes(match[1])) return false;
      i += match[0].length;
    } else if (ch === '#') {
      const match = /^#([\w-]+)/.exec(text.slice(i));
      if (!match || element.id !== match[1]) return false;
      i += match[0].length;
    } else if (ch === '[') {
      return false; // no attribute selectors in the tested static states
    } else if (ch === ':') {
      if (text[i + 1] === ':') return false;
      const match = /^:([\w-]+)/.exec(text.slice(i));
      if (!match) return false;
      const name = match[1];
      i += match[0].length;
      if (text[i] !== '(') return false; // state pseudo-classes (:hover, :focus-visible, :disabled...)
      const close = findClosing(text, i);
      const inner = text.slice(i + 1, close);
      i = close + 1;
      if (name === 'is' || name === 'where') {
        if (!splitTop(inner, ',').some(part => matchesCompound(part.trim(), element))) return false;
      } else if (name === 'not') {
        if (splitTop(inner, ',').some(part => matchesCompound(part.trim(), element))) return false;
      } else {
        return false;
      }
    } else {
      const match = /^[a-zA-Z][\w-]*/.exec(text.slice(i));
      if (!match) return false;
      if ((element.tag || '').toLowerCase() !== match[0].toLowerCase()) return false;
      i += match[0].length;
    }
  }
  return true;
}

function matchesSelector(selector, chain) {
  const parts = splitDescendant(selector);
  if (!parts.length || !matchesCompound(parts[parts.length - 1], chain[0])) return false;
  let ancestorIndex = 1;
  for (let partIndex = parts.length - 2; partIndex >= 0; partIndex -= 1) {
    let matched = false;
    while (ancestorIndex < chain.length) {
      const ancestor = chain[ancestorIndex];
      ancestorIndex += 1;
      if (matchesCompound(parts[partIndex], ancestor)) {
        matched = true;
        break;
      }
    }
    if (!matched) return false;
  }
  return true;
}

function resolveValue(value, tokens) {
  return value.replace(/var\((--[\w-]+)\)/g, (_, name) => {
    if (!tokens.has(name)) throw new Error('Unknown token ' + name);
    return tokens.get(name);
  }).trim();
}

function computeStyle(rules, tokens, chain) {
  const styles = chain.map((element, index) => {
    const winners = new Map();
    for (const rule of rules) {
      for (const selector of rule.selectors) {
        if (!matchesSelector(selector, chain.slice(index))) continue;
        const spec = specificity(selector);
        for (const decl of rule.declarations) {
          let prop = decl.prop;
          if (prop === 'background') prop = 'background-color';
          if (!['color', 'background-color', 'border-color'].includes(prop)) continue;
          const prev = winners.get(prop);
          if (!prev || compareSpec(spec, prev.spec) > 0 || (compareSpec(spec, prev.spec) === 0 && rule.order >= prev.order)) {
            winners.set(prop, { spec, order: rule.order, selector, value: decl.value });
          }
        }
      }
    }
    return winners;
  });
  const colorEntry = styles.map(own => own.get('color')).find(Boolean);
  const backgroundEntry = styles.map(own => own.get('background-color')).find(Boolean);
  return {
    color: colorEntry ? resolveValue(colorEntry.value, tokens) : null,
    background: backgroundEntry ? resolveValue(backgroundEntry.value, tokens) : null,
    colorEntry,
    backgroundEntry,
    own: styles[0],
  };
}

function parseColor(raw) {
  const value = raw.trim().toLowerCase();
  const hex = /^#([0-9a-f]{3}|[0-9a-f]{6})$/.exec(value);
  if (hex) {
    const digits = hex[1].length === 3 ? hex[1].split('').map(c => c + c).join('') : hex[1];
    return [0, 2, 4].map(i => parseInt(digits.slice(i, i + 2), 16) / 255);
  }
  const oklch = /^oklch\(\s*([\d.]+)%\s+([\d.]+)\s+([\d.]+)(?:deg)?\s*\)$/.exec(value);
  if (oklch) {
    const L = Number(oklch[1]) / 100;
    const C = Number(oklch[2]);
    const H = Number(oklch[3]) * Math.PI / 180;
    const a = C * Math.cos(H);
    const b = C * Math.sin(H);
    const l_ = L + 0.3963377774 * a + 0.2158037573 * b;
    const m_ = L - 0.1055613458 * a - 0.0638541728 * b;
    const s_ = L - 0.0894841775 * a - 1.2914855480 * b;
    const l = l_ ** 3;
    const m = m_ ** 3;
    const s = s_ ** 3;
    const linear = [
      4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
      -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
      -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s,
    ];
    const clamp = v => Math.min(1, Math.max(0, v));
    return linear.map(v => {
      const c = clamp(v);
      return c <= 0.0031308 ? 12.92 * c : 1.055 * (c ** (1 / 2.4)) - 0.055;
    });
  }
  const rgb = /^rgb\(\s*([\d.]+)[ ,]+([\d.]+)[ ,]+([\d.]+)\s*\)$/.exec(value);
  if (rgb) return [Number(rgb[1]), Number(rgb[2]), Number(rgb[3])].map(v => v / 255);
  throw new Error('Unsupported color in test: ' + raw);
}

function luminance([r, g, b]) {
  const lin = [r, g, b].map(c => (c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4));
  return 0.2126 * lin[0] + 0.7152 * lin[1] + 0.0722 * lin[2];
}

function contrast(foreground, background) {
  const a = luminance(parseColor(foreground));
  const b = luminance(parseColor(background));
  return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
}

const groupInfoRules = parseRules(groupInfoCss);
const groupsRules = parseRules(groupsCss);
const groupInfoChain = (buttonClasses) => [
  { tag: 'button', classes: buttonClasses },
  { tag: 'div', classes: ['gi-call-actions'] },
  { tag: 'div', classes: ['gi-call'] },
  { tag: 'div', classes: ['gi-call-slot'] },
  { tag: 'div', classes: ['gi-settings'] },
  { tag: 'div', classes: ['gi-body'] },
  { tag: 'dialog', classes: ['group-info'] },
];
const bannerChain = (classes) => [
  { tag: 'span', classes },
  { tag: 'div', classes: ['chat-group-call-banner'] },
  { tag: 'div', classes: ['chat-thread-active'] },
  { tag: 'div', classes: ['chat-thread-pane'] },
];
const buttonChain = (classes) => [
  { tag: 'button', classes },
  { tag: 'div', classes: ['chat-group-call-banner-actions'] },
  { tag: 'div', classes: ['chat-group-call-banner'] },
  { tag: 'div', classes: ['chat-thread-active'] },
];

test('group-info primary join button wins the cascade over the generic surface rule in light and dark themes', () => {
  const sourceRule = groupInfoCss.slice(groupInfoCss.indexOf('.gi-block,'), groupInfoCss.indexOf('.gi-block {'));
  assert.match(sourceRule, /button\.gi-person\)/);
  assert.match(groupInfoCss, /\.group-info \.gi-btn\.gi-primary\s*\{[^}]*background:\s*var\(--cta-bg\)/);
  assert.ok(compareSpec(specificity('.group-info .gi-btn.gi-primary'), specificity('.group-info :is(.gi-round, .gi-tile, .gi-desc, .gi-btn, button.gi-person)')) > 0,
    'the primary CTA selector must outrank the generic surface selector');
  for (const [theme, tokens] of Object.entries(themes)) {
    const style = computeStyle(groupInfoRules, tokens, groupInfoChain(['gi-btn', 'gi-primary']));
    assert.equal(style.color, tokens.get('--cta-text'), theme);
    assert.equal(style.background, tokens.get('--cta-bg'), theme);
    assert.match(style.colorEntry.selector, /gi-primary/, theme);
    assert.match(style.backgroundEntry.selector, /gi-primary/, theme);
    const ratio = contrast(style.color, style.background);
    assert.ok(ratio >= 4.5, `${theme} gi-primary contrast ${ratio.toFixed(2)} < 4.5`);
    assert.ok(ratio > 7, `${theme} gi-primary expected a strong CTA contrast, got ${ratio.toFixed(2)}`);
    // The previous buggy winner was --surface on --surface (~1.018:1); prove it is gone.
    assert.notEqual(style.background, tokens.get('--surface'), theme);
  }
});

test('group-info secondary join button and call metadata remain readable in both themes', () => {
  for (const [theme, tokens] of Object.entries(themes)) {
    const secondary = computeStyle(groupInfoRules, tokens, groupInfoChain(['gi-btn', 'gi-secondary']));
    assert.equal(secondary.color, tokens.get('--primary'), theme);
    assert.equal(secondary.background, tokens.get('--surface-container'), theme);
    const ratio = contrast(secondary.color, secondary.background);
    assert.ok(ratio >= 4.5, `${theme} gi-secondary contrast ${ratio.toFixed(2)} < 4.5`);
    const meta = computeStyle(groupInfoRules, tokens, [
      { tag: 'p', classes: ['gi-call-meta'] },
      { tag: 'div', classes: ['gi-call'] },
      { tag: 'div', classes: ['gi-call-slot'] },
      { tag: 'div', classes: ['gi-settings'] },
      { tag: 'div', classes: ['gi-body'] },
      { tag: 'dialog', classes: ['group-info'] },
    ]);
    assert.equal(meta.color, tokens.get('--muted'), theme);
    assert.equal(meta.background, tokens.get('--surface'), theme);
    const metaRatio = contrast(meta.color, meta.background);
    assert.ok(metaRatio >= 4.5, `${theme} gi-call-meta contrast ${metaRatio.toFixed(2)} < 4.5`);
    const title = computeStyle(groupInfoRules, tokens, [
      { tag: 'span', classes: ['gi-call-title'] },
      { tag: 'div', classes: ['gi-call-head'] },
      { tag: 'div', classes: ['gi-call'] },
      { tag: 'div', classes: ['gi-call-slot'] },
      { tag: 'div', classes: ['gi-settings'] },
      { tag: 'div', classes: ['gi-body'] },
      { tag: 'dialog', classes: ['group-info'] },
    ]);
    assert.equal(title.color, tokens.get('--ink'), theme);
    assert.ok(contrast(title.color, title.background) >= 4.5, theme);
  }
});

test('group chat call banner meets contrast and target-size requirements in both themes', () => {
  const joinRule = groupsCss.slice(groupsCss.indexOf('.chat-group-call-join {'), groupsCss.indexOf('.chat-group-call-join.is-primary'));
  assert.match(joinRule, /min-height:\s*44px/);
  for (const [theme, tokens] of Object.entries(themes)) {
    const banner = computeStyle(groupsRules, tokens, bannerChain(['chat-group-call-banner-text']));
    assert.equal(banner.color, tokens.get('--primary-tonal-text'), theme);
    assert.equal(banner.background, tokens.get('--primary-tonal'), theme);
    const bannerRatio = contrast(banner.color, banner.background);
    assert.ok(bannerRatio >= 4.5, `${theme} banner contrast ${bannerRatio.toFixed(2)} < 4.5`);
    const primary = computeStyle(groupsRules, tokens, buttonChain(['chat-group-call-join', 'is-primary']));
    assert.equal(primary.color, tokens.get('--cta-text'), theme);
    assert.equal(primary.background, tokens.get('--cta-bg'), theme);
    const primaryRatio = contrast(primary.color, primary.background);
    assert.ok(primaryRatio >= 4.5, `${theme} banner primary contrast ${primaryRatio.toFixed(2)} < 4.5`);
    const secondary = computeStyle(groupsRules, tokens, buttonChain(['chat-group-call-join', 'is-secondary']));
    assert.equal(secondary.color, tokens.get('--primary-tonal-text'), theme);
    assert.equal(secondary.background, tokens.get('--surface'), theme);
    const secondaryRatio = contrast(secondary.color, secondary.background);
    assert.ok(secondaryRatio >= 4.5, `${theme} banner secondary contrast ${secondaryRatio.toFixed(2)} < 4.5`);
  }
});

test('specificity calculator models :is/:where like a browser', () => {
  assert.deepEqual(specificity('.group-info :is(.gi-btn, .gi-person)'), [0, 2, 0]);
  assert.deepEqual(specificity('.group-info :is(.gi-btn, button.gi-person)'), [0, 2, 1]);
  assert.deepEqual(specificity('.group-info :is(.gi-btn, :where(button.gi-person))'), [0, 2, 0]);
  assert.deepEqual(specificity('.group-info .gi-btn.gi-primary'), [0, 3, 0]);
});

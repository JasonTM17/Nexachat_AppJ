import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const read = (path) => readFileSync(new URL('../../' + path, import.meta.url), 'utf8');

test('app color ignores unknown stored values and still works without writable storage', () => {
  const listeners = {};
  const on = (event, callback) => { listeners[event] = callback; };
  const root = {
    removeAttribute: (key) => delete root[key],
    setAttribute: (key, value) => { root[key] = value; },
  };
  const context = {
    document: { documentElement: root, addEventListener: on, querySelector: () => null,
      getElementById: () => ({ addEventListener: on }) },
    window: { addEventListener: on },
    localStorage: { getItem: () => 'invalid', setItem: () => { throw Error('restricted'); } },
  };
  vm.runInNewContext(read('site/assets/app-color.js'), context);
  listeners.DOMContentLoaded();
  assert.equal(root['data-app-color'], undefined);
  listeners.change({ target: { name: 'app-color', value: 'teal', checked: true } });
  assert.equal(root['data-app-color'], 'teal');
  listeners.storage({ key: 'nexa.appColor', newValue: 'unknown' });
  assert.equal(root['data-app-color'], undefined);
});

function luminance(hex) {
  const rgb = hex.match(/../g).map((pair) => Number.parseInt(pair, 16) / 255)
    .map((x) => x <= .04045 ? x / 12.92 : ((x + .055) / 1.055) ** 2.4);
  return .2126 * rgb[0] + .7152 * rgb[1] + .0722 * rgb[2];
}

test('eight palettes align with Android and maintain contrast for filled and tonal controls', () => {
  const css = read('site/assets/app-color.css');
  const names = [...read('site/social/index.html').matchAll(/data-swatch="(\w+)"/g)].map((m) => m[1]);
  assert.equal(new Set(names).size, 8);
  const colors = read('android/app/src/main/java/com/nexachat/data/ChatColor.java').toLowerCase();
  const android = (mode) => read('android/app/src/main/res/values' + mode + '/colors_app_accent.xml');
  for (const name of names) {
    const swatch = css.match(new RegExp('data-swatch="' + name + '"\\] \\{ --swatch: #([a-f0-9]{6})'))[1];
    assert.ok(colors.includes(name + '(0xff' + swatch));
    if (name === 'plum') continue;
    const rule = css.split('data-app-color="' + name + '"] {')[1].split('}')[0];
    const [fill, pressed, bright, pale, deep] = [...rule.matchAll(/#([0-9a-f]{6})/g)].map((m) => m[1]);
    assert.equal(fill, swatch);
    assert.ok(android('').includes('accent_' + name + '_primary">#' + fill));
    assert.ok(android('-night').includes('accent_' + name + '_primary">#' + bright));
    for (const [light, dark] of [['ffffff', fill], ['ffffff', pressed], [bright, '11151b'],
      [pale, '141921'], ['ffffff', deep]]) {
      assert.ok((luminance(light) + .05) / (luminance(dark) + .05) >= 4.5, name);
    }
  }
});

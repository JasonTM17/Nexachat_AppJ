import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const css = readFileSync(new URL('../../site/social/group-call.css', import.meta.url), 'utf8');
const js = readFileSync(new URL('../../site/social/group-call.js', import.meta.url), 'utf8');

function ruleBlock(source, selector) {
  const marker = selector + ' {';
  let start = source.indexOf('\n' + marker);
  if (start >= 0) start += 1;
  else start = source.indexOf(marker);
  assert.ok(start >= 0, 'missing rule ' + selector);
  const open = start + marker.length - 1;
  let depth = 0;
  for (let i = open; i < source.length; i += 1) {
    if (source[i] === '{') depth += 1;
    else if (source[i] === '}') {
      depth -= 1;
      if (depth === 0) return source.slice(open + 1, i);
    }
  }
  throw new Error('unbalanced rule ' + selector);
}

test('the shared room is edge-to-edge full-screen on web and Android in its base rule', () => {
  const room = ruleBlock(css, '.gc-room');
  assert.match(room, /position:\s*fixed;/);
  assert.match(room, /inset:\s*0;/);
  assert.match(room, /width:\s*100%;/);
  assert.match(room, /max-width:\s*none;/);
  assert.match(room, /max-height:\s*none;/);
  assert.match(room, /height:\s*100vh;/);
  assert.match(room, /height:\s*100dvh;/);
  assert.match(room, /margin:\s*0;/);
  assert.match(room, /border:\s*0;/);
  assert.match(room, /border-radius:\s*0;/);
  assert.match(room, /env\(safe-area-inset-top/);
  assert.match(room, /env\(safe-area-inset-right/);
  assert.match(room, /env\(safe-area-inset-bottom/);
  assert.match(room, /env\(safe-area-inset-left/);
  assert.match(room, /overflow:\s*hidden;/);
  assert.doesNotMatch(room, /900px|760px|30px/, 'desktop card sizing is gone');
  assert.doesNotMatch(css, /min\(900px|min\(760px|border-radius:\s*30px/, 'no modal card fallback remains');
  assert.doesNotMatch(css, /100vw/, 'viewport width units can overflow around scrollbars');
  assert.match(ruleBlock(css, '.gc-room[open]'), /display:\s*flex;[^}]*flex-direction:\s*column;/s);
  const failedStatus = ruleBlock(css, '.gc-room.gc-failed .gc-status');
  assert.match(failedStatus, /white-space:\s*normal;/);
  assert.match(failedStatus, /overflow:\s*visible;/);
  assert.match(failedStatus, /text-overflow:\s*clip;/);
});

test('remote faces own the stage while the local preview becomes a compact PiP', () => {
  const pip = ruleBlock(css, '.gc-grid:not([data-count="1"]) .gc-local');
  assert.match(pip, /position:\s*absolute;/);
  assert.match(pip, /aspect-ratio:\s*4 \/ 3;/);
  assert.match(pip, /z-index:\s*4;/);
  assert.match(pip, /border:/);
  assert.match(ruleBlock(css, '.gc-grid'), /position:\s*relative;/);
  assert.match(ruleBlock(css, '.gc-grid'), /min-height:\s*0;/);
  assert.match(ruleBlock(css, '.gc-player'), /object-fit:\s*contain;/);
  assert.match(ruleBlock(css, '.gc-player'), /object-position:\s*center;/);
  assert.doesNotMatch(ruleBlock(css, '.gc-player'), /object-fit:\s*cover;/, 'remote video must never crop the camera frame');
  assert.match(ruleBlock(css, '.gc-player.gc-self'), /object-position:\s*center;/);
  const notice = ruleBlock(css, '.gc-notice');
  assert.match(notice, /bottom:\s*42px;/);
  assert.match(notice, /left:\s*10px;/, 'peer notices stack at bottom-left away from the top-right PiP');
  assert.doesNotMatch(notice, /top:|right:/);
  assert.match(js, /notice\.setAttribute\('role', 'status'\)/);
  assert.match(js, /if \(local\) panel\.classList\.add\('gc-local'\);/);
  assert.match(js, /grid\.setAttribute\('data-count', '1'\)/);
  assert.match(js, /ui\.syncCount\(1 \+ peers\.size\)/);
});

test('responsive grid formulas cover 1-6 participants in landscape, tall phones, tall tablets and short landscape', () => {
  for (let count = 2; count <= 6; count += 1) {
    assert.ok(css.includes(`.gc-grid[data-count="${count}"]`), `missing layout for ${count} participants`);
  }
  const six = ruleBlock(css, '.gc-grid[data-count="6"]');
  assert.match(six, /repeat\(6, minmax\(0, 1fr\)\)/);
  assert.match(six, /repeat\(2, minmax\(0, 1fr\)\)/);
  for (let child = 2; child <= 6; child += 1) {
    assert.ok(css.includes(`.gc-grid[data-count="6"] .gc-tile:nth-child(${child})`), `5-remote centering missing child ${child}`);
  }
  assert.match(css, /@media \(max-aspect-ratio: 3\/4\) and \(max-width: 600px\)/);
  assert.match(css, /@media \(max-aspect-ratio: 3\/4\) and \(min-width: 601px\)/);
  assert.match(css, /@media \(orientation: landscape\) and \(max-height: 480px\)/);
  const short = css.slice(css.indexOf('@media (orientation: landscape) and (max-height: 480px)'));
  assert.match(short, /\[data-count="5"\]\s*\{[^}]*repeat\(4, minmax\(0, 1fr\)\)/);
  assert.match(short, /\[data-count="6"\]\s*\{[^}]*repeat\(5, minmax\(0, 1fr\)\)/);
  assert.match(short, /\[data-count="6"\] \.gc-tile:nth-child\(n\)\s*\{[^}]*grid-column:\s*auto/);
  assert.match(css, /prefers-reduced-motion: reduce/);
});

test('in-call audio controls meet touch, focus, scrolling and stacking requirements', () => {
  const panel = ruleBlock(css, '.gc-audio');
  assert.match(panel, /position:\s*absolute;/);
  assert.match(panel, /max-height:/);
  assert.match(panel, /overflow-y:\s*auto;/);
  assert.match(panel, /z-index:\s*7;/);
  assert.match(panel, /right:\s*calc\(14px \+ env\(safe-area-inset-right/);
  assert.match(panel, /bottom:\s*calc\(88px \+ env\(safe-area-inset-bottom/);
  const footer = ruleBlock(css, '.gc-audio-foot');
  assert.match(footer, /position:\s*sticky;/);
  assert.match(footer, /bottom:\s*-14px;/);
  assert.match(css, /\.gc-audio-foot\s*\{[^}]*background:\s*#191a24;/s);
  assert.match(js, /leave\.tabIndex = open \? -1 : 0;/);
  assert.match(js, /ui\.dialog\.classList\.add\('gc-failed'\);/);
  assert.match(ruleBlock(css, '.gc-audio-select'), /min-height:\s*44px;/);
  assert.match(ruleBlock(css, '.gc-audio-range'), /min-height:\s*44px;/);
  assert.match(ruleBlock(css, '.gc-audio-toggle'), /min-height:\s*44px;/);
  assert.match(ruleBlock(css, '.gc-room .gc-audio-close'), /width:\s*44px;[^}]*height:\s*44px;/s);
  assert.match(ruleBlock(css, '.gc-room .gc-audio-reset'), /min-height:\s*44px;/);
  assert.match(css, /\.gc-room select:focus-visible,\s*\.gc-room input:focus-visible/);
  assert.match(ruleBlock(css, '.gc-room .gc-control'), /min-height:\s*58px;/);
  assert.match(css, /\.gc-control \.gc-label\s*\{[^}]*text-overflow:\s*ellipsis;/);
  assert.match(js, /const audio = button\('audio', text\.audioSettings\);/);
  assert.match(js, /audio\.setAttribute\('aria-controls', 'gc-audio-panel'\);/);
  assert.match(js, /function applyMicGain/);
  assert.match(js, /function switchMicrophone/);
  assert.match(js, /function refreshAudioDevices/);
  assert.match(js, /function syncProcessingConstraints/);
});

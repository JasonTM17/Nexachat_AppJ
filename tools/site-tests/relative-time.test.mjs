import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { formatAbsoluteTime, formatRelativeTime } from '../../site/social/relative-time.js';

const MINUTE = 60_000;
const HOUR = 60 * MINUTE;
const DAY = 24 * HOUR;
const NOW = new Date(2026, 11, 19, 15, 0, 0, 0).getTime();
const localIso = (dayOffset = 0, hour = 15, minute = 0) =>
  new Date(2026, 11, 19 + dayOffset, hour, minute, 0, 0).toISOString();
const ago = (ms) => new Date(NOW - ms).toISOString();

test('relative-time: under a minute, future timestamps and invalid input', () => {
  assert.equal(formatRelativeTime(ago(0), 'vi', NOW), 'Vừa xong');
  assert.equal(formatRelativeTime(ago(59_999), 'vi', NOW), 'Vừa xong');
  assert.equal(formatRelativeTime(ago(0), 'en', NOW), 'Just now');
  assert.equal(formatRelativeTime(ago(59_999), 'en', NOW), 'Just now');
  // Future timestamps clamp to just now rather than producing negative counts.
  assert.equal(formatRelativeTime(ago(-30_000), 'vi', NOW), 'Vừa xong');
  assert.equal(formatRelativeTime(ago(-3 * HOUR), 'en', NOW), 'Just now');
  for (const bad of [undefined, null, '', '   ', 'not-a-date', {}, Number.NaN]) {
    assert.equal(formatRelativeTime(bad, 'vi', NOW), '', `invalid iso ${String(bad)}`);
    assert.equal(formatRelativeTime(bad, 'en', NOW), '', `invalid iso ${String(bad)}`);
    assert.equal(formatAbsoluteTime(bad, 'vi'), '', `invalid absolute iso ${String(bad)}`);
  }
});

test('relative-time: minutes and hours boundaries in vi and en match app comments wording', () => {
  assert.equal(formatRelativeTime(ago(MINUTE), 'vi', NOW), '1 phút trước');
  assert.equal(formatRelativeTime(ago(MINUTE), 'en', NOW), '1m ago');
  assert.equal(formatRelativeTime(ago(16 * MINUTE), 'vi', NOW), '16 phút trước');
  assert.equal(formatRelativeTime(ago(16 * MINUTE), 'en', NOW), '16m ago');
  assert.equal(formatRelativeTime(ago(59 * MINUTE + 59_999), 'vi', NOW), '59 phút trước');
  assert.equal(formatRelativeTime(ago(59 * MINUTE + 59_999), 'en', NOW), '59m ago');
  assert.equal(formatRelativeTime(ago(HOUR), 'vi', NOW), '1 giờ trước');
  assert.equal(formatRelativeTime(ago(HOUR), 'en', NOW), '1h ago');
  assert.equal(formatRelativeTime(ago(23 * HOUR + 59 * MINUTE + 59_999), 'vi', NOW), '23 giờ trước');
  assert.equal(formatRelativeTime(ago(23 * HOUR + 59 * MINUTE + 59_999), 'en', NOW), '23h ago');
});

test('relative-time: yesterday uses localized clock time, multi-day uses day counts', () => {
  const yesterday = localIso(-1, 14, 5);
  const viClock = new Intl.DateTimeFormat('vi-VN', { timeStyle: 'short' }).format(new Date(yesterday));
  const enClock = new Intl.DateTimeFormat('en-US', { timeStyle: 'short' }).format(new Date(yesterday));
  assert.equal(formatRelativeTime(yesterday, 'vi', NOW), `Hôm qua lúc ${viClock}`);
  assert.equal(formatRelativeTime(yesterday, 'en', NOW), `Yesterday at ${enClock}`);

  const twoDays = localIso(-2);
  assert.equal(formatRelativeTime(twoDays, 'vi', NOW), '2 ngày trước');
  assert.equal(formatRelativeTime(twoDays, 'en', NOW), '2d ago');
  const sixDays = localIso(-6);
  assert.equal(formatRelativeTime(sixDays, 'vi', NOW), '6 ngày trước');
  assert.equal(formatRelativeTime(sixDays, 'en', NOW), '6d ago');
});

test('relative-time: a week or older falls back to the medium localized date', () => {
  const week = localIso(-7);
  const older = localIso(-400);
  for (const iso of [week, older]) {
    const date = new Date(iso);
    assert.equal(
      formatRelativeTime(iso, 'vi', NOW),
      new Intl.DateTimeFormat('vi-VN', { dateStyle: 'medium' }).format(date),
    );
    assert.equal(
      formatRelativeTime(iso, 'en', NOW),
      new Intl.DateTimeFormat('en-US', { dateStyle: 'medium' }).format(date),
    );
  }
  assert.doesNotMatch(formatRelativeTime(older, 'vi', NOW), /ngày trước|phút|giờ|Hôm qua/);
});

test('absolute-time: medium date and short time, localized, invalid safe', () => {
  const iso = ago(5 * MINUTE);
  const date = new Date(iso);
  assert.equal(
    formatAbsoluteTime(iso, 'vi'),
    new Intl.DateTimeFormat('vi-VN', { dateStyle: 'medium', timeStyle: 'short' }).format(date),
  );
  assert.equal(
    formatAbsoluteTime(iso, 'en'),
    new Intl.DateTimeFormat('en-US', { dateStyle: 'medium', timeStyle: 'short' }).format(date),
  );
  assert.equal(formatAbsoluteTime('', 'vi'), '');
});

test('relative-time: defaults to vi, understands locale-style language tags, and is deterministic for a fixed now', (t) => {
  const iso = ago(5 * MINUTE);
  assert.equal(formatRelativeTime(iso, undefined, NOW), '5 phút trước');
  assert.equal(formatRelativeTime(iso, 'vi-VN', NOW), '5 phút trước');
  assert.equal(formatRelativeTime(iso, 'en-US', NOW), '5m ago');
  assert.equal(formatRelativeTime(iso, 'en', new Date(NOW)), '5m ago');
  const first = formatRelativeTime(iso, 'vi', NOW);
  assert.equal(formatRelativeTime(iso, 'vi', NOW), first);
  t.mock.method(Date, 'now', () => NOW + 2 * HOUR);
  assert.equal(formatRelativeTime(iso, 'vi', NOW), first, 'explicit now wins over the clock');
  assert.notEqual(formatRelativeTime(iso, 'vi'), first, 'default now tracks the current clock');
});

test('social surfaces wire the shared relative-time helper without short 2-digit-year formatting', () => {
  const read = (path) => readFileSync(new URL(`../../site/social/${path}`, import.meta.url), 'utf8');
  const app = read('social-app.js');
  assert.match(app, /import \{ formatAbsoluteTime, formatRelativeTime \} from '\.\/relative-time\.js';/);
  assert.match(app, /timeEl\.textContent = formatRelativeTime\(post\.createdAt, lang\);/);
  assert.doesNotMatch(app, /time\.setAttribute\('aria-label', fullTime\);/);
  assert.match(app, /post-time-full/);

  const comments = read('feed/comments.js');
  assert.match(comments, /import \{ formatAbsoluteTime, formatRelativeTime \} from '\.\.\/relative-time\.js';/);
  assert.match(comments, /timeEl\.textContent = formatRelativeTime\(comment\.createdAt, language\(\)\);/);
  assert.doesNotMatch(comments, /t\('minutesAgo'/);

  const profile = read('feed/profile-content.js');
  assert.match(profile, /formatRelativeTime\(post\.createdAt, lang\)/);
  assert.match(profile, /el\('time', 'author-post-card-time'/);

  const clip = read('clip-comments.js');
  assert.match(clip, /formatRelativeTime\(comment\?\.createdAt, lang\)/);
  assert.doesNotMatch(clip, /dateStyle: 'short'/);

  const ask = read('social-ask.js');
  assert.match(ask, /formatRelativeTime\(sentAt, lang\)/);
  assert.doesNotMatch(ask, /dateStyle: 'short'/);

  const activity = read('feed/activity.js');
  assert.match(activity, /formatRelativeTime\(item\.createdAt, currentLanguage\(\)\)/);
  assert.doesNotMatch(activity, /function formatRelativeActivityTime/);

  const html = read('index.html');
  assert.match(html, /<link rel="modulepreload" href="(?:\/social\/v\/[0-9a-f]+)?\/social\/relative-time\.js">/);
});

import { guidance } from './guidance.js';

function validCard(text) {
  const numbers = text.match(/\b[0-9](?:[ -]?[0-9]){12,18}\b/g) || [];
  return numbers.some((value) => {
    const digits = value.replace(/[ -]/g, '').split('').reverse();
    if (new Set(digits).size === 1) return false;
    return digits.reduce((sum, ch, i) => {
      const n = Number(ch) * (i % 2 ? 2 : 1);
      return sum + (n > 9 ? n - 9 : n);
    }, 0) % 10 === 0;
  });
}

// Device-only retrieval. Nothing from the draft is interpolated into the advice.
export function assessSafety(input, lang) {
  if (!input || typeof input !== 'string') return null;
  const folded = input.slice(0, 10000).normalize('NFC').toLowerCase().replace(/gặp/g, 'meet')
    .normalize('NFKD').replace(/[\p{M}\p{Cf}]+/gu, '')
    .replace(/đ/g, 'd');
  const text = ' ' + folded.replace(/[^a-z0-9]+/g, ' ') + ' ';
  const flags = {
    '@digits': /\b[0-9]{4,19}\b/.test(text),
    '@link': /https?:\/\/|www\.|\b[a-z0-9-]{1,63}\.(?:com|net|vn|io|org|top|xyz|ly|app)\b/.test(folded),
    '@card': validCard(folded),
    '@password': /\b(?:password|mat khau)\s*(?:[:=]|is |la )\s*\S{5,}/.test(folded),
  };
  if (!flags['@digits'] && !flags['@link']
      && / (?:khong|dung|cho nen khong|khong bao gio|dung bao gio|tuyet doi khong|khong nen|never|do not|don t) (?:gui|chia se|cung cap|nhap|chuyen|send|share|give|enter) /.test(text)) return null;
  const hits = (list) => list.filter((term) => flags[term] ?? text.includes(' ' + term + ' ')).length;
  const matches = [];
  for (const guide of guidance) {
    const topics = hits(guide.topic);
    if (!topics) continue;
    const evidence = hits(guide.evidence);
    if (!evidence && !['access', 'identity'].includes(guide.id)) continue;
    matches.push({ guide, high: evidence > 0, score: (evidence ? 10 : 0) + Math.min(3, topics + evidence) });
  }
  if (!matches.length) return null;
  matches.sort((a, b) => b.score - a.score);
  const [top] = matches;
  const advice = matches.slice(0, 2).filter((match) => match === top || match.high)
    .map(({ guide }) => lang === 'vi' ? guide.vi : guide.en).join(' ');
  return { category: top.guide.category, high: top.high, advice };
}

import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { afterEach, describe, expect, it } from 'vitest';
import { fmtTime, fmtTimeGrouped, truncateJson } from '../../src/components/ui';
import { setTimeLang } from '../../src/lib/locale';

describe('truncateJson', () => {
  it('returns values at or under the limit unchanged', () => {
    expect(truncateJson('{"a":1}', 80)).toBe('{"a":1}');
    expect(truncateJson('{"a":1}', 7)).toBe('{"a":1}');
  });

  it('cuts at a token boundary instead of mid-value', () => {
    const detail = JSON.stringify({ field: 'severity', from: 'HIGH', to: 'CRITICAL' });
    const out = truncateJson(detail, 36);
    expect(out).toBe('{"field":"severity","from":"HIGH" …');
  });

  it('falls back to a hard cut when no boundary is near enough', () => {
    const detail = `{"${'k'.repeat(60)}":1}`;
    const out = truncateJson(detail, 36);
    expect(out.endsWith(' …')).toBe(true);
    expect(out.length).toBe(38);
  });
});

describe('fmtTimeGrouped', () => {
  afterEach(() => setTimeLang('en'));

  it('glues the clock and zone with no-break spaces in en-US while the date stays breakable', () => {
    setTimeLang('en');
    const plain = fmtTime('2026-12-25T07:15:00Z');
    const grouped = fmtTimeGrouped('2026-12-25T07:15:00Z');
    // Same characters as fmtTime once no-break spaces are normalized.
    expect(grouped.replace(/\u00a0/g, ' ')).toBe(plain);
    expect(grouped).toMatch(/\d{2}:\d{2}:\d{2}\u00a0[AP]M\u00a0\S+/);
    // The date prefix keeps ordinary spaces so the stamp can still wrap.
    expect(grouped.split(',')[0]).toBe(plain.split(',')[0]);
    expect(grouped.split(',')[0]).not.toContain('\u00a0');
  });

  it('glues the leading clock and zone in vi-VN and leaves the date breakable', () => {
    setTimeLang('vi');
    const plain = fmtTime('2026-12-25T07:15:00Z');
    const grouped = fmtTimeGrouped('2026-12-25T07:15:00Z');
    expect(grouped.replace(/\u00a0/g, ' ')).toBe(plain);
    expect(grouped).toMatch(/^\d{2}:\d{2}:\d{2}\u00a0\S+ /);
  });

  it('passes through missing and invalid timestamps', () => {
    expect(fmtTimeGrouped(null)).toBe('-');
    expect(fmtTimeGrouped('not-a-date')).toBe('not-a-date');
  });
});

describe('admin-web responsive & scaling CSS invariants', () => {
  const css = readFileSync(resolve(__dirname, '../../src/styles.css'), 'utf8');

  it('scopes filter label transform to :first-child and avoids px typography', () => {
    expect(css).toContain('.filter-field > span:first-child');
    expect(css).not.toMatch(/\.filter-field > span\s*\{/);
    expect(css).toContain('.theme-ico');
    expect(css).not.toMatch(/font-size:\s*\d+(?:\.\d+)?px\b/);
  });

  it('keeps compact action hit areas non-overlapping and aligns check rows at top', () => {
    expect(css).toContain('.btn.sm::before { content: \'\'; position: absolute; inset: -4px; }');
    expect(css).toMatch(/\.action-row\s*\{[^}]*gap:\s*10px/);
    expect(css).toMatch(/\.check-row\s*\{[^}]*align-items:\s*flex-start/);
    expect(css).toContain('.responsive-cards td.col-time { white-space: normal; overflow-wrap: anywhere; }');
  });

  it('keeps mobile nav links at intrinsic width inside the scrolling strip', () => {
    const mediaBlocks = css.match(/@media \(max-width: 720px\) \{[\s\S]*?\n\}/g) ?? [];
    const navBlock = mediaBlocks.find((block) => block.includes('.navlink'));
    expect(navBlock).toBeDefined();
    expect(navBlock).toMatch(/\.navlink\s*\{[^}]*width:\s*auto/);
  });

  it('gives unlabeled selection cells and expanded case rows the full mobile card width', () => {
    const mediaBlocks = css.match(/@media \(max-width: 1024px\) \{[\s\S]*?\n\}/g) ?? [];
    const cardsBlock = mediaBlocks.find((block) => block.includes('.responsive-cards'));
    expect(cardsBlock).toBeDefined();
    expect(cardsBlock).toContain('.responsive-cards td.col-select,');
    expect(cardsBlock).toContain('.responsive-cards .case-row > td {');
    expect(cardsBlock).toMatch(/\.responsive-cards td\.col-select,[\s\S]*?grid-template-columns:\s*minmax\(0, 1fr\)/);
    expect(cardsBlock).toMatch(/\.responsive-cards td\.col-select > \*,\s*\.responsive-cards \.case-row > td > \*\s*\{[^}]*grid-column:\s*1/);
    expect(cardsBlock).toMatch(/\.responsive-cards td\.col-select::before,\s*\.responsive-cards \.case-row > td::before\s*\{[^}]*display:\s*none/);
  });
});

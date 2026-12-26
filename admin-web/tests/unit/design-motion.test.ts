import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';

// Contract tests for the Admin console motion / focus / state-feedback layer.
// They pin the reduced-motion, keyboard-only focus, compositor-only and
// same-origin guarantees so future style edits cannot quietly regress them.
describe('admin-web motion, focus and reduced-motion contracts', () => {
  const css = readFileSync(resolve(__dirname, '../../src/styles.css'), 'utf8');
  const motionStart = css.lastIndexOf('/* ---------- Motion, focus and state feedback ---------- */');
  const tail = motionStart >= 0 ? css.slice(motionStart) : '';

  it('declares one shared easing/duration scale on :root for both themes', () => {
    const root = css.match(/:root\s*\{([^}]*)\}/)?.[1] ?? '';
    expect(root).toMatch(/--ease-out:\s*cubic-bezier\(0\.2,\s*0\.7,\s*0\.2,\s*1\);/);
    expect(root).toMatch(/--ease-in-out:\s*cubic-bezier\(0\.4,\s*0,\s*0\.2,\s*1\);/);
    expect(root).toMatch(/--motion-fast:\s*120ms;/);
    expect(root).toMatch(/--motion-base:\s*160ms;/);
    expect(root).toMatch(/--motion-slow:\s*200ms;/);
    expect(css).toMatch(/--skeleton-sheen:\s*rgb\(255 255 255 \/ 0\.8\);/);
    expect(css).toMatch(/--skeleton-sheen:\s*rgb\(255 255 255 \/ 0\.08\);/);
    // Navigation, buttons, tabs, rows and KPI links ease with the shared tokens.
    expect(tail).toMatch(/\.navlink\s*\{[^}]*transition:\s*background-color var\(--motion-base\) var\(--ease-out\), color var\(--motion-base\) var\(--ease-out\),\s*transform var\(--motion-fast\) var\(--ease-out\);/);
    expect(tail).toMatch(/\.btn\s*\{[^}]*transition:[^}]*transform var\(--motion-fast\) var\(--ease-out\);/);
    expect(tail).toMatch(/tbody tr,\s*td\.col-actions\s*\{\s*transition:\s*background-color var\(--motion-base\) var\(--ease-out\);\s*\}/);
    expect(tail).toMatch(/\.navlink \.nav-ico\s*\{\s*transition:\s*color var\(--motion-base\) var\(--ease-out\);\s*\}/);
  });

  it('keeps keyboard focus two-tone and pointer focus ring-free', () => {
    expect(tail).toMatch(
      /:is\(a, button, summary, \[role="tab"\], \[role="option"\], \[role="button"\]\):focus-visible,\s*:is\(input\[type="checkbox"\], input\[type="radio"\]\):focus-visible\s*\{\s*outline:\s*2px solid var\(--primary\);\s*outline-offset:\s*2px;\s*box-shadow:\s*0 0 0 2px var\(--surface\);\s*\}/,
    );
    // Filled buttons keep the surface gap instead of dropping the shadow.
    const filled = css.match(/\.btn\.primary:focus-visible,\s*\.btn\.danger:focus-visible\s*\{([^}]*)\}/)?.[1] ?? '';
    expect(filled).toMatch(/outline:\s*2px solid var\(--primary\);/);
    expect(filled).toMatch(/box-shadow:\s*0 0 0 2px var\(--surface\);/);
    expect(filled).not.toMatch(/box-shadow:\s*none;/);
    // Text fields keep their visible border + two-tone --focus ring.
    expect(css).toMatch(/\.input:focus, \.select:focus, \.textarea:focus\s*\{\s*outline:\s*2px solid transparent;\s*outline-offset:\s*2px;\s*border-color:\s*var\(--primary\);\s*box-shadow:\s*var\(--focus\);/);
    // The motion layer never re-introduces a pointer `:focus` ring or removes outlines.
    expect(tail).not.toMatch(/(?<!-visible)(?<!-within):focus\s*\{/);
    expect(tail).not.toMatch(/outline:\s*(?:none|0)\b/);
  });

  it('gates every overlay reveal, shimmer and press-scale behind prefers-reduced-motion: no-preference', () => {
    const noPreference = tail.match(/@media \(prefers-reduced-motion: no-preference\)/g) ?? [];
    expect(noPreference.length).toBeGreaterThanOrEqual(2);
    expect(tail).toMatch(/@media \(prefers-reduced-motion: no-preference\)\s*\{\s*\.loading::after\s*\{[^}]*animation:\s*admin-skeleton-sweep 1\.5s linear infinite;/);
    expect(tail).toMatch(/@media \(prefers-reduced-motion: no-preference\)\s*\{\s*\.drawer-backdrop,\s*\.dialog-backdrop,\s*\.palette-backdrop\s*\{\s*animation:\s*admin-backdrop-in var\(--motion-base\) var\(--ease-out\);/);
    expect(tail).toMatch(/\.dialog\s*\{\s*animation:\s*admin-dialog-in var\(--motion-base\) var\(--ease-out\);/);
    expect(tail).toMatch(/\.palette\s*\{\s*animation:\s*admin-palette-in 150ms var\(--ease-out\);/);
    expect(tail).toMatch(/\.toast\s*\{\s*animation:\s*admin-toast-in var\(--motion-base\) var\(--ease-out\);/);
    expect(tail).toMatch(/\.btn:not\(:disabled\):active\s*\{\s*transform:\s*scale\(0\.98\);/);
    expect(tail).toMatch(/\.btn\.sm:not\(:disabled\):active\s*\{\s*transform:\s*scale\(0\.97\);/);
    expect(tail).toMatch(/a\.kpi-link:hover\s*\{\s*transform:\s*translateY\(-2px\);\s*\}/);
    // Every reveal keyframe only touches opacity/transform and is defined.
    for (const name of ['admin-backdrop-in', 'admin-dialog-in', 'admin-palette-in', 'admin-toast-in', 'admin-skeleton-sweep', 'drawer-in']) {
      expect(css).toContain(`@keyframes ${name}`);
    }
    const reveal = tail.slice(tail.indexOf('@keyframes admin-backdrop-in'), tail.indexOf('/* Two-tone keyboard focus'));
    expect(reveal).not.toMatch(/\b(width|height|top|left|margin|padding|font-size)\s*:/);
    // Outside no-preference media blocks the motion layer applies no animation
    // and no movement transform (only @keyframes definitions, stripped here).
    const withoutKeyframes = tail.replace(/@keyframes [\w-]+\s*\{[\s\S]*?\n\}/g, '');
    const withoutNoPreference = withoutKeyframes.replace(/@media \(prefers-reduced-motion: no-preference\)\s*\{[\s\S]*?\n\}/g, '');
    expect(withoutNoPreference).not.toMatch(/(?:^|[;{\s])animation(?:-name)?\s*:/);
    expect(withoutNoPreference).not.toMatch(/transform:\s*(?:translate[XY]?\(|scale\()/);
  });

  it('shows a flat static loading track under reduced motion and neutralises new motion explicitly', () => {
    expect(css).toMatch(/\.loading::after\s*\{[^}]*background-color:\s*var\(--skeleton-track\);/);
    const reduce = css.slice(css.lastIndexOf('@media (prefers-reduced-motion: reduce)'));
    expect(reduce).toMatch(/\.drawer, \.drawer-backdrop, \.dialog, \.dialog-backdrop, \.palette, \.palette-backdrop, \.toast, \.loading::after \{\s*animation:\s*none !important;\s*\}/);
    expect(reduce).toMatch(/tbody tr, td\.col-actions, \.language-picker span, \.password-toggle \{ transition: none; \}/);
    // The global reduced-motion rule still collapses any remaining durations.
    expect(css).toMatch(/@media \(prefers-reduced-motion: reduce\)\s*\{\s*\*, \*::before, \*::after\s*\{\s*animation-duration:\s*0\.01ms !important;\s*animation-iteration-count:\s*1 !important;\s*transition-duration:\s*0\.01ms !important;/);
  });

  it('never transitions layout properties in the motion layer and only imports local fonts', () => {
    const layout = /\b(width|height|top|left|right|bottom|margin|padding|inset|block-size|inline-size|max-height|max-width|min-height|min-width|font-size)\b/;
    for (const [, raw] of tail.matchAll(/transition:\s*([^;}]+)/g)) {
      const properties = raw.split(',').map((part) => part.trim().split(/\s+/)[0]);
      for (const property of properties) {
        expect(property, `layout property ${property} must not be transitioned`).not.toMatch(layout);
      }
    }
    const imports = [...css.matchAll(/@import\s+([^;]+);/g)].map((match) => match[1].trim());
    expect(imports).toEqual(['"../../site/assets/fonts/nexa-fonts.css"']);
    expect(tail).not.toMatch(/@font-face\b/);
    expect(tail).not.toMatch(/url\(/i);
    expect(css).not.toMatch(/url\(\s*['"]?(?:https?:)?\/\//i);
  });
});

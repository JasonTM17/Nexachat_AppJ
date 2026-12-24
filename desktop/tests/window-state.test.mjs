import test from 'node:test';
import assert from 'node:assert/strict';
import fs, { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { createRequire } from 'node:module';

const require = createRequire(import.meta.url);
const {
  DEFAULT_BOUNDS,
  MIN_HEIGHT,
  MIN_WIDTH,
  WINDOW_STATE_FILE,
  clampWindowBounds,
  clampWindowStateToDisplays,
  defaultWindowBounds,
  loadWindowState,
  sanitizeWindowBounds,
  sanitizeWindowState,
  saveWindowState,
  stateFilePath,
} = require('../window-state.js');

test('window bounds validation accepts finite values and rejects corrupt or tiny geometry', () => {
  assert.deepEqual(DEFAULT_BOUNDS, { width: 1220, height: 820 });
  assert.deepEqual(sanitizeWindowBounds({ x: 10, y: 20, width: 1220, height: 820 }), { x: 10, y: 20, width: 1220, height: 820 });
  assert.deepEqual(
    sanitizeWindowBounds({ x: 10.4, y: 20.6, width: 1220.2, height: 820.8 }),
    { x: 10, y: 21, width: 1220, height: 821 },
  );
  for (const bad of [
    null, undefined, 'x', [], {}, { x: 0, y: 0, width: 1220 },
    { x: '0', y: 0, width: 1220, height: 820 },
    { x: Number.NaN, y: 0, width: 1220, height: 820 },
    { x: 0, y: 0, width: Infinity, height: 820 },
    { x: 0, y: 0, width: MIN_WIDTH - 1, height: MIN_HEIGHT },
    { x: 0, y: 0, width: 1220, height: MIN_HEIGHT - 1 },
    { x: 0, y: 0, width: 200000, height: 820 },
    { x: 2000000, y: 0, width: 1220, height: 820 },
  ]) {
    assert.equal(sanitizeWindowBounds(bad), null, JSON.stringify(bad));
  }
  assert.deepEqual(
    sanitizeWindowState({ bounds: { x: 1, y: 2, width: 800, height: 600 }, maximized: true }),
    { bounds: { x: 1, y: 2, width: 800, height: 600 }, maximized: true },
  );
  assert.deepEqual(sanitizeWindowState({ bounds: 'bad', maximized: 'yes' }), { bounds: null, maximized: false });
  assert.deepEqual(sanitizeWindowState(null), { bounds: null, maximized: false });
});

test('window state round-trips under userData and tolerates missing, corrupt and oversized files', () => {
  const dir = mkdtempSync(path.join(tmpdir(), 'nexachat-window-state-'));
  try {
    const app = { getPath: (name) => (name === 'userData' ? dir : null) };
    assert.equal(stateFilePath(app), path.join(dir, WINDOW_STATE_FILE));
    assert.deepEqual(loadWindowState({ app, fs }), { bounds: null, maximized: false });

    const state = { bounds: { x: -120, y: 40, width: 1000, height: 700 }, maximized: true };
    assert.equal(saveWindowState({ app, fs, state }), true);
    assert.deepEqual(JSON.parse(readFileSync(path.join(dir, WINDOW_STATE_FILE), 'utf8')), state);
    assert.deepEqual(loadWindowState({ app, fs }), state);

    assert.equal(
      saveWindowState({ app, fs, state: { bounds: { x: 0, y: 0, width: 10, height: 10 } } }),
      false,
      'invalid geometry is never persisted',
    );
    assert.deepEqual(JSON.parse(readFileSync(path.join(dir, WINDOW_STATE_FILE), 'utf8')), state);

    writeFileSync(path.join(dir, WINDOW_STATE_FILE), '{not json', 'utf8');
    assert.deepEqual(loadWindowState({ app, fs }), { bounds: null, maximized: false });

    writeFileSync(path.join(dir, WINDOW_STATE_FILE), 'x'.repeat(5000), 'utf8');
    assert.deepEqual(loadWindowState({ app, fs }), { bounds: null, maximized: false });

    writeFileSync(
      path.join(dir, WINDOW_STATE_FILE),
      JSON.stringify({ bounds: { x: 'bad' }, maximized: true }),
      'utf8',
    );
    assert.deepEqual(loadWindowState({ app, fs }), { bounds: null, maximized: true });

    assert.deepEqual(loadWindowState({ app: {}, fs }), { bounds: null, maximized: false });
    assert.deepEqual(loadWindowState(), { bounds: null, maximized: false });
    assert.equal(saveWindowState(), false);
    assert.equal(
      saveWindowState({ app: { getPath: () => { throw new Error('no dir'); } }, fs, state }),
      false,
    );
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('restored bounds clamp onto the visible display and off-screen windows center safely', () => {
  const primary = { workArea: { x: 0, y: 0, width: 1920, height: 1040 } };
  const secondary = { workArea: { x: -1280, y: 0, width: 1280, height: 1024 } };

  assert.deepEqual(
    clampWindowBounds({ x: 5000, y: 5000, width: 1220, height: 820 }, [primary], primary),
    { x: 350, y: 110, width: 1220, height: 820 },
    'off-screen bounds center on the primary work area',
  );
  assert.deepEqual(
    clampWindowBounds({ x: 10, y: 20, width: 3000, height: 2000 }, [primary], primary),
    { x: 0, y: 0, width: 1920, height: 1040 },
    'oversized windows shrink to the work area',
  );
  assert.deepEqual(
    clampWindowBounds({ x: 1500, y: 900, width: 1000, height: 700 }, [primary], primary),
    { x: 920, y: 340, width: 1000, height: 700 },
    'partially visible windows clamp inside the work area',
  );
  assert.deepEqual(
    clampWindowBounds({ x: -1200, y: 30, width: 1000, height: 700 }, [primary, secondary], primary),
    { x: -1200, y: 30, width: 1000, height: 700 },
    'negative coordinates on a secondary display are preserved',
  );
  assert.deepEqual(
    clampWindowStateToDisplays(
      { bounds: { x: 9000, y: 9000, width: 800, height: 600 }, maximized: true },
      [primary, secondary],
      primary,
    ),
    { bounds: { x: 560, y: 220, width: 800, height: 600 }, maximized: true },
  );
  assert.deepEqual(
    clampWindowBounds({ x: 10, y: 20, width: 800, height: 600 }, [], primary),
    { x: 10, y: 20, width: 800, height: 600 },
    'unknown displays leave valid bounds untouched',
  );
  assert.deepEqual(
    clampWindowBounds({ x: 10, y: 20, width: 800, height: 600 }, [{ workArea: { width: -1 } }], null),
    { x: 10, y: 20, width: 800, height: 600 },
  );
  assert.equal(clampWindowBounds({ x: 1 }, [primary], primary), null);
  assert.deepEqual(clampWindowStateToDisplays(null, [primary], primary), { bounds: null, maximized: false });
});

test('default window bounds fit inside small or scaled primary work areas and center otherwise', () => {
  assert.deepEqual(defaultWindowBounds([], null), { ...DEFAULT_BOUNDS });
  assert.deepEqual(defaultWindowBounds(null, null), { ...DEFAULT_BOUNDS });
  assert.deepEqual(
    defaultWindowBounds([{ workArea: { width: -1 } }], null),
    { ...DEFAULT_BOUNDS },
    'invalid display geometry falls back to the default size',
  );

  const primary = { workArea: { x: 0, y: 0, width: 1920, height: 1040 } };
  assert.deepEqual(
    defaultWindowBounds([primary], primary),
    { x: 350, y: 110, width: 1220, height: 820 },
    'default size is centered on a large primary display',
  );

  const scaled = { workArea: { x: 0, y: 0, width: 1093, height: 614 } };
  assert.deepEqual(
    defaultWindowBounds([scaled], scaled),
    { x: 0, y: 0, width: 1093, height: 614 },
    '1366x768 at 125% scaling fits the whole default window',
  );

  const shortDisplay = { workArea: { x: 0, y: 0, width: 1366, height: 728 } };
  assert.deepEqual(
    defaultWindowBounds([shortDisplay], shortDisplay),
    { x: 73, y: 0, width: 1220, height: 728 },
    'only the overflowing dimension shrinks',
  );

  const secondary = { workArea: { x: 1920, y: 0, width: 1920, height: 1040 } };
  assert.deepEqual(
    defaultWindowBounds([primary, secondary], secondary),
    { x: 2270, y: 110, width: 1220, height: 820 },
    'centers on the primary display even when another display is listed first',
  );
  assert.deepEqual(
    defaultWindowBounds([primary], null),
    { x: 350, y: 110, width: 1220, height: 820 },
    'falls back to the first usable display when primary is unknown',
  );
});

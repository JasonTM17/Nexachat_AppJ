import test from 'node:test';
import assert from 'node:assert/strict';
import Module from 'node:module';
import { createRequire } from 'node:module';
import { EventEmitter } from 'node:events';
import { pathToFileURL } from 'node:url';

const require = createRequire(import.meta.url);
const MAIN_PATH = require.resolve('../main.js');

function createElectronHarness() {
  const appEmitter = new EventEmitter();
  const createdWindows = [];
  const ipcListeners = new Map();
  let whenReadyPromise = null;

  class FakeWebContents extends EventEmitter {
    constructor(win) {
      super();
      this._win = win;
      this._url = 'https://nexachat.io.vn/social/';
      this.session = {
        setPermissionRequestHandler() {},
        setPermissionCheckHandler() {},
      };
    }
    getURL() {
      return this._url;
    }
    setWindowOpenHandler() {}
    reload() {}
  }

  class FakeBrowserWindow extends EventEmitter {
    constructor() {
      super();
      this._destroyed = false;
      this._minimized = false;
      this._visible = true;
      this.focusCount = 0;
      this.restoreCount = 0;
      this.showCount = 0;
      this.loadFileCalls = [];
      this.loadUrlCalls = [];
      this.nextLoadUrlReject = null;
      this.webContents = new FakeWebContents(this);
      createdWindows.push(this);
    }
    isDestroyed() {
      return this._destroyed;
    }
    isMinimized() {
      return this._minimized;
    }
    isVisible() {
      return this._visible;
    }
    restore() {
      this._minimized = false;
      this.restoreCount += 1;
    }
    show() {
      this._visible = true;
      this.showCount += 1;
    }
    focus() {
      this.focusCount += 1;
    }
    setBadgeCount() {}
    setOverlayIcon() {}
    loadURL(url) {
      this.loadUrlCalls.push(url);
      this.webContents._url = url;
      if (this.nextLoadUrlReject) {
        const err = this.nextLoadUrlReject;
        this.nextLoadUrlReject = null;
        return Promise.reject(err);
      }
      return Promise.resolve();
    }
    loadFile(filePath, options) {
      this.loadFileCalls.push({ filePath, options });
      const params = new URLSearchParams(options?.query || {});
      this.webContents._url = `${pathToFileURL(filePath).href}?${params.toString()}`;
      return Promise.resolve();
    }
  }

  class FakeTray extends EventEmitter {
    setToolTip() {}
    setContextMenu() {}
  }

  const fakeElectron = {
    app: Object.assign(appEmitter, {
      getLocale: () => 'en-US',
      getVersion: () => '1.0.0',
      requestSingleInstanceLock: () => true,
      quit() {},
      whenReady() {
        if (!whenReadyPromise) whenReadyPromise = Promise.resolve();
        return whenReadyPromise;
      },
      setBadgeCount() {},
      dock: { setBadge() {} },
    }),
    BrowserWindow: FakeBrowserWindow,
    Menu: {
      buildFromTemplate: (t) => t,
      setApplicationMenu() {},
    },
    Tray: FakeTray,
    dialog: {
      showMessageBox: () => Promise.resolve({ response: 2 }),
    },
    ipcMain: {
      on(channel, fn) {
        ipcListeners.set(channel, fn);
      },
      handle() {},
    },
    nativeImage: {
      createFromPath: () => ({ resize: () => ({}) }),
    },
    nativeTheme: { shouldUseDarkColors: false },
    shell: {
      openExternal: () => Promise.resolve(),
    },
  };

  const originalLoad = Module._load;
  Module._load = function patchedLoad(request, parent, isMain) {
    if (request === 'electron') return fakeElectron;
    return originalLoad.call(this, request, parent, isMain);
  };

  delete require.cache[MAIN_PATH];
  try {
    require(MAIN_PATH);
  } finally {
    Module._load = originalLoad;
  }

  return {
    app: fakeElectron.app,
    createdWindows,
    ipcListeners,
    waitReady: () => whenReadyPromise.then(() => new Promise((r) => setImmediate(r))),
  };
}

test('child-process-gone loads crash offline page and activate restores or recreates mainWindow (WD-12)', async () => {
  const harness = createElectronHarness();
  await harness.waitReady();

  assert.equal(harness.createdWindows.length, 1);
  const win = harness.createdWindows[0];

  // Utility/GPU or clean-exit events must not send main window to crash page.
  harness.app.emit('child-process-gone', {}, { type: 'Utility', reason: 'crashed' });
  harness.app.emit('child-process-gone', {}, { type: 'GPU', reason: 'crashed' });
  harness.app.emit('child-process-gone', {}, { type: 'NetworkService', reason: 'clean-exit' });
  assert.equal(win.loadFileCalls.length, 0);

  // Unexpected child process termination routes to offline recovery page with reason=crash.
  harness.app.emit('child-process-gone', {}, { type: 'NetworkService', reason: 'crashed' });
  assert.equal(win.loadFileCalls.length, 1);
  assert.deepEqual(win.loadFileCalls[0].options, { query: { reason: 'crash' } });

  // activate restores minimized window and focuses it; recreates window if destroyed.
  win._minimized = true;
  harness.app.emit('activate');
  assert.equal(win.restoreCount, 1);
  assert.equal(win.focusCount, 1);

  win._destroyed = true;
  harness.app.emit('activate');
  assert.equal(harness.createdWindows.length, 2);
});

test('cold offline did-fail-load omits retryFailed and explicit retry-online failure sets retryFailed=1 (WD-17)', async () => {
  const harness = createElectronHarness();
  await harness.waitReady();

  const win = harness.createdWindows[0];
  win.webContents.emit(
    'did-fail-load',
    {},
    -106,
    'ERR_INTERNET_DISCONNECTED',
    'https://nexachat.io.vn/social/',
    true,
  );
  assert.equal(win.loadFileCalls.length, 1);
  assert.deepEqual(win.loadFileCalls[0].options, { query: { reason: 'offline' } });

  // Allow offline load promise microtask to clear offlineLoadPending.
  await new Promise((r) => setImmediate(r));

  const retryHandler = harness.ipcListeners.get('nexachat:retry-online');
  assert.equal(typeof retryHandler, 'function');

  // Simulate retry-online where loadURL fails with did-fail-load before settling.
  retryHandler({ senderFrame: { url: win.webContents.getURL() } });
  win.webContents.emit(
    'did-fail-load',
    {},
    -106,
    'ERR_INTERNET_DISCONNECTED',
    'https://nexachat.io.vn/social/',
    true,
  );
  assert.equal(win.loadFileCalls.length, 2);
  assert.deepEqual(win.loadFileCalls[1].options, {
    query: { reason: 'offline', retryFailed: '1' },
  });
});

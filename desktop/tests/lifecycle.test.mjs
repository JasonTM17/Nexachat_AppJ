import test from 'node:test';
import assert from 'node:assert/strict';
import Module from 'node:module';
import { createRequire } from 'node:module';
import { EventEmitter } from 'node:events';
import { pathToFileURL } from 'node:url';
import { mkdtempSync, readFileSync, rmSync, writeFileSync, existsSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';

const require = createRequire(import.meta.url);
const MAIN_PATH = require.resolve('../main.js');

function createElectronHarness({ userDataDir = null, displays = null, nativeThemeDark = false } = {}) {
  const appEmitter = new EventEmitter();
  const createdWindows = [];
  const createdTrays = [];
  const externalOpened = [];
  const dialogCalls = [];
  const ipcListeners = new Map();
  const ipcHandlers = new Map();
  const menuPopups = [];
  const applicationMenus = [];
  const clipboardWrites = [];
  let dialogHandler = () => Promise.resolve({ response: 2 });
  let openExternalHandler = (url) => {
    externalOpened.push(url);
    return Promise.resolve();
  };
  let whenReadyPromise = null;
  const nativeTheme = Object.assign(new EventEmitter(), { shouldUseDarkColors: nativeThemeDark });

  class FakeWebContents extends EventEmitter {
    constructor(win) {
      super();
      this._win = win;
      this._url = 'https://nexachat.io.vn/social/';
      this.mainFrame = { get url() { return win.webContents._url; } };
      this.reloadCount = 0;
      this.hardReloadCount = 0;
      this.permissionRequestHandler = null;
      this.permissionCheckHandler = null;
      this.session = {
        setPermissionRequestHandler: (fn) => {
          this.permissionRequestHandler = fn;
        },
        setPermissionCheckHandler: (fn) => {
          this.permissionCheckHandler = fn;
        },
      };
      appEmitter.emit('web-contents-created', {}, this);
    }
    getURL() {
      return this._url;
    }
    setWindowOpenHandler() {}
    reload() {
      this.reloadCount += 1;
    }
    reloadIgnoringCache() {
      this.hardReloadCount += 1;
    }
  }

  class FakeBrowserWindow extends EventEmitter {
    constructor(options = {}) {
      super();
      this.options = options;
      this._destroyed = false;
      this._minimized = false;
      this._visible = true;
      this._maximized = false;
      this._bounds = {
        x: Number.isFinite(options.x) ? options.x : 0,
        y: Number.isFinite(options.y) ? options.y : 0,
        width: Number.isFinite(options.width) ? options.width : 1220,
        height: Number.isFinite(options.height) ? options.height : 820,
      };
      this.maximizeCount = 0;
      this.backgroundColor = options.backgroundColor;
      this.focusCount = 0;
      this.restoreCount = 0;
      this.showCount = 0;
      this.loadFileCalls = [];
      this.loadUrlCalls = [];
      this.overlayCalls = [];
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
    hide() {
      this._visible = false;
    }
    focus() {
      this.focusCount += 1;
    }
    getBounds() {
      return { ...this._bounds };
    }
    getNormalBounds() {
      return { ...this._bounds };
    }
    setBounds(next) {
      this._bounds = { ...next };
    }
    isMaximized() {
      return this._maximized;
    }
    maximize() {
      this._maximized = true;
      this.maximizeCount += 1;
    }
    unmaximize() {
      this._maximized = false;
    }
    setBackgroundColor(color) {
      this.backgroundColor = color;
      this.backgroundColors = [...(this.backgroundColors || []), color];
    }
    setBadgeCount() {}
    setOverlayIcon(icon, description) {
      this.overlayCalls.push([icon, description]);
    }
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
    constructor(icon) {
      super();
      this.icon = icon;
      this.tooltips = [];
      this.contextMenus = [];
      this._destroyed = false;
      createdTrays.push(this);
    }
    setToolTip(text) {
      this.tooltips.push(text);
    }
    setContextMenu(menu) {
      this.contextMenus.push(menu);
    }
    isDestroyed() {
      return this._destroyed;
    }
  }

  const screenDisplays = Array.isArray(displays) ? displays : [];
  const fakeElectron = {
    app: Object.assign(appEmitter, {
      getLocale: () => 'en-US',
      getVersion: () => '1.0.0',
      getPath: (name) => (name === 'userData' && userDataDir ? userDataDir : undefined),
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
      buildFromTemplate: (t) => Object.assign(t, {
        popup(options) {
          menuPopups.push({ template: t, options });
        },
      }),
      setApplicationMenu: (menu) => {
        applicationMenus.push(menu);
      },
    },
    Tray: FakeTray,
    clipboard: {
      writeText: (text) => {
        clipboardWrites.push(text);
      },
    },
    dialog: {
      showMessageBox: (...args) => {
        dialogCalls.push(args);
        return dialogHandler(...args);
      },
    },
    ipcMain: {
      on(channel, fn) {
        ipcListeners.set(channel, fn);
      },
      handle(channel, fn) {
        ipcHandlers.set(channel, fn);
      },
    },
    nativeImage: {
      createFromPath: () => ({ resize: () => ({}) }),
      createFromBitmap: (buffer, options) => ({ buffer, ...options }),
    },
    nativeTheme,
    screen: {
      getAllDisplays: () => screenDisplays,
      getPrimaryDisplay: () => screenDisplays[0] || null,
    },
    shell: {
      openExternal: (url) => openExternalHandler(url),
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
    createdTrays,
    externalOpened,
    dialogCalls,
    setDialogHandler: (handler) => {
      dialogHandler = handler;
    },
    setOpenExternalHandler: (handler) => {
      openExternalHandler = handler;
    },
    nativeTheme,
    ipcListeners,
    ipcHandlers,
    menuPopups,
    applicationMenus,
    clipboardWrites,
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
  retryHandler({ sender: win.webContents, senderFrame: win.webContents.mainFrame });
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

test('editable context menu offers spelling suggestions and clipboard roles', async () => {
  const harness = createElectronHarness();
  await harness.waitReady();
  const win = harness.createdWindows[0];
  const replaced = [];
  const added = [];
  win.webContents.replaceMisspelling = (word) => replaced.push(word);
  win.webContents.session.addWordToSpellCheckerDictionary = (word) => added.push(word);
  win.webContents.emit('context-menu', {}, {
    isEditable: true,
    misspelledWord: 'helo',
    dictionarySuggestions: ['hello', 'help'],
    selectionText: 'helo',
    editFlags: { canCut: true, canCopy: true, canPaste: false, canSelectAll: true },
  });
  assert.equal(harness.menuPopups.length, 1);
  const items = harness.menuPopups[0].template;
  const labels = items.map((item) => item.label || item.type);
  assert.deepEqual(labels, ['hello', 'help', 'Add to Dictionary', 'separator', 'Cut', 'Copy', 'Paste', 'Select All']);
  assert.deepEqual(items.slice(4, 7).map((item) => item.role), ['cut', 'copy', 'paste']);
  items[0].click();
  items[2].click();
  assert.deepEqual(replaced, ['hello']);
  assert.deepEqual(added, ['helo']);
  assert.equal(items.find((item) => item.role === 'paste').enabled, false);

  // Non-editable text selection gets Copy only; empty areas pop nothing.
  win.webContents.emit('context-menu', {}, { isEditable: false, selectionText: 'hello', editFlags: {} });
  win.webContents.emit('context-menu', {}, { isEditable: false, selectionText: '', editFlags: {} });
  assert.equal(harness.menuPopups.length, 2);
  const copyItem = harness.menuPopups[1].template[0];
  assert.equal(copyItem.role, 'copy');
  assert.equal(copyItem.label, 'Copy');
});

test('window bounds and maximized state persist under userData and restore across launches', async () => {
  const dir = mkdtempSync(path.join(tmpdir(), 'nexachat-lifecycle-'));
  try {
    const first = createElectronHarness({ userDataDir: dir });
    await first.waitReady();
    const win = first.createdWindows[0];
    assert.equal(win.options.width, 1220);
    assert.equal(win.options.height, 820);
    assert.equal(win.maximizeCount, 0);

    win.setBounds({ x: 120, y: 80, width: 1000, height: 700 });
    win.maximize();
    win.emit('close', { preventDefault() {} });
    assert.deepEqual(
      JSON.parse(readFileSync(path.join(dir, 'window-state.json'), 'utf8')),
      { bounds: { x: 120, y: 80, width: 1000, height: 700 }, maximized: true },
    );

    const second = createElectronHarness({ userDataDir: dir });
    await second.waitReady();
    const restored = second.createdWindows[0];
    assert.deepEqual(
      { x: restored.options.x, y: restored.options.y, width: restored.options.width, height: restored.options.height },
      { x: 120, y: 80, width: 1000, height: 700 },
    );
    assert.equal(restored.maximizeCount, 1, 'restored maximized state is applied');
    restored.emit('close', { preventDefault() {} });
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('corrupt window state falls back to defaults and off-screen bounds clamp to the visible display', async () => {
  const dir = mkdtempSync(path.join(tmpdir(), 'nexachat-lifecycle-'));
  try {
    writeFileSync(path.join(dir, 'window-state.json'), '{broken', 'utf8');
    const corrupt = createElectronHarness({ userDataDir: dir });
    await corrupt.waitReady();
    const fallback = corrupt.createdWindows[0];
    assert.equal(fallback.options.width, 1220);
    assert.equal(fallback.options.height, 820);
    assert.equal(fallback.maximizeCount, 0);

    writeFileSync(path.join(dir, 'window-state.json'), JSON.stringify({
      bounds: { x: 9000, y: -5000, width: 3000, height: 2000 },
      maximized: false,
    }), 'utf8');
    const displays = [{ workArea: { x: 0, y: 0, width: 1920, height: 1040 } }];
    const clamped = createElectronHarness({ userDataDir: dir, displays });
    await clamped.waitReady();
    const win = clamped.createdWindows[0];
    assert.deepEqual(
      { x: win.options.x, y: win.options.y, width: win.options.width, height: win.options.height },
      { x: 0, y: 0, width: 1920, height: 1040 },
    );
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('language/theme IPC persists preferences, localizes offline recovery, and selects the boot background', async () => {
  const dir = mkdtempSync(path.join(tmpdir(), 'nexachat-lifecycle-'));
  try {
    const first = createElectronHarness({ userDataDir: dir, nativeThemeDark: true });
    await first.waitReady();
    const win = first.createdWindows[0];
    assert.equal(win.options.backgroundColor, '#151316', 'OS dark drives the default window background');

    const languageHandler = first.ipcListeners.get('nexachat:language');
    const themeHandler = first.ipcListeners.get('nexachat:theme');
    assert.equal(typeof languageHandler, 'function');
    assert.equal(typeof themeHandler, 'function');

    const fromApp = { sender: win.webContents, senderFrame: win.webContents.mainFrame };
    languageHandler({ sender: win.webContents, senderFrame: { url: 'https://evil.example/' } }, 'vi');
    languageHandler(fromApp, 'fr');
    themeHandler({ sender: win.webContents, senderFrame: { url: 'https://evil.example/' } }, 'light');
    assert.equal(existsSync(path.join(dir, 'preferences.json')), false, 'untrusted or malformed updates are ignored');

    languageHandler(fromApp, 'vi');
    themeHandler(fromApp, 'light');
    assert.deepEqual(
      JSON.parse(readFileSync(path.join(dir, 'preferences.json'), 'utf8')),
      { language: 'vi', theme: 'light' },
    );
    assert.equal(win.backgroundColor, '#f5f1f3', 'theme IPC updates the native window background');

    win.webContents.emit('did-fail-load', {}, -106, 'ERR_INTERNET_DISCONNECTED', 'https://nexachat.io.vn/social/', true);
    assert.deepEqual(win.loadFileCalls.at(-1).options, { query: { lang: 'vi', theme: 'light', reason: 'offline' } });
    win.emit('close', { preventDefault() {} });

    const second = createElectronHarness({ userDataDir: dir, nativeThemeDark: true });
    await second.waitReady();
    const relaunched = second.createdWindows[0];
    assert.equal(relaunched.options.backgroundColor, '#f5f1f3', 'stored light theme overrides OS dark at boot');
    relaunched.webContents.emit('render-process-gone', {}, { reason: 'crashed' });
    assert.deepEqual(relaunched.loadFileCalls.at(-1).options, { query: { lang: 'vi', theme: 'light', reason: 'crash' } });
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('offline recovery page language/theme IPC persists preferences while other pages stay rejected', async () => {
  const dir = mkdtempSync(path.join(tmpdir(), 'nexachat-lifecycle-'));
  try {
    const harness = createElectronHarness({ userDataDir: dir, nativeThemeDark: true });
    await harness.waitReady();
    const win = harness.createdWindows[0];
    const languageHandler = harness.ipcListeners.get('nexachat:language');
    const themeHandler = harness.ipcListeners.get('nexachat:theme');
    win.webContents._url = offlinePageUrl('reason=offline');
    const fromOffline = { sender: win.webContents, senderFrame: win.webContents.mainFrame };
    languageHandler(fromOffline, 'en');
    themeHandler(fromOffline, 'light');
    assert.deepEqual(
      JSON.parse(readFileSync(path.join(dir, 'preferences.json'), 'utf8')),
      { language: 'en', theme: 'light' },
    );
    assert.equal(win.backgroundColor, '#f5f1f3', 'theme chosen on the offline page updates the window background');

    // Auxiliary website pages and foreign senders still cannot change desktop preferences.
    win.webContents._url = 'https://nexachat.io.vn/privacy.html';
    const fromAux = { sender: win.webContents, senderFrame: win.webContents.mainFrame };
    languageHandler(fromAux, 'vi');
    themeHandler(fromAux, 'dark');
    assert.deepEqual(
      JSON.parse(readFileSync(path.join(dir, 'preferences.json'), 'utf8')),
      { language: 'en', theme: 'light' },
    );
    win.webContents._url = 'https://nexachat.io.vn/social/';
    languageHandler({ sender: {}, senderFrame: win.webContents.mainFrame }, 'vi');
    themeHandler({ sender: {}, senderFrame: win.webContents.mainFrame }, 'dark');
    assert.deepEqual(
      JSON.parse(readFileSync(path.join(dir, 'preferences.json'), 'utf8')),
      { language: 'en', theme: 'light' },
    );

    // The next offline load inherits the updated language and theme.
    win.webContents.emit('did-fail-load', {}, -106, 'ERR_INTERNET_DISCONNECTED', 'https://nexachat.io.vn/social/', true);
    assert.deepEqual(win.loadFileCalls.at(-1).options, { query: { lang: 'en', theme: 'light', reason: 'offline' } });
    win.emit('close', { preventDefault() {} });
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

function deferred() {
  let resolve;
  let reject;
  const promise = new Promise((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

test('will-navigate keeps app routes in-window and opens official auxiliary pages externally', async () => {
  const harness = createElectronHarness();
  await harness.waitReady();
  const win = harness.createdWindows[0];
  const navigate = (url) => {
    let prevented = false;
    win.webContents.emit('will-navigate', { preventDefault() { prevented = true; } }, url);
    return prevented;
  };

  assert.equal(navigate('https://nexachat.io.vn/social/#chat'), false);
  assert.equal(navigate('https://nexachat.io.vn/social'), false);
  assert.equal(navigate('https://www.nexachat.io.vn/social/'), false);
  const offlineUrl = `${pathToFileURL(path.join(path.dirname(MAIN_PATH), 'offline.html')).href}?reason=offline`;
  assert.equal(navigate(offlineUrl), true, 'renderer-initiated navigation to local offline.html is blocked (L16)');
  assert.deepEqual(harness.externalOpened, []);

  const auxiliary = [
    'https://nexachat.io.vn/download.html#lang-vi',
    'https://nexachat.io.vn/delete-account.html#lang-vi',
    'https://nexachat.io.vn/privacy.html',
    'https://nexachat.io.vn/',
  ];
  for (const url of auxiliary) {
    assert.equal(navigate(url), true, url);
  }
  assert.deepEqual(harness.externalOpened, auxiliary);

  assert.equal(navigate('https://evil.example/phish'), true);
  assert.equal(navigate('javascript:alert(1)'), true);
  assert.equal(navigate('http://nexachat.io.vn/download.html'), true);
  assert.equal(harness.externalOpened.length, auxiliary.length + 1);
  assert.equal(harness.externalOpened.at(-1), 'https://evil.example/phish');
});

test('crash and load-failure recovery is suppressed while the app is quitting', async () => {
  const harness = createElectronHarness();
  await harness.waitReady();
  const win = harness.createdWindows[0];
  harness.app.emit('before-quit');
  win.webContents.emit('did-fail-load', {}, -106, 'ERR_INTERNET_DISCONNECTED', 'https://nexachat.io.vn/social/', true);
  win.webContents.emit('render-process-gone', {}, { reason: 'killed' });
  harness.app.emit('child-process-gone', {}, { type: 'NetworkService', reason: 'killed' });
  assert.equal(win.loadFileCalls.length, 0);
});

test('a pending offline recovery load is not duplicated by concurrent crash events', async () => {
  const harness = createElectronHarness();
  await harness.waitReady();
  const win = harness.createdWindows[0];
  const originalLoadFile = win.loadFile.bind(win);
  let settlePending;
  const pendingCalls = [];
  win.loadFile = (filePath, options) => {
    pendingCalls.push({ filePath, options });
    return new Promise((resolve) => {
      settlePending = resolve;
    });
  };

  win.webContents.emit('render-process-gone', {}, { reason: 'crashed' });
  harness.app.emit('child-process-gone', {}, { type: 'NetworkService', reason: 'crashed' });
  assert.equal(pendingCalls.length, 1, 'concurrent crash events share one recovery load');

  settlePending();
  await new Promise((resolve) => setImmediate(resolve));
  win.webContents._url = 'https://nexachat.io.vn/social/';
  win.loadFile = originalLoadFile;
  win.webContents.emit('render-process-gone', {}, { reason: 'oom' });
  assert.equal(win.loadFileCalls.length, 1);
  assert.deepEqual(win.loadFileCalls[0].options, { query: { reason: 'crash' } });
});

test('a synchronous recovery load failure does not wedge later offline recovery', async () => {
  const harness = createElectronHarness();
  await harness.waitReady();
  const win = harness.createdWindows[0];
  const originalLoadFile = win.loadFile.bind(win);
  let throwOnce = true;
  win.loadFile = (...args) => {
    if (throwOnce) {
      throwOnce = false;
      throw new Error('loadFile failed');
    }
    return originalLoadFile(...args);
  };
  assert.doesNotThrow(() => {
    win.webContents.emit('did-fail-load', {}, -106, 'ERR_INTERNET_DISCONNECTED', 'https://nexachat.io.vn/social/', true);
  });
  await new Promise((resolve) => setImmediate(resolve));
  win.webContents._url = 'https://nexachat.io.vn/social/';
  win.webContents.emit('render-process-gone', {}, { reason: 'crashed' });
  assert.equal(win.loadFileCalls.length, 1);
});

test('a retry whose navigation rejects without committing reports retryFailed on the offline page', async () => {
  const harness = createElectronHarness();
  await harness.waitReady();
  const win = harness.createdWindows[0];
  const offlineUrl = `${pathToFileURL(path.join(path.dirname(MAIN_PATH), 'offline.html')).href}?reason=offline`;
  win.webContents._url = offlineUrl;
  win.loadUrlCalls.length = 0;
  // Real Electron keeps the previous committed URL when a navigation fails;
  // reject without mutating webContents._url to model that behavior.
  win.loadURL = (url) => {
    win.loadUrlCalls.push(url);
    return Promise.reject(new Error('ERR_INTERNET_DISCONNECTED'));
  };
  const retryHandler = harness.ipcListeners.get('nexachat:retry-online');
  retryHandler({ sender: win.webContents, senderFrame: win.webContents.mainFrame });
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(win.loadUrlCalls.length, 1);
  assert.equal(win.loadFileCalls.length, 1);
  assert.deepEqual(win.loadFileCalls[0].options, { query: { reason: 'offline', retryFailed: '1' } });
});

test('unresponsive prompts stay bound to their window and reset when it closes', async () => {
  const harness = createElectronHarness();
  await harness.waitReady();
  const first = harness.createdWindows[0];
  const firstPrompt = deferred();
  harness.setDialogHandler(() => firstPrompt.promise);

  first.emit('unresponsive');
  first.emit('unresponsive');
  assert.equal(harness.dialogCalls.length, 1, 'duplicate unresponsive events share one prompt');
  assert.equal(harness.dialogCalls[0][1].buttons[0], 'Reload');

  // The window closes while its prompt is still open, then a new window appears.
  first._destroyed = true;
  first.emit('closed');
  const secondPrompt = deferred();
  harness.setDialogHandler(() => secondPrompt.promise);
  harness.app.emit('activate');
  assert.equal(harness.createdWindows.length, 2);
  const second = harness.createdWindows[1];
  second.emit('unresponsive');
  assert.equal(harness.dialogCalls.length, 2, 'the new window can open its own prompt');

  // The stale prompt from the destroyed window must not act on or clear the new window's prompt.
  firstPrompt.resolve({ response: 0 });
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(second.webContents.reloadCount, 0);
  second.emit('unresponsive');
  assert.equal(harness.dialogCalls.length, 2, 'new window prompt remains open');

  secondPrompt.resolve({ response: 0 });
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(second.webContents.reloadCount, 1);
});

test('a synchronous dialog failure does not wedge future unresponsive prompts', async () => {
  const harness = createElectronHarness();
  await harness.waitReady();
  const win = harness.createdWindows[0];
  let calls = 0;
  harness.setDialogHandler(() => {
    calls += 1;
    if (calls === 1) throw new Error('dialog unavailable');
    return Promise.resolve({ response: 2 });
  });
  assert.doesNotThrow(() => win.emit('unresponsive'));
  win.emit('unresponsive');
  assert.equal(harness.dialogCalls.length, 2);
  await new Promise((resolve) => setImmediate(resolve));
});

test('unread badge updates remain independent when one platform badge API fails', async () => {
  const harness = createElectronHarness();
  await harness.waitReady();
  const win = harness.createdWindows[0];
  const tray = harness.createdTrays[0];
  assert.ok(tray, 'tray is created');
  const unread = harness.ipcListeners.get('nexachat:unread');
  assert.equal(typeof unread, 'function');
  const fromApp = { sender: win.webContents, senderFrame: win.webContents.mainFrame };

  unread({ sender: win.webContents, senderFrame: { url: 'https://evil.example/' } }, 5);
  assert.equal(tray.tooltips.at(-1), 'NexaChat', 'untrusted unread updates are ignored');

  harness.app.setBadgeCount = () => {
    throw new Error('unsupported on this desktop');
  };
  unread(fromApp, 3);
  assert.equal(tray.tooltips.at(-1), 'NexaChat (3)');
  if (process.platform === 'win32') {
    assert.equal(win.overlayCalls.at(-1)[1], '3 unread messages');
  }

  unread(fromApp, 1);
  if (process.platform === 'win32') {
    assert.equal(win.overlayCalls.at(-1)[1], '1 unread message');
  }

  unread(fromApp, 0);
  assert.equal(tray.tooltips.at(-1), 'NexaChat');
  if (process.platform === 'win32') {
    assert.equal(win.overlayCalls.at(-1)[1], '');
  }
});

function offlinePageUrl(query = 'reason=offline') {
  return `${pathToFileURL(path.join(path.dirname(MAIN_PATH), 'offline.html')).href}?${query}`;
}

function findMenuItem(menu, label) {
  for (const item of Array.isArray(menu) ? menu : []) {
    if (item.label === label) return item;
    if (Array.isArray(item.submenu)) {
      const found = findMenuItem(item.submenu, label);
      if (found) return found;
    }
  }
  return null;
}

test('a newer retry supersedes a still-pending retry without a stale retryFailed page', async () => {
  const harness = createElectronHarness();
  await harness.waitReady();
  const win = harness.createdWindows[0];
  const offlineUrl = offlinePageUrl();
  win.webContents._url = offlineUrl;
  win.loadUrlCalls.length = 0;
  const attempts = [];
  win.loadURL = (url) => {
    win.loadUrlCalls.push(url);
    return new Promise((resolve, reject) => attempts.push({ resolve, reject }));
  };
  const retryHandler = harness.ipcListeners.get('nexachat:retry-online');

  // First click, then the 8s watchdog re-enables Retry and the user clicks again.
  const fromOffline = { sender: win.webContents, senderFrame: win.webContents.mainFrame };
  retryHandler(fromOffline);
  retryHandler(fromOffline);
  assert.equal(attempts.length, 2);

  // The superseded first navigation rejects with ERR_ABORTED; it must not
  // abort the second attempt or show the retryFailed page.
  attempts[0].reject(new Error('ERR_ABORTED'));
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(win.loadFileCalls.length, 0, 'superseded attempt must not load the offline page');
  assert.equal(win.loadUrlCalls.length, 2);

  // The second attempt succeeds.
  win.webContents._url = 'https://nexachat.io.vn/social/';
  attempts[1].resolve();
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(win.loadFileCalls.length, 0);

  // A later genuine failure of the newest attempt still reports retryFailed.
  win.webContents._url = offlineUrl;
  win.loadURL = (url) => {
    win.loadUrlCalls.push(url);
    return Promise.reject(new Error('ERR_INTERNET_DISCONNECTED'));
  };
  retryHandler(fromOffline);
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(win.loadFileCalls.length, 1);
  assert.deepEqual(win.loadFileCalls[0].options, { query: { reason: 'offline', retryFailed: '1' } });
});

test('a retry rejection from a closed window cannot send a replacement window to the offline page', async () => {
  const harness = createElectronHarness();
  await harness.waitReady();
  const offlineUrl = offlinePageUrl();
  const first = harness.createdWindows[0];
  first.webContents._url = offlineUrl;
  let rejectFirst;
  first.loadURL = (url) => {
    first.loadUrlCalls.push(url);
    return new Promise((_resolve, reject) => {
      rejectFirst = reject;
    });
  };
  harness.ipcListeners.get('nexachat:retry-online')({ sender: first.webContents, senderFrame: first.webContents.mainFrame });
  first._destroyed = true;
  first.emit('closed');
  harness.app.emit('activate');
  assert.equal(harness.createdWindows.length, 2);
  const second = harness.createdWindows[1];

  rejectFirst(new Error('ERR_INTERNET_DISCONNECTED'));
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(second.loadFileCalls.length, 0, 'stale retry must not replace the new window with the offline page');
});

test('default window bounds fit and center inside small or scaled primary work areas', async () => {
  // 1366x768 at 125% scaling exposes a ~1093x614 DIP work area.
  const displays = [{ workArea: { x: 0, y: 0, width: 1093, height: 614 } }];
  const harness = createElectronHarness({ displays });
  await harness.waitReady();
  const win = harness.createdWindows[0];
  assert.deepEqual(
    { x: win.options.x, y: win.options.y, width: win.options.width, height: win.options.height },
    { x: 0, y: 0, width: 1093, height: 614 },
  );
});

test('Reload and Force Reload retry the app from the recovery page instead of reloading the error page', async () => {
  const harness = createElectronHarness();
  await harness.waitReady();
  const win = harness.createdWindows[0];
  const menu = harness.applicationMenus.at(-1);
  const reload = findMenuItem(menu, 'Reload');
  const forceReload = findMenuItem(menu, 'Force Reload');
  assert.ok(reload, 'Reload menu item exists');
  assert.ok(forceReload, 'Force Reload menu item exists');
  assert.equal(reload.accelerator, 'CmdOrCtrl+R');
  assert.equal(forceReload.accelerator, 'CmdOrCtrl+Shift+R');

  reload.click(reload, win);
  assert.equal(win.webContents.reloadCount, 1);
  forceReload.click(forceReload, win);
  assert.equal(win.webContents.hardReloadCount, 1);

  const offlineUrl = offlinePageUrl('reason=crash');
  win.webContents._url = offlineUrl;
  win.loadUrlCalls.length = 0;
  reload.click(reload, win);
  assert.equal(win.webContents.reloadCount, 1, 'the recovery page itself is not simply reloaded');
  assert.deepEqual(win.loadUrlCalls, ['https://nexachat.io.vn/social/']);

  // Force Reload on the recovery page also retries; the item works without a window argument.
  win.webContents._url = offlineUrl;
  win.loadUrlCalls.length = 0;
  forceReload.click(forceReload);
  assert.deepEqual(win.loadUrlCalls, ['https://nexachat.io.vn/social/']);
  assert.equal(win.webContents.hardReloadCount, 1);
});

test('context menu opens and copies safe links and ignores unsafe link targets', async () => {
  const harness = createElectronHarness();
  await harness.waitReady();
  const win = harness.createdWindows[0];
  win.webContents.emit('context-menu', {}, {
    isEditable: false,
    selectionText: '',
    linkURL: 'https://example.org/docs?q=1',
  });
  assert.equal(harness.menuPopups.length, 1);
  const items = harness.menuPopups[0].template;
  assert.deepEqual(items.map((item) => item.label || item.type), ['Open Link', 'Copy Link Address']);
  items[0].click();
  items[1].click();
  assert.deepEqual(harness.externalOpened, ['https://example.org/docs?q=1']);
  assert.deepEqual(harness.clipboardWrites, ['https://example.org/docs?q=1']);

  // Selected link text keeps the copy action after the link actions.
  win.webContents.emit('context-menu', {}, {
    isEditable: false,
    selectionText: 'docs',
    linkURL: 'https://example.org/docs',
    editFlags: {},
  });
  assert.equal(harness.menuPopups.length, 2);
  assert.deepEqual(
    harness.menuPopups[1].template.map((item) => item.label || item.type),
    ['Open Link', 'Copy Link Address', 'separator', 'Copy'],
  );

  // Unsafe, insecure or credential-bearing links never produce actions or pop a menu.
  for (const linkURL of [
    'javascript:alert(1)',
    'http://example.org/',
    'https://user:pass@example.org/',
    'file:///etc/passwd',
  ]) {
    win.webContents.emit('context-menu', {}, { isEditable: false, selectionText: '', linkURL });
  }
  assert.equal(harness.menuPopups.length, 2);
});

test('main-frame load failures without a validated URL still recover instead of leaving a blank window', async () => {
  const harness = createElectronHarness();
  await harness.waitReady();
  const win = harness.createdWindows[0];
  win.webContents.emit('did-fail-load', {}, -106, 'ERR_INTERNET_DISCONNECTED', '', true);
  assert.equal(win.loadFileCalls.length, 1);
  assert.deepEqual(win.loadFileCalls[0].options, { query: { reason: 'offline' } });
  await new Promise((resolve) => setImmediate(resolve));

  // Once the offline page is committed, a URL-less failure must not reload it in a loop.
  win.webContents.emit('did-fail-load', {}, -106, 'ERR_INTERNET_DISCONNECTED', '', true);
  assert.equal(win.loadFileCalls.length, 1);
});

test('language changes relabel the application menu and tray together', async () => {
  const dir = mkdtempSync(path.join(tmpdir(), 'nexachat-lifecycle-'));
  try {
    const harness = createElectronHarness({ userDataDir: dir });
    await harness.waitReady();
    const tray = harness.createdTrays[0];
    assert.equal(findMenuItem(harness.applicationMenus.at(-1), 'Reload').label, 'Reload');

    const languageHandler = harness.ipcListeners.get('nexachat:language');
    const unreadHandler = harness.ipcListeners.get('nexachat:unread');
    const fromApp = { sender: harness.createdWindows[0].webContents, senderFrame: harness.createdWindows[0].webContents.mainFrame };
    unreadHandler(fromApp, 3);
    languageHandler(fromApp, 'vi');
    if (process.platform === 'win32') {
      assert.equal(harness.createdWindows[0].overlayCalls.at(-1)[1], '3 tin nhắn chưa đọc');
    }
    const menu = harness.applicationMenus.at(-1);
    const edit = findMenuItem(menu, 'Chỉnh sửa');
    assert.ok(edit, 'Edit menu is localized regardless of platform menu order');
    const view = findMenuItem(menu, 'Xem');
    assert.ok(view, 'View menu is localized');
    const reload = findMenuItem(menu, 'Tải lại');
    assert.ok(reload, 'Reload item is localized');
    assert.equal(reload.accelerator, 'CmdOrCtrl+R');
    assert.deepEqual(
      tray.contextMenus.at(-1).map((item) => item.label || item.type),
      ['Mở NexaChat', 'Kiểm tra cập nhật…', 'separator', 'Thoát'],
    );
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('permission handlers reject opaque and cross-origin embeddingOrigin (M1)', async () => {
  const harness = createElectronHarness();
  await harness.waitReady();
  const win = harness.createdWindows[0];
  const results = [];
  win.webContents.permissionRequestHandler(
    win.webContents,
    'media',
    (granted) => results.push(granted),
    { requestingUrl: 'https://nexachat.io.vn/social/', embeddingOrigin: 'https://evil.example.com' },
  );
  win.webContents.permissionRequestHandler(
    win.webContents,
    'media',
    (granted) => results.push(granted),
    { requestingUrl: 'https://nexachat.io.vn/social/', securityOrigin: 'null' },
  );
  win.webContents.permissionRequestHandler(
    win.webContents,
    'media',
    (granted) => results.push(granted),
    { requestingUrl: 'https://nexachat.io.vn/social/', securityOrigin: 'https://nexachat.io.vn' },
  );
  assert.deepEqual(results, [false, false, true]);
  assert.equal(
    win.webContents.permissionCheckHandler(
      win.webContents,
      'media',
      'https://nexachat.io.vn',
      { embeddingOrigin: 'https://evil.example.com' },
    ),
    false,
  );
  assert.equal(
    win.webContents.permissionCheckHandler(
      win.webContents,
      'media',
      'https://nexachat.io.vn',
      { securityOrigin: 'null' },
    ),
    false,
  );
  assert.equal(
    win.webContents.permissionCheckHandler(
      win.webContents,
      'media',
      'https://nexachat.io.vn',
      { securityOrigin: 'https://nexachat.io.vn' },
    ),
    true,
  );
});

test('will-frame-navigate blocks foreign subframes without openExternal and will-attach-webview is prevented (M2)', async () => {
  const harness = createElectronHarness();
  await harness.waitReady();
  const win = harness.createdWindows[0];
  assert.equal(win.options.webPreferences.webviewTag, false);

  let foreignPrevented = 0;
  win.webContents.emit('will-frame-navigate', {
    url: 'https://evil.example.com/frame',
    isMainFrame: false,
    preventDefault() { foreignPrevented += 1; },
  });
  assert.equal(foreignPrevented, 1);
  assert.deepEqual(harness.externalOpened, []);

  let allowedPrevented = 0;
  win.webContents.emit('will-frame-navigate', {
    url: 'https://nexachat.io.vn/embed/player',
    isMainFrame: false,
    preventDefault() { allowedPrevented += 1; },
  });
  assert.equal(allowedPrevented, 0);

  let mainPrevented = 0;
  win.webContents.emit('will-frame-navigate', {
    url: 'https://evil.example.com/main',
    isMainFrame: true,
    preventDefault() { mainPrevented += 1; },
  });
  assert.equal(mainPrevented, 0, 'main frame navigation is delegated to will-navigate');

  let webviewPrevented = 0;
  win.webContents.emit('will-attach-webview', {
    preventDefault() { webviewPrevented += 1; },
  });
  assert.equal(webviewPrevented, 1);
});

test('IPC handlers require mainWindow mainFrame and appropriate URL scope (M3, L14)', async () => {
  const harness = createElectronHarness();
  await harness.waitReady();
  const win = harness.createdWindows[0];
  const tray = harness.createdTrays[0];
  const unread = harness.ipcListeners.get('nexachat:unread');
  const retryOnline = harness.ipcListeners.get('nexachat:retry-online');
  const openExternal = harness.ipcHandlers.get('nexachat:open-external');
  const googleOAuth = harness.ipcHandlers.get('nexachat:google-oauth');
  const googleCancel = harness.ipcHandlers.get('nexachat:google-oauth-cancel');

  // Wrong sender, subframe, and auxiliary allowed-origin URL are all rejected.
  unread({ sender: {}, senderFrame: win.webContents.mainFrame }, 9);
  unread({ sender: win.webContents, senderFrame: { url: 'https://nexachat.io.vn/social/' } }, 9);
  const auxFrame = { url: 'https://nexachat.io.vn/privacy.html' };
  const originalMainFrame = win.webContents.mainFrame;
  win.webContents.mainFrame = auxFrame;
  unread({ sender: win.webContents, senderFrame: auxFrame }, 9);
  assert.equal(tray.tooltips.at(-1), 'NexaChat');
  assert.equal(await openExternal({ sender: win.webContents, senderFrame: auxFrame }, 'https://example.org/'), false);
  assert.deepEqual(await googleOAuth({ sender: win.webContents, senderFrame: auxFrame }, {}), { ok: false, errorCode: 'GOOGLE_UNAVAILABLE' });
  assert.equal(await googleCancel({ sender: win.webContents, senderFrame: auxFrame }), false);
  win.webContents.mainFrame = originalMainFrame;

  // retry-online rejects app-shell URL and only accepts offline.html on mainWindow.mainFrame.
  win.loadUrlCalls.length = 0;
  retryOnline({ sender: win.webContents, senderFrame: win.webContents.mainFrame });
  assert.equal(win.loadUrlCalls.length, 0);

  const offlineUrl = offlinePageUrl();
  win.webContents._url = offlineUrl;
  retryOnline({ sender: {}, senderFrame: win.webContents.mainFrame });
  retryOnline({ sender: win.webContents, senderFrame: { url: offlineUrl } });
  assert.equal(win.loadUrlCalls.length, 0);
  retryOnline({ sender: win.webContents, senderFrame: win.webContents.mainFrame });
  assert.equal(win.loadUrlCalls.length, 1);

  // open-external catches shell.openExternal failures and returns false (L14).
  win.webContents._url = 'https://nexachat.io.vn/social/';
  assert.equal(await openExternal({ sender: win.webContents, senderFrame: win.webContents.mainFrame }, 'https://example.org/ok'), true);
  harness.setOpenExternalHandler(() => Promise.reject(new Error('no handler')));
  assert.equal(await openExternal({ sender: win.webContents, senderFrame: win.webContents.mainFrame }, 'https://example.org/fail'), false);
});

test('initial loadURL errors and closed-window offline tokens cannot affect a replacement window (M5)', async () => {
  const harness = createElectronHarness();
  await harness.waitReady();
  const first = harness.createdWindows[0];
  let rejectPendingOffline;
  first.loadFile = () => new Promise((_resolve, reject) => {
    rejectPendingOffline = reject;
  });
  first.webContents.emit('render-process-gone', {}, { reason: 'crashed' });
  first._destroyed = true;
  first.emit('closed');

  // Create a replacement window while first window's offline loadFile is still pending.
  harness.app.emit('activate');
  assert.equal(harness.createdWindows.length, 2);
  const second = harness.createdWindows[1];

  // Stale events from first window must be ignored.
  first.webContents.emit('did-fail-load', {}, -106, 'ERR_INTERNET_DISCONNECTED', 'https://nexachat.io.vn/social/', true);
  first.webContents.emit('render-process-gone', {}, { reason: 'oom' });
  rejectPendingOffline(new Error('aborted'));
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(second.loadFileCalls.length, 0);

  // Replacement window can immediately enter offline recovery even though first loadFile stayed pending.
  second.webContents.emit('render-process-gone', {}, { reason: 'crashed' });
  assert.equal(second.loadFileCalls.length, 1);

  // Synchronous throw from initial loadURL during window creation recovers cleanly.
  const originalLoadURL = harness.createdWindows[0].constructor.prototype.loadURL;
  harness.createdWindows[0].constructor.prototype.loadURL = function throwingLoadURL() {
    throw new Error('sync loadURL failure');
  };
  try {
    second._destroyed = true;
    second.emit('closed');
    assert.doesNotThrow(() => harness.app.emit('activate'));
    await new Promise((resolve) => setImmediate(resolve));
    const third = harness.createdWindows[2];
    assert.equal(third.loadFileCalls.length, 1);
    assert.deepEqual(third.loadFileCalls[0].options, { query: { reason: 'offline' } });
  } finally {
    harness.createdWindows[0].constructor.prototype.loadURL = originalLoadURL;
  }
});

test('system theme clears persisted override and follows nativeTheme updated events (L8)', async () => {
  const dir = mkdtempSync(path.join(tmpdir(), 'nexachat-lifecycle-'));
  try {
    const harness = createElectronHarness({ userDataDir: dir, nativeThemeDark: false });
    await harness.waitReady();
    const win = harness.createdWindows[0];
    const themeHandler = harness.ipcListeners.get('nexachat:theme');
    const fromApp = { sender: win.webContents, senderFrame: win.webContents.mainFrame };

    themeHandler(fromApp, 'dark');
    assert.equal(win.backgroundColor, '#151316');
    harness.nativeTheme.shouldUseDarkColors = false;
    harness.nativeTheme.emit('updated');
    assert.equal(win.backgroundColor, '#151316', 'explicit dark theme ignores OS theme updates');

    themeHandler(fromApp, 'system');
    assert.deepEqual(JSON.parse(readFileSync(path.join(dir, 'preferences.json'), 'utf8')), {});
    assert.equal(win.backgroundColor, '#f5f1f3');

    harness.nativeTheme.shouldUseDarkColors = true;
    harness.nativeTheme.emit('updated');
    assert.equal(win.backgroundColor, '#151316', 'system theme tracks nativeTheme updates');
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('unresponsive dialog passes AbortSignal and aborts on responsive and closed (L10)', async () => {
  const harness = createElectronHarness();
  await harness.waitReady();
  const win = harness.createdWindows[0];
  const firstPrompt = deferred();
  harness.setDialogHandler(() => firstPrompt.promise);

  win.emit('unresponsive');
  const firstSignal = harness.dialogCalls[0][1].signal;
  assert.ok(firstSignal instanceof AbortSignal);
  assert.equal(firstSignal.aborted, false);

  win.emit('responsive');
  assert.equal(firstSignal.aborted, true);
  firstPrompt.resolve({ response: 0 });
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(win.webContents.reloadCount, 0, 'aborted prompt must not reload window');

  const secondPrompt = deferred();
  harness.setDialogHandler(() => secondPrompt.promise);
  win.emit('unresponsive');
  const secondSignal = harness.dialogCalls[1][1].signal;
  assert.equal(secondSignal.aborted, false);
  win._destroyed = true;
  win.emit('closed');
  assert.equal(secondSignal.aborted, true);
  secondPrompt.resolve({ response: 0 });
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(win.webContents.reloadCount, 0);
});

test('tray click focuses hidden/minimized windows and tray/second-instance recreate destroyed windows (L11)', async () => {
  const harness = createElectronHarness();
  await harness.waitReady();
  const win = harness.createdWindows[0];
  const tray = harness.createdTrays[0];

  win._minimized = true;
  win._visible = false;
  tray.emit('click');
  assert.equal(win.restoreCount, 1);
  assert.equal(win.showCount, 1);
  assert.equal(win.focusCount, 1);

  win._destroyed = true;
  tray.emit('click');
  assert.equal(harness.createdWindows.length, 2);

  harness.createdWindows[1]._destroyed = true;
  harness.app.emit('second-instance');
  assert.equal(harness.createdWindows.length, 3);
});

test('non-macOS Window menu labels Maximize and Restore instead of Zoom (L13)', async () => {
  if (process.platform === 'darwin') return;
  const harness = createElectronHarness();
  await harness.waitReady();
  const win = harness.createdWindows[0];
  assert.equal(findMenuItem(harness.applicationMenus.at(-1), 'Zoom'), null);
  assert.ok(findMenuItem(harness.applicationMenus.at(-1), 'Maximize'));

  win.maximize();
  win.emit('maximize');
  assert.ok(findMenuItem(harness.applicationMenus.at(-1), 'Restore'));
  assert.equal(findMenuItem(harness.applicationMenus.at(-1), 'Maximize'), null);

  win.unmaximize();
  win.emit('unmaximize');
  assert.ok(findMenuItem(harness.applicationMenus.at(-1), 'Maximize'));
});

const path = require('node:path');
const fs = require('node:fs');
const { pathToFileURL } = require('node:url');
const { app, BrowserWindow, Menu, Tray, clipboard, ipcMain, nativeImage, nativeTheme, screen, shell, dialog } = require('electron');
const {
  handleWillRedirect,
  isAppShellUrl,
  isAllowedOrigin,
  isAllowedPermission,
  parseUnreadCount,
  resolvePermissionCheckOrigin,
  resolvePermissionRequestUrl,
  resolveStartUrl,
  sanitizeExternalUrl,
} = require('./security');
const { menuLabels } = require('./menu-labels');
const { createDesktopGoogleOAuthManager } = require('./google-oauth');
const {
  MIN_HEIGHT,
  MIN_WIDTH,
  clampWindowStateToDisplays,
  defaultWindowBounds,
  loadWindowState,
  sanitizeWindowBounds,
  saveWindowState,
} = require('./window-state');
const {
  loadPreferences,
  normalizeLanguage,
  normalizeTheme,
  savePreferences,
} = require('./preferences');
const {
  checkForUpdates,
  downloadAndVerifyUpdate,
  isAllowedReleaseUrl,
  recordUpdateCheck,
  shouldRunScheduledCheck,
} = require('./updater');

let mainWindow = null;
let tray = null;
let isQuitting = false;
let googleOAuth = null;
let preferences = { language: null, theme: null };
let windowStateSaveTimer = null;

function securityOptions() {
  return { isPackaged: app.isPackaged };
}

function focusMainWindow() {
  if (!mainWindow || mainWindow.isDestroyed()) return;
  if (mainWindow.isMinimized()) mainWindow.restore();
  mainWindow.show();
  mainWindow.focus();
}

const ICON_PATH = path.join(__dirname, 'assets', 'icon.png');
const OFFLINE_HTML = path.join(__dirname, 'offline.html');
const OFFLINE_FILE_URL = pathToFileURL(OFFLINE_HTML).href;

function isOfflinePageUrl(candidate) {
  try {
    const parsed = new URL(String(candidate || '').trim());
    if (parsed.protocol !== 'file:') return false;
    parsed.hash = '';
    parsed.search = '';
    return process.platform === 'win32'
      ? parsed.href.toLowerCase() === OFFLINE_FILE_URL.toLowerCase()
      : parsed.href === OFFLINE_FILE_URL;
  } catch {
    return false;
  }
}

let unresponsivePromptOpen = false;
let unresponsivePromptWindow = null;
let unresponsivePromptAbort = null;
let retryingFromOffline = false;
let retryAttempt = 0;
let offlineLoadToken = null;
let offlineLoadSeq = 0;

function isOfflineLoadPendingFor(win) {
  return Boolean(win && offlineLoadToken && offlineLoadToken.win === win);
}

function isMainWindowMainFrame(event) {
  if (!event || !mainWindow || mainWindow.isDestroyed()) return false;
  const contents = mainWindow.webContents;
  if (!contents) return false;
  return event.sender === contents && event.senderFrame === contents.mainFrame;
}

function isTrustedAppFrame(event) {
  if (!isMainWindowMainFrame(event)) return false;
  return isAppShellUrl(event.senderFrame?.url, process.env, securityOptions());
}

function isTrustedOfflineFrame(event) {
  if (!isMainWindowMainFrame(event)) return false;
  return isOfflinePageUrl(event.senderFrame?.url);
}

function currentDisplays() {
  try {
    if (typeof screen?.getAllDisplays === 'function') {
      const displays = screen.getAllDisplays();
      return Array.isArray(displays) ? displays : [];
    }
  } catch {
    // Display queries can fail during shutdown or in tests.
  }
  return [];
}

function currentPrimaryDisplay() {
  try {
    if (typeof screen?.getPrimaryDisplay === 'function') return screen.getPrimaryDisplay() || null;
  } catch {
    // Fall through to the first available display.
  }
  return null;
}

function windowBackgroundColor() {
  const dark = preferences.theme === 'dark'
    || (preferences.theme !== 'light' && nativeTheme.shouldUseDarkColors);
  return dark ? '#151316' : '#f5f1f3';
}

function updateWindowBackgroundColor() {
  if (mainWindow && !mainWindow.isDestroyed() && typeof mainWindow.setBackgroundColor === 'function') {
    mainWindow.setBackgroundColor(windowBackgroundColor());
  }
}

function captureWindowState(win) {
  if (!win || (typeof win.isDestroyed === 'function' && win.isDestroyed())) return null;
  try {
    const maximized = typeof win.isMaximized === 'function' && win.isMaximized() === true;
    const raw = typeof win.getNormalBounds === 'function'
      ? win.getNormalBounds()
      : (typeof win.getBounds === 'function' ? win.getBounds() : null);
    const bounds = sanitizeWindowBounds(raw);
    return bounds ? { bounds, maximized } : null;
  } catch {
    return null;
  }
}

function persistWindowState(win) {
  const state = captureWindowState(win);
  if (!state) return false;
  return saveWindowState({ app, fs, state });
}

function cancelWindowStateSave() {
  if (windowStateSaveTimer === null) return;
  clearTimeout(windowStateSaveTimer);
  windowStateSaveTimer = null;
}

function scheduleWindowStateSave(win) {
  cancelWindowStateSave();
  const timer = setTimeout(() => {
    if (windowStateSaveTimer === timer) windowStateSaveTimer = null;
    persistWindowState(win);
  }, 400);
  if (typeof timer.unref === 'function') timer.unref();
  windowStateSaveTimer = timer;
}

function createUnreadOverlayIcon() {
  const size = 16;
  const buf = Buffer.alloc(size * size * 4, 0);
  const cx = 7.5;
  const cy = 7.5;
  const r2 = 6.2 * 6.2;
  for (let y = 0; y < size; y++) {
    for (let x = 0; x < size; x++) {
      const dx = x - cx;
      const dy = y - cy;
      if (dx * dx + dy * dy <= r2) {
        const idx = (y * size + x) * 4;
        // BGR/RGBA badge dot in Nexa plum/crimson (#ba1a1a)
        buf[idx] = 0x1a;
        buf[idx + 1] = 0x1a;
        buf[idx + 2] = 0xba;
        buf[idx + 3] = 0xff;
      }
    }
  }
  return nativeImage.createFromBitmap(buf, { width: size, height: size });
}

function activeLocale() {
  return preferences.language || app.getLocale();
}

function loadOfflinePage(query, targetWin = mainWindow) {
  if (!targetWin || mainWindow !== targetWin || targetWin.isDestroyed()) return;
  if (unresponsivePromptWindow === targetWin) {
    unresponsivePromptAbort?.();
    unresponsivePromptOpen = false;
    unresponsivePromptWindow = null;
    unresponsivePromptAbort = null;
  }
  const fullQuery = {
    ...(preferences.language ? { lang: preferences.language } : {}),
    ...(preferences.theme && preferences.theme !== 'system' ? { theme: preferences.theme } : {}),
    ...(query || {}),
  };
  const token = { win: targetWin, id: ++offlineLoadSeq };
  offlineLoadToken = token;
  let loading;
  try {
    loading = targetWin.loadFile(
      OFFLINE_HTML,
      Object.keys(fullQuery).length > 0 ? { query: fullQuery } : undefined,
    );
  } catch (err) {
    loading = Promise.reject(err);
  }
  void Promise.resolve(loading).catch((err) => {
    console.error('[nexachat] failed to load offline recovery page:', err);
  }).finally(() => {
    if (offlineLoadToken === token) {
      offlineLoadToken = null;
    }
  });
}

function retryMainWindow(win) {
  if (!win || (typeof win.isDestroyed === 'function' && win.isDestroyed())) return false;
  const attempt = ++retryAttempt;
  retryingFromOffline = true;
  let loading;
  try {
    loading = win.loadURL(resolveStartUrl(process.env, securityOptions()));
  } catch (err) {
    loading = Promise.reject(err);
  }
  void Promise.resolve(loading).catch(() => {
    // A newer retry (or a replacement window) supersedes this attempt; only the
    // latest attempt may report retryFailed or replace the current page.
    if (attempt !== retryAttempt) return;
    const hadRetry = retryingFromOffline;
    retryingFromOffline = false;
    if (isQuitting || mainWindow !== win || win.isDestroyed() || isOfflineLoadPendingFor(win)) return;
    const stillOnOfflinePage = isOfflinePageUrl(win.webContents?.getURL?.());
    // A failed retry that never committed leaves the offline page as the
    // current URL; reload it with retryFailed even when hadRetry is true.
    if (!hadRetry && stillOnOfflinePage) return;
    loadOfflinePage({ reason: 'offline', ...(hadRetry ? { retryFailed: '1' } : {}) }, win);
  });
  return true;
}

function reloadMainWindow(win, { ignoreCache = false } = {}) {
  const target = win && !win.isDestroyed?.() ? win : mainWindow;
  if (!target || target.isDestroyed?.()) return false;
  // Reloading the offline/crash recovery page would only reload the error
  // screen, so drive the same retry path as the page's Retry button instead.
  if (isOfflinePageUrl(target.webContents?.getURL?.())) {
    return retryMainWindow(target);
  }
  if (ignoreCache && typeof target.webContents?.reloadIgnoringCache === 'function') {
    target.webContents.reloadIgnoringCache();
    return true;
  }
  if (typeof target.webContents?.reload === 'function') {
    target.webContents.reload();
    return true;
  }
  return false;
}

let lastUnreadBadgeCount = null;
let lastUnreadBadgeWindow = null;
let lastUnreadBadgeLocale = null;

function formatUnreadDescription(count) {
  if (count <= 0) return '';
  const labels = menuLabels(activeLocale());
  return count === 1
    ? labels.unreadOne
    : labels.unreadMany.replace('{count}', String(count));
}

function applyUnreadBadge(count) {
  const safeCount = parseUnreadCount(count);
  const locale = activeLocale();
  if (
    safeCount === lastUnreadBadgeCount
    && mainWindow === lastUnreadBadgeWindow
    && locale === lastUnreadBadgeLocale
  ) return;
  lastUnreadBadgeCount = safeCount;
  lastUnreadBadgeWindow = mainWindow;
  lastUnreadBadgeLocale = locale;
  if (typeof app.setBadgeCount === 'function') {
    try {
      app.setBadgeCount(safeCount);
    } catch {
      // Ignore unsupported platform badge APIs; tray/overlay still update.
    }
  }
  if (process.platform === 'darwin' && app.dock && typeof app.dock.setBadge === 'function') {
    try {
      app.dock.setBadge(safeCount > 0 ? String(safeCount > 99 ? '99+' : safeCount) : '');
    } catch {
      // Ignore dock badge failures cleanly.
    }
  }
  if (process.platform === 'win32' && mainWindow && !mainWindow.isDestroyed() && typeof mainWindow.setOverlayIcon === 'function') {
    try {
      mainWindow.setOverlayIcon(
        safeCount > 0 ? createUnreadOverlayIcon() : null,
        formatUnreadDescription(safeCount),
      );
    } catch {
      // Ignore Windows taskbar overlay failures cleanly.
    }
  }
  if (tray && !(typeof tray.isDestroyed === 'function' && tray.isDestroyed())) {
    try {
      tray.setToolTip(safeCount > 0 ? `NexaChat (${safeCount})` : 'NexaChat');
    } catch {
      // Ignore tray tooltip failures cleanly.
    }
  }
}

function buildContextMenuTemplate(params, labels, webContents, actions = {}) {
  // Build each action group first so separators only sit between non-empty groups.
  const groups = [];
  const linkUrl = sanitizeExternalUrl(params?.linkURL);
  if (linkUrl) {
    groups.push([
      {
        label: labels.openLink,
        click: () => {
          if (typeof actions.openExternal === 'function') actions.openExternal(linkUrl);
        },
      },
      {
        label: labels.copyLink,
        click: () => {
          if (typeof actions.copyText === 'function') actions.copyText(linkUrl);
        },
      },
    ]);
  }

  const spelling = [];
  const suggestions = Array.isArray(params?.dictionarySuggestions) ? params.dictionarySuggestions : [];
  if (params?.misspelledWord && suggestions.length > 0) {
    for (const suggestion of suggestions.slice(0, 5)) {
      spelling.push({
        label: suggestion,
        click: () => webContents?.replaceMisspelling?.(suggestion),
      });
    }
  }
  if (params?.misspelledWord && typeof webContents?.session?.addWordToSpellCheckerDictionary === 'function') {
    spelling.push({
      label: labels.addToDictionary,
      click: () => webContents.session.addWordToSpellCheckerDictionary(params.misspelledWord),
    });
  }
  if (spelling.length > 0) groups.push(spelling);

  const flags = params?.editFlags || {};
  const editing = [];
  if (params?.isEditable) {
    editing.push(
      { label: labels.cut, role: 'cut', enabled: flags.canCut !== false },
      { label: labels.copy, role: 'copy', enabled: flags.canCopy !== false },
      { label: labels.paste, role: 'paste', enabled: flags.canPaste !== false },
      { label: labels.selectAll, role: 'selectAll', enabled: flags.canSelectAll !== false },
    );
  } else if (params?.selectionText) {
    editing.push({ label: labels.copy, role: 'copy', enabled: flags.canCopy !== false });
  }
  if (editing.length > 0) groups.push(editing);

  const template = [];
  for (const group of groups) {
    if (template.length > 0) template.push({ type: 'separator' });
    template.push(...group);
  }
  return template;
}

function formatText(template, vars) {
  let out = String(template || '');
  for (const [k, v] of Object.entries(vars || {})) {
    out = out.replaceAll(`{${k}}`, String(v));
  }
  return out;
}

let updateCheckInFlight = false;

async function runUpdateCheck({ silent = false } = {}) {
  if (updateCheckInFlight) return { status: 'busy' };
  updateCheckInFlight = true;
  const labels = menuLabels(activeLocale());
  const currentVersion = typeof app.getVersion === 'function' ? app.getVersion() : '1.0.0';
  try {
    const result = await checkForUpdates({ currentVersion });
    recordUpdateCheck({ app, fsModule: fs });
    if (result.status === 'error') {
      if (!silent) {
        await dialog.showMessageBox(mainWindow || undefined, {
          type: 'warning',
          title: labels.updateErrorTitle,
          message: labels.updateErrorMessage,
          buttons: [labels.close],
        });
      }
      return result;
    }
    if (result.status === 'up-to-date') {
      if (!silent) {
        await dialog.showMessageBox(mainWindow || undefined, {
          type: 'info',
          title: labels.updateUpToDateTitle,
          message: formatText(labels.updateUpToDateMessage, { current: currentVersion }),
          buttons: [labels.close],
        });
      }
      return result;
    }
    const canDownload = Boolean(result.installerAsset && result.sha256Asset);
    const buttons = canDownload
      ? [labels.updateDownloadVerify, labels.updateOpenRelease, labels.updateLater]
      : [labels.updateOpenRelease, labels.updateLater];
    const choice = await dialog.showMessageBox(mainWindow || undefined, {
      type: 'info',
      title: labels.updateAvailableTitle,
      message: formatText(labels.updateAvailableMessage, {
        current: currentVersion,
        latest: result.latestVersion,
      }),
      buttons,
      defaultId: 0,
      cancelId: buttons.length - 1,
    });
    if (canDownload && choice.response === 0) {
      const downloadDir = app.getPath('downloads');
      try {
        const verified = await downloadAndVerifyUpdate({
          installerAsset: result.installerAsset,
          sha256Asset: result.sha256Asset,
          downloadDir,
        });
        await dialog.showMessageBox(mainWindow || undefined, {
          type: 'info',
          title: labels.updateVerifiedTitle,
          message: formatText(labels.updateVerifiedMessage, { path: verified.verifiedPath }),
          buttons: [labels.close],
        });
        if (typeof shell.showItemInFolder === 'function') {
          shell.showItemInFolder(verified.verifiedPath);
        }
      } catch {
        await dialog.showMessageBox(mainWindow || undefined, {
          type: 'error',
          title: labels.updateErrorTitle,
          message: labels.updateVerifyFailedMessage,
          buttons: [labels.close],
        });
      }
    } else if (choice.response === (canDownload ? 1 : 0)) {
      if (isAllowedReleaseUrl(result.releaseUrl)) {
        await shell.openExternal(result.releaseUrl).catch(() => {});
      }
    }
    return {
      status: result.status,
      currentVersion: result.currentVersion,
      latestVersion: result.latestVersion,
      releaseUrl: result.releaseUrl,
    };
  } finally {
    updateCheckInFlight = false;
  }
}

function createApplicationMenu() {
  const isMac = process.platform === 'darwin';
  const labels = menuLabels(activeLocale());
  const template = [
    ...(isMac
      ? [{
          label: app.name,
          submenu: [
            { role: 'about', label: labels.about },
            { label: labels.checkUpdates, click: () => { void runUpdateCheck({ silent: false }); } },
            { type: 'separator' },
            { role: 'hide', label: labels.hide },
            { role: 'hideOthers', label: labels.hideOthers },
            { role: 'unhide', label: labels.unhide },
            { type: 'separator' },
            { role: 'quit', label: labels.quit },
          ],
        }]
      : []),
    {
      label: labels.edit,
      submenu: [
        { role: 'undo', label: labels.undo },
        { role: 'redo', label: labels.redo },
        { type: 'separator' },
        { role: 'cut', label: labels.cut },
        { role: 'copy', label: labels.copy },
        { role: 'paste', label: labels.paste },
        { role: 'selectAll', label: labels.selectAll },
      ],
    },
    {
      label: labels.view,
      submenu: [
        // Explicit click handlers instead of the reload roles so the offline
        // and crash recovery pages retry the app rather than reloading the
        // error screen.
        {
          label: labels.reload,
          accelerator: 'CmdOrCtrl+R',
          click: (_item, win) => reloadMainWindow(win),
        },
        {
          label: labels.forceReload,
          accelerator: 'CmdOrCtrl+Shift+R',
          click: (_item, win) => reloadMainWindow(win, { ignoreCache: true }),
        },
        { type: 'separator' },
        { role: 'resetZoom', label: labels.resetZoom },
        { role: 'zoomIn', label: labels.zoomIn },
        { role: 'zoomOut', label: labels.zoomOut },
        { type: 'separator' },
        { role: 'togglefullscreen', label: labels.togglefullscreen },
      ],
    },
    {
      label: labels.window,
      submenu: [
        { role: 'minimize', label: labels.minimize },
        ...(isMac
          ? [{ role: 'zoom', label: labels.zoom }]
          : [{
              label: mainWindow && !mainWindow.isDestroyed() && mainWindow.isMaximized?.()
                ? labels.restore
                : labels.maximize,
              click: (_item, win) => {
                if (win && !win.isDestroyed()) {
                  if (win.isMaximized()) win.unmaximize();
                  else win.maximize();
                }
              },
            }]),
        ...(isMac
          ? [{ role: 'close', label: labels.close }, { type: 'separator' }, { role: 'front', label: labels.front }]
          : [{ role: 'close', label: labels.close }]),
      ],
    },
    ...(!isMac
      ? [{
          label: labels.help,
          submenu: [
            { label: labels.checkUpdates, click: () => { void runUpdateCheck({ silent: false }); } },
          ],
        }]
      : []),
  ];
  Menu.setApplicationMenu(Menu.buildFromTemplate(template));
}

function buildTrayMenu() {
  const labels = menuLabels(activeLocale());
  return Menu.buildFromTemplate([
    {
      label: labels.open,
      click: () => {
        if (mainWindow && !mainWindow.isDestroyed()) {
          focusMainWindow();
        } else {
          createMainWindow();
        }
      },
    },
    {
      label: labels.checkUpdates,
      click: () => {
        void runUpdateCheck({ silent: false });
      },
    },
    { type: 'separator' },
    {
      label: labels.quit,
      click: () => {
        isQuitting = true;
        app.quit();
      },
    },
  ]);
}

function createTray() {
  if (tray) return;
  try {
    const icon = nativeImage.createFromPath(ICON_PATH).resize({ width: 18, height: 18 });
    tray = new Tray(icon);
    tray.setToolTip('NexaChat');
    tray.setContextMenu(buildTrayMenu());
    tray.on('click', () => {
      if (mainWindow && !mainWindow.isDestroyed()) {
        focusMainWindow();
      } else {
        createMainWindow();
      }
    });
  } catch {
    // Tray icon optional on headless Linux desktop environments.
  }
}

function attachNavigationGuards(contents) {
  contents.on('will-navigate', (event, targetUrl) => {
    const allowed = isAllowedOrigin(targetUrl, process.env, securityOptions());
    if (allowed && isAppShellUrl(targetUrl, process.env, securityOptions())) {
      if (isOfflinePageUrl(contents.getURL()) && mainWindow && !mainWindow.isDestroyed()) {
        event.preventDefault();
        retryMainWindow(mainWindow);
      }
      return;
    }
    // Official auxiliary pages (download, legal, account deletion) belong in
    // the system browser so the app window never navigates away from the SPA.
    const safeExternal = sanitizeExternalUrl(targetUrl);
    if (!allowed || safeExternal) {
      event.preventDefault();
      if (safeExternal) {
        void shell.openExternal(safeExternal).catch(() => {});
      }
    }
  });

  contents.on('will-frame-navigate', (event) => {
    if (event?.isMainFrame) {
      return;
    }
    const targetUrl = event?.url || '';
    if (!isAllowedOrigin(targetUrl, process.env, securityOptions())) {
      event.preventDefault();
    }
  });

  contents.on('will-attach-webview', (event) => {
    event.preventDefault();
  });

  contents.on('will-redirect', (event, targetUrl, isInPlace, isMainFrame) => {
    handleWillRedirect(event, targetUrl, isInPlace, isMainFrame, {
      env: process.env,
      options: securityOptions(),
      openExternal: (safeExternal) => {
        void shell.openExternal(safeExternal).catch(() => {});
      },
    });
  });

  contents.setWindowOpenHandler(({ url }) => {
    // Auxiliary pages (for example /privacy.html with target="_blank") belong
    // in the system browser, not in an unmanaged second Electron window.
    const safeExternal = sanitizeExternalUrl(url);
    if (safeExternal) {
      void shell.openExternal(safeExternal).catch(() => {});
    }
    return { action: 'deny' };
  });
}

function createMainWindow() {
  const startUrl = resolveStartUrl(process.env, securityOptions());
  retryingFromOffline = false;
  retryAttempt += 1;
  const displays = currentDisplays();
  const primaryDisplay = currentPrimaryDisplay();
  const restored = clampWindowStateToDisplays(
    loadWindowState({ app, fs }),
    displays,
    primaryDisplay,
  );
  // Default-size launches (first run or corrupt state) still have to fit small
  // or heavily scaled displays, so center the default inside the work area.
  const initialBounds = restored.bounds || defaultWindowBounds(displays, primaryDisplay);
  const win = new BrowserWindow({
    ...initialBounds,
    minWidth: MIN_WIDTH,
    minHeight: MIN_HEIGHT,
    show: false,
    title: 'NexaChat',
    icon: ICON_PATH,
    backgroundColor: windowBackgroundColor(),
    autoHideMenuBar: true,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
      webSecurity: true,
      allowRunningInsecureContent: false,
      webviewTag: false,
      spellcheck: true,
      additionalArguments: [`--nexachat-version=${app.getVersion()}`],
    },
  });
  mainWindow = win;
  let revealTimer = null;
  const revealWindow = () => {
    if (revealTimer) {
      clearTimeout(revealTimer);
      revealTimer = null;
    }
    if (mainWindow === win && !win.isDestroyed() && !win.isVisible?.()) {
      win.show?.();
    }
  };
  win.once?.('ready-to-show', revealWindow);
  revealTimer = setTimeout(revealWindow, 1200);
  for (const eventName of ['resize', 'move', 'maximize', 'unmaximize']) {
    win.on(eventName, () => {
      scheduleWindowStateSave(win);
      if (
        process.platform !== 'darwin'
        && mainWindow === win
        && (eventName === 'maximize' || eventName === 'unmaximize')
      ) {
        createApplicationMenu();
      }
    });
  }
  if (restored.maximized && typeof win.maximize === 'function') {
    win.maximize();
    if (process.platform !== 'darwin') {
      createApplicationMenu();
    }
  }

  const ses = win.webContents.session;
  ses.setPermissionRequestHandler((_webContents, permission, callback, details) => {
    // Judge every origin/URL associated with the request; an opaque or
    // disallowed value in any field must fail closed.
    const requestingUrl = resolvePermissionRequestUrl(details, process.env, securityOptions());
    callback(isAllowedPermission(permission, requestingUrl, process.env, securityOptions()));
  });
  ses.setPermissionCheckHandler((_webContents, permission, requestingOrigin, details) => (
    isAllowedPermission(
      permission,
      resolvePermissionCheckOrigin(requestingOrigin, details, process.env, securityOptions()),
      process.env,
      securityOptions(),
    )
  ));

  win.webContents.on('did-fail-load', (_event, errorCode, _desc, validatedUrl, isMainFrame) => {
    // -3 is aborted navigation (normal redirect/cancel).
    if (!isMainFrame || errorCode === -3 || isQuitting) return;
    if (mainWindow !== win || win.isDestroyed()) return;
    // A failure event without a URL used to leave a blank window; fall back to
    // the committed URL and recover unless that page is already the offline one.
    const failedUrl = validatedUrl || win.webContents.getURL() || '';
    if (isOfflinePageUrl(failedUrl)) return;
    const query = retryingFromOffline
      ? { reason: 'offline', retryFailed: '1' }
      : { reason: 'offline' };
    retryingFromOffline = false;
    if (!isOfflineLoadPendingFor(win)) {
      loadOfflinePage(query, win);
    }
  });

  win.webContents.on('did-finish-load', () => {
    if (mainWindow !== win || win.isDestroyed()) return;
    if (!isOfflinePageUrl(win.webContents.getURL())) {
      retryingFromOffline = false;
    }
  });

  // Electron has no default context menu; provide native cut/copy/paste, link
  // actions and spellcheck suggestions for text fields, messages and selections.
  win.webContents.on('context-menu', (_event, params) => {
    if (mainWindow !== win || win.isDestroyed()) return;
    const template = buildContextMenuTemplate(params || {}, menuLabels(activeLocale()), win.webContents, {
      openExternal: (url) => {
        void shell.openExternal(url).catch(() => {});
      },
      copyText: (text) => {
        try {
          if (clipboard && typeof clipboard.writeText === 'function') clipboard.writeText(text);
        } catch {
          // Clipboard failures must not break the context menu.
        }
      },
    });
    if (template.length === 0) return;
    Menu.buildFromTemplate(template).popup({ window: win });
  });

  // A crashed or killed renderer would otherwise leave a blank window. Route every
  // unexpected renderer failure to the same recovery page used for network errors.
  win.webContents.on('render-process-gone', (_event, details) => {
    if (isQuitting || mainWindow !== win || isOfflineLoadPendingFor(win)) return;
    if (details && details.reason === 'clean-exit') return;
    if (win.isDestroyed()) return;
    if (isOfflinePageUrl(win.webContents.getURL())) return;
    console.error(`[nexachat] renderer gone (${(details && details.reason) || 'unknown'})`);
    loadOfflinePage({ reason: 'crash' }, win);
  });

  win.on('unresponsive', () => {
    if (isQuitting || mainWindow !== win || win.isDestroyed() || unresponsivePromptOpen) return;
    const labels = menuLabels(activeLocale());
    const controller = typeof AbortController === 'function' ? new AbortController() : null;
    const abortPrompt = () => {
      if (controller && !controller.signal.aborted) {
        controller.abort();
      }
    };
    const onResponsive = () => abortPrompt();
    if (controller) {
      win.once('responsive', onResponsive);
    }
    unresponsivePromptOpen = true;
    unresponsivePromptWindow = win;
    unresponsivePromptAbort = abortPrompt;
    let prompt;
    try {
      prompt = dialog.showMessageBox(win, {
        type: 'warning',
        buttons: [labels.reload, labels.quit, labels.wait],
        defaultId: 2,
        cancelId: 2,
        title: labels.unresponsiveTitle,
        message: labels.unresponsiveMessage,
        ...(controller ? { signal: controller.signal } : {}),
      });
    } catch {
      if (controller) win.removeListener?.('responsive', onResponsive);
      unresponsivePromptOpen = false;
      unresponsivePromptWindow = null;
      unresponsivePromptAbort = null;
      return;
    }
    void Promise.resolve(prompt).then(({ response } = {}) => {
      // Ignore a dialog that resolves after recovery, close, or window replacement.
      if (controller?.signal.aborted || mainWindow !== win || win.isDestroyed()) return;
      if (response === 1) {
        isQuitting = true;
        app.quit();
      } else if (response === 0) {
        reloadMainWindow(win);
      }
    }).catch(() => {}).finally(() => {
      if (controller) win.removeListener?.('responsive', onResponsive);
      if (unresponsivePromptWindow === win) {
        unresponsivePromptOpen = false;
        unresponsivePromptWindow = null;
        unresponsivePromptAbort = null;
      }
    });
  });

  win.on('close', (event) => {
    cancelWindowStateSave();
    persistWindowState(win);
    if (process.platform === 'darwin' && !isQuitting) {
      event.preventDefault();
      if (win.isFullScreen?.()) {
        win.once?.('leave-full-screen', () => {
          if (!isQuitting && !win.isDestroyed?.()) {
            win.hide();
          }
        });
        win.setFullScreen?.(false);
        return;
      }
      win.hide();
    }
  });

  win.on('closed', () => {
    if (revealTimer) {
      clearTimeout(revealTimer);
      revealTimer = null;
    }
    cancelWindowStateSave();
    if (offlineLoadToken?.win === win) {
      offlineLoadToken = null;
    }
    if (unresponsivePromptWindow === win) {
      unresponsivePromptAbort?.();
      unresponsivePromptOpen = false;
      unresponsivePromptWindow = null;
      unresponsivePromptAbort = null;
    }
    if (mainWindow === win) {
      retryingFromOffline = false;
      retryAttempt += 1;
      mainWindow = null;
    }
  });

  const initialAttempt = retryAttempt;
  let initialLoad;
  try {
    initialLoad = win.loadURL(startUrl);
  } catch (err) {
    initialLoad = Promise.reject(err);
  }
  void Promise.resolve(initialLoad).catch(() => {
    if (initialAttempt !== retryAttempt) return;
    if (isQuitting || mainWindow !== win || win.isDestroyed()) return;
    if (!isOfflineLoadPendingFor(win) && !isOfflinePageUrl(win.webContents.getURL())) {
      loadOfflinePage({ reason: 'offline' }, win);
    }
  });
}

const singleLock = app.requestSingleInstanceLock();
if (!singleLock) {
  app.quit();
} else {
  if (process.platform === 'win32' && typeof app.setAppUserModelId === 'function') {
    app.setAppUserModelId('vn.io.nexachat.desktop');
  }
  app.on('web-contents-created', (_event, contents) => {
    attachNavigationGuards(contents);
  });

  app.on('child-process-gone', (_event, details) => {
    if (isQuitting || isOfflineLoadPendingFor(mainWindow)) return;
    if (!details || details.reason === 'clean-exit' || details.type === 'Utility' || details.type === 'GPU') return;
    if (!mainWindow || mainWindow.isDestroyed()) return;
    if (isOfflinePageUrl(mainWindow.webContents.getURL())) return;
    console.error(`[nexachat] child process gone (${details.type || 'unknown'}:${details.reason || 'unknown'})`);
    loadOfflinePage({ reason: 'crash' }, mainWindow);
  });

  app.on('second-instance', () => {
    if (mainWindow && !mainWindow.isDestroyed()) {
      focusMainWindow();
    } else {
      createMainWindow();
    }
  });

  app.on('before-quit', () => {
    isQuitting = true;
    googleOAuth?.cancelActive('GOOGLE_CANCELLED');
  });

  app.whenReady().then(() => {
    preferences = loadPreferences({ app, fs });
    createApplicationMenu();
    if (typeof nativeTheme?.on === 'function') {
      nativeTheme.on('updated', () => {
        if (!preferences.theme || preferences.theme === 'system') {
          updateWindowBackgroundColor();
        }
      });
    }
    googleOAuth = createDesktopGoogleOAuthManager({
      openExternal: (targetUrl) => {
        const safeUrl = sanitizeExternalUrl(targetUrl);
        if (!safeUrl) {
          return Promise.reject(new Error('GOOGLE_UNAVAILABLE'));
        }
        return shell.openExternal(safeUrl);
      },
      isAllowedRedirectUri: (redirectUri) => isAppShellUrl(redirectUri, process.env, securityOptions()),
      getLocale: () => activeLocale(),
      onFocusWindow: focusMainWindow,
    });
    ipcMain.on('nexachat:unread', (event, count) => {
      if (!isTrustedAppFrame(event)) return;
      applyUnreadBadge(count);
    });
    ipcMain.on('nexachat:language', (event, value) => {
      // The bundled offline recovery page exposes the same language control.
      if (!isTrustedAppFrame(event) && !isTrustedOfflineFrame(event)) return;
      const language = normalizeLanguage(value);
      if (!language || language === preferences.language) return;
      preferences = { ...preferences, language };
      savePreferences({ app, fs, preferences });
      createApplicationMenu();
      if (lastUnreadBadgeCount !== null && lastUnreadBadgeCount > 0) {
        applyUnreadBadge(lastUnreadBadgeCount);
      }
      if (tray && !tray.isDestroyed?.()) {
        try {
          tray.setContextMenu?.(buildTrayMenu());
        } catch {
          // Ignore tray refresh failures on headless platforms.
        }
      }
    });
    ipcMain.on('nexachat:theme', (event, value) => {
      if (!isTrustedAppFrame(event) && !isTrustedOfflineFrame(event)) return;
      const normalized = normalizeTheme(value);
      if (!normalized) return;
      const theme = normalized === 'system' ? null : normalized;
      if (theme === preferences.theme) return;
      preferences = { ...preferences, theme };
      savePreferences({ app, fs, preferences });
      updateWindowBackgroundColor();
    });
    ipcMain.handle('nexachat:open-external', async (event, targetUrl) => {
      if (!isTrustedAppFrame(event)) return false;
      const safeUrl = sanitizeExternalUrl(targetUrl);
      if (!safeUrl) return false;
      try {
        await shell.openExternal(safeUrl);
        return true;
      } catch {
        return false;
      }
    });
    ipcMain.handle('nexachat:google-oauth', async (event, params) => {
      if (!isTrustedAppFrame(event)) {
        return { ok: false, errorCode: 'GOOGLE_UNAVAILABLE' };
      }
      try {
        const token = await googleOAuth.acquireGoogleOidcToken(params || {});
        return { ok: true, token };
      } catch (err) {
        return { ok: false, errorCode: String(err?.message || 'GOOGLE_UNAVAILABLE') };
      }
    });
    ipcMain.handle('nexachat:google-oauth-cancel', async (event) => {
      if (!isTrustedAppFrame(event)) {
        return false;
      }
      return Boolean(googleOAuth?.cancelActive('GOOGLE_CANCELLED'));
    });
    ipcMain.on('nexachat:retry-online', (event) => {
      if (!isTrustedOfflineFrame(event)) return;
      if (isQuitting) return;
      retryMainWindow(mainWindow);
    });
    ipcMain.handle('nexachat:check-updates', async (event) => {
      if (!isTrustedAppFrame(event)) return { status: 'error', reason: 'UNTRUSTED' };
      const currentVersion = typeof app.getVersion === 'function' ? app.getVersion() : '1.0.0';
      const result = await checkForUpdates({ currentVersion });
      return {
        status: result.status,
        currentVersion,
        ...(result.latestVersion ? { latestVersion: result.latestVersion } : {}),
        ...(result.releaseUrl ? { releaseUrl: result.releaseUrl } : {}),
      };
    });

    createMainWindow();
    createTray();
    if (app.isPackaged && shouldRunScheduledCheck({ app, fsModule: fs })) {
      const updateTimer = setTimeout(() => {
        if (!isQuitting) void runUpdateCheck({ silent: true });
      }, 8000);
      if (typeof updateTimer.unref === 'function') updateTimer.unref();
    }

    app.on('activate', () => {
      if (mainWindow && !mainWindow.isDestroyed()) {
        focusMainWindow();
      } else {
        createMainWindow();
      }
    });
  });

  app.on('window-all-closed', () => {
    if (process.platform !== 'darwin') {
      app.quit();
    }
  });
}

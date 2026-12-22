const path = require('node:path');
const { pathToFileURL } = require('node:url');
const { app, BrowserWindow, Menu, Tray, ipcMain, nativeImage, nativeTheme, shell, dialog } = require('electron');
const {
  handleWillRedirect,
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

let mainWindow = null;
let tray = null;
let isQuitting = false;
let googleOAuth = null;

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
let retryingFromOffline = false;
let offlineLoadPending = false;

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

function loadOfflinePage(query) {
  if (!mainWindow || mainWindow.isDestroyed()) return;
  offlineLoadPending = true;
  void Promise.resolve(
    mainWindow.loadFile(OFFLINE_HTML, query ? { query } : undefined),
  ).catch((err) => {
    console.error('[nexachat] failed to load offline recovery page:', err);
  }).finally(() => {
    offlineLoadPending = false;
  });
}

function applyUnreadBadge(count) {
  const safeCount = parseUnreadCount(count);
  try {
    if (typeof app.setBadgeCount === 'function') {
      app.setBadgeCount(safeCount);
    }
    if (process.platform === 'darwin' && app.dock && typeof app.dock.setBadge === 'function') {
      app.dock.setBadge(safeCount > 0 ? String(safeCount > 99 ? '99+' : safeCount) : '');
    }
    if (process.platform === 'win32' && mainWindow && !mainWindow.isDestroyed() && typeof mainWindow.setOverlayIcon === 'function') {
      mainWindow.setOverlayIcon(
        safeCount > 0 ? createUnreadOverlayIcon() : null,
        safeCount > 0 ? `${safeCount}` : '',
      );
    }
    if (tray && !tray.isDestroyed()) {
      tray.setToolTip(safeCount > 0 ? `NexaChat (${safeCount})` : 'NexaChat');
    }
  } catch {
    // Ignore platform-specific badge errors cleanly.
  }
}

function buildContextMenuTemplate(params, labels, webContents) {
  const template = [];
  const suggestions = Array.isArray(params?.dictionarySuggestions) ? params.dictionarySuggestions : [];
  if (params?.misspelledWord && suggestions.length > 0) {
    for (const suggestion of suggestions.slice(0, 5)) {
      template.push({
        label: suggestion,
        click: () => webContents?.replaceMisspelling?.(suggestion),
      });
    }
  }
  if (params?.misspelledWord && typeof webContents?.session?.addWordToSpellCheckerDictionary === 'function') {
    template.push({
      label: labels.addToDictionary,
      click: () => webContents.session.addWordToSpellCheckerDictionary(params.misspelledWord),
    });
  }
  if (template.length > 0) template.push({ type: 'separator' });
  const flags = params?.editFlags || {};
  if (params?.isEditable) {
    template.push(
      { label: labels.cut, role: 'cut', enabled: flags.canCut !== false },
      { label: labels.copy, role: 'copy', enabled: flags.canCopy !== false },
      { label: labels.paste, role: 'paste', enabled: flags.canPaste !== false },
      { label: labels.selectAll, role: 'selectAll', enabled: flags.canSelectAll !== false },
    );
  } else if (params?.selectionText) {
    template.push({ label: labels.copy, role: 'copy', enabled: flags.canCopy !== false });
  }
  return template;
}

function createApplicationMenu() {
  const isMac = process.platform === 'darwin';
  const labels = menuLabels(app.getLocale());
  const template = [
    ...(isMac
      ? [{
          label: app.name,
          submenu: [
            { role: 'about' },
            { type: 'separator' },
            { role: 'hide' },
            { role: 'hideOthers' },
            { role: 'unhide' },
            { type: 'separator' },
            { role: 'quit' },
          ],
        }]
      : []),
    {
      label: labels.edit,
      submenu: [
        { role: 'undo', ...(isMac ? {} : { label: labels.undo }) },
        { role: 'redo', ...(isMac ? {} : { label: labels.redo }) },
        { type: 'separator' },
        { role: 'cut', ...(isMac ? {} : { label: labels.cut }) },
        { role: 'copy', ...(isMac ? {} : { label: labels.copy }) },
        { role: 'paste', ...(isMac ? {} : { label: labels.paste }) },
        { role: 'selectAll', ...(isMac ? {} : { label: labels.selectAll }) },
      ],
    },
    {
      label: labels.view,
      submenu: [
        { role: 'reload', ...(isMac ? {} : { label: labels.reload }) },
        { role: 'forceReload', ...(isMac ? {} : { label: labels.forceReload }) },
        { type: 'separator' },
        { role: 'resetZoom', ...(isMac ? {} : { label: labels.resetZoom }) },
        { role: 'zoomIn', ...(isMac ? {} : { label: labels.zoomIn }) },
        { role: 'zoomOut', ...(isMac ? {} : { label: labels.zoomOut }) },
        { type: 'separator' },
        { role: 'togglefullscreen', ...(isMac ? {} : { label: labels.togglefullscreen }) },
      ],
    },
    {
      label: labels.window,
      submenu: [
        { role: 'minimize', ...(isMac ? {} : { label: labels.minimize }) },
        ...(isMac
          ? [{ role: 'zoom' }]
          : [{
              label: labels.zoom,
              click: (_item, win) => {
                if (win && !win.isDestroyed()) {
                  if (win.isMaximized()) win.unmaximize();
                  else win.maximize();
                }
              },
            }]),
        ...(isMac ? [{ type: 'separator' }, { role: 'front' }] : [{ role: 'close', label: labels.close }]),
      ],
    },
  ];
  Menu.setApplicationMenu(Menu.buildFromTemplate(template));
}

function createTray() {
  if (tray) return;
  const labels = menuLabels(app.getLocale());
  try {
    const icon = nativeImage.createFromPath(ICON_PATH).resize({ width: 18, height: 18 });
    tray = new Tray(icon);
    tray.setToolTip('NexaChat');
    tray.setContextMenu(Menu.buildFromTemplate([
      {
        label: labels.open,
        click: () => {
          if (mainWindow && !mainWindow.isDestroyed()) {
            if (mainWindow.isMinimized()) mainWindow.restore();
            mainWindow.show();
            mainWindow.focus();
          } else {
            createMainWindow();
          }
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
    ]));
    tray.on('click', () => {
      if (mainWindow && !mainWindow.isDestroyed()) {
        if (mainWindow.isMinimized()) mainWindow.restore();
        if (mainWindow.isVisible()) mainWindow.focus();
        else mainWindow.show();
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
    if (isOfflinePageUrl(targetUrl)) {
      return;
    }
    if (!isAllowedOrigin(targetUrl, process.env, securityOptions())) {
      event.preventDefault();
      const safeExternal = sanitizeExternalUrl(targetUrl);
      if (safeExternal) {
        void shell.openExternal(safeExternal).catch(() => {});
      }
    }
  });

  contents.on('will-redirect', (event, targetUrl, isInPlace, isMainFrame) => {
    handleWillRedirect(event, targetUrl, isInPlace, isMainFrame, {
      env: process.env,
      options: securityOptions(),
      isOfflinePageUrl,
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
  mainWindow = new BrowserWindow({
    width: 1220,
    height: 820,
    minWidth: 420,
    minHeight: 600,
    title: 'NexaChat',
    icon: ICON_PATH,
    backgroundColor: nativeTheme.shouldUseDarkColors ? '#151316' : '#f5f1f3',
    autoHideMenuBar: true,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
      webSecurity: true,
      allowRunningInsecureContent: false,
      spellcheck: true,
      additionalArguments: [`--nexachat-version=${app.getVersion()}`],
    },
  });

  const ses = mainWindow.webContents.session;
  ses.setPermissionRequestHandler((_webContents, permission, callback, details) => {
    // Judge the origin that is actually requesting the permission
    // (details.requestingUrl / securityOrigin), never falling back to the
    // top-level page URL — an opaque or missing origin must fail closed.
    const requestingUrl = resolvePermissionRequestUrl(details);
    callback(isAllowedPermission(permission, requestingUrl, process.env, securityOptions()));
  });
  ses.setPermissionCheckHandler((_webContents, permission, requestingOrigin, details) => (
    isAllowedPermission(
      permission,
      resolvePermissionCheckOrigin(requestingOrigin, details),
      process.env,
      securityOptions(),
    )
  ));

  mainWindow.webContents.on('did-fail-load', (_event, errorCode, _desc, validatedUrl, isMainFrame) => {
    // -3 is aborted navigation (normal redirect/cancel).
    if (!isMainFrame || errorCode === -3) return;
    if (!mainWindow || mainWindow.isDestroyed()) return;
    if (validatedUrl && !isOfflinePageUrl(validatedUrl)) {
      const query = retryingFromOffline
        ? { reason: 'offline', retryFailed: '1' }
        : { reason: 'offline' };
      retryingFromOffline = false;
      if (!offlineLoadPending) {
        loadOfflinePage(query);
      }
    }
  });

  mainWindow.webContents.on('did-finish-load', () => {
    if (!mainWindow || mainWindow.isDestroyed()) return;
    if (!isOfflinePageUrl(mainWindow.webContents.getURL())) {
      retryingFromOffline = false;
    }
  });

  // Electron has no default context menu; provide native cut/copy/paste and
  // spellcheck suggestions for text fields, messages and selections.
  mainWindow.webContents.on('context-menu', (_event, params) => {
    if (!mainWindow || mainWindow.isDestroyed()) return;
    const template = buildContextMenuTemplate(params || {}, menuLabels(app.getLocale()), mainWindow.webContents);
    if (template.length === 0) return;
    Menu.buildFromTemplate(template).popup({ window: mainWindow });
  });

  // A crashed or killed renderer would otherwise leave a blank window. Route every
  // unexpected renderer failure to the same recovery page used for network errors.
  mainWindow.webContents.on('render-process-gone', (_event, details) => {
    if (details && details.reason === 'clean-exit') return;
    if (!mainWindow || mainWindow.isDestroyed()) return;
    if (isOfflinePageUrl(mainWindow.webContents.getURL())) return;
    console.error(`[nexachat] renderer gone (${(details && details.reason) || 'unknown'})`);
    loadOfflinePage({ reason: 'crash' });
  });

  mainWindow.on('unresponsive', () => {
    if (!mainWindow || mainWindow.isDestroyed() || unresponsivePromptOpen) return;
    unresponsivePromptOpen = true;
    const labels = menuLabels(app.getLocale());
    void dialog.showMessageBox(mainWindow, {
      type: 'warning',
      buttons: [labels.reload, labels.quit, labels.wait],
      defaultId: 2,
      cancelId: 2,
      title: labels.unresponsiveTitle,
      message: labels.unresponsiveMessage,
    }).then(({ response }) => {
      if (response === 1) {
        isQuitting = true;
        app.quit();
      } else if (response === 0 && mainWindow && !mainWindow.isDestroyed()) {
        mainWindow.webContents.reload();
      }
    }).catch(() => {}).finally(() => {
      unresponsivePromptOpen = false;
    });
  });

  mainWindow.on('close', (event) => {
    if (process.platform === 'darwin' && !isQuitting) {
      event.preventDefault();
      mainWindow.hide();
    }
  });

  mainWindow.on('closed', () => {
    mainWindow = null;
  });

  void mainWindow.loadURL(startUrl).catch(() => {
    if (!mainWindow || mainWindow.isDestroyed()) return;
    if (!offlineLoadPending && !isOfflinePageUrl(mainWindow.webContents.getURL())) {
      loadOfflinePage({ reason: 'offline' });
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
    if (!details || details.reason === 'clean-exit' || details.type === 'Utility' || details.type === 'GPU') return;
    if (!mainWindow || mainWindow.isDestroyed()) return;
    if (isOfflinePageUrl(mainWindow.webContents.getURL())) return;
    console.error(`[nexachat] child process gone (${details.type || 'unknown'}:${details.reason || 'unknown'})`);
    loadOfflinePage({ reason: 'crash' });
  });

  app.on('second-instance', () => {
    focusMainWindow();
  });

  app.on('before-quit', () => {
    isQuitting = true;
    googleOAuth?.cancelActive('GOOGLE_CANCELLED');
  });

  app.whenReady().then(() => {
    createApplicationMenu();
    googleOAuth = createDesktopGoogleOAuthManager({
      openExternal: (targetUrl) => {
        const safeUrl = sanitizeExternalUrl(targetUrl);
        if (!safeUrl) {
          return Promise.reject(new Error('GOOGLE_UNAVAILABLE'));
        }
        return shell.openExternal(safeUrl);
      },
      isAllowedRedirectUri: (redirectUri) => isAllowedOrigin(redirectUri, process.env, securityOptions()),
      getLocale: () => app.getLocale(),
      onFocusWindow: focusMainWindow,
    });
    ipcMain.on('nexachat:unread', (event, count) => {
      if (!isAllowedOrigin(event.senderFrame?.url, process.env, securityOptions())) return;
      applyUnreadBadge(count);
    });
    ipcMain.handle('nexachat:open-external', async (event, targetUrl) => {
      if (!isAllowedOrigin(event.senderFrame?.url, process.env, securityOptions())) return false;
      const safeUrl = sanitizeExternalUrl(targetUrl);
      if (!safeUrl) return false;
      await shell.openExternal(safeUrl);
      return true;
    });
    ipcMain.handle('nexachat:google-oauth', async (event, params) => {
      if (!isAllowedOrigin(event.senderFrame?.url, process.env, securityOptions())) {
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
      if (!isAllowedOrigin(event.senderFrame?.url, process.env, securityOptions())) {
        return false;
      }
      return Boolean(googleOAuth?.cancelActive('GOOGLE_CANCELLED'));
    });
    ipcMain.on('nexachat:retry-online', (event) => {
      const senderUrl = String(event.senderFrame?.url || '');
      const fromOffline = isOfflinePageUrl(senderUrl);
      if (!fromOffline && !isAllowedOrigin(senderUrl, process.env, securityOptions())) return;
      if (mainWindow && !mainWindow.isDestroyed()) {
        retryingFromOffline = true;
        void mainWindow.loadURL(resolveStartUrl(process.env, securityOptions())).catch(() => {
          const hadRetry = retryingFromOffline;
          retryingFromOffline = false;
          if (!offlineLoadPending && !isOfflinePageUrl(mainWindow?.webContents?.getURL?.())) {
            loadOfflinePage(hadRetry ? { reason: 'offline', retryFailed: '1' } : { reason: 'offline' });
          }
        });
      }
    });

    createMainWindow();
    createTray();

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

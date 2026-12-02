const path = require('node:path');
const { pathToFileURL } = require('node:url');
const { app, BrowserWindow, Menu, Tray, ipcMain, nativeImage, shell } = require('electron');
const {
  isAllowedOrigin,
  isAllowedPermission,
  parseUnreadCount,
  resolveStartUrl,
  sanitizeExternalUrl,
} = require('./security');

let mainWindow = null;
let tray = null;
let isQuitting = false;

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

function applyUnreadBadge(count) {
  const safeCount = parseUnreadCount(count);
  try {
    if (typeof app.setBadgeCount === 'function') {
      app.setBadgeCount(safeCount);
    }
    if (process.platform === 'darwin' && app.dock && typeof app.dock.setBadge === 'function') {
      app.dock.setBadge(safeCount > 0 ? String(safeCount > 99 ? '99+' : safeCount) : '');
    }
    if (tray && !tray.isDestroyed()) {
      tray.setToolTip(safeCount > 0 ? `NexaChat (${safeCount})` : 'NexaChat');
    }
  } catch {
    // Ignore platform-specific badge errors cleanly.
  }
}

function createApplicationMenu() {
  const isMac = process.platform === 'darwin';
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
      label: 'Edit',
      submenu: [
        { role: 'undo' },
        { role: 'redo' },
        { type: 'separator' },
        { role: 'cut' },
        { role: 'copy' },
        { role: 'paste' },
        { role: 'selectAll' },
      ],
    },
    {
      label: 'View',
      submenu: [
        { role: 'reload' },
        { role: 'forceReload' },
        { type: 'separator' },
        { role: 'resetZoom' },
        { role: 'zoomIn' },
        { role: 'zoomOut' },
        { type: 'separator' },
        { role: 'togglefullscreen' },
      ],
    },
    {
      label: 'Window',
      submenu: [
        { role: 'minimize' },
        { role: 'zoom' },
        ...(isMac ? [{ type: 'separator' }, { role: 'front' }] : [{ role: 'close' }]),
      ],
    },
  ];
  Menu.setApplicationMenu(Menu.buildFromTemplate(template));
}

function createTray() {
  if (tray) return;
  try {
    const icon = nativeImage.createFromPath(ICON_PATH).resize({ width: 18, height: 18 });
    tray = new Tray(icon);
    tray.setToolTip('NexaChat');
    tray.setContextMenu(Menu.buildFromTemplate([
      {
        label: 'Open NexaChat',
        click: () => {
          if (mainWindow) {
            mainWindow.show();
            mainWindow.focus();
          }
        },
      },
      { type: 'separator' },
      {
        label: 'Quit',
        click: () => {
          isQuitting = true;
          app.quit();
        },
      },
    ]));
    tray.on('click', () => {
      if (mainWindow) {
        if (mainWindow.isVisible()) mainWindow.focus();
        else mainWindow.show();
      }
    });
  } catch {
    // Tray icon optional on headless Linux desktop environments.
  }
}

function createMainWindow() {
  const startUrl = resolveStartUrl(process.env);
  mainWindow = new BrowserWindow({
    width: 1220,
    height: 820,
    minWidth: 420,
    minHeight: 600,
    title: 'NexaChat',
    icon: ICON_PATH,
    backgroundColor: '#151316',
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
  ses.setPermissionRequestHandler((webContents, permission, callback) => {
    callback(isAllowedPermission(permission, webContents.getURL(), process.env));
  });
  ses.setPermissionCheckHandler((webContents, permission, requestingOrigin) => (
    isAllowedPermission(permission, requestingOrigin || webContents?.getURL(), process.env)
  ));

  mainWindow.webContents.on('will-navigate', (event, targetUrl) => {
    if (isOfflinePageUrl(targetUrl)) {
      return;
    }
    if (!isAllowedOrigin(targetUrl, process.env)) {
      event.preventDefault();
      const safeExternal = sanitizeExternalUrl(targetUrl);
      if (safeExternal) {
        void shell.openExternal(safeExternal);
      }
    }
  });

  mainWindow.webContents.setWindowOpenHandler(({ url }) => {
    if (isAllowedOrigin(url, process.env)) {
      return { action: 'allow' };
    }
    const safeExternal = sanitizeExternalUrl(url);
    if (safeExternal) {
      void shell.openExternal(safeExternal);
    }
    return { action: 'deny' };
  });

  mainWindow.webContents.on('did-fail-load', (_event, errorCode, _desc, validatedUrl, isMainFrame) => {
    // -3 is aborted navigation (normal redirect/cancel).
    if (!isMainFrame || errorCode === -3) return;
    if (validatedUrl && !isOfflinePageUrl(validatedUrl)) {
      void mainWindow.loadFile(OFFLINE_HTML);
    }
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

  void mainWindow.loadURL(startUrl);
}

const singleLock = app.requestSingleInstanceLock();
if (!singleLock) {
  app.quit();
} else {
  app.on('second-instance', () => {
    if (mainWindow) {
      if (mainWindow.isMinimized()) mainWindow.restore();
      mainWindow.show();
      mainWindow.focus();
    }
  });

  app.on('before-quit', () => {
    isQuitting = true;
  });

  app.whenReady().then(() => {
    createApplicationMenu();
    ipcMain.on('nexachat:unread', (event, count) => {
      if (!isAllowedOrigin(event.senderFrame?.url, process.env)) return;
      applyUnreadBadge(count);
    });
    ipcMain.handle('nexachat:open-external', async (event, targetUrl) => {
      if (!isAllowedOrigin(event.senderFrame?.url, process.env)) return false;
      const safeUrl = sanitizeExternalUrl(targetUrl);
      if (!safeUrl) return false;
      await shell.openExternal(safeUrl);
      return true;
    });
    ipcMain.on('nexachat:retry-online', (event) => {
      const senderUrl = String(event.senderFrame?.url || '');
      const fromOffline = isOfflinePageUrl(senderUrl);
      if (!fromOffline && !isAllowedOrigin(senderUrl, process.env)) return;
      if (mainWindow && !mainWindow.isDestroyed()) {
        void mainWindow.loadURL(resolveStartUrl(process.env));
      }
    });

    createMainWindow();
    createTray();

    app.on('activate', () => {
      if (mainWindow) {
        mainWindow.show();
        mainWindow.focus();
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

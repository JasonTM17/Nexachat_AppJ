const { contextBridge, ipcRenderer } = require('electron');

const versionArg = process.argv.find((arg) => arg.startsWith('--nexachat-version='));
const appVersion = versionArg ? versionArg.slice('--nexachat-version='.length) : '1.0.0';

contextBridge.exposeInMainWorld('nexachatDesktop', Object.freeze({
  platform: process.platform,
  appVersion,
  setUnreadCount: (count) => {
    ipcRenderer.send('nexachat:unread', count);
  },
  openExternal: (url) => ipcRenderer.invoke('nexachat:open-external', String(url || '')),
  acquireGoogleOidcToken: async (params) => {
    const res = await ipcRenderer.invoke('nexachat:google-oauth', {
      clientId: String(params?.clientId || ''),
      nonce: String(params?.nonce || ''),
      redirectUri: String(params?.redirectUri || ''),
    });
    if (res && res.ok) return String(res.token || '');
    throw new Error(String(res?.errorCode || 'GOOGLE_UNAVAILABLE'));
  },
  cancelGoogleOAuth: () => ipcRenderer.invoke('nexachat:google-oauth-cancel'),
  retryOnline: () => {
    ipcRenderer.send('nexachat:retry-online');
  },
  setLanguage: (language) => {
    ipcRenderer.send('nexachat:language', String(language || ''));
  },
  setTheme: (theme) => {
    ipcRenderer.send('nexachat:theme', String(theme || ''));
  },
  checkForUpdates: () => ipcRenderer.invoke('nexachat:check-updates'),
}));

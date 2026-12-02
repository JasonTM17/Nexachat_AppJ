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
  retryOnline: () => {
    ipcRenderer.send('nexachat:retry-online');
  },
}));

const { contextBridge, ipcRenderer } = require('electron');
const pkg = require('./package.json');

contextBridge.exposeInMainWorld('nexachatDesktop', Object.freeze({
  platform: process.platform,
  appVersion: pkg.version,
  setUnreadCount: (count) => {
    ipcRenderer.send('nexachat:unread', count);
  },
  openExternal: (url) => ipcRenderer.invoke('nexachat:open-external', String(url || '')),
}));

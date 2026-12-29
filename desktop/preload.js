const { contextBridge, ipcRenderer } = require('electron');

// Minimal, strictly allowlisted bridge between renderer and Electron main process
const runtimeConfig = ipcRenderer.sendSync('finvault:get-runtime-config') || {
  apiBaseUrl: 'http://127.0.0.1:8085',
  apiToken: '',
  platform: process.platform,
};

contextBridge.exposeInMainWorld('finvaultDesktop', {
  apiBaseUrl: runtimeConfig.apiBaseUrl,
  apiToken: runtimeConfig.apiToken,
  platform: runtimeConfig.platform,
  pickMailboxPath: () => ipcRenderer.invoke('finvault:pick-mailbox-path'),
  saveVaultBundle: (jsonContent) => ipcRenderer.invoke('finvault:save-vault-bundle', jsonContent),
  onLockRequested: (callback) => {
    if (typeof callback !== 'function') return () => {};
    const handler = () => callback();
    ipcRenderer.on('finvault:lock-requested', handler);
    return () => ipcRenderer.removeListener('finvault:lock-requested', handler);
  },
});

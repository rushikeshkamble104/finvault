const { contextBridge, ipcRenderer } = require('electron');

// Minimal, strictly allowlisted bridge between renderer and Electron main process
const runtimeConfig = ipcRenderer.sendSync('finvault:get-runtime-config') || {
  apiBaseUrl: '',
  apiToken: '',
  platform: process.platform,
};

contextBridge.exposeInMainWorld('finvaultDesktop', {
  apiBaseUrl: runtimeConfig.apiBaseUrl,
  apiToken: runtimeConfig.apiToken,
  platform: runtimeConfig.platform,
  getStartupState: () => ipcRenderer.invoke('finvault:get-startup-state'),
  openLogsFolder: () => ipcRenderer.invoke('finvault:open-logs-folder'),
  startPostgres: () => ipcRenderer.invoke('finvault:start-postgres'),
  backupAndResetDb: () => ipcRenderer.invoke('finvault:backup-and-reset-db'),
  pickMailboxPath: () => ipcRenderer.invoke('finvault:pick-mailbox-path'),
  pickGoldExcel: () => ipcRenderer.invoke('finvault:pick-gold-excel'),
  saveVaultBundle: (jsonContent) => ipcRenderer.invoke('finvault:save-vault-bundle', jsonContent),
  getUpdateState: () => ipcRenderer.invoke('finvault:get-update-state'),
  checkForUpdates: () => ipcRenderer.invoke('finvault:check-for-updates'),
  installUpdate: () => ipcRenderer.invoke('finvault:install-update'),
  setAutoUpdateEnabled: (enabled) => ipcRenderer.invoke('finvault:set-auto-update', Boolean(enabled)),
  setUpdateToken: (token) => ipcRenderer.invoke('finvault:set-update-token', String(token || '')),
  openReleasePage: () => ipcRenderer.invoke('finvault:open-release-page'),
  getAppState: () => ipcRenderer.invoke('finvault:get-app-state'),
  saveAppState: (patch) => ipcRenderer.invoke('finvault:save-app-state', patch),
  setLaunchAtLogin: (enabled) => ipcRenderer.invoke('finvault:set-launch-at-login', Boolean(enabled)),
  checkRequirements: () => ipcRenderer.invoke('finvault:check-requirements'),
  installRequirement: (reqId) => ipcRenderer.invoke('finvault:install-requirement', String(reqId || '')),
  openExternalDocs: (url) => ipcRenderer.invoke('finvault:open-external-docs', String(url || '')),
  retryStartup: () => ipcRenderer.invoke('finvault:retry-startup'),
  onStartupStatus: (callback) => {
    if (typeof callback !== 'function') return () => {};
    const handler = (_event, state) => callback(state);
    ipcRenderer.on('finvault:startup-status', handler);
    return () => ipcRenderer.removeListener('finvault:startup-status', handler);
  },
  onSetupLog: (callback) => {
    if (typeof callback !== 'function') return () => {};
    const handler = (_event, chunk) => callback(chunk);
    ipcRenderer.on('finvault:setup-log', handler);
    return () => ipcRenderer.removeListener('finvault:setup-log', handler);
  },
  onUpdateStatus: (callback) => {
    if (typeof callback !== 'function') return () => {};
    const handler = (_event, state) => callback(state);
    ipcRenderer.on('finvault:update-status', handler);
    return () => ipcRenderer.removeListener('finvault:update-status', handler);
  },
  onLockRequested: (callback) => {
    if (typeof callback !== 'function') return () => {};
    const handler = () => callback();
    ipcRenderer.on('finvault:lock-requested', handler);
    return () => ipcRenderer.removeListener('finvault:lock-requested', handler);
  },
});

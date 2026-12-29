const {
  app,
  BrowserWindow,
  dialog,
  ipcMain,
  Menu,
  powerMonitor,
  screen,
  shell,
} = require('electron');
const crypto = require('crypto');
const fs = require('fs');
const http = require('http');
const https = require('https');
const path = require('path');
const { spawn } = require('child_process');
const { createUpdater } = require('./updater');
const { createStateStore, isBoundsVisibleOnDisplays } = require('./state');
const {
  buildInstallPlan,
  detectRequirements,
  findBackendJar,
  isAllowedExternalUrl,
  runAllowlistedInstall,
} = require('./setup');

const BACKEND_PORT = Number(process.env.FINVAULT_SERVER_PORT || 8085);
const WORKER_PORT = Number(process.env.FINVAULT_WORKER_PORT || 8001);
const VAULT_PORT = Number(process.env.VAULT_PORT || 8002);
const REMOTE_SERVER_URL = (process.env.FINVAULT_SERVER_URL || '').trim().replace(/\/$/, '');
const API_BASE_URL = REMOTE_SERVER_URL || `http://127.0.0.1:${BACKEND_PORT}`;
const IS_DEV = process.env.FINVAULT_DESKTOP_DEV === '1';
const DEV_URL = process.env.FINVAULT_DEV_URL || 'http://127.0.0.1:5173';
const AUTO_START_SERVICES = !REMOTE_SERVER_URL && process.env.FINVAULT_NO_AUTOSTART !== '1';

// Ephemeral per-session CSPRNG tokens protect localhost APIs from other local processes/sites
const API_TOKEN = REMOTE_SERVER_URL
  ? ''
  : (process.env.FINVAULT_API_TOKEN || crypto.randomBytes(32).toString('hex'));
const WORKER_TOKEN = process.env.FINVAULT_WORKER_TOKEN || crypto.randomBytes(32).toString('hex');
const VAULT_TOKEN = process.env.FINVAULT_VAULT_TOKEN || crypto.randomBytes(32).toString('hex');

const childProcesses = [];
let mainWindow = null;
let localServer = null;
let localOrigin = '';
let localHostHeader = '';
let updater = null;
let stateStore = null;
let boundsSaveTimer = null;
let serviceStatus = {
  vaultService: 'stopped',
  worker: 'stopped',
  backend: 'stopped',
};

const MIME_TYPES = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.mjs': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.webp': 'image/webp',
  '.ico': 'image/x-icon',
  '.woff2': 'font/woff2',
  '.woff': 'font/woff',
  '.ttf': 'font/ttf',
};

function resolveRepoRoot() {
  const candidates = [
    path.resolve(process.resourcesPath || '', 'finvault-services'),
    path.resolve(__dirname, '..'),
    process.cwd(),
  ];
  for (const dir of candidates) {
    if (
      dir &&
      (fs.existsSync(path.join(dir, 'backend', 'finvault-backend.jar')) ||
        fs.existsSync(path.join(dir, 'backend', 'pom.xml')))
    ) {
      return dir;
    }
  }
  return null;
}

async function waitForBackendReady(timeoutMs = 12000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (await checkHttpUp(`${API_BASE_URL}/api/health`, 1200)) return true;
    await new Promise((r) => setTimeout(r, 450));
  }
  return false;
}

function checkHttpUp(urlString, timeoutMs = 1500) {
  return new Promise((resolve) => {
    const req = http.get(urlString, { timeout: timeoutMs }, (res) => {
      res.resume();
      resolve(res.statusCode >= 200 && res.statusCode < 500);
    });
    req.on('error', () => resolve(false));
    req.on('timeout', () => {
      req.destroy();
      resolve(false);
    });
  });
}

function postVaultLock() {
  if (REMOTE_SERVER_URL) return Promise.resolve(false);
  return new Promise((resolve) => {
    const req = http.request(
      `${API_BASE_URL}/api/vault/lock`,
      {
        method: 'POST',
        timeout: 2000,
        headers: {
          'Content-Type': 'application/json',
          'X-FinVault-Token': API_TOKEN,
        },
      },
      (res) => {
        res.resume();
        resolve(res.statusCode === 200);
      }
    );
    req.on('error', () => resolve(false));
    req.on('timeout', () => {
      req.destroy();
      resolve(false);
    });
    req.end();
  });
}

function findPythonExecutable(serviceDir) {
  const isWin = process.platform === 'win32';
  const localVenv = isWin
    ? path.join(serviceDir, '.venv', 'Scripts', 'python.exe')
    : path.join(serviceDir, '.venv', 'bin', 'python');
  if (fs.existsSync(localVenv)) return localVenv;
  return isWin ? 'python' : 'python3';
}

function findJavaHome() {
  if (process.env.JAVA_HOME && fs.existsSync(process.env.JAVA_HOME)) {
    return process.env.JAVA_HOME;
  }
  if (process.platform === 'darwin') {
    const home = app.getPath('home');
    const jbr = path.join(
      home,
      'Applications',
      'Android Studio.app',
      'Contents',
      'jbr',
      'Contents',
      'Home'
    );
    if (fs.existsSync(jbr)) return jbr;
  }
  return '';
}

function spawnManaged(name, cmd, args, options) {
  try {
    const proc = spawn(cmd, args, {
      ...options,
      stdio: ['ignore', 'pipe', 'pipe'],
      windowsHide: true,
    });
    childProcesses.push({ name, proc });
    serviceStatus[name] = 'starting';
    proc.on('exit', () => {
      serviceStatus[name] = 'stopped';
    });
    proc.on('error', () => {
      serviceStatus[name] = 'error';
    });
    return proc;
  } catch {
    serviceStatus[name] = 'error';
    return null;
  }
}

async function startLocalServicesIfNeeded() {
  if (!AUTO_START_SERVICES) return;
  const repoRoot = resolveRepoRoot();
  if (!repoRoot) return;

  const vaultDir = path.join(repoRoot, 'vault-service');
  const workerDir = path.join(repoRoot, 'worker');
  const backendDir = path.join(repoRoot, 'backend');

  const vaultUp = await checkHttpUp(`http://127.0.0.1:${VAULT_PORT}/health`);
  if (!vaultUp && fs.existsSync(path.join(vaultDir, 'app', 'main.py'))) {
    const py = findPythonExecutable(vaultDir);
    spawnManaged(
      'vaultService',
      py,
      ['-m', 'uvicorn', 'app.main:app', '--host', '127.0.0.1', '--port', String(VAULT_PORT)],
      {
        cwd: vaultDir,
        env: {
          ...process.env,
          FINVAULT_VAULT_TOKEN: VAULT_TOKEN,
          VAULT_PORT: String(VAULT_PORT),
        },
      }
    );
  } else if (vaultUp) {
    serviceStatus.vaultService = 'external';
  }

  const workerUp = await checkHttpUp(`http://127.0.0.1:${WORKER_PORT}/health`);
  if (!workerUp && fs.existsSync(path.join(workerDir, 'app', 'main.py'))) {
    const py = findPythonExecutable(workerDir);
    spawnManaged(
      'worker',
      py,
      ['-m', 'uvicorn', 'app.main:app', '--host', '127.0.0.1', '--port', String(WORKER_PORT)],
      {
        cwd: workerDir,
        env: {
          ...process.env,
          FINVAULT_WORKER_TOKEN: WORKER_TOKEN,
        },
      }
    );
  } else if (workerUp) {
    serviceStatus.worker = 'external';
  }

  const backendUp = await checkHttpUp(`${API_BASE_URL}/api/health`);
  if (!backendUp && fs.existsSync(backendDir)) {
    const javaHome = findJavaHome();
    const env = {
      ...process.env,
      FINVAULT_API_TOKEN: API_TOKEN,
      FINVAULT_WORKER_TOKEN: WORKER_TOKEN,
      FINVAULT_VAULT_TOKEN: VAULT_TOKEN,
      FINVAULT_SERVER_PORT: String(BACKEND_PORT),
      FINVAULT_WORKER_URL: `http://127.0.0.1:${WORKER_PORT}`,
      FINVAULT_VAULT_SERVICE_URL: `http://127.0.0.1:${VAULT_PORT}`,
      FINVAULT_ALLOWED_ORIGINS: 'http://localhost:5173,http://127.0.0.1:5173,null,file://',
      ...(javaHome ? { JAVA_HOME: javaHome } : {}),
    };

    const jarPath = findBackendJar(repoRoot);

    if (jarPath) {
      const javaBin = javaHome
        ? path.join(javaHome, 'bin', process.platform === 'win32' ? 'java.exe' : 'java')
        : 'java';
      spawnManaged('backend', javaBin, ['-Xmx512m', '-jar', jarPath], { cwd: backendDir, env });
    } else {
      const mvnw = path.join(backendDir, process.platform === 'win32' ? 'mvnw.cmd' : 'mvnw');
      if (fs.existsSync(mvnw)) {
        spawnManaged(
          'backend',
          mvnw,
          ['spring-boot:run', '-Dspring-boot.run.jvmArguments=-Xmx512m'],
          { cwd: backendDir, env, shell: process.platform === 'win32' }
        );
      }
    }
  } else if (backendUp) {
    serviceStatus.backend = 'external';
  }
}

function stopManagedServices() {
  while (childProcesses.length > 0) {
    const { proc } = childProcesses.pop();
    if (!proc || proc.killed) continue;
    try {
      if (process.platform === 'win32' && proc.pid) {
        spawn('taskkill', ['/pid', String(proc.pid), '/f', '/t'], { windowsHide: true });
      } else {
        proc.kill('SIGTERM');
      }
    } catch {
      // Ignore already-exited child
    }
  }
}

function resolveRendererEntry() {
  const bundled = path.join(__dirname, 'renderer', 'index.html');
  if (fs.existsSync(bundled)) return bundled;
  const siblingDist = path.resolve(__dirname, '..', 'frontend', 'dist', 'index.html');
  if (fs.existsSync(siblingDist)) return siblingDist;
  return null;
}

function listenLoopback(server, ports) {
  return new Promise((resolve, reject) => {
    const tryPort = (index) => {
      const port = ports[index];
      const onError = (err) => {
        if (err && (err.code === 'EADDRINUSE' || err.code === 'EACCES') && index + 1 < ports.length) {
          tryPort(index + 1);
          return;
        }
        reject(err);
      };
      server.once('error', onError);
      server.listen(port, '127.0.0.1', () => {
        server.removeListener('error', onError);
        resolve(server.address().port);
      });
    };
    tryPort(0);
  });
}

function proxyApiRequest(req, res) {
  let targetUrl;
  try {
    targetUrl = new URL(req.url || '/', API_BASE_URL);
  } catch {
    res.writeHead(400, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ error: 'Invalid API request path' }));
    return;
  }

  const transport = targetUrl.protocol === 'https:' ? https : http;
  const forwardHeaders = { ...req.headers };
  forwardHeaders.host = targetUrl.host;
  // Strip Origin/Referer so loopback proxy behaves like a same-origin backend call (no CORS/null-origin issues)
  delete forwardHeaders.origin;
  delete forwardHeaders.referer;
  delete forwardHeaders['sec-fetch-site'];
  delete forwardHeaders['sec-fetch-mode'];
  delete forwardHeaders['sec-fetch-dest'];

  if (!REMOTE_SERVER_URL && serviceStatus.backend !== 'external' && API_TOKEN) {
    forwardHeaders['x-finvault-token'] = API_TOKEN;
  }

  const proxyReq = transport.request(
    {
      protocol: targetUrl.protocol,
      hostname: targetUrl.hostname,
      port: targetUrl.port || (targetUrl.protocol === 'https:' ? 443 : 80),
      path: `${targetUrl.pathname}${targetUrl.search}`,
      method: req.method,
      headers: forwardHeaders,
    },
    (proxyRes) => {
      const responseHeaders = { ...proxyRes.headers };
      delete responseHeaders['access-control-allow-origin'];
      delete responseHeaders['access-control-allow-credentials'];
      res.writeHead(proxyRes.statusCode || 502, responseHeaders);
      proxyRes.pipe(res);
    }
  );

  proxyReq.on('error', () => {
    if (!res.headersSent) {
      res.writeHead(502, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ error: `Unable to reach FinVault backend at ${API_BASE_URL}` }));
    } else {
      res.destroy();
    }
  });

  req.pipe(proxyReq);
}

async function startLocalUiServer() {
  if (IS_DEV || localServer) return localOrigin;
  const entry = resolveRendererEntry();
  if (!entry) return '';
  const rendererDir = path.resolve(path.dirname(entry));

  const server = http.createServer((req, res) => {
    // Defense-in-depth: block DNS rebinding and cross-origin browser requests to the loopback proxy
    if (localHostHeader && req.headers.host !== localHostHeader) {
      res.writeHead(403, { 'Content-Type': 'text/plain; charset=utf-8' });
      res.end('Forbidden');
      return;
    }
    const reqOrigin = req.headers.origin;
    if (reqOrigin && reqOrigin !== localOrigin) {
      res.writeHead(403, { 'Content-Type': 'text/plain; charset=utf-8' });
      res.end('Forbidden');
      return;
    }

    const reqUrl = new URL(req.url || '/', localOrigin || 'http://127.0.0.1');
    if (reqUrl.pathname === '/api' || reqUrl.pathname.startsWith('/api/')) {
      proxyApiRequest(req, res);
      return;
    }

    if (req.method !== 'GET' && req.method !== 'HEAD') {
      res.writeHead(405, { 'Content-Type': 'text/plain; charset=utf-8' });
      res.end('Method Not Allowed');
      return;
    }

    let decodedPath;
    try {
      decodedPath = decodeURIComponent(reqUrl.pathname);
    } catch {
      res.writeHead(400, { 'Content-Type': 'text/plain; charset=utf-8' });
      res.end('Bad Request');
      return;
    }

    const relPath = decodedPath === '/' ? 'index.html' : decodedPath.replace(/^\/+/, '');
    const candidate = path.resolve(rendererDir, relPath);
    if (candidate !== rendererDir && !candidate.startsWith(rendererDir + path.sep)) {
      res.writeHead(403, { 'Content-Type': 'text/plain; charset=utf-8' });
      res.end('Forbidden');
      return;
    }

    let filePath = candidate;
    if (!fs.existsSync(filePath) || fs.statSync(filePath).isDirectory()) {
      if (path.extname(relPath)) {
        res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
        res.end('Not Found');
        return;
      }
      filePath = entry;
    }

    const ext = path.extname(filePath).toLowerCase();
    const contentType = MIME_TYPES[ext] || 'application/octet-stream';
    res.writeHead(200, {
      'Content-Type': contentType,
      'X-Content-Type-Options': 'nosniff',
      'Cache-Control': ext === '.html' ? 'no-store' : 'public, max-age=3600',
    });
    if (req.method === 'HEAD') {
      res.end();
      return;
    }
    fs.createReadStream(filePath).pipe(res);
  });

  // Prefer deterministic loopback port so localStorage (theme, remembered email) persists across restarts
  const port = await listenLoopback(server, [18473, 18474, 18475, 0]);
  localServer = server;
  localHostHeader = `127.0.0.1:${port}`;
  localOrigin = `http://${localHostHeader}`;
  return localOrigin;
}

function buildAppMenu() {
  const isMac = process.platform === 'darwin';
  const template = [
    ...(isMac
      ? [
          {
            label: app.name,
            submenu: [
              { role: 'about' },
              {
                label: 'Check for Updates…',
                click: () => {
                  updater?.checkForUpdates().then((st) => {
                    if (st.status === 'up-to-date' && mainWindow) {
                      dialog.showMessageBox(mainWindow, {
                        type: 'info',
                        title: 'FinVault Updates',
                        message: 'You are up to date',
                        detail: st.message,
                        buttons: ['OK'],
                      });
                    } else if (st.status === 'error' && mainWindow) {
                      dialog.showMessageBox(mainWindow, {
                        type: 'warning',
                        title: 'FinVault Updates',
                        message: 'Could not check for updates',
                        detail: st.message,
                        buttons: ['OK'],
                      });
                    }
                  });
                },
              },
              { type: 'separator' },
              { role: 'hide' },
              { role: 'hideOthers' },
              { role: 'unhide' },
              { type: 'separator' },
              { role: 'quit' },
            ],
          },
        ]
      : []),
    {
      label: 'Vault',
      submenu: [
        {
          label: 'Lock Vault Now',
          accelerator: 'CmdOrCtrl+L',
          click: async () => {
            await postVaultLock();
            mainWindow?.webContents.send('finvault:lock-requested');
          },
        },
        {
          label: 'Pair Mobile Device…',
          click: () => {
            dialog.showMessageBox(mainWindow, {
              type: 'info',
              title: 'Pair Android / Mobile Device',
              message: 'Connect via Encrypted Wi-Fi (finvault-sync-v1)',
              detail:
                '1. Open Settings → General & Security → Mobile Device Sync.\n' +
                '2. Turn on the Mobile Device Sync switch.\n' +
                '3. Click "Pair New Device" to generate a single-use 6-digit code.\n' +
                '4. On Android FinVault, go to Vault → Pair With Mac and enter the shown IP, port, and code.\n\n' +
                `Local Services: Backend=${serviceStatus.backend}, Worker=${serviceStatus.worker}, Vault=${serviceStatus.vaultService}`,
              buttons: ['OK'],
            });
          },
        },
        { type: 'separator' },
        isMac ? { role: 'close' } : { role: 'quit' },
      ],
    },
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
        { role: 'resetZoom' },
        { role: 'zoomIn' },
        { role: 'zoomOut' },
        { type: 'separator' },
        { role: 'togglefullscreen' },
      ],
    },
    {
      label: 'Help',
      submenu: [
        {
          label: 'Check for Updates…',
          click: () => {
            updater?.checkForUpdates().then((st) => {
              if (st.status === 'up-to-date' && mainWindow) {
                dialog.showMessageBox(mainWindow, {
                  type: 'info',
                  title: 'FinVault Updates',
                  message: 'You are up to date',
                  detail: st.message,
                  buttons: ['OK'],
                });
              }
            });
          },
        },
        { type: 'separator' },
        {
          label: 'Privacy & Security Info',
          click: () => {
            dialog.showMessageBox(mainWindow, {
              type: 'info',
              title: 'FinVault Security Architecture',
              message: '100% Local-First & Encrypted',
              detail:
                '• AES-256-GCM encryption with PBKDF2-HMAC-SHA256 (600,000 iterations).\n' +
                '• Master key lives strictly in RAM and auto-locks after 15 minutes idle or OS screen lock.\n' +
                '• Electron sandbox enabled: nodeIntegration=false, contextIsolation=true.\n' +
                '• Ephemeral per-session service tokens isolate local backend, worker, and vault APIs.',
            });
          },
        },
      ],
    },
  ];
  Menu.setApplicationMenu(Menu.buildFromTemplate(template));
}

function createMainWindow({ showSetupFirst = false } = {}) {
  const iconPath = path.join(__dirname, 'build', process.platform === 'win32' ? 'icon.ico' : 'icon.png');
  const saved = stateStore ? stateStore.getState() : null;
  const bounds = saved?.windowBounds || { width: 1280, height: 820, x: null, y: null, maximized: false };
  const visible = isBoundsVisibleOnDisplays(bounds, screen.getAllDisplays());

  mainWindow = new BrowserWindow({
    width: bounds.width,
    height: bounds.height,
    ...(visible ? { x: bounds.x, y: bounds.y } : {}),
    minWidth: 380,
    minHeight: 600,
    title: 'FinVault — Local Personal Finance',
    backgroundColor: '#13080d',
    show: false,
    ...(fs.existsSync(iconPath) ? { icon: iconPath } : {}),
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
      webSecurity: true,
      allowRunningInsecureContent: false,
      spellcheck: false,
    },
  });

  if (bounds.maximized) {
    mainWindow.maximize();
  }

  const persistWindowBounds = () => {
    if (!mainWindow || !stateStore || mainWindow.isDestroyed()) return;
    if (boundsSaveTimer) clearTimeout(boundsSaveTimer);
    boundsSaveTimer = setTimeout(() => {
      if (!mainWindow || mainWindow.isDestroyed()) return;
      const maximized = mainWindow.isMaximized();
      const b = maximized ? mainWindow.getNormalBounds() : mainWindow.getBounds();
      stateStore.update({
        windowBounds: { width: b.width, height: b.height, x: b.x, y: b.y, maximized },
      });
    }, 250);
  };
  mainWindow.on('resize', persistWindowBounds);
  mainWindow.on('move', persistWindowBounds);
  mainWindow.on('maximize', persistWindowBounds);
  mainWindow.on('unmaximize', persistWindowBounds);
  mainWindow.on('close', () => {
    if (boundsSaveTimer) clearTimeout(boundsSaveTimer);
    if (!mainWindow || !stateStore || mainWindow.isDestroyed()) return;
    const maximized = mainWindow.isMaximized();
    const b = maximized ? mainWindow.getNormalBounds() : mainWindow.getBounds();
    stateStore.update({
      windowBounds: { width: b.width, height: b.height, x: b.x, y: b.y, maximized },
    });
  });

  // Strict security: prevent arbitrary navigation or popups
  mainWindow.webContents.setWindowOpenHandler(({ url }) => {
    try {
      const parsed = new URL(url);
      if (
        (parsed.protocol === 'https:' && parsed.hostname === 'accounts.google.com') ||
        isAllowedExternalUrl(url)
      ) {
        shell.openExternal(url);
      }
    } catch {
      // Reject malformed URLs
    }
    return { action: 'deny' };
  });

  mainWindow.webContents.on('will-navigate', (event, targetUrl) => {
    const setupFileUrl = `file://${path.join(__dirname, 'setup-ui.html')}`;
    const allowed =
      (localOrigin && targetUrl.startsWith(`${localOrigin}/`)) ||
      (IS_DEV && targetUrl.startsWith(DEV_URL)) ||
      targetUrl.startsWith(setupFileUrl);
    if (!allowed) {
      event.preventDefault();
    }
  });

  mainWindow.once('ready-to-show', () => {
    mainWindow?.show();
  });

  if (showSetupFirst) {
    mainWindow.loadFile(path.join(__dirname, 'setup-ui.html'));
  } else if (IS_DEV) {
    mainWindow.loadURL(DEV_URL);
  } else if (localOrigin) {
    mainWindow.loadURL(`${localOrigin}/`);
  } else {
    mainWindow.loadFile(path.join(__dirname, 'setup-ui.html'));
  }
}

function registerIpcHandlers() {
  const isExternalBackend = () => serviceStatus.backend === 'external';

  ipcMain.on('finvault:get-runtime-config', (event) => {
    event.returnValue = {
      // Same-origin loopback proxy (or Vite dev proxy) serves /api/* with SameSite=Strict cookies intact
      apiBaseUrl: '',
      apiToken: (IS_DEV && !REMOTE_SERVER_URL && !isExternalBackend()) ? API_TOKEN : '',
      platform: process.platform,
    };
  });

  ipcMain.handle('finvault:pick-mailbox-path', async () => {
    if (!mainWindow) return null;
    const result = await dialog.showOpenDialog(mainWindow, {
      title: 'Select MailCraft, MBOX, or EML Mailbox',
      properties: ['openFile', 'openDirectory'],
      filters: [
        { name: 'Mail Archives', extensions: ['mailcraft', 'mbox', 'eml'] },
        { name: 'All Files', extensions: ['*'] },
      ],
    });
    if (result.canceled || result.filePaths.length === 0) return null;
    return result.filePaths[0];
  });

  ipcMain.handle('finvault:save-vault-bundle', async (_event, jsonContent) => {
    if (!mainWindow || typeof jsonContent !== 'string' || jsonContent.length > 10 * 1024 * 1024) {
      return { saved: false };
    }
    const result = await dialog.showSaveDialog(mainWindow, {
      title: 'Export Encrypted FinVault Backup (.fvault)',
      defaultPath: path.join(app.getPath('documents'), 'finvault-backup.fvault'),
      filters: [{ name: 'FinVault Encrypted Backup', extensions: ['fvault', 'json'] }],
    });
    if (result.canceled || !result.filePath) {
      return { saved: false };
    }
    fs.writeFileSync(result.filePath, jsonContent, { encoding: 'utf8', mode: 0o600 });
    return { saved: true, path: path.basename(result.filePath) };
  });

  ipcMain.handle('finvault:get-update-state', () => updater?.getState() || null);
  ipcMain.handle('finvault:check-for-updates', () => updater?.checkForUpdates() || null);
  ipcMain.handle('finvault:install-update', () => updater?.downloadAndInstall() || null);
  ipcMain.handle('finvault:set-auto-update', (_event, enabled) => updater?.setAutoCheck(Boolean(enabled)) || null);
  ipcMain.handle('finvault:open-release-page', () => updater?.openReleasePage() || { opened: false });

  // Persistent app state (resume last section, theme, window bounds, launch at login)
  ipcMain.handle('finvault:get-app-state', () => stateStore?.getState() || null);
  ipcMain.handle('finvault:save-app-state', (_event, patch) => {
    if (!stateStore || !patch || typeof patch !== 'object') return null;
    return stateStore.update({
      ...(patch.lastSection !== undefined ? { lastSection: patch.lastSection } : {}),
      ...(patch.theme !== undefined ? { theme: patch.theme } : {}),
      ...(patch.setupDismissed !== undefined ? { setupDismissed: patch.setupDismissed } : {}),
    });
  });
  ipcMain.handle('finvault:set-launch-at-login', (_event, enabled) => {
    const flag = Boolean(enabled);
    if (process.platform === 'darwin' || process.platform === 'win32') {
      try {
        app.setLoginItemSettings({ openAtLogin: flag, openAsHidden: false });
      } catch {
        // Ignore OS-level restrictions in unsigned dev shells
      }
    }
    return stateStore ? stateStore.update({ launchAtLogin: flag }) : { launchAtLogin: flag };
  });

  // First-run requirements check & guided allowlisted installer
  ipcMain.handle('finvault:check-requirements', () =>
    detectRequirements({ repoRoot: resolveRepoRoot(), javaHome: findJavaHome() })
  );
  ipcMain.handle('finvault:install-requirement', async (_event, reqId) => {
    const plan = buildInstallPlan(String(reqId || ''));
    if (!plan || !plan.cmd) {
      return {
        ok: false,
        code: 1,
        error: 'Automatic install is unavailable for this item. Open the GitHub setup guide for manual steps.',
      };
    }
    const confirm = await dialog.showMessageBox(mainWindow, {
      type: 'question',
      title: 'Confirm Installation',
      message: `Install "${reqId}" using your system package manager?`,
      detail: `FinVault will run:\n\n  ${plan.display}\n\nClick Install to continue or Cancel to review the manual guide.`,
      buttons: ['Cancel', 'Install'],
      defaultId: 1,
      cancelId: 0,
    });
    if (confirm.response !== 1) {
      return { ok: false, code: 0, cancelled: true, error: 'Installation cancelled.' };
    }
    return runAllowlistedInstall(String(reqId), (chunk) => {
      mainWindow?.webContents.send('finvault:setup-log', chunk);
    });
  });
  ipcMain.handle('finvault:open-external-docs', (_event, rawUrl) => {
    if (!isAllowedExternalUrl(rawUrl)) return { opened: false };
    shell.openExternal(String(rawUrl));
    return { opened: true };
  });
  ipcMain.handle('finvault:retry-startup', async () => {
    await startLocalServicesIfNeeded();
    const ready = REMOTE_SERVER_URL ? true : await waitForBackendReady(10000);
    if (ready && mainWindow) {
      if (IS_DEV) {
        await mainWindow.loadURL(DEV_URL);
      } else {
        await startLocalUiServer();
        if (localOrigin) await mainWindow.loadURL(`${localOrigin}/`);
      }
    }
    return { ready };
  });
}

const gotSingleInstanceLock = app.requestSingleInstanceLock();
if (!gotSingleInstanceLock) {
  app.quit();
} else {
  app.on('second-instance', () => {
    if (mainWindow) {
      if (mainWindow.isMinimized()) mainWindow.restore();
      mainWindow.focus();
    }
  });

  app.whenReady().then(async () => {
    stateStore = createStateStore(path.join(app.getPath('userData'), 'app-state.json'));
    stateStore.load();
    updater = createUpdater({
      onStateChange: (nextState) => {
        mainWindow?.webContents.send('finvault:update-status', nextState);
      },
    });
    registerIpcHandlers();
    buildAppMenu();
    await startLocalServicesIfNeeded();
    await startLocalUiServer();
    let showSetupFirst = false;
    if (AUTO_START_SERVICES && !REMOTE_SERVER_URL) {
      const up = await waitForBackendReady(5500);
      if (!up) {
        const reqs = await detectRequirements({ repoRoot: resolveRepoRoot(), javaHome: findJavaHome() });
        showSetupFirst = !reqs.allRequiredReady;
      }
    }
    createMainWindow({ showSetupFirst });
    updater.startAutoChecks();

    powerMonitor.on('lock-screen', async () => {
      await postVaultLock();
      mainWindow?.webContents.send('finvault:lock-requested');
    });
    powerMonitor.on('suspend', async () => {
      await postVaultLock();
      mainWindow?.webContents.send('finvault:lock-requested');
    });

    app.on('activate', () => {
      if (BrowserWindow.getAllWindows().length === 0) {
        createMainWindow();
      }
    });
  });

  app.on('window-all-closed', () => {
    if (process.platform !== 'darwin') {
      app.quit();
    }
  });

  app.on('before-quit', () => {
    if (localServer) {
      try {
        localServer.close();
      } catch {
        // Ignore close error on shutdown
      }
      localServer = null;
    }
    postVaultLock().finally(() => stopManagedServices());
    stopManagedServices();
  });
}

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
const { pathToFileURL } = require('url');
const { createUpdater } = require('./updater');
const { createStateStore, isBoundsVisibleOnDisplays } = require('./state');
const {
  buildInstallPlan,
  detectRequirements,
  findBackendJar,
  findPostgresBin,
  findPythonCandidates,
  isAllowedExternalUrl,
  resolveBestJava,
  runAllowlistedInstall,
  startLocalPostgresService,
} = require('./setup');
const {
  backupAndResetLocalDatabase,
  createServiceLogger,
  diagnoseStartupError,
  ensureLocalDatabaseExists,
  ensurePythonServiceEnv,
  findFreeLoopbackPort,
  getDbConnectionSettings,
  killProcessTreeSync,
  reapStaleProcesses,
  writePidRegistry,
} = require('./runtime');

const PREFERRED_BACKEND_PORT = Number(process.env.FINVAULT_SERVER_PORT || 8085);
const PREFERRED_WORKER_PORT = Number(process.env.FINVAULT_WORKER_PORT || 8001);
const PREFERRED_VAULT_PORT = Number(process.env.VAULT_PORT || 8002);
const REMOTE_SERVER_URL = (process.env.FINVAULT_SERVER_URL || '').trim().replace(/\/$/, '');
const IS_DEV = process.env.FINVAULT_DESKTOP_DEV === '1';
const DEV_URL = process.env.FINVAULT_DEV_URL || 'http://127.0.0.1:5173';
const USE_EXTERNAL_SERVICES =
  Boolean(REMOTE_SERVER_URL) ||
  process.env.FINVAULT_NO_AUTOSTART === '1' ||
  process.env.FINVAULT_USE_EXTERNAL_SERVICES === '1';
const AUTO_START_SERVICES = !USE_EXTERNAL_SERVICES;

// Ephemeral per-session CSPRNG tokens protect localhost APIs from other local processes/sites
const API_TOKEN = REMOTE_SERVER_URL
  ? ''
  : (process.env.FINVAULT_API_TOKEN || crypto.randomBytes(32).toString('hex'));
const WORKER_TOKEN = process.env.FINVAULT_WORKER_TOKEN || crypto.randomBytes(32).toString('hex');
const VAULT_TOKEN = process.env.FINVAULT_VAULT_TOKEN || crypto.randomBytes(32).toString('hex');
const SESSION_SECRETS = [API_TOKEN, WORKER_TOKEN, VAULT_TOKEN].filter(Boolean);

const WORKER_REQUIRED_MODULES = ['fastapi', 'uvicorn', 'pydantic', 'pikepdf', 'pdfplumber', 'fitz'];
const VAULT_REQUIRED_MODULES = ['fastapi', 'uvicorn', 'pydantic', 'cryptography'];

const activePorts = {
  backend: PREFERRED_BACKEND_PORT,
  worker: PREFERRED_WORKER_PORT,
  vaultService: PREFERRED_VAULT_PORT,
};

const childProcesses = [];
const serviceLoggers = {};
const serviceExitCodes = {};

let mainWindow = null;
let localServer = null;
let localOrigin = '';
let localHostHeader = '';
let updater = null;
let stateStore = null;
let boundsSaveTimer = null;
let bootstrapInProgress = false;
let isQuitting = false;
let quitCleanupDone = false;

let serviceStatus = {
  vaultService: 'stopped',
  worker: 'stopped',
  backend: 'stopped',
};

let startupState = {
  phase: 'starting',
  step: 'Initializing FinVault…',
  detail: 'Checking local runtime components',
  percent: 5,
  diagnosis: null,
  requirements: null,
  logsTail: '',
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

function getLogsDir() {
  return path.join(app.getPath('userData'), 'logs');
}

function getVenvBaseDir() {
  return path.join(app.getPath('userData'), 'venvs');
}

function getPidRegistryPath() {
  return path.join(app.getPath('userData'), 'runtime-pids.json');
}

function getBackupDir() {
  return path.join(app.getPath('userData'), 'backups');
}

function getActiveBackendUrl() {
  return REMOTE_SERVER_URL || `http://127.0.0.1:${activePorts.backend}`;
}

function emitStartupState(patch) {
  startupState = { ...startupState, ...patch };
  if (mainWindow && !mainWindow.isDestroyed()) {
    mainWindow.webContents.send('finvault:startup-status', startupState);
  }
}

function emitSetupLog(chunk) {
  if (mainWindow && !mainWindow.isDestroyed()) {
    mainWindow.webContents.send('finvault:setup-log', String(chunk || ''));
  }
}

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

function checkHttpUp(urlString, timeoutMs = 1500) {
  return new Promise((resolve) => {
    const req = http.get(urlString, { timeout: timeoutMs }, (res) => {
      res.resume();
      resolve(res.statusCode === 200);
    });
    req.on('error', () => resolve(false));
    req.on('timeout', () => {
      req.destroy();
      resolve(false);
    });
  });
}

async function waitForServiceReady({ name, url, timeoutMs = 30000 }) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (serviceStatus[name] === 'stopped' || serviceStatus[name] === 'error') {
      return false;
    }
    if (await checkHttpUp(url, 1200)) {
      serviceStatus[name] = 'running';
      return true;
    }
    await new Promise((r) => setTimeout(r, 400));
  }
  return false;
}

function postVaultLock(timeoutMs = 800) {
  if (REMOTE_SERVER_URL) return Promise.resolve(false);
  return new Promise((resolve) => {
    const req = http.request(
      `${getActiveBackendUrl()}/api/vault/lock`,
      {
        method: 'POST',
        timeout: timeoutMs,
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

function persistManagedPids() {
  const entries = childProcesses
    .filter((item) => item.proc && Number.isInteger(item.proc.pid) && !item.proc.killed && item.proc.exitCode === null)
    .map((item) => ({
      name: item.name,
      pid: item.proc.pid,
      match: item.match,
      port: item.port,
    }));
  writePidRegistry(getPidRegistryPath(), entries);
}

function spawnManaged(name, cmd, args, options, { match, port }) {
  const logger = createServiceLogger(getLogsDir(), name, SESSION_SECRETS);
  serviceLoggers[name] = logger;
  serviceExitCodes[name] = null;

  try {
    const proc = spawn(cmd, args, {
      ...options,
      stdio: ['ignore', 'pipe', 'pipe'],
      windowsHide: true,
      detached: process.platform !== 'win32',
    });

    proc.stdout?.on('data', (buf) => {
      const text = buf.toString('utf8');
      logger.append(text);
    });
    proc.stderr?.on('data', (buf) => {
      const text = buf.toString('utf8');
      logger.append(text);
    });

    const record = { name, proc, match, port };
    childProcesses.push(record);
    serviceStatus[name] = 'starting';
    persistManagedPids();

    proc.on('exit', (code) => {
      serviceExitCodes[name] = code;
      if (serviceStatus[name] !== 'stopped') {
        serviceStatus[name] = 'stopped';
      }
      logger.append(`\n[exit] ${name} exited with code ${code}\n`);
      persistManagedPids();
    });
    proc.on('error', (err) => {
      serviceStatus[name] = 'error';
      logger.append(`\n[error] Failed to spawn ${name}: ${err.message}\n`);
      persistManagedPids();
    });
    return proc;
  } catch (err) {
    serviceStatus[name] = 'error';
    logger.append(`\n[error] Exception spawning ${name}: ${err.message}\n`);
    return null;
  }
}

function stopManagedServicesSync() {
  while (childProcesses.length > 0) {
    const { proc } = childProcesses.pop();
    killProcessTreeSync(proc);
  }
  serviceStatus = {
    vaultService: 'stopped',
    worker: 'stopped',
    backend: 'stopped',
  };
  writePidRegistry(getPidRegistryPath(), []);
}

async function navigateToApp() {
  if (!mainWindow || mainWindow.isDestroyed()) return;
  if (IS_DEV) {
    await mainWindow.loadURL(DEV_URL);
    return;
  }
  await startLocalUiServer();
  if (localOrigin) {
    await mainWindow.loadURL(`${localOrigin}/`);
  }
}

async function bootstrapAndStartServices() {
  if (bootstrapInProgress) return { ready: false };
  bootstrapInProgress = true;

  try {
    await startLocalUiServer();

    if (!AUTO_START_SERVICES) {
      serviceStatus.backend = 'external';
      serviceStatus.worker = 'external';
      serviceStatus.vaultService = 'external';
      emitStartupState({
        phase: 'ready',
        step: 'Connected to configured server',
        detail: getActiveBackendUrl(),
        percent: 100,
        diagnosis: null,
      });
      await navigateToApp();
      return { ready: true };
    }

    const repoRoot = resolveRepoRoot();
    const bootstrapLogger = createServiceLogger(getLogsDir(), 'bootstrap', SESSION_SECRETS);

    emitStartupState({
      phase: 'starting',
      step: 'Checking system requirements…',
      detail: 'Verifying Java, PostgreSQL, Python, and FinVault bundle',
      percent: 10,
      diagnosis: null,
      logsTail: '',
    });

    const javaInfo = await resolveBestJava('');
    const reqs = await detectRequirements({
      repoRoot,
      javaHome: javaInfo.javaHome,
      venvBaseDir: getVenvBaseDir(),
    });

    if (!reqs.allRequiredReady) {
      emitStartupState({
        phase: 'setup',
        step: 'Finish setup to launch FinVault',
        detail: `${reqs.missingRequiredCount} required item(s) need attention.`,
        percent: 15,
        requirements: reqs,
        diagnosis: null,
      });
      return { ready: false };
    }

    if (!repoRoot) {
      emitStartupState({
        phase: 'error',
        step: 'App bundle incomplete',
        detail: 'Could not locate FinVault service files.',
        percent: 15,
        diagnosis: {
          code: 'BUNDLE_MISSING',
          title: 'FinVault Core Files Missing',
          detail: 'Reinstall FinVault from the official installer or build backend/ cleanly.',
          actions: ['open_logs', 'open_guide'],
        },
        requirements: reqs,
      });
      return { ready: false };
    }

    // 1. Clean up any orphaned FinVault processes from a previous crashed session
    emitStartupState({
      phase: 'starting',
      step: 'Cleaning up previous session…',
      detail: 'Ensuring no stale helper processes remain',
      percent: 22,
      requirements: reqs,
    });
    stopManagedServicesSync();
    const reaped = reapStaleProcesses(getPidRegistryPath());
    if (reaped.length > 0) {
      bootstrapLogger.append(`[bootstrap] Reaped stale FinVault PIDs: ${reaped.join(', ')}\n`);
    }

    // 2. Select conflict-free loopback ports so tokens always match across all 3 services
    const usedPorts = new Set();
    activePorts.vaultService = await findFreeLoopbackPort(PREFERRED_VAULT_PORT, usedPorts);
    usedPorts.add(activePorts.vaultService);
    activePorts.worker = await findFreeLoopbackPort(PREFERRED_WORKER_PORT, usedPorts);
    usedPorts.add(activePorts.worker);
    activePorts.backend = await findFreeLoopbackPort(PREFERRED_BACKEND_PORT, usedPorts);
    usedPorts.add(activePorts.backend);

    bootstrapLogger.append(
      `[bootstrap] Selected local ports backend=${activePorts.backend}, worker=${activePorts.worker}, vault=${activePorts.vaultService}\n`
    );

    // 3. Auto-create local database if PostgreSQL is reachable and "finvault" doesn't exist yet
    const db = getDbConnectionSettings();
    const psqlBin = findPostgresBin('psql');
    if (psqlBin) {
      emitStartupState({
        phase: 'starting',
        step: 'Checking local database…',
        detail: `Connecting to PostgreSQL on ${db.host}:${db.port}`,
        percent: 30,
      });
      const dbCheck = await ensureLocalDatabaseExists({
        psqlBin,
        db,
        onLog: (chunk) => {
          bootstrapLogger.append(chunk);
          emitSetupLog(chunk);
        },
      });
      if (!dbCheck.ok && dbCheck.authFailed) {
        emitStartupState({
          phase: 'error',
          step: 'Database sign-in failed',
          detail: 'PostgreSQL rejected the default credentials.',
          percent: 30,
          diagnosis: diagnoseStartupError({ serviceName: 'backend', logText: dbCheck.error || 'password authentication failed' }),
          requirements: reqs,
          logsTail: dbCheck.error || '',
        });
        return { ready: false };
      }
    }

    // 4. Auto-bootstrap isolated Python environments in writable userData (safe for Program Files & macOS .app)
    const vaultDir = path.join(repoRoot, 'vault-service');
    const workerDir = path.join(repoRoot, 'worker');
    const backendDir = path.join(repoRoot, 'backend');
    const pyCandidates = findPythonCandidates();
    const venvBaseDir = getVenvBaseDir();

    emitStartupState({
      phase: 'starting',
      step: 'Preparing Vault helper runtime…',
      detail: 'Checking isolated Python dependencies',
      percent: 42,
    });
    const vaultEnv = await ensurePythonServiceEnv({
      serviceName: 'vault-service',
      serviceDir: vaultDir,
      venvBaseDir,
      systemPythonCandidates: pyCandidates,
      requiredModules: VAULT_REQUIRED_MODULES,
      onProgress: (msg) => emitStartupState({ step: msg, detail: 'One-time automatic setup' }),
      onLog: (chunk) => {
        bootstrapLogger.append(chunk);
        emitSetupLog(chunk);
      },
    });
    if (!vaultEnv.ok) {
      emitStartupState({
        phase: 'error',
        step: 'Vault setup failed',
        detail: vaultEnv.error,
        percent: 42,
        diagnosis: {
          code: vaultEnv.code || 'PYTHON_DEPS_MISSING',
          title: 'Vault Helper Setup Failed',
          detail: vaultEnv.error,
          actions: ['retry', 'open_logs', 'open_guide'],
        },
        requirements: reqs,
        logsTail: bootstrapLogger.getTail(),
      });
      return { ready: false };
    }

    emitStartupState({
      phase: 'starting',
      step: 'Preparing PDF worker runtime…',
      detail: 'Checking isolated Python dependencies',
      percent: 55,
    });
    const workerEnv = await ensurePythonServiceEnv({
      serviceName: 'worker',
      serviceDir: workerDir,
      venvBaseDir,
      systemPythonCandidates: pyCandidates,
      requiredModules: WORKER_REQUIRED_MODULES,
      onProgress: (msg) => emitStartupState({ step: msg, detail: 'One-time automatic setup' }),
      onLog: (chunk) => {
        bootstrapLogger.append(chunk);
        emitSetupLog(chunk);
      },
    });
    if (!workerEnv.ok) {
      emitStartupState({
        phase: 'error',
        step: 'PDF worker setup failed',
        detail: workerEnv.error,
        percent: 55,
        diagnosis: {
          code: workerEnv.code || 'PYTHON_DEPS_MISSING',
          title: 'PDF Worker Setup Failed',
          detail: workerEnv.error,
          actions: ['retry', 'open_logs', 'open_guide'],
        },
        requirements: reqs,
        logsTail: bootstrapLogger.getTail(),
      });
      return { ready: false };
    }

    // 5. Launch Vault Service & PDF Worker with matching session tokens
    emitStartupState({
      phase: 'starting',
      step: 'Starting local helper services…',
      detail: 'Launching Vault and PDF worker on isolated loopback ports',
      percent: 68,
    });

    spawnManaged(
      'vaultService',
      vaultEnv.python,
      ['-m', 'uvicorn', 'app.main:app', '--host', '127.0.0.1', '--port', String(activePorts.vaultService)],
      {
        cwd: vaultDir,
        env: {
          ...process.env,
          FINVAULT_VAULT_TOKEN: VAULT_TOKEN,
          VAULT_PORT: String(activePorts.vaultService),
        },
      },
      { match: `port ${activePorts.vaultService}`, port: activePorts.vaultService }
    );

    spawnManaged(
      'worker',
      workerEnv.python,
      ['-m', 'uvicorn', 'app.main:app', '--host', '127.0.0.1', '--port', String(activePorts.worker)],
      {
        cwd: workerDir,
        env: {
          ...process.env,
          FINVAULT_WORKER_TOKEN: WORKER_TOKEN,
        },
      },
      { match: `port ${activePorts.worker}`, port: activePorts.worker }
    );

    const [vaultReady, workerReady] = await Promise.all([
      waitForServiceReady({
        name: 'vaultService',
        url: `http://127.0.0.1:${activePorts.vaultService}/health`,
        timeoutMs: 25000,
      }),
      waitForServiceReady({
        name: 'worker',
        url: `http://127.0.0.1:${activePorts.worker}/health`,
        timeoutMs: 25000,
      }),
    ]);

    if (!vaultReady || !workerReady) {
      const failedName = !vaultReady ? 'vaultService' : 'worker';
      const tail = serviceLoggers[failedName]?.getTail() || '';
      stopManagedServicesSync();
      emitStartupState({
        phase: 'error',
        step: `${failedName === 'vaultService' ? 'Vault' : 'PDF worker'} failed to start`,
        detail: 'Check details below or retry.',
        percent: 68,
        diagnosis: diagnoseStartupError({
          serviceName: failedName,
          logText: tail,
          exitCode: serviceExitCodes[failedName],
        }),
        requirements: reqs,
        logsTail: tail,
      });
      return { ready: false };
    }

    // 6. Launch Spring Boot backend with matching ports, origins, and tokens
    emitStartupState({
      phase: 'starting',
      step: 'Starting FinVault engine…',
      detail: 'Running local database checks and warming up services',
      percent: 82,
    });

    const allowedOrigins = [
      'http://localhost:5173',
      'http://127.0.0.1:5173',
      localOrigin,
      'null',
      'file://',
    ]
      .filter(Boolean)
      .join(',');

    const backendEnv = {
      ...process.env,
      FINVAULT_API_TOKEN: API_TOKEN,
      FINVAULT_WORKER_TOKEN: WORKER_TOKEN,
      FINVAULT_VAULT_TOKEN: VAULT_TOKEN,
      FINVAULT_SERVER_PORT: String(activePorts.backend),
      FINVAULT_WORKER_URL: `http://127.0.0.1:${activePorts.worker}`,
      FINVAULT_VAULT_SERVICE_URL: `http://127.0.0.1:${activePorts.vaultService}`,
      FINVAULT_ALLOWED_ORIGINS: allowedOrigins,
      FINVAULT_GMAIL_REDIRECT_URI:
        process.env.FINVAULT_GMAIL_REDIRECT_URI ||
        `http://localhost:${activePorts.backend}/api/gmail/oauth/callback`,
      ...(javaInfo.javaHome ? { JAVA_HOME: javaInfo.javaHome } : {}),
    };

    const jarPath = findBackendJar(repoRoot);
    if (jarPath) {
      spawnManaged(
        'backend',
        javaInfo.javaBin,
        ['-Xmx512m', '-jar', jarPath],
        { cwd: backendDir, env: backendEnv },
        { match: path.basename(jarPath), port: activePorts.backend }
      );
    } else {
      const mvnw = path.join(backendDir, process.platform === 'win32' ? 'mvnw.cmd' : 'mvnw');
      spawnManaged(
        'backend',
        mvnw,
        ['spring-boot:run', '-Dspring-boot.run.jvmArguments=-Xmx512m'],
        { cwd: backendDir, env: backendEnv, shell: process.platform === 'win32' },
        { match: 'finvault-backend', port: activePorts.backend }
      );
    }

    const backendReady = await waitForServiceReady({
      name: 'backend',
      url: `http://127.0.0.1:${activePorts.backend}/api/health`,
      timeoutMs: 60000,
    });

    if (!backendReady) {
      const tail = serviceLoggers.backend?.getTail() || '';
      stopManagedServicesSync();
      emitStartupState({
        phase: 'error',
        step: 'FinVault engine failed to start',
        detail: 'See recovery options below.',
        percent: 82,
        diagnosis: diagnoseStartupError({
          serviceName: 'backend',
          logText: tail,
          exitCode: serviceExitCodes.backend,
        }),
        requirements: reqs,
        logsTail: tail,
      });
      return { ready: false };
    }

    emitStartupState({
      phase: 'ready',
      step: 'FinVault is ready',
      detail: 'Opening your local workspace…',
      percent: 100,
      diagnosis: null,
    });

    await navigateToApp();
    return { ready: true };
  } catch (err) {
    stopManagedServicesSync();
    emitStartupState({
      phase: 'error',
      step: 'Unexpected startup error',
      detail: err.message,
      percent: 0,
      diagnosis: {
        code: 'UNEXPECTED',
        title: 'Startup Interrupted',
        detail: err.message || 'An unexpected error occurred while starting FinVault.',
        actions: ['retry', 'open_logs', 'open_guide'],
      },
      logsTail: '',
    });
    return { ready: false };
  } finally {
    bootstrapInProgress = false;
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
  const backendBase = getActiveBackendUrl();
  let targetUrl;
  try {
    targetUrl = new URL(req.url || '/', backendBase);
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
      res.end(JSON.stringify({ error: `Unable to reach FinVault backend at ${backendBase}` }));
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
                `Local Services: Backend=${serviceStatus.backend} (:${activePorts.backend}), Worker=${serviceStatus.worker} (:${activePorts.worker}), Vault=${serviceStatus.vaultService} (:${activePorts.vaultService})`,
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
          label: 'Open Logs Folder',
          click: () => {
            const dir = getLogsDir();
            fs.mkdirSync(dir, { recursive: true });
            shell.openPath(dir);
          },
        },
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

function createMainWindow() {
  const iconPath = path.join(__dirname, 'build', process.platform === 'win32' ? 'icon.ico' : 'icon.png');
  const saved = stateStore ? stateStore.getState() : null;
  const bounds = saved?.windowBounds || { width: 1280, height: 820, x: null, y: null, maximized: false };
  const visible = isBoundsVisibleOnDisplays(bounds, screen.getAllDisplays());
  const setupFilePath = path.join(__dirname, 'setup-ui.html');
  const setupFileUrl = pathToFileURL(setupFilePath).href;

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

  const logDesktopError = (kind, detail) => {
    try {
      const logDir = typeof getLogsDir === 'function' ? getLogsDir() : app.getPath('userData');
      fs.mkdirSync(logDir, { recursive: true });
      const logPath = path.join(logDir, 'desktop-errors.log');
      const line = `[${new Date().toISOString()}] ${kind}: ${String(detail || '').slice(0, 800)}\n`;
      fs.appendFileSync(logPath, line, { encoding: 'utf8', mode: 0o600 });
    } catch {
      // Ignore logging errors
    }
  };

  mainWindow.webContents.on('console-message', (_event, level, message, line, sourceId) => {
    if (level >= 3) {
      logDesktopError('CONSOLE_ERROR', `${message} (${sourceId}:${line})`);
    }
  });

  mainWindow.webContents.on('did-fail-load', (_event, errorCode, errorDescription, validatedURL, isMainFrame) => {
    if (!isMainFrame || errorCode === -3) return;
    logDesktopError('DID_FAIL_LOAD', `${errorCode} ${errorDescription} url=${validatedURL}`);
    const retryUrl = localOrigin ? `${localOrigin}/` : (IS_DEV ? DEV_URL : setupFileUrl);
    const retryAction = retryUrl
      ? `<a href="${retryUrl}" style="display:inline-block;padding:8px 14px;border-radius:8px;border:1px solid #d8b268;background:#3a1926;color:#f5d996;text-decoration:none">Retry</a>`
      : '';
    const html = `<!doctype html><html><body style="background:#13080d;color:#fce7f3;font-family:system-ui,sans-serif;display:grid;place-items:center;height:100vh;margin:0"><div style="max-width:460px;padding:28px;border:1px solid #592638;border-radius:16px;background:#1e0d15"><h2 style="margin:0 0 8px">FinVault could not load</h2><p style="margin:0 0 16px;font-size:13px;opacity:.85">${String(errorDescription || 'Page failed to load').replace(/[<>&]/g, '')} (code ${errorCode})</p>${retryAction}</div></body></html>`;
    mainWindow?.loadURL(`data:text/html;charset=utf-8,${encodeURIComponent(html)}`).catch(() => {});
    mainWindow?.show();
  });

  mainWindow.webContents.on('render-process-gone', (_event, details) => {
    logDesktopError('RENDER_PROCESS_GONE', `reason=${details?.reason} exitCode=${details?.exitCode}`);
    if (mainWindow && !mainWindow.isDestroyed() && details?.reason !== 'clean-exit') {
      setTimeout(() => {
        if (mainWindow && !mainWindow.isDestroyed()) {
          mainWindow.reload();
        }
      }, 400);
    }
  });

  setTimeout(() => {
    if (mainWindow && !mainWindow.isDestroyed() && !mainWindow.isVisible()) {
      mainWindow.show();
    }
  }, 3000);

  // Always show the sleek startup/recovery shell first so the app never flashes "Unable to reach the server."
  mainWindow.loadFile(setupFilePath);
}

function registerIpcHandlers() {
  const isExternalBackend = () => serviceStatus.backend === 'external';

  ipcMain.on('finvault:get-runtime-config', (event) => {
    event.returnValue = {
      apiBaseUrl: '',
      apiToken: IS_DEV && !REMOTE_SERVER_URL && !isExternalBackend() ? API_TOKEN : '',
      platform: process.platform,
    };
  });

  ipcMain.handle('finvault:get-startup-state', () => startupState);

  ipcMain.handle('finvault:open-logs-folder', () => {
    const dir = getLogsDir();
    fs.mkdirSync(dir, { recursive: true });
    shell.openPath(dir);
    return { opened: true };
  });

  ipcMain.handle('finvault:start-postgres', async () => {
    const res = await startLocalPostgresService();
    return { ok: res.ok, output: res.output || '' };
  });

  ipcMain.handle('finvault:backup-and-reset-db', async () => {
    const db = getDbConnectionSettings();
    const confirm = await dialog.showMessageBox(mainWindow, {
      type: 'warning',
      title: 'Back Up & Reset Local Database',
      message: `Reset local PostgreSQL database "${db.dbName}"?`,
      detail:
        'FinVault will attempt to export a SQL backup to your AppData backups folder first, then reset the local schema so FinVault can initialize cleanly.\n\n' +
        'All existing local records in this database will be cleared from the live app.',
      buttons: ['Cancel', 'Back Up & Reset'],
      defaultId: 0,
      cancelId: 0,
    });
    if (confirm.response !== 1) {
      return { ok: false, cancelled: true };
    }
    const logger = createServiceLogger(getLogsDir(), 'recovery', SESSION_SECRETS);
    const result = await backupAndResetLocalDatabase({
      psqlBin: findPostgresBin('psql'),
      pgDumpBin: findPostgresBin('pg_dump'),
      db,
      backupDir: getBackupDir(),
      onLog: (chunk) => {
        logger.append(chunk);
        emitSetupLog(chunk);
      },
    });
    if (result.ok) {
      bootstrapAndStartServices();
    }
    return result;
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

  ipcMain.handle('finvault:pick-gold-excel', async () => {
    if (!mainWindow) return null;
    const result = await dialog.showOpenDialog(mainWindow, {
      title: 'Select Gold Inventory Excel Workbook (.xlsx or .xls)',
      properties: ['openFile'],
      filters: [{ name: 'Excel Workbooks', extensions: ['xlsx', 'xls'] }],
    });
    if (result.canceled || result.filePaths.length === 0) return null;
    const filePath = result.filePaths[0];
    const ext = path.extname(filePath).toLowerCase();
    if (ext !== '.xlsx' && ext !== '.xls') {
      return { error: 'Upload an .xlsx or .xls workbook.' };
    }
    const stat = fs.statSync(filePath);
    if (stat.size <= 0) {
      return { error: 'Choose a non-empty Excel workbook.' };
    }
    if (stat.size > 10 * 1024 * 1024) {
      return { error: 'The Excel workbook must be 10 MB or smaller.' };
    }
    const bytes = fs.readFileSync(filePath);
    return {
      name: path.basename(filePath),
      size: stat.size,
      base64: bytes.toString('base64'),
      mimeType: ext === '.xls'
        ? 'application/vnd.ms-excel'
        : 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
    };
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
  ipcMain.handle('finvault:set-update-token', (_event, token) => updater?.setUpdateToken(String(token || '')) || null);
  ipcMain.handle('finvault:open-release-page', () => updater?.openReleasePage() || { opened: false });

  ipcMain.handle('finvault:get-app-state', () => stateStore?.getState() || null);
  ipcMain.handle('finvault:save-app-state', (_event, patch) => {
    if (!stateStore || !patch || typeof patch !== 'object') return null;
    return stateStore.update({
      ...(patch.lastSection !== undefined ? { lastSection: patch.lastSection } : {}),
      ...(patch.theme !== undefined ? { theme: patch.theme } : {}),
      ...(patch.palette !== undefined ? { palette: patch.palette } : {}),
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

  ipcMain.handle('finvault:check-requirements', async () => {
    const javaInfo = await resolveBestJava('');
    return detectRequirements({
      repoRoot: resolveRepoRoot(),
      javaHome: javaInfo.javaHome,
      venvBaseDir: getVenvBaseDir(),
    });
  });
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
    return runAllowlistedInstall(String(reqId), (chunk) => emitSetupLog(chunk));
  });
  ipcMain.handle('finvault:open-external-docs', (_event, rawUrl) => {
    if (!isAllowedExternalUrl(rawUrl)) return { opened: false };
    shell.openExternal(String(rawUrl));
    return { opened: true };
  });
  ipcMain.handle('finvault:retry-startup', () => bootstrapAndStartServices());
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
    createMainWindow();
    updater.startAutoChecks();

    // Start local services after window is created so live progress & recovery UI display immediately
    bootstrapAndStartServices();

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
        bootstrapAndStartServices();
      }
    });
  });

  app.on('window-all-closed', () => {
    if (process.platform !== 'darwin') {
      app.quit();
    }
  });

  app.on('before-quit', (event) => {
    if (quitCleanupDone) return;
    isQuitting = true;
    event.preventDefault();

    if (localServer) {
      try {
        localServer.close();
      } catch {
        // Ignore close error on shutdown
      }
      localServer = null;
    }

    postVaultLock(800).finally(() => {
      if (!isQuitting || quitCleanupDone) return;
      stopManagedServicesSync();
      quitCleanupDone = true;
      app.quit();
    });
  });
}

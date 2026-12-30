const crypto = require('crypto');
const fs = require('fs');
const net = require('net');
const path = require('path');
const { execFile, execFileSync } = require('child_process');

const MAX_LOG_BYTES = 2 * 1024 * 1024;
const MAX_TAIL_LINES = 200;

function sha256File(filePath) {
  if (!filePath || !fs.existsSync(filePath)) return '';
  return crypto.createHash('sha256').update(fs.readFileSync(filePath)).digest('hex');
}

function redactSecrets(text, secrets = []) {
  let out = String(text || '');
  for (const secret of secrets) {
    if (typeof secret === 'string' && secret.length >= 8) {
      out = out.split(secret).join('[REDACTED]');
    }
  }
  return out;
}

function createServiceLogger(logDir, name, secrets = []) {
  const safeName = String(name || 'service').replace(/[^a-z0-9_-]/gi, '');
  let logFile = '';
  if (logDir) {
    try {
      fs.mkdirSync(logDir, { recursive: true });
      logFile = path.join(logDir, `${safeName}.log`);
      if (fs.existsSync(logFile) && fs.statSync(logFile).size > MAX_LOG_BYTES) {
        fs.writeFileSync(logFile, '', 'utf8');
      }
      fs.appendFileSync(logFile, `\n--- [${new Date().toISOString()}] Starting ${safeName} ---\n`, 'utf8');
    } catch {
      logFile = '';
    }
  }

  const tailLines = [];
  const append = (chunk) => {
    const cleaned = redactSecrets(chunk, secrets);
    if (!cleaned) return;
    const lines = cleaned.split(/\r?\n/);
    for (const line of lines) {
      if (line.length === 0) continue;
      tailLines.push(line);
      if (tailLines.length > MAX_TAIL_LINES) tailLines.shift();
    }
    if (logFile) {
      try {
        fs.appendFileSync(logFile, cleaned, 'utf8');
      } catch {
        // Non-fatal logging error
      }
    }
  };

  return {
    logFile,
    append,
    getTail: () => tailLines.join('\n'),
  };
}

function canBindPort(port, host = '127.0.0.1') {
  return new Promise((resolve) => {
    const server = net.createServer();
    server.unref();
    server.once('error', () => resolve(false));
    server.listen({ port, host, exclusive: true }, () => {
      const addr = server.address();
      const boundPort = addr && typeof addr === 'object' ? addr.port : port;
      server.close(() => resolve(boundPort));
    });
  });
}

async function findFreeLoopbackPort(preferredPort = 0, exclude = new Set()) {
  const pref = Number(preferredPort) || 0;
  if (pref > 0 && !exclude.has(pref)) {
    const ok = await canBindPort(pref);
    if (ok === pref) return pref;
  }
  for (let attempt = 0; attempt < 10; attempt += 1) {
    const chosen = await canBindPort(0);
    if (typeof chosen === 'number' && chosen > 0 && !exclude.has(chosen)) {
      return chosen;
    }
  }
  throw new Error('Could not find an available local TCP port on 127.0.0.1.');
}

function readPidRegistry(registryPath) {
  try {
    if (!registryPath || !fs.existsSync(registryPath)) return [];
    const parsed = JSON.parse(fs.readFileSync(registryPath, 'utf8'));
    if (!Array.isArray(parsed)) return [];
    return parsed.filter(
      (item) =>
        item &&
        Number.isInteger(item.pid) &&
        item.pid > 0 &&
        typeof item.name === 'string' &&
        typeof item.match === 'string'
    );
  } catch {
    return [];
  }
}

function writePidRegistry(registryPath, entries) {
  if (!registryPath) return;
  try {
    fs.mkdirSync(path.dirname(registryPath), { recursive: true });
    const sanitized = (Array.isArray(entries) ? entries : [])
      .filter((e) => e && Number.isInteger(e.pid) && e.pid > 0 && e.name && e.match)
      .map((e) => ({ name: String(e.name), pid: e.pid, match: String(e.match), port: Number(e.port) || 0 }));
    if (sanitized.length === 0) {
      if (fs.existsSync(registryPath)) fs.rmSync(registryPath, { force: true });
      return;
    }
    fs.writeFileSync(registryPath, JSON.stringify(sanitized, null, 2), 'utf8');
  } catch {
    // Non-fatal
  }
}

function getProcessCommandLineSync(pid, platform = process.platform) {
  if (!Number.isInteger(pid) || pid <= 0) return '';
  try {
    if (platform === 'win32') {
      const out = execFileSync(
        'powershell.exe',
        [
          '-NoProfile',
          '-NonInteractive',
          '-Command',
          `(Get-CimInstance Win32_Process -Filter "ProcessId=${pid}" -ErrorAction SilentlyContinue).CommandLine`,
        ],
        { timeout: 4000, windowsHide: true, encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }
      );
      return String(out || '').trim();
    }
    const out = execFileSync('ps', ['-p', String(pid), '-o', 'command='], {
      timeout: 3000,
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'ignore'],
    });
    return String(out || '').trim();
  } catch {
    return '';
  }
}

function killPidTreeSync(pid, platform = process.platform) {
  if (!Number.isInteger(pid) || pid <= 0) return false;
  try {
    if (platform === 'win32') {
      execFileSync('taskkill', ['/pid', String(pid), '/f', '/t'], {
        timeout: 5000,
        windowsHide: true,
        stdio: 'ignore',
      });
      return true;
    }
    try {
      process.kill(-pid, 'SIGTERM');
    } catch {
      process.kill(pid, 'SIGTERM');
    }
    return true;
  } catch {
    return false;
  }
}

function killProcessTreeSync(proc, platform = process.platform) {
  if (!proc || !proc.pid) return;
  try {
    if (proc.killed) return;
  } catch {
    return;
  }
  if (!killPidTreeSync(proc.pid, platform)) {
    try {
      proc.kill('SIGKILL');
    } catch {
      // Already exited
    }
  }
}

function reapStaleProcesses(registryPath, platform = process.platform) {
  const entries = readPidRegistry(registryPath);
  const reaped = [];
  for (const entry of entries) {
    const cmdline = getProcessCommandLineSync(entry.pid, platform).toLowerCase();
    const expected = entry.match.toLowerCase();
    if (!cmdline || !expected) continue;
    // Never kill an unrelated process whose PID was recycled by the OS
    if (cmdline.includes(expected)) {
      if (killPidTreeSync(entry.pid, platform)) {
        reaped.push(entry.pid);
      }
    }
  }
  writePidRegistry(registryPath, []);
  return reaped;
}

function getVenvPythonPath(venvDir, platform = process.platform) {
  return platform === 'win32'
    ? path.join(venvDir, 'Scripts', 'python.exe')
    : path.join(venvDir, 'bin', 'python');
}

function getRequirementsMarkerPath(venvDir) {
  return path.join(venvDir, '.requirements.sha256');
}

function isRequirementsHashCurrent(venvDir, requirementsPath) {
  const expected = sha256File(requirementsPath);
  if (!expected) return true;
  const marker = getRequirementsMarkerPath(venvDir);
  if (!fs.existsSync(marker)) return false;
  const stored = fs.readFileSync(marker, 'utf8').trim();
  return stored === expected;
}

function runExecFile(cmd, args, options = {}) {
  return new Promise((resolve) => {
    const child = execFile(
      cmd,
      args,
      {
        timeout: options.timeout || 180000,
        maxBuffer: 4 * 1024 * 1024,
        windowsHide: true,
        env: options.env || process.env,
        cwd: options.cwd,
      },
      (err, stdout, stderr) => {
        const out = `${stdout || ''}${stderr ? `\n${stderr}` : ''}`.trim();
        resolve({
          ok: !err,
          code: err && typeof err.code === 'number' ? err.code : err ? 1 : 0,
          output: out,
          error: err ? err.message : '',
        });
      }
    );
    if (options.onLog) {
      child.stdout?.on('data', (buf) => options.onLog(buf.toString('utf8')));
      child.stderr?.on('data', (buf) => options.onLog(buf.toString('utf8')));
    }
  });
}

async function verifyPythonImports(pythonSpec, modules = []) {
  if (!pythonSpec || !pythonSpec.cmd) return false;
  if (!Array.isArray(modules) || modules.length === 0) return true;
  const safeModules = modules.map((m) => String(m).replace(/[^a-zA-Z0-9_.]/g, '')).filter(Boolean);
  const code = safeModules.map((m) => `import ${m}`).join('; ');
  const res = await runExecFile(pythonSpec.cmd, [...(pythonSpec.prefixArgs || []), '-c', code], {
    timeout: 12000,
  });
  return res.ok;
}

function buildPythonSpec(raw) {
  if (!raw) return null;
  if (typeof raw === 'string') return { cmd: raw, prefixArgs: [] };
  if (raw && typeof raw.cmd === 'string') {
    return { cmd: raw.cmd, prefixArgs: Array.isArray(raw.prefixArgs) ? raw.prefixArgs : [] };
  }
  return null;
}

async function ensurePythonServiceEnv({
  serviceName,
  serviceDir,
  venvBaseDir,
  systemPythonCandidates = [],
  requiredModules = [],
  onProgress,
  onLog,
  platform = process.platform,
}) {
  const reqFile = path.join(serviceDir, 'requirements.txt');
  const bundledVenvPy = getVenvPythonPath(path.join(serviceDir, '.venv'), platform);

  // 1. Prefer a pre-bundled .venv if present and passing import checks
  if (fs.existsSync(bundledVenvPy)) {
    const spec = { cmd: bundledVenvPy, prefixArgs: [] };
    if (await verifyPythonImports(spec, requiredModules)) {
      return { ok: true, python: bundledVenvPy, source: 'bundled-venv' };
    }
  }

  // 2. Check FinVault's writable per-user venv (safe for Program Files & signed macOS .app)
  const managedVenvDir = path.join(venvBaseDir, serviceName);
  const managedVenvPy = getVenvPythonPath(managedVenvDir, platform);
  if (
    fs.existsSync(managedVenvPy) &&
    isRequirementsHashCurrent(managedVenvDir, reqFile) &&
    (await verifyPythonImports({ cmd: managedVenvPy, prefixArgs: [] }, requiredModules))
  ) {
    return { ok: true, python: managedVenvPy, source: 'managed-venv' };
  }

  // 3. Pick best usable Python 3.9+ interpreter
  const candidates = systemPythonCandidates.map(buildPythonSpec).filter(Boolean);
  let basePython = null;
  for (const spec of candidates) {
    const probe = await runExecFile(spec.cmd, [...spec.prefixArgs, '-c', 'import sys; print(f"{sys.version_info[0]}.{sys.version_info[1]}")'], {
      timeout: 5000,
    });
    if (!probe.ok) continue;
    const match = probe.output.match(/(\d+)\.(\d+)/);
    if (!match) continue;
    const major = Number(match[1]);
    const minor = Number(match[2]);
    if (major > 3 || (major === 3 && minor >= 9)) {
      // If system Python already has every required package, use it immediately without waiting for pip
      if (await verifyPythonImports(spec, requiredModules)) {
        const exeRes = await runExecFile(spec.cmd, [...spec.prefixArgs, '-c', 'import sys; print(sys.executable)'], {
          timeout: 5000,
        });
        const resolved = exeRes.ok && exeRes.output ? exeRes.output.split(/\r?\n/)[0].trim() : spec.cmd;
        return { ok: true, python: resolved, source: 'system-python' };
      }
      if (!basePython) basePython = spec;
    }
  }

  if (!basePython) {
    return {
      ok: false,
      code: 'PYTHON_MISSING',
      error: `Python 3.9 or newer is required to run ${serviceName}.`,
    };
  }

  // 4. Create (or repair) the isolated per-user virtual environment and install dependencies
  onProgress?.(`Preparing ${serviceName} helper runtime (first-time setup)…`);
  fs.mkdirSync(venvBaseDir, { recursive: true });

  if (!fs.existsSync(managedVenvPy)) {
    onLog?.(`[setup] Creating Python venv at ${managedVenvDir}\n`);
    const venvRes = await runExecFile(basePython.cmd, [...basePython.prefixArgs, '-m', 'venv', managedVenvDir], {
      timeout: 60000,
      onLog,
    });
    if (!venvRes.ok || !fs.existsSync(managedVenvPy)) {
      return {
        ok: false,
        code: 'VENV_CREATE_FAILED',
        error: `Could not create Python environment for ${serviceName}: ${venvRes.output || venvRes.error}`,
      };
    }
  }

  if (fs.existsSync(reqFile)) {
    onProgress?.(`Installing ${serviceName} dependencies…`);
    const wheelsDir = path.join(serviceDir, 'wheels');
    const pipArgs = ['-m', 'pip', 'install', '--disable-pip-version-check', '--no-input'];
    if (fs.existsSync(wheelsDir)) {
      pipArgs.push('--find-links', wheelsDir);
    }
    pipArgs.push('-r', reqFile);

    onLog?.(`[setup] ${managedVenvPy} ${pipArgs.join(' ')}\n`);
    const pipRes = await runExecFile(managedVenvPy, pipArgs, {
      timeout: 300000,
      onLog,
    });
    if (!pipRes.ok) {
      return {
        ok: false,
        code: 'PIP_INSTALL_FAILED',
        error: `Failed to install Python dependencies for ${serviceName}. Check your internet connection and retry.`,
        detail: pipRes.output || pipRes.error,
      };
    }
    const reqHash = sha256File(reqFile);
    if (reqHash) {
      fs.writeFileSync(getRequirementsMarkerPath(managedVenvDir), reqHash, 'utf8');
    }
  }

  const verified = await verifyPythonImports({ cmd: managedVenvPy, prefixArgs: [] }, requiredModules);
  if (!verified) {
    return {
      ok: false,
      code: 'PYTHON_IMPORT_FAILED',
      error: `Dependencies installed for ${serviceName}, but verification failed. Check logs and retry.`,
    };
  }

  return { ok: true, python: managedVenvPy, source: 'managed-venv-installed' };
}

function diagnoseStartupError({ serviceName = 'backend', logText = '', exitCode = null } = {}) {
  const text = String(logText || '');

  if (/Found more than one migration with version/i.test(text)) {
    return {
      code: 'FLYWAY_DUPLICATE_MIGRATION',
      title: 'Conflicting App Build Files Detected',
      detail:
        'Two database migration files share the same version number. Reinstall FinVault from a clean build or download the latest release.',
      actions: ['open_logs', 'retry'],
    };
  }

  if (/Migration checksum mismatch|Validate failed: Migrations have failed validation/i.test(text)) {
    return {
      code: 'FLYWAY_CHECKSUM_MISMATCH',
      title: 'Local Database Doesn\'t Match This Version',
      detail:
        'Your local PostgreSQL database was previously created by a different version or branch of FinVault. You can safely back up & reset the local database to start cleanly on this version.',
      actions: ['backup_reset_db', 'open_logs', 'retry'],
    };
  }

  if (/FlywaySqlScriptException|FlywayException/i.test(text) && /does not exist|already exists|syntax error/i.test(text)) {
    return {
      code: 'FLYWAY_MIGRATION_FAILED',
      title: 'Local Database Upgrade Failed',
      detail:
        'FinVault could not upgrade your existing local PostgreSQL database schema (often caused by older development data). You can back up & reset the local database to continue cleanly.',
      actions: ['backup_reset_db', 'open_logs', 'retry'],
    };
  }

  if (/database "[^"]+" does not exist/i.test(text)) {
    return {
      code: 'DB_MISSING',
      title: 'Local Database Not Created Yet',
      detail:
        'PostgreSQL is running, but the "finvault" database does not exist yet. Click Retry after creating it or let FinVault create it automatically.',
      actions: ['retry', 'open_logs'],
    };
  }

  if (/password authentication failed/i.test(text)) {
    return {
      code: 'DB_AUTH_FAILED',
      title: 'Database Sign-In Failed',
      detail:
        'PostgreSQL rejected the default credentials (user "postgres", password "postgres"). Update your PostgreSQL password or set FINVAULT_DB_USER / FINVAULT_DB_PASSWORD and retry.',
      actions: ['retry', 'open_logs', 'open_guide'],
    };
  }

  if (/Connection to .+5432 refused|Connection refused/i.test(text)) {
    return {
      code: 'DB_CONNECTION_REFUSED',
      title: 'PostgreSQL Is Not Running',
      detail:
        'FinVault could not connect to PostgreSQL on 127.0.0.1:5432. Start PostgreSQL and click Retry.',
      actions: ['start_postgres', 'retry', 'open_logs'],
    };
  }

  if (/UnsupportedClassVersionError|has been compiled by a more recent version of the Java Runtime/i.test(text)) {
    return {
      code: 'JAVA_VERSION',
      title: 'Java 21 or Newer Required',
      detail:
        'Your installed Java runtime is too old to launch FinVault. Install Eclipse Temurin JDK 21+ and retry.',
      actions: ['install_java', 'retry', 'open_guide'],
    };
  }

  if (/ModuleNotFoundError|No module named/i.test(text)) {
    return {
      code: 'PYTHON_DEPS_MISSING',
      title: `${serviceName === 'vaultService' ? 'Vault' : 'PDF Worker'} Dependencies Missing`,
      detail:
        'A required Python library is missing. Click Retry to let FinVault automatically install it into its isolated environment.',
      actions: ['retry', 'open_logs'],
    };
  }

  if (/Port \d+ was already in use|Address already in use|EADDRINUSE/i.test(text)) {
    return {
      code: 'PORT_IN_USE',
      title: 'Local Port Is Busy',
      detail:
        'Another process is using a port FinVault tried to bind. Click Retry and FinVault will pick an available port automatically.',
      actions: ['retry', 'open_logs'],
    };
  }

  return {
    code: 'STARTUP_FAILED',
    title: `${serviceName === 'backend' ? 'FinVault Engine' : serviceName} Failed to Start`,
    detail:
      exitCode !== null
        ? `The local service exited unexpectedly (code ${exitCode}). Open the logs for details or click Retry.`
        : 'The local service did not respond in time. Open the logs for details or click Retry.',
    actions: ['retry', 'open_logs', 'open_guide'],
  };
}

function getDbConnectionSettings(env = process.env) {
  const url = String(env.FINVAULT_DB_URL || 'jdbc:postgresql://127.0.0.1:5432/finvault');
  const match = url.match(/^jdbc:postgresql:\/\/([^/:?#]+)(?::(\d+))?\/([^?#]+)/i);
  return {
    host: match ? match[1] : '127.0.0.1',
    port: match && match[2] ? Number(match[2]) : 5432,
    dbName: match ? match[3] : 'finvault',
    user: String(env.FINVAULT_DB_USER || 'postgres'),
    password: String(env.FINVAULT_DB_PASSWORD || 'postgres'),
  };
}

function isSafeSqlIdentifier(name) {
  return /^[a-zA-Z_][a-zA-Z0-9_]*$/.test(String(name || ''));
}

async function ensureLocalDatabaseExists({ psqlBin, db, onLog }) {
  if (!psqlBin || !db || !isSafeSqlIdentifier(db.dbName)) {
    return { ok: false, skipped: true };
  }
  const pgEnv = { ...process.env, PGPASSWORD: db.password };
  const check = await runExecFile(
    psqlBin,
    ['-h', db.host, '-p', String(db.port), '-U', db.user, '-d', 'postgres', '-tAc', `SELECT 1 FROM pg_database WHERE datname='${db.dbName}'`],
    { timeout: 6000, env: pgEnv }
  );
  if (!check.ok) {
    return { ok: false, skipped: false, authFailed: /password authentication failed/i.test(check.output), error: check.output };
  }
  if (check.output.trim() === '1') {
    return { ok: true, created: false };
  }
  onLog?.(`[setup] Creating PostgreSQL database "${db.dbName}"...\n`);
  const create = await runExecFile(
    psqlBin,
    ['-h', db.host, '-p', String(db.port), '-U', db.user, '-d', 'postgres', '-c', `CREATE DATABASE "${db.dbName}"`],
    { timeout: 10000, env: pgEnv }
  );
  return { ok: create.ok, created: create.ok, error: create.output };
}

async function backupAndResetLocalDatabase({ psqlBin, pgDumpBin, db, backupDir, onLog }) {
  if (!psqlBin || !db || !isSafeSqlIdentifier(db.dbName)) {
    return { ok: false, error: 'PostgreSQL CLI tools (psql) were not found on this machine.' };
  }
  const pgEnv = { ...process.env, PGPASSWORD: db.password };
  let backupPath = '';

  if (pgDumpBin && backupDir) {
    try {
      fs.mkdirSync(backupDir, { recursive: true });
      const stamp = new Date().toISOString().replace(/[:.]/g, '-');
      backupPath = path.join(backupDir, `${db.dbName}-backup-${stamp}.sql`);
      onLog?.(`[recovery] Backing up "${db.dbName}" to ${backupPath}...\n`);
      const dump = await runExecFile(
        pgDumpBin,
        ['-h', db.host, '-p', String(db.port), '-U', db.user, '-d', db.dbName, '-f', backupPath],
        { timeout: 60000, env: pgEnv }
      );
      if (!dump.ok) {
        onLog?.(`[recovery] Backup warning: ${dump.output}\n`);
        backupPath = '';
      }
    } catch {
      backupPath = '';
    }
  }

  onLog?.(`[recovery] Resetting schema "public" in "${db.dbName}"...\n`);
  const reset = await runExecFile(
    psqlBin,
    [
      '-h',
      db.host,
      '-p',
      String(db.port),
      '-U',
      db.user,
      '-d',
      db.dbName,
      '-v',
      'ON_ERROR_STOP=1',
      '-c',
      'DROP SCHEMA IF EXISTS public CASCADE; CREATE SCHEMA public;',
    ],
    { timeout: 20000, env: pgEnv }
  );

  if (!reset.ok) {
    return { ok: false, backupPath, error: reset.output || 'Failed to reset local database schema.' };
  }
  return { ok: true, backupPath };
}

module.exports = {
  sha256File,
  redactSecrets,
  createServiceLogger,
  findFreeLoopbackPort,
  readPidRegistry,
  writePidRegistry,
  killProcessTreeSync,
  killPidTreeSync,
  reapStaleProcesses,
  getVenvPythonPath,
  isRequirementsHashCurrent,
  verifyPythonImports,
  ensurePythonServiceEnv,
  diagnoseStartupError,
  getDbConnectionSettings,
  isSafeSqlIdentifier,
  ensureLocalDatabaseExists,
  backupAndResetLocalDatabase,
};

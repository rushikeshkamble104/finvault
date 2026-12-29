const fs = require('fs');
const http = require('http');
const net = require('net');
const os = require('os');
const path = require('path');
const { execFile, spawn } = require('child_process');

const GITHUB_SETUP_URL =
  'https://github.com/rushikeshkamble104/finvault/blob/feature/mailcraft-integration/docs/SETUP.md';
const RECOMMENDED_AI_MODEL = 'qwen2.5:1.5b';

const ALLOWED_EXTERNAL_URLS = [
  'https://github.com/rushikeshkamble104/finvault',
  'https://ollama.com',
  'https://www.postgresql.org',
  'https://adoptium.net',
  'https://www.python.org',
  'https://brew.sh',
];

function isAllowedExternalUrl(raw) {
  try {
    const parsed = new URL(String(raw || '').trim());
    if (parsed.protocol !== 'https:') return false;
    return ALLOWED_EXTERNAL_URLS.some((prefix) => parsed.href.startsWith(prefix));
  } catch {
    return false;
  }
}

function runCommandQuick(cmd, args, timeoutMs = 4000) {
  return new Promise((resolve) => {
    execFile(cmd, args, { timeout: timeoutMs, windowsHide: true }, (err, stdout, stderr) => {
      resolve({
        ok: !err,
        output: `${stdout || ''}\n${stderr || ''}`.trim(),
        code: err && typeof err.code === 'number' ? err.code : (err ? 1 : 0),
      });
    });
  });
}

function checkTcpPort(host, port, timeoutMs = 1000) {
  return new Promise((resolve) => {
    const socket = new net.Socket();
    let settled = false;
    const finish = (ok) => {
      if (settled) return;
      settled = true;
      socket.destroy();
      resolve(ok);
    };
    socket.setTimeout(timeoutMs);
    socket.once('connect', () => finish(true));
    socket.once('timeout', () => finish(false));
    socket.once('error', () => finish(false));
    socket.connect(port, host);
  });
}

function httpGetJson(urlString, timeoutMs = 1500) {
  return new Promise((resolve) => {
    const req = http.get(urlString, { timeout: timeoutMs }, (res) => {
      let body = '';
      res.setEncoding('utf8');
      res.on('data', (chunk) => {
        if (body.length < 262144) body += chunk;
      });
      res.on('end', () => {
        try {
          resolve({ ok: res.statusCode >= 200 && res.statusCode < 300, data: JSON.parse(body) });
        } catch {
          resolve({ ok: false, data: null });
        }
      });
    });
    req.on('error', () => resolve({ ok: false, data: null }));
    req.on('timeout', () => {
      req.destroy();
      resolve({ ok: false, data: null });
    });
  });
}

function parseJavaMajor(output) {
  const m = String(output || '').match(/version "(\d+)(?:\.(\d+))?/i) ||
    String(output || '').match(/\bopenjdk\s+(\d+)/i);
  if (!m) return 0;
  const first = Number.parseInt(m[1], 10);
  if (first === 1 && m[2]) return Number.parseInt(m[2], 10);
  return Number.isFinite(first) ? first : 0;
}

function findJavaCandidate(javaHomeHint = '') {
  const isWin = process.platform === 'win32';
  const exe = isWin ? 'java.exe' : 'java';
  const candidates = [];
  if (javaHomeHint) candidates.push(path.join(javaHomeHint, 'bin', exe));
  if (process.env.JAVA_HOME) candidates.push(path.join(process.env.JAVA_HOME, 'bin', exe));
  if (process.platform === 'darwin') {
    const home = os.homedir();
    candidates.push(
      path.join(home, 'Applications', 'Android Studio.app', 'Contents', 'jbr', 'Contents', 'Home', 'bin', exe),
      '/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin/java',
      '/opt/homebrew/opt/openjdk@21/bin/java',
      '/opt/homebrew/opt/openjdk/bin/java',
      '/usr/local/opt/openjdk@21/bin/java'
    );
  }
  candidates.push(exe);
  for (const c of candidates) {
    if (c === exe || fs.existsSync(c)) return c;
  }
  return exe;
}

function findBackendJar(repoRoot) {
  if (!repoRoot) return '';
  const candidates = [
    path.join(repoRoot, 'backend', 'finvault-backend.jar'),
    path.join(repoRoot, 'backend', 'target'),
  ];
  for (const p of candidates) {
    if (!fs.existsSync(p)) continue;
    const stat = fs.statSync(p);
    if (stat.isFile() && p.endsWith('.jar')) return p;
    if (stat.isDirectory()) {
      const jars = fs
        .readdirSync(p)
        .filter((f) => f.endsWith('.jar') && !f.endsWith('-plain.jar') && !f.includes('sources'));
      if (jars.length > 0) return path.join(p, jars[0]);
    }
  }
  return '';
}

function detectPackageManager() {
  if (process.platform === 'darwin') {
    if (fs.existsSync('/opt/homebrew/bin/brew')) return { id: 'brew', bin: '/opt/homebrew/bin/brew' };
    if (fs.existsSync('/usr/local/bin/brew')) return { id: 'brew', bin: '/usr/local/bin/brew' };
    return { id: 'none', bin: '' };
  }
  if (process.platform === 'win32') return { id: 'winget', bin: 'winget' };
  if (fs.existsSync('/usr/bin/apt-get')) return { id: 'apt', bin: 'apt-get' };
  return { id: 'none', bin: '' };
}

function buildInstallPlan(reqId, platform = process.platform, pkgMgr = detectPackageManager()) {
  if (reqId === 'java') {
    if (platform === 'darwin' && pkgMgr.id === 'brew') {
      return { cmd: pkgMgr.bin, args: ['install', 'openjdk@21'], display: 'brew install openjdk@21', docUrl: 'https://adoptium.net/' };
    }
    if (platform === 'win32') {
      return { cmd: 'winget', args: ['install', '--id', 'EclipseAdoptium.Temurin.21.JDK', '-e', '--accept-package-agreements', '--accept-source-agreements'], display: 'winget install EclipseAdoptium.Temurin.21.JDK', docUrl: 'https://adoptium.net/' };
    }
    return { cmd: null, args: [], display: 'Install JDK 21+ from adoptium.net', docUrl: 'https://adoptium.net/' };
  }
  if (reqId === 'postgres') {
    if (platform === 'darwin' && pkgMgr.id === 'brew') {
      return { cmd: pkgMgr.bin, args: ['install', 'postgresql@16'], display: 'brew install postgresql@16', docUrl: 'https://www.postgresql.org/download/macosx/' };
    }
    if (platform === 'win32') {
      return { cmd: 'winget', args: ['install', '--id', 'PostgreSQL.PostgreSQL.16', '-e', '--accept-package-agreements', '--accept-source-agreements'], display: 'winget install PostgreSQL.PostgreSQL.16', docUrl: 'https://www.postgresql.org/download/windows/' };
    }
    return { cmd: null, args: [], display: 'Install PostgreSQL 16+ from postgresql.org', docUrl: 'https://www.postgresql.org/download/' };
  }
  if (reqId === 'python') {
    if (platform === 'darwin' && pkgMgr.id === 'brew') {
      return { cmd: pkgMgr.bin, args: ['install', 'python@3.11'], display: 'brew install python@3.11', docUrl: 'https://www.python.org/downloads/' };
    }
    if (platform === 'win32') {
      return { cmd: 'winget', args: ['install', '--id', 'Python.Python.3.11', '-e', '--accept-package-agreements', '--accept-source-agreements'], display: 'winget install Python.Python.3.11', docUrl: 'https://www.python.org/downloads/' };
    }
    return { cmd: null, args: [], display: 'Install Python 3.11+ from python.org', docUrl: 'https://www.python.org/downloads/' };
  }
  if (reqId === 'ollama') {
    if (platform === 'darwin' && pkgMgr.id === 'brew') {
      return { cmd: pkgMgr.bin, args: ['install', '--cask', 'ollama'], display: 'brew install --cask ollama', docUrl: 'https://ollama.com/download' };
    }
    if (platform === 'win32') {
      return { cmd: 'winget', args: ['install', '--id', 'Ollama.Ollama', '-e', '--accept-package-agreements', '--accept-source-agreements'], display: 'winget install Ollama.Ollama', docUrl: 'https://ollama.com/download' };
    }
    return { cmd: null, args: [], display: 'Install Ollama from ollama.com/download', docUrl: 'https://ollama.com/download' };
  }
  if (reqId === 'ollama_model') {
    const bin = platform === 'darwin' && fs.existsSync('/usr/local/bin/ollama') ? '/usr/local/bin/ollama' : 'ollama';
    return {
      cmd: bin,
      args: ['pull', RECOMMENDED_AI_MODEL],
      display: `ollama pull ${RECOMMENDED_AI_MODEL}`,
      docUrl: 'https://ollama.com/library/qwen2.5',
    };
  }
  return null;
}

async function detectRequirements({ repoRoot = null, javaHome = '' } = {}) {
  const pkgMgr = detectPackageManager();
  const isMac = process.platform === 'darwin';
  const isWin = process.platform === 'win32';

  const javaBin = findJavaCandidate(javaHome);
  const javaRes = await runCommandQuick(javaBin, ['-version']);
  const javaMajor = parseJavaMajor(javaRes.output);
  const javaOk = javaRes.ok && javaMajor >= 21;

  const jarPath = findBackendJar(repoRoot);

  const pgRunning = await checkTcpPort('127.0.0.1', 5432);
  const psqlBin = fs.existsSync('/opt/homebrew/bin/psql') ? '/opt/homebrew/bin/psql' : 'psql';
  const psqlRes = await runCommandQuick(psqlBin, ['--version']);
  const pgOk = pgRunning;

  const pyBin = isWin ? 'python' : 'python3';
  const pyRes = await runCommandQuick(pyBin, ['--version']);
  const pyOk = pyRes.ok && /Python\s+3\./i.test(pyRes.output);

  const ollamaBin = isMac && fs.existsSync('/usr/local/bin/ollama') ? '/usr/local/bin/ollama' : 'ollama';
  const ollamaCli = await runCommandQuick(ollamaBin, ['--version']);
  const ollamaApi = await httpGetJson('http://127.0.0.1:11434/api/tags');
  const ollamaModels = Array.isArray(ollamaApi.data?.models)
    ? ollamaApi.data.models.map((m) => String(m.name || '')).filter(Boolean)
    : [];
  const ollamaRunning = ollamaApi.ok;
  const hasModel = ollamaModels.length > 0;

  const mailCraftPaths = isMac
    ? ['/Applications/MailCraft.app', path.join(os.homedir(), 'Applications', 'MailCraft.app')]
    : isWin
      ? [
          path.join(process.env.LOCALAPPDATA || '', 'Programs', 'MailCraft', 'MailCraft.exe'),
          path.join(process.env.PROGRAMFILES || '', 'MailCraft', 'MailCraft.exe'),
        ]
      : ['/usr/bin/mailcraft', '/usr/local/bin/mailcraft'];
  const mailCraftFound = mailCraftPaths.find((p) => p && fs.existsSync(p)) || '';

  const javaPlan = buildInstallPlan('java', process.platform, pkgMgr);
  const pgPlan = buildInstallPlan('postgres', process.platform, pkgMgr);
  const pyPlan = buildInstallPlan('python', process.platform, pkgMgr);
  const ollamaPlan = buildInstallPlan('ollama', process.platform, pkgMgr);
  const modelPlan = buildInstallPlan('ollama_model', process.platform, pkgMgr);

  const items = [
    {
      id: 'core',
      name: 'FinVault Core Bundle',
      required: true,
      installed: Boolean(jarPath),
      status: jarPath ? 'ready' : 'missing',
      detail: jarPath ? `Bundled (${path.basename(jarPath)})` : 'Core backend JAR not found in app bundle.',
      installable: false,
      command: '',
      docUrl: GITHUB_SETUP_URL,
      manualSteps: jarPath ? '' : 'Download the full FinVault release or build backend/ with ./mvnw package.',
    },
    {
      id: 'java',
      name: 'Java Runtime (JDK 21+)',
      required: true,
      installed: javaOk,
      status: javaOk ? 'ready' : 'missing',
      detail: javaOk
        ? `Java ${javaMajor} detected`
        : javaMajor > 0
          ? `Found Java ${javaMajor}; Java 21+ is required.`
          : 'Java 21+ is not installed.',
      installable: Boolean(javaPlan && javaPlan.cmd),
      command: javaPlan?.display || '',
      docUrl: javaPlan?.docUrl || 'https://adoptium.net/',
      manualSteps: isMac
        ? 'Run `brew install openjdk@21` or download Temurin JDK 21 from adoptium.net.'
        : isWin
          ? 'Run `winget install EclipseAdoptium.Temurin.21.JDK` or download from adoptium.net.'
          : 'Install OpenJDK 21 using your OS package manager.',
    },
    {
      id: 'postgres',
      name: 'PostgreSQL 16+ Database',
      required: true,
      installed: pgOk,
      status: pgOk ? 'ready' : (psqlRes.ok ? 'stopped' : 'missing'),
      detail: pgOk
        ? 'Listening on 127.0.0.1:5432'
        : psqlRes.ok
          ? `Installed (${psqlRes.output.split('\n')[0]}), but not running on port 5432.`
          : 'PostgreSQL 16+ is required for local desktop storage.',
      installable: !psqlRes.ok && Boolean(pgPlan && pgPlan.cmd),
      command: pgPlan?.display || '',
      docUrl: pgPlan?.docUrl || 'https://www.postgresql.org/download/',
      manualSteps: isMac
        ? 'Install via `brew install postgresql@16 && brew services start postgresql@16` (or Postgres.app), then create database `finvault`.'
        : isWin
          ? 'Install PostgreSQL 16 via winget or postgresql.org and ensure the PostgreSQL service is running on port 5432.'
          : 'Install postgresql 16+ and start the service on 127.0.0.1:5432.',
    },
    {
      id: 'python',
      name: 'Python 3.9+ (PDF & Vault Worker)',
      required: true,
      installed: pyOk,
      status: pyOk ? 'ready' : 'missing',
      detail: pyOk ? pyRes.output.split('\n')[0] : 'Python 3.9+ is needed for PDF unlocking & encrypted vault microservice.',
      installable: Boolean(pyPlan && pyPlan.cmd),
      command: pyPlan?.display || '',
      docUrl: pyPlan?.docUrl || 'https://www.python.org/downloads/',
      manualSteps: 'Install Python 3.11+ and restart FinVault.',
    },
    {
      id: 'ollama',
      name: 'Local AI (Ollama)',
      required: false,
      installed: ollamaCli.ok || ollamaRunning,
      status: ollamaRunning ? 'ready' : (ollamaCli.ok ? 'stopped' : 'missing'),
      detail: ollamaRunning
        ? `Running on 127.0.0.1:11434 (${ollamaModels.length} model${ollamaModels.length === 1 ? '' : 's'})`
        : ollamaCli.ok
          ? 'Ollama is installed — open Ollama to start local AI insights.'
          : 'Optional. Enables 100% private local AI categorization & portfolio insights.',
      installable: !ollamaCli.ok && Boolean(ollamaPlan && ollamaPlan.cmd),
      command: ollamaPlan?.display || '',
      docUrl: 'https://ollama.com/download',
      manualSteps: 'Install Ollama from ollama.com/download and keep OLLAMA_HOST=127.0.0.1:11434.',
    },
    {
      id: 'ollama_model',
      name: `AI Model (${RECOMMENDED_AI_MODEL})`,
      required: false,
      installed: hasModel,
      status: hasModel ? 'ready' : (ollamaRunning ? 'missing' : 'waiting'),
      detail: hasModel
        ? `Available: ${ollamaModels.slice(0, 3).join(', ')}${ollamaModels.length > 3 ? '…' : ''}`
        : `Pull lightweight ${RECOMMENDED_AI_MODEL} (~1.1 GB) once Ollama is running.`,
      installable: ollamaRunning && !hasModel,
      command: modelPlan?.display || '',
      docUrl: 'https://ollama.com/library/qwen2.5',
      manualSteps: `Run \`ollama pull ${RECOMMENDED_AI_MODEL}\` in a terminal.`,
    },
    {
      id: 'mailcraft',
      name: 'MailCraft (Email Sync Bridge)',
      required: false,
      installed: Boolean(mailCraftFound),
      status: mailCraftFound ? 'ready' : 'missing',
      detail: mailCraftFound
        ? `Detected at ${mailCraftFound}`
        : 'Optional. Install MailCraft or connect Gmail OAuth2 / IMAP inside Settings → Mail Sync.',
      installable: false,
      command: '',
      docUrl: GITHUB_SETUP_URL,
      manualSteps: 'Open FinVault Settings → Mail Sync to install MailCraft or configure IMAP / Gmail OAuth2.',
    },
  ];

  const missingRequired = items.filter((i) => i.required && !i.installed);
  return {
    platform: process.platform,
    arch: os.arch(),
    packageManager: pkgMgr.id,
    allRequiredReady: missingRequired.length === 0,
    missingRequiredCount: missingRequired.length,
    setupDocUrl: GITHUB_SETUP_URL,
    items,
  };
}

function runAllowlistedInstall(reqId, onLog) {
  const plan = buildInstallPlan(reqId);
  if (!plan || !plan.cmd) {
    return Promise.resolve({
      ok: false,
      code: 1,
      error: `Automatic install is unavailable for "${reqId}" on ${process.platform}. Use the manual setup guide link.`,
    });
  }
  return new Promise((resolve) => {
    onLog?.(`$ ${plan.display}\n`);
    const child = spawn(plan.cmd, plan.args, {
      stdio: ['ignore', 'pipe', 'pipe'],
      windowsHide: true,
      env: { ...process.env, HOMEBREW_NO_AUTO_UPDATE: '1' },
    });
    const forward = (buf) => onLog?.(buf.toString('utf8'));
    child.stdout?.on('data', forward);
    child.stderr?.on('data', forward);
    child.on('error', (err) => {
      resolve({ ok: false, code: 1, error: err.message });
    });
    child.on('close', (code) => {
      resolve({
        ok: code === 0,
        code: code ?? 1,
        error: code === 0 ? null : `Command exited with status ${code}. See output above or open the setup guide.`,
      });
    });
  });
}

module.exports = {
  GITHUB_SETUP_URL,
  RECOMMENDED_AI_MODEL,
  isAllowedExternalUrl,
  parseJavaMajor,
  buildInstallPlan,
  findBackendJar,
  detectRequirements,
  runAllowlistedInstall,
};

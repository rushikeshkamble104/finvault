const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const net = require('node:net');
const os = require('node:os');
const path = require('node:path');

const {
  sanitizeSection,
  sanitizePalette,
  sanitizeBounds,
  isBoundsVisibleOnDisplays,
  createStateStore,
} = require('../state');
const {
  GITHUB_SETUP_URL,
  isAllowedExternalUrl,
  parseJavaMajor,
  buildInstallPlan,
  isWindowsStorePythonAlias,
} = require('../setup');
const {
  redactSecrets,
  findFreeLoopbackPort,
  readPidRegistry,
  writePidRegistry,
  getVenvPythonPath,
  isRequirementsHashCurrent,
  sha256File,
  isSafeSqlIdentifier,
  diagnoseStartupError,
  getDbConnectionSettings,
} = require('../runtime');

test('state sanitizes sections and window bounds', () => {
  assert.equal(sanitizeSection('budget'), 'budget');
  assert.equal(sanitizeSection('SETTINGS'), 'settings');
  assert.equal(sanitizeSection('hacked-route'), 'portfolio');

  const b = sanitizeBounds({ width: 50, height: 99999, x: 100.6, y: 200.2, maximized: 1 });
  assert.equal(b.width, 380);
  assert.equal(b.height, 2400);
  assert.equal(b.x, 101);
  assert.equal(b.y, 200);
  assert.equal(b.maximized, true);
});

test('bounds visibility rejects off-screen coordinates', () => {
  const displays = [{ workArea: { x: 0, y: 0, width: 1440, height: 900 } }];
  assert.equal(isBoundsVisibleOnDisplays({ x: 100, y: 100, width: 800, height: 600 }, displays), true);
  assert.equal(isBoundsVisibleOnDisplays({ x: 4000, y: 4000, width: 800, height: 600 }, displays), false);
});

test('state store persists across restarts', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'fv-state-test-'));
  const file = path.join(dir, 'app-state.json');
  const s1 = createStateStore(file);
  s1.load();
  s1.update({ lastSection: 'gold', theme: 'light', palette: 'sapphire', launchAtLogin: true });

  const s2 = createStateStore(file);
  const loaded = s2.load();
  assert.equal(loaded.lastSection, 'gold');
  assert.equal(loaded.theme, 'light');
  assert.equal(loaded.palette, 'sapphire');
  assert.equal(loaded.launchAtLogin, true);
  assert.equal(sanitizePalette('emerald'), 'emerald');
  assert.equal(sanitizePalette('not-a-color'), 'maroon');
  fs.rmSync(dir, { recursive: true, force: true });
});

test('setup allowlist permits only official HTTPS documentation origins and uses main branch', () => {
  assert.equal(isAllowedExternalUrl(GITHUB_SETUP_URL), true);
  assert.equal(GITHUB_SETUP_URL.includes('/blob/main/'), true);
  assert.equal(isAllowedExternalUrl('https://ollama.com/download'), true);
  assert.equal(isAllowedExternalUrl('http://ollama.com/download'), false);
  assert.equal(isAllowedExternalUrl('https://evil.example/install.sh'), false);
});

test('parseJavaMajor handles modern and legacy version strings', () => {
  assert.equal(parseJavaMajor('openjdk version "21.0.5" 2024-10-15'), 21);
  assert.equal(parseJavaMajor('java version "1.8.0_421"'), 8);
  assert.equal(parseJavaMajor('openjdk 25.0.1'), 25);
  assert.equal(parseJavaMajor('not java'), 0);
});

test('buildInstallPlan returns safe allowlisted commands per OS', () => {
  const mac = buildInstallPlan('ollama', 'darwin', { id: 'brew', bin: '/opt/homebrew/bin/brew' });
  assert.equal(mac.cmd, '/opt/homebrew/bin/brew');
  assert.deepEqual(mac.args, ['install', '--cask', 'ollama']);

  const win = buildInstallPlan('postgres', 'win32', { id: 'winget', bin: 'winget' });
  assert.equal(win.cmd, 'winget');
  assert.equal(win.args.includes('PostgreSQL.PostgreSQL.16'), true);

  assert.equal(buildInstallPlan('rm -rf /', 'darwin', { id: 'brew', bin: '/opt/homebrew/bin/brew' }), null);
});

test('redactSecrets scrubs session tokens from logs', () => {
  const token = 'a1b2c3d4e5f6g7h8i9j0';
  const scrubbed = redactSecrets(`Header x-finvault-token=${token} ok short`, [token, 'short']);
  assert.equal(scrubbed.includes(token), false);
  assert.equal(scrubbed.includes('[REDACTED]'), true);
  assert.equal(scrubbed.includes('short'), true);
});

test('findFreeLoopbackPort falls back cleanly when preferred port is busy', async () => {
  const blocker = net.createServer();
  await new Promise((resolve) => blocker.listen(0, '127.0.0.1', resolve));
  const busyPort = blocker.address().port;
  try {
    const chosen = await findFreeLoopbackPort(busyPort, new Set([busyPort]));
    assert.equal(typeof chosen, 'number');
    assert.equal(chosen > 0, true);
    assert.notEqual(chosen, busyPort);
  } finally {
    await new Promise((resolve) => blocker.close(resolve));
  }
});

test('PID registry persists valid entries and removes empty files', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'fv-pid-test-'));
  const file = path.join(dir, 'runtime-pids.json');
  writePidRegistry(file, [
    { name: 'backend', pid: 12345, match: 'finvault-backend.jar', port: 8085 },
    { name: 'bad', pid: -1, match: 'x', port: 0 },
  ]);
  const loaded = readPidRegistry(file);
  assert.equal(loaded.length, 1);
  assert.equal(loaded[0].pid, 12345);
  assert.equal(loaded[0].match, 'finvault-backend.jar');

  writePidRegistry(file, []);
  assert.equal(fs.existsSync(file), false);
  fs.rmSync(dir, { recursive: true, force: true });
});

test('venv path and requirements hash tracking work across OSes', () => {
  assert.equal(getVenvPythonPath('/app/venv', 'darwin'), path.join('/app/venv', 'bin', 'python'));
  assert.equal(getVenvPythonPath('C:\\fv\\venv', 'win32'), path.join('C:\\fv\\venv', 'Scripts', 'python.exe'));

  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'fv-req-test-'));
  const venvDir = path.join(dir, 'venv');
  const reqFile = path.join(dir, 'requirements.txt');
  fs.mkdirSync(venvDir);
  fs.writeFileSync(reqFile, 'fastapi>=0.115.0\n', 'utf8');
  assert.equal(isRequirementsHashCurrent(venvDir, reqFile), false);

  fs.writeFileSync(path.join(venvDir, '.requirements.sha256'), sha256File(reqFile), 'utf8');
  assert.equal(isRequirementsHashCurrent(venvDir, reqFile), true);

  fs.writeFileSync(reqFile, 'fastapi>=0.116.0\n', 'utf8');
  assert.equal(isRequirementsHashCurrent(venvDir, reqFile), false);
  fs.rmSync(dir, { recursive: true, force: true });
});

test('diagnoseStartupError translates real failures into friendly recovery actions', () => {
  const dup = diagnoseStartupError({ logText: 'Found more than one migration with version 6' });
  assert.equal(dup.code, 'FLYWAY_DUPLICATE_MIGRATION');

  const checksum = diagnoseStartupError({ logText: 'Migration checksum mismatch for migration version 6' });
  assert.equal(checksum.code, 'FLYWAY_CHECKSUM_MISMATCH');
  assert.equal(checksum.actions.includes('backup_reset_db'), true);

  const mig = diagnoseStartupError({ logText: 'FlywaySqlScriptException: ERROR: column "user_id" does not exist' });
  assert.equal(mig.code, 'FLYWAY_MIGRATION_FAILED');

  const pgDown = diagnoseStartupError({ logText: 'Connection to 127.0.0.1:5432 refused' });
  assert.equal(pgDown.code, 'DB_CONNECTION_REFUSED');
  assert.equal(pgDown.actions.includes('start_postgres'), true);

  const pyMissing = diagnoseStartupError({ serviceName: 'worker', logText: "ModuleNotFoundError: No module named 'fastapi'" });
  assert.equal(pyMissing.code, 'PYTHON_DEPS_MISSING');

  const dbAuth = diagnoseStartupError({ logText: 'FATAL: password authentication failed for user "postgres"' });
  assert.equal(dbAuth.code, 'DB_AUTH_FAILED');

  const javaVer = diagnoseStartupError({ logText: 'UnsupportedClassVersionError: compiled by a more recent version' });
  assert.equal(javaVer.code, 'JAVA_VERSION');
});

test('DB settings parser and SQL identifier validator are strict', () => {
  const d = getDbConnectionSettings({
    FINVAULT_DB_URL: 'jdbc:postgresql://127.0.0.1:5433/finvault_prod',
    FINVAULT_DB_USER: 'fvuser',
    FINVAULT_DB_PASSWORD: 'secret',
  });
  assert.equal(d.host, '127.0.0.1');
  assert.equal(d.port, 5433);
  assert.equal(d.dbName, 'finvault_prod');
  assert.equal(d.user, 'fvuser');
  assert.equal(isSafeSqlIdentifier('finvault_prod'), true);
  assert.equal(isSafeSqlIdentifier('finvault; DROP TABLE users;--'), false);
});

test('isWindowsStorePythonAlias filters fake Microsoft Store stub on Windows', () => {
  if (process.platform === 'win32') {
    assert.equal(isWindowsStorePythonAlias('C:\\Users\\rushi\\AppData\\Local\\Microsoft\\WindowsApps\\python.exe'), true);
    assert.equal(isWindowsStorePythonAlias('C:\\Python313\\python.exe'), false);
  }
});

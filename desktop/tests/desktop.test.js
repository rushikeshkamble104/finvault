const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');

const {
  sanitizeSection,
  sanitizeBounds,
  isBoundsVisibleOnDisplays,
  createStateStore,
} = require('../state');
const {
  GITHUB_SETUP_URL,
  isAllowedExternalUrl,
  parseJavaMajor,
  buildInstallPlan,
} = require('../setup');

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
  s1.update({ lastSection: 'gold', theme: 'light', launchAtLogin: true });

  const s2 = createStateStore(file);
  const loaded = s2.load();
  assert.equal(loaded.lastSection, 'gold');
  assert.equal(loaded.theme, 'light');
  assert.equal(loaded.launchAtLogin, true);
  fs.rmSync(dir, { recursive: true, force: true });
});

test('setup allowlist permits only official HTTPS documentation origins', () => {
  assert.equal(isAllowedExternalUrl(GITHUB_SETUP_URL), true);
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

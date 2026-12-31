const fs = require('fs');
const path = require('path');

const VALID_SECTIONS = new Set([
  'portfolio',
  'holdings',
  'budget',
  'gold',
  'trends',
  'vault',
  'sync',
  'agent',
  'reports',
  'settings',
]);

const VALID_PALETTES = new Set(['maroon', 'emerald', 'sapphire', 'plum', 'amber', 'slate']);

const DEFAULT_STATE = {
  windowBounds: { width: 1280, height: 820, x: null, y: null, maximized: false },
  lastSection: 'portfolio',
  theme: 'dark',
  palette: 'maroon',
  launchAtLogin: false,
  setupDismissed: false,
};

function sanitizePalette(raw) {
  const s = typeof raw === 'string' ? raw.trim().toLowerCase() : '';
  return VALID_PALETTES.has(s) ? s : 'maroon';
}

function sanitizeSection(raw) {
  const s = typeof raw === 'string' ? raw.trim().toLowerCase() : '';
  return VALID_SECTIONS.has(s) ? s : 'portfolio';
}

function sanitizeBounds(raw) {
  if (!raw || typeof raw !== 'object') return { ...DEFAULT_STATE.windowBounds };
  const width = Number.isFinite(raw.width) ? Math.min(3840, Math.max(380, Math.round(raw.width))) : 1280;
  const height = Number.isFinite(raw.height) ? Math.min(2400, Math.max(520, Math.round(raw.height))) : 820;
  const x = Number.isFinite(raw.x) ? Math.round(raw.x) : null;
  const y = Number.isFinite(raw.y) ? Math.round(raw.y) : null;
  return {
    width,
    height,
    x,
    y,
    maximized: Boolean(raw.maximized),
  };
}

function isBoundsVisibleOnDisplays(bounds, displays) {
  if (!bounds || !Number.isFinite(bounds.x) || !Number.isFinite(bounds.y)) return false;
  if (!Array.isArray(displays) || displays.length === 0) return true;
  return displays.some((d) => {
    const area = d.workArea || d.bounds;
    if (!area) return false;
    const overlapX = Math.min(bounds.x + bounds.width, area.x + area.width) - Math.max(bounds.x, area.x);
    const overlapY = Math.min(bounds.y + bounds.height, area.y + area.height) - Math.max(bounds.y, area.y);
    return overlapX >= 100 && overlapY >= 80;
  });
}

function sanitizeState(raw) {
  const src = raw && typeof raw === 'object' ? raw : {};
  return {
    windowBounds: sanitizeBounds(src.windowBounds),
    lastSection: sanitizeSection(src.lastSection),
    theme: src.theme === 'light' ? 'light' : 'dark',
    palette: sanitizePalette(src.palette),
    launchAtLogin: Boolean(src.launchAtLogin),
    setupDismissed: Boolean(src.setupDismissed),
  };
}

function createStateStore(filePath) {
  let state = { ...DEFAULT_STATE, windowBounds: { ...DEFAULT_STATE.windowBounds } };

  function load() {
    try {
      if (fs.existsSync(filePath)) {
        const parsed = JSON.parse(fs.readFileSync(filePath, 'utf8'));
        state = sanitizeState(parsed);
      }
    } catch {
      state = sanitizeState(DEFAULT_STATE);
    }
    return getState();
  }

  function save() {
    try {
      fs.mkdirSync(path.dirname(filePath), { recursive: true });
      const tmp = `${filePath}.tmp`;
      fs.writeFileSync(tmp, JSON.stringify(state, null, 2), { encoding: 'utf8', mode: 0o600 });
      fs.renameSync(tmp, filePath);
    } catch {
      // Ignore transient disk errors so app never crashes on shutdown
    }
  }

  function getState() {
    return {
      ...state,
      windowBounds: { ...state.windowBounds },
    };
  }

  function update(patch) {
    if (!patch || typeof patch !== 'object') return getState();
    const next = {
      ...state,
      ...(patch.windowBounds ? { windowBounds: sanitizeBounds({ ...state.windowBounds, ...patch.windowBounds }) } : {}),
      ...(patch.lastSection !== undefined ? { lastSection: sanitizeSection(patch.lastSection) } : {}),
      ...(patch.theme === 'light' || patch.theme === 'dark' ? { theme: patch.theme } : {}),
      ...(patch.palette !== undefined ? { palette: sanitizePalette(patch.palette) } : {}),
      ...(patch.launchAtLogin !== undefined ? { launchAtLogin: Boolean(patch.launchAtLogin) } : {}),
      ...(patch.setupDismissed !== undefined ? { setupDismissed: Boolean(patch.setupDismissed) } : {}),
    };
    state = next;
    save();
    return getState();
  }

  return { load, save, getState, update };
}

module.exports = {
  DEFAULT_STATE,
  VALID_SECTIONS,
  VALID_PALETTES,
  sanitizeSection,
  sanitizePalette,
  sanitizeBounds,
  sanitizeState,
  isBoundsVisibleOnDisplays,
  createStateStore,
};

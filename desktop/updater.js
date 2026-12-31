const { app, safeStorage, shell } = require('electron');
const crypto = require('crypto');
const fs = require('fs');
const https = require('https');
const path = require('path');
const { execFileSync, spawn } = require('child_process');

const GITHUB_REPO = 'rushikeshkamble104/finvault';
const LATEST_RELEASE_API = `https://api.github.com/repos/${GITHUB_REPO}/releases/latest`;
const RELEASES_PAGE_URL = `https://github.com/${GITHUB_REPO}/releases`;
const ALLOWED_HOSTS = new Set([
  'api.github.com',
  'github.com',
  'objects.githubusercontent.com',
  'release-assets.githubusercontent.com',
  'github-releases.githubusercontent.com',
]);

function parseSemver(tag) {
  const cleaned = String(tag || '').trim().replace(/^v/i, '').split('-')[0];
  const parts = cleaned.split('.').map((n) => Number.parseInt(n, 10));
  if (parts.length < 3 || parts.some((n) => !Number.isFinite(n) || n < 0)) return null;
  return [parts[0], parts[1], parts[2]];
}

function compareSemver(a, b) {
  const pa = parseSemver(a);
  const pb = parseSemver(b);
  if (!pa || !pb) return 0;
  for (let i = 0; i < 3; i += 1) {
    if (pa[i] !== pb[i]) return pa[i] > pb[i] ? 1 : -1;
  }
  return 0;
}

function normalizeSha256(digest) {
  if (!digest || typeof digest !== 'string') return '';
  const m = digest.trim().match(/^(?:sha256:)?([a-f0-9]{64})$/i);
  return m ? m[1].toLowerCase() : '';
}

function isAllowedHttpsUrl(urlStr) {
  try {
    const parsed = new URL(urlStr);
    return parsed.protocol === 'https:' && ALLOWED_HOSTS.has(parsed.hostname.toLowerCase());
  } catch {
    return false;
  }
}

function isApiHost(urlStr) {
  try {
    return new URL(urlStr).hostname.toLowerCase() === 'api.github.com';
  } catch {
    return false;
  }
}

function authHeaderFor(urlStr, token) {
  return token && isApiHost(urlStr) ? { Authorization: `Bearer ${token}` } : {};
}

function httpsGetJson(urlStr, token = '', redirectsLeft = 5) {
  return new Promise((resolve, reject) => {
    if (!isAllowedHttpsUrl(urlStr)) {
      reject(new Error('Blocked non-allowlisted update URL.'));
      return;
    }
    const req = https.get(
      urlStr,
      {
        timeout: 15000,
        headers: {
          'User-Agent': `FinVault-Desktop/${app.getVersion()}`,
          Accept: 'application/vnd.github+json',
          ...authHeaderFor(urlStr, token),
        },
      },
      (res) => {
        if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location && redirectsLeft > 0) {
          res.resume();
          httpsGetJson(res.headers.location, token, redirectsLeft - 1).then(resolve, reject);
          return;
        }
        if (res.statusCode !== 200) {
          res.resume();
          const err = new Error(`GitHub Releases check failed (HTTP ${res.statusCode}).`);
          err.statusCode = res.statusCode;
          reject(err);
          return;
        }
        let body = '';
        res.setEncoding('utf8');
        res.on('data', (chunk) => {
          body += chunk;
          if (body.length > 2 * 1024 * 1024) {
            req.destroy(new Error('Release metadata too large.'));
          }
        });
        res.on('end', () => {
          try {
            resolve(JSON.parse(body));
          } catch (err) {
            reject(new Error(`Invalid release metadata: ${err.message}`));
          }
        });
      }
    );
    req.on('error', reject);
    req.on('timeout', () => req.destroy(new Error('Update check timed out.')));
  });
}

function httpsGetText(urlStr, token = '', accept = '*/*', redirectsLeft = 5) {
  return new Promise((resolve, reject) => {
    if (!isAllowedHttpsUrl(urlStr)) {
      reject(new Error('Blocked non-allowlisted checksum URL.'));
      return;
    }
    const req = https.get(
      urlStr,
      {
        timeout: 15000,
        headers: {
          'User-Agent': `FinVault-Desktop/${app.getVersion()}`,
          Accept: accept,
          ...authHeaderFor(urlStr, token),
        },
      },
      (res) => {
        if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location && redirectsLeft > 0) {
          res.resume();
          httpsGetText(res.headers.location, token, accept, redirectsLeft - 1).then(resolve, reject);
          return;
        }
        if (res.statusCode !== 200) {
          res.resume();
          reject(new Error(`Checksum download failed (HTTP ${res.statusCode}).`));
          return;
        }
        let body = '';
        res.setEncoding('utf8');
        res.on('data', (chunk) => {
          body += chunk;
          if (body.length > 256 * 1024) req.destroy(new Error('Checksum file too large.'));
        });
        res.on('end', () => resolve(body));
      }
    );
    req.on('error', reject);
    req.on('timeout', () => req.destroy(new Error('Checksum request timed out.')));
  });
}

function downloadFileWithProgress(urlStr, destPath, onProgress, token = '', accept = '*/*', redirectsLeft = 5) {
  return new Promise((resolve, reject) => {
    if (!isAllowedHttpsUrl(urlStr)) {
      reject(new Error('Blocked non-allowlisted download URL.'));
      return;
    }
    fs.mkdirSync(path.dirname(destPath), { recursive: true });
    const req = https.get(
      urlStr,
      {
        timeout: 30000,
        headers: {
          'User-Agent': `FinVault-Desktop/${app.getVersion()}`,
          Accept: accept,
          ...authHeaderFor(urlStr, token),
        },
      },
      (res) => {
        if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location && redirectsLeft > 0) {
          res.resume();
          downloadFileWithProgress(res.headers.location, destPath, onProgress, token, '*/*', redirectsLeft - 1).then(resolve, reject);
          return;
        }
        if (res.statusCode !== 200) {
          res.resume();
          reject(new Error(`Download failed (HTTP ${res.statusCode}).`));
          return;
        }
        const total = Number.parseInt(res.headers['content-length'] || '0', 10) || 0;
        let transferred = 0;
        let lastPct = -1;
        let lastEmitAt = 0;
        const hash = crypto.createHash('sha256');
        const out = fs.createWriteStream(destPath, { mode: 0o600 });

        res.on('data', (chunk) => {
          transferred += chunk.length;
          hash.update(chunk);
          if (total > 0) {
            const pct = Math.min(100, Math.floor((transferred * 100) / total));
            const now = Date.now();
            if (pct !== lastPct && (pct === 100 || now - lastEmitAt >= 120)) {
              lastPct = pct;
              lastEmitAt = now;
              onProgress({ percent: pct, transferred, total });
            }
          }
        });
        res.pipe(out);
        out.on('finish', () => {
          out.close(() => resolve({ sha256: hash.digest('hex'), size: transferred }));
        });
        out.on('error', (err) => {
          try { fs.unlinkSync(destPath); } catch { /* ignore */ }
          reject(err);
        });
        res.on('error', (err) => {
          out.destroy();
          try { fs.unlinkSync(destPath); } catch { /* ignore */ }
          reject(err);
        });
      }
    );
    req.on('error', (err) => {
      try { fs.unlinkSync(destPath); } catch { /* ignore */ }
      reject(err);
    });
    req.on('timeout', () => req.destroy(new Error('Update download timed out.')));
  });
}

function selectPlatformAsset(assets) {
  if (!Array.isArray(assets)) return null;
  if (process.platform === 'darwin') {
    const isArm = process.arch === 'arm64';
    const zips = assets.filter((a) => /\.zip$/i.test(a.name || ''));
    const matchZip = isArm
      ? zips.find((a) => /arm64/i.test(a.name))
      : zips.find((a) => !/arm64/i.test(a.name));
    if (matchZip) return matchZip;
    const dmgs = assets.filter((a) => /\.dmg$/i.test(a.name || ''));
    return isArm
      ? (dmgs.find((a) => /arm64/i.test(a.name)) || dmgs[0] || null)
      : (dmgs.find((a) => !/arm64/i.test(a.name)) || dmgs[0] || null);
  }
  if (process.platform === 'win32') {
    const exes = assets.filter((a) => /\.exe$/i.test(a.name || ''));
    const isArm = process.arch === 'arm64';
    if (isArm) {
      return exes.find((a) => /arm64/i.test(a.name) && /setup/i.test(a.name)) || exes[0] || null;
    }
    return exes.find((a) => /setup/i.test(a.name) && !/arm64/i.test(a.name)) || exes[0] || null;
  }
  return null;
}

function parseChecksumForFile(checksumText, filename) {
  const lines = String(checksumText || '').split(/\r?\n/);
  for (const line of lines) {
    const m = line.trim().match(/^([a-f0-9]{64})\s+\*?(.+)$/i);
    if (!m) continue;
    const listed = path.basename(m[2].trim());
    if (listed === filename) return m[1].toLowerCase();
  }
  return '';
}

function resolveMacAppBundlePath() {
  if (process.platform !== 'darwin' || !app.isPackaged) return null;
  // process.execPath = /Applications/FinVault.app/Contents/MacOS/FinVault
  const candidate = path.resolve(process.execPath, '..', '..', '..');
  if (candidate.endsWith('.app') && fs.existsSync(candidate)) {
    return candidate;
  }
  return null;
}

function isWritable(dirPath) {
  try {
    fs.accessSync(dirPath, fs.constants.W_OK);
    return true;
  } catch {
    return false;
  }
}

function findExtractedApp(dir) {
  const entries = fs.readdirSync(dir, { withFileTypes: true });
  for (const entry of entries) {
    if (entry.isDirectory() && entry.name.endsWith('.app')) {
      return path.join(dir, entry.name);
    }
  }
  return null;
}

function shQuote(value) {
  return `'${String(value).replace(/'/g, `'\\''`)}'`;
}

function createUpdater({ onStateChange }) {
  const statePath = path.join(app.getPath('userData'), 'update-state.json');
  let persisted = {
    autoCheck: true,
    installedTag: '',
    installedAssetDigest: '',
    installedAssetUpdatedAt: '',
    lastCheckedAt: null,
    encryptedTokenB64: '',
  };

  try {
    if (fs.existsSync(statePath)) {
      persisted = { ...persisted, ...JSON.parse(fs.readFileSync(statePath, 'utf8')) };
    }
  } catch {
    // Use defaults if state file is missing or unreadable.
  }

  const readToken = () => {
    const envTok = String(process.env.FINVAULT_UPDATE_TOKEN || '').trim();
    if (envTok) return { token: envTok, source: 'env' };
    if (persisted.encryptedTokenB64 && safeStorage?.isEncryptionAvailable?.()) {
      try {
        const decrypted = safeStorage.decryptString(Buffer.from(persisted.encryptedTokenB64, 'base64')).trim();
        if (decrypted) return { token: decrypted, source: 'saved' };
      } catch {
        return { token: '', source: 'none' };
      }
    }
    return { token: '', source: 'none' };
  };

  const savePersisted = () => {
    try {
      fs.mkdirSync(path.dirname(statePath), { recursive: true });
      fs.writeFileSync(statePath, JSON.stringify(persisted, null, 2), { encoding: 'utf8', mode: 0o600 });
    } catch {
      // Non-fatal.
    }
  };

  const initialTok = readToken();
  let pendingRelease = null;
  let pendingAsset = null;
  let pendingExpectedSha = '';
  let state = {
    status: 'idle', // idle | checking | up-to-date | available | downloading | verifying | installing | error
    currentVersion: app.getVersion(),
    latestVersion: '',
    releaseNotes: '',
    releaseUrl: RELEASES_PAGE_URL,
    assetName: '',
    progressPct: 0,
    transferredBytes: 0,
    totalBytes: 0,
    autoCheck: Boolean(persisted.autoCheck),
    lastCheckedAt: persisted.lastCheckedAt,
    message: '',
    isPackaged: app.isPackaged,
    hasUpdateToken: Boolean(initialTok.token),
    tokenSource: initialTok.source,
  };

  const emit = (patch) => {
    state = { ...state, ...patch };
    if (typeof onStateChange === 'function') {
      onStateChange({ ...state });
    }
    return { ...state };
  };

  const checkForUpdates = async () => {
    if (state.status === 'downloading' || state.status === 'verifying' || state.status === 'installing') {
      return { ...state };
    }
    emit({ status: 'checking', message: 'Checking GitHub Releases…', progressPct: 0 });
    const { token } = readToken();
    try {
      const release = await httpsGetJson(LATEST_RELEASE_API, token);
      const tag = String(release?.tag_name || '').trim();
      const assets = Array.isArray(release?.assets) ? release.assets : [];
      const asset = selectPlatformAsset(assets);
      const nowIso = new Date().toISOString();
      persisted.lastCheckedAt = nowIso;
      savePersisted();

      if (!tag || !asset) {
        pendingRelease = null;
        pendingAsset = null;
        return emit({
          status: 'up-to-date',
          latestVersion: tag || app.getVersion(),
          lastCheckedAt: nowIso,
          message: 'No newer desktop package found for this platform.',
        });
      }

      const cmp = compareSemver(tag, app.getVersion());
      const assetDigest = normalizeSha256(asset.digest);
      const assetUpdatedAt = String(asset.updated_at || '');
      let updateAvailable = false;
      let reason = '';

      if (cmp > 0) {
        updateAvailable = true;
        reason = `Version ${tag} is available (you have v${app.getVersion()}).`;
      } else if (cmp === 0) {
        if (persisted.installedAssetDigest && assetDigest) {
          if (persisted.installedAssetDigest !== assetDigest) {
            updateAvailable = true;
            reason = `A newer build of ${tag} is available.`;
          }
        } else if (app.isPackaged && assetUpdatedAt) {
          try {
            const exeMtime = fs.statSync(process.execPath).mtimeMs;
            const releaseMs = Date.parse(assetUpdatedAt);
            if (Number.isFinite(releaseMs) && releaseMs > exeMtime + 10 * 60 * 1000) {
              updateAvailable = true;
              reason = `A refreshed build of ${tag} is available.`;
            }
          } catch {
            // Leave up-to-date if mtime unavailable.
          }
        }
      }

      // Capture expected SHA-256 from asset.digest or SHA256SUMS.txt
      let expectedSha = assetDigest;
      if (!expectedSha) {
        const sumsAsset = assets.find((a) => /^SHA256SUMS\.txt$/i.test(a.name || ''));
        const sumsUrl = token && sumsAsset?.url ? sumsAsset.url : sumsAsset?.browser_download_url;
        if (sumsUrl) {
          try {
            const sumsText = await httpsGetText(sumsUrl, token, token && sumsAsset?.url ? 'application/octet-stream' : '*/*');
            expectedSha = parseChecksumForFile(sumsText, asset.name);
          } catch {
            // Checksum optional only if release predates SHA256SUMS.txt.
          }
        }
      }

      const releaseUrl = isAllowedHttpsUrl(release.html_url || '') ? release.html_url : RELEASES_PAGE_URL;
      if (updateAvailable) {
        pendingRelease = release;
        pendingAsset = asset;
        pendingExpectedSha = expectedSha;
        return emit({
          status: 'available',
          latestVersion: tag,
          releaseNotes: String(release.body || '').slice(0, 1200),
          releaseUrl,
          assetName: asset.name,
          lastCheckedAt: nowIso,
          message: reason,
        });
      }

      pendingRelease = null;
      pendingAsset = null;
      pendingExpectedSha = '';
      return emit({
        status: 'up-to-date',
        latestVersion: tag,
        releaseNotes: '',
        releaseUrl,
        assetName: asset.name,
        lastCheckedAt: nowIso,
        message: `You are up to date (v${app.getVersion()}).`,
      });
    } catch (err) {
      let msg = err?.message || 'Unable to check for updates.';
      if (err?.statusCode === 404 && !token) {
        msg = 'Repository is private or no public release found (HTTP 404). Add a read-only GitHub token below, make the repo/releases public, or open Releases in your browser.';
      } else if ((err?.statusCode === 401 || err?.statusCode === 403) && token) {
        msg = `GitHub token rejected or lacks read access (HTTP ${err.statusCode}). Verify or clear the token below.`;
      }
      return emit({
        status: 'error',
        message: msg,
      });
    }
  };

  const downloadAndInstall = async () => {
    if (!pendingAsset?.browser_download_url) {
      return emit({ status: 'error', message: 'Check for updates first.' });
    }
    if (!app.isPackaged) {
      shell.openExternal(state.releaseUrl || RELEASES_PAGE_URL);
      return emit({
        status: 'available',
        message: 'Running from source — opened GitHub Releases in your browser.',
      });
    }

    const workDir = path.join(app.getPath('temp'), `finvault-update-${Date.now()}`);
    const downloadPath = path.join(workDir, path.basename(pendingAsset.name));
    try {
      fs.mkdirSync(workDir, { recursive: true });
      emit({
        status: 'downloading',
        progressPct: 0,
        transferredBytes: 0,
        totalBytes: Number(pendingAsset.size || 0),
        message: `Downloading ${pendingAsset.name}…`,
      });

      const { token } = readToken();
      const downloadUrl = token && pendingAsset.url ? pendingAsset.url : pendingAsset.browser_download_url;
      const downloadAccept = token && pendingAsset.url ? 'application/octet-stream' : '*/*';
      const { sha256 } = await downloadFileWithProgress(
        downloadUrl,
        downloadPath,
        ({ percent, transferred, total }) => {
          emit({
            status: 'downloading',
            progressPct: percent,
            transferredBytes: transferred,
            totalBytes: total,
            message: `Downloading ${pendingAsset.name} (${percent}%)…`,
          });
        },
        token,
        downloadAccept
      );

      emit({ status: 'verifying', progressPct: 100, message: 'Verifying download integrity…' });
      if (pendingExpectedSha && sha256 !== pendingExpectedSha) {
        try { fs.unlinkSync(downloadPath); } catch { /* ignore */ }
        throw new Error('SHA-256 checksum mismatch. Update aborted for safety.');
      }

      if (process.platform === 'darwin') {
        const targetApp = resolveMacAppBundlePath();
        if (!targetApp) {
          throw new Error('Cannot determine installed .app path.');
        }
        const parentDir = path.dirname(targetApp);
        if (!isWritable(parentDir)) {
          shell.showItemInFolder(downloadPath);
          throw new Error(`Move FinVault to /Applications to auto-update (downloaded to ${downloadPath}).`);
        }
        if (/\.dmg$/i.test(downloadPath)) {
          shell.openPath(downloadPath);
          return emit({
            status: 'idle',
            message: 'Opened downloaded DMG. Drag FinVault to Applications to complete the update.',
          });
        }

        const extractDir = path.join(workDir, 'extracted');
        fs.mkdirSync(extractDir, { recursive: true });
        execFileSync('/usr/bin/ditto', ['-x', '-k', downloadPath, extractDir]);
        const newApp = findExtractedApp(extractDir);
        if (!newApp) {
          throw new Error('Downloaded archive did not contain FinVault.app.');
        }

        // Remove quarantine attribute so Gatekeeper never flags an in-app update as "damaged".
        try { execFileSync('/usr/bin/xattr', ['-cr', newApp]); } catch { /* ignore */ }
        try {
          execFileSync('/usr/bin/codesign', ['--verify', '--deep', '--strict', newApp]);
        } catch {
          // Ensure sealed ad-hoc signature if release predates the afterPack hook.
          execFileSync('/usr/bin/codesign', ['--force', '--deep', '--sign', '-', newApp]);
        }

        persisted.installedTag = String(pendingRelease?.tag_name || state.latestVersion);
        persisted.installedAssetDigest = pendingExpectedSha || sha256;
        persisted.installedAssetUpdatedAt = String(pendingAsset.updated_at || '');
        savePersisted();

        emit({ status: 'installing', progressPct: 100, message: 'Installing update & restarting…' });

        const backupApp = `${targetApp}.bak-${Date.now()}`;
        const swapScript = path.join(workDir, 'swap.sh');
        const script = [
          '#!/bin/sh',
          'set -e',
          `OLD_PID=${Number(process.pid)}`,
          'while kill -0 "$OLD_PID" 2>/dev/null; do sleep 0.3; done',
          `TARGET=${shQuote(targetApp)}`,
          `NEW_APP=${shQuote(newApp)}`,
          `BACKUP=${shQuote(backupApp)}`,
          `WORKDIR=${shQuote(workDir)}`,
          'if [ -d "$TARGET" ]; then mv "$TARGET" "$BACKUP"; fi',
          'if ! mv "$NEW_APP" "$TARGET"; then',
          '  if [ -d "$BACKUP" ]; then mv "$BACKUP" "$TARGET"; fi',
          '  exit 1',
          'fi',
          'xattr -cr "$TARGET" 2>/dev/null || true',
          'rm -rf "$BACKUP" "$WORKDIR"',
          'open "$TARGET"',
          '',
        ].join('\n');
        fs.writeFileSync(swapScript, script, { encoding: 'utf8', mode: 0o700 });
        const helper = spawn('/bin/sh', [swapScript], { detached: true, stdio: 'ignore' });
        helper.unref();
        setTimeout(() => app.quit(), 250);
        return { ...state };
      }

      if (process.platform === 'win32') {
        persisted.installedTag = String(pendingRelease?.tag_name || state.latestVersion);
        persisted.installedAssetDigest = pendingExpectedSha || sha256;
        persisted.installedAssetUpdatedAt = String(pendingAsset.updated_at || '');
        savePersisted();

        emit({ status: 'installing', progressPct: 100, message: 'Launching installer…' });
        const installer = spawn(downloadPath, ['--updated'], {
          detached: true,
          stdio: 'ignore',
          windowsHide: false,
        });
        installer.on('error', (spawnErr) => {
          emit({
            status: 'error',
            message: `Could not launch installer (${spawnErr.message}). Open ${downloadPath} manually.`,
          });
        });
        installer.unref();
        setTimeout(() => {
          if (state.status !== 'error') app.quit();
        }, 450);
        return { ...state };
      }

      shell.openExternal(state.releaseUrl || RELEASES_PAGE_URL);
      return emit({ status: 'idle', message: 'Opened GitHub Releases in your browser.' });
    } catch (err) {
      return emit({
        status: 'error',
        message: err?.message || 'Update installation failed.',
      });
    }
  };

  const setAutoCheck = (enabled) => {
    persisted.autoCheck = Boolean(enabled);
    savePersisted();
    return emit({ autoCheck: persisted.autoCheck });
  };

  const setUpdateToken = (rawToken) => {
    const cleaned = String(rawToken || '').trim();
    if (!cleaned) {
      persisted.encryptedTokenB64 = '';
      savePersisted();
      const nextTok = readToken();
      return emit({
        hasUpdateToken: Boolean(nextTok.token),
        tokenSource: nextTok.source,
        message: 'Saved GitHub token cleared.',
      });
    }
    if (!safeStorage?.isEncryptionAvailable?.()) {
      return emit({
        status: 'error',
        message: 'OS secure keychain storage is unavailable. Set FINVAULT_UPDATE_TOKEN instead.',
      });
    }
    persisted.encryptedTokenB64 = safeStorage.encryptString(cleaned).toString('base64');
    savePersisted();
    const nextTok = readToken();
    return emit({
      status: state.status === 'error' ? 'idle' : state.status,
      hasUpdateToken: Boolean(nextTok.token),
      tokenSource: nextTok.source,
      message: 'Read-only GitHub token saved securely. Click Check for Updates.',
    });
  };

  const openReleasePage = () => {
    const target = isAllowedHttpsUrl(state.releaseUrl) ? state.releaseUrl : RELEASES_PAGE_URL;
    shell.openExternal(target);
    return { opened: true };
  };

  let timer = null;
  const startAutoChecks = () => {
    if (!persisted.autoCheck || timer) return;
    setTimeout(() => {
      if (persisted.autoCheck) checkForUpdates().catch(() => {});
    }, 10_000);
    timer = setInterval(() => {
      if (persisted.autoCheck) checkForUpdates().catch(() => {});
    }, 6 * 60 * 60 * 1000);
    timer.unref?.();
  };

  return {
    getState: () => ({ ...state }),
    checkForUpdates,
    downloadAndInstall,
    setAutoCheck,
    setUpdateToken,
    openReleasePage,
    startAutoChecks,
  };
}

module.exports = { createUpdater, RELEASES_PAGE_URL };

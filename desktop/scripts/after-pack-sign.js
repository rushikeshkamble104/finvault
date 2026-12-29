const { execFileSync } = require('child_process');
const fs = require('fs');
const path = require('path');

/**
 * Ensures macOS .app bundles always carry a valid, sealed signature even when
 * packaged without a paid Apple Developer ID certificate.
 *
 * Without this step, electron-builder leaves Electron's raw linker-signed
 * binary in place ("Identifier=Electron", "Sealed Resources=none"), which
 * causes macOS Gatekeeper to reject the downloaded app as "damaged and can't
 * be opened".
 */
exports.default = async function afterPack(context) {
  if (context.electronPlatformName !== 'darwin') return;

  // When Developer ID signing secrets are configured, let electron-builder sign.
  if (process.env.CSC_LINK) {
    console.log('[afterPack] CSC_LINK detected; skipping ad-hoc signing.');
    return;
  }

  const appName = `${context.packager.appInfo.productFilename}.app`;
  const appPath = path.join(context.appOutDir, appName);
  const entitlementsPath = path.resolve(__dirname, '..', 'build', 'entitlements.mac.plist');

  if (!fs.existsSync(appPath)) {
    throw new Error(`[afterPack] Expected app bundle not found at ${appPath}`);
  }

  console.log(`[afterPack] Applying sealed ad-hoc signature to ${appPath}`);

  // Strip any stale extended attributes before signing.
  try {
    execFileSync('/usr/bin/xattr', ['-cr', appPath], { stdio: 'inherit' });
  } catch {
    // Non-fatal if xattr isn't needed on a clean CI runner.
  }

  const signArgs = ['--force', '--deep', '--sign', '-'];
  if (fs.existsSync(entitlementsPath)) {
    signArgs.push('--entitlements', entitlementsPath);
  }
  signArgs.push(appPath);

  execFileSync('/usr/bin/codesign', signArgs, { stdio: 'inherit' });

  // Fail CI loudly if the resulting bundle signature is ever invalid.
  execFileSync('/usr/bin/codesign', ['--verify', '--deep', '--strict', '--verbose=2', appPath], {
    stdio: 'inherit',
  });
  console.log(`[afterPack] Signature verified cleanly for ${appName}`);
};

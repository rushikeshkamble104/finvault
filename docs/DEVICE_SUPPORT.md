# FinVault Cross-Device Support Matrix

FinVault is designed to run smoothly and consistently across **macOS**, **Windows**, and **Android** devices without cloud lock-in or broken layouts.

## Platform Matrix

| Platform | Form Factor & OS | Architecture | Packaging | Mode | Verification Status |
| --- | --- | --- | --- | --- | --- |
| **macOS** | MacBook / iMac / Mac mini (macOS 13+) | Apple Silicon (`arm64`) & Intel (`x64`) | Electron `.app` / `.dmg` / `.zip` (`desktop/`) | Full local stack (PostgreSQL + Spring Boot + Python Worker + Vault + optional Ollama) | **Built & tested on macOS 27.2.1 (arm64)** |
| **Windows** | Windows 10 / 11 Desktop & Laptop | `x64` & `arm64` | Electron NSIS `.exe` installer & portable `.exe` (`desktop/scripts/build-windows.ps1`) + `.ps1` scripts | Full local stack (native PostgreSQL + Spring Boot + Python Worker + Vault + optional Ollama) | **Scripts, icon `.ico`, config & CI matrix added** *(runtime execution on Windows host required for `.exe` test)* |
| **Android** | Phones, Foldables & Tablets (Android 8.0+ / API 26–37) | `arm64-v8a`, `armeabi-v7a`, `x86_64` | Native Kotlin + Jetpack Compose APK (`android/`) | **Standalone Offline Mode** (SQLite + AES-256-GCM) **+** optional Paired Desktop Sync & `.fvault` transfer | **Built, unit-tested & verified on Android Emulator (`Medium_Phone_API_37.0`)** |
| **Web Browser** | Chrome / Safari / Edge / Firefox (Responsive Desktop & Mobile) | Any | Vite static build (`frontend/dist`) | Connects to local Spring Boot backend (`127.0.0.1:8085`) | **Built & verified (`tsc -b && vite build`, 0 errors)** |

## Device-Specific Adaptation Details

### macOS
* **Native App Bundle:** `desktop/release/mac-arm64/FinVault.app` with generated multi-resolution `icon.icns`, hardened runtime plist (`desktop/build/entitlements.mac.plist`), and native macOS application menu (`Cmd+L` to lock vault, `Cmd+Q` to cleanly stop all managed services).
* **Storage Paths:** `~/finance-vault/` (`0700`), `~/.personal-vault/vault.db` (`0600`).
* **JDK Discovery:** `scripts/start-backend.sh` and `desktop/main.js` automatically detect `JAVA_HOME`, Android Studio's bundled JBR, or `/usr/libexec/java_home`.
* **Sleep / Lock Screen:** Automatically locks the vault immediately when macOS sleeps or the screen locks (`powerMonitor` events).
* **RAM Profile:** Spring Boot runs with `-Xmx512m`; Python worker and vault service consume ~35–70 MB each. Runs comfortably on **8 GB RAM** MacBooks.

### Windows 10 / 11
* **Installer & Portable Executable:** Configured in `desktop/electron-builder.yml` with multi-size `desktop/build/icon.ico` (16px to 256px), NSIS custom install directory, Start Menu & Desktop shortcuts, and portable `.exe` build.
* **Cross-Platform Scripts:** Fixed hardcoded developer paths in `vault-service/scripts/start-vault.ps1`; all PowerShell scripts (`scripts/start-backend.ps1`, `scripts/start-worker.ps1`, `vault-service/scripts/start-vault.ps1`, `desktop/scripts/build-windows.ps1`) use relative paths (`$PSScriptRoot`).
* **Process Cleanup:** `desktop/main.js` cleanly terminates spawned child process trees on Windows via `taskkill /pid <PID> /f /t`.
* **Storage Paths:** `C:\Users\<you>\finance-vault\` and `C:\Users\<you>\.personal-vault\vault.db`.
* **CI Building:** `.github/workflows/ci.yml` automatically builds Windows `.exe` installers on `windows-latest` runners (and macOS `.dmg` on `macos-latest`).

### Android (Phones, Foldables & Tablets)
* **Adaptive Navigation:**
  * Phones (`screenWidthDp < 600`): Bottom Material 3 `NavigationBar` (**Portfolio**, **Holdings**, **Trends**, **Agent**, **Vault**).
  * Foldables & Tablets (`screenWidthDp >= 600`): Side `NavigationRail` for ergonomic two-handed / landscape layout.
* **Edge-to-Edge & Safe Areas:** Uses `enableEdgeToEdge()` and `WindowInsets.safeDrawing` so content never overlaps notches, camera cutouts, status bars, or gesture navigation bars.
* **Android Security Features:**
  * `FLAG_SECURE` enabled by default (blocks screenshots & hides balances in Recents; user-toggleable inside **Vault** tab).
  * `android:allowBackup="false"` and strict `data_extraction_rules.xml` prevent Google Drive / ADB backup leakage.
  * Auto-locks in-memory AES-256-GCM key whenever the app moves to the background (`onStop()`).
  * `network_security_config.xml` denies cleartext HTTP globally (only `localhost`, `127.0.0.1`, and Emulator alias `10.0.2.2` are permitted for local testing).
* **Offline & Companion Modes:**
  * Works with zero servers or internet access (on-device SQLite, encrypted vault, Canvas charts, local deterministic Finance Agent Q&A, `.fvault` backup import/export via Android Storage Access Framework).
  * Pairs with macOS/Windows FinVault using **Desktop API URL** + **`X-FinVault-Token`** pairing token.

### Responsive Web & Small Screens
* Sidebar automatically collapses to a slide-over drawer with hamburger toggle on mobile viewports (`< 768px`) and expands smoothly on hover on desktop viewports (`>= 768px`).
* `viewport-fit=cover` enabled for notched mobile browsers.

## Troubleshooting Common Device Issues

| Issue | Platform | Fix |
| --- | --- | --- |
| *"FinVault is damaged / cannot be opened"* (unsigned local build) | macOS | Run `xattr -dr com.apple.quarantine desktop/release/mac-arm64/FinVault.app` or Right-click → Open |
| *"Unable to locate a Java Runtime"* | macOS | Set `JAVA_HOME` (or install Android Studio / Eclipse Temurin JDK 21+); `scripts/start-backend.sh` auto-detects Android Studio JBR |
| *"Port 8085 / 8001 / 8002 already in use"* | macOS / Windows | FinVault Desktop detects running external services automatically and attaches cleanly |
| Android cannot reach Desktop on Emulator | Android | Use `http://10.0.2.2:8085` (not `127.0.0.1`) or run `adb reverse tcp:8085 tcp:8085` |
| Android blocks LAN HTTP URL | Android | Intentional security control — non-loopback companion connections require HTTPS (e.g. local reverse proxy with trusted TLS) or use offline `.fvault` export/import |
| Vault locked after switching apps | Android | Intentional security control (`onStop()` zeroizes the RAM key) — re-enter passphrase to unlock |

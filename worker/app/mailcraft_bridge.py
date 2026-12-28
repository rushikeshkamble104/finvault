from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import platform
import plistlib
import shutil
import stat
import subprocess
import tarfile
import threading
import time
from typing import Any, Optional
import urllib.parse
import urllib.request
import zipfile

from app.mailbox_service import discover_local_mailboxes

GITHUB_API_LATEST = "https://api.github.com/repos/UCSLabs/mailcraft/releases/latest"
ALLOWED_DOWNLOAD_HOSTS = {"github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com"}
FALLBACK_VERSION = "0.19.0"

_CACHE_LOCK = threading.Lock()
_RELEASE_CACHE: dict[str, Any] = {"fetchedAt": 0.0, "data": None}
_INSTALL_LOCK = threading.Lock()
_INSTALL_STATE: dict[str, Any] = {
    "status": "IDLE",
    "stage": "",
    "assetName": "",
    "version": "",
    "installedPath": "",
    "error": None,
}


def detect_platform_info(
    sys_name: Optional[str] = None,
    machine_name: Optional[str] = None,
    env: Optional[dict[str, str]] = None,
) -> dict[str, Any]:
    raw_sys = (sys_name or platform.system()).strip().lower()
    raw_arch = (machine_name or platform.machine()).strip().lower()
    cur_env = env if env is not None else dict(os.environ)

    if raw_sys in ("darwin", "mac", "macos"):
        os_key = "macos"
        os_label = "macOS"
    elif raw_sys.startswith("win"):
        os_key = "windows"
        os_label = "Windows"
    else:
        os_key = "linux"
        os_label = "Linux"

    if raw_arch in ("arm64", "aarch64"):
        arch_key = "arm64"
    elif raw_arch in ("x86_64", "amd64", "x64"):
        arch_key = "x64"
    elif raw_arch in ("i386", "i686", "x86"):
        arch_key = "x86"
    else:
        arch_key = raw_arch or "x64"

    if os_key == "linux":
        has_display = bool(cur_env.get("DISPLAY") or cur_env.get("WAYLAND_DISPLAY"))
    else:
        has_display = True

    return {
        "osKey": os_key,
        "osLabel": os_label,
        "arch": arch_key,
        "canLaunchGui": has_display,
        "isHeadless": os_key == "linux" and not has_display,
    }


def select_release_asset(os_key: str, arch: str, version: str, target: str = "app") -> str:
    ver = version.lstrip("v")
    if os_key == "macos":
        if target == "cli":
            return f"mailcraft-cli-{ver}-macos-universal.zip"
        return f"mailcraft-{ver}-macos-universal.dmg"
    if os_key == "windows":
        win_arch = arch if arch in ("arm64", "x64", "x86") else "x64"
        return f"mailcraft-{ver}-windows-{win_arch}-portable.zip"
    linux_arch = "aarch64" if arch == "arm64" else "x86_64"
    return f"mailcraft-{ver}-linux-{linux_arch}.tar.gz"


def _fetch_latest_release() -> dict[str, Any]:
    now = time.time()
    with _CACHE_LOCK:
        cached = _RELEASE_CACHE["data"]
        if cached and (now - float(_RELEASE_CACHE["fetchedAt"])) < 1800:
            return cached
    req = urllib.request.Request(
        GITHUB_API_LATEST,
        headers={"Accept": "application/vnd.github+json", "User-Agent": "FinVault-MailCraft-Bridge/1.0"},
    )
    try:
        with urllib.request.urlopen(req, timeout=8) as resp:
            data = json.loads(resp.read().decode("utf-8"))
        tag = str(data.get("tag_name") or f"v{FALLBACK_VERSION}")
        assets = {str(a.get("name")): str(a.get("browser_download_url")) for a in data.get("assets", []) if a.get("name")}
        out = {"tag": tag, "version": tag.lstrip("v"), "assets": assets}
        with _CACHE_LOCK:
            _RELEASE_CACHE["data"] = out
            _RELEASE_CACHE["fetchedAt"] = now
        return out
    except Exception:
        return {"tag": f"v{FALLBACK_VERSION}", "version": FALLBACK_VERSION, "assets": {}}


def _find_installed_binaries(os_key: str) -> dict[str, Any]:
    home = Path.home()
    app_path: Optional[str] = None
    version: Optional[str] = None
    cli_path = shutil.which("mailcraft-cli")

    if os_key == "macos":
        for cand in (Path("/Applications/MailCraft.app"), home / "Applications" / "MailCraft.app"):
            if cand.exists():
                app_path = str(cand)
                plist = cand / "Contents" / "Info.plist"
                if plist.is_file():
                    try:
                        with plist.open("rb") as fh:
                            info = plistlib.load(fh)
                        version = str(info.get("CFBundleShortVersionString") or "") or None
                    except Exception:
                        pass
                break
        if not cli_path:
            local_cli = home / ".local" / "bin" / "mailcraft-cli"
            if local_cli.is_file():
                cli_path = str(local_cli)
    elif os_key == "windows":
        candidates = [
            Path(os.environ.get("LOCALAPPDATA", str(home / "AppData" / "Local"))) / "FinVault" / "mailcraft" / "mailcraft.exe",
            Path(os.environ.get("LOCALAPPDATA", str(home / "AppData" / "Local"))) / "Programs" / "MailCraft" / "MailCraft.exe",
            Path(os.environ.get("ProgramFiles", "C:\\Program Files")) / "MailCraft" / "MailCraft.exe",
        ]
        for cand in candidates:
            if cand.is_file():
                app_path = str(cand)
                break
        if not app_path:
            found = shutil.which("mailcraft")
            if found:
                app_path = found
    else:
        for cand in (
            home / ".local" / "bin" / "mailcraft",
            home / ".local" / "share" / "mailcraft" / "mailcraft",
            Path("/usr/bin/mailcraft"),
            Path("/usr/local/bin/mailcraft"),
            Path("/opt/mailcraft/mailcraft"),
        ):
            if cand.is_file():
                app_path = str(cand)
                break
        if not app_path:
            found = shutil.which("mailcraft")
            if found:
                app_path = found
        if not cli_path:
            local_cli = home / ".local" / "bin" / "mailcraft-cli"
            if local_cli.is_file():
                cli_path = str(local_cli)

    return {
        "installed": app_path is not None,
        "appPath": app_path,
        "cliInstalled": cli_path is not None,
        "cliPath": cli_path,
        "version": version,
    }


def _check_linux_packages(os_key: str) -> dict[str, Any]:
    if os_key != "linux":
        return {"missingPackages": [], "installCommand": None}
    checks = {
        "gnome-keyring": shutil.which("gnome-keyring-daemon"),
        "dbus-x11": shutil.which("dbus-run-session"),
        "libsecret-tools": shutil.which("secret-tool"),
    }
    missing = [pkg for pkg, path in checks.items() if not path]
    cmd = f"sudo apt-get update && sudo apt-get install -y {' '.join(missing)}" if missing else None
    return {"missingPackages": missing, "installCommand": cmd}


def get_mailcraft_status() -> dict[str, Any]:
    plat = detect_platform_info()
    bins = _find_installed_binaries(plat["osKey"])
    release = _fetch_latest_release()
    linux_deps = _check_linux_packages(plat["osKey"])

    candidates = discover_local_mailboxes()
    mc_mailbox = next((c for c in candidates if c.get("kind") == "mailcraft" and c.get("importable")), None)

    app_asset = select_release_asset(plat["osKey"], plat["arch"], release["version"], target="app")
    cli_asset = select_release_asset(plat["osKey"], plat["arch"], release["version"], target="cli") if plat["osKey"] == "macos" else None
    assets = release.get("assets", {})
    app_url = assets.get(app_asset) or f"https://github.com/UCSLabs/mailcraft/releases/download/{release['tag']}/{app_asset}"
    cli_url = (assets.get(cli_asset) or f"https://github.com/UCSLabs/mailcraft/releases/download/{release['tag']}/{cli_asset}") if cli_asset else None

    with _INSTALL_LOCK:
        install_state = dict(_INSTALL_STATE)

    return {
        **plat,
        **bins,
        "latestVersion": release["version"],
        "releaseTag": release["tag"],
        "recommendedAsset": app_asset,
        "downloadUrl": app_url,
        "cliAsset": cli_asset,
        "cliDownloadUrl": cli_url,
        "missingPackages": linux_deps["missingPackages"],
        "systemInstallCommand": linux_deps["installCommand"],
        "mailboxFound": mc_mailbox is not None,
        "mailboxPath": mc_mailbox["path"] if mc_mailbox else None,
        "mailboxName": mc_mailbox["name"] if mc_mailbox else None,
        "mailboxNote": mc_mailbox["note"] if mc_mailbox else None,
        "installState": install_state,
    }


def get_install_status() -> dict[str, Any]:
    with _INSTALL_LOCK:
        return dict(_INSTALL_STATE)


def _validate_download_url(url: str) -> None:
    parsed = urllib.parse.urlparse(url)
    if parsed.scheme != "https" or (parsed.hostname or "").lower() not in ALLOWED_DOWNLOAD_HOSTS:
        raise PermissionError(f"Refusing to download from untrusted host: {parsed.hostname}")


def verify_sha256_from_sums(file_path: Path, asset_name: str, sha256sums_text: str) -> str:
    expected: Optional[str] = None
    for line in sha256sums_text.splitlines():
        parts = line.strip().split()
        if len(parts) >= 2 and parts[-1].lstrip("*") == asset_name:
            expected = parts[0].lower()
            break
    if not expected:
        raise ValueError(f"Checksum entry for '{asset_name}' not found in SHA256SUMS.txt.")
    h = hashlib.sha256()
    with file_path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1024 * 1024), b""):
            h.update(chunk)
    actual = h.hexdigest().lower()
    if actual != expected:
        raise ValueError(f"SHA-256 verification failed for {asset_name} (expected {expected[:12]}..., got {actual[:12]}...).")
    return actual


def safe_extract_zip(archive_path: Path, dest_dir: Path) -> None:
    dest_root = dest_dir.resolve()
    dest_root.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(archive_path, "r") as zf:
        for member in zf.infolist():
            target = (dest_root / member.filename).resolve()
            if dest_root != target and dest_root not in target.parents:
                raise PermissionError(f"Unsafe zip entry blocked: {member.filename}")
        zf.extractall(dest_root)


def safe_extract_tar(archive_path: Path, dest_dir: Path) -> None:
    dest_root = dest_dir.resolve()
    dest_root.mkdir(parents=True, exist_ok=True)
    with tarfile.open(archive_path, "r:*") as tf:
        for member in tf.getmembers():
            if member.issym() or member.islnk():
                continue
            target = (dest_root / member.name).resolve()
            if dest_root != target and dest_root not in target.parents:
                raise PermissionError(f"Unsafe tar entry blocked: {member.name}")
        tf.extractall(dest_root, filter="data")


def _download_file(url: str, dest: Path) -> None:
    _validate_download_url(url)
    req = urllib.request.Request(url, headers={"User-Agent": "FinVault-MailCraft-Bridge/1.0"})
    with urllib.request.urlopen(req, timeout=180) as resp:
        final_url = resp.geturl()
        _validate_download_url(final_url)
        with dest.open("wb") as fh:
            for chunk in iter(lambda: resp.read(1024 * 1024), b""):
                fh.write(chunk)


def _set_install_state(**kwargs: Any) -> None:
    with _INSTALL_LOCK:
        _INSTALL_STATE.update(kwargs)


def start_install_mailcraft(target: str = "app") -> dict[str, Any]:
    with _INSTALL_LOCK:
        if _INSTALL_STATE["status"] == "RUNNING":
            return dict(_INSTALL_STATE)
        _INSTALL_STATE.update({
            "status": "RUNNING",
            "stage": "Detecting OS & fetching official MailCraft release...",
            "assetName": "",
            "version": "",
            "installedPath": "",
            "error": None,
        })

    def _run() -> None:
        plat = detect_platform_info()
        os_key = plat["osKey"]
        release = _fetch_latest_release()
        ver = release["version"]
        tag = release["tag"]
        chosen_target = "cli" if (os_key == "macos" and target == "cli") else "app"
        asset_name = select_release_asset(os_key, plat["arch"], ver, target=chosen_target)
        assets = release.get("assets", {})
        download_url = assets.get(asset_name) or f"https://github.com/UCSLabs/mailcraft/releases/download/{tag}/{asset_name}"
        sums_url = assets.get("SHA256SUMS.txt") or f"https://github.com/UCSLabs/mailcraft/releases/download/{tag}/SHA256SUMS.txt"

        staging_dir = Path.home() / ".cache" / "finvault" / "mailcraft-install"
        staging_dir.mkdir(parents=True, exist_ok=True)
        archive_path = staging_dir / asset_name
        sums_path = staging_dir / "SHA256SUMS.txt"

        try:
            _set_install_state(stage=f"Downloading {asset_name}...", assetName=asset_name, version=ver)
            _download_file(sums_url, sums_path)
            _download_file(download_url, archive_path)

            _set_install_state(stage="Verifying SHA-256 integrity checksum...")
            verify_sha256_from_sums(archive_path, asset_name, sums_path.read_text(encoding="utf-8", errors="replace"))

            if os_key == "macos" and chosen_target == "cli":
                dest_bin_dir = Path.home() / ".local" / "bin"
                extract_dir = staging_dir / "cli-extract"
                if extract_dir.exists():
                    shutil.rmtree(extract_dir)
                safe_extract_zip(archive_path, extract_dir)
                cli_src = next(extract_dir.rglob("mailcraft-cli"), None)
                if not cli_src:
                    raise FileNotFoundError("mailcraft-cli binary not found in downloaded archive.")
                dest_bin_dir.mkdir(parents=True, exist_ok=True)
                dest_cli = dest_bin_dir / "mailcraft-cli"
                shutil.copy2(cli_src, dest_cli)
                dest_cli.chmod(dest_cli.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)
                _set_install_state(status="COMPLETED", stage="mailcraft-cli installed", installedPath=str(dest_cli))
                return

            if os_key == "macos":
                downloads_dmg = Path.home() / "Downloads" / asset_name
                shutil.move(str(archive_path), str(downloads_dmg))
                if plat["canLaunchGui"]:
                    subprocess.Popen(["open", str(downloads_dmg)])
                _set_install_state(
                    status="COMPLETED",
                    stage="DMG downloaded & verified — drag MailCraft.app into Applications to finish.",
                    installedPath=str(downloads_dmg),
                )
                return

            if os_key == "windows":
                local_app = Path(os.environ.get("LOCALAPPDATA", str(Path.home() / "AppData" / "Local")))
                install_dir = local_app / "FinVault" / "mailcraft"
                safe_extract_zip(archive_path, install_dir)
                exe = next(install_dir.rglob("mailcraft.exe"), None) or next(install_dir.rglob("MailCraft.exe"), None)
                _set_install_state(
                    status="COMPLETED",
                    stage="MailCraft installed (verified portable package).",
                    installedPath=str(exe or install_dir),
                )
                return

            # Linux tarball install into ~/.local/share/mailcraft + symlink in ~/.local/bin/mailcraft
            install_dir = Path.home() / ".local" / "share" / "mailcraft" / f"bin-{ver}"
            if install_dir.exists():
                shutil.rmtree(install_dir)
            safe_extract_tar(archive_path, install_dir)
            mc_bin = next((p for p in install_dir.rglob("mailcraft") if p.is_file()), None)
            if not mc_bin:
                raise FileNotFoundError("mailcraft executable not found inside Linux tarball.")
            mc_bin.chmod(mc_bin.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)
            bin_dir = Path.home() / ".local" / "bin"
            bin_dir.mkdir(parents=True, exist_ok=True)
            link = bin_dir / "mailcraft"
            if link.exists() or link.is_symlink():
                link.unlink()
            link.symlink_to(mc_bin)
            _set_install_state(status="COMPLETED", stage="MailCraft installed on Linux.", installedPath=str(link))
        except Exception as exc:
            _set_install_state(status="FAILED", stage="Install failed", error=str(exc))
        finally:
            try:
                if archive_path.exists():
                    archive_path.unlink()
            except OSError:
                pass

    threading.Thread(target=_run, daemon=True).start()
    return get_install_status()


def launch_mailcraft() -> dict[str, Any]:
    plat = detect_platform_info()
    bins = _find_installed_binaries(plat["osKey"])
    if not bins["installed"] or not bins["appPath"]:
        raise FileNotFoundError("MailCraft is not installed yet on this machine.")
    if not plat["canLaunchGui"]:
        raise RuntimeError(
            "Headless Linux server detected (no DISPLAY/WAYLAND_DISPLAY). MailCraft's Google/Microsoft sign-in opens a local browser window on the same machine. "
            "Run MailCraft on your Mac/Windows/Linux desktop and upload or sync the .mailcraft archive."
        )

    app_path = bins["appPath"]
    if plat["osKey"] == "macos":
        subprocess.Popen(["open", "-a", app_path], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    elif plat["osKey"] == "windows":
        flags = getattr(subprocess, "DETACHED_PROCESS", 0) | getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0)
        subprocess.Popen([app_path], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, creationflags=flags)
    else:
        subprocess.Popen([app_path], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True)

    return {"launched": True, "osLabel": plat["osLabel"], "appPath": app_path, "version": bins["version"]}

import hashlib
from pathlib import Path
import tempfile
import zipfile

from app.mailcraft_bridge import (
    _validate_download_url,
    detect_platform_info,
    safe_extract_zip,
    select_release_asset,
    verify_sha256_from_sums,
)


def test_platform_detection_and_asset_selection() -> None:
    mac = detect_platform_info("Darwin", "arm64", {})
    assert mac["osKey"] == "macos" and mac["canLaunchGui"] is True
    assert select_release_asset("macos", "arm64", "v0.19.0", "app") == "mailcraft-0.19.0-macos-universal.dmg"
    assert select_release_asset("macos", "arm64", "v0.19.0", "cli") == "mailcraft-cli-0.19.0-macos-universal.zip"

    win = detect_platform_info("Windows", "AMD64", {})
    assert win["osKey"] == "windows" and win["arch"] == "x64" and win["canLaunchGui"] is True
    assert select_release_asset("windows", "x64", "0.19.0") == "mailcraft-0.19.0-windows-x64-portable.zip"

    linux_headless = detect_platform_info("Linux", "x86_64", {})
    assert linux_headless["osKey"] == "linux" and linux_headless["isHeadless"] is True and linux_headless["canLaunchGui"] is False
    assert select_release_asset("linux", "x86_64", "0.19.0") == "mailcraft-0.19.0-linux-x86_64.tar.gz"

    linux_gui = detect_platform_info("Linux", "aarch64", {"WAYLAND_DISPLAY": "wayland-0"})
    assert linux_gui["canLaunchGui"] is True and linux_gui["isHeadless"] is False
    assert select_release_asset("linux", "arm64", "0.19.0") == "mailcraft-0.19.0-linux-aarch64.tar.gz"


def test_download_host_allowlist_and_sha256_verification() -> None:
    _validate_download_url("https://github.com/UCSLabs/mailcraft/releases/download/v0.19.0/SHA256SUMS.txt")
    for bad in ("http://github.com/a", "https://evil.example/mailcraft.tar.gz"):
        try:
            _validate_download_url(bad)
            assert False, f"Expected PermissionError for {bad}"
        except PermissionError:
            pass

    with tempfile.TemporaryDirectory() as td:
        p = Path(td) / "test.zip"
        p.write_bytes(b"hello-mailcraft")
        digest = hashlib.sha256(b"hello-mailcraft").hexdigest()
        assert verify_sha256_from_sums(p, "test.zip", f"{digest}  test.zip\n") == digest
        try:
            verify_sha256_from_sums(p, "test.zip", f"{'0'*64}  test.zip\n")
            assert False, "Expected ValueError on checksum mismatch"
        except ValueError:
            pass


def test_safe_extract_zip_blocks_zip_slip() -> None:
    with tempfile.TemporaryDirectory() as td:
        bad_zip = Path(td) / "bad.zip"
        with zipfile.ZipFile(bad_zip, "w") as zf:
            zf.writestr("../escape.txt", "nope")
        try:
            safe_extract_zip(bad_zip, Path(td) / "out")
            assert False, "Expected PermissionError for zip slip"
        except PermissionError:
            pass


if __name__ == "__main__":
    test_platform_detection_and_asset_selection()
    test_download_host_allowlist_and_sha256_verification()
    test_safe_extract_zip_blocks_zip_slip()
    print("MailCraft bridge tests PASSED")

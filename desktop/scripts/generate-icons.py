#!/usr/bin/env python3
"""Generates crisp FinVault Royal Maroon & Champagne Gold shield app icons for
macOS (.icns), Windows (.ico), Linux (.png), and Android launcher mipmaps +
adaptive icon layers using only Python's standard library.
"""
from __future__ import annotations

import math
import struct
import zlib
from pathlib import Path


def _chunk(ctype: bytes, data: bytes) -> bytes:
    crc = zlib.crc32(ctype + data) & 0xFFFFFFFF
    return struct.pack(">I", len(data)) + ctype + data + struct.pack(">I", crc)


def _encode_png(size: int, raw: bytes) -> bytes:
    ihdr = struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0)
    idat = zlib.compress(raw, level=6)
    return b"\x89PNG\r\n\x1a\n" + _chunk(b"IHDR", ihdr) + _chunk(b"IDAT", idat) + _chunk(b"IEND", b"")


def _shield_sdf(nx: float, ny: float, scale_x: float = 0.28, scale_y: float = 0.31, cy: float = 0.49) -> tuple[float, float]:
    """Approximate signed distance to a crisp classic heraldic shield."""
    sx = abs(nx - 0.5) / scale_x
    sy = (ny - cy) / scale_y  # top ~ -0.92, bottom = +1.0

    # Top edge curved gently upward at center
    top_curve = -0.92 + 0.14 * (sx ** 1.6)
    # Taper below y=0.05 smoothly to point at (0, 1.0)
    if sy <= 0.05:
        side = sx - 0.96
    else:
        t = min(1.3, (sy - 0.05) / 0.95)
        half_w = max(0.0, 0.96 * (1.0 - (t ** 1.45)))
        side = sx - half_w
    top_d = top_curve - sy
    bot_d = sy - 1.0
    d = max(side, top_d, bot_d)
    return d, sy


def _seg_dist(px: float, py: float, ax: float, ay: float, bx: float, by: float) -> float:
    vx, vy = bx - ax, by - ay
    wx, wy = px - ax, py - ay
    c1 = wx * vx + wy * vy
    if c1 <= 0.0:
        return math.hypot(px - ax, py - ay)
    c2 = vx * vx + vy * vy
    if c2 <= c1:
        return math.hypot(px - bx, py - by)
    u = c1 / c2
    return math.hypot(px - (ax + u * vx), py - (ay + u * vy))


def _mix(a: tuple[float, float, float], b: tuple[float, float, float], t: float) -> tuple[float, float, float]:
    t = max(0.0, min(1.0, t))
    return (
        a[0] * (1.0 - t) + b[0] * t,
        a[1] * (1.0 - t) + b[1] * t,
        a[2] * (1.0 - t) + b[2] * t,
    )


# Royal Maroon & Champagne Gold palette matching FinVault sidebar badge
BG_TOP = (109.0, 27.0, 48.0)     # #6D1B30 royal wine
BG_BOT = (30.0, 9.0, 18.0)       # #1E0912 velvet burgundy
GLOW_COL = (188.0, 62.0, 90.0)   # warm crimson sheen
GOLD_HI = (244.0, 214.0, 152.0)  # #F4D698 champagne highlight
GOLD_LO = (196.0, 146.0, 66.0)   # #C49242 antique gold
IVORY = (255.0, 248.0, 232.0)    # #FFF8E8 crisp mark


def _composite_shield(r: float, g: float, b: float, nx: float, ny: float, size: int, scale_mul: float = 1.0) -> tuple[float, float, float, float]:
    """Draws the champagne-gold shield + ivory checkmark over (r, g, b).
    Returns (r, g, b, foreground_alpha).
    """
    shield_d, sy = _shield_sdf(nx, ny, scale_x=0.27 * scale_mul, scale_y=0.30 * scale_mul, cy=0.50)
    fg_alpha = 0.0

    sh_alpha = max(0.0, min(1.0, 0.5 - shield_d * size * 0.16))
    if sh_alpha > 0.0:
        sr, sg, sb = _mix(GOLD_HI, GOLD_LO, (sy + 0.95) * 0.52)
        # Inner velvet fill for crisp outlined shield stroke
        inner_d = shield_d + 0.19
        in_alpha = max(0.0, min(1.0, 0.5 - inner_d * size * 0.16))
        if in_alpha > 0.0:
            fill_r, fill_g, fill_b = _mix((78.0, 18.0, 34.0), (36.0, 10.0, 20.0), (sy + 0.95) * 0.55)
            sr = sr * (1.0 - in_alpha * 0.86) + fill_r * (in_alpha * 0.86)
            sg = sg * (1.0 - in_alpha * 0.86) + fill_g * (in_alpha * 0.86)
            sb = sb * (1.0 - in_alpha * 0.86) + fill_b * (in_alpha * 0.86)
        r = r * (1.0 - sh_alpha) + sr * sh_alpha
        g = g * (1.0 - sh_alpha) + sg * sh_alpha
        b = b * (1.0 - sh_alpha) + sb * sh_alpha
        fg_alpha = max(fg_alpha, sh_alpha)

    ck_x = (nx - 0.5) / (0.28 * scale_mul)
    ck_y = (ny - 0.495) / (0.31 * scale_mul)
    d_check = min(
        _seg_dist(ck_x, ck_y, -0.34, 0.02, -0.07, 0.29),
        _seg_dist(ck_x, ck_y, -0.07, 0.29, 0.37, -0.22),
    ) - 0.105
    ck_alpha = max(0.0, min(1.0, 0.5 - d_check * size * 0.18))
    if ck_alpha > 0.0:
        r = r * (1.0 - ck_alpha) + IVORY[0] * ck_alpha
        g = g * (1.0 - ck_alpha) + IVORY[1] * ck_alpha
        b = b * (1.0 - ck_alpha) + IVORY[2] * ck_alpha
        fg_alpha = max(fg_alpha, ck_alpha)

    return r, g, b, fg_alpha


def render_png(size: int, rounded: bool = True) -> bytes:
    raw = bytearray()
    for y in range(size):
        raw.append(0)
        ny = (y + 0.5) / size
        for x in range(size):
            nx = (x + 0.5) / size

            if rounded:
                cx = abs(nx - 0.5) * 2.0
                cy = abs(ny - 0.5) * 2.0
                corner = 0.44
                qx = max(cx - (1.0 - corner), 0.0)
                qy = max(cy - (1.0 - corner), 0.0)
                bg_dist = math.hypot(qx, qy) - corner
                bg_alpha = max(0.0, min(1.0, 0.5 - bg_dist * size * 0.5))
            else:
                bg_dist = -1.0
                bg_alpha = 1.0

            if bg_alpha <= 0.0:
                raw.extend((0, 0, 0, 0))
                continue

            r, g, b = _mix(BG_TOP, BG_BOT, ny)
            rad = math.hypot(nx - 0.5, ny - 0.42)
            glow = max(0.0, 1.0 - rad * 1.9) ** 2.1 * 0.34
            r, g, b = _mix((r, g, b), GLOW_COL, glow)

            # Subtle champagne-gold inner border ring on rounded icon
            if rounded:
                edge_band = max(0.0, min(1.0, 1.0 - abs(bg_dist + 0.055) / 0.025))
                if edge_band > 0.0:
                    r, g, b = _mix((r, g, b), GOLD_HI, edge_band * 0.45)

            r, g, b, _ = _composite_shield(r, g, b, nx, ny, size, scale_mul=1.0)
            raw.extend((
                int(max(0, min(255, round(r)))),
                int(max(0, min(255, round(g)))),
                int(max(0, min(255, round(b)))),
                int(max(0, min(255, round(bg_alpha * 255)))),
            ))
    return _encode_png(size, bytes(raw))


def render_adaptive_foreground_png(size: int) -> bytes:
    """Transparent 108dp adaptive foreground keeping shield strictly inside 66dp safe zone."""
    raw = bytearray()
    for y in range(size):
        raw.append(0)
        ny = (y + 0.5) / size
        for x in range(size):
            nx = (x + 0.5) / size
            r, g, b, fg_a = _composite_shield(0.0, 0.0, 0.0, nx, ny, size, scale_mul=0.72)
            if fg_a <= 0.004:
                raw.extend((0, 0, 0, 0))
            else:
                raw.extend((
                    int(max(0, min(255, round(r / max(fg_a, 1e-4))))),
                    int(max(0, min(255, round(g / max(fg_a, 1e-4))))),
                    int(max(0, min(255, round(b / max(fg_a, 1e-4))))),
                    int(max(0, min(255, round(fg_a * 255)))),
                ))
    return _encode_png(size, bytes(raw))


def write_ico(target: Path, images: list[tuple[int, bytes]]) -> None:
    count = len(images)
    header = struct.pack("<HHH", 0, 1, count)
    offset = 6 + count * 16
    entries = bytearray()
    payload = bytearray()
    for sz, png in images:
        dim = 0 if sz >= 256 else sz
        entries.extend(struct.pack("<BBBBHHII", dim, dim, 0, 0, 1, 32, len(png), offset))
        payload.extend(png)
        offset += len(png)
    target.write_bytes(header + bytes(entries) + bytes(payload))


def write_icns(target: Path, png_by_size: dict[int, bytes]) -> None:
    entries = [
        (b"ic10", png_by_size[1024]),
        (b"ic09", png_by_size[512]),
        (b"ic14", png_by_size[512]),
        (b"ic08", png_by_size[256]),
        (b"ic13", png_by_size[256]),
        (b"ic07", png_by_size[128]),
        (b"ic12", png_by_size[64]),
        (b"ic11", png_by_size[32]),
    ]
    body = bytearray()
    for tag, data in entries:
        body.extend(tag)
        body.extend(struct.pack(">I", 8 + len(data)))
        body.extend(data)
    header = b"icns" + struct.pack(">I", 8 + len(body))
    target.write_bytes(header + bytes(body))


def main() -> None:
    repo = Path(__file__).resolve().parents[2]
    build_dir = repo / "desktop" / "build"
    build_dir.mkdir(parents=True, exist_ok=True)

    png_by_size = {sz: render_png(sz) for sz in (16, 32, 48, 64, 128, 256, 512, 1024)}
    (build_dir / "icon.png").write_bytes(png_by_size[512])
    write_ico(build_dir / "icon.ico", [(sz, png_by_size[sz]) for sz in (16, 32, 48, 64, 128, 256)])
    write_icns(build_dir / "icon.icns", png_by_size)

    res_dir = repo / "android" / "app" / "src" / "main" / "res"
    for density, px in [("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)]:
        d = res_dir / f"mipmap-{density}"
        d.mkdir(parents=True, exist_ok=True)
        icon_bytes = render_png(px, rounded=True)
        (d / "ic_launcher.png").write_bytes(icon_bytes)
        (d / "ic_launcher_round.png").write_bytes(icon_bytes)

    # Android adaptive icons (crisp squircle/circle rendering on Samsung One UI / Pixel)
    drawable_dir = res_dir / "drawable"
    drawable_dir.mkdir(parents=True, exist_ok=True)
    # Full-bleed background png (no rounded corners)
    bg_raw = bytearray()
    bg_sz = 432
    for y in range(bg_sz):
        bg_raw.append(0)
        ny = (y + 0.5) / bg_sz
        for x in range(bg_sz):
            nx = (x + 0.5) / bg_sz
            r, g, b = _mix(BG_TOP, BG_BOT, ny)
            rad = math.hypot(nx - 0.5, ny - 0.42)
            glow = max(0.0, 1.0 - rad * 1.8) ** 2.0 * 0.36
            r, g, b = _mix((r, g, b), GLOW_COL, glow)
            bg_raw.extend((int(round(r)), int(round(g)), int(round(b)), 255))
    (drawable_dir / "ic_launcher_background.png").write_bytes(_encode_png(bg_sz, bytes(bg_raw)))
    (drawable_dir / "ic_launcher_foreground.png").write_bytes(render_adaptive_foreground_png(432))

    anydpi_dir = res_dir / "mipmap-anydpi-v26"
    anydpi_dir.mkdir(parents=True, exist_ok=True)
    adaptive_xml = (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
        '    <background android:drawable="@drawable/ic_launcher_background" />\n'
        '    <foreground android:drawable="@drawable/ic_launcher_foreground" />\n'
        '    <monochrome android:drawable="@drawable/ic_launcher_foreground" />\n'
        '</adaptive-icon>\n'
    )
    (anydpi_dir / "ic_launcher.xml").write_text(adaptive_xml, encoding="utf-8")
    (anydpi_dir / "ic_launcher_round.xml").write_text(adaptive_xml, encoding="utf-8")

    print("Generated Royal Maroon & Gold FinVault icons for macOS, Windows, Linux, and Android (including adaptive).")


if __name__ == "__main__":
    main()

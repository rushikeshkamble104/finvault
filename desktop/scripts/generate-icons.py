#!/usr/bin/env python3
"""Generates crisp FinVault emerald-shield app icons for macOS (.icns), Windows (.ico),
Linux (.png), and Android launcher mipmaps using only Python's standard library.
"""
from __future__ import annotations

import math
import shutil
import struct
import subprocess
import tempfile
import zlib
from pathlib import Path


def _chunk(ctype: bytes, data: bytes) -> bytes:
    crc = zlib.crc32(ctype + data) & 0xFFFFFFFF
    return struct.pack(">I", len(data)) + ctype + data + struct.pack(">I", crc)


def render_png(size: int) -> bytes:
    # Render at 2x? No, analytic anti-aliased SDF directly gives razor-sharp edges at any size!
    raw = bytearray()
    bg_top = (15, 23, 42)     # slate-900
    bg_bot = (2, 6, 23)       # slate-950
    em_top = (52, 211, 153)   # emerald-400
    em_bot = (5, 150, 105)    # emerald-600
    glow_col = (16, 185, 129) # emerald-500

    for y in range(size):
        raw.append(0)  # filter type None
        ny = (y + 0.5) / size
        for x in range(size):
            nx = (x + 0.5) / size

            # Rounded squircle background mask
            cx = abs(nx - 0.5) * 2.0
            cy = abs(ny - 0.5) * 2.0
            corner = 0.44
            qx = max(cx - (1.0 - corner), 0.0)
            qy = max(cy - (1.0 - corner), 0.0)
            bg_dist = math.hypot(qx, qy) - corner
            bg_alpha = max(0.0, min(1.0, 0.5 - bg_dist * size * 0.5))

            if bg_alpha <= 0.0:
                raw.extend((0, 0, 0, 0))
                continue

            # Subtle vertical slate gradient + soft center emerald glow
            r = bg_top[0] * (1.0 - ny) + bg_bot[0] * ny
            g = bg_top[1] * (1.0 - ny) + bg_bot[1] * ny
            b = bg_top[2] * (1.0 - ny) + bg_bot[2] * ny

            rad = math.hypot(nx - 0.5, ny - 0.48)
            glow = max(0.0, 1.0 - rad * 2.0) ** 2.2 * 0.24
            r = r * (1.0 - glow) + glow_col[0] * glow
            g = g * (1.0 - glow) + glow_col[1] * glow
            b = b * (1.0 - glow) + glow_col[2] * glow

            # Thin inner border highlight
            border_band = max(0.0, 1.0 - abs(bg_dist + 0.035) * 48.0) * 0.22
            r += (148 - r) * border_band
            g += (163 - g) * border_band
            b += (184 - b) * border_band

            # Shield outline + body (normalized coordinates, continuous across rows)
            sx = (nx - 0.5) / 0.30
            sy = (ny - 0.49) / 0.33
            top_edge = -0.96 + 0.16 * abs(sx)
            if sy < 0.08:
                width = 0.94 - 0.03 * max(0.0, (sy + 0.68) / 0.76)
                shield_d = max(abs(sx) - width, top_edge - sy)
            else:
                t = max(0.0, min(1.0, (sy - 0.08) / 0.92))
                width = 0.91 * (1.0 - t ** 1.65)
                shield_d = max(abs(sx) - width, sy - 1.00)

            sh_alpha = max(0.0, min(1.0, 0.5 - shield_d * size * 0.16))
            if sh_alpha > 0.0:
                t_col = max(0.0, min(1.0, (sy + 1.0) * 0.5))
                sr = em_top[0] * (1.0 - t_col) + em_bot[0] * t_col
                sg = em_top[1] * (1.0 - t_col) + em_bot[1] * t_col
                sb = em_top[2] * (1.0 - t_col) + em_bot[2] * t_col

                # Hollow inner shield for crisp modern stroke look
                inner_d = shield_d + 0.21
                in_alpha = max(0.0, min(1.0, 0.5 - inner_d * size * 0.16))
                if in_alpha > 0.0:
                    sr = sr * (1.0 - in_alpha * 0.80) + bg_top[0] * (in_alpha * 0.80)
                    sg = sg * (1.0 - in_alpha * 0.80) + bg_top[1] * (in_alpha * 0.80)
                    sb = sb * (1.0 - in_alpha * 0.80) + bg_top[2] * (in_alpha * 0.80)

                r = r * (1.0 - sh_alpha) + sr * sh_alpha
                g = g * (1.0 - sh_alpha) + sg * sh_alpha
                b = b * (1.0 - sh_alpha) + sb * sh_alpha

            # Crisp checkmark inside shield: (-0.36, 0.02) -> (-0.08, 0.30) -> (0.40, -0.22)
            def seg_dist(px, py, ax, ay, bx, by):
                vx, vy = bx - ax, by - ay
                wx, wy = px - ax, py - ay
                c1 = wx * vx + wy * vy
                if c1 <= 0:
                    return math.hypot(px - ax, py - ay)
                c2 = vx * vx + vy * vy
                if c2 <= c1:
                    return math.hypot(px - bx, py - by)
                u = c1 / c2
                return math.hypot(px - (ax + u * vx), py - (ay + u * vy))

            ck_x = (nx - 0.5) / 0.30
            ck_y = (ny - 0.49) / 0.33
            d_check = min(
                seg_dist(ck_x, ck_y, -0.36, 0.02, -0.07, 0.31),
                seg_dist(ck_x, ck_y, -0.07, 0.31, 0.40, -0.24),
            ) - 0.115
            ck_alpha = max(0.0, min(1.0, 0.5 - d_check * size * 0.18))
            if ck_alpha > 0.0:
                r = r * (1.0 - ck_alpha) + 236 * ck_alpha
                g = g * (1.0 - ck_alpha) + 253 * ck_alpha
                b = b * (1.0 - ck_alpha) + 245 * ck_alpha

            raw.extend((
                int(max(0, min(255, round(r)))),
                int(max(0, min(255, round(g)))),
                int(max(0, min(255, round(b)))),
                int(max(0, min(255, round(bg_alpha * 255)))),
            ))

    ihdr = struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0)
    idat = zlib.compress(bytes(raw), level=6)
    return b"\x89PNG\r\n\x1a\n" + _chunk(b"IHDR", ihdr) + _chunk(b"IDAT", idat) + _chunk(b"IEND", b"")


def write_ico(target: Path, images: list[tuple[int, bytes]]) -> None:
    count = len(images)
    header = struct.pack("<HHH", 0, 1, count)
    offset = 6 + 16 * count
    entries = bytearray()
    payload = bytearray()
    for sz, png in images:
        dim = 0 if sz >= 256 else sz
        entries.extend(struct.pack("<BBBBHHII", dim, dim, 0, 0, 1, 32, len(png), offset))
        payload.extend(png)
        offset += len(png)
    target.write_bytes(header + bytes(entries) + bytes(payload))


def write_icns(target: Path, png_by_size: dict[int, bytes]) -> None:
    """Writes a cross-platform macOS ICNS container embedding PNG representations."""
    # Standard Apple PNG OSType tags: ic10=1024, ic09=512, ic14=512(256@2x), ic08=256, ic13=256(128@2x), ic07=128, ic12=64, ic11=32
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
    write_ico(
        build_dir / "icon.ico",
        [(sz, png_by_size[sz]) for sz in (16, 32, 48, 64, 128, 256)],
    )
    write_icns(build_dir / "icon.icns", png_by_size)

    # Also write Android mipmap PNGs
    res_dir = repo / "android" / "app" / "src" / "main" / "res"
    for density, px in [("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)]:
        d = res_dir / f"mipmap-{density}"
        d.mkdir(parents=True, exist_ok=True)
        (d / "ic_launcher.png").write_bytes(render_png(px))
        (d / "ic_launcher_round.png").write_bytes(render_png(px))

    print("Generated FinVault icons for macOS (.icns), Windows (.ico), Linux (.png), and Android mipmaps.")


if __name__ == "__main__":
    main()

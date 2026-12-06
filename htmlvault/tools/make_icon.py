#!/usr/bin/env python3
"""Generates the launcher icon (no PIL, no network - just zlib and struct).

Run:  python3 tools/make_icon.py [out.png]
"""

import math
import struct
import sys
import zlib

SIZE = 192
RADIUS = 42.0

ACCENT = (110, 231, 210)
BG_TOP = (26, 27, 34)
BG_BOTTOM = (12, 12, 16)


def write_png(path, size, pixels):
    def chunk(kind, data):
        body = kind + data
        return (struct.pack(">I", len(data)) + body
                + struct.pack(">I", zlib.crc32(body) & 0xFFFFFFFF))

    raw = bytearray()
    for y in range(size):
        raw.append(0)  # filter: none
        raw += pixels[y * size * 4:(y + 1) * size * 4]
    png = (b"\x89PNG\r\n\x1a\n"
           + chunk(b"IHDR", struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0))
           + chunk(b"IDAT", zlib.compress(bytes(raw), 9))
           + chunk(b"IEND", b""))
    with open(path, "wb") as fh:
        fh.write(png)


def rounded_rect_alpha(x, y, size, radius):
    """Coverage of a rounded square, 0.0 .. 1.0 (1 pixel of antialiasing)."""
    lo, hi = radius, size - radius
    cx = min(max(x + 0.5, lo), hi)
    cy = min(max(y + 0.5, lo), hi)
    d = math.hypot(x + 0.5 - cx, y + 0.5 - cy)
    if (lo <= x + 0.5 <= hi) or (lo <= y + 0.5 <= hi):
        d = 0.0
    return max(0.0, min(1.0, radius + 0.5 - d))


def build():
    size = SIZE
    buf = bytearray(size * size * 4)
    cx, cy = size / 2.0, size / 2.0

    for y in range(size):
        for x in range(size):
            t = y / float(size - 1)
            bg = tuple(int(BG_TOP[i] + (BG_BOTTOM[i] - BG_TOP[i]) * t) for i in range(3))
            color = bg
            alpha = rounded_rect_alpha(x, y, size, RADIUS)
            if alpha <= 0.0:
                continue

            px, py = x + 0.5, y + 0.5

            # --- lock shackle: upper half of a ring -----------------------
            d = math.hypot(px - cx, py - (cy - 4))
            shackle = 0.0
            if py < cy - 2:
                shackle = max(0.0, min(1.0, 11.5 - abs(d - 30.0)))

            # --- lock body: rounded rectangle -----------------------------
            body = 0.0
            bx0, by0, bx1, by1 = cx - 44, cy + 2, cx + 44, cy + 62
            if bx0 <= px <= bx1 and by0 <= py <= by1:
                inx = min(px - bx0, bx1 - px)
                iny = min(py - by0, by1 - py)
                body = max(0.0, min(1.0, min(inx, iny) + 0.5 - 0.0))
                corner = 12.0
                if inx < corner and iny < corner:
                    ccx = bx0 + corner if px < cx else bx1 - corner
                    ccy = by1 - corner
                    body = max(0.0, min(1.0, corner + 0.5 - math.hypot(px - ccx, py - ccy)))

            # --- keyhole: circle + stem, punched out of the body ----------
            hole = 0.0
            hd = math.hypot(px - cx, py - (cy + 26))
            if hd < 11.0:
                hole = 1.0
            elif abs(px - cx) < 5.0 and cy + 30 < py < cy + 50:
                hole = 1.0

            glyph = max(shackle, body * (1.0 - hole))
            if glyph > 0.0:
                mix = min(1.0, glyph)
                color = tuple(int(bg[i] * (1 - mix) + ACCENT[i] * mix) for i in range(3))

            # --- soft accent glow behind the glyph ------------------------
            glow = math.exp(-math.hypot(px - cx, py - cy) / 52.0) * 0.30
            color = tuple(min(255, int(c + (ACCENT[i] - c) * glow)) for i, c in enumerate(color))

            off = (y * size + x) * 4
            buf[off + 0] = color[0]
            buf[off + 1] = color[1]
            buf[off + 2] = color[2]
            buf[off + 3] = int(round(255 * alpha))

    return bytes(buf)


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else "app/src/main/res/drawable/ic_launcher.png"
    write_png(out, SIZE, build())
    print(f"make_icon.py: wrote {out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

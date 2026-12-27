#!/usr/bin/env python3
"""The parity corpus's own pictures (MIT): drawn here, pixel by pixel, so they come from no one's media or photos.

  python3 tools/vitro-parity/fixture_images.py     # writes engines/engine-vitro/src/test/parity/fixtures/images/*.png and plan.svg

  python3 tools/vitro-parity/fixture_images.py photos   # writes its photo-*.jpg, which need Pillow: photos stored turned, with an EXIF orientation
  python3 tools/vitro-parity/fixture_images.py large    # writes photo-large.jpg, with Pillow too

Touches: only those files. The fake HA serves them at /local/vitro-harness-fixtures/images/ (a fixture's
entity_picture), and Vitro's fixture server hands them over from the same folder.
"""
import math
import os
import struct
import zlib

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "..", "..", "engines", "engine-vitro", "src", "test", "parity", "fixtures", "images")


def png(w, h, pixel):
    """An 8-bit RGB PNG of w x h, pixel(u, v) -> (r, g, b) with u, v in [0, 1)."""
    rows = b"".join(b"\0" + bytes(c for x in range(w) for c in pixel((x + 0.5) / w, (y + 0.5) / h)) for y in range(h))

    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(rows, 9)) + chunk(b"IEND", b""))


def mix(a, b, f):
    f = max(0.0, min(1.0, f))
    return tuple(round(x + (y - x) * f) for x, y in zip(a, b))


def album(u, v):
    """Album art: a dusk gradient, a sun and three ridges."""
    sky = mix((38, 30, 92), (247, 135, 84), v * 1.1)
    d = math.hypot(u - 0.5, v - 0.55)
    if d < 0.18:
        sky = mix((255, 214, 120), sky, (d / 0.18) ** 6)
    for k, (base, amp, col) in enumerate(((0.70, 0.06, (64, 44, 110)), (0.80, 0.05, (44, 30, 82)), (0.90, 0.04, (24, 18, 52)))):
        if v > base + amp * math.sin(u * math.pi * (2 + k) + k):
            sky = col
    return sky


def person(u, v):
    """A person's picture: a plain silhouette on a teal disc's colour."""
    bg = mix((20, 140, 150), (12, 96, 120), v)
    head = math.hypot(u - 0.5, (v - 0.40) * 1.05) < 0.17
    body = v > 0.66 and math.hypot((u - 0.5) * 0.9, v - 1.02) < 0.40
    return (236, 240, 241) if head or body else bg


def camera(u, v):
    """A camera's still, 16:9: a driveway at dusk, a garage door and a lamp, seen from above the door."""
    if v < 0.42:
        px = mix((52, 64, 110), (150, 120, 140), v / 0.42)
    else:
        px = mix((70, 74, 80), (40, 42, 48), (v - 0.42) / 0.58)
        # The driveway narrows towards the house.
        half = 0.12 + (v - 0.42) * 0.55
        if abs(u - 0.5) < half:
            px = mix((112, 110, 104), (86, 84, 80), (v - 0.42) / 0.58)
    if 0.30 < u < 0.70 and 0.18 < v < 0.42:
        px = (196, 188, 172) if int((v - 0.18) / 0.04) % 2 == 0 else (178, 170, 156)
    d = math.hypot(u - 0.80, (v - 0.22) * 1.78)
    if d < 0.05:
        px = mix((255, 226, 150), px, (d / 0.05) ** 3)
    return px


def brand(u, v, dark=False):
    """The made-up Daylight integration: sunrise over two hills."""
    if v > 0.70 - 0.24 * abs(u - 0.42):
        return (56, 192, 165) if dark else (10, 104, 115)
    if math.hypot(u - 0.53, v - 0.52) < 0.27:
        return (255, 192, 75) if dark else (224, 87, 36)
    return (33, 43, 72) if dark else (209, 239, 250)


def banner(u, v):
    """A banner, 15:1: a dawn gradient with a row of hills, far wider than tall (#1740's natural-aspect picture)."""
    px = mix((40, 70, 140), (250, 170, 90), u)
    if v > 0.62 + 0.18 * math.sin(u * math.pi * 9):
        px = mix((30, 60, 50), (60, 96, 70), v)
    return px


# A floor plan by URL (#1783): HA's img draws any SVG, which Vitro sends to HA's frontend. Shapes only, no text.
PLAN_SVG = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 320 160" width="320" height="160">
  <rect width="320" height="160" fill="#f4efe6"/>
  <g fill="none" stroke="#3b4252" stroke-width="4">
    <rect x="12" y="12" width="296" height="136"/>
    <path d="M140 12 V96 M140 120 V148 M140 80 H308 M220 80 V148"/>
  </g>
  <rect x="16" y="16" width="120" height="128" fill="#a3be8c" fill-opacity="0.45"/>
  <rect x="144" y="16" width="160" height="60" fill="#88c0d0" fill-opacity="0.45"/>
  <rect x="144" y="84" width="72" height="60" fill="#ebcb8b" fill-opacity="0.55"/>
  <rect x="224" y="84" width="80" height="60" fill="#b48ead" fill-opacity="0.45"/>
  <circle cx="76" cy="80" r="14" fill="#d08770"/>
</svg>
"""


def photos():
    """A house at the right under a sun at the top left, stored turned as a phone does (EXIF orientation 6 and 3)."""
    import io
    from PIL import Image, ImageDraw

    def scene(w, h):
        im = Image.new("RGB", (w, h))
        d = ImageDraw.Draw(im)
        for y in range(h):
            f = y / h
            d.line([(0, y), (w, y)], fill=(int(70 + 90 * f), int(130 + 80 * f), 225) if f < 0.62 else (60, int(150 - 60 * (f - 0.62)), 70))
        r = min(w, h) // 7
        d.ellipse([w // 5 - r, h // 5 - r, w // 5 + r, h // 5 + r], fill=(255, 214, 90))
        x, y, s = int(w * 0.62), int(h * 0.44), int(min(w, h) * 0.26)
        d.rectangle([x, y, x + s, y + s], fill=(196, 60, 52))
        d.polygon([(x - s // 6, y), (x + s // 2, y - s // 2), (x + s + s // 6, y)], fill=(90, 48, 40))
        d.rectangle([x + s // 3, y + s // 2, x + s // 3 + s // 4, y + s], fill=(250, 236, 200))
        return im

    for name, shown, orientation, turn in (("photo-turned", scene(600, 800), 6, Image.Transpose.ROTATE_90),
                                           ("photo-upside-down", scene(800, 600), 3, Image.Transpose.ROTATE_180)):
        exif = Image.Exif()
        exif[274] = orientation
        out = io.BytesIO()
        shown.transpose(turn).save(out, "JPEG", quality=88, exif=exif.tobytes())
        with open(os.path.join(OUT, name + ".jpg"), "wb") as f:
            f.write(out.getvalue())


def large():
    """1920 x 1080, as large as a camera's or a wallpaper: thin lines, which are lost at a third of the size (#4153)."""
    import math
    from PIL import Image, ImageDraw

    w, h = 1920, 1080
    im = Image.new("RGB", (w, h))
    d = ImageDraw.Draw(im)
    for y in range(h):
        d.line([(0, y), (w, y)], fill=(40 + 90 * y // h, 90 + 60 * y // h, 150 - 60 * y // h))
    ridge = [(x, int(760 + 70 * math.sin(x / 210) + 30 * math.sin(x / 57))) for x in range(0, w + 1, 8)]
    d.polygon([(0, 820)] + ridge + [(w, h), (0, h)], fill=(44, 92, 60))
    d.rectangle((620, 430, 1300, 860), fill=(214, 196, 164))
    d.polygon([(580, 430), (960, 210), (1340, 430)], fill=(150, 62, 48))
    for x in range(620, 1300, 12):
        d.line((x, 430, x, 860), fill=(186, 166, 134), width=2)
    for x in range(680, 1280, 150):
        d.rectangle((x, 520, x + 90, 640), fill=(60, 80, 110))
        for k in range(1, 6):
            d.line((x + k * 15, 520, x + k * 15, 640), fill=(230, 230, 230), width=2)
            d.line((x, 520 + k * 20, x + 90, 520 + k * 20), fill=(230, 230, 230), width=2)
    for degrees in range(0, 360, 6):
        a = math.radians(degrees)
        d.line((1620, 220, 1620 + int(150 * math.cos(a)), 220 + int(150 * math.sin(a))), fill=(250, 226, 120), width=2)
    for x in range(0, w, 24):
        d.line((x, 1000, x + 12, 1040), fill=(230, 230, 210), width=2)
    im.save(os.path.join(OUT, "photo-large.jpg"), quality=82, optimize=True)


def main():
    os.makedirs(OUT, exist_ok=True)
    for name, (w, h, fn) in {"album.png": (300, 300, album), "person.png": (160, 160, person), "camera.png": (480, 270, camera), "banner.png": (960, 64, banner),
                             "brand.png": (64, 64, brand), "brand-dark.png": (64, 64, lambda u, v: brand(u, v, True))}.items():
        with open(os.path.join(OUT, name), "wb") as f:
            f.write(png(w, h, fn))
        print(os.path.relpath(os.path.join(OUT, name)))
    with open(os.path.join(OUT, "plan.svg"), "w") as f:
        f.write(PLAN_SVG)
    print(os.path.relpath(os.path.join(OUT, "plan.svg")))


if __name__ == "__main__":
    import sys
    {"photos": photos, "large": large}.get("".join(sys.argv[1:]), main)()

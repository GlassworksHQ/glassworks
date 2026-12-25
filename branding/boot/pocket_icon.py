"""Glassworks Pocket's icon (#1878): a plate standing in a pocket. For the generic app, whose other mode Pocket is.

Writes into frames/generic-android/android/src/main/res/:
  mipmap-anydpi-v26/ic_launcher_pocket.xml          the adaptive icon: the brand's night, and the layers below
  drawable-v26/ic_launcher_pocket_foreground.xml    the plate and the pocket
  drawable-v26/ic_launcher_pocket_monochrome.xml    both in one color, for Android 13's themed icons
  drawable/pocket_splash.xml                        the same drawing for Android 12's launch splash
  mipmap-*dpi/ic_launcher_pocket.png                the icon in one piece, for launchers that can't use the adaptive one
                                                    (only with --png: needs rsvg-convert)

The drawing is one list of shapes (shapes()), in a box of 120 units like the brand's mark. The app draws the same ones as
its loading screen's first frame (core/.../ui/PlateStack.kt for the plate, core/.../pocket/PocketMark.kt for the pocket),
so nothing jumps when the splash goes: change them together. PocketSplashTest compares the two.
The plate shines through the pocket's glass, blurred. A VectorDrawable has no blur, so the blurred plate is its light with
the pocket's own color laid over it, thicker towards the plate's sides and its lower end, the way a blur falls off.

test/test_pocket_icon.py fails while the vectors are stale. Standard library only.

  python3 branding/boot/pocket_icon.py          # the vectors
  python3 branding/boot/pocket_icon.py --png    # and the PNGs
"""
import math
import os
import re
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import app_icon  # noqa: E402
from app_icon import ADAPTIVE, PNGS, RES, SHOWN, fmt, vector  # noqa: E402

SKY, INDIGO, VIOLET = "#38bdf8", "#818cf8", "#a78bfa"
GLASS, POCKET = "#12131a", "#14161e"
INK = "#f4f4f5"

# x, y, width, height and corner radius of the plate as it stands in the pocket, and the pocket's edge.
PLATE = (35.0, 12.0, 50.0, 74.0, 11.0)
EDGE = "M29,58Q60,70 91,58Q97,56 97,64L97,82Q97,108 71,108L49,108Q23,108 23,82L23,64Q23,56 29,58Z"
EDGE_BOX = (23.0, 57.4, 97.0, 108.0)
EDGE_WIDTH = 4.5
RIM = 1.8 * 74 / 60  # PlateStack's rim, which grows with the plate: 60 units high as it lies in the stack
BLUR = 4.5

# The icon's 120 units over the part of it a launcher shows, a little larger than the stack's: it's a slimmer drawing.
ICON_SCALE = SHOWN * 0.683 / 120
# Android's splash icon is 288 dp, of which a circle of 192 dp shows. A unit is 1.5 dp there and on the loading screen.
SPLASH_DP, SPLASH_UNIT_DP = 288.0, 1.5

HEADER = '<?xml version="1.0" encoding="utf-8"?>\n<!-- Made by branding/boot/pocket_icon.py; don\'t edit. -->\n'


def over(under, color, opacity):
    """`color` at `opacity` over `under`, as one opaque color (halves round up, as in PlateStack.over)."""
    a, b = (([int(c[i:i + 2], 16) for i in (1, 3, 5)]) for c in (under, color))
    return "#" + "".join("%02x" % int(y * opacity + x * (1 - opacity) + 0.5) for x, y in zip(a, b))


def rounded(x, y, w, h, r):
    k = r * 0.4477
    p = [(x + r, y), (x + w - r, y), (x + w - k, y), (x + w, y + k), (x + w, y + r), (x + w, y + h - r), (x + w, y + h - k),
         (x + w - k, y + h), (x + w - r, y + h), (x + r, y + h), (x + k, y + h), (x, y + h - k), (x, y + h - r), (x, y + r),
         (x, y + k), (x + k, y)]
    s = [f"{fmt(a)},{fmt(b)}" for a, b in p]
    return (f"M{s[0]}L{s[1]}C{s[2]} {s[3]} {s[4]}L{s[5]}C{s[6]} {s[7]} {s[8]}L{s[9]}C{s[10]} {s[11]} {s[12]}L{s[13]}"
            f"C{s[14]} {s[15]} {s[0]}Z")


def linear(x1, y1, x2, y2, stops):
    return {"kind": "linear", "at": (x1, y1, x2, y2), "stops": stops}


def across_plate(stops):
    """From the plate's one corner to the opposite one, as SVG stretches a gradient over a box."""
    x, y, w, h, _ = PLATE
    gx, gy = 0.5 / w, 0.5 / h
    n = gx * gx + gy * gy
    return linear(x, y, x + gx / n, y + gy / n, stops)


def tail(z):
    """How much of a blurred edge has gone by, z blur radii past it."""
    return 0.5 * (1 + math.erf(z / math.sqrt(2)))


def shapes():
    """(path, paint, stroke width or None), from the back to the front."""
    x, y, w, h, r = PLATE
    plate = rounded(*PLATE)
    lit = [(0, over(GLASS, SKY, 0.95), 1), (0.55, over(GLASS, INDIGO, 0.95), 1), (1, over(GLASS, VIOLET, 0.95), 1)]
    glow = [(0, over(POCKET, SKY, 0.75), 1), (0.55, over(POCKET, INDIGO, 0.75), 1), (1, over(POCKET, VIOLET, 0.75), 1)]
    i = RIM / 2
    steps = [s / 2 for s in range(-6, 7)]  # three blur radii to each side
    left, right = x - 3 * BLUR, x + w + 3 * BLUR
    sides = [((x + z * BLUR - left) / (right - left), POCKET, 1 - tail(z)) for z in steps]
    sides += [((x + w + z * BLUR - left) / (right - left), POCKET, tail(z)) for z in steps]
    end = [((z + 3) / 6, POCKET, tail(z)) for z in steps]
    _, top, _, bottom = EDGE_BOX
    return [
        (plate, across_plate(lit), None),
        (plate, {"kind": "radial", "box": (x, y, w, h), "at": (0.3, 0.15, 0.6), "stops": [(0, "#ffffff", 0.45), (1, "#ffffff", 0)]}, None),
        (rounded(x + i, y + i, w - RIM, h - RIM, r - i),
         linear(x, y, x, y + h, [(0, "#ffffff", 1), (0.5, "#e0f2fe", 0.35), (1, "#c4b5fd", 0.6)]), RIM),
        (EDGE, across_plate(glow), None),
        (EDGE, linear(left, 0, right, 0, sides), None),
        (EDGE, linear(0, y + h - 3 * BLUR, 0, y + h + 3 * BLUR, end), None),
        (EDGE, linear(0, top, 0, bottom, [(0, "#ffffff", 0.16), (0.6, "#ffffff", 0.02), (1, "#ffffff", 0.02)]), None),
        (EDGE, linear(0, top, 0, bottom, [(0, "#ffffff", 1), (1, INK, 0.5)]), EDGE_WIDTH),
    ]


def drawable(size_dp, viewport, scale, body, aapt):
    """The 120 units in the middle of a square drawable, `scale` of its viewport to a unit."""
    move = (viewport - 120 * scale) / 2
    group = (f'    <group\n        android:translateX="{fmt(move)}"\n        android:translateY="{fmt(move)}"\n'
             f'        android:scaleX="{scale:.6g}"\n        android:scaleY="{scale:.6g}">\n{body}    </group>\n')
    return HEADER + vector(size_dp, viewport, group, aapt=aapt)


def color_vectors():
    out = []
    for path, paint, width in shapes():
        what = "strokeColor" if width else "fillColor"
        attrs = [f'android:pathData="{path}"'] + ([f'android:strokeWidth="{fmt(width)}"', 'android:strokeLineJoin="round"'] if width else [])
        if paint["kind"] == "linear":
            at = [(k, fmt(v)) for k, v in zip(("startX", "startY", "endX", "endY"), paint["at"])]
        else:
            # An ellipse: a circle in the plate's own box of 1 by 1, which the group stretches.
            x, y, w, h = paint["box"]
            attrs = [f'android:pathData="{rounded_in_box(PLATE)}"']
            at = [("centerX", fmt(paint["at"][0])), ("centerY", fmt(paint["at"][1])), ("gradientRadius", fmt(paint["at"][2]))]
        text = ("        <path\n            " + "\n            ".join(attrs) + f'>\n            <aapt:attr name="android:{what}">\n'
                + app_icon.gradient_xml(paint["kind"], at, paint["stops"], 12) + "            </aapt:attr>\n        </path>\n")
        if paint["kind"] == "radial":
            text = (f'        <group\n            android:translateX="{fmt(x)}"\n            android:translateY="{fmt(y)}"\n'
                    f'            android:scaleX="{fmt(w)}"\n            android:scaleY="{fmt(h)}">\n{text}        </group>\n')
        out.append(text)
    return "".join(out)


def rounded_in_box(plate):
    """The plate's path in its own box of 1 by 1."""
    x, y, w, h, _ = plate
    def unit(m):
        return f"{(float(m.group(1)) - x) / w:.4f},{(float(m.group(2)) - y) / h:.4f}"
    return re.sub(r"(-?[\d.]+),(-?[\d.]+)", unit, rounded(*plate))


def mono_vectors():
    """The plate down to the pocket's edge with a gap between them, and the pocket's outline."""
    return ('        <group>\n            <clip-path android:pathData="M0,0H120V54Q60,78 0,54Z" />\n'
            f'            <path\n                android:pathData="{rounded(*PLATE)}"\n                android:fillColor="#FFFFFFFF" />\n        </group>\n'
            f'        <path\n            android:pathData="{EDGE}"\n            android:strokeColor="#FFFFFFFF"\n            android:strokeWidth="6"\n'
            '            android:strokeLineJoin="round" />\n')


ADAPTIVE_XML = """<!-- Glassworks Pocket's launcher icon: a plate standing in a pocket, on the same night as the wall panel's icon. -->
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/ic_launcher_background" />
    <foreground android:drawable="@drawable/ic_launcher_pocket_foreground" />
    <monochrome android:drawable="@drawable/ic_launcher_pocket_monochrome" />
</adaptive-icon>
"""


def outputs():
    """{path under res/: text} for every vector this writes."""
    color = color_vectors()
    units = SPLASH_DP / SPLASH_UNIT_DP
    return {
        "mipmap-anydpi-v26/ic_launcher_pocket.xml": HEADER + ADAPTIVE_XML,
        "drawable-v26/ic_launcher_pocket_foreground.xml": drawable(ADAPTIVE, ADAPTIVE, ICON_SCALE, color, aapt=True),
        "drawable-v26/ic_launcher_pocket_monochrome.xml": drawable(ADAPTIVE, ADAPTIVE, ICON_SCALE, mono_vectors(), aapt=False),
        "drawable/pocket_splash.xml": drawable(SPLASH_DP, units, 1.0, color, aapt=True),
    }


def svg():
    """The whole icon, on app-icon.svg's night."""
    with open(os.path.join(app_icon.BRAND, "app-icon.svg"), encoding="utf-8") as f:
        icon = f.read()
    defs, body = [], []
    for i, (path, paint, width) in enumerate(shapes()):
        stops = "".join(f'<stop offset="{o:.4f}" stop-color="{c}" stop-opacity="{a:.4f}"/>' for o, c, a in paint["stops"])
        if paint["kind"] == "linear":
            x1, y1, x2, y2 = paint["at"]
            defs.append(f'<linearGradient id="p{i}" gradientUnits="userSpaceOnUse" x1="{x1}" y1="{y1}" x2="{x2}" y2="{y2}">{stops}</linearGradient>')
        else:
            cx, cy, r = paint["at"]
            defs.append(f'<radialGradient id="p{i}" cx="{cx}" cy="{cy}" r="{r}">{stops}</radialGradient>')
        look = f'fill="none" stroke="url(#p{i})" stroke-width="{width}" stroke-linejoin="round"' if width else f'fill="url(#p{i})"'
        body.append(f'<path d="{path}" {look}/>')
    side = 512.0
    scale = ICON_SCALE * side / SHOWN
    move = (side - 120 * scale) / 2
    mark = f'<g transform="translate({move:.3f} {move:.3f}) scale({scale:.5f})">{"".join(body)}</g></svg>'
    start = icon.index("<g transform=")
    return icon[:start].replace("</defs>", "".join(defs) + "</defs>") + mark


def write_pngs():
    text = svg().encode()
    for density, px in PNGS.items():
        out = os.path.join(RES, f"mipmap-{density}", "ic_launcher_pocket.png")
        subprocess.run(["rsvg-convert", "-w", str(px), "-h", str(px), "-o", out], input=text, check=True)


def main(argv):
    for rel, text in outputs().items():
        path = os.path.join(RES, rel)
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "w", encoding="utf-8") as f:
            f.write(text)
    if "--png" in argv:
        write_pngs()


if __name__ == "__main__":
    main(sys.argv[1:])

#!/usr/bin/env python3
"""The device run's text weight check, replayed one text at a time, with where each side draws the glyphs (MIT).

For one screen of a device parity run (a `b…` folder of `device.sh --out <dir>`: web.png, vitro.png and both dumps),
pairs the texts of [case] at [width] that match [regex] between HA's render and Vitro's as the comparison pairs them
(the same visible string, in order), and prints for each pair what `ParityGates.inkProfile` measures: the ink mass, the
ink's first and last columns in the box, and the weight ratio (mass per ink column, the gate's), then the ink centroid's
x on each side less the text's own x (HA's unrounded, from its range rect). A Vitro centroid off HA's by a fraction of a
px is text drawn on a whole px where GeckoView draws it at a fractional x; with `cols` the per-column ink is printed
too. Used for the calendar's "+1" at 150 px (vitro-device-parity.md, "The calendar's grid on GeckoView's lines").

Touches: nothing but its inputs. Read-only, no device, no network. Needs Pillow.

    python3 -I tools/vitro-parity/debug/text_weight.py <out>/b001 s-calendar-base 150 '\\+\\d+' [cols]
"""
import json
import math
import re
import sys

from PIL import Image

D, case, width = sys.argv[1], sys.argv[2], int(sys.argv[3])
rx = re.compile(sys.argv[4] if len(sys.argv) > 4 else r'\+\d+')
cols_too = len(sys.argv) > 5
B = json.load(open(f"{D}/batch.json"))["sections"]
W = json.load(open(f"{D}/web.json"))["dump"]
V = json.load(open(f"{D}/vitro.json"))["dump"]
wi = Image.open(f"{D}/web.png").convert("RGB")
vi = Image.open(f"{D}/vitro.png").convert("RGB")
dpr = W.get('dpr', 1.5)

# ParityGates' constants.
INK_CUT, INK_DIRECTION, INK_OVER = 0.15, 0.85, 1.5


def luma(p):
    return p[0] * 0.299 + p[1] * 0.587 + p[2] * 0.114


def background(px):
    c = {}
    for p in px:
        e = c.setdefault((p[0] >> 4, p[1] >> 4, p[2] >> 4), [0, 0, 0, 0])
        e[0] += 1; e[1] += p[0]; e[2] += p[1]; e[3] += p[2]
    b = max(c.values(), key=lambda e: e[0])
    return (b[1] // b[0], b[2] // b[0], b[3] // b[0])


def color(s):
    s = s.strip()
    if s.startswith('#'):
        v = int(s[1:], 16)
        return ((v >> 16) & 255, (v >> 8) & 255, v & 255)
    m = re.match(r'rgba?\(([\d.]+)[,\s]+([\d.]+)[,\s]+([\d.]+)', s)
    return tuple(round(float(x)) for x in m.groups())


def profile(im, box, col):
    """ParityGates.inkProfile: (mass, first ink column, last ink column, per-column mass)."""
    x0, y0, w, h = box
    px = [[im.getpixel((x, y)) for x in range(x0, x0 + w)] for y in range(y0, y0 + h)]
    bg = background([p for r in px for p in r])
    bl = luma(bg)
    tc = abs(luma(col) - bl) / 255
    d = [col[i] - bg[i] for i in range(3)]
    dn = math.sqrt(sum(v * v for v in d))
    con = []
    for r in px:
        row = []
        for p in r:
            v = [p[i] - bg[i] for i in range(3)]
            vn = math.sqrt(sum(x * x for x in v))
            c = abs(luma(p) - bl) / 255
            if vn == 0 or sum(v[i] * d[i] for i in range(3)) / (vn * dn) < INK_DIRECTION or c > tc * INK_OVER:
                c = 0
            row.append(c)
        con.append(row)
    peak = min(tc, max(max(r) for r in con))
    share = [[min(1, c / peak) if peak > 0 else 0 for c in r] for r in con]
    per_col = [round(sum(share[y][x] for y in range(h) if share[y][x] >= INK_CUT), 1) for x in range(w)]
    inked = [x for x in range(w) if per_col[x] > 0]
    return sum(per_col), (inked[0] if inked else 0), (inked[-1] if inked else -1), per_col


def centroid_x(im, x0, y0, w, h):
    m = s = 0
    for x in range(x0 - 2, x0 + w + 2):
        for y in range(y0, y0 + h):
            v = max(0, luma(im.getpixel((x, y))) - 40)
            m += v; s += v * x
    return s / m if m else float('nan')


si = next(i for i, s in enumerate(B) if s['case'] == case and s['width'] == width)
ws = next(x for x in W['slots'] if x['section'] == si)
vs = next(x for x in V['slots'] if x['section'] == si)
sl, vl = W['slots'].index(ws), V['slots'].index(vs)
wt = [t for t in W['texts'] if t['slot'] == sl and rx.fullmatch(t['visible'])]
vt = [t for t in V['texts'] if t['slot'] == vl and rx.fullmatch(t['visible'])]
used = set()
for a in wt:
    k = next((k for k, b in enumerate(vt) if k not in used and b['visible'] == a['visible']), None)
    if k is None:
        print(f"{a['visible']!r}: no Vitro run left")
        continue
    used.add(k)
    b = vt[k]
    ab = [int(math.floor(a['box'][q] * dpr + 0.5)) for q in ('x', 'y', 'w', 'h')]
    bb = [b['box'][q] for q in ('x', 'y', 'w', 'h')]
    mw, fw, lw, cw = profile(wi, ab, color(a['color']))
    mv, fv, lv, cv = profile(vi, bb, color(b['color']))
    ratio = (mv / (lv - fv + 1)) / (mw / (lw - fw + 1)) - 1 if mw and lv >= fv else float('nan')
    exact = a['box']['x'] * dpr
    cxw = centroid_x(wi, ab[0], ab[1], ab[2], ab[3]) - exact
    cxv = centroid_x(vi, bb[0], bb[1], bb[2], bb[3]) - exact
    print(f"{a['visible']!r:12} web box {ab} vit {bb}  mass {mw:6.1f}/{mv:6.1f}  ink cols {fw}-{lw}/{fv}-{lv}  "
          f"weight {ratio:+.3f}  centroid - HA's x: web {cxw:6.3f} vit {cxv:6.3f} ({cxv - cxw:+.3f})")
    if cols_too:
        print('   web', cw)
        print('   vit', cv)

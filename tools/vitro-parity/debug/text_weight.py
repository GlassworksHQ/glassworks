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
import runpy
import sys
from pathlib import Path

from PIL import Image

D, case, width = sys.argv[1], sys.argv[2], int(sys.argv[3])
rx = re.compile(sys.argv[4] if len(sys.argv) > 4 else r'\+\d+')
cols_too = len(sys.argv) > 5


def read_json(name):
    return json.loads(Path(D, name).read_text(encoding="utf-8"))


B = read_json("batch.json")["sections"]
W = read_json("web.json")["dump"]
V = read_json("vitro.json")["dump"]
wi = Image.open(f"{D}/web.png").convert("RGB")
vi = Image.open(f"{D}/vitro.png").convert("RGB")
dpr = W.get('dpr', 1.5)

# Isolated mode (-I) omits the script folder from the module search path.
reader = runpy.run_path(str(Path(__file__).with_name("run_weight.py")))
paired, luma = reader["paired"], reader["luma"]


def color(s):
    s = s.strip()
    if s.startswith('#'):
        v = int(s[1:], 16)
        return ((v >> 16) & 255, (v >> 8) & 255, v & 255)
    m = re.match(r'rgba?\(([\d.]+)[,\s]+([\d.]+)[,\s]+([\d.]+)', s)
    return tuple(round(float(x)) for x in m.groups())


def centroid_x(im, x0, y0, w, h):
    m = s = 0
    for x in range(max(0, x0 - 2), min(im.width, x0 + w + 2)):
        for y in range(max(0, y0), min(im.height, y0 + h)):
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
    result = paired((wi, ab, color(a['color'])), (vi, bb, color(b['color'])), details=True)
    if result is None:
        print(a['visible'], "not judged: insufficient paper or stroke contrast")
        continue
    (mw, fw, lw, cw, web_weight), (mv, fv, lv, cv, vitro_weight) = result
    ratio = vitro_weight / web_weight - 1 if web_weight and vitro_weight else float('nan')
    exact = a['box']['x'] * dpr
    cxw = centroid_x(wi, ab[0], ab[1], ab[2], ab[3]) - exact
    cxv = centroid_x(vi, bb[0], bb[1], bb[2], bb[3]) - exact
    print(f"{a['visible']!r:12} web box {ab} vit {bb}  mass {mw:6.1f}/{mv:6.1f}  ink cols {fw}-{lw}/{fv}-{lv}  "
          f"weight {ratio:+.4f}  centroid - HA's x: web {cxw:6.3f} vit {cxv:6.3f} ({cxv - cxw:+.3f})")
    if cols_too:
        print('   web', [round(x, 1) for x in cw])
        print('   vit', [round(x, 1) for x in cv])

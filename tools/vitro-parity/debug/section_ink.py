#!/usr/bin/env python3
"""Every text run's ink extent on both sides of a device parity run, for the cards of one screen (MIT).

A port of `ParityGates.inkProfile` (engine-vitro's test sources), the width gate's own reading: each run's ink inside its
dump box, and inside its `weighBox` when the dump gives one (the box the weight and width gates read), with the run's
text color. Prints the ink's columns and rows in screenshot device px and its weight, so a width difference can be told
apart: the run's own glyphs, or ink of something else that falls inside its box. Used to find that the clock's digits
weren't wider than HA's, and that their width checks counted a date's and a neighbouring card's ink
(vitro-device-parity.md, "The clock's digits weren't wider").

Touches: nothing but its inputs. Read-only, no device, no network. Needs Pillow and NumPy.

    python3 -I tools/vitro-parity/debug/section_ink.py <run>/vitro-parity-1/build/vitro-parity-device/b001 35 36
      (a screen's folder, then the sections of batch.json to read; each side's slots name their section)
    add --cols to print the last 15 columns' ink counts of each run
"""
import json
import re
import sys

import numpy as np
from PIL import Image

INK_CUT = 0.15
NO_INK = 0.03
INK_DIRECTION = 0.85
INK_OVER = 1.5
DENSITY = 1.5  # the device run's canvas: the web dump is in CSS px


def luma(c):
    return c[..., 0] * 0.299 + c[..., 1] * 0.587 + c[..., 2] * 0.114


def color(s):
    s = (s or '').strip()
    if s.startswith('#') and len(s) == 9:
        v = int(s[1:], 16)
        return ((v >> 16) & 255, (v >> 8) & 255, v & 255)
    m = re.match(r'rgba?\(\s*([\d.]+)[,\s]+([\d.]+)[,\s]+([\d.]+)', s)
    return tuple(int(round(float(x))) for x in m.groups()) if m else None


def background(sub):
    q = sub >> 4
    k = (q[..., 0] << 8) | (q[..., 1] << 4) | q[..., 2]
    _, inv, cnt = np.unique(k.ravel(), return_inverse=True, return_counts=True)
    sel = sub.reshape(-1, 3)[inv == np.argmax(cnt)]
    return (sel.sum(0) // len(sel)).astype(int)


def profile(img, box, col=None):
    """ParityGates.inkProfile: mass, ink extent and per-column ink counts of [box] (x, y, w, h) in [img]."""
    h_, w_, _ = img.shape
    x0, y0 = max(0, box[0]), max(0, box[1])
    x1, y1 = min(w_, box[0] + box[2]), min(h_, box[1] + box[3])
    if x1 <= x0 or y1 <= y0:
        return None
    sub = img[y0:y1, x0:x1].astype(int)
    bgc = background(sub)
    bg = luma(bgc.astype(float))
    con = np.abs(luma(sub.astype(float)) - bg) / 255.0
    if col is not None:
        tc = abs(luma(np.array(col, float)) - bg) / 255.0
        if tc < NO_INK:
            return None
        d = np.array(col) - bgc
        dn = np.linalg.norm(d)
        v = sub - bgc
        vn = np.linalg.norm(v, axis=2)
        cos = np.where(vn > 0, (v * d).sum(2) / (np.where(vn > 0, vn, 1) * dn), 0)
        con = np.where((vn == 0) | (cos < INK_DIRECTION) | (con > tc * INK_OVER), 0, con)
        peak = min(tc, con.max())
    else:
        peak = con.max()
    if peak < NO_INK:
        return None
    c = np.minimum(1, con / peak)
    m = c >= INK_CUT
    ys, xs = np.nonzero(m)
    if len(xs) == 0:
        return None
    return {'mass': float(c[m].sum()), 'width': int(xs.max() - xs.min() + 1), 'height': int(ys.max() - ys.min() + 1),
            'x': (int(xs.min() + x0), int(xs.max() + x0)), 'y': (int(ys.min() + y0), int(ys.max() + y0)), 'cols': m.sum(0).tolist()}


def main(argv):
    cols = '--cols' in argv
    args = [a for a in argv if a != '--cols']
    folder, sections = args[0], {int(s) for s in args[1:]}
    for side, scale in (('web', DENSITY), ('vitro', 1)):
        with open(f'{folder}/{side}.json', encoding='utf-8') as f:
            dump = json.load(f)['dump']
        img = np.array(Image.open(f'{folder}/{side}.png').convert('RGB'))
        section_of = {i: s.get('section') for i, s in enumerate(dump['slots'])}
        for t in dump['texts']:
            sec = section_of.get(t.get('slot'))
            if sec not in sections:
                continue
            for key in ('box', 'weighBox'):
                b = t.get(key)
                if not b:
                    continue
                box = [round(b['x'] * scale), round(b['y'] * scale), round(b['w'] * scale), round(b['h'] * scale)]
                p = profile(img, box, color(t.get('color')))
                if p is None:
                    print(side, sec, repr(t['visible']), key, box, 'no ink')
                    continue
                print(side, sec, repr(t['visible']), key, box, f"ink {p['width']}x{p['height']} cols {p['x'][0]}-{p['x'][1]} rows {p['y'][0]}-{p['y'][1]} weight {p['mass'] / p['width']:.2f}")
                if cols:
                    print('   last columns:', ' '.join(str(n) for n in p['cols'][-15:]))


if __name__ == '__main__':
    main(sys.argv[1:])

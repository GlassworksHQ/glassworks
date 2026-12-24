#!/usr/bin/env python3
"""Where a card's shape gate looks: the worst SSIM squares of one slot of a device run (MIT).

A port of `ParityGates.worstSsim` (engine-vitro's test sources) as `DeviceParityReportTest` calls it: both sides'
crops (the slot plus 8 CSS px), 16 CSS px squares at two samples a CSS px that hold ink on either side and no text run of
either side, Vitro's square allowed 2 CSS px away. Prints the worst few squares (crop px), so a failure's square can be
cropped and looked at; it reads within a few hundredths of the report's number (the report leaves a Vitro run's
unmatched text in). Squares are shown where they start: the report may have judged one with only a line's soft edge a few
px over, with the line in it (`SoftEdge`, #3628). Used to find that `w498/s-history-graph-title-pressure` fails on a y label a row off, not on its
title, and that `media-control` fails on its join button (vitro-device-parity.md, "The media control's join button and
the charts' Roboto").

Touches: nothing but its inputs. Read-only, no device, no network. Needs Pillow and numpy.

    python3 -I tools/vitro-parity/debug/slot_ssim.py <out>/b054 23
      (a batch folder of a device run, `gh run download <run> -p 'vitro-parity-*'`, and the section's index in its
      batch.json; `device-dump-read.py slot` prints both)
"""
import json
import math
import sys

import numpy as np
from PIL import Image

MAX_DELTA = 0.1 * 0.1  # ParityDiff.THRESHOLD squared


def load(b, sec):
    web = json.load(open(b + '/web.json'))
    vit = json.load(open(b + '/vitro.json'))
    wd, vd = web['dump'], vit['dump']
    dpr = wd.get('dpr', web['screen']['density'])
    vx, vy = wd.get('viewX', 0), wd.get('viewY', 0)
    wi = [i for i, s in enumerate(wd['slots']) if s.get('section') == sec][0]
    vi = [i for i, s in enumerate(vd['slots']) if s.get('section') == sec][0]

    def wp(o):
        return [round(o['x'] * dpr) + vx, round(o['y'] * dpr) + vy, round(o['w'] * dpr), round(o['h'] * dpr)]

    def vp(o):
        return [o['x'], o['y'], o['w'], o['h']]

    wr, vr = wp(wd['slots'][wi]), vp(vd['slots'][vi])
    m = round(8 * dpr)
    cw, ch = max(wr[2], vr[2]) + 2 * m, max(wr[3], vr[3]) + 2 * m
    W = np.asarray(Image.open(b + '/web.png').convert('RGB')).astype(float)
    V = np.asarray(Image.open(b + '/vitro.png').convert('RGB')).astype(float)
    a = W[wr[1] - m:wr[1] - m + ch, wr[0] - m:wr[0] - m + cw]
    c = V[vr[1] - m:vr[1] - m + ch, vr[0] - m:vr[0] - m + cw]
    boxes = [[r[0] - (wr[0] - m), r[1] - (wr[1] - m), r[2], r[3]] for t in wd['texts'] if t.get('slot') == wi for r in [wp(t['box'])]]
    boxes += [[r[0] - (vr[0] - m), r[1] - (vr[1] - m), r[2], r[3]] for t in vd['texts'] if t.get('slot') == vi for r in [vp(t['box'])]]
    # What HA's clip lets show of characters no run reads (`textMasks`), widened to whole px as the report does.
    for t in wd.get('textMasks') or []:
        if t.get('slot') != wi:
            continue
        o = t['box']
        x0, y0 = math.floor(o['x'] * dpr), math.floor(o['y'] * dpr)
        x1, y1 = math.ceil((o['x'] + o['w']) * dpr), math.ceil((o['y'] + o['h']) * dpr)
        boxes.append([x0 + vx - (wr[0] - m), y0 + vy - (wr[1] - m), x1 - x0, y1 - y0])
    return a, c, cw, ch, dpr, boxes


def yiq(px, bg):
    d = px - bg
    dr, dg, db = d[..., 0], d[..., 1], d[..., 2]
    y = dr * 0.29889531 + dg * 0.58662247 + db * 0.11448223
    i = dr * 0.59597799 - dg * 0.27417610 - db * 0.32180189
    q = dr * 0.21147017 - dg * 0.52261711 + db * 0.31114694
    return (0.5053 * y * y + 0.299 * i * i + 0.1957 * q * q) / 35215.0


def background(px):
    p = px.reshape(-1, 3).astype(int)
    k = (p[:, 0] >> 4) * 256 + (p[:, 1] >> 4) * 16 + (p[:, 2] >> 4)
    sel = p[k == np.bincount(k).argmax()]
    return (sel.sum(0) // len(sel)).astype(float)


def luma_grid(px, w, h, sw, sh):
    L = px[..., 0] * 0.299 + px[..., 1] * 0.587 + px[..., 2] * 0.114
    out = np.zeros((sh, sw))
    sx, sy = w / sw, h / sh
    for y in range(sh):
        y0 = int(y * sy)
        y1 = max(y0 + 1, min(h, round((y + 1) * sy)))
        for x in range(sw):
            x0 = int(x * sx)
            x1 = max(x0 + 1, min(w, round((x + 1) * sx)))
            out[y, x] = L[y0:y1, x0:x1].mean()
    return out


def worst(a, c, w, h, density, exclude, top=5):
    scale = 2
    sw, sh = max(1, round(w / density * scale)), max(1, round(h / density * scale))
    la, lb = luma_grid(a, w, h, sw, sh), luma_grid(c, w, h, sw, sh)
    side, shift = 16 * scale, 2 * scale
    ink = (yiq(a, background(a)) > MAX_DELTA) | (yiq(c, background(c)) > MAX_DELTA)
    c1, c2 = (0.01 * 255) ** 2, (0.03 * 255) ** 2

    def ssim(x, y, bx, by):
        A, B = la[y:y + side, x:x + side], lb[by:by + side, bx:bx + side]
        ma, mb, va, vb = A.mean(), B.mean(), A.var(), B.var()
        if va < 64 and vb < 64:
            return 1.0
        cov = ((A - ma) * (B - mb)).mean()
        return ((2 * ma * mb + c1) * (2 * cov + c2)) / ((ma * ma + mb * mb + c1) * (va + vb + c2))

    res = []
    for y in range(0, sh - side + 1, 4 * scale):
        for x in range(0, sw - side + 1, 4 * scale):
            px0, py0 = x * w // sw, y * h // sh
            px1, py1 = min(w, (x + side) * w // sw), min(h, (y + side) * h // sh)
            if any(px0 < r[0] + r[2] and r[0] < px1 and py0 < r[1] + r[3] and r[1] < py1 for r in exclude):
                continue
            if ink[py0:py1, px0:px1].sum() <= 8:
                continue
            best = max(ssim(x, y, x + dx, y + dy)
                       for dy in range(-shift, shift + 1, scale) for dx in range(-shift, shift + 1, scale)
                       if 0 <= x + dx <= sw - side and 0 <= y + dy <= sh - side)
            res.append((best, px0, py0, side * w // sw))
    return sorted(res)[:top]


def main(b, sec):
    a, c, cw, ch, d, boxes = load(b, sec)
    print(f'crop {cw} x {ch} device px (the slot plus 8 CSS px each side)')
    for s, x, y, side in worst(a, c, cw, ch, d, boxes):
        print(f'SSIM {s:.3f} at x {x}, y {y}, {side} px square')


if __name__ == '__main__':
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(sys.argv[1], int(sys.argv[2]))

#!/usr/bin/env python3
"""One card in two device runs: which side's crop changed, and where on the screen (MIT).

For [case] at [width] in two device parity runs (each a run's output folder, `device.sh --out <dir>`, or the
`build/vitro-parity-device` folder of a downloaded `vitro-parity-N` artifact, with its `b…` screens), cuts both
sides' crops as `DeviceParityReportTest` does (the slot plus 8 CSS px) and compares run A's with run B's: how many
pixels of HA's crop and of Vitro's changed, and for HA's, each changed row's span in the crop and on run B's screen,
with the WebRender picture tile seams (every 1024 px across, 512 px down) it starts on or crosses. A card that only
moved between screens should show no change; GeckoView's raster drifts by a level or so from run to run, but a span
that starts on a seam is the tile's. Used to find that `w150/t-logbook-unavailable-to-available` lost one clipped row
of its last entry from screen x 1024 on (vitro-device-parity.md, "A card's score and its place on the screen").

Touches: nothing but its inputs. Read-only, no device, no network. Needs Pillow and numpy.

    python3 -I tools/vitro-parity/debug/crop_drift.py <runA> <runB> t-logbook-unavailable-to-available 150
"""
import glob
import json
import math
import os
import sys

import numpy as np
from PIL import Image

TILE_W, TILE_H = 1024, 512  # WebRender's default picture tile (TILE_SIZE_DEFAULT)


def rnd(x):
    return int(math.floor(x + 0.5))  # Kotlin's roundToInt


def find(run, case, width):
    for bj in sorted(glob.glob(os.path.join(run, '*', 'batch.json'))):
        d = os.path.dirname(bj)
        if not os.path.exists(os.path.join(d, 'web.png')):
            continue
        b = json.load(open(bj))
        for si, s in enumerate(b.get('sections') or []):
            if s['case'] == case and s['width'] == width:
                return d, si
    sys.exit(f'{case} at {width} is in no screen of {run}')


def crop(px, x, y, cw, ch):
    h, w, _ = px.shape
    out = np.empty((ch, cw, 3), np.int64)
    out[:] = px[min(max(y, 0), h - 1), min(max(x, 0), w - 1)]
    x0, y0, x1, y1 = max(x, 0), max(y, 0), min(x + cw, w), min(y + ch, h)
    out[y0 - y:y1 - y, x0 - x:x1 - x] = px[y0:y1, x0:x1]
    return out


def crops(run, case, width):
    d, si = find(run, case, width)
    web, vit = (json.load(open(os.path.join(d, f))) for f in ('web.json', 'vitro.json'))
    wd, vd = web['dump'], vit['dump']
    density = web['screen']['density']
    dpr = wd.get('dpr', density)
    vx, vy = wd.get('viewX', 0), wd.get('viewY', 0)
    ws = next(s for s in wd['slots'] if s['section'] == si)
    vs = next(s for s in vd['slots'] if s['section'] == si)
    wr = [rnd(ws['x'] * dpr) + vx, rnd(ws['y'] * dpr) + vy, rnd(ws['w'] * dpr), rnd(ws['h'] * dpr)]
    vr = [vs['x'], vs['y'], vs['w'], vs['h']]
    m = rnd(8 * density)
    cw, ch = max(wr[2], vr[2]) + 2 * m, max(wr[3], vr[3]) + 2 * m
    wp = np.asarray(Image.open(os.path.join(d, 'web.png')).convert('RGB')).astype(np.int64)
    vp = np.asarray(Image.open(os.path.join(d, 'vitro.png')).convert('RGB')).astype(np.int64)
    origin = (wr[0] - m, wr[1] - m)
    return os.path.basename(d), si, wr, origin, crop(wp, *origin, cw, ch), crop(vp, vr[0] - m, vr[1] - m, cw, ch)


def seams(a, b, size):
    """The seams in [a, b] (screen px), and whether [a] is one."""
    return [s for s in range((a // size) * size, b + 1, size) if a <= s <= b]


def main():
    if len(sys.argv) != 5:
        sys.exit(__doc__)
    run_a, run_b, case, width = sys.argv[1], sys.argv[2], sys.argv[3], int(sys.argv[4])
    ba, sa, wra, _, wa, va = crops(run_a, case, width)
    bb, sb, wrb, ob, wb, vb = crops(run_b, case, width)
    print(f'A: screen {ba}, section {sa}, HA slot at {wra[:2]} px;  B: screen {bb}, section {sb}, HA slot at {wrb[:2]} px')
    if wa.shape != wb.shape:
        sys.exit(f'the crops differ in size: {wa.shape[:2]} against {wb.shape[:2]}')
    dv = np.abs(va - vb).sum(2) > 0
    dw = np.abs(wa - wb).sum(2) > 0
    print(f"Vitro's crop: {int(dv.sum())} px changed. HA's crop: {int(dw.sum())} px changed")
    for y in sorted(set(np.nonzero(dw)[0].tolist())):
        xs = np.nonzero(dw[y])[0]
        x0, x1 = int(xs.min()), int(xs.max())
        sx0, sx1, sy = x0 + ob[0], x1 + ob[0], y + ob[1]
        step = int(np.abs(wa[y, xs] - wb[y, xs]).max())
        notes = []
        for s in seams(sx0, sx1, TILE_W):
            notes.append(f'starts on the x {s} seam' if s == sx0 else f'crosses x {s}')
        if sy % TILE_H == 0:
            notes.append(f'on the y {sy} seam')
        print(f'  crop row {y:4d}, x {x0}-{x1} ({len(xs)} px, up to {step} levels); screen y {sy}, x {sx0}-{sx1}'
              + (f'  [{"; ".join(notes)}]' if notes else ''))


if __name__ == '__main__':
    main()

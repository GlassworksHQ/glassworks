#!/usr/bin/env python3
"""Which rule GeckoView drew HA's chart y labels by, chart by chart, in a downloaded device run (MIT).

GeckoView's canvas puts a 12 px `textBaseline: 'middle'` label's baseline on the bitmap row `floor(cy + 6 - s)` for a
label centered at device row `cy` (1.5x): `s` is 0.0025 in HA's woff2 Roboto (Vitro's `ChartView.MIDDLE_EM`) and 0.1986
in Android's own Roboto (its OS/2 typo metrics, 2146 up and 555 down: 1591 / 5402 em, 5.30 px). A label whose center
falls between the two steps lands a row higher in the second. For every chart whose bitmap isn't stretched (whole device
height, canvas on a whole row), this reads each side's y label baselines (the row under the leading digit's last ink),
finds the label centers that give Vitro's rows by Vitro's rule (evenly spaced: `c0 + p * k`), and says which rules give
HA's rows from those centers. `--statistics` instead prints HA's row for each statistics graph label at its exact
center (`21 + (H - 41) * i / (n - 1)` CSS px, ChartLabelBaselineTest), which tells the rules apart where both fit.

Used to find that the run's own copies of HA's Roboto faces (parity-extension/content.js, 6fbc2c08a to 2026-12-02) had
HA's charts draw by Android's rule (vitro-device-parity.md, "The media control's join button and the charts' Roboto").

Touches: nothing but its inputs. Read-only, no device, no network. Needs Pillow and numpy.

    python3 -I tools/vitro-parity/debug/chart_labels.py <dir> [vitro-step]
    python3 -I tools/vitro-parity/debug/chart_labels.py --statistics <dir>
      (<dir>: `gh run download <run> -p 'vitro-parity-*' -D <dir>`; vitro-step: the step the run's Vitro drew by,
      0.0025 since 6fbc2c08a, 0.25 before it)
"""
import glob
import json
import os
import sys
from collections import defaultdict

import numpy as np
from PIL import Image

RULES = {'woff2': 0.0025, 'android': 0.1986}


def baselines(L, x0, top, h):
    """The y labels' baseline rows (from the canvas' top): the longest evenly spaced run of digit-high ink runs."""
    sub = L[top:top + h, x0:x0 + 60]
    on = (sub > 110).any(1)
    runs, cur = [], None
    for y, v in enumerate(on):
        if v and cur is None:
            cur = [y, y]
        elif v:
            cur[1] = y
        elif cur:
            runs.append(cur)
            cur = None
    out = []
    for r0, r1 in runs:
        if not 9 <= r1 - r0 + 1 <= 20:
            continue
        blk = sub[r0:r1 + 1]
        cols = np.nonzero((blk > 110).any(0))[0]
        rows = np.nonzero((blk[:, cols[0]:cols[0] + 3] > 110).any(1))[0]
        out.append(r0 + rows.max() + 1)
    best = []
    for i in range(len(out)):
        for j in range(i + 1, len(out)):
            p = out[j] - out[i]
            chain = [out[i], out[j]]
            for o in out[j + 1:]:
                if abs((o - chain[-1]) - p) <= 1.5:
                    chain.append(o)
                elif o - chain[-1] > p + 1.5:
                    break
            if len(chain) > len(best):
                best = chain
    return best


def charts(root):
    """Every unstretched chart: (page, case, width, height CSS px, web canvas top row, web image, Vitro's, chart dicts)."""
    for bj in sorted(glob.glob(os.path.join(root, '*', 'build', 'vitro-parity-device', 'b*', 'batch.json'))):
        b = os.path.dirname(bj)
        batch = json.load(open(bj))
        secs = batch.get('sections')
        if not secs:
            continue
        web, vit = json.load(open(b + '/web.json')), json.load(open(b + '/vitro.json'))
        wd, vd = web['dump'], vit['dump']
        dpr = wd.get('dpr', 1.5)
        vx, vy = wd.get('viewX', 0), wd.get('viewY', 0)
        images = {}
        for wc in wd.get('charts', []):
            si = wc.get('section')
            vc = [c for c in vd.get('charts', []) if c.get('section') == si]
            if si is None or si >= len(secs) or not vc:
                continue
            if (wc['h'] * dpr) % 1 or (wc['y'] * dpr + vy) % 1 > 0.49:
                continue
            if not images:
                images['w'] = np.asarray(Image.open(b + '/web.png').convert('L')).astype(float)
                images['v'] = np.asarray(Image.open(b + '/vitro.png').convert('L')).astype(float)
            top = round(wc['y'] * dpr + vy)
            hpx = round(wc['h'] * dpr)
            rw = baselines(images['w'], round(wc['x'] * dpr + vx), top, hpx)
            rv = baselines(images['v'], vc[0]['x'], vc[0]['y'], hpx)
            yield os.path.basename(b), secs[si]['case'], secs[si]['width'], wc['h'], rw, rv


def fit(root, vstep):
    counts = defaultdict(int)
    for page, case, width, h, rw, rv in charts(root):
        if len(rw) != len(rv) or len(rw) < 3 or any(abs(a - b) > 1 for a, b in zip(rw, rv)):
            continue
        rw, rv, k = np.array(rw), np.array(rv), np.arange(len(rv))
        pest = (rv[-1] - rv[0]) / (len(rv) - 1)
        P = np.arange(pest - 0.6, pest + 0.6, 0.002)
        C = np.arange(rv[0] - 7, rv[0] - 5, 0.002)
        cy = C[:, None, None] + P[None, :, None] * k[None, None, :]
        feasible = cy[np.all(np.floor(cy + 6 - vstep) == rv, axis=2)]
        if not len(feasible):
            continue
        fits = [name for name, s in RULES.items() if np.any(np.all(np.floor(feasible + 6 - s) == rw, axis=1))]
        counts[' and '.join(fits) or 'neither'] += 1
        if len(fits) == 1:
            print(f'{page} {case} w{width}: {fits[0]}')
    for k, v in sorted(counts.items()):
        print(f'{v} charts fit {k}')


def statistics(root):
    rows = defaultdict(lambda: defaultdict(list))
    for page, case, width, h, rw, rv in charts(root):
        if 'statistics-graph' not in case or len(rw) < 3:
            continue
        for n in range(len(rw), 9):
            cs = [21 + (h - 41) * i / (n - 1) for i in range(n)]
            if all(any(abs(r - (c * 1.5 + 5.5)) < 1.6 for c in cs) for r in rw):
                for r in rw:
                    c = min(cs, key=lambda c: abs(r - (c * 1.5 + 5.5)))
                    rows[(h, round(c, 4))][int(r)].append(f'{page}/{case}/w{width}')
                break
    for (h, c), by in sorted(rows.items()):
        cy = c * 1.5
        rules = ', '.join(f'{name} {int(np.floor(cy + 6 - s))}' for name, s in RULES.items())
        seen = ', '.join(f'row {r}: {len(v)}' for r, v in sorted(by.items()))
        print(f'H {h}, center {c:g} CSS px ({cy:.2f} device): {seen} ({rules})')


if __name__ == '__main__':
    if len(sys.argv) >= 2 and sys.argv[1] == '--statistics' and len(sys.argv) == 3:
        statistics(sys.argv[2])
    elif len(sys.argv) in (2, 3) and not sys.argv[1].startswith('-'):
        fit(sys.argv[1], float(sys.argv[2]) if len(sys.argv) == 3 else RULES['woff2'])
    else:
        sys.exit(__doc__)

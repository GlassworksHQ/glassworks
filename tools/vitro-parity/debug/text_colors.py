#!/usr/bin/env python3
"""HA's reported text colors in two device runs, against what run B's screenshots paint (MIT).

For every web text both runs drew (the same case, width and visible text), where run B's dump reports another color than
run A's: the most common strong color in the text's box in run B's screenshot (the colors at 60% or more of the box's
largest distance from its background, which are the glyphs' fully covered pixels on a plain box). Prints each change of
color with how often B's report matches what B paints, then every text whose report is more than 2 levels off its
paint. Used to check the probe's `paintedColor` over a whole run: 1,112 of 1,140 changed colors matched, and the 28 that
didn't were the More Info cover dialog's button labels, a stacking context over their button's fill
(vitro-device-parity.md, "A card's score and its place on the screen").

Each run is a folder holding device run output: `device.sh --out <dir>`, or the downloaded `vitro-parity-N` artifacts
of one run side by side (it searches below it for `b…/batch.json`).

Touches: nothing but its inputs. Read-only, no device, no network. Needs Pillow and numpy.

    python3 -I tools/vitro-parity/debug/text_colors.py <runA> <runB> [--paint <text_paint.json>]

With --paint (debug/text_paint.mjs's output, the probe as it stands read on the same screens in Chromium): for every
text whose new color in run B is what B paints, the verdict the probe gives it now ("blended" and the same color, or
another), so a change to the probe can be checked against the pixels a device run already holds.
"""
import collections
import glob
import json
import math
import os
import re
import sys

import numpy as np
from PIL import Image


def rnd(x):
    return int(math.floor(x + 0.5))


def load(root):
    out = {}
    for bj in glob.glob(os.path.join(root, '**', 'batch.json'), recursive=True):
        d = os.path.dirname(bj)
        if not os.path.exists(os.path.join(d, 'web.json')):
            continue
        b = json.load(open(bj))
        w = json.load(open(os.path.join(d, 'web.json')))['dump']
        secs = b.get('sections')
        dialog = b.get('more_info')
        for t in w.get('texts', []):
            s = w['slots'][t['slot']] if 0 <= t.get('slot', -1) < len(w['slots']) else None
            if secs and s is not None and 0 <= s.get('section', -1) < len(secs):
                key = (secs[s['section']]['case'], secs[s['section']]['width'])
            else:
                key = ((b.get('cases') or [b.get('id')])[0] if dialog else b.get('id'), 'dialog' if dialog else 'view')
            out.setdefault(key + (t['visible'],), (t, d, w.get('dpr', 1.5), w.get('viewX', 0), w.get('viewY', 0)))
    return out


def painted(img, box, dpr, vx=0, vy=0):
    # The box is CSS px in the viewport; the screenshot holds the view at (viewX, viewY), as the report reads it.
    x, y, w, h = rnd(box['x'] * dpr) + vx, rnd(box['y'] * dpr) + vy, rnd(box['w'] * dpr), rnd(box['h'] * dpr)
    sub = img[y:y + h, x:x + w].reshape(-1, 3).astype(int)
    if not len(sub):
        return None
    vals, cnt = np.unique(sub, axis=0, return_counts=True)
    bg = vals[np.argmax(cnt)]
    dist = np.abs(vals - bg).sum(1)
    strong = dist >= dist.max() * 0.6
    return tuple(vals[strong][np.argmax(cnt[strong])].tolist()) if dist.max() > 0 else None


def width_key(w):
    return w if isinstance(w, str) else f'w{w}'


def main():
    args = sys.argv[1:]
    paint = None
    if '--paint' in args:
        i = args.index('--paint')
        paint = json.load(open(args[i + 1]))
        args = args[:i] + args[i + 2:]
    if len(args) != 2:
        sys.exit(__doc__)
    a, b = load(args[0]), load(args[1])
    images = {}
    changes = collections.defaultdict(list)
    for k in sorted(set(a) & set(b)):
        ta, (tb, d, dpr, vx, vy) = a[k][0], b[k]
        if ta.get('color') == tb.get('color') or not tb.get('box'):
            continue
        if d not in images:
            images[d] = np.asarray(Image.open(os.path.join(d, 'web.png')).convert('RGB'))
        changes[(ta.get('color'), tb.get('color'))].append((k, painted(images[d], tb['box'], dpr, vx, vy)))
    total = sum(len(v) for v in changes.values())
    print(f'{len(set(a) & set(b))} texts in both runs; {total} with another reported color in run B')
    off = []
    unmeasured = []
    matched = []
    for (old, new), lst in sorted(changes.items(), key=lambda x: -len(x[1])):
        want = [int(v) for v in re.findall(r'\d+', new or '')][:3]
        good = lambda p: p and len(want) == 3 and max(abs(x - y) for x, y in zip(p, want)) <= 2
        print(f'  {len(lst):5d}  {old} -> {new}: {sum(1 for _, p in lst if good(p))} paint it')
        off += [(k, old, new, p) for k, p in lst if p is not None and not good(p)]
        unmeasured += [k for k, p in lst if p is None]
        matched += [(k, new) for k, p in lst if good(p)]
    print(f'{len(off)} reported more than 2 levels off what they paint:')
    for k, old, new, p in off:
        print(f'  {k}: was {old}, now {new}, paints {p}')
    if unmeasured:
        print(f'{len(unmeasured)} not measured (an empty or one-color box in the screenshot): ' + ', '.join(map(str, unmeasured[:20])))
    if paint is None:
        return
    now = collections.defaultdict(list)
    for t in paint['texts']:
        now[(t['case'], width_key(t['width']), t['visible'])].append(t)
    verdicts = collections.Counter()
    lost = []
    for k, new in matched:
        hits = now.get((k[0], width_key(k[1]), k[2]), [])
        if not hits:
            verdicts['not drawn in the --paint run'] += 1
        elif any(t['paint'] == 'blended' and t['color'] == new for t in hits):
            verdicts['blended, the same color'] += 1
        else:
            verdicts[hits[0]['paint'] + ('' if hits[0]['paint'] != 'blended' else f' to {hits[0]["color"]}')] += 1
            lost.append((k, new, [(t['paint'], t['color']) for t in hits]))
    print(f'{len(matched)} whose new color B paints, as the probe reads them now (--paint):')
    for v, n in verdicts.most_common():
        print(f'  {n:5d}  {v}')
    for k, new, got in lost[:40]:
        print(f'  {k}: B paints {new}; now {got}')


if __name__ == '__main__':
    main()

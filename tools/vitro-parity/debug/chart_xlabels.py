#!/usr/bin/env python3
"""Where each label of a chart's x axis sits on both sides of one device-run slot: its ink centroid (MIT).

For a band of rows of the slot (device px from the slot's top), finds each label as a run of columns with ink and prints
its columns, its coverage-weighted centroid (x and y) on the web side and in Vitro, and the difference. Used to find
that a w672 chart's labels are blurred, not moved, by GeckoView's stretched canvas: "8:00 PM" in the 958 px bitmap's
middle read +0.33 px, the labels near either edge within 0.12, and every w498 label within 0.03 (vitro-device-parity.md,
"The last clock and history graph cases").

Touches: nothing but its inputs. Read-only, no device, no network. Needs Pillow and numpy.

    python3 -I tools/vitro-parity/debug/chart_xlabels.py <out>/b012b 6 80 100
      (a batch folder of a device run, the section's index in its batch.json (`device-dump-read.py slot` prints it), and
      the first and last row of the labels' band)
"""
import json
import sys

import numpy as np
from PIL import Image


def slot_images(b, sec):
    web = json.load(open(b + '/web.json'))
    vit = json.load(open(b + '/vitro.json'))
    wd, vd = web['dump'], vit['dump']
    dpr = wd.get('dpr', 1.5)
    vx, vy = wd.get('viewX', 0), wd.get('viewY', 0)
    ws = [s for s in wd['slots'] if s['section'] == sec][0]
    vs = [s for s in vd['slots'] if s['section'] == sec][0]
    w_img = np.asarray(Image.open(b + '/web.png').convert('L')).astype(float)
    v_img = np.asarray(Image.open(b + '/vitro.png').convert('L')).astype(float)
    wx, wy = round(ws['x'] * dpr) + vx, round(ws['y'] * dpr) + vy
    w, h = vs['w'], vs['h']
    return w_img[wy:wy + h, wx:wx + w], v_img[vs['y']:vs['y'] + h, vs['x']:vs['x'] + w]


def labels(img, y0, y1):
    """Each run of columns with ink in rows y0..y1 (a gap under 7 columns joins two), with its centroid."""
    band = img[y0:y1]
    ink = np.clip(band - np.median(band), 0, None)
    col = ink.sum(0)
    out = []
    x = 0
    while x < len(col):
        if col[x] > 30:
            s = x
            while x < len(col) and (col[x] > 30 or (x + 6 < len(col) and col[x:x + 7].max() > 30)):
                x += 1
            seg = ink[:, s:x]
            cx = (seg.sum(0) * np.arange(s, x)).sum() / seg.sum()
            cy = (seg.sum(1) * np.arange(y0, y1)).sum() / seg.sum()
            out.append((s, x, cx, cy))
        x += 1
    return out


def main():
    b, sec, y0, y1 = sys.argv[1], int(sys.argv[2]), int(sys.argv[3]), int(sys.argv[4])
    a, v = slot_images(b, sec)
    la, lv = labels(a, y0, y1), labels(v, y0, y1)
    for p, q in zip(la, lv):
        print(f"web {p[0]:4d}-{p[1]:4d} cx {p[2]:8.2f} cy {p[3]:6.2f} | vitro {q[0]:4d}-{q[1]:4d} cx {q[2]:8.2f} cy {q[3]:6.2f}"
              f" | dx {p[2] - q[2]:+.2f} dy {p[3] - q[3]:+.2f}")
    if len(la) != len(lv):
        print(f"another number of labels: web {len(la)}, Vitro {len(lv)}")


if __name__ == '__main__':
    main()

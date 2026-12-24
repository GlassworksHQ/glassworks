#!/usr/bin/env python3
"""Where a graph footer's line sits on each side of the device run's strips, and how far apart the sides are.

  python3 -I tools/vitro-parity/shard-line-rows.py <img dir> <case> [--flat-column 0.5]

<img dir> is a device report's `img/` folder (the `vitro-parity-device` report of a shard, with `w150/`, `w324/`, `w498/`
and `w672/` in it). Each strip is HA (GeckoView) | Vitro | diff, side by side at 1.5x (the report's layout: a 12 px
gutter, then each card with 12 px around it, 24 px to the first card, a card and 36 px between cards). For every width it
takes, per column of the card, the centroid of the accent-colored pixels (the footer's 2 px line), card-relative in
device px, and prints the web's minus Vitro's (median, mean and the slope of one side's rows against the other's: 1.000
is a pure translation), and the rows the line covers in the column at --flat-column of the card (the quiet case's flat
stretch).

Touches: reads PNGs, prints. Needs numpy and Pillow. A throwaway-grade tool: the accent color is the orange of the
harness's default theme (a strong red channel, almost no blue).
"""
import os
import sys

import numpy as np
from PIL import Image

DENSITY = 1.5
WIDTHS = (150, 324, 498, 672)


def load(path):
    return np.array(Image.open(path).convert("RGB")).astype(int)


def card_top(im, x):
    """The row of the card's top border (the theme's 1 px border color), in a column that crosses the card only."""
    col = im[:, x]
    for y in range(im.shape[0]):
        if tuple(col[y]) == (52, 52, 52):
            return y
    sys.exit("no card border found: is this a dark-theme device report strip?")


def line_pixels(col):
    return (col[:, 0] > 150) & (col[:, 2] < 90) & (col[:, 0] - col[:, 1] > 50)


def centroids(im, x0, x1, top):
    out = []
    for x in range(x0, x1):
        col = im[:, x]
        idx = np.nonzero(line_pixels(col))[0]
        if not len(idx):
            out.append(None)
            continue
        weight = (col[idx, 0] - col[idx, 2]).astype(float)
        out.append(float((idx * weight).sum() / weight.sum()) - top)
    return out


def core_rows(im, x, top):
    col = im[:, x]
    return [y - top for y in range(im.shape[0]) if col[y][0] >= 190 and col[y][2] <= 40 and col[y][0] - col[y][1] > 60]


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    if len(args) != 2:
        sys.exit(__doc__)
    flat = 0.5
    if "--flat-column" in sys.argv:
        flat = float(sys.argv[sys.argv.index("--flat-column") + 1])
    folder, case = args
    print(f"{'card':>5} {'web-Vitro median':>17} {'mean':>6} {'slope':>6} {'columns':>8}   rows at {flat:.0%} of the card: web / Vitro")
    for w in WIDTHS:
        im = load(os.path.join(folder, f"w{w}", f"{case}.png"))
        cw = round(w * DENSITY)
        stride = cw + 36
        top = card_top(im, 24 + cw // 2)
        web = centroids(im, 27, 24 + cw - 3, top)
        vitro = centroids(im, 27 + stride, 24 + stride + cw - 3, top)
        pairs = [(a, b) for a, b in zip(web, vitro) if a is not None and b is not None]
        if not pairs:
            print(f"{w:>5}  no line found")
            continue
        d = np.array([a - b for a, b in pairs])
        slope = np.polyfit([b for _, b in pairs], [a for a, _ in pairs], 1)[0]
        x = int(cw * flat)
        rows_web = core_rows(im, 24 + x, top)
        rows_vitro = core_rows(im, 24 + stride + x, top)
        print(f"{w:>5} {np.median(d):>17.2f} {d.mean():>6.2f} {slope:>6.4f} {len(pairs):>8}   {rows_web} / {rows_vitro}")


if __name__ == "__main__":
    main()

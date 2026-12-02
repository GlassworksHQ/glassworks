#!/usr/bin/env python3
"""Measures the thermostat's ring and current-temperature dot in a device-run strip, HA's side and Vitro's.

Touches: nothing but its inputs. Read-only, no device, no network. Needs Pillow.

    python3 -I tools/vitro-parity/debug/state-control-ring.py <strip.png> <card width css> [<min> <max> <current>]

The strip is a device run's `img/w<width>/<case>.png` (HA, Vitro and the diff side by side) of a `thermostat` card in
the run's 312 px sections cell, at 1.5x, in a dark theme. For each side it prints:

- the ring: along a ray every degree of the 270-degree track, the track's coverage ((luma - card) / (track - card),
  each pixel as it is, sampled every 0.05 px) gives the stroke's width (its sum) and its middle (its centroid). A
  least-squares fit of the middles to dr + dx cos t + dy sin t against a nominal circle gives the ring's center and
  radius, and the size of the 320-unit `<svg>` that radius implies (radius 145).
- the dot, with min, max and current: the ink centroid (luma over the window's darkest edge, weights over 20) near
  where HA's dash puts it, half a unit before the value.

Then where `GeckoDialBox` (ThermostatDial.kt) puts them: HA's dial size from the container's rounded clientHeight, its
box's origin rounded to a device px. Card px throughout, pixel centers at +0.5. The scratch versions of this script
read the numbers in docs/research/vitro-device-parity.md, "The thermostat's ring" (2026-12-02).
"""
import math
import sys

from PIL import Image

DP = 1.5
CELL_H = 468  # the run's 312 px cell
TITLE = 72  # `p.title`: 8 + 32 + 8 px
BORDER = 1  # GeckoView floors the card's 1 px border to one device px


def load(path):
    im = Image.open(path).convert("RGB")
    w, h = im.size
    px = im.load()
    luma = [[0.299 * px[x, y][0] + 0.587 * px[x, y][1] + 0.114 * px[x, y][2] for x in range(w)] for y in range(h)]
    return luma, w, h


def card_lefts(L, w, cardw):
    """Each card's left edge on row 300: a step up from the page onto the card's luma (28 in the dark theme)."""
    row, xs, x = L[300], [], 1
    while x < w - 4:
        if row[x] - row[x - 1] > 2 and abs(row[x + 3] - 28) < 2 and (not xs or x - xs[-1] > cardw):
            xs.append(x)
            x += cardw
            continue
        x += 1
    return xs


def card_top(L, x, cardw):
    col = x + cardw // 2 + 40
    for y in range(30, 120):
        if L[y][col] - L[y - 1][col] > 2:
            return y
    raise SystemExit("no card top found")


def gecko_dial(cardw):
    """HA's ring in card px: (center x, center y, radius), as GeckoDialBox lays it out and GeckoView draws it."""
    content_w = cardw - 2 * BORDER
    container_h = CELL_H - 2 * BORDER - TITLE
    css = min(320.0, content_w / DP - 16, float(math.floor(container_h / DP + 0.5)))
    s = css * DP
    control_h = s + (16 * DP if css >= 250 else 0)
    top = (container_h - control_h) / 2 + 8 * DP
    left = (content_w - s) / 2
    snap = lambda v: math.floor(v + 0.5)
    return BORDER + snap(left) + s / 2, BORDER + TITLE + snap(top) + s / 2, s * 145 / 320


def solve3(rows, ys):
    """Least squares for three unknowns by the normal equations."""
    a = [[sum(r[i] * r[j] for r in rows) for j in range(3)] for i in range(3)]
    b = [sum(r[i] * y for r, y in zip(rows, ys)) for i in range(3)]
    for i in range(3):
        p = max(range(i, 3), key=lambda k: abs(a[k][i]))
        a[i], a[p], b[i], b[p] = a[p], a[i], b[p], b[i]
        for k in range(i + 1, 3):
            f = a[k][i] / a[i][i]
            a[k] = [a[k][j] - f * a[i][j] for j in range(3)]
            b[k] -= f * b[i]
    x = [0.0] * 3
    for i in (2, 1, 0):
        x[i] = (b[i] - sum(a[i][j] * x[j] for j in range(i + 1, 3))) / a[i][i]
    return x


def ring(L, ox, oy, nominal, skip):
    cx0, cy0, r0 = nominal
    sw = r0 * 24 / 145
    card = sorted(L[oy + 150 + i][ox + 20 + j] for i in range(10) for j in range(10))[50]
    steps = [i * 0.05 - sw for i in range(int(2 * sw / 0.05))]
    rows, mids, widths = [], [], []
    for deg in range(140, 400):
        if any(a <= deg <= b for a, b in skip):
            continue
        t = math.radians(deg)
        prof = [L[int(oy + cy0 + (r0 + d) * math.sin(t))][int(ox + cx0 + (r0 + d) * math.cos(t))] - card for d in steps]
        core = sorted(p for p, d in zip(prof, steps) if abs(d) < sw * 0.25)
        plateau = core[len(core) // 2]
        if plateau <= 1:
            continue
        cov = [0.0 if abs(d) > sw * 0.9 else min(max(p / plateau, 0.0), 1.3) for p, d in zip(prof, steps)]
        total = sum(cov)
        rows.append((1.0, math.cos(t), math.sin(t)))
        mids.append(sum(c * d for c, d in zip(cov, steps)) / total)
        widths.append(total * 0.05)
    dr, dx, dy = solve3(rows, mids)
    return cx0 + dx, cy0 + dy, r0 + dr, sum(widths) / len(widths)


def dot(L, ox, oy, at):
    x0, y0 = int(at[0] - 10), int(at[1] - 10)
    win = [[L[oy + y0 + j][ox + x0 + i] for i in range(21)] for j in range(21)]
    bg = min(min(win[0]), min(win[-1]))
    sw = sx = sy = 0.0
    for j in range(21):
        for i in range(21):
            d = win[j][i] - bg
            if d > 20:
                sw += d
                sx += d * (x0 + i + 0.5)
                sy += d * (y0 + j + 0.5)
    return sx / sw, sy / sw


def main():
    if len(sys.argv) not in (3, 6):
        raise SystemExit(__doc__)
    L, w, _ = load(sys.argv[1])
    cardw = round(int(sys.argv[2]) * DP)
    model = gecko_dial(cardw)
    at = None
    skip = []
    if len(sys.argv) == 6:
        vmin, vmax, cur = (float(v) for v in sys.argv[3:6])
        ang = 135 + 270 * (cur - vmin) / (vmax - vmin) - math.degrees(0.5 / 145)
        at = (model[0] + model[2] * math.cos(math.radians(ang)), model[1] + model[2] * math.sin(math.radians(ang)))
        skip = [(ang - 6, ang + 6)]
    for name, ox in zip(("HA", "Vitro"), card_lefts(L, w, cardw)[:2]):
        oy = card_top(L, ox, cardw)
        cx, cy, r, sw = ring(L, ox, oy, model, skip)
        line = f"{name:5s} ring center ({cx:.2f}, {cy:.2f}) radius {r:.2f} (a {r * 320 / 145:.2f} px svg), stroke {sw:.2f}"
        if at:
            line += "; dot ({:.2f}, {:.2f})".format(*dot(L, ox, oy, at))
        print(line)
    line = f"model ring center ({model[0]:.2f}, {model[1]:.2f}) radius {model[2]:.2f} (a {model[2] * 320 / 145:.2f} px svg)"
    if at:
        line += f"; dot ({at[0]:.2f}, {at[1]:.2f})"
    print(line)


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""A text run's weight as the device run's weight gate reads it, in any box you give (MIT).

A port of `ParityGates.inkProfile` (engine-vitro's test sources): the run's ink inside a box (contrast against the box's
most common color, as a share of the run's peak, past 15% of it), divided by the ink's width in columns. With the
text color, only pixels between the background and that color count. Give the same run's box on each side and it
prints each side's profile and Vitro's weight against the web's, the number the report shows. Used to find that the
clock's seconds were weighed in an 18 px box in Vitro and a 14 px one on the web (vitro-device-parity.md, "The whole
views, the clock's seconds and media control under the held clock").

Touches: nothing but its inputs. Read-only, no device, no network. Needs Pillow.

    python3 -I tools/vitro-parity/debug/run_weight.py <out>/b003 198,2408,17,14 197,2407,18,18 [225,225,225]
      (web box, Vitro box: x,y,w,h in device px of each screenshot; the text color, default HA's dark-theme text)
"""
import math
import sys

from PIL import Image


def luma(p):
    return p[0] * 0.299 + p[1] * 0.587 + p[2] * 0.114


def background(sub):
    counts = {}
    for p in sub:
        k = ((p[0] >> 4) << 8) | ((p[1] >> 4) << 4) | (p[2] >> 4)
        c = counts.setdefault(k, [0, 0, 0, 0])
        c[0] += 1; c[1] += p[0]; c[2] += p[1]; c[3] += p[2]
    b = max(counts.values(), key=lambda c: c[0])
    return (b[1] // b[0], b[2] // b[0], b[3] // b[0])


def profile(im, box, color):
    x, y, w, h = box
    sub = [im.getpixel((xx, yy)) for yy in range(y, y + h) for xx in range(x, x + w)]
    bgc = background(sub)
    bg = luma(bgc)
    con = [abs(luma(p) - bg) / 255 for p in sub]
    tc = abs(luma(color) - bg) / 255
    d = [color[i] - bgc[i] for i in range(3)]
    dn = math.sqrt(sum(v * v for v in d))
    for i, p in enumerate(sub):
        v = [p[j] - bgc[j] for j in range(3)]
        vn = math.sqrt(sum(t * t for t in v))
        if vn == 0 or sum(v[j] * d[j] for j in range(3)) / (vn * dn) < 0.85 or con[i] > tc * 1.5:
            con[i] = 0
    peak = min(tc, max(con))
    mass, xs = 0.0, []
    for k, c in enumerate(con):
        c = min(1, c / peak) if peak else 0
        if c < 0.15:
            continue
        mass += c
        xs.append(k % w)
    width = (max(xs) - min(xs) + 1) if xs else 0
    return {'peak': round(peak, 3), 'mass': round(mass, 2), 'width': width, 'weight': mass / width if width else 0.0}


def main(b, web_box, vitro_box, color='225,225,225'):
    box = lambda s: [int(v) for v in s.split(',')]
    col = tuple(int(v) for v in color.split(','))
    a = profile(Image.open(b + '/web.png').convert('RGB'), box(web_box), col)
    v = profile(Image.open(b + '/vitro.png').convert('RGB'), box(vitro_box), col)
    print('web  ', a)
    print('vitro', v)
    if a['weight']:
        print(f"weight {v['weight'] / a['weight'] - 1:+.4f}")


if __name__ == '__main__':
    if len(sys.argv) not in (4, 5):
        sys.exit(__doc__)
    main(*sys.argv[1:])

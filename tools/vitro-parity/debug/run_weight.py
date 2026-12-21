#!/usr/bin/env python3
"""A text run's weight as the device run's weight gate reads it, in any box you give (MIT).

A port of `ParityGates.inkProfile` (engine-vitro's test sources): the run's ink inside a box (contrast against the box's
dominant background, as a share of the run's peak, past 15% of it), divided by the width with fractional edges. With the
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

INK_CUT, INK_DIRECTION, INK_OVER, NO_INK = 0.15, 0.85, 1.5, 0.03


def luma(p):
    return p[0] * 0.299 + p[1] * 0.587 + p[2] * 0.114


def distance(a, b):
    """ParityGates.distance, including chroma so equal luma alone cannot join unrelated hues."""
    dr, dg, db = (x - y for x, y in zip(a, b))
    y = dr * 0.29889531 + dg * 0.58662247 + db * 0.11448223
    i = dr * 0.59597799 - dg * 0.27417610 - db * 0.32180189
    q = dr * 0.21147017 - dg * 0.52261711 + db * 0.31114694
    return math.sqrt((0.5053 * y * y + 0.299 * i * i + 0.1957 * q * q) / 35215.0)


def background(sub, color):
    def mean(c):
        return tuple(v // c[0] for v in c[1:])

    counts = {}
    for p in sub:
        k = ((p[0] >> 4) << 8) | ((p[1] >> 4) << 4) | (p[2] >> 4)
        c = counts.setdefault(k, [0, 0, 0, 0])
        c[0] += 1; c[1] += p[0]; c[2] += p[1]; c[3] += p[2]
    def rank(key):
        return counts[key][0], -key

    def majority(anchor):
        base_color = mean(counts[anchor])
        pooled = {anchor: (base_color, counts[anchor][0])}
        base, fg = luma(base_color), luma(color)
        contrast = distance(base_color, color)
        for key, bucket in counts.items():
            if key == anchor:
                continue
            shade = mean(bucket)
            y = luma(shade)
            if abs(base - y) >= INK_CUT * min(abs(fg - base), abs(fg - y)):
                continue
            if distance(base_color, shade) >= INK_CUT * min(contrast, distance(shade, color)):
                continue
            pooled[key] = (shade, bucket[0])
        return pooled if sum(n for _, n in pooled.values()) * 2 > len(sub) else None

    winner = max(counts, key=rank)
    bg = mean(counts[winner])
    if counts[winner][0] * 2 > len(sub):
        return bg
    group = majority(winner) or majority(max(counts.keys() - {winner}, key=rank))
    if not group:
        return bg
    pooled = list(group.values())
    if len(pooled) == 2:
        (a, _), (b, _) = pooled
        key = max(counts.keys() - group.keys(), key=rank, default=None)
        if key is not None:
            accent = mean(counts[key])
            if aligned(a, color, accent) != aligned(b, color, accent):
                return max((a, b), key=lambda shade: abs(luma(shade) - luma(color)))
    cap = (pooled[0][1] + 1) // 2 if len(pooled) == 2 else len(sub) // len(counts)
    votes = sum(min(count, cap) for _, count in pooled)
    return tuple(sum(shade[i] * min(count, cap) for shade, count in pooled) // votes for i in range(3))


def aligned(bg, color, pixel):
    d = [c - b for c, b in zip(color, bg)]
    v = [p - b for p, b in zip(pixel, bg)]
    norm = math.sqrt(sum(t * t for t in d)) * math.sqrt(sum(t * t for t in v))
    return norm > 0 and sum(x * y for x, y in zip(d, v)) / norm >= INK_DIRECTION


def profile(im, box, color, details=False):
    x, y, w, h = box
    right, bottom = min(im.width, x + w), min(im.height, y + h)
    x, y = max(0, x), max(0, y)
    w, h = right - x, bottom - y
    if w <= 0 or h <= 0:
        raise ValueError(f"Box outside screenshot: {box}")
    sub = [im.getpixel((xx, yy)) for yy in range(y, y + h) for xx in range(x, x + w)]
    bgc = background(sub, color)
    bg = luma(bgc)
    con = [abs(luma(p) - bg) / 255 for p in sub]
    tc = abs(luma(color) - bg) / 255
    for i, p in enumerate(sub):
        if not aligned(bgc, color, p) or con[i] > tc * INK_OVER:
            con[i] = 0
    peak = min(tc, max(con))
    columns = [0.0] * w
    edges = [0.0] * w
    if peak >= NO_INK:
        for k, contrast in enumerate(con):
            c = min(1, contrast / peak)
            if c >= INK_CUT:
                columns[k % w] += c
                edges[k % w] = max(edges[k % w], c)
    inked = [x for x, amount in enumerate(columns) if amount]
    first, last = (inked[0], inked[-1]) if inked else (0, -1)
    width = last - first + 1
    weight_width = width if width < 2 else width - 2 + edges[first] + edges[last]
    mass = sum(columns)
    weight = mass / weight_width if weight_width else 0.0
    if details:
        return mass, first, last, columns, weight
    return {'peak': round(peak, 3), 'mass': round(mass, 2), 'width': width, 'weight': weight}


def main(b, web_box, vitro_box, color='225,225,225'):
    from PIL import Image

    def box(s):
        return [int(v) for v in s.split(',')]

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

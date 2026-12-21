#!/usr/bin/env python3
"""A text run's weight as the device run's weight gate reads it, in any box you give (MIT).

A port of `ParityGates.inkProfile` (engine-vitro's test sources): the run's ink inside a box (contrast against the box's
dominant background for geometry, local paper for weight over artwork), divided by the width with fractional edges. With the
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
FLAT = 3 * 2**2
MIN_SQUARED = 3 * (NO_INK * 255)**2


def luma(p):
    return p[0] * 0.299 + p[1] * 0.587 + p[2] * 0.114


def dist(a, b):
    return (a[0]-b[0])**2 + (a[1]-b[1])**2 + (a[2]-b[2])**2


def paper_spans(sub, w, color):
    spans = []
    for row in range(0, len(sub), w):
        line = []
        i = row
        while i < row + w:
            j = i + 1
            while j < row + w and dist(sub[i], sub[j]) <= FLAT:
                j += 1
            if j - i >= 3 and dist(sub[i], color) >= MIN_SQUARED:
                line.append((i, j))
            i = j
        spans.append(line)
    return spans


def textured(sub, w, color):
    bg = background(sub)
    rows = 0
    for line in paper_spans(sub, w, color):
        paper = sum(end-start for start, end in line if dist(sub[start], bg) > FLAT)
        if paper * 2 > w:
            rows += 1
            if rows >= 3:
                return True
    return False


def coverage(bg, core, p):
    dr, dg, db = (a-b for a, b in zip(core, bg))
    vr, vg, vb = (a-b for a, b in zip(p, bg))
    dot = dr*vr + dg*vg + db*vb
    base = dr*dr + dg*dg + db*db
    if base < MIN_SQUARED or dot <= 0 or dot > base * INK_OVER:
        return 0
    if dot**2 < INK_DIRECTION**2 * base * (vr*vr + vg*vg + vb*vb):
        return 0
    return min(1., dot / base)


def local_ink(sub, w, color):
    core = min(sub, key=lambda p: dist(p, color))
    spans = paper_spans(sub, w, core)
    limit = dist(background(sub), core)
    for y, line in enumerate(spans):
        far = max((dist(sub[i], core) for i, _ in line), default=0)
        spans[y] = [(i, j) for i, j in line if 4 * dist(sub[i], core) >= min(far, limit)]
    spans = [line if len(line) != 1 or line[0][0] % w == 0 or line[0][1] % w == 0 else [] for line in spans]
    supported = [y for y, line in enumerate(spans) if line]
    if not supported:
        return None
    con = [0.] * len(sub)
    for y, line in enumerate(spans):
        source = y if line else min(supported, key=lambda s: abs(s-y))
        row = source * w
        left = None
        for i, j in spans[source] + [(row+w, row+w)]:
            right = i if i < row+w else None
            for k in range(row if left is None else left+1, i):
                side = right if left is None or (right is not None and right-k < k-left) else left
                bg = sub[side]
                if aligned(bg, color, core):
                    ix = y*w + k-row
                    con[ix] = coverage(bg, core, sub[ix])
            if source != y:
                for k in range(i, j):
                    ix = y*w + k-row
                    if aligned(sub[k], color, core):
                        con[ix] = coverage(sub[k], core, sub[ix])
            left = j-1
    for i, amount in enumerate(con):
        if INK_CUT <= amount < 0.5:
            y, x = divmod(i, w)
            if not any(con[row*w+col] >= 0.5 for row in range(max(0, y-1), min(len(spans), y+2))
                       for col in range(max(0, x-1), min(w, x+2))):
                con[i] = 0.
    return con if max(con) >= 0.5 else None



def background(sub):
    def mean(c):
        return tuple(v // c[0] for v in c[1:])

    counts = {}
    for p in sub:
        k = ((p[0] >> 4) << 8) | ((p[1] >> 4) << 4) | (p[2] >> 4)
        c = counts.setdefault(k, [0, 0, 0, 0])
        c[0] += 1; c[1] += p[0]; c[2] += p[1]; c[3] += p[2]
    def rank(key):
        return counts[key][0], -key

    return mean(counts[max(counts, key=rank)])


def aligned(bg, color, pixel):
    d = [c - b for c, b in zip(color, bg)]
    v = [p - b for p, b in zip(pixel, bg)]
    norm = math.sqrt(sum(t * t for t in d)) * math.sqrt(sum(t * t for t in v))
    return norm > 0 and sum(x * y for x, y in zip(d, v)) / norm >= INK_DIRECTION


def crop(im, box, color):
    x, y, w, h = box
    right, bottom = min(im.width, x + w), min(im.height, y + h)
    x, y = max(0, x), max(0, y)
    w, h = right - x, bottom - y
    if w <= 0 or h <= 0:
        raise ValueError(f"Box outside screenshot: {box}")
    sub = [im.getpixel((xx, yy)) for yy in range(y, y + h) for xx in range(x, x + w)]
    return sub, w, color


def summarize(con, w, peak):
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
    return mass, first, last, columns, weight


def measure(data, local, details):
    sub, w, color = data
    bgc = background(sub)
    bg = luma(bgc)
    con = [abs(luma(p) - bg) / 255 for p in sub]
    tc = abs(luma(color) - bg) / 255
    for i, p in enumerate(sub):
        if not aligned(bgc, color, p) or con[i] > tc * INK_OVER:
            con[i] = 0
    peak = min(tc, max(con))
    mass, first, last, columns, weight = summarize(con, w, peak)
    if local:
        coverage_map = local_ink(sub, w, color)
        if coverage_map is None or not mass:
            return None
        weight = summarize(coverage_map, w, 1.)[-1]
    if details:
        return mass, first, last, columns, weight
    return {'peak': round(peak, 3), 'mass': round(mass, 2), 'width': last-first+1, 'weight': weight,
            'paper': 'local' if local else 'flat'}


def profile(im, box, color, details=False):
    data = crop(im, box, color)
    return measure(data, textured(*data), details)


def paired(a, b, details=False):
    left, right = crop(*a), crop(*b)
    local = textured(*left) or textured(*right)
    web, vitro = measure(left, local, details), measure(right, local, details)
    if web is None or vitro is None:
        return None
    return web, vitro


def main(b, web_box, vitro_box, color='225,225,225'):
    from PIL import Image

    def box(s):
        return [int(v) for v in s.split(',')]

    col = tuple(int(v) for v in color.split(','))
    result = paired((Image.open(b + '/web.png').convert('RGB'), box(web_box), col),
                    (Image.open(b + '/vitro.png').convert('RGB'), box(vitro_box), col))
    if result is None:
        print("Not judged: insufficient paper or stroke contrast")
        return
    a, v = result
    print('web  ', a)
    print('vitro', v)
    if a['weight']:
        print(f"weight {v['weight'] / a['weight'] - 1:+.4f}")


if __name__ == '__main__':
    if len(sys.argv) not in (4, 5):
        sys.exit(__doc__)
    main(*sys.argv[1:])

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


def vertical_paper(sub, w, x, color, bg):
    # A stripe narrower than a horizontal sample can still show at both ends of
    # the column. The next pixel must match the slope or show ink on that paper.
    last = len(sub)//w - 1
    if last < 3:
        return None
    top, bottom = sub[x], sub[last*w+x]
    if bg is not None and dist(top, bg) <= FLAT and dist(bottom, bg) <= FLAT:
        return None
    if min(dist(top, color), dist(bottom, color)) < MIN_SQUARED:
        return None

    def paper(y):
        return tuple((a*(last-y) + b*y + last//2)//last for a, b in zip(top, bottom))

    for y in (1, last-1):
        observed, expected = sub[y*w+x], paper(y)
        if dist(expected, observed) > FLAT and coverage(expected, color, observed) < INK_CUT:
            return None
    return paper


def textured(sub, w, color):
    bg = background(sub)
    stripes = [vertical_paper(sub, w, x, color, bg) for x in range(w)]
    broad_rows = 0
    for y, line in enumerate(paper_spans(sub, w, color)):
        paper = 0
        for left, right in line:
            for i in range(left, right):
                stripe = stripes[i % w]
                if stripe and dist(sub[i], stripe(y)) > FLAT:
                    stripes[i % w] = None
            shade = sub[left]
            if dist(shade, bg) <= FLAT:
                continue
            paper += right - left
            if y < 2:
                continue
            width = 0
            for i in range(left, right):
                width = width + 1 if dist(sub[i-w], shade) <= FLAT and dist(sub[i-2*w], shade) <= FLAT else 0
                if width == 3:
                    return True
        if paper * 2 > w:
            broad_rows += 1
            if broad_rows == 3:
                return True
    return any(stripes)


def coverage(bg, core, p):
    dr, dg, db = (a-b for a, b in zip(core, bg))
    vr, vg, vb = (a-b for a, b in zip(p, bg))
    dot = dr*vr + dg*vg + db*vb
    base = dr*dr + dg*dg + db*db
    if base < MIN_SQUARED or dot <= 0 or dot > base * INK_OVER:
        return 0
    if dot**2 < INK_DIRECTION**2 * base * (vr*vr + vg*vg + vb*vb):
        return 0
    if dist(p, bg) - dot**2 / base > max(FLAT, base * INK_CUT**2):
        return 0
    return min(1., dot / base)


def gradient(paper, other, core):
    # Remove the gradient direction when the core falls between the two
    # papers. As in LocalInk, only accept pixels in their RGB triangle.
    axis = dist(paper, other)
    stroke = dist(paper, core)
    along = (axis + stroke - dist(other, core)) / 2
    normal = stroke - along**2 / axis if axis else 0
    if along <= stroke or normal < MIN_SQUARED:
        return None

    def amount(p):
        length = dist(paper, p)
        shade = (axis + length - dist(other, p)) / 2
        ink = (stroke + length - dist(core, p)) / 2
        a = (ink - shade * along / axis) / normal
        b = (shade - a * along) / axis
        if b < -NO_INK or a + b > 1 + NO_INK or not -NO_INK <= a <= 1 + NO_INK:
            return None
        if length - a * ink - b * shade > FLAT:
            return None
        return max(0., min(1., a))

    return amount


def restore_crossbars(sub, w, paper, core, con, excluded):
    """The same two stems on exposed paper tell us whether a flat patch joins their edges."""
    for row in range(0, len(sub), w):
        left = None
        for right in range(row, row + w):
            if con[right] < 1 - INK_CUT or dist(sub[right], core) > FLAT:
                continue
            start, left = left, right
            # A paper sample needs three pixels between the two antialiased edges.
            if start is None or right - start < 6:
                continue
            if excluded is not None and any(excluded[start:right+1]):
                continue
            a, b = start + 1, right - 1
            first, last = coverage(paper, core, sub[a]), coverage(paper, core, sub[b])
            fringe = sub[a] if first <= last else sub[b]
            edge = min(first, last)
            if edge < INK_CUT or all(dist(sub[k], paper) <= FLAT for k in range(a + 1, b)):
                continue

            def exposed(step):
                offset = step
                while 0 <= start + offset < len(sub):
                    if any(dist(sub[i], sub[i + offset]) > FLAT for i in (start, a, b, right)):
                        break
                    if all(dist(sub[k + offset], paper) <= FLAT for k in range(a + 1, b)):
                        return True
                    offset += step
                return False

            if not (exposed(-w) and exposed(w)):
                continue
            # A detached patch or a dip below the fringe is paper. In either case
            # the unchanged edges still belong to their stems. Never lower valid local coverage.
            con[a], con[b] = max(con[a], first), max(con[b], last)
            values = [coverage(paper, core, sub[k]) for k in range(a + 1, b)]
            if all(v >= edge or dist(sub[i], fringe) <= FLAT for i, v in enumerate(values, a + 1)):
                for i, v in enumerate(values, a + 1):
                    con[i] = max(con[i], v)


def local_ink(sub, w, color, excluded=None):
    supported = (p for i, p in enumerate(sub) if (excluded is None or not excluded[i]) and
                 ((i >= w and dist(p, sub[i-w]) <= FLAT) or (i % w and dist(p, sub[i-1]) <= FLAT)))
    core = min(supported, key=lambda p: dist(p, color), default=None)
    if core is None:
        return None
    spans = paper_spans(sub, w, core)
    paper = background(sub)
    limit = dist(paper, core)
    for y, line in enumerate(spans):
        far = max((dist(sub[i], core) for i, _ in line), default=0)
        spans[y] = [(i, j) for i, j in line if 4 * dist(sub[i], core) >= min(far, limit)]

    def beside(i, j, fits):
        for step in (-w, w):
            run = 0
            for k in range(i, j):
                run = run + 1 if 0 <= k+step < len(sub) and fits(sub[k+step]) else 0
                if run == 3:
                    return True
        return False

    def soft_edge(i, j):
        shade, far = sub[i], dist(sub[i], core)
        return (4 * far < limit and beside(i, j, lambda p: 4 * dist(p, core) < far) and
                not beside(i, j, lambda p: dist(p, shade) <= FLAT))

    def ends(line):
        return line if len(line) != 1 or line[0][0] % w == 0 or line[0][1] % w == 0 else []

    # The soft last row of a letter isn't paper (#5554): it lies on a full stroke, and doesn't go on in the next row as paper
    # does. Without any paper left, a text is read as it was.
    firm = [ends([(i, j) for i, j in line if not soft_edge(i, j)]) for line in spans]
    spans = firm if any(firm) else [ends(line) for line in spans]
    supported = [y for y, line in enumerate(spans) if line]
    # With no flat triples on a horizontal ramp, require support from every column.
    stripes = [vertical_paper(sub, w, x, color, None) for x in range(w)]
    if not supported and not all(stripes):
        return None
    other = max((sub[i] for line in spans for i, _ in line), key=lambda p: dist(p, paper), default=None)
    project = gradient(paper, other, core) if other is not None else None

    con = [0.] * len(sub)
    for y, line in enumerate(spans if supported else ()):
        source = y if line else min(supported, key=lambda s: abs(s-y))
        row = source * w
        left = None
        for i, j in spans[source] + [(row+w, row+w)]:
            right = i if i < row+w else None
            flat = left is not None and right is not None and dist(sub[left], sub[right]) <= FLAT
            for k in range(row if left is None else left+1, i):
                if (left is not None and right is not None and right == left + 2 and
                        dist(sub[left], sub[right]) > FLAT and dist(sub[y*w+k-row], core) > FLAT):
                    continue
                side = right if left is None or (right is not None and right-k < k-left) else left
                bg = sub[side]
                if aligned(bg, color, core):
                    ix = y*w + k-row
                    value = project(sub[ix]) if project and not flat else None
                    con[ix] = coverage(bg, core, sub[ix]) if value is None else value
            if source != y:
                for k in range(i, j):
                    ix = y*w + k-row
                    if aligned(sub[k], color, core):
                        con[ix] = coverage(sub[k], core, sub[ix])
            left = j-1
    # Trust interpolation under a stroke only when visible horizontal paper
    # agrees. A horizontal band can otherwise look like a vertical gradient.
    if all(stripes[k % w] and dist(sub[k], stripes[k % w](y)) <= FLAT
           for y, line in enumerate(spans) for i, j in line for k in range(i, j)):
        for x, stripe in enumerate(stripes):
            if stripe is None:
                continue
            for y in range(len(spans)):
                bg = stripe(y)
                k = y*w+x
                con[k] = coverage(bg, core, sub[k]) if aligned(bg, color, core) else 0.
    if excluded is not None:
        for i, remove in enumerate(excluded):
            if remove:
                con[i] = 0.
    for i, amount in enumerate(con):
        if INK_CUT <= amount < 0.5:
            y, x = divmod(i, w)
            if not any(con[row*w+col] >= 0.5 for row in range(max(0, y-1), min(len(spans), y+2))
                       for col in range(max(0, x-1), min(w, x+2))):
                con[i] = 0.
    if aligned(paper, color, core):
        restore_crossbars(sub, w, paper, core, con, excluded)
    return (con, bool(supported)) if max(con) >= 0.5 else None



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
        return None
    sub = [im.getpixel((xx, yy)) for yy in range(y, y + h) for xx in range(x, x + w)]

    def outside(dx, dy):
        return im.getpixel((x + dx, y + dy)) if 0 <= x + dx < im.width and 0 <= y + dy < im.height else None

    return sub, w, color, outside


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


class Strokes:
    """A shared strip stays ink even when only one crop falls below half contrast."""

    def __init__(self, peer=None):
        self.peer = peer
        self.ambiguous = False
        self.ink = None
        self.width = self.height = 0

    def contains(self, x, y):
        return (self.ink is not None and 0 <= x < self.width and 0 <= y < self.height
                and self.ink(y * self.width + x))

    def keep(self, x, y, width, height):
        self.ambiguous = True
        other = self.peer
        if other is None:
            return True

        # Even a shorter bar shares ink. Exclude nearby stems common to both crops.
        for row in range(y - 2, y + height + 2):
            for col in range(x - 2, x + width + 2):
                inside = x <= col < x + width and y <= row < y + height
                if other.contains(col, row) and (inside or not self.contains(col, row)):
                    return True
        return False


def remove_panels(sub, w, bg, con, peak, excluded, outside, strokes):
    """Remove flat strips too narrow for paper_spans, preserving split stems and AA beside a core."""
    def paper(i):
        return dist(sub[i], bg) <= FLAT

    def ink(i):
        return con[i] >= peak * INK_CUT and (excluded is None or not excluded[i])

    if strokes is not None:
        strokes.ink, strokes.width, strokes.height = ink, w, len(sub) // w
    core = peak * (1 - INK_CUT)

    def clear_beyond(i, dx, dy, shade):
        # Trace the fringe outside the crop without adding to its measured mass.
        y, x = divmod(i, w)
        while True:
            x += dx
            y += dy
            pixel = outside(x, y)
            if pixel is None or dist(pixel, shade) > FLAT:
                return pixel is None or dist(pixel, bg) <= FLAT

    def clear_side(start, end, step, bar):
        nonlocal follows_stem
        x = start % w
        rows = range(start, end, w)
        if not 0 <= x + step < w:
            return all(clear_beyond(i, step, 0, sub[start]) for i in rows)

        def fringe(i):
            return (0 <= x + 2 * step < w and 0 <= i < len(sub) and ink(i + step) and ink(i + 2 * step)
                    and con[i + step] < core <= con[i + 2 * step])

        def ramp(i):
            return fringe(i) and con[start] <= con[i + step]

        if all(paper(i + step) for i in rows):
            def clear(i, dy):
                return not 0 <= i < len(sub) or paper(i + step) or (ramp(i) and ramp(i + dy))

            return clear(start - w, -w) and clear(end, w)
        if bar and (fringe(start - w) or fringe(end)) and all(fringe(i) for i in rows):
            return True
        if ramp(start - w) or ramp(end):
            return all(paper(i + step) or ramp(i) for i in rows)
        follows_stem = True
        return all(ramp(i) for i in rows)

    for first in range(len(sub)):
        if not ink(first) or con[first] >= peak / 2 or first >= w and not paper(first - w):
            continue
        shade = sub[first]
        x = first % w

        def same(i):
            return ink(i) and dist(sub[i], shade) <= FLAT and (i < w or paper(i - w))

        if x and same(first - 1):
            continue
        width = 1
        while x + width < w and same(first + width):
            width += 1
        end = first
        split_stem = False
        while end < len(sub):
            row = range(end, end + width)
            if not all(ink(i) and dist(sub[i], shade) <= FLAT for i in row):
                break
            if width == 2 and sum(con[i] for i in row) >= core:
                split_stem = True
            end += w
        if end == first or end < len(sub) and not all(paper(i) for i in range(end, end + width)):
            continue
        if first < w and not all(clear_beyond(i, 0, -1, shade) for i in range(first, first + width)):
            continue
        if end >= len(sub) and not all(clear_beyond(i, 0, 1, shade) for i in range(end - w, end - w + width)):
            continue
        # Keep a detached dot or accent aligned with its stem.
        if any(ink(i) for x in range(first, first + width)
               for i in range(x % w, len(sub), w) if not first <= i < end):
            continue

        def core_in(columns):
            return any(ink(i) and con[i] >= core and i % w in columns for i in range(len(sub)))

        def interior():
            return core_in(range(x)) and core_in(range(x + width, w))

        bar = width > 1 and end - first <= 2 * w and interior()
        if split_stem and not bar:
            continue
        follows_stem = False
        if not clear_side(first, end, -1, bar) or not clear_side(first + width - 1, end + width - 1, 1, bar):
            continue
        vertical = width == 1 and end - first > w
        if bar or (vertical or follows_stem) and interior():
            if strokes is None or strokes.keep(x, first // w, width, (end - first) // w):
                continue
        for k in range(first, end, w):
            con[k:k+width] = [0.] * width


def measure(data, local, details, excluded=None, strokes=None):
    sub, w, color, outside = data
    bgc = background(sub)
    bg = luma(bgc)
    con = [abs(luma(p) - bg) / 255 for p in sub]
    tc = abs(luma(color) - bg) / 255
    for i, p in enumerate(sub):
        if not aligned(bgc, color, p) or con[i] > tc * INK_OVER:
            con[i] = 0
    peak = min(tc, max(con))
    if not local and peak >= NO_INK:
        remove_panels(sub, w, bgc, con, peak, excluded, outside, strokes)
    mass, first, last, columns, weight = summarize(con, w, peak)
    if local:
        result = local_ink(sub, w, color, excluded)
        if result is None:
            return None
        coverage_map, has_flat_patch = result
        measured = summarize(coverage_map, w, 1.)
        if mass and has_flat_patch:
            weight = measured[-1]
        else:
            mass, first, last, columns, weight = measured
    if not mass:
        return None
    if details:
        return mass, first, last, columns, weight
    return {'peak': round(peak, 3), 'mass': round(mass, 2), 'width': last-first+1, 'weight': weight,
            'paper': 'local' if local else 'flat'}


def profile(im, box, color, details=False):
    data = crop(im, box, color)
    return measure(data, textured(*data[:3]), details) if data else None


def same_picture(a, b):
    """Whether two runs' boxes, over both images at one place, hold the same pixels within FLAT: on the screen, or box on box.

    A row over a gradient takes its paper from the nearest sample, so a pixel two levels off that tips one sample over a cut
    can move a run's weight by several percent. The same picture has one weight, whichever samples each side kept (#3458)."""
    (left, lb, _), (right, rb, _) = a, b
    for dx, dy in ((0, 0), (rb[0] - lb[0], rb[1] - lb[1])):
        x, y = min(lb[0], rb[0] - dx), min(lb[1], rb[1] - dy)
        x2, y2 = max(lb[0] + lb[2], rb[0] - dx + rb[2]), max(lb[1] + lb[3], rb[1] - dy + rb[3])
        if min(x, y, x + dx, y + dy) < 0 or max(x2 - left.width, y2 - left.height, x2 + dx - right.width, y2 + dy - right.height) > 0:
            continue
        if all(dist(left.getpixel((i, j)), right.getpixel((i + dx, j + dy))) <= FLAT for j in range(y, y2) for i in range(x, x2)):
            return True
    return False


def paired(a, b, details=False, excluded=(None, None)):
    """None means no measurable pair. The Kotlin report also carries the reason for missing ink."""
    left, right = crop(*a), crop(*b)
    if not left or not right:
        return None
    local = textured(*left[:3]) or textured(*right[:3])

    def read(web_ink, vitro_ink):
        web = measure(left, local, details, excluded[0], web_ink)
        vitro = measure(right, local, details, excluded[1], vitro_ink)
        return None if web is None or vitro is None else (web, vitro)

    def settled(pair):
        if not pair or not local or not same_picture(a, b):
            return pair
        web, vitro = pair
        return web, (*vitro[:-1], web[-1]) if details else {**vitro, "weight": web["weight"]}

    def difference(pair, reverse):
        a, b = (item[-1] if details else item["weight"] for item in pair)
        x, y = (b, a) if reverse else (a, b)
        return abs(y / x - 1) if x > 0 else 0

    web_ink, vitro_ink = Strokes(), Strokes()
    original = read(web_ink, vitro_ink)
    if not (web_ink.ambiguous or vitro_ink.ambiguous) or original is None:
        return settled(original)
    clean = read(Strokes(vitro_ink), Strokes(web_ink))
    # Keep the measured ink if swapping the crops would change which reading wins.
    if clean and all(difference(clean, rev) > difference(original, rev) for rev in (False, True)):
        return settled(clean)
    return settled(original)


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

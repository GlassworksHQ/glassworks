#!/usr/bin/env python3
"""Where each text's glyphs start and end vertically, on both sides of a device parity run, for one card at one width.

Touches: nothing but its inputs. Read-only, no network, no device. Pass a device run's folder (`device.sh --out`, or one
shard of a CI run's artifacts) and treat it as data.

    python3 -I tools/vitro-parity/debug/text_ink.py <run folder> <case> <width>

For each text both dumps hold, the first and last pixel row (card-relative device px) whose pixels differ from the
card's background by more than a threshold, inside the text's box, and Vitro's offset from the web's. The dumps' text
boxes come from each engine's own font metrics (Gecko's glyph box for 14 px Inter is 25 px, Android's 27), so a box's
top doesn't say where the glyphs are; their ink does. Used for the entities card's rows (vitro-device-parity.md, "The
entities card's rows at their unrounded heights"): a text a px high in one row of five.
"""
import collections
import glob
import json
import os
import sys

from PIL import Image

THRESHOLD = 120  # summed |RGB| difference from the background that counts as ink


def ink(root, case, width):
    for path in glob.glob(os.path.join(root, '**', 'batch.json'), recursive=True):
        folder = os.path.dirname(path)
        with open(path, encoding='utf-8') as f:
            batch = json.load(f)
        sections = [i for i, s in enumerate(batch['sections']) if s['case'] == case and s['width'] == width]
        if not sections:
            continue
        section = sections[0]
        out = collections.defaultdict(lambda: collections.defaultdict(list))
        for side, scale in (('web', 1.5), ('vitro', 1)):
            with open(os.path.join(folder, f'{side}.json'), encoding='utf-8') as f:
                dump = json.load(f)['dump']
            slot = next(s for s in dump['slots'] if s['section'] == section)
            img = Image.open(os.path.join(folder, f'{side}.png')).convert('RGB')
            ox, oy = slot['x'] * scale, slot['y'] * scale
            for t in dump['texts']:
                b = t['box']
                x0, y0 = b['x'] * scale, b['y'] * scale
                x1, y1 = (b['x'] + b['w']) * scale, (b['y'] + b['h']) * scale
                if not (ox <= x0 < ox + slot['w'] * scale and oy <= y0 < oy + slot['h'] * scale):
                    continue
                bg = img.getpixel((int(ox) + 6, max(0, int(y0) - 1)))
                rows = [y for y in range(int(y0) - 4, int(y1) + 4)
                        if any(sum(abs(a - c) for a, c in zip(img.getpixel((x, y)), bg)) > THRESHOLD
                               for x in range(int(x0) + 1, int(x1) - 1))]
                if rows:
                    out[t['visible']][side].append((rows[0] - oy, rows[-1] - oy))
        return out
    return None


def main():
    if len(sys.argv) != 4:
        print(__doc__.strip().split('\n\n')[2])
        sys.exit(2)
    found = ink(sys.argv[1], sys.argv[2], int(sys.argv[3]))
    if found is None:
        sys.exit(f'no screen holds {sys.argv[2]} at {sys.argv[3]}')
    for text, sides in found.items():
        web, vitro = sides.get('web', []), sides.get('vitro', [])
        offsets = [round(v[0] - w[0]) for w, v in zip(web, vitro)]
        print(f'{text[:18]:18} web {web}  vitro {vitro}  vitro - web {offsets}')


if __name__ == '__main__':
    main()

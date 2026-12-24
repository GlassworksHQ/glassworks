#!/usr/bin/env python3
"""Where each text's box lies, on both sides of a device parity run, for one card at one width.

Touches: nothing but its inputs. Read-only, no network, no device. Pass a device run's folder (`device.sh --out`, or one
shard of a CI run's artifacts) and treat it as data.

    python3 -I tools/vitro-parity/debug/text_boxes.py <run folder> <case> <width>

For each text both dumps hold, its box's top and height (card-relative device px), unrounded. GeckoView's box for a
line of text is its content area, the font's ascent and descent in whole device px (26 px for 14 px Roboto at 1.5, 20 of
them above the baseline; 25 for Inter, 20 above), at the position layout gave it before any snapping, so the web's box
top plus the ascent is the text's exact baseline, which Gecko draws on the nearest device px. Vitro's box is Android's.
Used for the entities card's two-line rows (vitro-device-parity.md, "Text baselines from a row's unrounded top"),
where the glyphs' ink (`text_ink.py`) mixes capitals, ascenders and figures that start at different heights.
"""
import glob
import json
import os
import sys


def boxes(root, case, width):
    for path in glob.glob(os.path.join(root, '**', 'batch.json'), recursive=True):
        folder = os.path.dirname(path)
        with open(path, encoding='utf-8') as f:
            batch = json.load(f)
        sections = [i for i, s in enumerate(batch['sections']) if s['case'] == case and s['width'] == width]
        if not sections:
            continue
        out = []
        for side, scale in (('web', 1.5), ('vitro', 1)):
            with open(os.path.join(folder, f'{side}.json'), encoding='utf-8') as f:
                dump = json.load(f)['dump']
            slot = next(s for s in dump['slots'] if s['section'] == sections[0])
            index = dump['slots'].index(slot)
            for t in dump['texts']:
                if t['slot'] != index:
                    continue
                b = t['box']
                out.append((side, t['visible'], (b['y'] - slot['y']) * scale, b['h'] * scale, (b['x'] - slot['x']) * scale))
        return out
    return None


def main():
    if len(sys.argv) != 4:
        print(__doc__.strip().split('\n\n')[2])
        sys.exit(2)
    found = boxes(sys.argv[1], sys.argv[2], int(sys.argv[3]))
    if found is None:
        sys.exit(f'no screen holds {sys.argv[2]} at {sys.argv[3]}')
    for side, text, top, height, left in found:
        print(f'{side:5} {text[:18]:18} top {top:8.3f}  height {height:6.3f}  left {left:7.2f}')


if __name__ == '__main__':
    main()

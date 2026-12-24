#!/usr/bin/env python3
"""How far each text moved between two device parity runs' web captures of one screen, across.

Touches: nothing but its inputs. Read-only, no network, no device. Needs Pillow and numpy. Pass two copies of one
screen's folder (`<run>/build/vitro-parity-device/<batch>`, from `device.sh --out` or a CI shard's artifact) and treat
them as data.

    python3 -I tools/vitro-parity/debug/web_shift.py <reference batch folder> <other batch folder> [--side web|vitro]

For each text box in the other run's dump (CSS px, at its `dpr`), both runs' captures are cropped there, and the
reference's crop is shifted across by -1.5 to 1.5 device px in 0.05 steps (linear interpolation along each row). The
script prints the shift that leaves the least mean difference, and that difference, next to the difference with no
shift at all. A text that moved by a fraction of a device pixel between runs, with the same layout in both dumps, shows
up as a clean shift with little left over. That's how `locale-fr-clock`'s date at 324 px was found 2 and 3 of HA's
marquee steps (0.25 device px each) left of where it stood in the passing runs (vitro-device-parity.md, "The French
clock's date line").
"""
import json
import os
import sys

import numpy as np
from PIL import Image


def shifted(a, dx):
    """[a] moved right by [dx] px (fractional), each row interpolated linearly; edges repeat."""
    xs = np.arange(a.shape[1], dtype=float)
    return np.stack([np.interp(xs - dx, xs, row) for row in a])


def main(argv):
    if len(argv) < 2:
        sys.exit(__doc__)
    ref, other = argv[0], argv[1]
    side = argv[argv.index('--side') + 1] if '--side' in argv else 'web'
    a = np.asarray(Image.open(os.path.join(ref, f'{side}.png')).convert('L'), dtype=float)
    b = np.asarray(Image.open(os.path.join(other, f'{side}.png')).convert('L'), dtype=float)
    dump = json.load(open(os.path.join(other, f'{side}.json')))['dump']
    # Web boxes are CSS px; Vitro's are device px already.
    scale = dump.get('dpr', 1.5) if side == 'web' else 1.0
    steps = np.round(np.arange(-1.5, 1.5001, 0.05), 2)
    for t in dump.get('texts', []):
        box = t['box']
        x0 = int(box['x'] * scale) - 8
        x1 = int((box['x'] + box['w']) * scale) + 8
        y0 = int(box['y'] * scale) - 4
        y1 = int((box['y'] + box['h']) * scale) + 4
        ca, cb = a[y0:y1, x0:x1], b[y0:y1, x0:x1]
        if ca.size == 0 or ca.shape != cb.shape:
            continue
        # The crop's 4 px margins are left out of the score: a shift pulls the edge in from outside it.
        diffs = [np.abs(shifted(ca, dx) - cb)[:, 4:-4].mean() for dx in steps]
        k = int(np.argmin(diffs))
        print(f"slot {t['slot']:>2} {t.get('visible', t['text'])[:24]:24s} unshifted {np.abs(ca - cb).mean():5.2f}  "
              f"best {steps[k]:+.2f} device px, then {diffs[k]:5.2f}")


if __name__ == '__main__':
    main(sys.argv[1:])

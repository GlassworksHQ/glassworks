#!/usr/bin/env python3
"""Reads a downloaded device-run report (the `vitro-parity-<n>` artifacts of a CI run) without a device.

Touches: nothing but its inputs. Read-only, no network, no device, no HA. Pass the folder the artifacts were downloaded
into (one subfolder per shard, as `gh run download <run> -p 'vitro-parity-*' -D <dir>` writes them) and treat it as data.

    python3 -I tools/vitro-parity/debug/device-dump-read.py slot <dir> <case> <width>
        Both engines' view of one card: its slot, and the text runs (visible text, lines, box, size, weight) of each
        side, from the shard whose screen holds it. Boxes are CSS px on the web side and device px on Vitro's.
    python3 -I tools/vitro-parity/debug/device-dump-read.py widths <dir>
        Pairs every single-line text run of a Google Sans / Inter page (the Vitro Glass theme's font list) between the
        two sides by slot and text, and prints how much wider Vitro's box is than the web's, per size and weight, in
        device px (docs/research/vitro-device-parity.md, "The date card's lines": only 15 px at weight 400 stood out).
"""
import collections
import glob
import json
import os
import sys

DENSITY = 1.5  # the device run's canvas


def batches(root):
    for path in glob.glob(os.path.join(root, '**', 'batch.json'), recursive=True):
        with open(path, encoding='utf-8') as f:
            batch = json.load(f)
        folder = os.path.dirname(path)
        try:
            with open(os.path.join(folder, 'web.json'), encoding='utf-8') as f:
                web = json.load(f)['dump']
            with open(os.path.join(folder, 'vitro.json'), encoding='utf-8') as f:
                vitro = json.load(f)['dump']
        except (OSError, KeyError, ValueError):
            continue
        yield batch, web, vitro


def slot(root, case, width):
    for batch, web, vitro in batches(root):
        for i, section in enumerate(batch.get('sections') or []):
            if section['case'] != case or section['width'] != int(width):
                continue
            print('batch', batch['id'], 'section', i)
            for name, dump in (('web (CSS px)', web), ('vitro (device px)', vitro)):
                print('==', name, json.dumps(dump['slots'][i]))
                for t in dump.get('texts', []):
                    if t.get('slot') == i:
                        print('  ', json.dumps({k: t.get(k) for k in ('text', 'visible', 'lines', 'ellipsized', 'box', 'size', 'weight', 'view')}))


def widths(root):
    pairs = collections.defaultdict(list)
    for _, web, vitro in batches(root):
        vt = collections.defaultdict(list)
        for t in vitro.get('texts', []):
            vt[(t['slot'], t['text'])].append(t)
        for t in web.get('texts', []):
            if 'Google Sans' not in t.get('family', '') or t['lines'] != 1 or t.get('ellipsized') or not t.get('box'):
                continue
            found = vt.get((t['slot'], t['text']), [])
            if len(found) != 1:
                continue
            v = found[0]
            if not v.get('box') or v['lines'] != 1 or v['visible'] != t['visible']:
                continue
            pairs[(t['size'], t['weight'])].append((v['box']['w'] - t['box']['w'] * DENSITY, len(t['text']), t['text']))
    for key in sorted(pairs):
        rows = pairs[key]
        mean = sum(r[0] for r in rows) / len(rows)
        per_char = sum(r[0] / r[1] for r in rows) / len(rows)
        print(f'size {key[0]:>6} weight {key[1]}: n={len(rows):>4}  mean {mean:+.2f} px  per char {per_char:+.3f}  e.g. {rows[0][2][:24]!r}')


if __name__ == '__main__':
    if len(sys.argv) == 5 and sys.argv[1] == 'slot':
        slot(sys.argv[2], sys.argv[3], sys.argv[4])
    elif len(sys.argv) == 3 and sys.argv[1] == 'widths':
        widths(sys.argv[2])
    else:
        sys.exit(__doc__)

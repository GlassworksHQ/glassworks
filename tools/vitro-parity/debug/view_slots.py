#!/usr/bin/env python3
"""Which card of a whole-view screen differs, slot by slot (MIT).

For one whole-view screen of a device parity run (`device.sh --out <dir>`, a `b…` folder whose batch.json has no
`sections`: `d-*` and `r-*` cases), pairs the web's and Vitro's slots in order and prints each one's box on both sides
(device px), the share of its crop whose luma differs by more than 24, and each side's mean color. A card whose
colors differ shows in the means; a card a device px off shows in the boxes. Used for the views' media control cover
(vitro-device-parity.md, "The whole views, the clock's seconds and media control under the held clock").

Touches: nothing but its inputs. Read-only, no device, no network. Needs Pillow.

    python3 -I tools/vitro-parity/debug/view_slots.py <out>/b002
"""
import json
import sys

from PIL import Image, ImageChops


def main(b):
    web = json.load(open(b + '/web.json'))
    vit = json.load(open(b + '/vitro.json'))
    wd, vd = web['dump'], vit['dump']
    dpr = wd.get('dpr', web['screen']['density'])
    vx, vy = wd.get('viewX', 0), wd.get('viewY', 0)
    W = Image.open(b + '/web.png').convert('RGB')
    V = Image.open(b + '/vitro.png').convert('RGB')

    def web_px(o):
        return [round(o['x'] * dpr) + vx, round(o['y'] * dpr) + vy, round(o['w'] * dpr), round(o['h'] * dpr)]

    def mean(im, r):
        return im.crop((r[0], r[1], r[0] + r[2], r[1] + r[3])).resize((1, 1), Image.BOX).getpixel((0, 0))

    for i, (ws, vs) in enumerate(zip(wd['slots'], vd['slots'])):
        a = web_px(ws)
        c = [vs['x'], vs['y'], vs['w'], vs['h']]
        w, h = max(a[2], c[2]), max(a[3], c[3])
        diff = ImageChops.difference(W.crop((a[0], a[1], a[0] + w, a[1] + h)).convert('L'),
                                     V.crop((c[0], c[1], c[0] + w, c[1] + h)).convert('L'))
        share = sum(1 for p in diff.getdata() if p > 24) / (w * h)
        print(f"{i:2d} {ws.get('type', '')[:22]:22s} {vs.get('type', '')[:24]:24s} web {a} vitro {c} "
              f"differs {share:.3f} mean {mean(W, a)} {mean(V, c)}")
    if len(wd['slots']) != len(vd['slots']):
        print('slot counts differ:', len(wd['slots']), len(vd['slots']))


if __name__ == '__main__':
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])

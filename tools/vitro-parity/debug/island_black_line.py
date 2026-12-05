#!/usr/bin/env python3
"""Where each island of a device-parity screen turns pure black, read from Vitro's capture (MIT).

For every island slot on screen in a screen's `vitro.json` (a downloaded `vitro-parity-N` artifact, `<screen>/`), the
slot's rect in device px and the first row from which pure black (#000000) runs down to the slot's bottom, sampled
every third px across inside the 8 dp inset, as `IslandComposite` tests it. An island composited only down to a line
shows that row a fixed distance under its top: 240 device px (160 CSS px at 1.5), the island's first height before its
card reported a size, on `b140` (vitro-device-parity.md, "A screen of twelve chart islands"). An island stuck at that
height (a card error the panel never heard, #1514) is a slot only 240 px tall instead.

Touches: nothing but the two files it reads. No device, no network. Needs Pillow. Run it with -I on downloaded data.

    python3 -I tools/vitro-parity/debug/island_black_line.py /tmp/shard8/build/vitro-parity-device/b140
"""
import json
import os
import sys

from PIL import Image

INSET = 12  # 8 dp at the run's density 1.5


def main(screen):
    v = json.load(open(os.path.join(screen, "vitro.json")))
    img = Image.open(os.path.join(screen, "vitro.png")).convert("RGB")
    w_img, h_img = img.size
    px = img.load()
    missed = set(v.get("missedIslands") or [])
    print("slot      x      y      w      h  black from  under the top  missed")
    for i, s in enumerate(v["dump"]["slots"]):
        if not s.get("island") or s.get("islandsShown", 1) == 0:
            continue
        x0, y0 = s["x"] + INSET, s["y"] + INSET
        x1, y1 = min(w_img, s["x"] + s["w"] - INSET), min(h_img, s["y"] + s["h"] - INSET)
        black = None
        y = y1 - 1
        while y >= y0 and all(px[x, y] == (0, 0, 0) for x in range(x0, x1, 3)):
            black = y
            y -= 1
        under = "" if black is None else black - s["y"]
        print(f"{i:4} {s['x']:6} {s['y']:6} {s['w']:6} {s['h']:6}  {'' if black is None else black:>10}  {under:>13}  {'yes' if i in missed else ''}")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])

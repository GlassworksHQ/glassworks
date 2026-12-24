#!/usr/bin/env python3
"""Gecko's text width rule against what GeckoView measured (MIT): docs/research/vitro-gecko-text-advances.md.

  python3 -m venv /tmp/hb && /tmp/hb/bin/pip install uharfbuzz==0.51.1
  /tmp/hb/bin/python -I tools/vitro-parity/text-advances/predict.py OUT_DIR/web.json OUT_DIR/android.json \
      FONTS_DIR [--dpr 1.5]

FONTS_DIR holds the emulator's own Roboto-Regular.ttf and Roboto-Medium.ttf (`adb pull /system/fonts/...`); keep them
out of the repo. For each string GeckoView measured (serve.py), it predicts the width with Gecko's rule:

  - the font size as FreeType gets it, in 26.6 fixed point (gfxFT2FontBase.cpp, FT_Set_Char_Size(mFTSize * 64 + 0.5));
  - shaped by HarfBuzz word by word, since Gecko's word cache shapes each word and each space on its own, so there's
    no kerning across a space;
  - each glyph's advance (kerning included) rounded to app units, floor(au * advance + 0.5) with au = 60 / dpr app
    units per device px (gfxHarfBuzzShaper.cpp, SetGlyphsFromRun: no pixel rounding on Android, where
    RequiresLinearZoom() turns hinted metrics off);

and the same rule on Android's own per-glyph widths (Paint.getTextWidths, as Vitro measures), then prints how far each
is from GeckoView's width, in device px.

Touches: reads the three paths only.
"""
import argparse
import json
import math
import os
import re

import uharfbuzz as hb

p = argparse.ArgumentParser()
p.add_argument('web')
p.add_argument('android')
p.add_argument('fonts')
p.add_argument('--dpr', type=float, default=1.5)
a = p.parse_args()

AU = round(60 / a.dpr)
web = json.load(open(a.web))
android = {(r['w'], round(r['sz'], 2), r['s']): r for r in json.load(open(a.android))['rows']}
fonts = {}
for weight, name in ((400, 'Roboto-Regular.ttf'), (500, 'Roboto-Medium.ttf')):
    fonts[weight] = hb.Font(hb.Face(hb.Blob.from_file_path(os.path.join(a.fonts, name))))


def shape(s, weight, px):
    f = fonts[weight]
    f.scale = (int(round(px * 65536)),) * 2
    buf = hb.Buffer()
    buf.add_str(s)
    buf.guess_segment_properties()
    hb.shape(f, buf, {})
    return [g.x_advance / 65536 for g in buf.glyph_positions]


def gecko(advances):
    return sum(math.floor(AU * x + 0.5) for x in advances) / AU


rule, mine = [], []
print(f"{'weight':>6} {'css px':>6}  {'string':44} {'GeckoView':>10} {'rule':>10} {'Android':>10} {'rule on Android':>15}")
for r in web['rows']:
    if r['fam'] != 'Roboto':
        continue
    px = math.floor(r['sz'] * a.dpr * 64 + 0.5) / 64
    words = re.findall(r' |[^ ]+', r['s'])
    predicted = gecko([x for w in words for x in shape(w, r['w'], px)])
    k = android[(r['w'], round(r['sz'], 2), r['s'])]
    on_android = gecko(k['cssWidths'])
    g = r['width'] * a.dpr
    rule.append(abs(predicted - g))
    mine.append(abs(on_android - g))
    print(f"{r['w']:>6} {r['sz']:>6}  {r['s'][:44]:44} {g:10.3f} {predicted:10.3f} {sum(k['cssWidths']):10.3f} {on_android:15.3f}")
n = len(rule)
print(f'\n{n} strings. Rule from the font: {sum(e < 0.001 for e in rule)} exact, worst {max(rule):.3f} px. '
      f'Rule on Android\'s widths: {sum(e < 0.001 for e in mine)} exact, worst {max(mine):.3f} px.')

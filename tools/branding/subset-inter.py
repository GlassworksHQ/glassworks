#!/usr/bin/env python3
"""Make the Inter the panel's own pages load (Manage, the QR pages) from the app's font.

Usage: python3 tools/branding/subset-inter.py
Needs: pip install fonttools==4.69.1 brotli==1.2.1

Reads core/src/main/res/font/inter.ttf and writes core/src/main/assets/manage/inter.woff2: the Latin letters, figures
and signs of the app's languages (PageShell.FONT_RANGE), both axes kept. Anything else falls back to the browser's own
font. After a run, put the printed name in PageShell.FONT: browsers keep the file for a year, so a new one needs a new
address (PageFontTest fails until then).
"""
import hashlib
import re
from pathlib import Path

from fontTools import subset
from fontTools.ttLib import TTFont

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / 'core/src/main/res/font/inter.ttf'
OUT = ROOT / 'core/src/main/assets/manage/inter.woff2'
SHELL = ROOT / 'core/src/main/java/dev/glassworks/web/PageShell.kt'


def main():
    ranges = re.search(r'FONT_RANGE = "([^"]+)"', SHELL.read_text(encoding='utf-8')).group(1)
    font = TTFont(SOURCE, recalcTimestamp=False)
    options = subset.Options()
    options.flavor = 'woff2'
    options.hinting = False
    options.layout_features = ['kern', 'liga', 'calt', 'ccmp', 'locl', 'mark', 'mkmk', 'tnum']
    options.name_IDs = [0, 1, 2, 3, 5, 13, 14]  # the copyright and the licence stay in the file
    s = subset.Subsetter(options)
    s.populate(unicodes=subset.parse_unicodes(ranges.replace('U+', '')))
    s.subset(font)
    font.flavor = 'woff2'
    font.save(OUT)
    data = OUT.read_bytes()
    print(f'{len(data)} bytes: /manage/font/inter-{hashlib.sha256(data).hexdigest()[:8]}.woff2')


if __name__ == '__main__':
    main()

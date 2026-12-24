#!/usr/bin/env python3
"""Where each engine draws a calendar card's "+N" links, by their glyphs' ink rows (MIT).

For one screen of a device parity run (`device.sh --out <dir>`, a `b…` folder with web.png, vitro.png and both dumps),
pairs each "+N" text run of [case] between HA's render and Vitro's by position and prints, per card width, the "+"
glyph's ink centroid row, its first and last ink rows on each side, and Vitro's offset in device px. Used for the
narrow month's one-row-low links (vitro-device-parity.md, "Calendar and media control transitions").

Touches: nothing but its inputs. Read-only, no device, no network. Needs Pillow.

    python3 -I tools/vitro-parity/debug/link_rows.py <out>/b000 s-calendar-base
"""
import json
import sys

from PIL import Image
D=sys.argv[1]; case=sys.argv[2]
B=json.load(open(f"{D}/batch.json"))["sections"]
W=json.load(open(f"{D}/web.json"))["dump"]; V=json.load(open(f"{D}/vitro.json"))["dump"]
wi=Image.open(f"{D}/web.png").convert("L"); vi=Image.open(f"{D}/vitro.png").convert("L")
def ink_rows(im,x,y,w,h):
    x,y,w,h=int(round(x)),int(round(y)),int(round(w)),int(round(h))
    rows=[]
    for yy in range(y-4,y+h+4):
        s=sum(max(0,im.getpixel((xx,yy))-60) for xx in range(x,x+max(3,int(w*0.45))))
        rows.append((yy,s))
    tot=sum(s for _,s in rows) or 1
    c=sum(yy*s for yy,s in rows)/tot
    first=next(yy for yy,s in rows if s>40); last=max(yy for yy,s in rows if s>40)
    return round(c,2), first, last
for s,sec in enumerate(B):
    if sec["case"]!=case: continue
    w=[t for t in W["texts"] if t["slot"]==s and t["text"].startswith("+")]
    v=[t for t in V["texts"] if t["slot"]==s and t["text"].startswith("+")]
    out=[]
    for a in w:
        b=min(v,key=lambda b:abs(b["box"]["x"]-a["box"]["x"]*1.5)+abs(b["box"]["y"]-a["box"]["y"]*1.5))
        ab=a["box"]; bb=b["box"]
        wc=ink_rows(wi,ab["x"]*1.5,ab["y"]*1.5,ab["w"]*1.5,ab["h"]*1.5)
        vc=ink_rows(vi,bb["x"],bb["y"],bb["w"],bb["h"])
        out.append((a["text"], wc, vc, round(vc[0]-wc[0],2)))
    print(sec["width"]); [print("  ",o) for o in out]

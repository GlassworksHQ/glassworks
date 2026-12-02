#!/usr/bin/env python3
"""HA's media control card colors for an artwork, by four ways of scaling it to a fifth (MIT).

A port of Vitro's `ArtworkColors` (node-vibrant's MMCQ with HA's generator: `quantize` and `pick`, as
`MediaControlCard.kt` has them) run on one picture after Chrome's mipmaps (Vitro's model before 2026-12-02), Gecko's
plain bilinear sampling (no mipmaps, `DrawTargetSkia::DrawSurface`), PIL's box and Lanczos, each on 8-bit and on
RGB_565 values. Shows which swatch comes first and why a near-tie flips (vitro-device-parity.md, "Calendar and media
control transitions").

Touches: nothing but the picture it reads. No device, no network, no HA. Needs Pillow.

    python3 -I tools/vitro-parity/debug/artwork_colors.py engines/engine-vitro/src/test/parity/fixtures/images/album.png
"""
import sys

from PIL import Image

SIG = 5
RS = 8 - SIG


def idx(r, g, b):
    return (r << (2 * SIG)) + (g << SIG) + b
class VBox:
    def __init__(s,r1,r2,g1,g2,b1,b2,h): s.r1,s.r2,s.g1,s.g2,s.b1,s.b2,s.h=r1,r2,g1,g2,b1,b2,h; s._c=None
    def vol(s): return (s.r2-s.r1+1)*(s.g2-s.g1+1)*(s.b2-s.b1+1)
    def count(s):
        if s._c is None:
            s._c=sum(s.h[idx(r,g,b)] for r in range(s.r1,s.r2+1) for g in range(s.g1,s.g2+1) for b in range(s.b1,s.b2+1))
        return s._c
    def clone(s): return VBox(s.r1,s.r2,s.g1,s.g2,s.b1,s.b2,s.h)
    def avg(s):
        n=0; rs=gs=bs=0.0; m=1<<RS
        for r in range(s.r1,s.r2+1):
            for g in range(s.g1,s.g2+1):
                for b in range(s.b1,s.b2+1):
                    hh=s.h[idx(r,g,b)]
                    if not hh: continue
                    n+=hh; rs+=hh*(r+.5)*m; gs+=hh*(g+.5)*m; bs+=hh*(b+.5)*m
        if n: return [int(rs/n),int(gs/n),int(bs/n)]
        return [m*(s.r1+s.r2+1)//2, m*(s.g1+s.g2+1)//2, m*(s.b1+s.b2+1)//2]
    def split(s):
        c=s.count()
        if c==0: return []
        if c==1: return [s.clone()]
        rw,gw,bw=s.r2-s.r1+1,s.g2-s.g1+1,s.b2-s.b1+1; mx=max(rw,gw,bw)
        total=0
        if mx==rw:
            dim='r'; lo,hi=s.r1,s.r2; acc=[0]*(s.r2+1)
            for r in range(s.r1,s.r2+1):
                total+=sum(s.h[idx(r,g,b)] for g in range(s.g1,s.g2+1) for b in range(s.b1,s.b2+1)); acc[r]=total
        elif mx==gw:
            dim='g'; lo,hi=s.g1,s.g2; acc=[0]*(s.g2+1)
            for g in range(s.g1,s.g2+1):
                total+=sum(s.h[idx(r,g,b)] for r in range(s.r1,s.r2+1) for b in range(s.b1,s.b2+1)); acc[g]=total
        else:
            dim='b'; lo,hi=s.b1,s.b2; acc=[0]*(s.b2+1)
            for b in range(s.b1,s.b2+1):
                total+=sum(s.h[idx(r,g,b)] for r in range(s.r1,s.r2+1) for g in range(s.g1,s.g2+1)); acc[b]=total
        sp=-1; rev=[0]*len(acc)
        for i,d in enumerate(acc):
            if d==0: continue
            if sp<0 and d>total/2: sp=i
            rev[i]=total-d
        left=sp-lo; right=hi-sp
        if left<=right: d2=max(0,min(hi-1,int(sp+right/2)))
        else: d2=min(hi,max(lo,int(sp-1-left/2)))
        A=lambda i: acc[i] if 0<=i<len(acc) else 0
        while A(d2)==0 and d2<len(acc): d2+=1
        c2=rev[d2] if 0<=d2<len(rev) else 0
        while c2==0 and A(d2-1)!=0: d2-=1; c2=rev[d2]
        v1=s.clone(); v2=s.clone()
        setattr(v1,dim+'2',d2); setattr(v2,dim+'1',d2+1)
        return [v1,v2]
class PQ:
    def __init__(s,key): s.c=[]; s.key=key; s.sorted=False
    def push(s,x): s.c.append(x); s.sorted=False
    def pop(s):
        if not s.sorted: s.c.sort(key=s.key); s.sorted=True
        return s.c.pop() if s.c else None
    def size(s): return len(s.c)
def splitBoxes(pq,target):
    last=pq.size()
    while pq.size()<target:
        v=pq.pop()
        if v is None or v.count()<=0: break
        p=v.split()
        if not p: break
        pq.push(p[0])
        if len(p)>1 and p[1].count()>0: pq.push(p[1])
        if pq.size()==last: break
        last=pq.size()
def quantize(px):
    h=[0]*(1<<15); mins=[99]*3; maxs=[0]*3; any_=False
    for (r,g,b,a) in px:
        if a<125 or (r>250 and g>250 and b>250): continue
        q=(r>>3,g>>3,b>>3); h[idx(*q)]+=1; any_=True
        for i in range(3): mins[i]=min(mins[i],q[i]); maxs[i]=max(maxs[i],q[i])
    pq=PQ(lambda v:v.count()); pq.push(VBox(mins[0],maxs[0],mins[1],maxs[1],mins[2],maxs[2],h))
    splitBoxes(pq,0.75*16)
    pq2=PQ(lambda v:v.count()*v.vol()); pq2.c.extend(pq.c)
    splitBoxes(pq2,16-pq2.size())
    out=[]
    while pq2.size(): v=pq2.pop(); out.append((v.avg(),v.count()))
    return out
def lum(c):
    def l(x):
        v=x/255; return v/12.92 if v<=0.04045 else ((v+0.055)/1.055)**2.4
    return 0.2126*l(c[0])+0.7152*l(c[1])+0.0722*l(c[2])
def contrast(a,b):
    la,lb=lum(a),lum(b); return round((max(la,lb)+.05)/(min(la,lb)+.05)*100)/100
def pick(sw):
    cs=sorted(sw,key=lambda s:-s[1]); bg=cs[0][0]; fg=None
    for i in range(1,len(cs)):
        if contrast(bg,cs[i][0])>4.5: fg=cs[i][0]; break
        for j in range(i+1,len(cs)):
            if sum(abs(cs[i][0][k]-cs[j][0][k]) for k in range(3))>150: continue
            if contrast(bg,cs[j][0])>4.5: fg=cs[j][0]; break
        if fg: break
    return bg, fg, cs[:5]
def to565(p):
    r, g, b, a = p
    r5, g6, b5 = r >> 3, g >> 2, b >> 3
    return ((r5 << 3) | (r5 >> 2), (g6 << 2) | (g6 >> 4), (b5 << 3) | (b5 >> 2), a)


def bil(a, b, c, d, fx, fy):
    out = []
    for i in range(4):
        top = a[i] * (1 - fx) + b[i] * fx
        bot = c[i] * (1 - fx) + d[i] * fx
        out.append(max(0, min(255, int(top * (1 - fy) + bot * fy + 0.5))))
    return tuple(out)


def point(px, w, h):
    """Gecko: bilinear from the picture itself, each small pixel the 2x2 around its center."""
    tw, th = max(1, int(w * .2)), max(1, int(h * .2))
    out = []
    for y in range(th):
        sy = min(max((y + .5) * h / th - .5, 0), h - 1); y0 = int(sy); y1 = min(y0 + 1, h - 1); fy = sy - y0
        for x in range(tw):
            sx = min(max((x + .5) * w / tw - .5, 0), w - 1); x0 = int(sx); x1 = min(x0 + 1, w - 1); fx = sx - x0
            out.append(bil(px[y0 * w + x0], px[y0 * w + x1], px[y1 * w + x0], px[y1 * w + x1], fx, fy))
    return out


def mipmap(px, w, h):
    """Chrome: 2x2 box halvings while the next stays at or over the target, then bilinear (Vitro's code before)."""
    tw, th = max(1, int(w * .2)), max(1, int(h * .2))
    while w // 2 >= tw and h // 2 >= th:
        nw, nh = w // 2, h // 2
        px = [tuple((px[2 * y * w + 2 * x][i] + px[2 * y * w + 2 * x + 1][i] + px[2 * y * w + 2 * x + w][i]
                     + px[2 * y * w + 2 * x + w + 1][i] + 2) // 4 for i in range(4))
              for y in range(nh) for x in range(nw)]
        w, h = nw, nh
    return px if (w, h) == (tw, th) else point_to(px, w, h, tw, th)


def point_to(px, w, h, tw, th):
    out = []
    for y in range(th):
        sy = min(max((y + .5) * h / th - .5, 0), h - 1); y0 = int(sy); y1 = min(y0 + 1, h - 1); fy = sy - y0
        for x in range(tw):
            sx = min(max((x + .5) * w / tw - .5, 0), w - 1); x0 = int(sx); x1 = min(x0 + 1, w - 1); fx = sx - x0
            out.append(bil(px[y0 * w + x0], px[y0 * w + x1], px[y1 * w + x0], px[y1 * w + x1], fx, fy))
    return out


def main():
    im = Image.open(sys.argv[1]).convert("RGBA")
    w, h = im.size
    tw, th = max(1, int(w * .2)), max(1, int(h * .2))
    px = list(im.getdata())
    ways = {
        "chrome-mipmap": lambda p: mipmap(p, w, h),
        "gecko-bilinear": lambda p: point(p, w, h),
        "pil-box": lambda p: list(Image.frombytes("RGBA", (w, h), bytes(v for q in p for v in q)).resize((tw, th), Image.BOX).getdata()),
        "pil-lanczos": lambda p: list(Image.frombytes("RGBA", (w, h), bytes(v for q in p for v in q)).resize((tw, th), Image.LANCZOS).getdata()),
    }
    for name, f in ways.items():
        for depth, p in (("8888", px), ("565", [to565(q) for q in px])):
            bg, fg, top = pick(quantize(f(p)))
            print(f"{name:15} {depth}: background {tuple(bg)} foreground {tuple(fg) if fg else 'none (white or black)'} "
                  f"top swatches {[(tuple(c), n) for c, n in top[:3]]}")


if __name__ == "__main__":
    main()

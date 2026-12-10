#!/usr/bin/env python3
"""The parity corpus's SVG pictures by URL (#1804, MIT): authored here to carry what real dashboard SVGs carry (an
Inkscape export's namespaces and layers, ha-floorplan's CSS classes and symbols, a weather icon set's
gradients, a logo's clip paths and masks), so they come from no one's artwork. Each is one AndroidSVG draws as HA does;
the ones it doesn't (patterns, markers, images, filters, foreignObject, animation, type-qualified CSS rules, CSS
geometry, letter spacing) are
SvgPictureTest's, since their views go to HA's frontend.

  python3 tools/vitro-parity/svg_fixtures.py   # writes engines/engine-vitro/src/test/parity/fixtures/images/svg/*.svg
                                               # and a corpus case (a picture card) for each
"""
import json
import os
import random

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "..", "..", "engines", "engine-vitro", "src", "test", "parity", "fixtures", "images", "svg")
CORPUS = os.path.join(HERE, "..", "..", "engines", "engine-vitro", "src", "test", "parity", "corpus")

SVGS = {}

# 1. An Inkscape export: prolog, sodipodi/inkscape namespaces, metadata, layers, inline styles, labels.
SVGS["floorplan-inkscape"] = ("A floor plan as Inkscape exports it: namespaces, metadata, layers, inline styles, door arcs and room labels", """<?xml version="1.0" encoding="UTF-8" standalone="no"?>
<!-- Created with Inkscape (http://www.inkscape.org/) -->
<svg width="480" height="300" viewBox="0 0 127 79.375" version="1.1" id="svg1" inkscape:version="1.3.2 (091e20e, 2023-11-25)" sodipodi:docname="ground-floor.svg"
   xmlns:inkscape="http://www.inkscape.org/namespaces/inkscape" xmlns:sodipodi="http://sodipodi.sourceforge.net/DTD/sodipodi-0.dtd"
   xmlns="http://www.w3.org/2000/svg" xmlns:svg="http://www.w3.org/2000/svg" xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
   xmlns:cc="http://creativecommons.org/ns#" xmlns:dc="http://purl.org/dc/elements/1.1/">
  <sodipodi:namedview id="namedview1" pagecolor="#ffffff" bordercolor="#000000" inkscape:document-units="mm"/>
  <metadata><rdf:RDF><cc:Work rdf:about=""><dc:title>Ground floor</dc:title></cc:Work></rdf:RDF></metadata>
  <defs id="defs1"/>
  <g inkscape:label="Floor" inkscape:groupmode="layer" id="layer1">
    <rect style="fill:#f2efe9;stroke:none" width="127" height="79.375" x="0" y="0" id="bg"/>
    <rect style="fill:#cfe3c4;fill-opacity:1;stroke:#3c4043;stroke-width:1.2" width="52" height="70" x="4" y="4" id="living"/>
    <rect style="fill:#c6dde8;stroke:#3c4043;stroke-width:1.2" width="63" height="32" x="58" y="4" id="kitchen"/>
    <rect style="fill:#f1e3bf;stroke:#3c4043;stroke-width:1.2" width="30" height="36" x="58" y="38" id="bath"/>
    <rect style="fill:#e2d3e6;stroke:#3c4043;stroke-width:1.2" width="31" height="36" x="90" y="38" id="bed"/>
  </g>
  <g inkscape:label="Doors" inkscape:groupmode="layer" id="layer2" transform="translate(0.5,0.25)">
    <path style="fill:none;stroke:#3c4043;stroke-width:0.6;stroke-dasharray:1.5,1" d="m 55.5,20 a 10,10 0 0 1 10,10" sodipodi:type="arc" sodipodi:cx="55.5" sodipodi:cy="30" sodipodi:rx="10" sodipodi:ry="10" sodipodi:start="4.712389" sodipodi:end="0" sodipodi:open="true" sodipodi:arc-type="arc"/>
    <path style="fill:none;stroke:#3c4043;stroke-width:0.6;stroke-dasharray:1.5,1" d="m 70,73.5 a 8,8 0 0 0 -8,-8" sodipodi:nodetypes="cc" inkscape:connector-curvature="0"/>
    <path style="fill:none;stroke:#3c4043;stroke-width:0.6;stroke-dasharray:1.5,1" d="m 100,37.5 a 8,8 0 0 1 8,8"/>
  </g>
  <g inkscape:label="Labels" inkscape:groupmode="layer" id="layer3" style="font-family:sans-serif;font-size:5px;fill:#202124">
    <text xml:space="preserve" x="30" y="40" style="text-anchor:middle">Living</text>
    <text x="89.5" y="21" style="text-anchor:middle">Kitchen</text>
    <text x="73" y="57" style="text-anchor:middle">Bath</text>
    <text x="105.5" y="57" style="text-anchor:middle">Bedroom</text>
  </g>
</svg>
""")


def large_floorplan(cols=8, rows=5, detail=12, seed=1804):
    """ha-floorplan style: a <style> sheet of classes, furniture <symbol>s placed with <use>, a paved terrace, many
    rooms and labels: the largest of the corpus (a few hundred KB)."""
    rnd = random.Random(seed)  # nosec B311: a seeded layout for a test fixture, the same on every run, not security
    parts = ["""<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" viewBox="0 0 1600 1000" width="1600" height="1000">
<style>
  .wall { fill: none; stroke: #2b2f33; stroke-width: 6; stroke-linejoin: round; }
  .room { stroke: #5f6368; stroke-width: 1.5; }
  .room.on { fill: #ffe9a8; }
  .room.off { fill: #e8eaed; }
  .label { font-family: sans-serif; font-size: 18px; fill: #202124; text-anchor: middle; }
  .furn { fill: #ffffff; stroke: #80868b; stroke-width: 1.2; }
  #terrace { fill: #f5f0e6; stroke: #c9b99a; stroke-width: 3; }
</style>
<defs>
  <symbol id="chair" viewBox="0 0 20 20"><rect class="furn" x="2" y="2" width="16" height="16" rx="3"/><rect class="furn" x="2" y="2" width="16" height="5"/></symbol>
  <symbol id="table" viewBox="0 0 60 40"><rect class="furn" x="1" y="1" width="58" height="38" rx="4"/></symbol>
  <symbol id="bed" viewBox="0 0 80 100"><rect class="furn" x="1" y="1" width="78" height="98" rx="5"/><rect class="furn" x="8" y="6" width="28" height="18" rx="4"/><rect class="furn" x="44" y="6" width="28" height="18" rx="4"/></symbol>
  <symbol id="plant" viewBox="0 0 20 20"><circle cx="10" cy="10" r="9" fill="#8fbf7a" stroke="#4d7a3b"/><circle cx="10" cy="10" r="4" fill="#6a9a55"/></symbol>
</defs>
<rect width="1600" height="1000" fill="#fbfaf7"/>
<rect id="terrace" x="1240" y="40" width="320" height="300" stroke="#a89877" stroke-width="2"/>
"""]
    w, h = 1180 / cols, 900 / rows
    names = ["Hall", "Living", "Dining", "Kitchen", "Study", "Bath", "Bedroom", "Guest", "Laundry", "Office", "Den", "Pantry"]
    for r in range(rows):
        for c in range(cols):
            x, y = 40 + c * w, 40 + r * h
            state = "on" if rnd.random() < 0.4 else "off"
            rid = f"room_{r}_{c}"
            parts.append(f'<rect id="{rid}" class="room {state}" x="{x:.1f}" y="{y:.1f}" width="{w:.1f}" height="{h:.1f}"/>\n')
            parts.append(f'<text class="label" x="{x + w / 2:.1f}" y="{y + 26:.1f}">{rnd.choice(names)} {r * cols + c + 1}</text>\n')
            for _ in range(rnd.randint(4, 9)):
                sym = rnd.choice(["chair", "chair", "table", "plant", "bed"])
                sw = {"chair": 22, "table": 54, "plant": 18, "bed": 60}[sym]
                sh = {"chair": 22, "table": 36, "plant": 18, "bed": 75}[sym]
                fx = x + 8 + rnd.random() * max(1, w - sw - 16)
                fy = y + 36 + rnd.random() * max(1, h - sh - 44)
                rot = rnd.choice([0, 0, 90, 180, 270])
                parts.append(f'<use xlink:href="#{sym}" x="{fx:.1f}" y="{fy:.1f}" width="{sw}" height="{sh}" transform="rotate({rot} {fx + sw / 2:.1f} {fy + sh / 2:.1f})"/>\n')
            # Each room's light: a small path, a sensor dot, many tiny elements as real plans have.
            for k in range(detail):
                px, py = x + 10 + k * (w - 20) / detail, y + h - 12
                parts.append(f'<path d="M{px:.1f} {py:.1f} l4 -6 l4 6 z" fill="#9aa0a6"/>\n')
    walls = []
    for c in range(cols + 1):
        walls.append(f"M{40 + c * w:.1f} 40 V940")
    for r in range(rows + 1):
        walls.append(f"M40 {40 + r * h:.1f} H1220")
    parts.append(f'<path class="wall" d="{" ".join(walls)}"/>\n')
    parts.append('<text class="label" x="1400" y="200">Terrace</text>\n</svg>\n')
    return "".join(parts)


SVGS["floorplan-large"] = ("A large floor plan as ha-floorplan uses one: a <style> sheet of classes, 40 rooms, furniture as <symbol>s placed with <use>, a paved terrace, labels", large_floorplan())
SVGS["floorplan-xl"] = ("An extra-large floor plan (about 1 MB): 300 rooms of furniture, labels and detail, for decode time and memory", large_floorplan(cols=20, rows=15, detail=60, seed=1805))

SVGS["logo-gradient-clip"] = ("A logo with a linear and a radial gradient, a clipPath and a <use> of a shape in <defs>", """<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" viewBox="0 0 200 100" width="400" height="200">
  <defs>
    <linearGradient id="sky" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#1a73e8"/><stop offset="1" stop-color="#8ab4f8"/></linearGradient>
    <radialGradient id="sun" cx="0.5" cy="0.5" r="0.5"><stop offset="0" stop-color="#fff7d6"/><stop offset="0.6" stop-color="#fbbc04"/><stop offset="1" stop-color="#f29900"/></radialGradient>
    <clipPath id="badge"><rect x="10" y="10" width="180" height="80" rx="20"/></clipPath>
    <path id="hill" d="M0 100 Q50 55 100 80 T200 70 V100 Z"/>
  </defs>
  <g clip-path="url(#badge)">
    <rect width="200" height="100" fill="url(#sky)"/>
    <circle cx="150" cy="40" r="22" fill="url(#sun)"/>
    <use xlink:href="#hill" fill="#188038"/>
    <use xlink:href="#hill" fill="#34a853" transform="translate(-40 8)"/>
  </g>
  <rect x="10" y="10" width="180" height="80" rx="20" fill="none" stroke="#174ea6" stroke-width="3"/>
</svg>
""")

SVGS["logo-mask-opacity"] = ("A logo with a gradient mask, group opacity and a transformed group", """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 120 120" width="240" height="240">
  <defs>
    <linearGradient id="fade" x1="0" x2="1"><stop offset="0" stop-color="#fff"/><stop offset="1" stop-color="#000"/></linearGradient>
    <mask id="m"><rect width="120" height="120" fill="url(#fade)"/></mask>
  </defs>
  <rect width="120" height="120" rx="24" fill="#202124"/>
  <g mask="url(#m)"><circle cx="60" cy="60" r="44" fill="#ea4335"/></g>
  <g opacity="0.6" transform="rotate(30 60 60)"><rect x="30" y="52" width="60" height="16" rx="8" fill="#fbbc04"/></g>
</svg>
""")


SVGS["weather-sunny"] = ("A weather icon: a sun of round-capped strokes, rotated with a transform list", """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64" width="64" height="64">
  <g fill="none" stroke="#f9a825" stroke-width="3" stroke-linecap="round">
    <circle cx="32" cy="32" r="11" fill="#ffd54f"/>
    <g id="rays"><line x1="32" y1="6" x2="32" y2="13"/><line x1="32" y1="51" x2="32" y2="58"/><line x1="6" y1="32" x2="13" y2="32"/><line x1="51" y1="32" x2="58" y2="32"/></g>
    <g transform="rotate(45 32 32)"><line x1="32" y1="6" x2="32" y2="13"/><line x1="32" y1="51" x2="32" y2="58"/><line x1="6" y1="32" x2="13" y2="32"/><line x1="51" y1="32" x2="58" y2="32"/></g>
  </g>
</svg>
""")

SVGS["weather-rainy-gradient"] = ("A weather icon in the style of a static Meteocons-like set: gradient-filled cloud, a clipPath, drops placed with <use>", """<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" viewBox="0 0 512 512" width="128" height="128">
  <defs>
    <linearGradient id="cloud" x1="99.5" x2="232.6" y1="30.7" y2="261.4" gradientUnits="userSpaceOnUse"><stop offset="0" stop-color="#f3f7fe"/><stop offset=".45" stop-color="#f3f7fe"/><stop offset="1" stop-color="#deeafb"/></linearGradient>
    <linearGradient id="drop" x1="1381.3" x2="1399.5" y1="-1144.7" y2="-1097.4" gradientTransform="rotate(-9 8002.567 8233.063)" gradientUnits="userSpaceOnUse"><stop offset="0" stop-color="#4286ee"/><stop offset=".45" stop-color="#4286ee"/><stop offset="1" stop-color="#0950bc"/></linearGradient>
    <path id="d" fill="url(#drop)" stroke="#0a5ad4" stroke-miterlimit="10" d="M200 300 l-8 40 a10 10 0 0 0 20 0 z"/>
    <clipPath id="clip"><rect x="0" y="0" width="512" height="400"/></clipPath>
  </defs>
  <g clip-path="url(#clip)">
    <path fill="url(#cloud)" stroke="#e6effc" stroke-miterlimit="10" stroke-width="6" d="M350.5 205.5a77 77 0 0 0-76.9-76.9 76 76 0 0 0-23.3 3.6 113 113 0 0 0-213.4 50.9 76.9 76.9 0 1 0 3.4 153.8h233.3a77 77 0 0 0 76.9-77.3z" transform="translate(60 40)"/>
  </g>
  <use xlink:href="#d"/><use xlink:href="#d" x="60"/><use xlink:href="#d" x="120"/>
</svg>
""")





SVGS["viewbox-only"] = ("A plan with a viewBox and no width or height: the picture takes the viewBox's shape at full width", """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 400 100">
  <rect width="400" height="100" fill="#fef7e0"/><path d="M10 90 L110 20 L210 70 L310 10 L390 60" fill="none" stroke="#e37400" stroke-width="6" stroke-linejoin="round"/>
</svg>
""")


def main():
    os.makedirs(OUT, exist_ok=True)
    for name, (title, text) in SVGS.items():
        with open(os.path.join(OUT, name + ".svg"), "w") as f:
            f.write(text)
        case = {"title": f"Picture: an SVG by URL that Vitro draws with AndroidSVG (#1804): {title}", "frames": ["s1"],
                "card": {"type": "picture", "image": f"/local/vitro-harness-fixtures/images/svg/{name}.svg"},
                "fixture": {"states": {}, "entities": []}}
        with open(os.path.join(CORPUS, f"picture-svg-{name}.json"), "w") as f:
            f.write(json.dumps(case, indent=1) + "\n")
        print(f"{name}.svg {len(text.encode())} B")


if __name__ == "__main__":
    main()

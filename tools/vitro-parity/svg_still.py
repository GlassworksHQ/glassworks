"""An animated SVG as it stands at one moment, so a card whose icons never stop can be compared with a picture.

clock-weather-card shows Meteocons in an `<img>`, where a page can't pause SMIL. The fake serves its animated icons
with each animation replaced by the value it has at [STILL_MS]: the frame Vitro draws while Android's animations are
off (`MeteoconView.STILL_MS`). Only what those icons use is read: endless `animate` of an opacity or a stroke's
dash offset, and `animateTransform` that translates or rotates, linear or eased with `keySplines`.
"""
import re
import xml.etree.ElementTree as ET

STILL_MS = 300
SVG = "{http://www.w3.org/2000/svg}"


def _ease(x, x1, y1, x2, y2):
    """CSS's `cubic-bezier(x1, y1, x2, y2)` at [x], by bisection."""
    def at(t, a, b):
        return 3 * (1 - t) ** 2 * t * a + 3 * (1 - t) * t * t * b + t ** 3
    lo, hi = 0.0, 1.0
    for _ in range(40):
        mid = (lo + hi) / 2
        if at(mid, x1, x2) < x:
            lo = mid
        else:
            hi = mid
    return at(lo, y1, y2)


def _numbers(text):
    return [float(n) for n in re.split(r"[\s,]+", text.strip())]


def value(el, ms):
    """What the animation [el] sets [ms] after the picture loaded, as numbers."""
    if el.get("repeatCount") != "indefinite" or el.get("calcMode", "linear") not in ("linear", "spline"):
        raise ValueError(f"an animation the still can't show: {el.attrib}")
    values = [_numbers(v) for v in el.get("values").split(";") if v.strip()]
    times = _numbers(el.get("keyTimes").replace(";", " ")) if el.get("keyTimes") else [i / (len(values) - 1) for i in range(len(values))]
    turn = float(el.get("dur").rstrip("s")) * 1000
    part = ((ms - float(el.get("begin", "0s").rstrip("s")) * 1000) % turn) / turn
    i = max(k for k in range(len(times) - 1) if part >= times[k])
    f = (part - times[i]) / (times[i + 1] - times[i])
    if el.get("calcMode") == "spline":
        f = _ease(f, *_numbers(el.get("keySplines").split(";")[i]))
    return [a + (b - a) * f for a, b in zip(values[i], values[i + 1])]


def still(svg, ms=STILL_MS):
    """[svg] (bytes) with its animations standing at [ms]; as it is when it has none."""
    if b"<animate" not in svg:
        return svg
    ET.register_namespace("", SVG[1:-1])
    root = ET.fromstring(svg)
    for parent in root.iter():
        for el in [c for c in parent if c.tag in (SVG + "animate", SVG + "animateTransform")]:
            now = " ".join(f"{n:.4f}" for n in value(el, ms))
            if el.tag == SVG + "animateTransform":
                if el.get("type") not in ("translate", "rotate"):
                    raise ValueError(f"an animation the still can't show: {el.attrib}")
                parent.set("transform", f"{el.get('type')}({now})")
            else:
                parent.set(el.get("attributeName"), now)
            parent.remove(el)
    return ET.tostring(root)

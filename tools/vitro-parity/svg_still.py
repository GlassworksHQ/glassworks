"""An animated SVG as it stands at one moment, so a card whose icons never stop can be compared with a picture.

clock-weather-card shows Meteocons in an `<img>`, where a page can't pause SMIL. The fake serves its animated icons
with each animation replaced by the value it has at [STILL_MS]: the frame Vitro draws while Android's animations are
off (`MeteoconView.STILL_MS`). Only what those icons use is read: endless `animate` of an opacity or a stroke's
dash offset, and `animateTransform` that translates or rotates, linear or eased with `keySplines`.
"""
import re

STILL_MS = 1100
NAME = r"[A-Za-z_][\w:.-]*"
ATTRIBUTE = re.compile(rf"\s+({NAME})\s*=\s*(\"[^\"<]*\"|'[^'<]*')")
# A comment, a declaration, or a tag with its attributes.
MARKUP = re.compile(rf"<!--.*?-->|<\?.*?\?>|<(?P<close>/?)(?P<name>{NAME})(?P<attributes>(?:{ATTRIBUTE.pattern})*)\s*(?P<empty>/?)>", re.S)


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
        raise ValueError(f"an animation the still can't show: {el}")
    values = [_numbers(v) for v in el.get("values").split(";") if v.strip()]
    times = _numbers(el.get("keyTimes").replace(";", " ")) if el.get("keyTimes") else [i / (len(values) - 1) for i in range(len(values))]
    turn = float(el.get("dur").rstrip("s")) * 1000
    part = ((ms - float(el.get("begin", "0s").rstrip("s")) * 1000) % turn) / turn
    i = max(k for k in range(len(times) - 1) if part >= times[k])
    f = (part - times[i]) / (times[i + 1] - times[i])
    if el.get("calcMode") == "spline":
        f = _ease(f, *_numbers(el.get("keySplines").split(";")[i]))
    return [a + (b - a) * f for a, b in zip(values[i], values[i + 1])]


def _attributes(text):
    return {name: quoted[1:-1] for name, quoted in ATTRIBUTE.findall(text)}


def _stand(el, name, ms):
    """The attribute an animation sets on the element it is in, and its value at [ms]."""
    now = " ".join(f"{n:.4f}" for n in value(el, ms))
    if name == "animate":
        return el["attributeName"], now
    if el.get("type") not in ("translate", "rotate"):
        raise ValueError(f"an animation the still can't show: {el}")
    return "transform", f"{el['type']}({now})"


def still(svg, ms=STILL_MS):
    """[svg] (bytes) with its animations standing at [ms]; as it is when it has none.

    It reads the tags itself: these icons are plain elements and attributes, and what isn't is an error. Everything but the
    animations, and the tags they're in, stays byte for byte.
    """
    if b"<animate" not in svg:
        return svg
    text = svg.decode()
    out, elements, at = [], [], 0       # elements: the open ones, as [name, where its tag is in out, what it is given]
    given = []
    for m in MARKUP.finditer(text):
        between = text[at:m.start()]
        if "<" in between:
            raise ValueError(f"not a tag the still can read: {between[between.index('<'):][:60]!r}")
        out.append(between)
        at = m.end()
        name = m["name"]
        if not name:
            out.append(m[0])
            continue
        if m["close"]:
            if not elements or elements[-1][0] != name:
                raise ValueError(f"</{name}> closes nothing")
            elements.pop()
            if name not in ("animate", "animateTransform"):
                out.append(m[0])
            continue
        if name in ("animate", "animateTransform"):
            if not elements:
                raise ValueError(f"<{name}> is in no element")
            attribute, now = _stand(_attributes(m["attributes"]), name, ms)
            elements[-1][2][attribute] = now
        else:
            out.append(m[0])
        if not m["empty"]:
            elements.append([name, len(out) - 1, {}])
            given.append(elements[-1])
    if elements or "<" in text[at:]:
        raise ValueError(f"<{elements[-1][0]}> stays open" if elements else "the picture ends in a tag")
    for name, where, attributes in given:
        if attributes:
            own = _attributes(MARKUP.fullmatch(out[where])["attributes"]) | attributes
            out[where] = f"<{name}" + "".join(f' {k}="{v}"' for k, v in own.items()) + ">"
    return ("".join(out) + text[at:]).encode()

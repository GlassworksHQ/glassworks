#!/usr/bin/env python3
"""Audit a Home Assistant Lovelace dashboard (YAML or JSON) for Vitro-native compatibility.

Exits 0 if Vitro draws the whole dashboard itself, 1 if any card opens in a browser view of its own or any view in
Home Assistant's own page (they still work, and use more memory), or 2 if the dashboard can't be verified statically
(bad input, an auto-generated dashboard, or an `original-states` view that must be checked on the panel).

Routes cards the way the engine does (compat/CardCompat.kt, WebFallback.kt): a custom card with something Vitro can't
draw goes to an island. A built-in card (or a custom card holding built-in ones) with an option or value Vitro doesn't
draw as HA does sends its view to HA's frontend: the strict compat rule, read from the engine's own declaration
(native-options.json, see NativeOptions.kt). For its card_mod, a built-in card stays native and gets a WARN line
instead, because the island can't draw built-in cards. For custom:mod-card, the audit reads the engine's published
surface properties. It conservatively flags complex selectors (including functional pseudo-classes other than
:host(.class)), class-qualified placement and dynamic sizing or transforms it cannot verify. For other cards it checks selectors,
at-rules, border images and animations only. The site checker and panel report cover those cards in more detail.
"""
import argparse
import json
import math
import os
import re
import string
import sys
from pathlib import Path

# HA's card types Vitro has no renderer for. Any other type without `custom:` is unknown to HA too, which draws its error
# card, and so does Vitro (VitroSupport.isUnknownBuiltIn).
CARD_ROWS = {"custom:mushroom-template-card", "custom:mini-graph-card"}  # custom cards Vitro draws as an entities row
HA_ONLY_CARD_TYPES = {"error", "map", "recovery-mode"}

NATIVE_CORE_TYPES = {
    "tile",
    "entities",
    "glance",
    "button",
    "heading",
    "clock",
    "sensor",
    "history-graph",
    "gauge",
    "thermostat",
    "weather-forecast",
    "markdown",
    "picture",
    "picture-entity",
    "picture-glance",
    "media-control",
    "grid",
    "horizontal-stack",
    "vertical-stack",
    "conditional",
    "entity-filter",
    "entity",
    "light",
    "alarm-panel",
    "todo-list",
    "statistics-graph",
    "area",
    "picture-elements",
    "humidifier",
    "calendar",
    "logbook",
    "entity-button",
    "shopping-list",
    "section",
    "statistic",
    "date",
    "plant-status",
    "distribution",
    "toggle-group",
    "timer-list",
    "shortcut",
    "alert",
    "home-summary",
    "energy-distribution",
    "energy-grid-neutrality-gauge",
    "energy-self-sufficiency-gauge",
    "energy-solar-consumed-gauge",
    "energy-carbon-consumed-gauge",
    "energy-date-selection",
    "energy-compare",
    "energy-usage-graph",
    "energy-solar-graph",
    "energy-gas-graph",
    "energy-water-graph",
    "energy-heat-graph",
    "energy-resource-graph",
    "heat-sankey",
    "energy-resource-sankey",
    "energy-resource-flow-sankey",
    "gas-devices-graph",
    "gas-devices-detail-graph",
    "water-devices-graph",
    "water-devices-detail-graph",
    "heat-devices-graph",
    "heat-devices-detail-graph",
    "energy-devices-graph",
    "energy-devices-detail-graph",
    "power-sources-graph",
    "energy-sources-table",
    "energy-grid-balance",
    "energy-sankey",
    "power-sankey",
    "water-sankey",
    "gas-sankey",
    "water-flow-sankey",
    "gas-flow-sankey",
    "updates",
    "repairs",
    "discovered-devices",
    "empty-state",
    "starting",
    "iframe",
}

NATIVE_HACS_TYPES = {
    "custom:mushroom-entity-card",
    "custom:mushroom-light-card",
    "custom:mushroom-title-card",
    "custom:mushroom-chips-card",
    "custom:mushroom-template-card",
    "custom:mushroom-climate-card",
    "custom:mushroom-fan-card",
    "custom:mushroom-cover-card",
    "custom:mushroom-person-card",
    "custom:bubble-card",
    "custom:mini-graph-card",
    "custom:clock-weather-card",
    "custom:horizon-card",
    "custom:modern-circular-gauge",
    "custom:bar-card",
    "custom:mushroom-media-player-card",
    "custom:mushroom-lock-card",
    "custom:mushroom-alarm-control-panel-card",
    "custom:mushroom-vacuum-card",
    "custom:mushroom-humidifier-card",
    "custom:mushroom-number-card",
    "custom:mushroom-select-card",
    "custom:mini-media-player",
    "custom:auto-entities",
    "custom:stack-in-card",
    "custom:vertical-stack-in-card",
    "custom:layout-card",
    "custom:button-card",
    "custom:mushroom-empty-card",
    "custom:swipe-card",
    "custom:weather-card",
    "custom:mod-card",
    "custom:gap-card",
    "custom:layout-break",
}

# What each native card draws exactly as HA does: the engine's declaration, which NativeOptions.kt documents.
# Outside a checkout, the three rules files may sit beside this script (https://www.glassworks.dev/agents/vitro.md).
_HERE = Path(__file__).resolve().parent
_COMPAT_DIR = (
    Path(os.environ["GLASSWORKS_VITRO_COMPAT_DIR"]) if os.environ.get("GLASSWORKS_VITRO_COMPAT_DIR")
    else _HERE if (_HERE / "native-options.json").is_file() else None
)
NATIVE_OPTIONS_FILE = (
    (_COMPAT_DIR / "native-options.json") if _COMPAT_DIR
    else Path(__file__).resolve().parents[4] / "engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/compat/native-options.json"
)
NATIVE_OPTIONS = json.loads(NATIVE_OPTIONS_FILE.read_text(encoding="utf-8"))
# What HA's code reads from each built-in card's config and a view's: a key HA never reads passes, as HA ignores it.
HA_READS_FILE = (
    (_COMPAT_DIR / "ha-reads.json") if _COMPAT_DIR
    else Path(__file__).resolve().parents[4] / "engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/compat/ha-reads.json"
)
HA_READS = json.loads(HA_READS_FILE.read_text(encoding="utf-8"))

# Values a reason may name: a key, a type, an enum value. Never a path, a URL or an entity id.
SAFE = re.compile(r"^[A-Za-z0-9_:+\-]{1,48}$")

# A number written as text, as the panel (NativeOptions.kt, Java's ASCII `\s` and `\d`) and the site read one: ASCII
# digits and whitespace only. Python's own `\s` and `\d` would take a no-break space and other scripts' digits.
NUMBER = re.compile(r"^[ \t\n\v\f\r]*[-+]?([0-9]+\.?[0-9]*|\.[0-9]+)([eE][-+]?[0-9]+)?[ \t\n\v\f\r]*$")
# JavaScript's Number(text) for mini-media-player: it trims Unicode whitespace, but takes ASCII digits only.
_JS_TEXT_NUMBER = re.compile(r"^\s*[-+]?([0-9]+\.?[0-9]*|\.[0-9]+)([eE][-+]?[0-9]+)?\s*$")


# The `dataImage` spec (compat/DataImages.kt, site/src/lib/vitroDataImages.ts): whether a `data:` image is one Vitro
# draws exactly. Same steps, same order, same words as the engine and the site, so all three name the same first problem.
# XML's own whitespace (space, tab, CR, LF), spelled out: the three checkers' `\s` differ.
_SVG_TAG = re.compile(r"""<(/?)([A-Za-z][A-Za-z0-9:_.-]*)((?:[ \t\r\n]+[^ \t\r\n=/>]+[ \t\r\n]*=[ \t\r\n]*(?:"[^"]*"|'[^']*'))*)[ \t\r\n]*(/?)>""")
_SVG_ATTR = re.compile(r"""([^ \t\r\n=/>]+)[ \t\r\n]*=[ \t\r\n]*(?:"([^"]*)"|'([^']*)')""")
_SVG_PROLOG = re.compile(r"""<\?xml(?:[ \t\r\n]+[A-Za-z]+[ \t\r\n]*=[ \t\r\n]*(?:"[^"]*"|'[^']*'))*[ \t\r\n]*\?>""")
# ButtonCardCompat.kt's UNREAD_REF: a tag, or a character reference a browser reads and Vitro doesn't, by its spelling.
_HTML = re.compile(
    r"<[a-zA-Z/!]|&(?!(?:amp|lt|gt|quot|apos|nbsp|deg|#[0-9]+|#[xX][0-9a-fA-F]+);)(?:[a-zA-Z][a-zA-Z0-9]*;|#[0-9]|#[xX][0-9a-fA-F]|"
    r"[AEIOUYaeiouy]acute|[AEIOUaeiou](?:circ|grave)|[AEIOUaeiouy]uml|[ANOano]tilde|[Aa]ring|[Cc]cedil|[Oo]slash|AElig|aelig|ETH|eth|THORN|thorn|szlig|"
    r"AMP|COPY|GT|LT|QUOT|REG|acute|amp|brvbar|cedil|cent|copy|curren|deg|divide|frac(?:12|14|34)|gt|iexcl|iquest|"
    r"laquo|lt|macr|micro|middot|nbsp|not|ord[fm]|para|plusmn|pound|quot|raquo|reg|sect|shy|sup[123]|times|uml|yen)"
)
_SVG_ENTITY = re.compile(r"&(?:amp|lt|gt|quot|apos|#[0-9]{1,7}|#x[0-9a-fA-F]{1,6});")
_SVG_SAFE = re.compile(r"^[A-Za-z0-9_:-]{1,32}$")
_SVG_BLANK = re.compile(r"^[ \t\r\n]*$")
_B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"


def _is_data_uri(value) -> bool:
    return isinstance(value, str) and value[:5].lower() == "data:"


def _svg_named(what: str, name: str) -> str:
    return f"SVG {what} `{name}`" if _SVG_SAFE.match(name) else f"an SVG {what}"


def _decode_base64(s: str):
    """The browser's forgiving base64, without its whitespace removal (DataImages.decodeBase64); None if it doesn't decode."""
    t = s
    if len(t) % 4 == 0:
        t = t[:-1] if t.endswith("=") else t
        t = t[:-1] if t.endswith("=") else t
    if len(t) % 4 == 1:
        return None
    out = bytearray()
    buf = bits = 0
    for c in t:
        v = _B64.find(c)
        if v < 0:
            return None
        buf = ((buf << 6) | v) & 0xFFFFFF
        bits += 6
        if bits >= 8:
            bits -= 8
            out.append((buf >> bits) & 0xFF)
    return bytes(out)


def _percent_decode(s: str) -> str:
    """Percent-decoding as the browser reads a data URI: `%XX` is a byte, `+` stays a plus, anything else UTF-8."""
    if "%" not in s:
        return s
    out = bytearray()
    i = 0
    while i < len(s):
        if s[i] == "%" and i + 2 < len(s) and all(c in "0123456789abcdefABCDEF" for c in s[i + 1:i + 3]):
            out.append(int(s[i + 1:i + 3], 16))
            i += 3
            continue
        out += s[i].encode("utf-8", "replace")
        i += 1
    return out.decode("utf-8", "replace")


def _data_url(uri: str) -> str:
    """`uri` as the browser's URL parser leaves it: every tab and newline dropped, and its `#fragment` cut off."""
    return uri.replace("\t", "").replace("\n", "").replace("\r", "").split("#", 1)[0]


def _data_image_problem(raw_uri: str, spec) -> str | None:
    """The first reason `raw_uri` isn't drawn natively, as a reason's detail, or None when it's drawn exactly."""
    if len(raw_uri.encode("utf-16-le")) // 2 > spec["maxChars"]:
        return "too large"
    uri = _data_url(raw_uri)
    comma = uri.find(",")
    if comma < 0:
        return "not an image Vitro draws"
    header = uri[:comma].lower()
    body = uri[comma + 1:]
    params = header[len("data:"):].split(";")
    kind = params[0]
    base64 = len(params) > 1 and params[-1] == "base64"
    if kind in ["image/" + r for r in spec["raster"]]:
        if not base64:
            return "not base64"
        return "base64 that doesn't decode" if _decode_base64(body) is None else None
    if kind != "image/svg+xml":
        return "not an image Vitro draws"
    if base64:
        raw = _decode_base64(body)
        if raw is None:
            return "base64 that doesn't decode"
        xml = raw.decode("utf-8", "replace")
    else:
        xml = _percent_decode(body)
    return _svg_problem(xml, spec["svg"])


def _svg_problem(xml: str, svg) -> str | None:
    """The first problem in `xml` against the `svg` list, or None when the engine draws all of it as a browser does."""
    elements = svg["elements"]
    values = svg["values"]

    def value_problem(element, name, value):
        pattern = values.get(f"{element} {name}") or values.get(name) or ""
        if not pattern or not re.search(pattern, value):
            return _svg_named("value of", name)
        return None

    m = _SVG_PROLOG.match(xml)
    pos = m.end() if m else 0
    stack: list[tuple[str, bool, bool]] = []
    root_done = False
    while True:
        lt = xml.find("<", pos)
        chunk = xml[pos:] if lt < 0 else xml[pos:lt]
        if chunk:
            if stack and stack[-1][0] in svg["texts"]:
                if "&" in _SVG_ENTITY.sub("", chunk):
                    return "malformed SVG"
            elif not _SVG_BLANK.match(chunk):
                return "malformed SVG"
        if lt < 0:
            break
        m = _SVG_TAG.match(xml, lt)
        if not m:
            return "malformed SVG"
        pos = m.end()
        slash, name, attrs, self_close = m.group(1), m.group(2), m.group(3), m.group(4) == "/"
        if slash == "/":
            if attrs or self_close or not stack or stack[-1][0] != name:
                return "malformed SVG"
            stack.pop()
            if not stack:
                root_done = True
            continue
        if root_done:
            return "malformed SVG"
        parent = stack[-1] if stack else None
        if parent is None and name != "svg":
            return "malformed SVG"
        if parent is not None and parent[0] not in svg["containers"]:
            return _svg_named("element inside text or a shape:", name)
        if name not in elements or (name == "svg" and parent is not None):
            return _svg_named("element", name)
        own = set(elements[name])
        seen: set[str] = set()
        font = parent is not None and parent[1]
        dash = parent is not None and parent[2]
        for a in _SVG_ATTR.finditer(attrs):
            attr = a.group(1)
            value = a.group(2) if a.group(2) else (a.group(3) or "")
            if attr in seen:
                return "malformed SVG"
            seen.add(attr)
            if "<" in value or "&" in value:
                return _svg_named("value of", attr)
            if not (attr in own or (name not in svg["unstyled"] and attr in svg["presentation"])):
                return _svg_named("attribute", attr)
            if attr == "style":
                for decl in value.split(";"):
                    if _SVG_BLANK.match(decl):
                        continue
                    colon = decl.find(":")
                    if colon < 0:
                        return _svg_named("value of", "style")
                    prop = decl[:colon].strip()
                    v = decl[colon + 1:]
                    # An empty declaration is ignored, by the browser and by the engine (a theme without the color).
                    if _SVG_BLANK.match(v):
                        continue
                    if prop not in svg["style"] and not (parent is None and prop in svg["rootStyle"]):
                        return _svg_named("style property", prop)
                    problem = value_problem(name, prop, v)
                    if problem:
                        return problem
                    if prop == "font-family":
                        font = True
                continue
            problem = value_problem(name, attr, value)
            if problem:
                return problem
            if attr == "font-family":
                font = True
            if attr == "stroke-dasharray":
                dash = value.strip() != "none"
        if parent is None and "xmlns" not in seen:
            return _svg_named("attribute missing:", "xmlns")
        if name == "text" and not font:
            return "SVG text without a font-family"
        # The engine strokes text solid: a dash pattern it inherits isn't drawn.
        if name == "text" and dash:
            return "SVG text with a dashed stroke"
        if not self_close:
            stack.append((name, font, dash))
        elif parent is None:
            root_done = True
    if not root_done or stack:
        return "malformed SVG"
    return None


CSS_SPACE = " \t\n\r\f"
JINJA_CONTROL_LINE = re.compile(r"[\x20\t]*\{%[\x20\t]*(?:(?:if|elif)[\x20\t][^{}%\r\n]+|set[\x20\t]+[A-Za-z_][A-Za-z_0-9]*[\x20\t]*=[^{}%\r\n]+|(?:else|endif)[\x20\t]*)%\}[\x20\t]*\r?")
CSS_NAME = re.compile(r"[.:]?[A-Za-z0-9_-]{1,64}")


def css_sheet(text: str):
    """A card's own flat CSS as [(selectors, [(property, value)])], or why it isn't read (theme/CssSheet.kt)."""
    if len(text.encode("utf-16-le", "surrogatepass")) // 2 > 4000:
        return None, "too long"
    if any(t in text for t in ("${", "{{", "{%", "{#", "[[[")):
        return None, "a template"
    css, i = [], 0
    while i < len(text):
        if text.startswith("/*", i):
            end = text.find("*/", i + 2)
            if end < 0:
                return None, "a comment that doesn't end"
            i = end + 2
            continue
        c = text[i]
        if c in "@\\\"'`<":
            return None, "an `@` rule" if c == "@" else "a character it doesn't read"
        css.append(c)
        i += 1
    css = "".join(css)
    rules, count, at = [], 0, 0
    while True:
        start = css.find("{", at)
        if start < 0:
            return (None, "text outside a rule") if css[at:].strip(CSS_SPACE) else (rules, None)
        close = css.find("}", start)
        if close < 0:
            return None, "a rule that doesn't end"
        if 0 <= css.find("{", start + 1) < close:
            return None, "a rule in a rule"
        selectors = [s.strip(CSS_SPACE) for s in css[at:start].split(",")]
        if any(not s or "}" in s or ";" in s for s in selectors):
            return None, "a selector it doesn't read"
        declarations = []
        for part in css[start + 1:close].split(";"):
            if not part.strip(CSS_SPACE):
                continue
            count += len(selectors)
            if count > 200:
                return None, "too many declarations"
            name, colon, value = part.partition(":")
            name, value = name.strip(CSS_SPACE), value.strip(CSS_SPACE)
            head, bang, tail = value.rpartition("!")
            if bang:
                value = head.strip(CSS_SPACE) if tail.strip(CSS_SPACE).lower() == "important" else ""
            if not colon or not re.fullmatch(r"-{0,2}[A-Za-z][A-Za-z0-9_-]{0,63}", name) or not value or len(value) > 200 or "!" in value:
                return None, "a declaration it doesn't read"
            declarations.append((name if name.startswith("--") else name.lower(), value))
        rules.append((selectors, declarations))
        at = close + 1


_MIX = "color-mix("
# The spaces Vitro mixes in, and whether each has a hue.
_MIX_SPACES = {"srgb": False, "srgb-linear": False, "oklab": False, "oklch": True, "hsl": True, "hwb": True}


class _Paint:
    """A color of a card's own CSS, read once front to back (theme/CssPaint.kt)."""

    def __init__(self, text: str):
        self.text, self.at = text, 0
        self.themed = False  # whether a var() was read

    def run(self, chars: str) -> str:
        start = self.at
        while self.at < len(self.text) and self.text[self.at] in chars:
            self.at += 1
        return self.text[start:self.at]

    def eat(self, c: str) -> bool:
        if self.text.startswith(c, self.at):
            self.at += len(c)
            return True
        return False

    def done(self) -> bool:
        self.run(CSS_SPACE)
        return self.at == len(self.text)

    def name(self) -> bool:
        return self.eat("--") and bool(self.run(string.ascii_letters + string.digits + "-_"))

    def paint(self, depth: int) -> bool:
        self.run(CSS_SPACE)
        start = self.at
        if self.eat("#"):
            return len(self.run(string.hexdigits)) in (3, 4, 6, 8)
        if self.text[self.at:self.at + len(_MIX)].lower() == _MIX:
            return self.mix(depth)
        word = self.run(string.ascii_letters).lower()
        if not self.eat("("):
            return word == "transparent" or word in NATIVE_OPTIONS["defs"]["cssNamedOpaque"]["values"]
        if word == "var":
            return self.variable(depth)
        self.run(CSS_SPACE)
        if word in ("rgb", "rgba") and self.eat("var("):
            self.themed = True
            self.run(CSS_SPACE)
            if not self.name():
                return False
            self.run(CSS_SPACE)
            if not self.eat(")"):
                return False
            self.run(CSS_SPACE)
            if not self.eat(","):
                return False
            self.run(CSS_SPACE)
            if not re.fullmatch(r"[0-9]{1,6}(?:\.[0-9]{1,6})?|\.[0-9]{1,6}", self.run(string.digits + ".")):
                return False
            self.run(CSS_SPACE)
            return self.eat(")")
        while self.at < len(self.text) and self.text[self.at] not in "()":
            self.at += 1
        return self.eat(")") and re.search(NATIVE_OPTIONS["defs"]["cssColorFunction"]["pattern"], self.text[start:self.at]) is not None

    def mix(self, depth: int) -> bool:
        """`color-mix(in <space> [<way> hue], <paint> [<%>], <paint> [<%>])`, whose shares may stand before the paints too."""
        if depth >= 5:
            return False
        self.at += len(_MIX)
        start = self.at
        while self.at < len(self.text) and self.text[self.at] not in ",()":
            self.at += 1
        how = [w for w in re.split(r"[ \t\n\r\f]+", self.text[start:self.at].lower()) if w]
        if len(how) not in (2, 4) or how[0] != "in" or how[1] not in _MIX_SPACES:
            return False
        if len(how) == 4 and not (_MIX_SPACES[how[1]] and how[2] in ("shorter", "longer", "increasing", "decreasing") and how[3] == "hue"):
            return False
        none = 0
        for _ in range(2):
            if not self.eat(","):
                return False
            self.run(CSS_SPACE)
            share = self.percent()
            before = share is not None
            if before and not self.run(CSS_SPACE):
                return False
            if not self.paint(depth + 1):
                return False
            gap = self.text[self.at - 1] == ")" or self.text[self.at:self.at + 1] in tuple(CSS_SPACE)
            self.run(CSS_SPACE)
            if not before:
                share = self.percent()
                if share is not None and not gap:
                    return False
            none += share == 0
            self.run(CSS_SPACE)
        return self.eat(")") and none < 2

    def percent(self):
        """A share from 0 to 100, or None and nothing read."""
        start = self.at
        self.eat("+")
        share = self.run(string.digits + ".")
        if re.fullmatch(r"[0-9]{1,6}(?:\.[0-9]{1,6})?|\.[0-9]{1,6}", share) and float(share) <= 100 and self.eat("%"):
            return float(share)
        self.at = start
        return None

    def variable(self, depth: int) -> bool:
        self.themed = True
        self.run(CSS_SPACE)
        if depth >= 5 or not self.name():
            return False
        self.run(CSS_SPACE)
        if self.eat(","):
            if not self.paint(depth + 1):
                return False
            self.run(CSS_SPACE)
        return self.eat(")")


def css_paint(text: str, kind: str) -> bool:
    """Whether a `paint` spec takes the text: a color, a `background`, a `border`, or a `mix`: a color-mix() of plain colors."""
    bare = text.strip(CSS_SPACE).lower()
    if kind == "mix":
        r = _Paint(text)
        return bare.startswith(_MIX) and r.paint(0) and r.done() and not r.themed
    if kind != "color" and bare == "none" or kind == "border" and bare == "0":
        return True
    r = _Paint(text)
    if kind == "border":
        r.run(CSS_SPACE)
        start = r.at
        while r.at < len(text) and text[r.at] not in CSS_SPACE:
            r.at += 1
        if not re.fullmatch(r"(?:[0-9](?:\.[0-9]{1,6})?|\.[0-9]{1,6})px", text[start:r.at]):
            return False
        r.run(CSS_SPACE)
        if r.run(string.ascii_letters).lower() != "solid" or r.at == len(text) or text[r.at] not in CSS_SPACE:
            return False
    return r.paint(0) and r.done()


def _named(what: str, text: str) -> str:
    return f"the {what} `{text}`" if CSS_NAME.fullmatch(text) else f"a {what} Vitro doesn't list"


class _Walk:
    """One check against the declaration (NativeOptions.Walk): the reasons it found, worded for `subject`."""

    def __init__(self, subject: str, read=None, ignores=None):
        self.subject = subject
        # Whether nothing reads a key of the object at a path (`ignored`), or None when no card is checked.
        self.ignores = ignores
        # The keys HA reads from the config's top level, or None when that isn't known.
        self.read = read
        self.reasons: list[str] = []

    def fail(self, path: str, detail=None, why=None):
        where = f" `{path}`" if path else ""
        r = f"{self.subject}{where}" + (f" ({detail})" if detail is not None else "") + " isn't drawn natively" + (f": {why}" if why else "")
        if r not in self.reasons:
            self.reasons.append(r)

    @staticmethod
    def resolve(spec):
        hops = 0
        while isinstance(spec, str) and spec.startswith("@"):
            spec = NATIVE_OPTIONS["defs"][spec[1:]]
            hops += 1
            if hops > 16:
                raise ValueError("native-options.json: a def refers to itself")
        return spec

    def passes(self, value, spec, path: str) -> bool:
        """Whether `value` passes `spec`, which says why not if it doesn't."""
        before = len(self.reasons)
        self.check(value, spec, path, None)
        return len(self.reasons) == before

    def check(self, value, raw_spec, path: str, extra):
        spec = self.resolve(raw_spec)
        if spec == "any":
            return
        if spec == "text":
            if isinstance(value, (dict, list)):
                self.fail(path, "an object or a list")
            return
        if not isinstance(spec, dict):
            raise ValueError(f"native-options.json: unknown spec {spec!r} at {path}")
        why = spec.get("why") or None
        if "gap" in spec:
            self.fail(path, why=spec["gap"])
        elif "values" in spec:
            if not any(_same(v, value) for v in spec["values"]):
                self.fail(_join(path, _shown(value)), why=why)
        elif "dataImage" in spec:
            image = spec["dataImage"]
            if _is_data_uri(value):
                problem = _data_image_problem(value, image)
                if problem is not None:
                    self.fail(path, problem, why)
            else:
                self.check(value, image["otherwise"], path, extra)
        elif "pattern" in spec:
            if not isinstance(value, str) or not re.search(spec["pattern"], value):
                self.fail(path, why=why)
        elif "paint" in spec:
            if not isinstance(value, str) or not css_paint(value, spec["paint"]):
                self.fail(path, why=why)
        elif "sheet" in spec:
            if spec.get("controlLine") == "jinja" and isinstance(value, str) and len(value.encode("utf-16-le", "surrogatepass")) <= 8000:
                value = "\n".join("" if JINJA_CONTROL_LINE.fullmatch(line) else line for line in value.split("\n"))
            problem = self.sheet_problem(value, spec["sheet"])
            if problem is not None:
                self.fail(path, problem, why)
        elif "range" in spec:
            lo, hi = spec["range"]
            n = None
            try:
                if isinstance(value, (int, float)) and not isinstance(value, bool):
                    n = float(value)
                elif not spec.get("numberOnly") and isinstance(value, str) and NUMBER.match(value):
                    n = float(value.strip())
            except OverflowError:
                n = None  # a number too large for a double, as Kotlin and JavaScript read it: not finite
            exclusive = spec.get("exclusive", [])
            if (n is None or not math.isfinite(n)
                    or (spec.get("integer") and (not n.is_integer()
                        or (isinstance(value, str) and not re.fullmatch(r"[+-]?[0-9]+", value))))
                    or (lo is not None and (n <= lo if "min" in exclusive else n < lo))
                    or (hi is not None and (n >= hi if "max" in exclusive else n > hi))):
                # Never the value itself: a number that isn't one may be any text of the dashboard's.
                self.fail(path, "not a number in range", why)
        elif "entity" in spec:
            domain = value.split(".", 1)[0].strip() if isinstance(value, str) and "." in value else ""
            if not domain or not any(d in ("*", domain) for d in spec["entity"]):
                self.fail(path, f"a `{domain}` entity" if domain and SAFE.match(domain) else "this entity", why)
            elif re.search(r"\{\{|\{%|\[\[\[", value):
                self.fail(path, "this entity", why)
        elif "keys" in spec:
            if not isinstance(value, dict):
                return self.fail(path, "not an object", why)
            for k in spec.get("required", []):
                if value.get(k) is None:
                    self.fail(f"{path}.{k}" if path else k, "missing", why)
            # "notNull": keys whose null HA reads as a value of its own (NativeOptions.kt), so it isn't drawn.
            not_null = spec.get("notNull", [])
            for k, v in value.items():
                if v is None:
                    if k in not_null:
                        self.fail(f"{path}.{k}" if path else str(k), "null", why)
                    continue
                sub = spec["keys"].get(k)
                if sub is None and extra is not None:
                    sub = extra.get(k)
                if sub is None:
                    sub = spec.get("others")
                # "names": a key the spec doesn't list passes this itself (NativeOptions.kt).
                named = "names" in spec and k not in spec["keys"]
                at = f"{path}.*" if named else f"{path}.{k}" if path else str(k)
                if named and not self.passes(k, spec["names"], at):
                    continue
                # A top-level key HA never reads: HA ignores it, and so does Vitro.
                if sub is None and not path and self.read is not None and k not in self.read:
                    continue
                if sub is None and self.ignores is not None and self.ignores(path, k):
                    continue
                if sub is None:
                    self.fail(at if isinstance(k, str) and SAFE.match(k) else _join(path, "an option"), why=why)
                else:
                    self.check(v, sub, at, None)
        elif "list" in spec:
            if isinstance(value, list):
                for i, item in enumerate(value):
                    if item is not None:
                        self.check(item, spec["list"], f"{path}[{i}]", None)
            elif spec.get("array") is True:
                # The card itself expects a list, so a single value isn't drawn (NativeOptions.kt).
                self.fail(_join(path, "not a list"), why=spec.get("why"))
            else:
                self.check(value, spec["list"], path, None)
        elif "anyOf" in spec:
            tries = []
            for option in spec["anyOf"]:
                w = _Walk(self.subject, self.read, self.ignores)
                w.check(value, option, path, extra)
                tries.append(w)
            if any(not w.reasons for w in tries):
                return
            fit = next((i for i, o in enumerate(spec["anyOf"]) if self.fits(value, o)), 0)
            for r in tries[fit].reasons:
                if r not in self.reasons:
                    self.reasons.append(r)
        elif "by" in spec:
            if not isinstance(value, dict):
                return self.fail(path, "not an object", why)
            field = spec["by"]
            raw = value.get(field)
            if raw is None:
                picked = spec.get("default", "")
            elif isinstance(raw, bool):
                picked = "true" if raw else "false"
            elif isinstance(raw, (dict, list)):
                picked = json.dumps(raw)
            else:
                picked = str(raw)
            # "own": a row type that names the one the entity's domain gets anyway is the default (NativeOptions.kt).
            entity = value.get("entity")
            domain = entity.split(".", 1)[0].strip() if isinstance(entity, str) and "." in entity else ""
            if picked not in spec["cases"] and domain in spec.get("own", {}) and picked == f"{spec['own'][domain]}-entity":
                picked = spec["default"]
            case = spec["cases"].get(picked)
            if case is None:
                self.fail(_join(f"{path}.{field}" if path else field, _shown(picked)), why=why)
            else:
                self.check(value, case, path, extra)
        else:
            raise ValueError(f"native-options.json: unknown spec {spec!r} at {path}")

    def sheet_problem(self, value, lists):
        """The first thing in a flat CSS text that the lists don't hold (NativeOptions.Walk.sheetProblem)."""
        if not isinstance(value, str):
            return "not text"
        rules, problem = css_sheet(value)
        if rules is None:
            return problem
        for selectors, declarations in rules:
            for selector in selectors:
                entry = None if selector == ".bubble-sub-button-*" else lists.get(selector)
                if entry is None and re.fullmatch(r"\.bubble-sub-button-[1-9][0-9]{0,3}", selector):
                    entry = lists.get(".bubble-sub-button-*")
                if entry is None:
                    return _named("selector", selector)
                properties = self.resolve(entry)["keys"]
                for name, given in declarations:
                    if name not in properties:
                        return _named("property", name)
                    w = _Walk(self.subject)
                    w.check(given, properties[name], "", None)
                    if w.reasons:
                        return f"a value of {_named('property', name)}"
        return None

    def fits(self, value, spec) -> bool:
        s = self.resolve(spec)
        scalar = not isinstance(value, (dict, list))
        if s == "any":
            return True
        if s == "text":
            return scalar
        if not isinstance(s, dict):
            return False
        if "keys" in s or "by" in s:
            return isinstance(value, dict)
        if "list" in s:
            return isinstance(value, list)
        if "anyOf" in s:
            return any(self.fits(value, o) for o in s["anyOf"])
        if "dataImage" in s:
            return _is_data_uri(value) or self.fits(value, s["dataImage"]["otherwise"])
        return scalar


def _shown(value):
    if isinstance(value, bool):
        return "true" if value else "false"
    if isinstance(value, int) and abs(value) >= 10**24:
        return None  # str() of a very long int raises on Python 3.11+, and the reason wouldn't show it anyway
    if isinstance(value, (int, float)):
        return str(value) if len(str(value)) <= 24 else None
    if isinstance(value, str) and SAFE.match(value):
        return value
    return None


def _join(path: str, value) -> str:
    return path if value is None else value if not path else f"{path}: {value}"


def _same(a, b) -> bool:
    if isinstance(a, bool) or isinstance(b, bool):
        return a is b
    # Python compares an int and a float by value without converting either (no overflow): 1 == 1.0.
    return a == b


class _Inner(dict):
    """auto-entities' inner card: the fields Vitro writes into it aren't the user's options (WebFallback drops them)."""

    def __init__(self, base: dict, **written):
        super().__init__(base, **written)
        self.written = set(written)


# A template that names `config`, or runs another that may: one it includes or extends gets the context, an import on request.
CONFIG_READER = re.compile(r"config|include|extends|with\s+context")


def _reads_config(template) -> bool:
    return isinstance(template, str) and bool(CONFIG_READER.search(template))


def _ignored_keys(ctype: str, card: dict):
    """Whether nothing reads a key of a card's config at a path in it, by `ignored` (IgnoredKeys.kt)."""
    listed = NATIVE_OPTIONS["ignored"]
    own = listed["cards"].get(ctype, {})

    def markdown(key) -> bool:
        # A markdown card's template is given its whole config, and its actions the entity keys handleAction reads.
        actions = ("tap_action", "hold_action", "double_tap_action")
        return "*" in own and not _reads_config(card.get("content")) and (
            key not in ("entity", "camera_image", "image_entity") or not any(a in card for a in actions))

    def ignores(path: str, key) -> bool:
        parent = re.sub(r"\[\d+\]", "[]", path)
        if (f"{parent}.{key}" if parent else key) in own:
            return True
        if not parent:
            return (key in listed["anyCard"] and ctype not in listed["anyCardExcept"]) or markdown(key)
        ha_action_card = not ctype.startswith("custom:") or ctype in listed.get("haActionsCustom", {})
        return ha_action_card and parent.endswith("_action") and key in listed["haActions"]

    return ignores


def confirmation_notes(card: dict) -> list[str]:
    """A note for each row of an entities card with a `confirmation` HA doesn't ask for (IgnoredKeys.confirmationNotes)."""
    rule = NATIVE_OPTIONS["rowConfirmation"]
    notes: list[str] = []

    def check(row, at: str):
        if not isinstance(row, dict):
            return
        if row.get("type") == "conditional":
            check(row.get("row"), f"{at}.row")
        entity = row.get("entity")
        domain = entity.split(".")[0] if isinstance(entity, str) else ""
        kind = str(row.get("type") or "")
        if kind.startswith("custom:"):
            may = kind not in rule["customThatDont"]
        else:
            may = kind in rule["asksTypes"] if kind else domain in rule["asks"]
        if may:
            return
        if js_truthy(row.get("confirmation")):
            notes.append(f"`{at}`: {rule['note']}")

    entities = card.get("entities")
    for i, row in enumerate(entities if isinstance(entities, list) else []):
        check(row, f"entities[{i}]")
    return notes


_GRID_LAYOUT_TYPES = {"grid-layout", "custom:grid-layout", "grid", "custom:grid"}
_QUOTED_AREA_ROW = re.compile(r'"([^"]*)"|\'([^\']*)\'')
_AREA_WS = re.compile(r"[ \t\r\n\f]+")
_AREA_REPEAT = re.compile(r"^repeat\(\s*([1-9]|1[0-9]|2[0-4])\s*,\s*(.+)\)$")


def _parse_area_info(raw) -> tuple[int, set[str], dict[str, tuple], int] | None:
    if not isinstance(raw, str):
        return None
    s = raw.strip()
    if not s or s == "none":
        return None
    rows = [[t for t in _AREA_WS.split((m.group(1) if m.group(1) is not None else m.group(2)).strip()) if t]
            for m in _QUOTED_AREA_ROW.finditer(s)]
    if not rows or any(not r for r in rows) or _QUOTED_AREA_ROW.sub("", s).strip():
        return None
    cols = len(rows[0])
    if any(len(r) != cols for r in rows):
        return None
    names: dict[str, tuple] = {}
    for name in {n for row in rows for n in row}:
        if all(ch == "." for ch in name):
            continue
        cells = [(r, c) for r, row in enumerate(rows) for c, n in enumerate(row) if n == name]
        r0 = min(r for r, _ in cells); r1 = max(r for r, _ in cells)
        c0 = min(c for _, c in cells); c1 = max(c for _, c in cells)
        if len(cells) != (r1 - r0 + 1) * (c1 - c0 + 1):
            return None
        names[name] = ((r0, r1 + 1), (c0, c1 + 1))
    return cols, set(names), names, len(rows)


def _expand_column_tokens(raw) -> list[str]:
    if not isinstance(raw, str):
        return []

    def split(s: str) -> list[str]:
        parts: list[str] = []
        cur: list[str] = []
        depth = 0
        for c in s:
            if c == "(":
                depth += 1; cur.append(c)
            elif c == ")":
                depth -= 1; cur.append(c)
            elif c in " \t\r\n\f" and depth == 0:
                if cur:
                    parts.append("".join(cur)); cur.clear()
            else:
                cur.append(c)
        if cur:
            parts.append("".join(cur))
        return parts

    out: list[str] = []
    for tok in split(raw.strip()):
        m = _AREA_REPEAT.match(tok)
        if m:
            n = max(1, min(24, int(m.group(1))))
            inner = split(m.group(2).strip())
            out.extend(inner * n)
        else:
            out.append(tok)
    return out


# Gecko and Chromium keep a grid's lines within this many of the first and the last (CSS Grid §5.4).
_MAX_GRID_LINE = 10_000


def _grid_lines(view_layout) -> tuple[dict, str]:
    """A card's grid lines and its horizontal `place-self` by its `view_layout`, whose keys layout-card sets one after another
    (GridPlaces.of in the engine): {"row": [start, end], "column": [start, end]}, each None, a line, ("span", n) or an area."""
    lines = {"row": [None, None], "column": [None, None]}
    justify = "stretch"

    def line(text):
        text = text.strip()
        if text.lower() in ("", "auto"):
            return None
        if m := re.fullmatch(r"([+-]?)0*([1-9][0-9]*)", text, re.A):
            n = min(_MAX_GRID_LINE, int(m.group(2)[:12]))  # Python won't read a number of thousands of digits.
            return -n if m.group(1) == "-" else n
        if m := re.fullmatch(r"span\s+0*([1-9][0-9]*)", text, re.A | re.I):
            return ("span", min(_MAX_GRID_LINE, int(m.group(1)[:12])))
        return text

    for key, value in view_layout.items() if isinstance(view_layout, dict) else ():
        m = re.fullmatch(r"grid-(area|row|column)(?:-(start|end))?", key) if isinstance(key, str) else None
        if key == "place-self":
            words = str(value or "").lower().split()
            justify = words[-1] if words else "stretch"
        if not m or m.group(1) == "area" and m.group(2):
            continue
        parts = [line(p) for p in ("auto" if value is None else str(value)).split("/")]
        # One that's left out is the area of the one it goes with, or auto.
        same = lambda i: parts[i] if isinstance(parts[i], str) else None  # noqa: E731
        if m.group(1) == "area":
            row_start = parts[0]
            column_start = parts[1] if len(parts) > 1 else same(0)
            row_end = parts[2] if len(parts) > 2 else same(0)
            column_end = parts[3] if len(parts) > 3 else column_start if isinstance(column_start, str) else None
            lines = {"row": [row_start, row_end], "column": [column_start, column_end]}
        elif m.group(2):
            lines[m.group(1)][m.group(2) == "end"] = parts[0]
        else:
            lines[m.group(1)] = [parts[0], parts[1] if len(parts) > 1 else same(0)]
    return lines, "stretch" if justify in ("auto", "normal", "stretch") else justify


def _grid_axis(start, end, tracks: int, areas: dict[str, tuple[int, int]]) -> tuple[int | None, int]:
    """The first track (None: any) and the number of tracks of a card's place in a direction with `tracks` in the template."""
    span = lambda v: v[1] if isinstance(v, tuple) else 1  # noqa: E731

    def index(v, side: int):
        if isinstance(v, str):
            return areas[v][side] if v in areas else tracks + 1
        return v - 1 if v > 0 else tracks + 1 + v

    definite = lambda v: v is not None and not isinstance(v, tuple)  # noqa: E731
    if definite(start):
        a = min(index(start, 0), _MAX_GRID_LINE - 1)
        b = min(index(end, 1) if definite(end) else a + span(end), _MAX_GRID_LINE - 1)
        if a == b:
            a, b = (a - 1, a) if a == _MAX_GRID_LINE - 1 else (a, a + 1)
        return min(a, b), abs(b - a)
    if definite(end):
        b = min(index(end, 1), _MAX_GRID_LINE - 1)
        return b - span(start), span(start)
    return None, span(start) if isinstance(start, tuple) else span(end)


def _place_in_grid(areas: dict, columns: int, rows: int, cards: list[dict]) -> tuple[list[tuple], int, int, int]:
    """Where CSS Grid (§8.3, §8.5) puts cards of these lines: each [first row, first column, end row, end column], the rows
    and columns before the template, and all its columns (GridPlaces.place in the engine)."""
    asked = [(_grid_axis(*c["row"], rows, {n: a[0] for n, a in areas.items()}), _grid_axis(*c["column"], columns, {n: a[1] for n, a in areas.items()})) for c in cards]
    row_shift = -min([0] + [r[0] for r, _ in asked if r[0] is not None])
    column_shift = -min([0] + [c[0] for _, c in asked if c[0] is not None])
    asked = [((None if r[0] is None else r[0] + row_shift, r[1]), (None if c[0] is None else c[0] + column_shift, c[1])) for r, c in asked]
    placed: list[tuple | None] = [None] * len(cards)

    def over(row, row_span, column, column_span):
        return next((p for p in placed if p and row < p[2] and row + row_span > p[0] and column < p[3] and column + column_span > p[1]), None)

    def put(i, row, column):
        row = min(row, row_shift + _MAX_GRID_LINE - 2)
        placed[i] = (row, column, row + asked[i][0][1], column + asked[i][1][1])

    for i, (r, c) in enumerate(asked):
        if r[0] is not None and c[0] is not None:
            put(i, r[0], c[0])
    # The cards with a row of their own, each after the last one of that row.
    after: dict[int, int] = {}
    for i, (r, c) in enumerate(asked):
        if r[0] is None or c[0] is not None:
            continue
        column = after.get(r[0], 0)
        while hit := over(r[0], r[1], column, c[1]):
            column = hit[3]
        put(i, r[0], column)
        after[r[0]] = column + c[1]
    width = max([1, columns + column_shift] + [p[3] for p in placed if p] + [(c[0] or 0) + c[1] for _, c in asked])
    row = column = 0
    for i, (r, c) in enumerate(asked):
        if placed[i]:
            continue
        if c[0] is not None:
            if c[0] < column:
                row += 1
            column = c[0]
            while hit := over(row, r[1], column, c[1]):
                row = hit[2]
        else:
            while True:
                if column + c[1] > width:
                    row, column = row + 1, 0
                hit = over(row, r[1], column, c[1])
                if not hit:
                    break
                column = hit[3]
        put(i, row, column)
        column += c[1]
    return placed, row_shift, column_shift, width


def _is_auto_grid_measurable(card: dict, allowed: set[str]) -> bool:
    ctype = card.get("type") if isinstance(card.get("type"), str) and card.get("type") else "entities"
    if ctype not in allowed:
        return False
    if ctype == "entities":
        return card.get("header") is None and card.get("footer") is None
    if ctype == "custom:auto-entities":
        inner = card.get("card")
        if not isinstance(inner, dict):
            return True
        itype = inner.get("type") if isinstance(inner.get("type"), str) and inner.get("type") else "entities"
        return itype == "entities" and inner.get("header") is None and inner.get("footer") is None
    if ctype == "horizontal-stack":
        if isinstance(card.get("title"), str) and card.get("title"):
            return False
        kids = card.get("cards")
        return not isinstance(kids, list) or all(not isinstance(c, dict) or _is_auto_grid_measurable(c, allowed) for c in kids)
    return True


def _auto_grid_column_reason(subject: str, layout, cards) -> str | None:
    if not isinstance(layout, dict) or not isinstance(cards, list) or not cards:
        return None
    # A card that never shows isn't in the grid. One that shows at times counts as if it did.
    shown = [i for i, c in enumerate(cards) if isinstance(c, dict) and not (isinstance(vl := c.get("view_layout"), dict) and vl.get("show") == "never")]
    card_objs = [cards[i] for i in shown]
    if not card_objs:
        return None
    allowed = set(NATIVE_OPTIONS.get("autoGridWidthCards") or ())
    areas = _parse_area_info(layout.get("grid-template-areas"))
    col_tokens = _expand_column_tokens(layout.get("grid-template-columns"))
    area_cols = areas[0] if areas else 0
    total_cols = max(len(col_tokens), area_cols)
    multi_auto = total_cols >= 2 and (any(t.lower() == "auto" for t in col_tokens) or len(col_tokens) < area_cols)
    if multi_auto and any(not _is_auto_grid_measurable(c, allowed) for c in card_objs):
        return f"{subject} `layout.grid-template-columns` isn't drawn natively: an `auto` column with a card whose width Vitro doesn't measure"
    names = areas[1] if areas else set()
    # A column past the template is as wide as its cards, and so is a card that doesn't fill its place across.
    asked = [_grid_lines(c.get("view_layout")) for c in card_objs]
    for c, (lines, _) in zip(card_objs, asked):
        area = lines["column"][0]
        if isinstance(area, str) and area not in names and not _is_auto_grid_measurable(c, allowed):
            return f"{subject} `layout.grid-template-areas` isn't drawn natively: an unknown `grid-area` with a card whose width Vitro doesn't measure"
    rows = max(areas[3] if areas else 0, len(_expand_column_tokens(layout.get("grid-template-rows"))))
    placed, _, before, width = _place_in_grid(areas[2] if areas else {}, total_cols, rows, [lines for lines, _ in asked])
    for i, c in enumerate(card_objs):
        if _is_auto_grid_measurable(c, allowed):
            continue
        if width > 1 and (placed[i][1] < before or placed[i][3] > before + total_cols):
            return f"{subject} `cards[{shown[i]}].view_layout` isn't drawn natively: a column past the template, as wide as its cards, with a card whose width Vitro doesn't measure"
        if asked[i][1] != "stretch":
            return f"{subject} `cards[{shown[i]}].view_layout.place-self` isn't drawn natively: a place that leaves the card as wide as its content, with a card whose width Vitro doesn't measure"
    return None


# What a layout-card grid with a `mediaquery` is native on (the engine's LayoutGridRoute.kt decides as the view opens).
GRID_QUERY_NOTE = ("layout-card: while a `mediaquery` of the grid matches that puts a card Vitro can't measure in a column as wide as "
                   "the card, the view opens in Home Assistant's frontend")


# What a layout-card grid one of whose gaps has a `var()` is native on.
GRID_GAP_NOTE = ("layout-card: if the variable in one of the grid's gaps isn't a length Vitro reads (such as `2vw`), the view opens in "
                 "Home Assistant's frontend")


def grid_notes(layout, cards) -> list[str]:
    """What a native grid is native on: GRID_QUERY_NOTE when one of its queries sends it to HA's frontend, GRID_GAP_NOTE."""
    if not isinstance(layout, dict):
        return []
    queries = layout.get("mediaquery")
    layouts = [layout]
    for over in queries.values() if isinstance(queries, dict) else ():
        if isinstance(over, dict):
            # The script sets its keys after the layout's own (LayoutGrids.now).
            read = {k: v for k, v in over.items() if isinstance(k, str) and (k.startswith("grid") or k in ("place-items", "place-content"))}
            layouts.append({**{k: v for k, v in layout.items() if k not in read}, **read})
    notes = []
    if any(_auto_grid_column_reason("", now, cards) for now in layouts[1:]):
        notes.append(GRID_QUERY_NOTE)
    # The last key to set each gap decides (gridGapKeys).
    gaps = [next((now[k] for k in reversed(now) if k in (own, "grid-gap")), None) for now in layouts for own in ("grid-row-gap", "grid-column-gap")]
    if any(isinstance(gap, str) and "var(" in gap for gap in gaps):
        notes.append(GRID_GAP_NOTE)
    return notes


def _card_layout(card: dict) -> dict | None:
    """A layout-card card's `layout || layout_options`."""
    layout = card.get("layout")
    if not layout and not isinstance(layout, dict):
        layout = card.get("layout_options")
    return layout if isinstance(layout, dict) else None


def native_option_reasons(card: dict, ctype: str) -> list[str]:
    """What a native card's config holds that it doesn't draw as HA does (NativeOptions.cardReasons)."""
    spec = NATIVE_OPTIONS["cards"].get(ctype)
    if spec is None:
        return []
    if isinstance(card, _Inner):
        card = {k: v for k, v in card.items() if k not in card.written}
    reads = HA_READS["cards"].get(ctype)
    w = _Walk(f"`{ctype}`", set(reads) if reads is not None else None, _ignored_keys(ctype, card))
    w.check(card, spec, "", NATIVE_OPTIONS["common"])
    if not w.reasons and ctype == "custom:layout-card" and card.get("layout_type") in _GRID_LAYOUT_TYPES:
        r = _auto_grid_column_reason(f"`{ctype}`", _card_layout(card), card.get("cards"))
        if r:
            w.reasons.append(r)
    return w.reasons


def gap_reason(ctype: str, key: str, name: str) -> str:
    """Why `key` of a card isn't drawn, as the declaration's `defs` say it (NativeOptions.gapReason)."""
    w = _Walk(f"`{ctype}`", None)
    w.check("", f"@{name}", key, None)
    return w.reasons[0]


def view_option_reasons(view: dict) -> list[str]:
    """What a view's own config holds that Vitro doesn't draw as HA does (NativeOptions.viewReasons)."""
    w = _Walk("the view", set(HA_READS["view"]) if "view" in HA_READS else None)
    w.check(view, NATIVE_OPTIONS["view"], "", None)
    w.check(view, NATIVE_OPTIONS["viewLayout"], "", None)
    if not w.reasons and view.get("type") == "custom:grid-layout":
        r = _auto_grid_column_reason("the view", view.get("layout"), view.get("cards"))
        if r:
            w.reasons.append(r)
    return w.reasons


# Tags HA's Markdown sanitizer keeps that Vitro doesn't draw.
UNDRAWN_MARKDOWN_TAGS = {
    "audio",
    "video",
    "source",
    "picture",
    "details",
    "summary",
    "input",
    "area",
    "ha-qr-code",
    "ha-svg-icon",
}

CONTAINER_TYPES = {
    "grid",
    "horizontal-stack",
    "vertical-stack",
    "conditional",
    "custom:stack-in-card",
    "custom:vertical-stack-in-card",
    "custom:layout-card",
    "custom:swipe-card",
    "custom:mod-card",
}


# checker (site/src/lib/vitroButtonCard.ts) also check its styles; this script only reports those as a warning.
BUTTON_CARD_JS = re.compile(r"^\[\[\[(?!\[).*(?<!\])\]\]\]$", re.S)


def _merge(prev, obj):
    """button-card's mergeDeep: lists concatenate, maps merge, anything else replaces."""
    out = dict(prev)
    for k, o in obj.items():
        p = out.get(k)
        if isinstance(p, list) and isinstance(o, list):
            out[k] = p + [y for x in o for y in (x if isinstance(x, list) else [x])]
        elif isinstance(p, dict) and isinstance(o, dict):
            out[k] = _merge(p, o)
        else:
            out[k] = o
    return out


def _merge_config(into: dict, frm: dict) -> dict:
    """button-card's mergeConfig: a `name` replaces the one before it, a list or an object too."""
    out = _merge(into, frm)
    if "name" in frm:
        out["name"] = frm["name"]
    return out


def _merge_states(into, frm):
    """button-card's mergeStatesById: entries with the same truthy id merge, the others follow."""
    out = []
    for s in into or []:
        local = s
        for f in frm or []:
            if isinstance(f, dict) and isinstance(s, dict) and f.get("id") and s.get("id") and f["id"] == s["id"] and isinstance(local, dict):
                local = _merge_config(local, f)
        out.append(local)
    for f in frm or []:
        fid = f.get("id") if isinstance(f, dict) else None
        if not into or not fid or not any(isinstance(s, dict) and s.get("id") and s["id"] == fid for s in into):
            out.append(f)
    return out


def expand_button_card(card: dict, templates: dict, depth: int = 0):
    """The card with its `template:` merged in from button_card_templates, or None when one is missing or they loop."""
    tpl = card.get("template")
    if not tpl:
        return card
    if depth > 32:
        return None
    result, states = {}, None
    for name in tpl if isinstance(tpl, list) else [tpl]:
        t = templates.get(name) if isinstance(name, str) else None
        res = expand_button_card(t, templates, depth + 1) if isinstance(t, dict) else None
        if res is None:
            return None
        result = _merge_config(result, res)
        if isinstance(res.get("state"), list):
            states = _merge_states(states, res["state"])
    result = _merge_config(result, {k: v for k, v in card.items() if k != "template"})
    # `state` entries merge by id, not by concatenation (non-list states are left for the caller to report).
    if states is not None or isinstance(card.get("state"), list):
        result["state"] = _merge_states(states, card.get("state") if isinstance(card.get("state"), list) else None)
    return result


def expand_button_cards(value, templates: dict, enclosing: tuple[str, ...] = ()):
    """`value`, a dashboard's views, with every button-card's templates merged in before anything reads it, a card nested in the
    result too (the engine's ButtonCardTemplates.expandDashboard). One inside itself again, or whose template is missing, stays."""
    if isinstance(value, list):
        return [expand_button_cards(v, templates, enclosing) for v in value]
    if not isinstance(value, dict):
        return value
    if value.get("type") == "custom:button-card" and value.get("template"):
        config = json.dumps(value, sort_keys=True, default=str)
        merged = None if config in enclosing or len(enclosing) >= 16 else expand_button_card(value, templates)
        if merged is not None:
            value, enclosing = merged, (*enclosing, config)
    return {k: expand_button_cards(v, templates, enclosing) for k, v in value.items()}


def _is_html(s: str) -> bool:
    """HTML the browser would parse: a tag, or a character reference the engine doesn't decode (ButtonCardCompat.isHtml)."""
    def decodes(ref: str) -> bool:
        hexadecimal = ref[1] in "xX"
        digits = ref[2 if hexadecimal else 1:].lstrip("0")
        # No character's number is longer, and Python won't read one of thousands of digits.
        if len(digits) > 7:
            return False
        code = int(digits or "0", 16 if hexadecimal else 10)
        return 1 <= code <= 0xD7FF or 0xE000 <= code <= 0x10FFFF

    return bool(_HTML.search(s)) or any(not decodes(m) for m in re.findall(r"&(#[0-9]+|#[xX][0-9a-fA-F]+);", s))


_ONE_URL = re.compile(r"""url\(\s*(?:"([^"\\]+)"|'([^'\\]+)'|([^\s"'()\\]+))\s*\)""", re.I)
_PICTURE_SIDE = r"(?:auto|0|(?:\d+(?:\.\d+)?|\.\d+)(?:px|%))"
_PICTURE_LAYOUT = {
    "background-size": re.compile(rf"cover|contain|{_PICTURE_SIDE}(?:\s+{_PICTURE_SIDE})?", re.A),
    "background-repeat": re.compile(r"repeat|no-repeat|repeat-x|repeat-y"),
}


def button_card_picture_reason(texts: list, rendered: set) -> str | None:
    """A picture in a style the engine doesn't draw (ButtonCardPicture): it draws one `url()` behind the card."""
    card = []
    for styles in (t["styles"] for t in texts if isinstance(t.get("styles"), dict)):
        for part, entries in _button_card_style_lists(styles, rendered):
            if not isinstance(entries, list):
                continue
            for name, value in _button_card_declarations(entries).items():
                if part == "card":
                    card.append((name, value))
                if name in ("background", "background-image") and "url(" in value and "var(" not in value:
                    one = _ONE_URL.fullmatch(value)
                    if part != "card" or not one or next(g for g in one.groups() if g).strip().startswith("media-source:"):
                        return "a picture in its styles it doesn't draw natively"
    for name, value in card:
        if name in _PICTURE_LAYOUT and "var(" not in value and value not in ("initial", "unset", "inherit", "revert") and not _PICTURE_LAYOUT[name].fullmatch(value):
            return f"a {name} it doesn't draw natively"
    if any(n in _PICTURE_LAYOUT for n, _ in card) and any(n in ("background", "background-image") and ("gradient(" in v or "var(" in v) for n, v in card):
        return "a gradient it lays out by background-size or background-repeat"
    return None


def _spills(css: str) -> bool:
    """Whether a style value goes on past its `;` outside quotes and brackets (ButtonCardCss.spills)."""
    depth, quote = 0, ""
    text = strip_css_comments(css).strip()
    for i, c in enumerate(text):
        if quote:
            quote = "" if c == quote else quote
        elif c in "\"'":
            quote = c
        elif c in "()":
            depth += 1 if c == "(" else -1
        elif c == ";" and depth <= 0:
            return bool(re.search(r"[^;\s]", text[i:]))
    return False


def _button_card_valid(value: str) -> bool:
    """Match ButtonCardCss.balanced and the site's valid() after removing trailing semicolons."""
    depth, quote = 0, ""
    for c in value:
        if quote:
            if c == quote:
                quote = ""
        elif c in "\"'":
            quote = c
        elif c == "(":
            depth += 1
        elif c == ")":
            depth -= 1
            if depth < 0:
                return False
        elif c in ";{}":
            return False
    return not quote and depth == 0


def _button_card_declarations(entries: list) -> dict:
    # Object.assign merges exact keys first. Lit then updates CSS properties in key order.
    raw = {}
    for entry in entries:
        if isinstance(entry, dict):
            raw.update(entry)
    out = {}
    for key, value in raw.items():
        if not isinstance(key, str) or value is None:
            continue
        name = key.strip()
        if "-" not in name:
            if re.match(r"[A-Z]", name):
                continue
            name = re.sub(r"^(?:webkit|moz|ms|o)(?=[A-Z])|[A-Z]", r"-\g<0>", name)
        if not name.startswith("--"):
            name = name.lower()
        if value == "":
            out.pop(name, None)
            continue
        css = strip_css_comments(str(value)).strip().rstrip("; \t\r\n\f").lower()
        v = css.removesuffix("!important").strip()
        if v and _button_card_valid(v):
            out[name] = v
    return out


def _button_card_part(texts: list, part: str, field: str | None = None) -> dict:
    """A part's styles as a render merges them, the card's then a state's (ButtonCardCss.part)."""
    entries = []
    for t in texts:
        styles = t.get("styles") if isinstance(t.get("styles"), dict) else {}
        fields = styles.get("custom_fields") if isinstance(styles.get("custom_fields"), dict) else {}
        items = styles.get(part) if field is None else fields.get(field)
        if isinstance(items, list):
            entries.extend(items)
        elif field is not None and field in fields:
            entries.clear()
    return _button_card_declarations(entries)


def _button_card_wrapped_text(texts: list) -> bool:
    """A text over several lines that's justified or in a flex box (ButtonCardCompat.checkWrappedTexts)."""
    def align(styles):
        v = styles.get("text-align")
        return None if v in ("inherit", "unset", "revert") else v

    for look in [texts[:1]] + [[texts[0], st] for st in texts[1:]]:
        grid = align(_button_card_part(look, "grid"))
        fields = {f for t in look for f in ((t.get("styles") or {}).get("custom_fields") or {})} if all(
            isinstance((t.get("styles") or {}), dict) and isinstance((t.get("styles") or {}).get("custom_fields") or {}, dict) for t in look) else set()
        for styles in [_button_card_part(look, p) for p in ("name", "state", "label")] + [_button_card_part(look, "custom_fields", f) for f in fields]:
            if styles.get("white-space", "nowrap") in ("nowrap", "pre"):
                continue
            if (align(styles) or grid) == "justify" or styles.get("display") in ("flex", "inline-flex"):
                return True
    return False


_CELL_BOX_KEYS = ("padding", "padding-top", "padding-right", "padding-bottom", "padding-left", "max-width", "max-height")
_FIXED_CELL_LEN = re.compile(r"^[+-]?(?:\d+\.?\d*|\.\d+)(?:px|em|rem|vw|vh|pt)$", re.I)


def _uniform_cell_radius(br: str, cell: dict) -> bool:
    if "var(" in br or "/" in br:
        return False
    tokens = br.strip().lower().split()
    if not tokens:
        return True
    if all(re.fullmatch(r"[+-]?(?:0+(?:\.0*)?|\.0+)[a-z%]*", t) for t in tokens):
        return True
    if all(t == tokens[0] and not t.endswith("%") for t in tokens):
        return True
    if len(tokens) == 1 and tokens[0].endswith("%"):
        w, h = cell.get("width", ""), cell.get("height", "")
        if w and w == h and _FIXED_CELL_LEN.match(w) and float(re.match(r"[+-]?(?:\d+\.?\d*|\.\d+)", w).group(0)) > 0 \
                and not any(k in cell for k in _CELL_BOX_KEYS):
            return True
    return False


_CELL_SPILLS = ("visible", "initial", "unset", "inherit", "revert")


def _button_card_rotating_rounded_cell(texts: list) -> bool:
    """A rotating icon or picture in an `#img-cell` with non-uniform corners (ButtonCardCompat.checkRotatingRoundedCell)."""
    def rotates(anim, fallback):
        return ("var(" in anim or "rotating" in anim.split()) if anim is not None else fallback

    for look in [texts[:1]] + [[texts[0], st] for st in texts[1:]]:
        state = look[1] if len(look) > 1 else None
        icon_anim = _button_card_part(look, "icon").get("animation")
        pic_decls = _button_card_part(look, "entity_picture")
        pic_anim = pic_decls.get("animation") if "animation" in pic_decls else icon_anim
        rotate_val = state["rotate"] if (state is not None and "rotate" in state) else texts[0].get("rotate")
        rotate = js_truthy(rotate_val)
        if not rotates(icon_anim, rotate) and not rotates(pic_anim, rotate):
            continue
        cell = _button_card_part(look, "img_cell")
        br = cell.get("border-radius")
        if not br or cell.get("overflow") in _CELL_SPILLS:
            continue
        if not _uniform_cell_radius(br, cell):
            return True
    return False


def _button_card_style_lists(styles, fields):
    """The parts button-card spreads into objects, including the fields it renders."""
    for part, value in (styles.items() if isinstance(styles, dict) else ()):
        if part == "custom_fields" and isinstance(value, dict):
            yield from ((part, v) for k, v in value.items() if k in fields)
        elif part in ("card", "icon", "name", "state", "label", "grid", "img_cell", "entity_picture", "lock"):
            yield part, value


def _has_template_urls(value) -> bool:
    """Whether the dashboard sets `button_card_templates_url` (button-card.ts:1755)."""
    if isinstance(value, str):
        return bool(value.strip())
    return isinstance(value, list) and any(isinstance(u, str) and bool(u.strip()) for u in value)


def button_card_reason(card: dict, templates: dict, has_templates_url: bool = False) -> str | None:
    cfg = expand_button_card(card, templates)
    if cfg is None:
        if has_templates_url:
            return "a template that isn't in button_card_templates (Vitro doesn't read button_card_templates_url, so copy it there)"
        return "a template that isn't in button_card_templates"

    def js(v, top=True):
        if isinstance(v, str):
            return bool(BUTTON_CARD_JS.match(v.strip()))
        if isinstance(v, dict):
            for k, x in v.items():
                if top and k in ("variables", "triggers_update"):
                    continue
                if top and isinstance(k, str) and isinstance(x, dict) and x.get("action") == "none" and re.fullmatch(
                    r"(?:icon_)?(?:tap|hold|double_tap|press|release)_action", k
                ):
                    # _partialActionEval still reads hold timing even when the action is disabled.
                    if k in ("hold_action", "icon_hold_action") and (js(x.get("repeat"), False) or js(x.get("repeat_limit"), False)):
                        return True
                    continue
                if js(x, False):
                    return True
            return False
        if isinstance(v, list):
            return any(js(x, False) for x in v)
        return False

    if js(cfg):
        return "JavaScript templates ([[[ ]]])"
    # Options and actions the engine's ButtonCardCompat doesn't run natively (VitroSupport's button-card lists).
    for key in BUTTON_CARD_UNSUPPORTED_OPTIONS:
        if key not in cfg:
            continue
        v = cfg[key]
        on = (isinstance(v, dict) and v.get("action") not in (None, "", "none")) or (isinstance(v, str) and v != "") \
            if key.endswith("_action") else bool(v)
        if on:
            return f"{key}:"
    for key in ("tap_action", "hold_action", "double_tap_action"):
        a = cfg.get(key)
        if not isinstance(a, dict) or a.get("action") in (None, "", "none"):
            continue
        if not isinstance(a.get("action"), str) or a["action"] not in BUTTON_CARD_ACTIONS:
            return f"a {key} type it doesn't run natively"
        if any(a.get(f) for f in ("repeat", "repeat_limit", "sound", "protect")):
            return f"a {key} it doesn't run natively"
        if isinstance(a.get("confirmation"), dict) and "exemptions" in a["confirmation"]:
            return f"{key} confirmation exemptions"
    if isinstance(cfg.get("confirmation"), dict) and "exemptions" in cfg["confirmation"]:
        return "confirmation exemptions"
    # button-card counts a timer down every second, which the engine doesn't draw (unless state_display replaces it).
    entity = cfg.get("entity")
    state_display = cfg.get("state_display")
    if isinstance(entity, str) and entity.split(".")[0] == "timer" and cfg.get("show_state") \
            and not (isinstance(state_display, str) and state_display):
        return "show_state on a timer (its countdown)"
    layout = cfg.get("layout")
    if layout is not None and (not isinstance(layout, str) or layout not in BUTTON_CARD_LAYOUTS):
        return "a layout it doesn't draw natively"
    # button-card evaluates a `force_eval` variable on every render, JavaScript or not (the engine sends it to an island).
    variables = cfg.get("variables") if isinstance(cfg.get("variables"), dict) else {}
    if any(isinstance(v, dict) and js_truthy(v.get("force_eval")) for v in variables.values()):
        return "variables with force_eval"
    if cfg.get("state") is not None and not isinstance(cfg.get("state"), list):
        return "a state: that isn't a list"
    texts = [cfg] + [st for st in (cfg.get("state") or []) if isinstance(st, dict)]
    if any(st.get("spinner") for st in texts[1:]):
        return "a spinner in a state"
    # Without JavaScript, `operator: template` matches every state in button-card.
    if any(st.get("operator") == "template" and st.get("value") for st in texts[1:]):
        return "a template operator without JavaScript"
    rendered = {k for t in texts if isinstance(t.get("custom_fields"), dict) for k, v in t["custom_fields"].items() if v is not None}
    for t in texts:
        styles_map = t.get("styles")
        if isinstance(styles_map, dict):
            for part in ("tooltip", "spinner"):
                v = styles_map.get(part)
                if js_truthy(v) and not isinstance(v, (str, list)):
                    return f"`styles.{part}` isn't a list of styles. button-card itself shows an error for this"
        for part, styles in _button_card_style_lists(styles_map, rendered):
            if isinstance(styles, str) or not js_truthy(styles):
                continue
            if not isinstance(styles, list):
                return f"`styles.{part}` isn't a list of styles. button-card itself shows an error for this"
            if any(isinstance(v, str) and _spills(v) for entry in styles if isinstance(entry, dict) for v in entry.values()):
                return "a style value that sets more after its `;`"
            align = _button_card_declarations(styles).get("align-content")
            if align and align not in ("initial", "unset", "inherit", "revert") and (part != "grid" or align not in (
                "start", "flex-start", "center", "end", "flex-end", "normal", "stretch",
            )):
                return "an align-content style it doesn't draw natively"
    if _button_card_wrapped_text(texts):
        return "a wrapped text that's justified or in a flex box"
    if _button_card_rotating_rounded_cell(texts):
        return "a rotating icon or picture inside an img_cell with non-uniform corners"
    # ButtonCardCompat.checkCustomFields: the card's own and each state's.
    for fields in (t["custom_fields"] for t in texts if isinstance(t.get("custom_fields"), dict)):
        for name, v in fields.items():
            if isinstance(v, dict) and "card" in v:
                return "a card in custom_fields"
            if isinstance(v, (dict, list)):
                return "custom_fields that aren't text"
            if isinstance(v, str) and _is_html(v):
                return "HTML in custom_fields"
            if not re.fullmatch(r"[a-zA-Z_][\w-]*", name, re.A):
                return "a custom field whose name isn't a grid area name"
    if any(isinstance(t.get(k), str) and _is_html(t[k]) for t in texts for k in ("name", "label", "state_display")):
        return "HTML in its texts"
    # The name picker's `text` parts (one, or a list) go into the same HTML.
    parts = [p for t in texts for p in (t["name"] if isinstance(t.get("name"), list) else [t.get("name")]) if isinstance(p, dict)]
    if any(isinstance(p.get("text"), str) and _is_html(p["text"]) for p in parts):
        return "HTML in its texts"
    return button_card_picture_reason(texts, rendered)


TEMPLATES: dict = {}
TEMPLATES_URL: bool = False

# VitroSupport.BUTTON_CARD_UNSUPPORTED_OPTIONS, BUTTON_CARD_ACTIONS and BUTTON_CARD_LAYOUTS (buttonCard in
# site/public/vitro-compat.json).
BUTTON_CARD_UNSUPPORTED_OPTIONS = {
    "show_live_stream", "spinner", "protect", "extra_styles", "press_action", "release_action", "icon_tap_action",
    "icon_hold_action", "icon_double_tap_action", "icon_press_action", "icon_release_action",
}
BUTTON_CARD_ACTIONS = {"none", "toggle", "more-info", "navigate", "url", "call-service", "perform-action"}
BUTTON_CARD_LAYOUTS = {
    "vertical", "icon_name_state", "name_state", "icon_name", "icon_state", "icon_name_state2nd",
    "icon_state_name2nd", "icon_label",
}

# Swiper parameters Vitro's native swipe-card reads (VitroSupport.SWIPE_CARD_PARAMETERS, swipeCardParameters in
# site/public/vitro-compat.json).
SWIPE_CARD_PARAMETERS = {
    "pagination", "loop", "slidesPerView", "spaceBetween", "centeredSlides", "initialSlide", "autoplay",
    "speed", "grabCursor", "keyboard", "mousewheel", "simulateTouch", "observer", "observeParents", "roundLengths",
}


def bubble_sub_reasons(card: dict) -> list[str]:
    """What no option says alone (BubbleSubButtons.menuReason and shortReason): a menu of a list Vitro doesn't know, or with
    its icon over or under its text, for which one in `large-2-rows` is too short too. One without an entity takes its card's."""
    given = card.get("sub_button")
    sections = [given.get("main"), given.get("bottom")] if isinstance(given, dict) else [given]
    if card.get("card_type") == "sub-buttons":
        sections = sections[1:]
    elif card.get("card_type") == "pop-up" and isinstance(given, dict):
        sections = sections[:1]
    items = [b for section in sections if isinstance(section, list) for b in section]
    buttons = [b for i in items for b in (i["group"] if isinstance(i, dict) and isinstance(i.get("group"), list) else [i])]
    buttons = [b for b in buttons if isinstance(b, dict)]
    lists = NATIVE_OPTIONS["bubbleMenus"]

    def domain(b: dict) -> str:
        return str(b.get("entity") or card.get("entity") or "").split(".")[0]

    def is_menu(b: dict) -> bool:
        if b.get("sub_button_type") is None:
            return domain(b) in ("select", "input_select") or bool(b.get("select_attribute"))
        return b["sub_button_type"] == "select"

    menus = [b for b in buttons if is_menu(b)]
    stacked = [b for b in buttons if b.get("content_layout") in ("icon-top", "icon-bottom")]
    unknown = any(str(b.get("select_attribute") or "") not in lists.get(domain(b), []) for b in menus)
    gaps = ["bubbleSubMenu"] if unknown else []
    if card.get("card_layout") == "large-2-rows" and stacked:
        gaps.append("bubbleShortStack")
    return [gap_reason("custom:bubble-card", "sub_button", name) for name in gaps]


def swipe_card_reason(card: dict) -> str | None:
    """What the engine's CardCompat doesn't run natively on a swipe-card: unknown parameters and the values it reads."""
    params = card.get("parameters") if isinstance(card.get("parameters"), dict) else {}
    for k in params:
        if k not in SWIPE_CARD_PARAMETERS:
            return f"parameter {k}"
    if "pagination" in params:
        p = params["pagination"]
        ptype = (p.get("type") or "bullets") if isinstance(p, dict) else "bullets"
        if ptype not in ("bullets", "fraction"):
            return f"pagination type {ptype}"
        if isinstance(p, dict) and p.get("dynamicBullets") is True:
            return "dynamicBullets"
        if isinstance(p, dict) and js_truthy(p.get("hideOnClick")):
            return "hideOnClick"
    if "slidesPerView" in params:
        v = params["slidesPerView"]
        if v != "auto" and not (isinstance(v, (int, float)) and not isinstance(v, bool) and v > 0):
            return f"slidesPerView {v}"
    space = params.get("spaceBetween")
    if isinstance(space, str) and not re.fullmatch(r"\s*\d+(?:\.\d+)?%\s*", space):
        return f"spaceBetween {space}"
    if isinstance(params.get("autoplay"), dict) and js_truthy(params["autoplay"].get("pauseOnMouseEnter")):
        return "pauseOnMouseEnter"
    if "card_width" in card:
        return "card_width"
    return None


# clock-weather-card's `tap_action.action` values (ClockWeatherCardModel.TAP_ACTIONS).
CLOCK_WEATHER_TAP_ACTIONS = {"more-info", "toggle", "navigate", "url", "perform-action", "call-service", "assist",
                             "fire-dom-event", "none"}
# HaFormat.jsTrim includes BOM, unlike Kotlin Char.isWhitespace. Neither trims NEL.
_SHARED_WS = "\t\n\x0b\x0c\r \xa0\u1680" + "".join(chr(c) for c in range(0x2000, 0x200B)) + "\u2028\u2029\u202f\u205f\u3000"
_JS_WS_CHARS = _SHARED_WS + "\ufeff"
_KOTLIN_WS_CHARS = _SHARED_WS + "\x1c\x1d\x1e\x1f"
# A gradient key as JavaScript's Number() reads it (decimal, exponent or 0x/0o/0b).
_JS_NUMBER = re.compile(r"[+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?|0[xX][0-9a-fA-F]+|0[oO][0-7]+|0[bB][01]+", re.ASCII)
# A gradient color as the card's own check reads it (ClockWeatherCardModel.rgb): a whole `#hex`, or `rgb(`/`rgba(` and
# three numbers. Only that start is read, in the card and in the engine, so text after the third number doesn't make it
# fail: a full match here would send a card to a browser view that the panel draws natively.
_GRADIENT_COLOR = re.compile(
    r"^\s*(#([0-9a-f]{3}|[0-9a-f]{6})\s*$|rgba?\s*\(\s*(?:\d+\.?\d*|\.\d+)\s*,\s*(?:\d+\.?\d*|\.\d+)\s*,\s*(?:\d+\.?\d*|\.\d+)(?![\d.]))",
    re.I)


def _gradient_key(key) -> bool:
    """Whether a gradient key is a number as the card reads it (ClockWeatherCardModel.gradientKey): JavaScript's
    Number() of the trimmed key, not empty and finite. YAML can give an int or float key (`-10:`), so it's read as text
    first, as Home Assistant stores it."""
    k = str(key).strip(_JS_WS_CHARS)
    if not _JS_NUMBER.fullmatch(k):
        return False
    value = int(k, 0) if k[:2].lower() in ("0x", "0o", "0b") else float(k)
    try:
        return math.isfinite(value)
    except OverflowError:  # A radix integer too large for a double becomes Infinity in JS.
        return False


def _known_time_zone(zone: str) -> bool:
    """Whether `zone` names an IANA time zone, in any case (ClockWeatherCardModel.zoneId)."""
    try:
        from zoneinfo import available_timezones
    except ImportError:
        return True
    zones = available_timezones()
    # No time zone database here (no system zoneinfo and no `tzdata` package, as on Windows): this machine can't tell,
    # so the zone passes, as it does without zoneinfo. Only the panel's report can say.
    if not zones:
        return True
    zones = zones | {"UTC", "GMT"}
    return zone in zones or zone.lower() in {z.lower() for z in zones}


def clock_weather_card_reasons(card: dict) -> list[str]:
    """What clock-weather-card's option lists can't say (ClockWeatherCardModel.optionReasons, the site's checkOptions)."""
    out = []
    sections = card.get("sections") if isinstance(card.get("sections"), dict) else {}
    flags = ("hide", "animated_icons", "round_temperatures", "hide_sunrise_sunset", "hide_attribute",
             "hide_current_temp_indicator")
    null_flag = ("round_temperatures" in card and card["round_temperatures"] is None) or any(
        isinstance(sections.get(n), dict) and any(f in sections[n] and sections[n][f] is None for f in flags)
        for n in ("header", "forecast_strip", "forecast_list"))
    if null_flag:
        out.append("clock-weather-card's on/off option is null (the card shows an error)")
    for name in ("forecast_strip", "forecast_list"):
        s = sections.get(name)
        if not isinstance(s, dict) or "count" not in s:
            continue
        c = s["count"]
        if isinstance(c, bool) or not isinstance(c, (int, float)) or not float(c).is_integer() or c <= 0:
            out.append("clock-weather-card's `count` isn't a positive whole number (the card shows an error)")
    strip = sections.get("forecast_strip") if isinstance(sections.get("forecast_strip"), dict) else None
    if strip is not None and strip.get("hide_sunrise_sunset") is True:
        ftype = strip.get("forecast_type") if isinstance(strip.get("forecast_type"), str) and strip.get("forecast_type") else "hourly"
        if ftype != "hourly":
            out.append("clock-weather-card's `hide_sunrise_sunset` needs an hourly strip (the card shows an error)")
    flist = sections.get("forecast_list") if isinstance(sections.get("forecast_list"), dict) else None
    if flist is not None and "gradient" in flist:
        g = flist["gradient"]
        ok = isinstance(g, dict) and all(
            _gradient_key(k) and isinstance(v, str) and _GRADIENT_COLOR.match(v) is not None for k, v in g.items())
        if not ok:
            out.append("clock-weather-card's `gradient` isn't numbers to hex or rgb() colors (the card shows an error)")
    if "tap_action" in card:
        tap = card["tap_action"]
        action = tap.get("action") if isinstance(tap, dict) else None
        if not isinstance(action, str) or action not in CLOCK_WEATHER_TAP_ACTIONS:
            out.append("clock-weather-card's `tap_action` isn't an object with one of its actions (the card shows an error)")
    zone = card.get("time_zone")
    if isinstance(zone, str) and zone and not _known_time_zone(zone):
        out.append("clock-weather-card's `time_zone` isn't a time zone Vitro knows")
    return out


def bar_card_reason(card: dict) -> str | None:
    """bar-card adds `px` to a numeric height only: text without a unit isn't a CSS height (BarCardSpec.optionCheck)."""
    items = [card] + [e for e in as_list(card.get("entities")) if isinstance(e, dict)]
    if any(isinstance(c.get("height"), str) and not c["height"].strip().endswith("px") for c in items):
        return "bar-card's `height` as text without `px` isn't a CSS height"
    return None


def _mmp_number(v):
    """A mini-media-player number as its JavaScript reads one: None when it isn't one."""
    if isinstance(v, bool):
        return 1 if v else 0
    if isinstance(v, (int, float)):
        return None if v != v else v
    if isinstance(v, str):
        if v.strip() == "":
            return 0
        try:
            return float(v) if _JS_TEXT_NUMBER.match(v) else None
        except ValueError:
            return None
    return None


def mini_media_player_reasons(card: dict) -> list[str]:
    """MiniMediaPlayerCardSpec.optionCheck: a backwards volume range, or a quoted `jump_amount`."""
    out = []
    max_vol = _mmp_number(card.get("max_volume")) or 100
    min_vol = _mmp_number(card.get("min_volume"))
    if (min_vol if min_vol is not None else 0) > max_vol:
        out.append("mini-media-player `min_volume` above `max_volume`")
    if isinstance(card.get("jump_amount"), str):
        out.append("mini-media-player `jump_amount` given as text")
    return out


# CSS Color Module 4 named colors plus `transparent`, matching ButtonCardCss.CSS_NAMED_COLORS (not HA palette `amber`).
_CSS_NAMED_COLORS = frozenset((
    "aliceblue antiquewhite aqua aquamarine azure beige bisque black blanchedalmond blue blueviolet brown burlywood "
    "cadetblue chartreuse chocolate coral cornflowerblue cornsilk crimson cyan darkblue darkcyan darkgoldenrod darkgray "
    "darkgreen darkgrey darkkhaki darkmagenta darkolivegreen darkorange darkorchid darkred darksalmon darkseagreen "
    "darkslateblue darkslategray darkslategrey darkturquoise darkviolet deeppink deepskyblue dimgray dimgrey dodgerblue "
    "firebrick floralwhite forestgreen fuchsia gainsboro ghostwhite gold goldenrod gray green greenyellow grey honeydew "
    "hotpink indianred indigo ivory khaki lavender lavenderblush lawngreen lemonchiffon lightblue lightcoral lightcyan "
    "lightgoldenrodyellow lightgray lightgreen lightgrey lightpink lightsalmon lightseagreen lightskyblue lightslategray "
    "lightslategrey lightsteelblue lightyellow lime limegreen linen magenta maroon mediumaquamarine mediumblue "
    "mediumorchid mediumpurple mediumseagreen mediumslateblue mediumspringgreen mediumturquoise mediumvioletred "
    "midnightblue mintcream mistyrose moccasin navajowhite navy oldlace olive olivedrab orange orangered orchid "
    "palegoldenrod palegreen paleturquoise palevioletred papayawhip peachpuff peru pink plum powderblue purple "
    "rebeccapurple red rosybrown royalblue saddlebrown salmon sandybrown seagreen seashell sienna silver skyblue "
    "slateblue slategray slategrey snow springgreen steelblue tan teal thistle tomato transparent turquoise violet wheat "
    "white whitesmoke yellow yellowgreen"
).split())
_ASCII_CTRL_CHARS = "".join(chr(c) for c in range(0x21))
_KOTLIN_DOUBLE = re.compile(r"^[+-]?(?:NaN|Infinity|(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?[fFdD]?)$", re.ASCII)
_KOTLIN_HEX_DOUBLE = re.compile(r"^[+-]?0[xX](?:[0-9a-fA-F]+(?:\.[0-9a-fA-F]*)?|\.[0-9a-fA-F]+)[pP][+-]?[0-9]+[fFdD]?$", re.ASCII)
_CSS_HEX_COLOR = re.compile(r"^#(?:[0-9a-f]{3}|[0-9a-f]{4}|[0-9a-f]{6}|[0-9a-f]{8})$", re.ASCII)
# Capture one unambiguous [\d.]+ token per channel (matching ThemeResolver.RGBA_PATTERN / HSLA_PATTERN) and validate each with _CSS_CHANNEL so invalid inputs never backtrack quadratically.
_CSS_CHANNEL = re.compile(r"^(?:\d+(?:\.\d+)?|\.\d+)$", re.ASCII)
_CSS_RGB_COLOR = re.compile(r"^rgba?\(\s*([\d.]+)\s*,\s*([\d.]+)\s*,\s*([\d.]+)(?:\s*[,/]\s*([\d.]+)%?)?\s*\)$", re.ASCII)
_CSS_HSL_COLOR = re.compile(r"^hsla?\(\s*([\d.]+)(?:deg)?\s*,\s*([\d.]+)%\s*,\s*([\d.]+)%(?:\s*[,/]\s*([\d.]+)%?)?\s*\)$", re.ASCII)


def _resolve_var_fallback(raw: str) -> str:
    """Resolves `var(--name, fallback)` with an empty theme map (matching ThemeResolver.resolveValue / substituteVars)."""
    s = raw
    for _ in range(8):
        if "var(" not in s:
            break
        parts = []
        i = 0
        while i < len(s):
            at = s.find("var(", i)
            if at < 0:
                parts.append(s[i:])
                break
            parts.append(s[i:at])
            depth = 1
            j = at + 4
            comma = -1
            while j < len(s) and depth > 0:
                ch = s[j]
                if ch == "(":
                    depth += 1
                elif ch == ")":
                    depth -= 1
                elif ch == "," and depth == 1 and comma < 0:
                    comma = j
                if depth > 0:
                    j += 1
            if depth != 0:
                parts.append(s[at:])
                break
            name = s[at + 4:(comma if comma >= 0 else j)].strip(_KOTLIN_WS_CHARS)
            if not name.startswith("--"):
                parts.append(s[at:j + 1])
            else:
                parts.append(s[comma + 1:j].strip(_KOTLIN_WS_CHARS) if comma >= 0 else "")
            i = j + 1
        replaced = "".join(parts)
        if replaced == s:
            break
        s = replaced
    return s.strip(_KOTLIN_WS_CHARS)


def _is_plain_css_color(raw: str) -> bool:
    s = _resolve_var_fallback(raw).lower()
    if not s:
        return False
    if s in _CSS_NAMED_COLORS or _CSS_HEX_COLOR.match(s):
        return True
    m = _CSS_RGB_COLOR.match(s) or _CSS_HSL_COLOR.match(s)
    return m is not None and all(_CSS_CHANNEL.match(v) for v in m.groups() if v is not None) or "var(" not in s and css_paint(s, "color")


def _mg_num(v):
    """MiniGraphConfig.num: a Number or Kotlin Double string, else None (booleans are not numbers)."""
    if isinstance(v, bool):
        return None
    if isinstance(v, (int, float)):
        try:
            return float(v)
        except OverflowError:
            return math.inf if v > 0 else -math.inf
    if isinstance(v, str):
        t = v.strip(_KOTLIN_WS_CHARS).strip(_ASCII_CTRL_CHARS)
        if _KOTLIN_HEX_DOUBLE.match(t):
            if t[-1] in "fFdD":
                t = t[:-1]
            try:
                return float.fromhex(t)
            except OverflowError:
                return -math.inf if t.startswith("-") else math.inf
        if not _KOTLIN_DOUBLE.match(t):
            return None
        if t in ("NaN", "+NaN", "-NaN"):
            return math.nan
        if t in ("Infinity", "+Infinity"):
            return math.inf
        if t == "-Infinity":
            return -math.inf
        if t[-1] in "fFdD":
            t = t[:-1]
        return float(t)
    return None


def mini_graph_card_refused(card: dict) -> bool:
    """MiniGraphCompat.refused: the card's own code throws, so Home Assistant draws its error card, and so does Vitro."""
    if not isinstance(card.get("entities"), list):
        return True
    for key in ("line_color_above", "line_color_below"):
        v = card.get(key)
        # JavaScript's truthiness: an empty list or object counts.
        if isinstance(v, (list, dict)) or v:
            return True
    state_map = card.get("state_map")
    if isinstance(state_map, list) and any(m is None for m in state_map):
        return False
    stops = card.get("color_thresholds")
    if not isinstance(stops, list) or not stops:
        return False
    ends = (stops[0], stops[-1])
    return all(e is not None for e in ends) and any(not isinstance(e, dict) or e.get("value") is None for e in ends)


# MiniGraphCompat's patterns of the same names, for a color with a theme's variable.
_MINI_GRAPH_VARIABLE = re.compile(r"var\([ \t\r\n]*(--[A-Za-z0-9_-]+)")
_MINI_GRAPH_WITH_FALLBACK = re.compile(r"var\([ \t\r\n]*--[A-Za-z0-9_-]+[ \t\r\n]*(?:,(.+))?\)")
_MINI_GRAPH_OF_VARIABLES = re.compile(r"(?:rgb|hsl)a?\((?:[ \t\r\n0-9.,%/]|var\([ \t\r\n]*--[A-Za-z0-9_-]+[ \t\r\n]*\))+\)", re.I)


def _mini_graph_color(raw: str) -> bool:
    """MiniGraphCompat.drawableColor."""
    v = raw.strip(_KOTLIN_WS_CHARS)
    if v.lower() == "currentcolor" or _is_plain_css_color(v):
        return True
    if "var(" not in v or len(v) > 200:
        return False
    if _MINI_GRAPH_OF_VARIABLES.fullmatch(v):
        return True
    m = _MINI_GRAPH_WITH_FALLBACK.fullmatch(v)
    return m is not None and (not (m[1] or "").strip(_KOTLIN_WS_CHARS) or _mini_graph_color(m[1]))


def mini_graph_card_reasons(card: dict) -> list[str]:
    """MiniGraphCompat.check: combinations and colors native-options.json can't write as one option's spec."""
    if mini_graph_card_refused(card):
        return []
    out = []
    seen = set()

    def add(msg: str):
        if msg not in seen:
            seen.add(msg)
            out.append(msg)

    entities = card.get("entities") if isinstance(card.get("entities"), list) else None
    if not entities:
        add("mini-graph-card with an empty `entities` list (the card shows nothing)")
    hours = _mg_num(card.get("hours_to_show"))
    if hours is None:
        hours = 24.0
    if math.isnan(hours) or (math.isfinite(hours) and not hours.is_integer()) or hours < 1:
        add("mini-graph-card `hours_to_show` that isn't a whole number of hours")
    state_map = card.get("state_map") if isinstance(card.get("state_map"), list) else []
    if any(m is None for m in state_map):
        add("mini-graph-card with an empty `state_map` entry (the card shows an error)")
    if entities is not None:
        ids = [e.get("entity") if isinstance(e, dict) else e for e in entities
               if not (isinstance(e, dict) and (e.get("show_graph") is False or
                                                isinstance(e.get("attribute"), str) and e["attribute"]))]
        numeric = ("sensor", "input_number", "number", "counter")
        if not state_map and any(isinstance(i, str) and i.split(".")[0] not in numeric for i in ids):
            add("Add a `state_map` for nonnumeric states. The real mini-graph-card shows no graph either.")
    th = card.get("color_thresholds")
    if isinstance(th, list) and len(th) > 0:
        def valued(idx: int) -> bool:
            return isinstance(th[idx], dict) and _mg_num(th[idx].get("value")) is not None
        if not valued(0) or not valued(len(th) - 1):
            add("mini-graph-card `color_thresholds` without a first and last `value`")
        for entry in th:
            c = entry.get("color") if isinstance(entry, dict) and isinstance(entry.get("color"), str) else ""
            if not _is_plain_css_color(c):
                add("mini-graph-card `color_thresholds` color that isn't a plain CSS color")
    colors = []
    lc = card.get("line_color")
    if isinstance(lc, str):
        colors.append(lc)
    elif isinstance(lc, list):
        for c in lc:
            colors.append(c if isinstance(c, str) else ("" if c is None else str(c)))
    if entities is not None:
        for e in entities:
            if isinstance(e, dict) and "color" in e:
                v = e["color"]
                c = "null" if v is None else (v if isinstance(v, str) else ("true" if v is True else "false" if v is False else str(v)))
                if c:
                    colors.append(c)

    # Invalid literals are ignored by CSS. Never apply this to a fallback inside var().
    def invalid_literal(raw):
        v = raw.strip(_KOTLIN_WS_CHARS).lower()
        return len(raw) <= 200 and any(re.search(p["pattern"], v) for p in NATIVE_OPTIONS["defs"]["miniGraphInvalidPaint"]["anyOf"])

    if any(not _mini_graph_color(c) and not invalid_literal(c) for c in colors):
        add("Use a CSS color or theme variable. Vitro needs the web view for this mini-graph-card color.")
    own = " ".join(json.dumps(card.get(k)) for k in ("card_mod", "style"))
    if any(name in own for c in colors for name in _MINI_GRAPH_VARIABLE.findall(c)):
        add("mini-graph-card color from a variable its own card_mod sets")
    return out


# A dashboard for lovelace_gen: template code outside a value, which is filled in before Home Assistant reads the YAML.
# Run on the open dashboard, this prints the config Home Assistant sends its frontend. The site checker's EXPORT_COMMAND.
EXPORT_COMMAND = (
    'document.querySelector("home-assistant").hass.callWS({type: "lovelace/config", '
    'url_path: location.pathname.split("/")[1]}).then(c => console.log(JSON.stringify(c, null, 2)))'
)
_KEY = re.compile(r"[^\s#{\[%].*?:(?=\s|$)", re.ASCII)
_ITEM = re.compile(r"-\s+", re.ASCII)
_BLOCK = re.compile(r"([&!]\S+\s+)*[|>][-+0-9]*(\s+#.*)?", re.ASCII)
_GENERATED = re.compile(r"#\s*lovelace_gen\b", re.ASCII | re.IGNORECASE)


def finished_steps() -> str:
    """How to get the finished dashboard, the site checker's steps."""
    return ("  1. Open the dashboard in Home Assistant in a desktop browser.\n"
            "  2. Open the browser's console: press F12 and choose Console.\n"
            f"  3. Paste this line and press Enter:\n     {EXPORT_COMMAND}\n"
            "  4. Save the output, from the first { to the last }, as a .json file and check that file.\n"
            "  Or save it with ha_snapshot.py --dashboard (read-only, needs a token file).\n"
            "  The output can hold private details, such as links and values from secrets.yaml. Keep it on your computer.\n")


def template_error(line: int) -> str:
    """The site checker's templateError."""
    return (f"Line {line} is template code, such as lovelace_gen's. Home Assistant gets this dashboard with its templates already "
            "filled in, and this check can't do that. Check the finished dashboard instead.")


def _quote_end(text: str, quote: str, start: int) -> int:
    """Where `quote` closes in `text`, from `start` on, or -1."""
    i = start
    while i < len(text):
        if quote == '"' and text[i] == "\\":
            i += 1
        elif text[i] == quote:
            if quote == "'" and text[i + 1:i + 2] == "'":
                i += 1
            else:
                return i
        i += 1
    return -1


def template_line(source: str) -> int:
    """The first line of template code that isn't in a value, or 0. The site checker's templateLine, rule for rule."""
    col_of = -1  # the key's column of the value the lines below may carry on, or -1
    block = False
    quote = ""
    for no, line in enumerate(re.split(r"\r?\n", source.removeprefix("\ufeff")), 1):
        text = line.strip()
        if not text:
            continue
        col = len(line) - len(line.lstrip())
        if quote:
            if _quote_end(text, quote, 0) >= 0:
                block, quote = True, ""
            continue
        if col_of >= 0 and (col > col_of or (block and text != "-" and not _ITEM.match(text) and not _KEY.match(text))):
            continue
        col_of = -1
        if text.startswith("{%") or (col == 0 and _GENERATED.match(text)):
            return no
        if text[0] == "#":
            continue
        rest, dash = text, col
        while item := _ITEM.match(rest):
            dash = col
            col += item.end()
            rest = rest[item.end():]
        key = _KEY.match(rest)
        if key:
            rest = rest[key.end():].strip()
        else:
            col = dash
        if rest in ("", "-"):
            continue
        col_of, block = col, bool(_BLOCK.fullmatch(rest))
        quote = rest[0] if rest[0] in "\"'" and _quote_end(rest, rest[0], 1) < 0 else ""
    return 0


# For `!include`: files, and characters in all of them together.
MAX_INCLUDES = 200
MAX_INCLUDED_CHARS = 2_000_000


class DashboardFile:
    """A dashboard's YAML with its `!include`s followed, but only inside its own folder."""

    def __init__(self, path: Path | None = None):
        self.root = path.resolve().parent if path else None
        self.unchecked: list[str] = []  # what Home Assistant puts in that isn't in the files
        self.includes = self.chars = 0

    def note(self, what: str) -> str:
        if what not in self.unchecked:
            self.unchecked.append(what)
        return what

    def _include(self, folder: Path | None, name, depth: int):
        what = f"!include {name}"
        if folder is None or self.root is None or not isinstance(name, str):
            return self.note(what)
        try:
            file = (folder / name).resolve()
            # nothing outside the dashboard's own folder, and never the secrets
            if not file.is_relative_to(self.root) or file.name.lower().startswith("secrets.") or not file.is_file():
                return self.note(what)
            self.includes += 1
            self.chars += file.stat().st_size
            if depth > 20 or self.includes > MAX_INCLUDES or self.chars > MAX_INCLUDED_CHARS:
                return self.note(what)
            raw = file.read_text(encoding="utf-8")
        except (OSError, ValueError):  # no access, not a possible name, or not UTF-8
            return self.note(what)
        # a file lovelace_gen fills in
        return self.note(what) if _GENERATED.match(raw) else self.load(raw, file.parent, depth + 1)

    def load(self, text: str, folder: Path | None = None, depth: int = 0):
        """The YAML as data. Home Assistant's own tags read as text, as in the site checker."""
        import yaml

        source = self
        folder = folder or self.root

        class Loader(yaml.SafeLoader):
            pass

        def tagged(loader, suffix, node):
            if suffix == "include" and isinstance(node, yaml.SequenceNode):
                # lovelace_gen's `!include [file, {arguments}]`, for a file it fills in
                return source._include(folder, next(iter(loader.construct_sequence(node, deep=True)), None), depth)
            value = f" {node.value}" if isinstance(node, yaml.ScalarNode) and node.value else ""
            if suffix == "include" and value:
                return source._include(folder, node.value, depth)
            # `!file` only adds the time to a path, which is what the card gets. Any other tag stands for something that isn't here
            return value.strip() if suffix == "file" else source.note(f"!{suffix}{value}"[:80])

        Loader.add_multi_constructor("!", tagged)
        return yaml.load(text, Loader=Loader)  # nosec B506: a SafeLoader


def read_dashboard(path: str) -> tuple[object, DashboardFile]:
    """The dashboard as data with what's missing in it, or SystemExit(2) with the reason."""
    try:
        raw = sys.stdin.read() if path == "-" else Path(path).read_text(encoding="utf-8")
    except (OSError, ValueError) as err:
        sys.stderr.write(f"error: can't read {path}: {err}\n")
        sys.exit(2)
    file = DashboardFile(None if path == "-" else Path(path))
    try:
        data = json.loads(raw)
    except json.JSONDecodeError:
        try:
            import yaml
        except ImportError:
            sys.stderr.write("error: input is not JSON and PyYAML is not installed (pip install pyyaml)\n")
            sys.exit(2)
        # lovelace_gen fills in a file whose first line says so, valid YAML or not
        line = 1 if re.match(r"\ufeff?# lovelace_gen", raw, re.IGNORECASE) else 0
        try:
            data = None if line else file.load(raw)
        except (yaml.YAMLError, RecursionError) as err:
            line = template_line(raw)
            if not line:
                sys.stderr.write(f"error: can't read this as YAML: {err}\n")
                sys.exit(2)
        if line:
            sys.stderr.write(f"error: {template_error(line)}\n{finished_steps()}")
            sys.exit(2)
    if isinstance(data, dict) and "data" in data and isinstance(data["data"], dict) and "config" in data["data"]:
        data = data["data"]["config"]
    if isinstance(data, dict) and "config" in data and isinstance(data["config"], dict) and "views" in data["config"]:
        data = data["config"]
    return data, file


def supported_style_key(card_type: str, key: str) -> bool:
    """Selector-map keys Vitro reads per card type (VitroSupport.cardModSheets): "." always, the roots on their cards."""
    if key == ".":
        return True
    if key == "ha-markdown$":
        return card_type == "markdown"
    if key == "hui-clock-card-digital$":
        return card_type == "clock"
    return False


# Legacy single-colon pseudo-elements (ha-card:before): generated content, not drawn natively either.
LEGACY_PSEUDO = re.compile(r":(before|after|first-line|first-letter)\b", re.I)


# A selector for the card itself (ha-card, :host, :host > ha-card), compounded with classes, ids, attributes
# (ha-card.compact) and interaction states at most. A structural pseudo-class (:nth-child(1)) isn't applied natively.
OWN_CARD_SELECTOR = re.compile(
    r"^:host\((?:\.[\w-]+)+\)(?:(?:\s*>\s*|\s+)ha-card)?$|"
    r"^(?::host(?:\s*>?\s*ha-card)?|ha-card)"
    r"(?:\.[\w-]+|#[\w-]+|\[[^\]]*\]|:(?:hover|active|focus|focus-visible|focus-within)(?![\w-]))*$",
    re.I,
)
# CardCompat ignores the definition. Applying an animation is a separate declaration.
KEYFRAMES = {"keyframes", "-webkit-keyframes"}
AT_RULE = re.compile(r"@([a-zA-Z-]+)")
JINJA = re.compile(r"\{\{[\s\S]*?\}\}|\{%[\s\S]*?%\}|\{#[\s\S]*?#\}")


def strip_css_comments(css: str) -> str:
    """The CSS with each comment replaced by a space, as the browser reads it (ThemeResolver.stripCssComments).

    A slash-star inside a quoted string doesn't open a comment, so it can't hide the rules after it. A string ends at
    its closing quote or at a newline, a backslash and the character after it are copied as they are, and a comment
    that is never closed runs to the end.
    """
    if "/*" not in css:
        return css
    out = []
    quote = ""
    i = 0
    while i < len(css):
        c = css[i]
        if c == "\\" and i + 1 < len(css):
            out.append(css[i:i + 2])
            i += 2
            continue
        if quote:
            if c == quote or c == "\n":
                quote = ""
        elif c in "\"'":
            quote = c
        elif css.startswith("/*", i):
            end = css.find("*/", i + 2)
            out.append(" ")
            i = len(css) if end < 0 else end + 2
            continue
        out.append(c)
        i += 1
    return "".join(out)


MEDIA_QUERY = re.compile(NATIVE_OPTIONS["defs"]["mediaQuery"]["pattern"])


def _skip_css_token(css: str, i: int) -> int:
    """Past the escape, comment, string or template that starts at i; i itself when none does."""
    if css[i] == "\\":
        return min(i + 2, len(css))
    for start, stop in (("/*", "*/"), ("{{", "}}"), ("{%", "%}"), ("{#", "#}")):
        if css.startswith(start, i):
            at = css.find(stop, i + 2)
            return len(css) if at < 0 else at + 2
    if css[i] not in "\"'":
        return i
    j = i + 1
    while j < len(css) and css[j] not in (css[i], "\n"):
        j += 2 if css[j] == "\\" else 1
    return min(j + 1, len(css))


def _media_block(css: str, at: int):
    """The `{` and the `}` of the `@media` block that starts at `at`, or None when none does or it isn't closed."""
    if not re.compile(r"@media(?![\w-])(?=.)", re.I | re.S | re.A).match(css, at):
        return None
    opened, depth, i = -1, 0, at + 6
    while i < len(css):
        past = _skip_css_token(css, i)
        if past > i:
            i = past
            continue
        if css[i] == ";" and opened < 0:
            return None
        if css[i] == "{":
            opened = i if opened < 0 else opened
            depth += 1
        elif css[i] == "}":
            depth -= 1
            if depth <= 0:
                return None if opened < 0 else (opened, i)
        i += 1
    return None


def resolve_media(css: str, holds) -> str:
    """The sheet with the rules of each `@media` block whose query holds; any other stays (the engine's CssMedia)."""
    if "@media" not in css.lower():
        return css
    out, start, depth, rule_start, i = [], 0, 0, True, 0
    while i < len(css):
        past = _skip_css_token(css, i)
        if past > i:
            if css[i] in "\"'\\" or css.startswith("{{", i):
                rule_start = False
            i = past
            continue
        block = _media_block(css, i) if depth == 0 and rule_start else None
        if block:
            query = css[i + 6:block[0]].strip()
            if not query or holds(query):
                out += [css[start:i], resolve_media(css[block[0] + 1:block[1]], holds)]
                start = block[1] + 1
            i = block[1] + 1
            continue
        c = css[i]
        depth = depth + 1 if c == "{" else max(0, depth - 1) if c == "}" else depth
        if not c.isspace():
            rule_start = c in "};"
        i += 1
    return "".join([*out, css[start:]])


def css_parts(css: str, delimiters: str = "{};"):
    """Yield each selector or declaration and its delimiter outside strings, escapes, brackets and functions."""
    quote = ""
    nested = 0
    start = 0
    i = 0
    while i < len(css):
        c = css[i]
        if c == "\\":
            i += 2
            continue
        if quote:
            if c == quote or c == "\n":
                quote = ""
        elif c in "\"'":
            quote = c
        elif c in "([":
            nested += 1
        elif c in ")]":
            nested = max(nested - 1, 0)
        elif c in delimiters and nested == 0:
            yield css[start:i].strip(), c
            start = i + 1
        i += 1
    if start < len(css):
        yield css[start:].strip(), ""


# The site tests verify this manifest against VitroSupport.kt. A mod-card draws side
# borders, has no Markdown cascade and only takes card fonts if listed in fontSizeTypes.
COMPAT_FILE = (
    (_COMPAT_DIR / "vitro-compat.json") if _COMPAT_DIR
    else Path(__file__).resolve().parents[4] / "site/public/vitro-compat.json"
)
COMPAT = json.loads(COMPAT_FILE.read_text(encoding="utf-8"))
MOD_PROPERTIES = set(COMPAT["cardProperties"]) | set(COMPAT["cardSideBorderProperties"])
if "custom:mod-card" in COMPAT["fontSizeTypes"]:
    MOD_PROPERTIES.update(COMPAT["cardFontProperties"])

IMPORTANT = re.compile(r"!\s*important\s*$", re.I)
OFFSETS = {"top", "right", "bottom", "left"}
PLACEMENT = OFFSETS | {"position", "width", "transform"}
UNSET = {"auto", "unset", "initial"}
PINNED_LENGTH = re.compile(r"(-?[0-9.]+)(?:px|dp|%|r?em)?")
BORDER_DECLARATIONS = {"border", "border-style"} | {f"border-{side}{suffix}" for side in OFFSETS for suffix in ("", "-style")}
BORDER_STYLES = {"dashed", "dotted", "double", "groove", "ridge", "inset", "outset"}


SIDE_WIDTH = re.compile(r"thin|medium|thick|0*\.?0+|\d*\.?\d+(?:px|r?em)")


def readable_side_border(prop: str, value: str) -> bool:
    """SideBorderValues.readable: whether Vitro reads the width and the color of one side's border."""
    def color(word: str) -> bool:
        return word == "currentcolor" or css_paint(word, "color")
    words = [w for w, _ in css_parts(re.sub(r"\s+", " ", value), " ") if w]
    if prop.endswith("-style"):
        return True
    if prop.endswith("-width"):
        return all(SIDE_WIDTH.fullmatch(w) for w in words)
    if prop.endswith("-color"):
        return all(map(color, words))
    return (value in ("initial", "unset", "inherit", "revert", "revert-layer")
            or all(w in ("solid", "none", "hidden") or SIDE_WIDTH.fullmatch(w) or color(w) for w in words))


def unread_side_border(prop: str, value: str) -> bool:
    return (prop in COMPAT["cardSideBorderProperties"] and "__tpl__" not in value and "var(" not in value
            and not readable_side_border(prop, value))


_SHADOW_NUMBER = r"(?:\d+(?:\.\d+)?|\.\d+)(?:e[+-]?\d+)?"
_SHADOW_TOKEN = re.compile(rf"(?<![\w.)])[+-]?({_SHADOW_NUMBER})([a-z]*)(?![\w.])|[a-z-]+")
_SHADOW_UNITS = {"px", "em", "rem", "in", "cm", "mm", "q", "pt", "pc"}
_BROWSER_UNITS = re.compile(r"[sld]?v(?:w|h|i|b|min|max)|r?(?:ex|ch|cap|ic|lh)|cq(?:w|h|i|b|min|max)")
_SHADOW_BROWSER_MATH = re.compile(r"\b(?:round|mod|rem|abs|hypot|sign|sqrt|pow|exp|log|sin|cos|tan|env)\(")
_SYSTEM_COLORS = set(
    "canvas canvastext linktext visitedtext activetext buttonface buttontext buttonborder field fieldtext highlight highlighttext "
    "selecteditem selecteditemtext mark marktext graytext accentcolor accentcolortext".split())


def _shadow_length(word: str) -> str:
    """What a word of a box-shadow is as a length: "read", "browser", or "" when it's none."""
    if "%" in word:
        return ""
    if re.match(r"[a-z-]+\(", word) and _SHADOW_BROWSER_MATH.search(word):
        return "browser" if re.match(r"(?:calc|min|max|clamp|round|mod|rem|abs|hypot|env)\(", word) else ""
    in_func = bool(re.match(r"[a-z-]+\(", word))
    seen = set()

    def token(m) -> str:
        if m.group(1) is None:
            name = m.group(0)
            if name == "calc":
                return ""
            if name in ("min", "max"):
                return "M"
            if name == "clamp":
                return "C"
            if not re.search("[a-z]", name):
                return name
            seen.add({"pi": "read", "e": "read", "infinity": "browser", "nan": "browser"}.get(name, "bad"))
            return "N"
        zero, unit = float(m.group(1)) == 0, m.group(2)
        if not unit:
            return ("Z" if in_func else "L") if zero else "N"
        if _BROWSER_UNITS.fullmatch(unit):
            seen.add("read" if zero else "browser")
        elif unit not in _SHADOW_UNITS:
            seen.add("bad")
        return "L"

    # Each number a N (Z for literal zero in math), each length an L; M marks min/max and C marks clamp.
    text, before = _SHADOW_TOKEN.sub(token, word), None
    while before != text:
        before = text
        if re.search(r"([LN])\s*/\s*Z", text):
            seen.add("browser")
            text = re.sub(r"([LN])\s*/\s*Z", r"\1", text, count=1)
        if re.search(r"Z\s*/\s*Z", text):
            seen.add("browser")
            text = re.sub(r"Z\s*/\s*Z", "N", text, count=1)
        text = re.sub(r"(?<![MC])\(\s*([LNZ])\s*\)", r"\1", text)
        text = re.sub(r"M\(\s*([LN])(?:\s*,\s*\1)*\s*\)", r"\1", text)
        text = re.sub(r"C\(\s*([LN])\s*,\s*\1\s*,\s*\1\s*\)", r"\1", text)
        text = re.sub(r"Z\s*\*\s*[NZ]|[NZ]\s*\*\s*Z|Z\s*/\s*N", "Z", text, count=1)
        text = re.sub(r"Z\s*\*\s*L|L\s*\*\s*Z", "L", text, count=1)
        text = re.sub(r"N\s*[*/]\s*N", "N", text, count=1)
        text = re.sub(r"N\s*\*\s*L|L\s*[*/]\s*N", "L", text, count=1)
        if text == before:
            text = re.sub(r"([,(]\s*)Z\s+[+-]\s+Z(?!\s*[*/])", r"\1Z", text, count=1)
        if text == before:
            text = re.sub(r"([,(]\s*)([LN])\s+[+-]\s+\2(?!\s*[*/])", r"\1\2", text, count=1)
        if text == before and "Z" in text:
            text = text.replace("Z", "N")
    if text != "L" or "bad" in seen:
        return ""
    return "browser" if "browser" in seen else "read"


def _shadow_color(word: str) -> str:
    if word in ("currentcolor", "transparent") or css_paint(word, "color"):
        return "read"
    name, bracket, inner = word.partition("(")
    if not bracket:
        return "browser" if word in _SYSTEM_COLORS else "invalid"
    inner = inner.removesuffix(")").strip()
    parts = [p for p, _ in css_parts(inner, ",")]
    channels = len([c for c in re.split(r"[\s/]+", inner) if c])
    if name in ("rgb", "rgba", "hsl", "hsla", "hwb"):
        takes = bool(re.search(r"^from\s|\b(?:calc|min|max|clamp|round|abs|env|attr)\(", inner))
    elif name in ("lab", "lch", "oklab", "oklch"):
        takes = len(parts) == 1 and channels >= 3
    elif name == "color":
        takes = channels >= 4
    elif name == "light-dark":
        takes = len(parts) == 2 and all(_shadow_color(p) != "invalid" for p in parts)
    elif name == "color-mix":
        share = r"^\d+(?:\.\d+)?%\s+|\s+\d+(?:\.\d+)?%$"
        colors = [re.sub(share, "", p, count=1).strip() for p in parts if not p.startswith("in ")]
        takes = len(colors) >= 2 and all(_shadow_color(c) != "invalid" for c in colors)
    else:
        takes = name in ("contrast-color", "attr", "env", "if") and bool(inner)
    return "browser" if takes else "invalid"


def shadow_kind(css: str) -> str:
    """What a box-shadow is to Vitro, as CssShadow says it: "read", "browser" (only a browser works it out), or "invalid" (no browser takes it, so it's dropped)."""
    value = css.strip().lower()
    if value in ("", "none", "initial", "inherit", "unset", "revert", "revert-layer") or "var(" in value:
        return "read"
    if value.endswith(","):
        return "invalid"
    kind = "read"
    for layer, _ in css_parts(value, ","):
        words = [w for w, _ in css_parts(" ".join(layer.split()), " ") if w]
        lengths = [_shadow_length(w) for w in words]
        at = [i for i, length in enumerate(lengths) if length]
        colors = [w for w, length in zip(words, lengths) if not length and w != "inset"]
        if not 2 <= len(at) <= 4 or at[-1] - at[0] != len(at) - 1 or words.count("inset") > 1 or len(colors) > 1:
            return "invalid"
        # A blur can't be below zero; a calculation that comes to less counts as zero.
        if len(at) > 2 and re.match(r"-(?![0.]+(?![\d.]))", words[at[2]]):
            return "invalid"
        color = _shadow_color(colors[0]) if colors else "read"
        if color == "invalid":
            return "invalid"
        if color == "browser" or "browser" in lengths:
            kind = "browser"
    return kind


def unsupported_mod_value(prop: str, value: str) -> bool:
    """CardCompat.checkDeclarations and checkCardValue for a mod-card's own surface."""
    if prop.startswith("--"):
        return False
    if prop not in MOD_PROPERTIES:
        return (prop not in COMPAT["benignProperties"] and prop not in COMPAT["knownGaps"]
                and value not in COMPAT["benignValues"].get(prop, ()))
    if "__tpl__" in value or "var(" in value:
        return False
    if prop in ("background", "background-image"):
        return (any(word in value for word in ("url(", "image-set(", "radial-gradient", "conic-gradient", "repeating-"))
                or any(delimiter == "," for _, delimiter in css_parts(value, ",")))
    if prop in BORDER_DECLARATIONS:
        return bool(BORDER_STYLES.intersection(value.split())) or unread_side_border(prop, value)
    if prop in COMPAT["cardSideBorderProperties"]:
        return unread_side_border(prop, value)
    if prop == "box-shadow":
        return shadow_kind(value) == "browser"
    if prop == "height":
        return value not in UNSET | {"100%", "inherit", "fit-content"}
    return False


def unsupported_mod_placement(placement: dict) -> bool:
    """Only the winning placement declarations count, even across separate host rules."""
    position = placement.get("position", "static")
    pinned = position in ("fixed", "absolute")
    width = placement.get("width", "auto")
    offsets = {k: v for k, v in placement.items() if k in OFFSETS and v not in UNSET}
    transform = placement.get("transform", "none")
    if not pinned:
        return (position not in {"static", "relative", "initial", "unset", "inherit"}
                or width not in UNSET | {"100%"} or transform != "none")
    if width not in UNSET:
        length = PINNED_LENGTH.fullmatch(width)
        if not length or not NUMBER.fullmatch(length[1]) or float(length[1]) <= 0:
            return True
    if ("top" in offsets and "bottom" in offsets) or any(not PINNED_LENGTH.fullmatch(v) for v in offsets.values()):
        return True
    return unsupported_centering(transform, offsets)


def unsupported_centering(transform: str, offsets: dict) -> bool:
    if transform == "none":
        return False
    # CardCompat.centeredAxes allows one half-width or half-height shift per axis.
    centered = set()
    for fn, _ in css_parts(transform, " "):
        if not fn:
            continue
        match = re.fullmatch(r"translate([xy]?)\((.*)\)", fn)
        if not match:
            return True
        axes = match[1] or "xy"
        args = [arg.strip() for arg in match[2].split(",")]
        if len(args) > len(axes):
            return True
        for axis, arg in zip(axes, args):
            if arg in ("0", "0px", "0%"):
                continue
            if arg != "-50%" or axis in centered:
                return True
            centered.add(axis)
    return ("x" in centered and (offsets.get("left") != "50%" or "right" in offsets)
            or "y" in centered and (offsets.get("top") != "50%" or "bottom" in offsets))


# An interaction-only selector has no effect at rest. If another selector in the
# same list targets the host, CardCompat still checks that rule's declarations.
MOD_HOST = re.compile(r":host\((?:\.[\w-]+)+\)(?:(?:\s*>\s*|\s+)ha-card)?|:host(?: (?:> )?ha-card)?|\.")
MOD_CARD = re.compile(r"ha-card(?:\.[\w-]+|#[\w-]+|\[[^\]]*\]|:[a-z-]+)*")
PSEUDO_CLASS = re.compile(r":([a-z-]+)")


def mod_rule_applies(selectors: str) -> bool | None:
    """Return None for selectors outside the modeled subset, False for an inactive rule."""
    applies = False
    for selector, _ in css_parts(selectors.lower(), ","):
        selector = " ".join(selector.split())
        if not selector or "__tpl__" in selector:
            continue
        if MOD_HOST.fullmatch(selector):
            applies = True
            continue
        if not MOD_CARD.fullmatch(selector):
            return None
        states = PSEUDO_CLASS.findall(re.sub(r"\[[^\]]*\]", "", selector))
        if not states:
            applies = True
        elif any(state not in COMPAT["benignPseudoClasses"] for state in states):
            return None
    return applies


MUSHROOM_PARTS = {"custom:mushroom-template-card": "mushroomTemplateParts", "custom:mushroom-title-card": "mushroomTitleParts",
                  "custom:mushroom-chips-card": None, "custom:mushroom-empty-card": None}


def finds_nothing(card_type: str, selector: str, own: set) -> bool:
    """MushroomParts.findsNothing: the selector needs a tag or class that Mushroom 5's card doesn't have."""
    if not card_type.startswith("custom:mushroom-") or card_type not in COMPAT["nativeHacsTypes"]:
        return False
    key = MUSHROOM_PARTS.get(card_type, "mushroomCardParts")
    if key is None or "\\" in selector or "__tpl__" in selector:
        return False
    parts = COMPAT[key]
    s = re.sub(r"\[[^\]]*\]", "", selector)
    while re.search(r"\([^()]*\)", s):
        s = re.sub(r"\([^()]*\)", "", s)
    for mark, name in re.findall(r"(::?|[.#])?([a-zA-Z_][\w-]*)", s):
        if (mark == "" and name.lower() not in parts or mark == "#" and f"#{name}" not in parts
                or mark == "." and f".{name}" not in parts and name not in own and not name.startswith("type-")):
            return True
    return False


# MushroomTitleCss: the selectors for the title card's own parts, their specificity, and Mushroom's rules after card-mod's.
TITLE_HOLDERS = {":host": (0, 10), "ha-card": (1, 1), ".header": (1, 10), "ha-card.header": (1, 11), "div": (2, 1)}
TITLE_TARGETS = {"ha-card": ("card", 1), ".header": ("card", 10), "ha-card.header": ("card", 11), ".title": ("text", 10), "h1": ("text", 1),
                 "h1.title": ("text", 11), ".subtitle": ("text", 10), "h2": ("text", 1), "h2.subtitle": ("text", 11)}
TITLE_LENGTH = re.compile(r"[+-]?(?:\d+(?:\.\d+)?|\.\d+)(?:px|r?em|%|vw|vh)|[+-]?0+(?:\.0+)?")


def title_target(selector: str):
    steps = selector.split()
    if not steps or steps[-1] not in TITLE_TARGETS:
        return None
    part, weight = TITLE_TARGETS[steps[-1]]
    level = -1
    for step in steps[:-1]:
        at, more = TITLE_HOLDERS.get(step, (-1, 0))
        if at <= level or part == "card" and at > 0:
            return None
        level = at
        weight += more
    return part, weight


def title_length(value: str) -> bool:
    fn = re.fullmatch(r"(clamp|min|max)\((.*)\)", value, re.S)
    if fn:
        args = [arg for arg, _ in css_parts(fn[2], ",") if arg]
        return all(map(title_length, args)) and (fn[1] != "clamp" or len(args) == 3)
    return bool(TITLE_LENGTH.fullmatch(value))


def draws_title(part: str, weight: int, prop: str, value: str, important: bool) -> bool:
    if part == "card":
        own = 10 if (prop.startswith(("padding", "background")) or prop in ("box-shadow", "text-align", "display")
                     or prop.startswith("border") and not prop.endswith("radius")) else -1
    elif prop.startswith("margin") or prop == "white-space":
        own = 11
    else:
        own = 10 if prop in ("color", "font-size", "font-weight", "line-height", "letter-spacing") else -1
    if not important and weight <= own:
        return True
    unknown = "var(" in value or "__tpl__" in value
    if part == "card":
        if own < 0:  # What isn't Mushroom's (a margin, a position) works as on any card.
            return not (prop == "animation" and value != "none" or prop.startswith(("border-image", "animation-")))
        if prop.startswith("padding"):
            sides = value.split()
            # A share is of the card's width: the web view works it out.
            return "%" not in value and (unknown or title_length(value) or len(sides) <= 4 and all(map(title_length, sides)))
        return prop.startswith(("background", "border", "box-shadow")) and value in ("none", "0", "0px", "transparent")
    if prop == "color":
        return unknown or value in ("inherit", "unset", "currentcolor") or css_paint(value, "color")
    if prop == "font-family":
        return value not in ("initial", "revert", "revert-layer")
    if prop in ("font-size", "line-height", "letter-spacing"):
        return (unknown or title_length(value) and not (prop == "letter-spacing" and "%" in value)
                or prop != "font-size" and value == "normal" or prop == "line-height" and bool(re.fullmatch(r"[+-]?(?:\d+\.?\d*|\.\d+)", value)))
    if prop == "font-weight":
        return unknown or value in ("normal", "bold") or value.isascii() and value.isdigit() and 1 <= int(value) <= 1000
    if prop == "margin":
        return value in ("0", "0px")
    return prop in COMPAT["benignProperties"] or value in COMPAT["benignValues"].get(prop, ())


TEXT_SHADOW_LENGTH = re.compile(r"([+-]?(?:\d+(?:\.\d+)?|\.\d+))(px|em|rem)?")


def draws_text_shadow(card_type: str, value: str, own: bool) -> bool:
    """Whether Vitro draws the `text-shadow` (CssTextShadow.read): on ha-card, up to 8, each of 2 or 3 lengths side by side and a color."""
    if not (own and card_type in COMPAT["textShadowTypes"]):
        return value == "none"
    if value in ("none", "initial") or "__tpl__" in value or "var(" in value:
        return True
    value = re.sub(r"[ \t\r\n\f]+", " ", value).strip(" ")
    shadows = _split_top_level(value, ",")
    return len(shadows) <= 8 and all(draws_one_text_shadow(shadow) for shadow in shadows)


def draws_one_text_shadow(value: str) -> bool:
    # Not css_parts, which takes a non-breaking space off: it's no space in CSS.
    words = [word for word in _split_top_level(value, " ") if word]
    sizes = []
    for word in words:
        m = TEXT_SHADOW_LENGTH.fullmatch(word)
        size = float(m[1]) * (1 if m[2] == "px" else 14) if m and (m[2] or float(m[1]) == 0) else None
        sizes.append(size)
    at = [i for i, size in enumerate(sizes) if size is not None]
    if len(at) not in (2, 3) or len(words) != len(at) + 1 or at[-1] - at[0] != len(at) - 1:
        return False
    color = words[sizes.index(None)]
    return (color == "transparent" or css_paint(color, "color")) and all(abs(sizes[i]) <= 100 for i in at) and (len(at) < 3 or sizes[at[2]] >= 0)


def text_apart(style: object) -> bool:
    """A card with a shadow and, inside it, a text with its own or none, faded or hidden (CssTextShadow.textApart)."""
    css = "\n".join(v for v in (style.values() if isinstance(style, dict) else [style]) if isinstance(v, str))
    css = re.sub(r"\{%.*?%\}|\{\{.*?\}\}|\{#.*?#\}", "", css, flags=re.S)
    return bool(re.search(r"text-shadow\s*:(?!\s*(?:none|initial)\b)", css, re.I)
                and re.search(r"(?:^|[\s;{])(?:text-shadow|opacity|visibility)\s*:", re.sub(r"(?:ha-card|:host)\s*\{[^{}]*\}", " ", css, flags=re.I), re.I))


def unsupported_sheet(css, card_type: str, own: bool, classes=frozenset(), has_features: bool = False) -> bool:
    if not isinstance(css, str):
        return True
    title = own and card_type == "custom:mushroom-title-card"
    targets = []
    # Preserve a value for templated declarations, like CardCompat.checkSheetUncached.
    text = JINJA.sub(lambda m: "__tpl__" if m[0].startswith("{{") else " ", strip_css_comments(resolve_media(css, MEDIA_QUERY.search)))
    depth = 0
    in_keyframes = False
    mod = card_type == "custom:mod-card"
    stack = card_type in COMPAT["stackTypes"]
    surface = False
    applies = True
    class_rule = False
    placement = {}
    important = set()
    for part, delimiter in css_parts(text):
        was_in_rule = depth > 0
        if delimiter == "{":
            depth += 1
        elif delimiter == "}":
            depth = max(0, depth - 1)
        if in_keyframes:
            # Skip the definition, including nested from/to and percentage selectors.
            in_keyframes = depth > 0
            continue
        at = AT_RULE.match(part)
        if at:
            name = at.group(1).lower()
            if name in KEYFRAMES and delimiter == "{" and not was_in_rule:
                in_keyframes = True
            elif name != "charset":
                return True
        elif delimiter == "{":
            if own and not was_in_rule and card_type.startswith("custom:mushroom-"):
                found = [sel for sel, _ in css_parts(part, ",") if sel and not finds_nothing(card_type, sel, classes)]
                targets = [t for t in map(title_target, found) if t] if title else []
                part = ", ".join(sel for sel in found if not (title and title_target(sel)))
                applies = bool(part)
            if mod:
                applies = mod_rule_applies(part)
                class_rule = bool(re.search(r"\.[\w-]", part))
                if applies is None or was_in_rule:
                    return True
            elif "$:" in part or "::" in part or LEGACY_PSEUDO.search(part):
                return True
            elif own and card_type not in ("markdown", "clock"):
                selectors = (sel.strip() for sel in part.split(","))
                if any(sel and not OWN_CARD_SELECTOR.match(sel) for sel in selectors):
                    return True
            # A stack has only its host. Clock and Markdown also have selectors inside the card.
            surface = own
            if stack:
                surface = own and any(sel.lower() == ":host" or sel.endswith(")") for sel, _ in css_parts(part, ","))
            elif own and card_type in ("markdown", "clock"):
                surface = any(OWN_CARD_SELECTOR.match(sel) for sel, _ in css_parts(part, ","))
        elif was_in_rule and targets and part:
            name, _, raw = part.partition(":")
            prop, value = name.strip().lower(), IMPORTANT.sub("", raw).strip().lower()
            if prop and value and not all(draws_title(*t, prop, value, bool(IMPORTANT.search(raw))) for t in targets):
                return True
        elif was_in_rule and applies and card_type not in COMPAT["cardModNotApplied"]:
            name, _, raw = part.partition(":")
            prop = name.strip().lower()
            value = IMPORTANT.sub("", raw).strip().lower()
            if not prop or not value:
                continue
            if mod and prop in PLACEMENT:
                # CardModClasses selects placement by the card's live classes before
                # resolving priorities. Don't certify geometry without that match.
                if class_rule:
                    return True
                if IMPORTANT.search(raw):
                    important.add(prop)
                elif prop in important:
                    continue
                placement[prop] = value
                continue
            if mod:
                if unsupported_mod_value(prop, value):
                    return True
            elif (prop == "animation" and value != "none" or prop == "border-image" or unread_side_border(prop, value)
                  or prop.startswith(("border-image-", "animation-"))
                  or prop == "text-shadow" and not draws_text_shadow(card_type, value, own)
                  or (surface and prop.startswith("margin") and prop in COMPAT["cardProperties"] and card_margin_undrawn(value))
                  or (prop == "font-weight" and own and card_type == "custom:mushroom-template-card" and has_features)
                  or (card_type == "custom:horizon-card" and prop.startswith("--hc-"))):
                return True
    return mod and unsupported_mod_placement(placement)


# The digital clock's date (the engine's ClockDateStyles; the site has the same in vitroClockDate.ts). Each text is read
# once from start to end, so a long one takes no more than its length.
CLOCK_DATE_PARTS = {".date-container", ".date", ".date-line"}
CLOCK_MARQUEE = "ha-marquee-text"
CLOCK_PICKS = re.compile(r":(?:is|where)$", re.I)
CLOCK_CSS_NAME = re.compile(r"[\w-]*")
CLOCK_CSS_LENGTH = re.compile(r"(?<![\w.])(-?)(\d+(?:\.\d+)?|\.\d+)([a-z]+|%)?")
CLOCK_CSS_FUNCTION = re.compile(r"(?<![\w-])([a-z][\w-]*)\(")
CSS_WIDE = {"initial", "unset", "revert", "revert-layer", "inherit"}
DEEPEST_SELECTOR = 8


def clock_date_part(selector: str):
    """The part of the date a selector styles, by its last compound; None when it styles something else.

    A date class in an `:is()` or a `:where()` counts, whatever else is in it, and so does a selector with an escape,
    which isn't read here.
    """
    s, found, depth, picks, starts, i = selector.strip(), None, 0, False, True, 0
    if "\\" in s:
        return ".date"
    while i < len(s):
        c, after = s[i], i + 1
        between = c.isspace() or c in ">+~"
        if c in "\"'":
            after = s.find(c, after) + 1 or len(s)
        elif c in "([":
            if depth == 0:
                picks = bool(CLOCK_PICKS.search(s[max(i - 6, 0):i]))
            depth += 1
        elif c in ")]":
            depth = max(depth - 1, 0)
        elif depth == 0 and between:
            found = None
        elif picks and depth and c == "." or depth == 0 and (c == "." or starts and (c.isalnum() or c in "-_")):
            after = CLOCK_CSS_NAME.match(s, after).end()
            if s[i:after] in CLOCK_DATE_PARTS:
                found = s[i:after]
            elif s[i:after].lower() == CLOCK_MARQUEE:
                found = CLOCK_MARQUEE
        starts = depth == 0 and between
        i = after
    return found


def needs_interaction(selector: str, level: int = 0) -> bool:
    """Whether a selector never matches at rest (CardCompat.requiresInteraction): `.date:hover`, `:is(:hover, :focus)`."""
    if level > DEEPEST_SELECTOR:
        return False
    depth = start = 0
    name = pseudo = ""
    for i, c in enumerate(selector):
        if c in "([":
            if depth == 0:
                start, name = i + 1, pseudo if c == "(" else ""
            depth += 1
        elif c in ")]" and depth:
            depth -= 1
            if depth == 0 and name in ("is", "where") and all(
                    needs_interaction(part, level + 1) for part, _ in css_parts(selector[start:i], ",")):
                return True
        if depth == 0:
            if c == ":":
                pseudo = CLOCK_CSS_NAME.match(selector, i + 1)[0].lower()
                if pseudo in COMPAT["benignPseudoClasses"] and selector[i - 1:i] != ":":
                    return True
            elif not (c.isalnum() or c in "-_"):
                pseudo = ""
    return False


def is_checkable(value: str) -> bool:
    """A value with a template or `var()` can't be worked out here."""
    return "__tpl__" not in value and "var(" not in value


def is_some_length(length) -> bool:
    return any(c in "123456789" for c in length[2])


def card_margin_undrawn(value: str) -> bool:
    """Whether a card drops its margin because of a negative length, a relative unit or a function."""
    if not is_checkable(value):
        return False
    if CLOCK_CSS_FUNCTION.search(value):
        return True
    lengths = list(CLOCK_CSS_LENGTH.finditer(value))
    return any(map(is_some_length, lengths)) and any(
        n[1] and is_some_length(n) or n[3] and n[3] not in ("px", "em", "rem") for n in lengths)


def clock_date_undrawn(css: str) -> list:
    """What a `hui-clock-card-digital$` sheet sets on the clock's date that Vitro doesn't draw: each part and property."""
    out, parts, depth, rule = {}, [], 0, []
    text = JINJA.sub(lambda m: "__tpl__" if m[0].startswith("{{") else " ", strip_css_comments(resolve_media(css, MEDIA_QUERY.search)))
    for piece, delimiter in css_parts(text):
        if delimiter == "{":
            styled = [sel for sel, _ in css_parts(piece, ",") if "__tpl__" not in sel and not needs_interaction(sel)]
            parts = [p for p in dict.fromkeys(map(clock_date_part, styled)) if p]
            rule = []
        elif depth and parts:
            name, _, raw = piece.partition(":")
            prop, value = name.strip().lower(), " ".join(IMPORTANT.sub("", raw).lower().split())
            rule.append((prop, value))
        if delimiter == "}":
            out.update({f"{part} {{ {prop} }}": None for prop, value in rule for part in parts
                        if value and clock_date_leaves_out(part, prop, value) and not clock_border_has_no_width(prop, value, rule)})
            rule = []
        depth += (delimiter == "{") - (delimiter == "}")
    return list(out)


def clock_border_has_no_width(prop: str, value: str, rule: list) -> bool:
    """A border that shows nothing, as its rule itself gives it no width. A style alone is 3 px wide."""
    if not prop.startswith("border"):
        return False
    if not prop.endswith("-style"):
        return any(word in ("0", "0px") for word in value.split())
    return any(name in ("border-width", prop[:-5] + "width") and v and set(v.split()) <= {"0", "0px"} for name, v in rule)


def clock_date_leaves_out(part: str, prop: str, value: str) -> bool:
    harmless = COMPAT["clockDateUndrawn"].get(prop)
    words = [word for word, _ in css_parts(value, " ") if word]
    if harmless is None or value in CSS_WIDE or all(word in harmless for word in words):
        return False
    if part != ".date-container":
        return True
    # The container's top is drawn. With a shorthand, the other sides have to be none.
    if prop in ("margin-top", "margin-block-start"):
        top = value
    elif prop in ("margin", "margin-block") and len(words) > (2 if prop == "margin" else 1) and all(side in ("0", "0px", "auto") for side in words[1:]):
        top = words[0]
    else:
        return True
    return is_checkable(value) and (any(f != "calc" for f in CLOCK_CSS_FUNCTION.findall(top)) or any(
        is_some_length(n) and n[3] and n[3] not in ("px", "em", "rem", "pt") for n in CLOCK_CSS_LENGTH.finditer(top)))


def card_mod_reason(card: dict, card_type: str):
    """Why the card's card_mod isn't drawn natively (a coarse check), or None."""
    cm = card.get("card_mod")
    if not isinstance(cm, dict):
        return None
    style = cm.get("style")
    names = cm.get("class")
    classes = set(names.split(" ") if isinstance(names, str) else map(str, names) if isinstance(names, list) else ())
    has_features = bool(card.get("features"))
    if isinstance(style, dict):
        # A path whose first step isn't in the card (`mushroom-shape-icon$`) reaches nothing (MushroomParts.pathFindsNothing).
        first = {k: next(filter(None, re.split(r"[$ ]", str(k))), ".") for k in style}
        reached = {k: v for k, v in style.items() if first[k] == "." or not finds_nothing(card_type, first[k], set())}
        unsupported = any(not supported_style_key(card_type, k) or unsupported_sheet(v, card_type, k == ".", classes, has_features)
                          for k, v in reached.items())
    else:
        unsupported = isinstance(style, str) and unsupported_sheet(style, card_type, True, classes, has_features)
    if unsupported or card_type == "markdown" and text_apart(style):
        return "card_mod uses an unsupported selector, at-rule or declaration"
    digital = style.get("hui-clock-card-digital$") if card_type == "clock" and isinstance(style, dict) else None
    undrawn = clock_date_undrawn(digital) if isinstance(digital, str) else []
    if undrawn:
        return "; ".join(f"card_mod `hui-clock-card-digital$` `{p}` isn't drawn natively" for p in undrawn)
    # card-mod's ID for each browser, which only its own script has (CardModTemplate.named).
    texts = style.values() if isinstance(style, dict) else [style]
    jinja = [m[0] for t in texts if isinstance(t, str) if (m := re.search(r"\{[{%].*[}%]\}", t, re.S))]
    if any(re.search(r"\bbrowser\b", block) for block in jinja):
        return "card_mod names `browser` in a template"
    return None


def card_type_of(card: dict) -> str:
    """The card's type as the engine parses it: `entities` when it has none."""
    t = card.get("type")
    return "entities" if t is None or t == "" else str(t)


def option_reasons(card: dict, ctype: str) -> list[str]:
    """What sends a custom card Vitro draws to its island (CardCompat.checkOptions): the strict rule, then its own checks."""
    if ctype == "custom:mini-graph-card" and mini_graph_card_refused(card):
        return []
    out = list(native_option_reasons(card, ctype))
    if ctype == "custom:button-card":
        reason = button_card_reason(card, TEMPLATES, TEMPLATES_URL)
        if reason:
            out.append(f"button-card with {reason}")
    if ctype == "custom:bubble-card":
        out += bubble_sub_reasons(card)
    if ctype == "custom:swipe-card":
        reason = swipe_card_reason(card)
        if reason:
            out.append(f"swipe-card with {reason}")
    if ctype == "custom:weather-card" and not (isinstance(card.get("entity"), str) and card["entity"]):
        out.append("weather-card without an entity")
    if ctype == "custom:clock-weather-card":
        out += clock_weather_card_reasons(card)
    if ctype == "custom:bar-card":
        reason = bar_card_reason(card)
        if reason:
            out.append(reason)
    if ctype == "custom:mini-media-player":
        out += mini_media_player_reasons(card)
    if ctype == "custom:mini-graph-card":
        out += mini_graph_card_reasons(card)
    if ctype == "custom:auto-entities":
        if _has_unsafe_auto_entities_regex(card):
            out.append("an auto-entities regex with nested quantifiers")
        if _has_auto_entities_dynamic_options(card):
            out.append("auto-entities options with this.entity_id or eval_js")
    return out


def as_list(value) -> list:
    """A list as the engine reads one (optJSONArray): anything else is no list."""
    return value if isinstance(value, list) else []


def generated_param(card: dict) -> str | None:
    """Auto-Entities v1.16.1 main.ts:167–171 spreads the inner config over the generated field."""
    raw = card.get("card_param")
    param = raw if isinstance(raw, str) and raw else ("entities" if raw in (None, "") else json.dumps(raw))
    return None if isinstance(card.get("card"), dict) and param in card["card"] else param


def produced_cards(card: dict, ctype: str, per_entity: bool) -> list[tuple[str, int, dict]]:
    """The cards a card builds one level down (CardRouter.producedCards): a report label, the index, the card."""
    out = []
    if ctype in CONTAINER_TYPES and ctype not in ("conditional", "custom:mod-card"):
        # Each child keeps its index among the parsed cards, also when a layout-break before it isn't built.
        kids = list(enumerate(c for c in as_list(card.get("cards")) if isinstance(c, dict)))
        if ctype == "custom:vertical-stack-in-card":
            kids = [(i, c) for i, c in kids if card_type_of(c) != "divider"]
        if ctype == "custom:layout-card" and str(card.get("layout_type") or "").removeprefix("custom:") in ("vertical-layout", "vertical"):
            kids = [(i, c) for i, c in kids if card_type_of(c) != "custom:layout-break"]
        out = [(f"{ctype}[{i}]", i, c) for i, c in kids]
    elif ctype in ("conditional", "custom:mod-card") and isinstance(card.get("card"), dict):
        out = [(f"{ctype}[0]", 0, card["card"])]
    elif ctype == "entities":
        # A row that is a card, a conditional row's included (EntityRowConfig.CARD_ROWS).
        for i, row in enumerate(as_list(card.get("entities"))):
            while isinstance(row, dict) and row.get("type") == "conditional":
                row = row.get("row")
            if isinstance(row, dict) and row.get("type") in CARD_ROWS:
                out.append((f"entities[{i}]", i, row))
    if ctype == "entity-filter":
        inner = dict(card["card"]) if isinstance(card.get("card"), dict) else {}
        inner.setdefault("type", "entities")
        # One that never reads them is drawn without them (EntityFilterConfig.takesEntities).
        if isinstance(card.get("entities"), list) and inner["type"] not in NATIVE_OPTIONS.get("filterSingleCards", ()):
            inner["entities"] = [
                {k: v for k, v in e.items() if k not in ("state_filter", "conditions")}
                if isinstance(e, dict) and ("state_filter" in e or "conditions" in e) else e
                for e in card["entities"]
            ]
        out.append(("card", len(out), inner))
        return out
    if ctype != "custom:auto-entities":
        return out
    # Only top-level keys change, so a shallow copy keeps the config (and its YAML aliases) as written.
    inner = dict(card["card"]) if isinstance(card.get("card"), dict) else {}
    inner.setdefault("type", "entities")
    param = generated_param(card)
    # Its explicit `entities:` entries are always among them: the strict rule checks them as the inner card's own, as
    # the engine's WebFallback does. Under `cards`, each is a card.
    if param and param != "cards" and isinstance(card.get("entities"), list):
        inner = _Inner(inner)
        inner[param] = card["entities"]
    generated = []
    if param == "cards":
        for entry in as_list(card.get("entities")):
            if isinstance(entry, str):
                generated.append({"type": "tile"})
            elif isinstance(entry, dict):
                built = dict({"type": "tile"}, **entry)
                built.pop("entity", None)
                generated.append(built)
        include = (card.get("filter") or {}).get("include") if isinstance(card.get("filter"), dict) else None
        for rule in include if isinstance(include, list) else []:
            opts = rule.get("options") if isinstance(rule, dict) else None
            generated.append(dict({"type": "tile"}, **opts) if isinstance(opts, dict) else {"type": "tile"})
        inner = _Inner(inner, cards=generated)
    out.append(("card", len(out), inner))
    if per_entity:
        out += [(f"entities[{i}]", len(out) + i, g) for i, g in enumerate(generated)]
    return out


def wrapped_built_in(card: dict, depth: int = 0) -> str | None:
    """The first built-in HA card type nested under any `card:` or `cards:` key inside a custom card Vitro doesn't draw
    natively, recursively (including inside nested lists/maps such as `tabs: [{ card: ... }]`), or None when every
    nested card is `custom:` (WebFallback.wrappedBuiltIn)."""
    if depth > 32:
        return None

    def inspect_card(child: dict) -> str | None:
        raw_type = child.get("type")
        child_type = raw_type.strip() if isinstance(raw_type, str) else ""
        if child_type and not child_type.startswith("custom:"):
            return child_type
        return wrapped_built_in(child, depth + 1)

    def walk(value, d: int) -> str | None:
        if d > 32:
            return None
        if isinstance(value, dict):
            return wrapped_built_in(value, d)
        if isinstance(value, list):
            for item in value:
                hit = walk(item, d + 1)
                if hit:
                    return hit
        return None

    nested = card.get("card")
    if isinstance(nested, dict):
        hit = inspect_card(nested)
        if hit:
            return hit
    for item in as_list(card.get("cards")):
        if isinstance(item, dict):
            hit = inspect_card(item)
            if hit:
                return hit
    for k, v in card.items():
        if k in ("card", "cards"):
            continue
        hit = walk(v, depth + 1)
        if hit:
            return hit
    return None


def js_truthy(value) -> bool:
    """JavaScript's truthiness: an empty list or object is true."""
    return isinstance(value, (list, dict)) or bool(value)


def energy_follower(card: dict, depth: int = 0) -> str | None:
    """The first custom card in `card`, itself or anywhere inside it, that takes its period from Home Assistant's energy
    collection, which an island's page doesn't have (WebFallback.energyFollower)."""
    if depth > 32:
        return None
    raw_type = card.get("type")
    ctype = raw_type.strip() if isinstance(raw_type, str) else ""
    if ctype.startswith("custom:") and ctype not in NATIVE_HACS_TYPES:
        off = COMPAT["energyFollowers"].get(ctype)
        if js_truthy(card.get("energy_date_selection")) or js_truthy(card.get("collection_key")) or (off is not None and card.get(off) is not False):
            return ctype

    def walk(value, d: int) -> str | None:
        if d > 32:
            return None
        if isinstance(value, dict):
            return energy_follower(value, d)
        if isinstance(value, list):
            return next((hit for item in value if (hit := walk(item, d + 1))), None)
        return None

    return next((hit for v in card.values() if (hit := walk(v, depth + 1))), None)


def needs_ha_frontend(card: dict) -> bool:
    """A built-in card, or a card that builds one at any depth: the island would draw those as plain summaries."""
    ctype = card_type_of(card)
    return (not ctype.startswith("custom:") or ctype == "custom:stack-in-card"
            or (ctype == "custom:vertical-stack-in-card" and any(isinstance(c, dict) and card_type_of(c) == "divider" for c in as_list(card.get("cards"))))
            or (ctype not in NATIVE_HACS_TYPES and wrapped_built_in(card) is not None)
            or any(needs_ha_frontend(c) for _, _, c in produced_cards(card, ctype, True)))


CONFIG_ROUTES = {"automation", "scene", "script", "tools", "integrations", "devices", "entities"}


def _opt_string(o, key: str, fallback: str = "") -> str:
    """A field as the engine reads it (optString): missing or null is the fallback, anything else as text."""
    v = o.get(key) if isinstance(o, dict) else None
    if v is None:
        return fallback
    return v if isinstance(v, str) else json.dumps(v)


def known_navigation(path: str) -> bool:
    """ShortcutDefaults.navigation: a path whose default label and icon Vitro knows without HA's frontend."""
    if not path:
        return True
    segments = re.split(r"[/?]", path.removeprefix("/"))
    panel = segments[0]
    sub = segments[1] if len(segments) > 1 else None
    at = lambda i: segments[i] if len(segments) > i else None  # noqa: E731
    if panel == "config" and sub == "areas" and at(2) == "area" and at(3):
        return True
    if panel == "config" and sub == "devices" and at(2) == "device" and at(3):
        return True
    if panel == "config" and sub in CONFIG_ROUTES:
        return True
    return sub is not None and sub.startswith("areas-")


def _has_nested_quantifier(pattern: str) -> bool:
    """Linear scan matching EntityFilterConfig.hasNestedQuantifier: nested quantifiers like (a+)+ or an alternation
    inside a repeated group like (a|aa)+$. `?` does not repeat, so (a|b)?x and ^(on|off)$ stay safe."""
    group_unsafe = [False] * 64
    depth = 0
    in_char_class = False
    n = len(pattern)
    i = 0
    while i < n:
        c = pattern[i]
        if c == "\\":
            i += 2
            continue
        if in_char_class:
            if c == "]":
                in_char_class = False
            i += 1
            continue
        if c == "[":
            in_char_class = True
        elif c == "(":
            if depth < len(group_unsafe):
                group_unsafe[depth] = False
            depth += 1
        elif c == ")":
            if depth > 0:
                depth -= 1
                inner_unsafe = group_unsafe[depth] if depth < len(group_unsafe) else True
                outer_repeat = (i + 1) < n and pattern[i + 1] in ("*", "+", "{")
                if inner_unsafe and outer_repeat:
                    return True
                if (inner_unsafe or outer_repeat) and 0 < depth <= len(group_unsafe):
                    group_unsafe[depth - 1] = True
        elif c in ("*", "+", "{", "|"):
            if 0 < depth <= len(group_unsafe):
                group_unsafe[depth - 1] = True
        i += 1
    return False


def _has_unsafe_entity_filter_regex(card: dict) -> bool:
    """True when an entity-filter card has a regex state_filter with nested quantifiers (card-level or per-entry)."""
    def has_in(arr) -> bool:
        if not isinstance(arr, list):
            return False
        for f in arr:
            if isinstance(f, dict) and _opt_string(f, "operator") == "regex" and isinstance(f.get("value"), str):
                if _has_nested_quantifier(f["value"]):
                    return True
        return False

    if has_in(card.get("state_filter")):
        return True
    entities = card.get("entities")
    if not isinstance(entities, list):
        return False
    return any(isinstance(e, dict) and has_in(e.get("state_filter")) for e in entities)


def _auto_entities_regex_body(v) -> str | None:
    if not isinstance(v, str):
        return None
    pat = v[2:] if v.startswith("$$") else v
    if pat.startswith("/") and pat.endswith("/"):
        return "" if len(pat) <= 2 else pat[1:-1]
    if "*" in pat:
        if pat.startswith("/"):
            return "" if len(pat) <= 2 else pat[1:-1]
        return "^" + pat.replace("*", ".*") + "$"
    return None


def _has_unsafe_auto_entities_regex(card: dict) -> bool:
    """True when an auto-entities card has a /regex/ or * glob with nested quantifiers in any filter rule."""
    def check_pat(v) -> bool:
        body = _auto_entities_regex_body(v)
        return body is not None and _has_nested_quantifier(body)

    def check_rule(rule, depth: int) -> bool:
        if not isinstance(rule, dict) or depth > 32:
            return False
        for k in ("domain", "entity_id", "state", "name"):
            if check_pat(rule.get(k)):
                return True
        attrs = rule.get("attributes")
        if isinstance(attrs, dict) and any(check_pat(v) for v in attrs.values()):
            return True
        if check_rule(rule.get("not"), depth + 1):
            return True
        for comb in ("or", "and"):
            arr = rule.get(comb)
            if isinstance(arr, list) and any(check_rule(item, depth + 1) for item in arr):
                return True
        return False

    flt = card.get("filter")
    if not isinstance(flt, dict):
        return False
    for key in ("include", "exclude"):
        arr = flt.get(key)
        if not isinstance(arr, list):
            continue
        for r in arr:
            if not isinstance(r, dict):
                continue
            if key == "include" and r.get("type") is not None:
                continue
            if check_rule(r, 0):
                return True
    return False


def _has_auto_entities_dynamic_options(card: dict) -> bool:
    """True when an auto-entities card uses this.entity_id substitution or eval_js: true in options (#3616)."""
    def has_this_id(v, depth: int) -> bool:
        if depth > 32:
            return False
        if isinstance(v, str):
            return "this.entity_id" in v
        if isinstance(v, list):
            return any(has_this_id(x, depth + 1) for x in v)
        if isinstance(v, dict):
            return any(("this.entity_id" in str(k)) or has_this_id(val, depth + 1) for k, val in v.items())
        return False

    def is_dyn(o) -> bool:
        return isinstance(o, dict) and (o.get("eval_js") is True or has_this_id(o, 0))

    if card.get("eval_js") is True:
        return True
    entities = card.get("entities")
    if isinstance(entities, list) and any(is_dyn(e) for e in entities):
        return True
    flt = card.get("filter")
    include = flt.get("include") if isinstance(flt, dict) else None
    return isinstance(include, list) and any(isinstance(r, dict) and is_dyn(r.get("options")) for r in include)


_GRADIENT_FN = re.compile(r"^(repeating-)?(linear|radial)-gradient\((.*)\)$", re.I | re.S)
_GRADIENT_LEN = re.compile(r"^-?[\d.]+(?:px|%)?$")
_GRADIENT_KEYWORDS = {
    "to", "at", "circle", "ellipse", "closest-side", "closest-corner", "farthest-side", "farthest-corner",
    "left", "right", "top", "bottom", "center",
}


def _split_top_level(s: str, sep: str) -> list[str]:
    out = []
    cur = []
    depth = 0
    for ch in s:
        if ch == "(":
            depth += 1
            cur.append(ch)
        elif ch == ")":
            depth = max(0, depth - 1)
            cur.append(ch)
        elif depth == 0 and ch == sep:
            out.append("".join(cur))
            cur = []
        else:
            cur.append(ch)
    out.append("".join(cur))
    return out


def _is_gradient_color(tok: str) -> bool:
    t = tok.strip().lower()
    if not t:
        return False
    if t in ("transparent", "currentcolor"):
        return True
    if re.fullmatch(r"#(?:[0-9a-f]{3}|[0-9a-f]{4}|[0-9a-f]{6}|[0-9a-f]{8})", t):
        return True
    if re.match(r"^(?:rgb|rgba|hsl|hsla|hwb|oklch|oklab|lab|lch|color|color-mix|var)\(", t):
        return True
    return bool(re.fullmatch(r"[a-z]+", t)) and t not in _GRADIENT_KEYWORDS


def _valid_gradient_stops(args: list[str]) -> bool:
    stops = 0
    last_hint = False
    for a in args:
        toks = [x.strip() for x in _split_top_level(a.strip(), " ") if x.strip()]
        if not toks:
            continue
        if _is_gradient_color(toks[0]):
            if len(toks) > 3 or any(not _GRADIENT_LEN.fullmatch(p) for p in toks[1:]):
                return False
            stops += 1
            last_hint = False
        elif len(toks) == 1 and _GRADIENT_LEN.fullmatch(toks[0]) and stops > 0 and not last_hint:
            last_hint = True
        else:
            return False
    return stops >= 2 and not last_hint


def _valid_radial_position(pos: str) -> bool:
    toks = [t for t in pos.strip().split() if t]
    if not toks or len(toks) > 2:
        return False
    return all(t in ("left", "center", "right", "top", "bottom") or _GRADIENT_LEN.fullmatch(t) for t in toks)


def _valid_linear_gradient(body: str) -> bool:
    args = [x.strip() for x in _split_top_level(body, ",")]
    if not args:
        return False
    first = args[0].lower()
    has_dir = bool(re.fullmatch(r"-?[\d.]+(?:deg|turn|rad)", first)) or (
        first.startswith("to ") and all(w in ("top", "bottom", "left", "right") for w in first[3:].split())
    )
    return _valid_gradient_stops(args[1:] if has_dir else args)


def _valid_radial_gradient(body: str) -> bool:
    args = [x.strip() for x in _split_top_level(body, ",")]
    if not args:
        return False
    head = args[0].lower()
    first_tok = (_split_top_level(head, " ")[0] if head else "").strip()
    is_shape = not _is_gradient_color(head) and not _is_gradient_color(first_tok)
    if is_shape:
        if head.startswith("at "):
            shape_part, pos_part = "", head[3:].strip()
        elif " at " in head:
            shape_part, pos_part = head.split(" at ", 1)
            shape_part, pos_part = shape_part.strip(), pos_part.strip()
        else:
            shape_part, pos_part = head, ""
        for tok in shape_part.split():
            if tok not in ("circle", "ellipse", "closest-side", "closest-corner", "farthest-side", "farthest-corner") and not _GRADIENT_LEN.fullmatch(tok):
                return False
        if pos_part and not _valid_radial_position(pos_part):
            return False
    return _valid_gradient_stops(args[1:] if is_shape else args)


def _is_supported_strict_gradient(raw: str) -> bool:
    s = re.sub(r"\s+", " ", raw).strip()
    parts = _split_top_level(s, ",")
    layers = 0
    for i, part in enumerate(parts):
        p = part.strip()
        if not p:
            return False
        m = _GRADIENT_FN.fullmatch(p)
        layer_color = False
        if m is None and i == len(parts) - 1:
            toks = [x.strip() for x in _split_top_level(p, " ") if x.strip()]
            image = next((t for t in toks if _GRADIENT_FN.fullmatch(t)), None)
            others = [t for t in toks if t is not image]
            if len(others) > 1:
                return False
            if len(others) == 1:
                if not _is_gradient_color(others[0]):
                    return False
                layer_color = True
            if image is not None:
                p = image
                m = _GRADIENT_FN.fullmatch(p)
        if m is None:
            if not layer_color:
                return False
            continue
        if m.group(1):
            return False
        ok = _valid_linear_gradient(m.group(3)) if m.group(2).lower() == "linear" else _valid_radial_gradient(m.group(3))
        if not ok:
            return False
        layers += 1
    return layers > 0


def _clock_selector_matches(selectors: str, classes: set[str]) -> bool:
    for selector, _ in css_parts(selectors.lower(), ","):
        s = " ".join(selector.split())
        if not s or not mod_rule_applies(s):
            continue
        needed = re.findall(r"\.([\w-]+)", s)
        if all(c in classes for c in needed):
            return True
    return False


def _has_unsupported_analog_face_background(card: dict) -> bool:
    """WebFallback.hasUnsupportedAnalogFaceBackground for static `card_mod` on an analog clock."""
    cm = card.get("card_mod")
    if not isinstance(cm, dict):
        return False
    style = cm.get("style")
    css = style if isinstance(style, str) else (style.get(".") if isinstance(style, dict) else None)
    if not isinstance(css, str) or "{{" in css or "{%" in css:
        return False
    classes = {"no-background"} if card.get("no_background") is True else set()
    last = None
    depth = 0
    in_host = False
    for part, delimiter in css_parts(strip_css_comments(css)):
        if delimiter == "{":
            depth += 1
            if depth == 1:
                in_host = _clock_selector_matches(part, classes)
        elif delimiter == "}":
            if depth == 1 and in_host and ":" in part:
                k, v = part.split(":", 1)
                if k.strip().lower() == "--ha-clock-card-analog-face-background":
                    last = re.sub(r"\s*!\s*important\s*$", "", v, flags=re.I).strip()
            depth = max(0, depth - 1)
            if depth == 0:
                in_host = False
        elif depth == 1 and in_host and ":" in part:
            k, v = part.split(":", 1)
            if k.strip().lower() == "--ha-clock-card-analog-face-background":
                last = re.sub(r"\s*!\s*important\s*$", "", v, flags=re.I).strip()
    if not last:
        return False
    lower = last.lower()
    if "var(" in lower:
        return False
    if "url(" in lower or "image-set(" in lower or "conic-gradient" in lower or "repeating-" in lower:
        return True
    return "gradient(" in lower and not _is_supported_strict_gradient(last)


def button_element_reasons(card: dict) -> list[str]:
    """A button-card on a picture-elements card that Vitro doesn't draw (WebFallback.buttonElementReason): a browser view's
    page would cover the picture."""
    out = []
    for el in card.get("elements") if isinstance(card.get("elements"), list) else []:
        kind = el.get("type") if isinstance(el, dict) else None
        if kind == "conditional":
            out += button_element_reasons(el)
        elif kind == "custom:button-card":
            why = option_reasons(el, kind)
            mod = card_mod_reason(el, kind)
            if why or mod:
                out.append(f"a `{kind}` on a picture-elements card (change this and Vitro draws it: {why[0] if why else mod})")
    return out


def own_frontend_reasons(card: dict, ctype: str) -> list[str]:
    """WebFallback's own card rules: a `shortcut` whose default label or icon only HA's frontend knows (a page's title,
    an action's name), and an `iframe` of HA's own pages, which a loopback island page can't frame."""
    if ctype == "iframe" and card.get("url"):
        url = _opt_string(card, "url").strip()
        return [] if re.match(r"[A-Za-z][A-Za-z0-9+.\-]*://", url) else ["an `iframe` card of a Home Assistant page"]
    if ctype != "shortcut":
        return []
    if _opt_string(card, "label") and _opt_string(card, "icon"):
        return []
    tap = card.get("tap_action") if isinstance(card.get("tap_action"), dict) else None
    action = _opt_string(tap, "action", "none") if tap is not None else "none"
    if action in ("perform-action", "call-service"):
        return ["a `shortcut` card that shows its action's name or icon"]
    if action == "navigate" and not known_navigation(_opt_string(tap, "navigation_path")):
        return ["a `shortcut` card that shows the page it opens by its title or icon"]
    return []


# Bubble Card's pop-ups (the engine's BubblePopUps).
POP_UP_STACKS = {"vertical-stack", "horizontal-stack", "grid", "custom:stack-in-card", "custom:vertical-stack-in-card"}


def is_pop_up(card) -> bool:
    return isinstance(card, dict) and card.get("type") == "custom:bubble-card" and card.get("card_type") == "pop-up"


def is_old_pop_up(card) -> bool:
    """The format before 3.2.0: a card of the stack that holds its content."""
    return is_pop_up(card) and not isinstance(card.get("cards"), list)


def pop_ups_of(card: dict) -> list[dict]:
    """The pop-ups a card is (itself, or an old one's stack): closed, it draws nothing. None for any other card."""
    if is_pop_up(card):
        return [card]
    cards = card.get("cards")
    return [c for c in cards if is_old_pop_up(c)] if card_type_of(card) in POP_UP_STACKS and isinstance(cards, list) else []


def bubble_frontend_reason(card: dict) -> str | None:
    """A triggered pop-up or fixed footer in this card or one it builds needs HA's whole view."""
    pop_ups = pop_ups_of(card)
    if pop_ups:
        opens = any(
            bool(p.get("trigger_entity") and p.get("trigger_state")) if p.get("trigger") in (None, False, "") else p["trigger"] != []
            for p in pop_ups
        )
        return "a Bubble Card pop-up that opens itself (`trigger`)" if opens else None
    if card_type_of(card) == "custom:bubble-card" and card.get("card_type") == "sub-buttons" and js_truthy(card.get("footer_mode")):
        return "a fixed Bubble Card footer needs the whole dashboard"
    for _, _, child in produced_cards(card, card_type_of(card), True):
        if reason := bubble_frontend_reason(child):
            return reason
    return None


def pop_up_hashes(card: dict) -> set[str]:
    """The hashes of the pop-ups in a card, or in any card it builds, that a link can open."""
    pop_ups = pop_ups_of(card)
    if not pop_ups:
        return set().union(*(pop_up_hashes(c) for _, _, c in produced_cards(card, card_type_of(card), False)))
    return {p["hash"] for p in pop_ups if isinstance(p.get("hash"), str) and len(p["hash"]) > 1 and p["hash"].startswith("#")}


MISSING_POP_UP = "a link to a `#…` address that no Bubble Card pop-up on the view answers"


def has_stray_link(value, hashes: set[str]) -> bool:
    """Whether a card Vitro draws has a `#…` link none of `hashes` answers (BubblePopUps.hasStrayLink)."""
    if isinstance(value, list):
        return any(has_stray_link(v, hashes) for v in value)
    if not isinstance(value, dict) or (isinstance(value.get("type"), str) and pop_ups_of(value)):
        return False
    ctype = value["type"] if isinstance(value.get("type"), str) else ""
    if ctype == "custom:button-card" or (ctype.startswith("custom:") and ctype not in NATIVE_HACS_TYPES):
        return False
    to = value.get("navigation_path")
    if (isinstance(to, str) and len(to) > 1 and to.startswith("#") and to not in hashes
            and value.get("action", "navigate") == "navigate"):
        return True
    return any(has_stray_link(v, hashes) for v in value.values())


def pop_up_reason(card: dict) -> str | None:
    """Why a pop-up opens in HA's frontend, or None when Vitro draws it and all its cards (PopUpHost.reason)."""
    for p in pop_ups_of(card):
        own = native_option_reasons(p, "custom:bubble-card") or bubble_sub_reasons(p)
        if own:
            return own[0]
    for c in as_list(card.get("cards")):
        if not isinstance(c, dict) or is_pop_up(c):
            continue
        found: list[str] = []
        walk_card(c, "card", {"tier1": 0, "tier2": 0, "tier3": 0}, found, [])
        frontend = next((t for t in found if t.startswith(HA_PAGE)), None)
        if frontend:
            return frontend.split("': ", 1)[-1]
    return None


# A gradient behind one of them makes the card a web card, which only the panel knows (ThemedBubbles).
THEME_COLORS_NOTE = "colors from your theme: check on the panel"
# The script sees the dashboard, not what's in a theme it names.
THEME_CARD_MOD_NOTE = "card-mod styles from your theme: only the card's own are drawn (`card-mod-card`, or `.` in `card-mod-card-yaml`). Check on the panel"


def names_theme(config: dict) -> bool:
    theme = config.get("theme")
    return isinstance(theme, str) and theme.strip() not in ("", "default", "Backend-selected")


# How a line starts for what sends its whole view to Home Assistant's own page (WebFallback).
HA_PAGE = "  HA PAGE  "
# The most browser views any panel opens in one view (IslandBudget.LARGE; 6 on a 2 GB panel, 4 below about 1.5 GB). With
# more cards that need one, the whole view opens in Home Assistant's own page.
MOST_BROWSER_VIEWS = 12


def walk_card(card: dict, loc: str, counts: dict[str, int], triggers: list[str], warnings: list[str], explicit: int = -1):
    if not isinstance(card, dict):
        return
    ctype = card_type_of(card)
    if card.get("type") in (None, ""):
        warnings.append(f"  WARN  {loc}: no type, so Vitro draws it as an entities card")

    pop_ups = pop_ups_of(card)
    if pop_ups or ctype == "custom:bubble-card":
        if reason := bubble_frontend_reason(card):
            counts["tier3"] += 1
            triggers.append(f"  HA PAGE  {loc}: type='{ctype}': {reason}")
            return
    if pop_ups:
        # What a closed pop-up holds isn't part of its view.
        counts["tier2"] += 1
        why = pop_up_reason(card)
        if why:
            warnings.append(f"  WARN  {loc}: the pop-up opens in Home Assistant's frontend: {why}")
        elif any("var(" in str(p.get("styles") or "").lower() for p in pop_ups):
            warnings.append(f"  WARN  {loc}: {THEME_COLORS_NOTE}")
        return

    # A type HA has no card for is its error card (VitroSupport.isUnknownBuiltIn): nothing else in its config is read.
    if ctype and not ctype.startswith("custom:") and ctype not in NATIVE_CORE_TYPES and ctype not in HA_ONLY_CARD_TYPES:
        counts["tier1"] += 1
        return

    follower = energy_follower(card)
    if follower:
        counts["tier3"] += 1
        triggers.append(f"  HA PAGE  {loc}: type='{ctype}': a `{follower}` card that follows Home Assistant's energy date picker")
        return

    if ctype in NATIVE_CORE_TYPES or (ctype in NATIVE_HACS_TYPES and needs_ha_frontend(card)):
        # The island can't draw it: what its native card doesn't draw as HA does sends the view to HA's frontend.
        frontend = own_frontend_reasons(card, ctype) + native_option_reasons(card, ctype)
        if ctype == "picture-elements":
            frontend += button_element_reasons(card)
        if ctype == "custom:mod-card":
            cm = card_mod_reason(card, ctype)
            if cm:
                frontend.append(cm)
        if ctype == "markdown":
            frontend += [f"Markdown <{t.lower()}> isn't drawn natively"
                         for t in re.findall(r"<([a-zA-Z][a-zA-Z0-9-]*)", str(card.get("content") or ""))
                         if t.lower() in UNDRAWN_MARKDOWN_TAGS]
        if ctype == "clock" and card.get("clock_style") == "analog" and _has_unsupported_analog_face_background(card):
            frontend.append("a gradient or image on the analog clock face")
        if ctype == "entity-filter" and _has_unsafe_entity_filter_regex(card):
            frontend.append("an entity-filter regex with nested quantifiers")
        if ctype == "custom:auto-entities" and _has_unsafe_auto_entities_regex(card):
            frontend.append("an auto-entities regex with nested quantifiers")
        if ctype == "custom:auto-entities" and _has_auto_entities_dynamic_options(card):
            frontend.append("auto-entities options with this.entity_id or eval_js")
        if frontend:
            counts["tier3"] += 1
            triggers.append(f"  HA PAGE  {loc}: type='{ctype}': {'; '.join(dict.fromkeys(frontend))}")
            return
        reasons = [r for r in option_reasons(card, ctype) if r not in frontend]
        cm = card_mod_reason(card, ctype)
        if cm:
            reasons.append(cm)
    elif ctype in NATIVE_HACS_TYPES:
        reasons = option_reasons(card, ctype)
        cm = card_mod_reason(card, ctype)
        if cm:
            reasons.append(cm)
    elif ctype.startswith("custom:"):
        built_in = wrapped_built_in(card)
        if built_in:
            counts["tier3"] += 1
            triggers.append(f"  HA PAGE  {loc}: type='{ctype}': `{ctype}`, a custom card Vitro doesn't have: a browser view can't draw the built-in `{built_in}` card in it")
            return
        reasons = ["a custom card with no native renderer"]
    else:
        # A built-in card Vitro has no renderer for (`map`, the gas and water flows): the island can't draw it, so its view
        # opens in HA's frontend (WebFallback).
        counts["tier3"] += 1
        triggers.append(f"  HA PAGE  {loc}: type='{ctype}': the built-in `{ctype}` card")
        return

    if ctype == "iframe" and card.get("url") and not reasons:
        # The view stays native, but the frame's own page runs in a browser view.
        counts["tier3"] += 1
        triggers.append(f"  BROWSER VIEW  {loc}: type='iframe': its page runs in a browser view of its own (the view stays native)")
        return

    if reasons and (ctype in NATIVE_CORE_TYPES or (ctype in NATIVE_HACS_TYPES and needs_ha_frontend(card))):
        # A built-in card stays native (the island can't draw built-in cards), and so does a custom card Vitro
        # draws with a built-in card inside it.
        for r in reasons:
            warnings.append(f"  WARN  {loc}: {r} (stays native: a browser view can't draw built-in cards)")
    elif reasons:
        counts["tier3"] += 1
        reason = bubble_frontend_reason(card)
        triggers.append(f"  HA PAGE  {loc}: type='{ctype}': {reason}" if reason else
                        f"  BROWSER VIEW  {loc}: type='{ctype}': {'; '.join(reasons)}")
        return

    for release, types in COMPAT.get("coreTypesSince", {}).items():
        if ctype in types:
            warnings.append(f"  WARN  {loc}: type='{ctype}' needs Home Assistant {release}. On an older one its view opens in Home Assistant's frontend")
    if ctype == "entities":
        warnings += [f"  WARN  {loc}: {note}" for note in confirmation_notes(card)]
    if ctype == "custom:bubble-card" and "var(" in str(card.get("styles") or "").lower():
        warnings.append(f"  WARN  {loc}: {THEME_COLORS_NOTE}")
    if names_icon(card):
        warnings.append(f"  WARN  {loc}: {NAMED_ICON_NOTE}")
    if ctype in NATIVE_OPTIONS["themedCards"] and names_theme(card):
        warnings.append(f"  WARN  {loc}: {THEME_CARD_MOD_NOTE}")
    if ctype == "custom:layout-card" and card.get("layout_type") in _GRID_LAYOUT_TYPES:
        warnings += [f"  WARN  {loc}: {note}" for note in grid_notes(_card_layout(card), card.get("cards"))]
    children = produced_cards(card, ctype, False)
    param = generated_param(card) if ctype == "custom:auto-entities" else None
    if param:
        # The cards a filter rule's `options` build aren't listed (they depend on live states), but the engine routes
        # them, so one Vitro can't draw sends the view to HA's frontend or itself to an island.
        # The explicit entries come first, and the inner card's walk below lists them.
        entries = sum(isinstance(e, (str, dict)) for e in as_list(card.get("entities"))) if param == "cards" else 0
        # Every generated card at any depth: one that needs HA's frontend decides, whatever comes before it.
        found: list[str] = []
        grids: list[str] = []
        for label, _, gen in produced_cards(card, ctype, True)[len(children) + entries:]:
            sub_triggers: list[str] = []
            sub_warnings: list[str] = []
            walk_card(gen, f"{loc}.generated", {"tier1": 0, "tier2": 0, "tier3": 0}, sub_triggers, sub_warnings)
            found += sub_triggers
            grids += [note for note in (GRID_QUERY_NOTE, GRID_GAP_NOTE) if note not in grids and any(w.endswith(note) for w in sub_warnings)]
        warnings += [f"  WARN  {loc}.generated: {note}" for note in grids]
        frontend = next((t for t in found if t.startswith(HA_PAGE)), None)
        if frontend:
            # The whole view goes to HA's frontend: nothing else in the card changes that.
            counts["tier3"] += 1
            triggers.append(frontend)
            return
        if found:
            # An island for a generated card; the inner card and its explicit entries are still checked below, since
            # one of them may send the view to HA's frontend.
            counts["tier3"] += 1
            triggers.append(found[0])
        # Its rows are picked at run time, so no config check can claim them: the engine checks what it matched.
        warnings.append(f"  WARN  {loc}: {MATCHED_ROWS_NOTE}")
    if explicit >= 0 and ctype in CONTAINER_TYPES and ctype not in ("conditional", "custom:mod-card"):
        # auto-entities' inner card: only its explicit `entities:` entries are known before it runs.
        for _, i, child in children:
            if i < explicit:
                walk_card(child, f"{loc}.entities[{i}]", counts, triggers, warnings)
        return
    if ctype == "custom:button-card":
        if card.get("styles") or card.get("state"):
            warnings.append(f"  WARN  {loc}: button-card styles are drawn natively only in Vitro's subset (see the site checker)")
    if not (ctype in CONTAINER_TYPES and children):
        counts["tier1" if ctype in NATIVE_CORE_TYPES else "tier2"] += 1
    # Under `card_param: cards`, the inner card's first cards are the explicit `entities:` entries (none without a list).
    holds = len(as_list(card.get("entities"))) if param == "cards" else -1
    for label, _, child in children:
        walk_card(child, f"{loc}.{label}", counts, triggers, warnings, holds)


# The engine's NamedIcons.NOTE (and the site checker's): what a native card with an icon of another set than MDI is native on.
NAMED_ICON_NOTE = ("its icon comes from another icon set, which Vitro reads on the panel: a set it can't find or read opens "
                   "the view in Home Assistant's frontend")
NAMED_ICON = re.compile(r"\s*(?!(?:mdi|hass|hassio|hademo):)[a-z][a-z0-9_-]*:[a-z0-9_-]+\s*", re.IGNORECASE | re.ASCII)


def names_icon(o: dict) -> bool:
    """NamedIcons.own: an `icon` in a card's own config, not in a card it holds or in what an action sends."""
    for key, value in o.items():
        if key in ("data", "service_data") or str(key).endswith("_action"):
            continue
        if isinstance(value, str):
            if (key == "icon" or key.endswith("_icon")) and NAMED_ICON.fullmatch(value):
                return True
        elif isinstance(value, list):
            if key != "cards" and any(isinstance(v, dict) and names_icon(v) for v in value):
                return True
        elif isinstance(value, dict) and key != "card" and names_icon(value):
            return True
    return False


# The engine's WebFallback.MATCHED_ROWS_NOTE (and the site checker's): what a native auto-entities card is native on.
MATCHED_ROWS_NOTE = ("auto-entities picks its rows at run time: the view is native if the rows it matches are, and a row "
                     "Vitro doesn't draw natively opens the view in Home Assistant's frontend")

# Error shown when the dashboard itself uses a top-level strategy (matches site/src/lib/vitroCompat.ts).
AUTO_GENERATED_DASHBOARD_ERROR = (
    "This dashboard is auto-generated, so it has no views to check. Check it on the panel (Settings → Home Assistant & dashboard → Vitro details), "
    "or take control of it in Home Assistant first and check the raw configuration."
)

# What a view generated by `strategy: original-states` is native on (OriginalStatesStrategy / GeneratedDashboards).
ORIGINAL_STATES_NOTE = (
    "original-states generates its cards at run time from your Home Assistant entities: Vitro builds the view, "
    "but a generated card like map opens it in Home Assistant's frontend — check this view "
    "on the panel under Settings → Home Assistant & dashboard → Vitro details"
)


def is_original_states(v: dict) -> bool:
    s = v.get("strategy")
    return isinstance(s, dict) and s.get("type") == "original-states"


def view_type(view: dict) -> str:
    """The view's type as the engine infers it."""
    # `panel` as org.json's optBoolean reads it: true, or the text "true" in any case.
    panel = view.get("panel") is True or (isinstance(view.get("panel"), str) and view["panel"].lower() == "true")
    if view.get("type") or panel:
        return view.get("type") or "panel"
    # getViewType sees even an empty array. original-states supplies cards at runtime.
    if js_truthy(view.get("sections")):
        return "sections"
    return "masonry" if js_truthy(view.get("cards")) or is_original_states(view) else "sections"


def view_roots(view: dict, vname: str) -> list[tuple[str, dict]]:
    """The cards the engine builds for a view: a panel view's first card, a sections view's sections (its sidebar's
    after them, then its header's card; a sections view with only badges has none), or its cards. For `original-states`,
    the engine replaces any saved `cards` with the generated ones, so saved `cards` are skipped."""
    sections = [s for s in view.get("sections") or [] if isinstance(s, dict)]
    vtype = view_type(view)
    cards = [] if is_original_states(view) else (view.get("cards") or [])
    objs = [(i, c) for i, c in enumerate(cards) if isinstance(c, dict)]
    if vtype == "panel" and objs:
        return [(f"{vname}/card[{objs[0][0]}]", objs[0][1])]
    sidebar = view.get("sidebar") if isinstance(view.get("sidebar"), dict) else None
    header = view.get("header") if isinstance(view.get("header"), dict) else {}
    header_card = header.get("card") if isinstance(header.get("card"), dict) else None
    footer = view.get("footer") if isinstance(view.get("footer"), dict) else {}
    footer_card = footer.get("card") if isinstance(footer.get("card"), dict) else None
    if vtype == "sections":
        side = [s for s in (sidebar or {}).get("sections") or [] if isinstance(s, dict)]
        return ([(f"{vname}/section[{si}]/card[{ci}]", c) for si, s in enumerate(sections) for ci, c in enumerate(s.get("cards") or [])]
                + [(f"{vname}/sidebar/section[{si}]/card[{ci}]", c) for si, s in enumerate(side) for ci, c in enumerate(s.get("cards") or [])]
                + ([(f"{vname}/header/card", header_card)] if header_card is not None else [])
                + ([(f"{vname}/footer/card", footer_card)] if footer_card is not None else []))
    return [(f"{vname}/card[{ci}]", c) for ci, c in enumerate(cards)]


def audit(data: dict, unchecked: list[str] | None = None) -> int:
    """`unchecked`: what Home Assistant puts in that the dashboard's files don't have. With any of it, it can't pass."""
    global TEMPLATES, TEMPLATES_URL
    TEMPLATES = data.get("button_card_templates") if isinstance(data, dict) and isinstance(data.get("button_card_templates"), dict) else {}
    TEMPLATES_URL = _has_template_urls(data.get("button_card_templates_url")) if isinstance(data, dict) else False
    # A dashboard-level strategy comes first, views or not: HA's frontend generates the dashboard from it and never
    # reads its `views`, and so does Vitro (WebFallback.dashboardReason, GeneratedDashboards). The message is the site
    # checker's. Vitro generates HA's original-states Overview itself, so only the panel's report says if it's native.
    if isinstance(data, dict) and isinstance(data.get("strategy"), dict):
        sys.stderr.write(f"error: {AUTO_GENERATED_DASHBOARD_ERROR}\n")
        return 2
    views = data.get("views") if isinstance(data, dict) else None
    if unchecked and not isinstance(views, list):
        return _partial(unchecked)
    if not isinstance(views, list):
        sys.stderr.write("error: expected a Lovelace dashboard with a top-level 'views' list\n")
        return 2

    total = {"tier1": 0, "tier2": 0, "tier3": 0}
    by = {"vitro": 0, "browser": 0, "page": 0}  # the cards, by who draws them
    pages = 0
    needs_panel_check = False

    for vi, view in enumerate(expand_button_cards(views, TEMPLATES)):
        if not isinstance(view, dict):
            continue
        vname = view.get("path") or view.get("title") or f"view_{vi}"
        vcounts = {"tier1": 0, "tier2": 0, "tier3": 0}
        vtriggers: list[str] = []
        vwarnings: list[str] = [f"  WARN  {vname}: {THEME_CARD_MOD_NOTE}"] if names_theme(view) else []

        original_states = is_original_states(view)
        view_for_check = view
        if original_states:
            view_for_check = {k: val for k, val in view.items() if k != "strategy"}
            vwarnings.append(f"  WARN  {vname}: {ORIGINAL_STATES_NOTE}")
        own = view_option_reasons(view_for_check)
        if own:
            vcounts["tier3"] += 1
            vtriggers.append(f"  HA PAGE  {vname}: {'; '.join(own)}")
        elif view.get("type") == "custom:grid-layout":
            vwarnings += [f"  WARN  {vname}: {note}" for note in grid_notes(view.get("layout"), view.get("cards"))]
        roots = view_roots(view, vname)
        for loc, card in roots:
            walk_card(card, loc, vcounts, vtriggers, vwarnings)
        # NamedIcons.of: a panel view draws no badges, nor does a layout of layout-card's.
        if view_type(view) != "panel" and not str(view_type(view)).startswith("custom:"):
            vwarnings += [f"  WARN  {vname}/badge[{bi}]: {NAMED_ICON_NOTE}" for bi, b in enumerate(as_list(view.get("badges")))
                          if isinstance(b, dict) and names_icon(b)]
        # A `#…` link is Vitro's when a pop-up anywhere on the view answers it (WebFallback.viewDecision).
        hashes = set().union(*(pop_up_hashes(c) for _, c in roots if isinstance(c, dict)))
        stray = next((loc for loc, c in roots if has_stray_link(c, hashes)), None)
        if stray:
            vcounts["tier3"] += 1
            vtriggers.append(f"  HA PAGE  {stray}: {MISSING_POP_UP}")

        for k in total:
            total[k] += vcounts[k]

        drawn = vcounts["tier1"] + vcounts["tier2"]
        browser = sum(not t.startswith(HA_PAGE) for t in vtriggers)
        # A view's own settings aren't a card, and one with a link nothing answers is counted already.
        others = sum("type=" in t for t in vtriggers)
        if vtriggers and (browser < len(vtriggers) or browser > MOST_BROWSER_VIEWS):
            status = "OPENS IN HOME ASSISTANT'S OWN PAGE"
            if browser == len(vtriggers):
                status += f" ({browser} cards need a browser view, and one view can have {MOST_BROWSER_VIEWS} at most)"
            by["page"] += drawn + others
            pages += 1
        else:
            by["vitro"] += drawn
            by["browser"] += others
            if browser:
                status = f"{browser} IN BROWSER VIEWS"
            elif original_states:
                status = "CHECK ON PANEL"
                needs_panel_check = True
            elif unchecked:
                status = "NOT FULLY CHECKED"
            else:
                status = "ALL DRAWN BY VITRO"
        print(f"View '{vname}' ({view_type(view)}): {drawn + others} cards -> {status}")
        for line in vtriggers:
            print(line)
        for line in vwarnings:
            print(line)

    print("---")
    cards = sum(by.values())
    if total["tier3"] > 0:
        print(f"Vitro draws {by['vitro']} of {cards} cards itself. The rest still works:")
        if by["browser"]:
            print(f"- {by['browser']} in small browser views inside the page, which use more memory. A 2 GB panel opens at most 6 in one view, and one "
                  f"with less than about 1.5 GB at most 4. A view with more opens in Home Assistant's own page there.")
        if pages:
            print(f"- {pages} view(s) in Home Assistant's own page, which draws every card in them ({by['page']}).")
        return 1
    if unchecked:
        return _partial(unchecked)
    if needs_panel_check:
        print("CHECK ON PANEL: Vitro draws every card in this file, but generated views depend on your Home Assistant entities (check Settings → Home Assistant & dashboard → Vitro details on the panel).")
        return 2
    print(f"Vitro draws all {cards} cards itself.")
    return 0


def _partial(unchecked: list[str]) -> int:
    print(f"CAN'T CHECK EVERYTHING: Home Assistant adds parts that aren't in this file: {', '.join(unchecked)}.\n"
          f"For a full result, check the finished dashboard:\n{finished_steps()}", end="")
    return 2


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("dashboard", help="Path to Lovelace YAML or JSON file, or '-' for stdin")
    args = ap.parse_args()
    data, file = read_dashboard(args.dashboard)
    sys.exit(audit(data, file.unchecked))


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Which corpus cases a pull request can change on the device parity run.

What it touches: reads the repo, reads two commits with Git. It writes nothing but its
outputs (--github-output, --summary, --cases-file). No device, no network.

    python3 tools/vitro-parity/affected.py (--base HEAD^1 | --full REASON) [--head HEAD] [--full-label]
        [--json] [--github-output FILE] [--summary FILE] [--cases-file FILE] [--affected-file FILE]

pr.yml uses this for both selections and full runs. The nightly always draws the whole corpus.

How it decides, with no list of which file draws which card kept by hand:
  - Vitro's own Kotlin (engines/engine-vitro/src/main/java): each changed line belongs to a top-level declaration (a
    class, an object, a function). The declarations a changed one reaches through the names that use it, up to the card
    specs (each `object … : CardSpec(…)`, one per card type: what VitroView builds for it and how HA's layouts size it)
    and the card views their `build` makes, give the card types; the climb stops at a spec. The cases are the ones
    whose card config holds one of those types, nested cards included. A change that reaches VitroView, the registry's
    list (CardSpecs), or code nothing in the engine names (an entry point), draws everything. WebIslandCardView stands
    for every case Vitro draws in islands. Code that names a class only as a type (`is X`) doesn't carry the climb: X's
    code runs on an X someone built, and the climb goes through whoever builds one.
  - Vitro's resources: native-options.json by the card types whose entry (or a def it names) changed; the island page by
    every island case; any other by the Kotlin whose strings name it (or a folder holding it), climbed as above.
  - The corpus: a changed case (corpus/<id>.json, refs/*/<id>.*), a changed entry of device-known.json, a fixture file
    a case names (or every case, when none names it).
  - What every screen depends on (DEVICE_WIDE: the device harness, the fake HA, the engines' other code, the core, the
    build, the workflow, this file) draws everything.
  - Host-only parts of the harness (capture, sweep, the reporter) change nothing drawn: the smoke set alone checks them.
    So do the panel's own catalogs and its Manage and /setup pages (PANEL_TEXT): no card reads them.
Every selection adds the smoke set (SMOKE), so the device harness itself always runs.
"""
import argparse
from collections.abc import Mapping
import json
import os
import re
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
sys.path.insert(0, os.path.join(ROOT, "tools", "ci"))
from changes import DEVICE_WIDE_READERS, matches, select as ci_select  # noqa: E402

PARITY = "engines/engine-vitro/src/test/parity"
VITRO_SRC = "engines/engine-vitro/src/main/java/"
VIEW_FILE = VITRO_SRC + "dev/glassworks/engine/vitro/ui/VitroView.kt"
ENGINE_FILE = VITRO_SRC + "dev/glassworks/engine/vitro/VitroEngine.kt"
# The card registry: every spec is listed there, and VitroView and the layouts look each card's spec up through it.
SPECS_FILE = VITRO_SRC + "dev/glassworks/engine/vitro/cards/CardSpecs.kt"
REGISTRY = "CardSpecs"
# Vitro's resources (locale tables, theme variables, …): each is traced to the Kotlin that reads it (resource_readers).
VITRO_RES = "engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro"
# The island page's own scripts and styles: every island draws with them, nothing else does.
ISLAND_RES = "engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/island"
# What each card draws natively, by card type (`cards`), and the options every card shares (the rest): a change to one
# card's entry moves that card between native and island or HA's frontend, nothing else.
NATIVE_OPTIONS = "engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/compat/native-options.json"
ISLAND = "(island)"  # the card type WebIslandCardView stands for: every case Vitro draws in islands
# Tap-only files not yet drawn on a device screen (#1565): action dialogs (#2212) and toasts (#2213) are now drawn
# through DIALOG_FILES and TOAST_FILES below, leaving TAP_ONLY empty. test_affected.py still pins who names
# DIALOG_FILES declarations so a card that starts drawing with one fails it.
TAP_ONLY = ()


def tap_only(path):
    return matches(path, TAP_ONLY)


# Action dialogs (HaConfirmDialog, HaCodeDialog, a logbook entry's detail, the speakers'): the device run opens them on a dialog case's
# screen (#2212, #3989, #4416).
DIALOG_FILES = (VITRO_SRC + "dev/glassworks/engine/vitro/cards/HaCodeDialog.kt",
                VITRO_SRC + "dev/glassworks/engine/vitro/cards/HaConfirmDialog.kt",
                VITRO_SRC + "dev/glassworks/engine/vitro/cards/GroupSpeakersDialog.kt",
                VITRO_SRC + "dev/glassworks/engine/vitro/cards/LogbookDetail*.kt")
DIALOG = "(dialog)"


def dialog_code(path):
    return matches(path, DIALOG_FILES)


# Native toast notifications (`HaToast`, `HaToastHost`): the device run triggers them on toast cases (#2213).
TOAST_FILES = (VITRO_SRC + "dev/glassworks/engine/vitro/ui/HaToast.kt",)
TOAST = "(toast)"


def toast_code(path):
    return matches(path, TOAST_FILES)


# Code that runs only once a tap opens a sheet or a dialog (More Info, DIALOG_FILES), toast notifications
# (TOAST_FILES, #2213), Clarity's hooks, what idle time loads ahead (IdleWarmup), and the native pages (`panels`: HA's History and Activity panels, #1736, #2122):
# a change there reaches the device run only through a card that uses it to draw, through the More Info cases
# (MORE_INFO_FILES), through the action dialog cases (DIALOG_FILES), through the panel cases (PANEL_FILES), or
# through the toast cases (TOAST_FILES).
NEVER_DRAWN = (VITRO_SRC + "dev/glassworks/engine/vitro/cards/MoreInfo*.kt",) + DIALOG_FILES + TAP_ONLY + TOAST_FILES + (
               # Clarity's hooks: they time and count what Vitro draws for the perf harness, and draw nothing.
               VITRO_SRC + "dev/glassworks/engine/vitro/clarity",
               # Loads classes and tables off the main thread before the first page is prepared. It names cards and
               # controls (`TileCardView::class.java`) and draws none: each reaches its screens through whoever builds it.
               VITRO_SRC + "dev/glassworks/engine/vitro/ui/IdleWarmup.kt",
               # Native panels (History, Activity, Add target picker): reach their `panel` cases via PANEL_FILES.
               VITRO_SRC + "dev/glassworks/engine/vitro/panels",)


def never_drawn(path):
    return matches(path, NEVER_DRAWN)


# The More Info sheet's code: the device run opens it on a More Info case's screen (batches.mjs, `more_info`).
MORE_INFO_FILES = (VITRO_SRC + "dev/glassworks/engine/vitro/cards/MoreInfo*.kt",)
# The "card type" every More Info case draws (its sheet), as ISLAND stands for every island.
MORE_INFO = "(more info)"

# Native panel code (History, Activity, Add target picker): the device run opens it on a panel case's screen (#2122).
PANEL_FILES = (VITRO_SRC + "dev/glassworks/engine/vitro/panels",)
PANEL = "(panel)"
HOME_WELCOME = VITRO_SRC + "dev/glassworks/engine/vitro/ui/HomeWelcome.kt"
HOME = "(home)"


def more_info_code(path):
    return matches(path, MORE_INFO_FILES)


def panel_code(path):
    return matches(path, PANEL_FILES)

# Always drawn on a pull request, so the device harness runs whatever the change: a native card, cards inside
# containers, an island, a Sections view, a transition and a panel. test_affected.py checks the device draws them.
SMOKE = (
    "tile-light",       # a native card
    "entities",         # a native card with entity rows
    "vertical-stack",   # a container of native cards
    "x-census-apexcharts-card-line-title",  # an island: a community card Vitro never draws, in its own page
    "d-sections-home",  # a whole Sections dashboard view, drawn as written
    "t-tile-available-to-unavailable",  # a transition: the fake pushes a change between the two draws
    "history-panel-picker-layout-dark",  # a native panel + Add target picker bottom sheet & popover (#2122)
)

# Every screen depends on these: a change draws the whole corpus. The rest of what changes.py's vitro_parity rule
# matches is either Vitro's own code (decided above), the corpus, or host-only harness parts (HOST_ONLY).
DEVICE_WIDE = (
    ".github/workflows/pr.yml", ".github/actions", "tools/ci",
    "settings.gradle.kts", "build.gradle.kts", "gradle.properties", "gradle", "build-logic",
    "core/src/main", "core/build.gradle.kts",
    "engines",  # what isn't Vitro's main Kotlin or the corpus, taken back out below
    "tools/vitro-parity", "tools/perf/fakeha.py", "tools/perf/hafrontend.py", "tools/perf/dashboards.py",
)
# The panel's own text and pages: its catalogs (docs/i18n.md), read by its settings, overlays and setup, and the Manage
# and /setup pages it serves to a browser. No card Vitro draws reads them; a change runs the smoke set alone, which
# still starts the app that loads them.
PANEL_TEXT = ("core/src/main/resources/dev/glassworks/i18n", "core/src/main/assets/manage", "core/src/main/assets/setup")
# Decide Vitro's own Kotlin and the corpus case by case. Exclude host tests, the conformance module,
# Markdown and host-only tools. Keep the device comparison device-wide, including DeviceParityReportTest,
# its text runs, gates, spill masks and overflow extents.
NOT_WIDE = (
    "!" + VITRO_SRC + "**/*.kt", "!" + PARITY, "!" + VITRO_RES, *("!" + p for p in PANEL_TEXT),
    "!engines/*/src/test/{java,kotlin,resources,js}/**", "!engines/conformance", "!**/*.md",
    # The comparison's readers: tools/vitro-parity/device-wide.json, as changes.py loads it.
    *DEVICE_WIDE_READERS,
)
# The harness's host-only parts: drawn by no device screen, so a change runs the smoke set alone (it still exercises
# the device job's summary and the reporter's dry run). Everything else in tools/vitro-parity is device-wide.
HOST_ONLY = tuple("!tools/vitro-parity/" + p for p in (
    "test", "capture.mjs", "run.sh", "sweep.py", "combos.py", "matrix.py", "transitions.py", "branches.mjs",
    "branches.json", "summary.py", "report_issues.py", "device-heights.mjs", "layout-probe.mjs", "island-check.mjs", "island-probe.mjs",
    "island-before.sh", "island-cases", "locale-data.mjs", "ha-root-vars.mjs", "ha-element-vars.mjs", "fullcalendar-locales.mjs", "fixture_images.py", "hacore.py", "collation-oracle.mjs",
    "lib/args.mjs", "lib/browser.mjs", "lib/harness.mjs", "lib/island.mjs", "lib/pointer.mjs", "lib/scrub.mjs",
    "lib/wsdata.mjs", "lib/assets.mjs", "lib/images.mjs", "lib/states.mjs", "lib/display.mjs", "lib/fixtures.mjs",
    "lib/ha.mjs",
    # The oracles that run HA's own code on the host for unit-test fixtures (HomeOverviewOracleTest, EnergyOracleTest).
    "home-overview-oracle.mjs", "energy-oracle.mjs",
))
# Corpus files the device run doesn't read: the host harness's lists and references to other tools.
CORPUS_HOST_ONLY = ("baseline.json", "open.json", "a11y-open.json", "layout.json", "branches.json", "frames.json")
# Keys in a committed reference JSON (`refs/*/*.json`, `refs/shared.json`) that only record where/when the reference
# was captured, never what was drawn or laid out: changing only these can't affect the device parity run.
REF_PROVENANCE_KEYS = frozenset({"source", "haVersion", "now", "pngSha256", "captureEnv"})


# ---------------------------------------------------------------------------------------------------------------- Kotlin

DECL_RE = re.compile(
    r"^(?:@[\w.]+(?:\([^)]*\))?\s+)*"
    r"(?:(?:public|private|internal|protected|abstract|open|sealed|data|enum|inline|value|annotation|const|lateinit|"
    r"suspend|operator|infix|tailrec|external|actual|expect|fun\s+interface)\s+)*"
    r"(class|interface|object|fun|val|var|typealias)\b\s*(.*)$")
LEAD_RE = re.compile(r"^(/\*\*|/\*|\*|\*/|//|@)")
IDENT_RE = re.compile(r"\b[A-Za-z_]\w*\b")


def _decl_name(kind, rest):
    rest = rest.strip()
    if kind in ("class", "interface", "object", "typealias"):
        m = re.match(r"`?(\w+)", rest)
        return m.group(1) if m else None
    # fun/val/var: [<T>] [Receiver.]name — generics dropped, the last part before ( : = or a space.
    while rest.startswith("<"):
        depth, i = 0, 0
        for i, ch in enumerate(rest):
            depth += ch == "<"
            depth -= ch == ">"
            if depth == 0:
                break
        rest = rest[i + 1:].lstrip()
    head = re.split(r"[(:=\s]", re.sub(r"<[^<>]*>", "", re.sub(r"<[^<>]*>", "", rest)), 1)[0]
    name = head.split(".")[-1].strip("`?")
    return name or None


def _code_line_starts(text):
    """The 0-based lines of [text] that start in code: not inside a string (a raw string's JavaScript can have a `class`
    at column 0) or a block comment. A small lexer: comments, "…" and \"\"\"…\"\"\" strings with their `${…}`, char literals."""
    out = set()
    n = len(text)
    i, line = 0, 0
    out.add(0)
    # A stack of what [i] is in: "code" (with its brace depth for a template's `${…}`), '"', '"""', "/*".
    stack = [["code", 0]]
    while i < n:
        c = text[i]
        top = stack[-1]
        if c == "\n":
            line += 1
            i += 1
            if top[0] == "code":
                out.add(line)
            continue
        if top[0] == "code":
            if text.startswith("//", i):
                j = text.find("\n", i)
                i = n if j < 0 else j
            elif text.startswith("/*", i):
                stack.append(["/*", 0])
                i += 2
            elif text.startswith('"""', i):
                stack.append(['"""', 0])
                i += 3
            elif c == '"':
                stack.append(['"', 0])
                i += 1
            elif c == "'":
                m = re.match(r"'(?:\\.|[^'\\\n])*'", text[i:i + 12])
                i += len(m.group(0)) if m else 1
            elif c == "{":
                top[1] += 1
                i += 1
            elif c == "}":
                if top[1] == 0 and len(stack) > 1:
                    stack.pop()  # the end of a template's `${…}`
                else:
                    top[1] -= 1
                i += 1
            else:
                i += 1
        elif top[0] == "/*":
            if text.startswith("*/", i):
                stack.pop()
                i += 2
            elif text.startswith("/*", i):
                stack.append(["/*", 0])
                i += 2
            else:
                i += 1
        else:  # a string
            if top[0] == '"' and c == "\\":
                i += 2
            elif text.startswith("${", i):
                stack.append(["code", 0])
                i += 2
            elif top[0] == '"""' and text.startswith('"""', i):
                while text.startswith('""""', i):
                    i += 1  # a raw string's closing quotes are its last three
                stack.pop()
                i += 3
            elif top[0] == '"' and c == '"':
                stack.pop()
                i += 1
            else:
                i += 1
    if len(stack) != 1:
        return None  # it didn't lex: every line may start a declaration, as before
    return out


def decls(text):
    """The file's top-level declarations: [(name, first line, last line, private)], 1-based. A declaration owns its
    leading comments and annotations and the blank lines before them; the lines before the first one are the header
    (package, imports). A line that starts inside a string or a block comment never starts one."""
    return [d[:4] for d in decls_kinds(text)]


def decls_kinds(text):
    """[decls], each with its kind last: class, interface, object, fun, val, var or typealias, and `enum class` or
    `annotation class` as "enum" and "annotation"."""
    lines = text.split("\n")
    in_code = _code_line_starts(text)
    starts = []
    for i, line in enumerate(lines):
        if not line or line[0].isspace() or line.startswith(("}", ")", "/", "*", "@", "package", "import")):
            continue
        if in_code is not None and i not in in_code:
            continue
        m = DECL_RE.match(line)
        if m:
            name = _decl_name(m.group(1), m.group(2))
            if name:
                j = i
                while j > 0 and (LEAD_RE.match(lines[j - 1]) or lines[j - 1].startswith(" *")):
                    j -= 1
                kind = m.group(1)
                mods = line[:m.start(1)]
                if kind == "class" and re.search(r"\benum\s", mods):
                    kind = "enum"
                elif kind == "class" and re.search(r"\bannotation\s", mods):
                    kind = "annotation"
                starts.append((name, j + 1, re.match(r"^(?:@\S+\s+)*(?:\w+\s+)*?private\s", line) is not None, kind))
    out = []
    for k, (name, lead, private, kind) in enumerate(starts):
        end = starts[k + 1][1] - 1 if k + 1 < len(starts) else len(lines)
        out.append((name, lead, end, private, kind))
    return out


def _code(text):
    """[text] without comments and string contents, for the names it uses (a string's `$name` is kept)."""
    text = re.sub(r"/\*.*?\*/", " ", text, flags=re.S)
    text = re.sub(r"//[^\n]*", " ", text)

    def strip(m):
        return " ".join(re.findall(r"\$\{?(\w+)", m.group(0)))
    text = re.sub(r'"""(.*?)"""', strip, text, flags=re.S)
    return re.sub(r'"(?:\\.|[^"\\\n])*"', strip, text)


class Module:
    """Vitro's main Kotlin at one commit: each top-level declaration's lines and the names it uses."""

    def __init__(self, files):
        self.files = files  # path -> text
        self.decls = {}     # path -> [(name, first, last, private)]
        self.uses = {}      # (path, name) -> set of names
        self.private = set()  # (path, name): private to its file, so named only there
        self.package = {}     # path -> its package
        self.imports = {}     # path -> the names it imports, fully qualified
        self.code = {}        # (path, name) -> its code, without comments and string contents
        self.kind = {}        # (path, name) -> class, interface, object, enum, fun, val, …
        for path, text in files.items():
            m = re.search(r"^package\s+([\w.]+)", text, re.M)
            self.package[path] = m.group(1) if m else ""
            self.imports[path] = set(re.findall(r"^import\s+([\w.]+)", text, re.M))
            ds = decls_kinds(text)
            self.decls[path] = [d[:4] for d in ds]
            lines = text.split("\n")
            for name, a, b, private, kind in ds:
                code = _code("\n".join(lines[a - 1:b]))
                self.code[(path, name)] = self.code.get((path, name), "") + "\n" + code
                self.kind.setdefault((path, name), kind)
                self.uses.setdefault((path, name), set()).update(IDENT_RE.findall(code))
                if private:
                    self.private.add((path, name))

    def at(self, path, ranges):
        """The declarations of [path] the line [ranges] touch: {(path, name)}; a header line touches every one."""
        out = set()
        for a, b in ranges:
            if not self.decls.get(path):
                continue
            first = self.decls[path][0][1]
            for name, x, y, _ in self.decls[path]:
                if (a <= y and b >= x) or a < first:
                    out.add((path, name))
        return out


SPEC_RE = re.compile(r"^(?:@\S+\s+)*(?:(?:internal|private|public)\s+)?object\s+(\w+)\s*:\s*CardSpec\(", re.M)


def dispatch(module):
    """The card registry: ({(path, name): card type} for every spec, {name: {card type}} for the classes each spec's
    `build` makes). A spec is a top-level `object … : CardSpec(` with its `type = "…"`; its `build` lambda runs from its
    `build =` line to the next line at the spec's own field indent. A build can make an error card or fall back to the
    tile: every class it makes is that spec's."""
    specs, built = {}, {}
    for path, ds in module.decls.items():
        lines = module.files[path].split("\n")
        for name, a, b, _ in ds:
            if module.kind.get((path, name)) != "object":
                continue
            text = "\n".join(lines[a - 1:b])
            m = SPEC_RE.search(text)
            if not m or m.group(1) != name:
                continue
            t = re.search(r'^\s+type\s*=\s*"([^"]+)"', text, re.M)
            if not t:
                raise SystemExit(f"affected: the card spec {name} in {path} has no `type = \"…\"`")
            specs[(path, name)] = t.group(1)
            body = text.split("\n")
            at = next((i for i, l in enumerate(body) if re.match(r"^(\s+)build\s*=", l)), None)
            if at is None:
                continue
            indent = len(body[at]) - len(body[at].lstrip())
            end = next((i for i in range(at + 1, len(body))
                        if body[i].strip() and len(body[i]) - len(body[i].lstrip()) <= indent), len(body))
            code = _code("\n".join(body[at:end]).split("=", 1)[1])
            for cls in re.findall(r"\b([A-Z]\w*)\s*\(", code):
                built.setdefault(cls, set()).add(t.group(1))
    return specs, built


# A card view VitroView builds itself, as a whole view's layout: layout-card's view types (`custom:grid-layout`, …) draw
# the view as a LayoutCardView. Its cases are those types' and the card's. It holds only while each line of VitroView
# that names the class is in that one arm of the view's layout switch (view_layout_types).
VIEW_LAYOUT_ARM = re.compile(r"^\s*layoutCard != null -> LayoutCardView\(")
VIEW_LAYOUT_CLASS = "LayoutCardView"
MODEL_FILE = VITRO_SRC + "dev/glassworks/engine/vitro/model/LovelaceModel.kt"


def view_layout_types(view_text, outside_lines, model_text):
    """The view types VitroView builds a LayoutCardView for, or None when that can't be told: every line of
    [outside_lines] (what VitroView runs to draw) naming it must be in the `layoutCard != null -> LayoutCardView(…)`
    arm, `layoutCard` must be
    `view.layoutCardType`, and that must be the view's type when it's one of LovelaceModel's LAYOUT_CARD_VIEW_TYPES."""
    lines = view_text.split("\n")
    start = next((i for i, l in enumerate(lines) if VIEW_LAYOUT_ARM.match(l)), None)
    if start is None or not any(re.match(r"^\s*val layoutCard = view\.layoutCardType\s*$", l) for l in lines):
        return None
    depth, end = 0, None
    for i in range(start, len(lines)):
        code = _code(lines[i]) if i > start else _code(lines[i].split("->", 1)[1])
        depth += code.count("(") - code.count(")")
        if depth <= 0:
            end = i
            break
    if end is None:
        return None
    for i in outside_lines:
        if re.search(r"\b" + VIEW_LAYOUT_CLASS + r"\b", _code(lines[i])) and not start <= i <= end:
            return None
    if not re.search(r"val layoutCardType: String\? get\(\) = type\.takeIf \{ it in LAYOUT_CARD_VIEW_TYPES \}", model_text or ""):
        return None
    m = re.search(r"^val LAYOUT_CARD_VIEW_TYPES: Set<String> =\s*setOf\(([^)]*)\)", model_text, re.M)
    if not m:
        return None
    types = set(re.findall(r'"([^"]+)"', m.group(1)))
    return types or None


SHEET_MEMBER_RE = re.compile(r"^    (?:(?:private|internal|override|public|protected|inline)\s+)*fun\s+(?:<[^>]*>\s*)?(\w*(?:MoreInfo|Sheet)\w*)\s*\(")
MEMBER_RE = re.compile(r"^    (?:@\S+\s+)*(?:(?:private|internal|override|public|protected|inline|open|abstract|suspend|operator)\s+)*(?:fun|val|var|class|object|inner|data|enum|companion)\b")


def drawing_lines(lines, first, last, index=False):
    """VitroView's lines [first, last] (1-based), without the members that open a More Info sheet (a name with
    `MoreInfo` or `Sheet` in it): what VitroView runs to draw a view. With [index], their 0-based indexes instead."""
    out, skip = [], False
    for i in range(first - 1, last):
        line = lines[i]
        if MEMBER_RE.match(line):
            skip = bool(SHEET_MEMBER_RE.match(line))
        if not skip:
            out.append(i if index else line)
    return out


def nested_types(code):
    """The classes and interfaces declared inside a class's [code] (not objects, enums or companions): a name such
    as `Outer.Inner` that is one of them, with no call or member after it, is a type."""
    out = set()
    for m in re.finditer(r"(?m)^\s+((?:\w+\s+)*)(class|interface)\s+(\w+)", code):
        if not re.search(r"\b(?:enum|annotation|companion)\b", m.group(1)):
            out.add(m.group(3))
    return out


def names_as_type_only(code, name, nested):
    """Whether [code] names the class [name] only as a type: `is X`, `as? X`, `: X`, `List<X>`, `X.Inner` (a class
    declared in it, [nested]). Never when it builds one (`X(…)`, `X<T>(…)`, `::X`), subclasses it (`: X(…)`), reaches
    its companion or an object, enum or constant in it (`X.foo`, `X.Foo.bar`, `X.FOO`, `X.Inner(…)`), or takes its
    class (`X::class`). Code that only names X as a type runs X's code only on an X someone built, so the climb goes
    through whoever builds one."""
    if re.search(r"\b(?:class|object)\b[^{}]*?\b" + re.escape(name) + r"\b", code):
        return False  # in a class header: perhaps its supertype
    for m in re.finditer(r"(::\s*)?\b" + re.escape(name) + r"\b", code):
        if m.group(1):
            return False  # a constructor reference
        rest = code[m.end():]
        rest_s = rest.lstrip()
        if rest_s.startswith("<"):
            depth, k = 0, 0
            for k, ch in enumerate(rest_s):
                depth += ch == "<"
                depth -= ch == ">"
                if depth == 0:
                    break
            if rest_s[k + 1:].lstrip().startswith("("):
                return False
            continue
        if rest_s.startswith(("(", "::", "{")):
            return False
        if rest.startswith("."):
            mm = re.match(r"\.\s*(\w+)", rest)
            member = mm.group(1) if mm else ""
            after = rest[mm.end():].lstrip() if mm else rest
            if member in nested and not after.startswith(("(", ".", "::", "{", "<")):
                continue  # a type declared in X
            return False
    return True


# Card types the code looks a spec up for without any case's config naming them, and the cards that do it (None: every
# card). A change to such a spec reaches those cards' cases too, which a climb that stops at the spec wouldn't select:
# auto-entities builds an `entities` card when its config names none, and a `tile` for each entity with `card_param:
# cards` (AutoEntitiesCard.kt); entity-filter sizes the `entities` card it makes (EntitiesCard.kt's masonry lambda); and
# VitroView sizes any card whose build gave an error card as `error`.
MADE_UP_TYPES = {
    "entities": {"custom:auto-entities", "entity-filter"},
    "tile": {"custom:auto-entities"},
    "error": None,
}


def card_types(module_pairs, changed, *, kotlin_routes=None, wide=None, shared=None):
    """The card types the [changed] declarations reach, or None for everything, with why: (types, why).
    [module_pairs]: the module at the base and at the head (a declaration's users at either count).
    [kotlin_routes] collects types whose spec may change routing, even for a case currently drawn in an island.
    [wide], a list: each changed declaration is climbed from on its own, and one that reaches everything, or types
    [shared] gives a case count for ((types, routes) -> the count, or None when it's few enough), only adds
    (declaration, count or None for everything, why) there: a pull request draws what the rest of its change reaches instead of everything (#3949).

    It climbs from each changed declaration to the declarations that name it. A card view a spec's `build` makes adds
    its card types, and the climb goes on through its other users (a card that builds a tile). A card spec adds its
    card type, and the climb stops there: it reaches VitroView and the layouts only through the registry's lookup,
    which runs it for its own type alone, or for a type a card makes up (MADE_UP_TYPES: those cards' cases too). The registry's list (CardSpecs) is what every lookup reads, so a change to it
    draws everything, as does a declaration VitroView uses, or one that nothing names: VitroView runs it for every
    card, or it's an entry point. A declaration NEVER_DRAWN runs only once a tap opens a sheet
    or a dialog, which the device run never does, or draws nothing (Clarity, IdleWarmup): the climb stops there. The More Info sheet's (MORE_INFO_FILES), and
    what VitroView's sheet members name, reach the More Info cases (MORE_INFO), whose screens open the sheet."""
    view_path = VIEW_FILE
    roots, users, private, package, imports, texts = {}, {}, set(), {}, {}, {}
    code, kind = {}, {}
    outside = set()  # names VitroView's own code uses to draw
    sheet_names = set()  # names VitroView's More Info and sheet members use (the More Info cases open them)
    built_outside = set()  # classes VitroView's own code builds
    card_views = set()  # the classes the specs' builds make
    spec_types = {}  # (path, name) of each card spec -> its card type
    view_decl = None
    layout_views = {}  # VIEW_LAYOUT_CLASS -> the view types VitroView draws it for, at each commit; None: unknown
    for m in module_pairs:
        private |= m.private
        package.update(m.package)
        for path, names in m.imports.items():
            imports.setdefault(path, set()).update(names)
        texts.update(m.files)
        for key, names in m.uses.items():
            for n in names:
                users.setdefault(n, set()).add(key)
        for key, c in m.code.items():
            code[key] = code.get(key, "") + c
        for key, k in m.kind.items():
            kind[key] = k if kind.get(key, k) == k else "changed"  # a class at one commit and not the other
        # `import pkg.X.Companion.f` (or `pkg.X.Inner`): the file's code names `f`, not X, and every declaration there
        # that names `f` is X's user.
        for path, names in m.imports.items():
            for full in names:
                parts = full.split(".")
                top = next((k for k, part in enumerate(parts) if part[:1].isupper()), None)
                if top is None or top == len(parts) - 1:
                    continue
                for name, _, _, _ in m.decls.get(path, ()):
                    if parts[-1] in m.uses.get((path, name), ()):
                        users.setdefault(parts[top], set()).add((path, name))
                        code[(path, name)] = code.get((path, name), "") + f"\n{parts[top]}::"  # a real use
        specs, built = dispatch(m)
        spec_types.update(specs)
        # A class a spec's build makes is a card view of that spec's type.
        for k, v in built.items():
            roots.setdefault(k, set()).update(v)
            card_views.add(k)
        if view_path not in m.files:
            continue
        lines = m.files[view_path].split("\n")
        for name, x, y, _ in m.decls[view_path]:
            if name == "VitroView" and m.kind.get((view_path, name)) == "class":
                view_decl = name
                rest = _code("\n".join(drawing_lines(lines, x, y)))
                kept = set(drawing_lines(lines, x, y, index=True))
                sheet_names |= set(IDENT_RE.findall(_code("\n".join(lines[i] for i in range(x - 1, y) if i not in kept))))
                outside |= set(IDENT_RE.findall(rest))
                built_outside |= set(re.findall(r"\b([A-Z]\w*)\s*\(", rest))
                vt = view_layout_types(m.files[view_path], drawing_lines(lines, x, y, index=True), m.files.get(MODEL_FILE))
                for full in m.imports.get(view_path, ()):
                    parts = full.split(".")
                    top = next((k for k, part in enumerate(parts) if part[:1].isupper()), None)
                    if top is not None and top < len(parts) - 1 and parts[-1] in outside:
                        outside.add(parts[top])  # a member it imports from the class, used to draw
                        built_outside.add(parts[top])
                if VIEW_LAYOUT_CLASS in layout_views and (vt is None or layout_views[VIEW_LAYOUT_CLASS] is None):
                    layout_views[VIEW_LAYOUT_CLASS] = None
                else:
                    layout_views[VIEW_LAYOUT_CLASS] = None if vt is None else (layout_views.get(VIEW_LAYOUT_CLASS) or set()) | vt
    if view_decl is None:
        return None, "VitroView wasn't found"
    roots.setdefault("WebIslandCardView", set()).add(ISLAND)
    # Direct edits anywhere in a spec can affect its optionCheck. For dependencies, exclude only names
    # confined to a simple build lambda in both revisions. Unrecognized or nested builds keep coverage.
    simple_build = re.compile(r"^[ \t]+build\s*=\s*\{[^{}]*\}[ \t]*,?[ \t]*$", re.M)
    outside_build = {k: set(IDENT_RE.findall(simple_build.sub("", code[k]))) for k in spec_types}

    def sees(user_path, key):
        """Whether code in [user_path] can name the declaration [key]: its own file; its package, unless private;
        or its import (Vitro imports every name by itself) or its full name."""
        path, name = key
        if user_path == path:
            return True
        if key in private:
            return False
        full = f"{package.get(path, '')}.{name}"
        return package.get(user_path) == package.get(path) or full in imports.get(user_path, ()) or full in texts.get(user_path, "")

    def climb(start, routes):
        """The card types the [start] declarations reach, or None for everything, with why."""
        if routes is not None:
            routes.update(spec_types[k] for k in start if k in spec_types)
        types, parent, queue = set(), {k: None for k in start}, sorted(start)

        def chain(key):
            """How the climb got to [key]: the changed declaration first, then each one that names the one before."""
            out = []
            while key is not None:
                out.append(f"`{key[1]}`")
                key = parent[key]
            out.reverse()
            return " → ".join(out if len(out) <= 6 else out[:2] + ["…"] + out[-3:])
        while queue:
            key = queue.pop(0)
            path, name = key
            if path == view_path and name == view_decl:
                return None, f"Vitro's view changed ({chain(key)})"
            if path == SPECS_FILE and name == REGISTRY:
                return None, f"the card registry's list changed ({chain(key)})"
            if key in spec_types:
                t = spec_types[key]
                if t in MADE_UP_TYPES and MADE_UP_TYPES[t] is None:
                    return None, f"the `{t}` card's spec changed, which sizes any card whose build failed ({chain(key)})"
                types.add(t)
                types |= MADE_UP_TYPES.get(t, set())
                continue  # a card spec: its type's cases, and the cards that look it up for a type they make up
            if name in roots:
                types |= roots[name]
            who = {u for u in users.get(name, ()) if u != key and sees(u[0], key)}
            if kind.get(key) == "class":
                # A class runs its code on an instance (or through its companion): code that only names it as a type
                # (`is X`, `as? X`, a parameter) runs it on one someone else built, and the climb goes through them.
                nested = nested_types(code.get(key, ""))
                who = {u for u in who if kind.get(u) == "typealias" or not names_as_type_only(code.get(u, ""), name, nested)}
            if tap_only(path):
                continue  # TAP_ONLY code: whoever names it, it's never on a device screen
            if dialog_code(path):
                types.add(DIALOG)  # confirm/code dialog code (#2212): reaches the dialog cases, never card-wide
                continue
            if toast_code(path):
                types.add(TOAST)  # HaToast / HaToastHost: the toast notification cases' screens (#2213)
                continue
            if path == HOME_WELCOME:
                types.add(HOME)  # The header hosts the bar only on /home and its subviews (#5447).
                continue
            if not who:
                if key in private:
                    continue  # private, and its file no longer names it: nothing runs it
                if panel_code(path):
                    types.add(PANEL)  # a panel entry point (NativePanels, TargetPickerView, ...): its panel cases
                    continue
                return None, f"{chain(key)}, and nothing in Vitro names `{name}`: an entry point"
            for u in sorted(who):
                # Check every incoming edge, even if a renderer already put this spec in the queue.
                if routes is not None and u in spec_types and name in outside_build[u]:
                    routes.add(spec_types[u])
                if u[0] == view_path and u[1] == view_decl:
                    if never_drawn(path):
                        if more_info_code(path):
                            types.add(MORE_INFO)  # VitroView opens the More Info sheet with it: a More Info case's screen
                        if panel_code(path):
                            types.add(PANEL)  # VitroView hosts the native panel: the panel cases' screens
                        continue  # otherwise a sheet or dialog: never on a device screen
                    if name == "WebIslandCardView" or (name in card_views and name not in built_outside):
                        continue  # a card view a spec makes, which VitroView only names: its card types say who draws it
                    if name not in outside:
                        if name in sheet_names:
                            types.add(MORE_INFO)  # where the More Info sheet opens: a More Info case's screen
                        continue  # named only where a sheet opens
                    if layout_views.get(name):
                        types |= layout_views[name]  # drawn as a whole view's layout too: those views' cases
                        continue
                    return None, f"{chain(key)}, which Vitro's view uses to draw every card"
                if never_drawn(u[0]) and not never_drawn(path):
                    if more_info_code(u[0]):
                        types.add(MORE_INFO)  # the More Info sheet draws it: the More Info cases' screens
                    if dialog_code(u[0]):
                        types.add(DIALOG)  # an action dialog draws it: the dialog cases' screens
                    if panel_code(u[0]):
                        types.add(PANEL)  # a native panel draws it: the panel cases' screens
                    if toast_code(u[0]):
                        types.add(TOAST)  # a toast notification draws it: the toast cases' screens
                    continue  # only a sheet, dialog, panel or toast uses it from here
                if u[0] == ENGINE_FILE and never_drawn(path):
                    if more_info_code(path):
                        types.add(MORE_INFO)
                    if panel_code(path):
                        types.add(PANEL)
                    continue  # the engine hands a sheet, panel or Clarity its hooks: nothing card-wide
                if u not in parent:
                    parent[u] = key
                    queue.append(u)
        if routes is not None:
            for t in set(routes):
                routes.update(MADE_UP_TYPES.get(t) or ())
        return types, None

    if wide is None:
        return climb(changed, kotlin_routes)
    types = set()
    for key in sorted(changed):
        routes = set()
        reached, why = climb({key}, routes)
        many = shared(reached, routes) if reached and shared else None
        if reached is None or many:
            wide.append((key, many, why or f"`{key[1]}`, which {many} cases draw with"))
            continue
        types |= reached
        if kotlin_routes is not None:
            kotlin_routes |= routes
    return types, None


STRING_RE = re.compile(r'"""(.*?)"""|"((?:\\.|[^"\\\n])*)"', re.S)
RESOURCE_READ_RE = re.compile(r"\bgetResource(?:AsStream|s)?\s*\(|\bgetSystemResource")
RES_PREFIX = VITRO_RES.split("/resources/", 1)[1]  # dev/glassworks/engine/vitro


def _literals(text):
    return [m.group(1) if m.group(1) is not None else m.group(2) for m in STRING_RE.finditer(text)]


def _names_resource(literal, rel, base):
    """Whether a Kotlin string [literal] can name the resource [rel] (its path under resources/): its file name, or a
    path under Vitro's resources that is the resource or a folder holding it (`"$ROOT/${tag}.json"` reads a folder)."""
    if base in literal:
        return True
    m = re.search(re.escape(RES_PREFIX) + r"[\w./-]*", literal)
    if not m:
        return False
    path = m.group(0).rstrip("/")
    return rel == path or rel.startswith(path + "/")


def resource_readers(modules, path):
    """The declarations, at either commit, whose text names the resource [path]: they read it, and the climb from them
    finds the cards it reaches."""
    rel = path.split("/resources/", 1)[1]
    base = os.path.basename(rel)
    out = set()
    for m in modules:
        for p, text in m.files.items():
            lines = text.split("\n")
            for name, a, b, _ in m.decls.get(p, ()):
                if any(_names_resource(lit, rel, base) for lit in _literals("\n".join(lines[a - 1:b]))):
                    out.add((p, name))
    return out


def untraced_resource_reads(modules):
    """Vitro's files that read a resource (`getResourceAsStream`) and name no path under Vitro's resources: they build
    the path from parts, so a resource can't be traced to what reads it."""
    out = []
    for m in modules:
        for p, text in m.files.items():
            if RESOURCE_READ_RE.search(_code(text)) and not any(RES_PREFIX in lit for lit in _literals(text)):
                out.append(p)
    return sorted(set(out))


# ---------------------------------------------------------------------------------------------------------------- corpus

class Corpus(Mapping):
    """Index names once. Only selections that inspect every card need every JSON body."""

    # The scripts job runs test_fakehome.py on every change. Its Corpus.cases()
    # parses every JSON file, including cases the device selector never opens.
    def __init__(self, root):
        directory = os.path.join(root, PARITY, "corpus")
        self.paths = {f[:-5]: os.path.join(directory, f)
                      for f in sorted(os.listdir(directory)) if f.endswith(".json")}
        self.loaded = {}

    def __iter__(self):
        return iter(self.paths)

    def __len__(self):
        return len(self.paths)

    def __contains__(self, key):
        return key in self.paths

    def __getitem__(self, key):
        if key not in self.loaded:
            with open(self.paths[key], encoding="utf-8") as fh:
                self.loaded[key] = json.load(fh)
        return self.loaded[key]


def types_of(case):
    """Every card type in [case]'s card or view, nested cards and rows included."""
    out = set()

    def walk(o):
        if isinstance(o, dict):
            t = o.get("type")
            if isinstance(t, str):
                out.add(t)
            for v in o.values():
                walk(v)
        elif isinstance(o, list):
            for v in o:
                walk(v)
    walk(case.get("card"))
    walk(case.get("view_config"))
    return out


def in_islands(case):
    return case.get("route") == "island" or bool(case.get("islands"))


def drawn(case):
    """Whether the device run draws [case]: batches.mjs's skipReason, mirrored (test_affected.py checks it)."""
    # batches.mjs' skipReason: HA's frontend's view, a route-only case, or a view the host alone judges (#1687).
    return not (case.get("route") == "frontend" or case.get("compare") == "route" or case.get("device") is False)


def cases_for_types(cases, types, *, routing=False, kotlin_routes=()):
    out = {}
    for cid, c in cases.items():
        # A single card routed to an island never calls its native renderer. A routing rule can
        # change that decision, and mixed views and stacks can still draw native cards.
        configured = types_of(c)
        island_card = c.get("route") == "island" and "card" in c and len(configured) == 1
        hit = sorted(types & configured)
        if island_card and not routing and configured.isdisjoint(kotlin_routes):
            hit = []
        if ISLAND in types and in_islands(c):
            hit = hit + ["an island"]
        if MORE_INFO in types and c.get("more_info"):
            hit = hit + ["its More Info sheet"]
        if DIALOG in types and c.get("dialog"):
            hit = hit + ["its dialog"]
        if PANEL in types and c.get("panel"):
            hit = hit + ["its native panel"]
        if HOME in types and re.match(r"^/home(?:[/?#]|$)", c.get("panel") or ""):
            hit = hit + ["its Home panel"]
        if TOAST in types and c.get("toast"):
            hit = hit + ["its toast notification"]
        if hit:
            out[cid] = hit
    return out


# ---------------------------------------------------------------------------------------------------------------- git

def git(*args, root=None, text=True):
    root = root or ROOT
    return subprocess.run(["git", "-C", root, *args], capture_output=True, text=text, check=True).stdout


def changed_files(base, head, root=None):
    """[(status, path)] between the commits, renames split into a delete and an add."""
    out = []
    for line in git("diff", "--name-status", "--no-renames", base, head, root=root).splitlines():
        parts = line.split("\t")
        out.append((parts[0][0], parts[-1]))
    return out


def hunks(base, head, path):
    """The changed line ranges of [path]: ([(first, last)] in the base, [(first, last)] in the head), 1-based."""
    old, new = [], []
    for line in git("diff", "-U0", "--no-renames", base, head, "--", path).splitlines():
        m = re.match(r"^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@", line)
        if m:
            a, b = int(m.group(1)), int(m.group(2) or 1)
            c, d = int(m.group(3)), int(m.group(4) or 1)
            # A pure insertion has no base lines (`-a,0`), a pure deletion no head lines (`+c,0`).
            if b:
                old.append((a, a + b - 1))
            if d:
                new.append((c, c + d - 1))
    return old, new


def read_blobs(specs, root):
    """Read Git objects in request order. Sizes count bytes, including any embedded newlines."""
    if not specs:
        return []
    proc = subprocess.run(
        ["git", "-C", root, "cat-file", "--batch"],
        input=("\n".join(specs) + "\n").encode("utf-8"),
        capture_output=True,
        check=True,
    )
    out = proc.stdout
    pos = 0
    blobs = []
    for _ in specs:
        nl = out.index(b"\n", pos)
        header = out[pos:nl].decode("utf-8", errors="replace")
        pos = nl + 1
        if header.endswith(" missing"):
            blobs.append(None)
        else:
            size = int(header.rsplit(" ", 1)[1])
            blobs.append(out[pos:pos + size])
            pos += size + 1
    return blobs


def module_at(rev, root=None):
    # Use object IDs so even unusual filenames stay out of the line-based batch protocol.
    listing = git("ls-tree", "-rz", "--end-of-options", rev, "--", VITRO_SRC, root=root, text=False)
    sources = {}
    for entry in listing.split(b"\0"):
        if entry.endswith(b".kt"):
            meta, path = entry.split(b"\t", 1)
            sources[path.decode("utf-8")] = meta.split()[2].decode("ascii")
    if not sources:
        raise ValueError(f"No Kotlin sources at {rev}:{VITRO_SRC}")
    files = {}
    for path, blob in zip(sources, read_blobs(sources.values(), root or ROOT), strict=True):
        if blob is None:
            raise ValueError(f"Missing Kotlin source at {rev}:{path}")
        files[path] = blob.decode("utf-8").replace("\r\n", "\n").replace("\r", "\n")
    return Module(files)


# ---------------------------------------------------------------------------------------------------------------- choose

class Selection:
    def __init__(self):
        self.full = None        # why the whole corpus runs, or None
        self.affected = {}      # case -> [why]
        self.reasons = []       # what each change selected, for the summary
        self.left_out = []      # on a pull request, the declarations left out as shared (card_types' `wide`)
        self.smoke = list(SMOKE)
        self.smoke_only = False  # a change only the smoke set checks: the harness's host-only parts, the panel's text

    def add(self, case, why):
        self.affected.setdefault(case, [])
        if why not in self.affected[case]:
            self.affected[case].append(why)

    def everything(self, why):
        if self.full is None:
            self.full = why


# On a pull request without `device-full`, a changed declaration that more cases than this draw with counts as shared: the
# smoke set checks it, and the nightly run draws them all (#3949).
SHARED_CASES = 150


def choose(changes, cases, kotlin=None, device_known=None, native_options=None, ref_provenance_only=None, full_label=False,
           pr_no_full=False):
    """[changes]: [(status, path)]. [kotlin]: () -> (modules, {path: (old ranges, new ranges)}) for Vitro's Kotlin,
    read only when it changed. [device_known]: () -> the device-known.json keys that differ. [native_options]: () ->
    the card types whose native-options.json entry differs, or None when anything else in it does.
    [ref_provenance_only]: (path) -> True when a modified ref JSON differs only in REF_PROVENANCE_KEYS. [pr_no_full]: a
    pull request, whose own cases are found even when something in it affects every case: the rest of its Kotlin is
    still traced (#3949)."""
    sel = Selection()
    if full_label:
        sel.everything("the pull request has the `device-full` label")
    paths = [p for _, p in changes]
    # Only what changes.py's vitro_parity rule matches can change the device run at all.
    relevant = [p for p in paths if ci_select([p])["vitro_parity"][0]]
    if not relevant:
        sel.reasons.append("nothing the device run draws changed")
    wide = DEVICE_WIDE + NOT_WIDE + HOST_ONLY
    kt, res = [], []
    for p in relevant:
        if matches(p, wide):
            sel.everything(f"`{p}`: every screen depends on it")
        elif p.startswith(VITRO_SRC) and p.endswith(".kt"):
            kt.append(p)
        elif p == NATIVE_OPTIONS:
            types = native_options() if native_options else None
            if types is None:
                sel.everything("`native-options.json`: the options every card shares changed (`common`, `view`, or a def they name)")
                continue
            hit = cases_for_types(cases, set(types), routing=True)
            sel.reasons.append(f"`native-options.json`: {', '.join(sorted(types)) or 'no card'}'s entries: {len(hit)} case(s)")
            for cid, ts in hit.items():
                sel.add(cid, "its native options changed (" + ", ".join(ts) + ")")
        elif p.startswith(ISLAND_RES + "/"):
            hit = cases_for_types(cases, {ISLAND})
            sel.reasons.append(f"`{p}`: the island page's, every island case ({len(hit)})")
            for cid in hit:
                sel.add(cid, "drawn in an island")
        elif p.startswith(VITRO_RES + "/"):
            res.append(p)
        elif p.startswith(PARITY + "/"):
            corpus_change(sel, p, cases, device_known, ref_provenance_only)
        elif matches(p, ("tools/vitro-parity",)):
            sel.smoke_only = True
            sel.reasons.append(f"`{p}`: a host-only part of the harness (the smoke set checks it)")
        elif matches(p, PANEL_TEXT):
            sel.smoke_only = True
            sel.reasons.append(f"`{p}`: the panel's own text or pages, which no card reads (the smoke set checks it)")
        else:
            sel.reasons.append(f"`{p}`: the device run never reads it")
    if (kt or res) and (sel.full is None or pr_no_full):
        modules, ranges = kotlin()
        base, head = modules
        changed = set()
        for p in kt:
            old, new = ranges[p]
            changed |= base.at(p, old) | head.at(p, new)
        untraced = untraced_resource_reads(modules) if res else []
        if untraced:
            sel.everything(f"`{res[0]}`: Vitro's resources can't be traced, `{untraced[0]}` reads one by a path it builds")
            if not pr_no_full:
                return sel
            res = []
        for p in res:
            readers = resource_readers(modules, p)
            if not readers:
                sel.everything(f"`{p}`: no Kotlin in Vitro names it, so it can't be traced to the cards that read it")
                if not pr_no_full:
                    return sel
                continue
            sel.reasons.append(f"`{p}`: read by " + ", ".join(sorted(f"`{n}`" for _, n in readers)))
            changed |= readers
        kotlin_routes = set()
        wide = [] if pr_no_full else None

        def shared(ts, routes):
            n = len(cases_for_types(cases, ts, kotlin_routes=routes))
            return n if n > SHARED_CASES else None
        types, why = card_types(modules, changed, kotlin_routes=kotlin_routes, wide=wide, shared=shared)
        if wide:
            sel.left_out = wide
            sel.everything(wide[0][2])
        if types is None:
            sel.everything(why)
        else:
            names = ", ".join(sorted(f"`{n}`" for _, n in changed)) or "nothing"
            shown = ", ".join(sorted({ISLAND: "every island", MORE_INFO: "every More Info case", PANEL: "every native panel case",
                                      HOME: "every Home panel case", TOAST: "every toast case"}.get(t, t) for t in types)) or "no card type"
            hit = cases_for_types(cases, types, kotlin_routes=kotlin_routes)
            sel.reasons.append(f"Vitro's code: {names} reach {shown}: {len(hit)} case(s)")
            for cid, ts in hit.items():
                sel.add(cid, "draws " + ", ".join(ts))
    return sel


def corpus_change(sel, path, cases, device_known, ref_provenance_only=None):
    rel = path[len(PARITY) + 1:]
    top = rel.split("/")[0]
    base = os.path.basename(rel)
    stem = base.split(".")[0]
    if rel.startswith("corpus/"):
        if stem in cases:
            sel.add(stem, "its case changed")
        sel.reasons.append(f"`{rel}`: its case" + ("" if stem in cases else " (removed)"))
    elif rel.startswith("refs/"):
        if rel.endswith(".json") and ref_provenance_only is not None and ref_provenance_only(path):
            sel.reasons.append(f"`{rel}`: provenance metadata only")
        else:
            if stem in cases:
                sel.add(stem, "its reference changed (the screens are planned from it)")
            sel.reasons.append(f"`{rel}`: its case's reference")
    elif rel == "device-known.json":
        keys = device_known() if device_known else None
        if keys is None:
            sel.everything("device-known.json changed and can't be compared")
            return
        ids = sorted({k.split("/", 1)[1] for k in keys if "/" in k} & set(cases))
        for cid in ids:
            sel.add(cid, "its device-known.json entry changed")
        sel.reasons.append(f"`device-known.json`: {len(ids)} case(s) whose entries changed")
    elif top in ("fixtures", "assets"):
        named = [cid for cid, c in cases.items() if base in json.dumps(c)]
        if not named:
            sel.everything(f"`{rel}`: a shared fixture no case names")
        for cid in named:
            sel.add(cid, f"names {base}")
        sel.reasons.append(f"`{rel}`: {len(named)} case(s) name it")
    elif rel in CORPUS_HOST_ONLY:
        sel.reasons.append(f"`{rel}`: the host harness's, the device run doesn't read it")
    else:
        sel.everything(f"`{rel}`: every case reads it")


def plan(sel, cases, *, pr_no_full=False, full_label=False):
    """{mode: full|selected|skip, cases: [id], affected, smoke, affected_cases: [id], summary: [lines]}. [full_label]: a
    pull request that draws everything, whose own cases are still named (#1612)."""
    lines = ["### Device parity: which cases this pull request draws", ""]
    affected = {c: w for c, w in sel.affected.items() if c in cases and drawn(cases[c])}
    not_drawn = sorted(c for c in sel.affected if c in cases and not drawn(cases[c]))
    if not sel.full and not affected and not sel.smoke_only:
        lines += ["**Skipped:** nothing this pull request changes is drawn on the device.", ""]
        if not_drawn:
            lines += [f"{len(not_drawn)} affected case(s) the device run doesn't draw (HA's frontend draws them, …): "
                  + ", ".join(not_drawn[:20]), ""]
        return {"mode": "skip", "cases": [], "affected": 0, "smoke": 0, "affected_cases": [],
                "summary": lines + reason_lines(sel)}
    smoke = [c for c in sel.smoke if c not in affected]
    ids = sorted(affected) + smoke
    if sel.full and pr_no_full:
        lines += [f"**{len(ids)} case(s) (shared change on a PR):** {sel.full}. "
                  f"Drawing {len(affected)} directly affected case(s) and {len(smoke)} from the smoke set instead of "
                  "the whole corpus. Add the `device-full` label to run all screens; the nightly run covers the full corpus.", ""]
        lines += left_out_lines(sel)
        if not_drawn:
            lines += [f"{len(not_drawn)} affected case(s) the device run doesn't draw: " + ", ".join(not_drawn[:20]), ""]
        return {"mode": "selected", "cases": ids, "affected": len(affected), "smoke": len(smoke),
                "affected_cases": sorted(affected), "summary": lines + reason_lines(sel)}
    if sel.full:
        # Only a pull request has cases of its own: a push or the nightly that draws everything names none.
        own = sorted(affected) if full_label else []
        lines += [f"**The whole corpus:** {sel.full}." + (f" {len(own)} case(s) are ones this change can affect." if own else ""), ""]
        return {"mode": "full", "cases": [], "affected": len(own), "smoke": 0, "affected_cases": own,
                "summary": lines + reason_lines(sel)}
    lines += [f"**{len(ids)} case(s):** {len(affected)} this change can affect, {len(smoke)} from the "
              "smoke set (the device harness itself). The nightly and the `device-full` label draw the whole corpus.", ""]
    if not_drawn:
        lines += [f"{len(not_drawn)} affected case(s) the device run doesn't draw (a More Info case, a case with its own stylesheets, …): "
                  + ", ".join(not_drawn[:20]), ""]
    lines += reason_lines(sel)
    if affected:
        lines += ["<details><summary>The affected cases</summary>", "", "| Case | Why |", "|---|---|"]
        lines += [f"| `{c}` | {'; '.join(w)} |" for c, w in sorted(affected.items())[:400]]
        if len(affected) > 400:
            lines += [f"| … | {len(affected) - 400} more |"]
        lines += ["", "</details>", ""]
    # affected_cases: the cases this change can affect, without the smoke set: where a stale device-known.json check or a
    # card that wasn't judged fails the run (DeviceParityReportTest, -PvitroDeviceAffected), since this change is what
    # can have fixed or broken it.
    return {"mode": "selected", "cases": ids, "affected": len(affected), "smoke": len(smoke),
            "affected_cases": sorted(affected), "summary": lines}


LEFT_OUT_SHOWN = 20


def left_out_lines(sel):
    """The declarations a pull request changes whose cases it doesn't draw, most cases first (#3949)."""
    if not sel.left_out:
        return []
    out = sorted(sel.left_out, key=lambda x: (-(x[1] or float("inf")), x[0]))
    lines = [f"**{len(out)} changed declaration(s) left out as shared.** If this pull request changes how one of them "
             "draws, add the `device-full` label; otherwise the nightly run draws their cases.", ""]
    lines += [f"- `{os.path.basename(path)}`, `{name}`: {'every case' if n is None else f'{n} cases'}, not drawn"
              for (path, name), n, _ in out[:LEFT_OUT_SHOWN]]
    if len(out) > LEFT_OUT_SHOWN:
        lines += [f"- … and {len(out) - LEFT_OUT_SHOWN} more, {len(out)} in all"]
    return lines + [""]


def reason_lines(sel):
    if not sel.reasons:
        return []
    return ["What changed:", ""] + [f"- {r}" for r in sel.reasons[:60]] + (
        [f"- … {len(sel.reasons) - 60} more"] if len(sel.reasons) > 60 else []) + [""]


def native_options_diff(base, head):
    def load(rev):
        try:
            return json.loads(git("show", f"{rev}:{NATIVE_OPTIONS}"))
        except (subprocess.CalledProcessError, ValueError):
            return None
    return native_options_types(load(base), load(head))


def _refs(spec):
    """The `defs` a native-options spec names (`"@name"`), anywhere in it."""
    out = set()
    if isinstance(spec, str) and spec.startswith("@"):
        out.add(spec[1:])
    elif isinstance(spec, dict):
        for v in spec.values():
            out |= _refs(v)
    elif isinstance(spec, list):
        for v in spec:
            out |= _refs(v)
    return out


def native_options_types(a, b):
    """The card types whose native options differ between the declarations [a] and [b], or None when what changed
    reaches every card (`common`, `view`, or a def they name). A card's options are its `cards` entry and every def it
    names, through the defs those name."""
    if not isinstance(a, dict) or not isinstance(b, dict):
        return None
    da, db = a.get("defs") or {}, b.get("defs") or {}
    changed = {k for k in set(da) | set(db) if da.get(k) != db.get(k)}
    grew = True
    while grew:
        grew = False
        for k in set(da) | set(db):
            if k not in changed and (_refs(da.get(k)) | _refs(db.get(k))) & changed:
                changed.add(k)
                grew = True
    for k in set(a) | set(b):
        if k in ("cards", "defs", "about"):
            continue
        if a.get(k) != b.get(k) or (_refs(a.get(k)) | _refs(b.get(k))) & changed:
            return None
    ca, cb = a.get("cards") or {}, b.get("cards") or {}
    return {k for k in set(ca) | set(cb)
            if ca.get(k) != cb.get(k) or (_refs(ca.get(k)) | _refs(cb.get(k))) & changed}


def ref_json_diff_is_provenance_only(a, b):
    """Whether two parsed ref JSON objects differ only in REF_PROVENANCE_KEYS."""
    if not isinstance(a, dict) or not isinstance(b, dict):
        return False
    return {k: v for k, v in a.items() if k not in REF_PROVENANCE_KEYS} == {
        k: v for k, v in b.items() if k not in REF_PROVENANCE_KEYS
    }


def ref_provenance_only_paths(base, head, changes, root=None):
    """The modified `refs/**/*.json` paths in [changes] whose base and head JSON objects differ only in
    REF_PROVENANCE_KEYS. Added, deleted, non-object or unreadable JSON never qualifies."""
    candidates = [
        p for st, p in changes
        if st == "M" and p.startswith(PARITY + "/refs/") and p.endswith(".json")
    ]
    if not candidates:
        return set()
    specs = [f"{rev}:{p}" for p in candidates for rev in (base, head)]
    blobs = read_blobs(specs, root or ROOT)
    provenance_only = set()
    for i, p in enumerate(candidates):
        a_raw, b_raw = blobs[2 * i], blobs[2 * i + 1]
        if a_raw is None or b_raw is None:
            continue
        try:
            a = json.loads(a_raw.decode("utf-8"))
            b = json.loads(b_raw.decode("utf-8"))
        except (UnicodeDecodeError, ValueError):
            continue
        if ref_json_diff_is_provenance_only(a, b):
            provenance_only.add(p)
    return provenance_only


def device_known_diff(base, head):
    def load(rev):
        try:
            return json.loads(git("show", f"{rev}:{PARITY}/device-known.json"))
        except (subprocess.CalledProcessError, ValueError):
            return {}
    a, b = load(base), load(head)
    return {k for k in set(a) | set(b) if not k.startswith("_") and a.get(k) != b.get(k)}


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    source = ap.add_mutually_exclusive_group(required=True)
    source.add_argument("--base")
    source.add_argument("--full", metavar="REASON", help="plan the entire device corpus without a diff")
    ap.add_argument("--head", default="HEAD")
    ap.add_argument("--full-label", action="store_true", help="the PR has the device-full label: draw everything")
    ap.add_argument("--pr-no-full", action="store_true", help="on a PR without device-full, run affected + smoke instead of full for shared changes")
    ap.add_argument("--json", action="store_true", help="emit mode and case IDs for plan-screens.mjs --matrix")
    ap.add_argument("--github-output")
    ap.add_argument("--summary")
    ap.add_argument("--cases-file")
    ap.add_argument("--affected-file")
    a = ap.parse_args(argv)
    cases = Corpus(ROOT)
    why = a.full or "explicit full run"
    try:
        changes = None if a.full is not None else changed_files(a.base, a.head)
    except subprocess.CalledProcessError as e:
        changes = None
        why = f"git couldn't compare {a.base} with {a.head} ({e.stderr.strip()[:200]})"

    def kotlin():
        base, head = module_at(a.base), module_at(a.head)
        ranges = {}
        for status, path in changes:
            if path.startswith(VITRO_SRC) and path.endswith(".kt"):
                if (status != "A" and path not in base.files) or (status != "D" and path not in head.files):
                    raise ValueError(f"Missing changed Kotlin source: {path}")
                ranges[path] = hunks(a.base, a.head, path)
        return (base, head), ranges

    if changes is None:
        sel = Selection()
        sel.everything(why)
    else:
        prov_cache = None

        def is_prov_only(path):
            nonlocal prov_cache
            if prov_cache is None:
                prov_cache = ref_provenance_only_paths(a.base, a.head, changes)
            return path in prov_cache

        sel = choose(changes, cases, kotlin=kotlin, device_known=lambda: device_known_diff(a.base, a.head),
                     native_options=lambda: native_options_diff(a.base, a.head),
                     ref_provenance_only=is_prov_only, full_label=a.full_label,
                     pr_no_full=a.pr_no_full or a.full_label)  # with the label too: its own cases are traced the same way
    p = plan(sel, cases, pr_no_full=bool(changes is not None and a.pr_no_full and not a.full_label), full_label=a.full_label)
    text = "\n".join(p["summary"]) + "\n"
    print(json.dumps({"mode": p["mode"], "cases": p["cases"]}) if a.json else text)
    if a.summary:
        with open(a.summary, "a", encoding="utf-8") as fh:
            fh.write(text)
    if a.cases_file:
        with open(a.cases_file, "w", encoding="utf-8") as fh:
            fh.write("\n".join(p["cases"]) + ("\n" if p["cases"] else ""))
    if a.affected_file:
        with open(a.affected_file, "w", encoding="utf-8") as fh:
            fh.write("\n".join(p["affected_cases"]) + ("\n" if p["affected_cases"] else ""))
    if a.github_output:
        with open(a.github_output, "a", encoding="utf-8") as fh:
            fh.write(f"mode={p['mode']}\n")
            fh.write(f"cases={','.join(p['cases'])}\n")
            fh.write(f"affected_cases={','.join(p['affected_cases'])}\n")
            fh.write(f"affected={p['affected']}\nsmoke={p['smoke']}\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())

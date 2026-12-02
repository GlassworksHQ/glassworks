#!/usr/bin/env python3
"""Which corpus cases a pull request can change on the device parity run, and how many shards they need.

What it touches: reads the repo and runs `git diff` and `git show` between two commits. It writes nothing but its
outputs (--github-output, --summary, --cases-file). No device, no network.

    python3 tools/vitro-parity/affected.py --base HEAD^1 [--head HEAD] [--full-label]
        [--github-output FILE] [--summary FILE] [--cases-file FILE]

pr.yml's `vitro-parity-select` job runs it on a pull request (README.md, "On the device"). Pushes to main and
exp/vitro and the nightly never do: they draw the whole corpus in 12 shards.

How it decides, with no list of which file draws which card kept by hand:
  - Vitro's own Kotlin (engines/engine-vitro/src/main/java): each changed line belongs to a top-level declaration (a
    class, an object, a function). The declarations a changed one reaches through the names that use it, up to the card
    views Vitro's card switch (VitroView's `when (card.type)`) builds for each card type, give the card types; the
    cases are the ones whose card config holds one of them, nested cards included. A change that reaches VitroView
    outside that switch, or code nothing in the engine names (an entry point), draws everything. WebIslandCardView
    stands for every case Vitro draws in islands.
  - The corpus: a changed case (corpus/<id>.json, refs/*/<id>.*), a changed entry of device-known.json, a fixture file
    a case names (or every case, when none names it).
  - What every screen depends on (DEVICE_WIDE: the device harness, the fake HA, the engines' other code, the core, the
    build, the workflow, this file) draws everything: the full 12 shards.
  - Host-only parts of the harness (capture, sweep, the reporter) change nothing drawn: the smoke set alone checks them.
Every selection adds the smoke set (SMOKE), so the device harness itself always runs.
"""
import argparse
import json
import math
import os
import re
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
sys.path.insert(0, os.path.join(ROOT, "tools", "ci"))
from changes import matches, select as ci_select  # noqa: E402

PARITY = "engines/engine-vitro/src/test/parity"
VITRO_SRC = "engines/engine-vitro/src/main/java/"
VIEW_FILE = VITRO_SRC + "dev/glassworks/engine/vitro/ui/VitroView.kt"
ENGINE_FILE = VITRO_SRC + "dev/glassworks/engine/vitro/VitroEngine.kt"
# The island page's own scripts and styles: every island draws with them, nothing else does.
ISLAND_RES = "engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/island"
# What each card draws natively, by card type (`cards`), and the options every card shares (the rest): a change to one
# card's entry moves that card between native and island or HA's frontend, nothing else.
NATIVE_OPTIONS = "engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/compat/native-options.json"
ISLAND = "(island)"  # the card type WebIslandCardView stands for: every case Vitro draws in islands
# Code that runs only once a tap opens a sheet or a dialog (More Info, the alarm's code dialog, a toast), and Clarity's
# hooks: the device run never taps, and its More Info cases aren't drawn (batches.mjs, skipReason). A change there
# reaches the device run only through a card that uses it to draw.
NEVER_DRAWN = (VITRO_SRC + "dev/glassworks/engine/vitro/cards/MoreInfo*.kt",
               VITRO_SRC + "dev/glassworks/engine/vitro/cards/HaCodeDialog.kt",
               VITRO_SRC + "dev/glassworks/engine/vitro/ui/HaToast.kt",
               # Clarity's hooks: they time and count what Vitro draws for the perf harness, and draw nothing.
               VITRO_SRC + "dev/glassworks/engine/vitro/clarity")


def never_drawn(path):
    return matches(path, NEVER_DRAWN)

# The full run's shard count, and how many cases one shard draws in a selection: the full run's share (1,405 cases the
# device draws over 12 shards, about 117 each, 2026-12-01), so a selected shard takes about as long as a full one's.
FULL_SHARDS = 12
CASES_PER_SHARD = 120

# Always drawn on a pull request, so the device harness runs whatever the change: a native card, cards inside
# containers, an island, a Sections view drawn whole. (Transitions aren't drawn on the device yet: batches.mjs,
# skipReason.) test_affected.py checks each exists and the device draws it.
SMOKE = (
    "tile-light",       # a native card
    "entities",         # a native card with entity rows
    "vertical-stack",   # a container of native cards
    "bar-card",         # an island: a community card in its own page
    "d-sections-home",  # a whole Sections dashboard view, drawn as written
    "t-tile-available-to-unavailable",  # a transition: the fake pushes a change between the two draws
)

# Every screen depends on these: a change draws the whole corpus. The rest of what changes.py's vitro_parity rule
# matches is either Vitro's own code (decided above), the corpus, or host-only harness parts (HOST_ONLY).
DEVICE_WIDE = (
    ".github/workflows", ".github/actions", "tools/ci",
    "settings.gradle.kts", "build.gradle.kts", "gradle.properties", "gradle", "build-logic",
    "core/src/main", "core/build.gradle.kts",
    "engines",  # what isn't Vitro's main Kotlin or the corpus, taken back out below
    "tools/vitro-parity", "tools/perf/fakeha.py", "tools/perf/hafrontend.py", "tools/perf/dashboards.py",
)
# Under DEVICE_WIDE, decided case by case instead: Vitro's own Kotlin and the corpus. Then what the device run never
# reads: the host harness's own Kotlin tests (the device run's comparison, DeviceParityReportTest and its gates, stay
# device-wide), the conformance module, Markdown, and the harness's host-only tools.
NOT_WIDE = (
    "!" + VITRO_SRC + "**/*.kt", "!" + PARITY, "!" + ISLAND_RES, "!" + NATIVE_OPTIONS,
    "!engines/*/src/test/{java,kotlin,resources,js}/**", "!engines/conformance", "!**/*.md",
    "engines/engine-vitro/src/test/java/dev/glassworks/engine/vitro/parity/{DeviceParityReportTest,ParityGates,ParityDiff}.kt",
)
# The harness's host-only parts: drawn by no device screen, so a change runs the smoke set alone (it still exercises
# the device job's summary and the reporter's dry run). Everything else in tools/vitro-parity is device-wide.
HOST_ONLY = tuple("!tools/vitro-parity/" + p for p in (
    "test", "capture.mjs", "run.sh", "sweep.py", "combos.py", "matrix.py", "transitions.py", "branches.mjs",
    "branches.json", "summary.py", "report_issues.py", "layout-probe.mjs", "island-check.mjs", "island-probe.mjs",
    "island-before.sh", "island-cases", "locale-data.mjs", "ha-root-vars.mjs", "fullcalendar-locales.mjs", "fixture_images.py", "hacore.py",
    "lib/args.mjs", "lib/browser.mjs", "lib/harness.mjs", "lib/island.mjs", "lib/pointer.mjs", "lib/scrub.mjs",
    "lib/wsdata.mjs", "lib/assets.mjs", "lib/images.mjs", "lib/states.mjs", "lib/display.mjs", "lib/fixtures.mjs",
    "lib/ha.mjs",
))
# Corpus files the device run doesn't read: the host harness's lists and references to other tools.
CORPUS_HOST_ONLY = ("baseline.json", "open.json", "a11y-open.json", "layout.json", "branches.json", "frames.json")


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


def decls(text):
    """The file's top-level declarations: [(name, first line, last line, private)], 1-based. A declaration owns its
    leading comments and annotations and the blank lines before them; the lines before the first one are the header
    (package, imports)."""
    lines = text.split("\n")
    starts = []
    for i, line in enumerate(lines):
        if not line or line[0].isspace() or line.startswith(("}", ")", "/", "*", "@", "package", "import")):
            continue
        m = DECL_RE.match(line)
        if m:
            name = _decl_name(m.group(1), m.group(2))
            if name:
                j = i
                while j > 0 and (LEAD_RE.match(lines[j - 1]) or lines[j - 1].startswith(" *")):
                    j -= 1
                starts.append((name, j + 1, re.match(r"^(?:@\S+\s+)*(?:\w+\s+)*?private\s", line) is not None))
    out = []
    for k, (name, lead, private) in enumerate(starts):
        end = starts[k + 1][1] - 1 if k + 1 < len(starts) else len(lines)
        out.append((name, lead, end, private))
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
        for path, text in files.items():
            m = re.search(r"^package\s+([\w.]+)", text, re.M)
            self.package[path] = m.group(1) if m else ""
            self.imports[path] = set(re.findall(r"^import\s+([\w.]+)", text, re.M))
            ds = decls(text)
            self.decls[path] = ds
            lines = text.split("\n")
            for name, a, b, private in ds:
                self.uses.setdefault((path, name), set()).update(IDENT_RE.findall(_code("\n".join(lines[a - 1:b]))))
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


def dispatch(text):
    """VitroView's card switch: ({name: {card type}} for the classes its arms build, {name: {card type}} for the other
    names they use, the switch's lines (first, last), 1-based). An arm can build an error card or fall back to the
    tile: every class it builds is that arm's. The `else` arm, an island, is [ISLAND]."""
    lines = text.split("\n")
    start = next((i for i, l in enumerate(lines) if re.search(r"\bwhen \(card\.type\) \{\s*$", l)
                  and any('"tile" ->' in x for x in lines[i:i + 80])), None)
    if start is None:
        raise SystemExit(f"affected: no `when (card.type)` card switch in {VIEW_FILE}")
    indent = len(lines[start]) - len(lines[start].lstrip())
    built, named, pending, current = {}, {}, [], []
    end = start
    for i in range(start + 1, len(lines)):
        line = lines[i]
        s = line.strip()
        if s.startswith("}") and len(line) - len(line.lstrip()) <= indent:
            end = i
            break
        if s.startswith("//"):
            continue
        code = _code(line)
        arm = re.match(r'^\s*((?:"[^"]+"\s*,\s*)*"[^"]+")\s*(,|->)', line)
        if arm:
            types = re.findall(r'"([^"]+)"', arm.group(1))
            if arm.group(2) == ",":
                pending += types
                continue
            current = pending + types
            pending = []
            code = _code(line.split("->", 1)[1])
        elif re.match(r"^\s*else\s*->", line):
            current = [ISLAND]
            code = _code(line.split("->", 1)[1])
        for name in re.findall(r"\b([A-Z]\w*)\s*\(", code):
            built.setdefault(name, set()).update(current)
        for name in re.findall(r"\b([A-Z]\w*)\b", code):
            named.setdefault(name, set()).update(current)
    return built, named, (start + 1, end + 1)


SHEET_MEMBER_RE = re.compile(r"^    (?:(?:private|internal|override|public|protected|inline)\s+)*fun\s+(?:<[^>]*>\s*)?(\w*(?:MoreInfo|Sheet)\w*)\s*\(")
MEMBER_RE = re.compile(r"^    (?:@\S+\s+)*(?:(?:private|internal|override|public|protected|inline|open|abstract|suspend|operator)\s+)*(?:fun|val|var|class|object|inner|data|enum|companion)\b")


def drawing_lines(lines, first, last, switch):
    """VitroView's lines [first, last] (1-based), without its card switch ([switch]) and the members that open a More
    Info sheet (a name with `MoreInfo` or `Sheet` in it): what VitroView runs to draw a view."""
    out, skip = [], False
    for i in range(first - 1, last):
        if switch[0] - 1 <= i <= switch[1] - 1:
            continue
        line = lines[i]
        if MEMBER_RE.match(line):
            skip = bool(SHEET_MEMBER_RE.match(line))
        if not skip:
            out.append(line)
    return out


def card_types(module_pairs, changed):
    """The card types the [changed] declarations reach, or None for everything, with why: (types, why).
    [module_pairs]: the module at the base and at the head (a declaration's users at either count).

    It climbs from each changed declaration to the declarations that name it. A card view the switch builds adds its
    card types, and its use by the switch is how those cards reach it; the climb goes on through its other users (a card
    that builds a tile). A declaration VitroView uses outside the switch, or that nothing names, draws everything:
    VitroView runs it for every card, or it's an entry point. A More Info declaration (NEVER_DRAWN) runs only once a tap
    opens a sheet, which the device run never does: the climb stops there."""
    view_path = VIEW_FILE
    roots, users, private, package, imports, texts = {}, {}, set(), {}, {}, {}
    outside = set()  # names VitroView's own code uses outside the switch
    built_outside = set()  # classes VitroView's own code builds outside the switch
    card_views = set()  # the classes the switch builds
    view_decl = None
    for m in module_pairs:
        private |= m.private
        package.update(m.package)
        for path, names in m.imports.items():
            imports.setdefault(path, set()).update(names)
        texts.update(m.files)
        for key, names in m.uses.items():
            for n in names:
                users.setdefault(n, set()).add(key)
        if view_path not in m.files:
            continue
        built, named, (a, b) = dispatch(m.files[view_path])
        lines = m.files[view_path].split("\n")
        for name, x, y, _ in m.decls[view_path]:
            if x <= a <= y:
                view_decl = name
                rest = _code("\n".join(drawing_lines(lines, x, y, (a, b))))
                outside |= set(IDENT_RE.findall(rest))
                built_outside |= set(re.findall(r"\b([A-Z]\w*)\s*\(", rest))
        # A class the switch builds is a card view of its arms' types. A name an arm uses otherwise (a helper object
        # deciding the arm) stands for those types only when VitroView uses it nowhere else.
        for k, v in built.items():
            roots.setdefault(k, set()).update(v)
            card_views.add(k)
        for k, v in named.items():
            if k not in built and k not in outside:
                roots.setdefault(k, set()).update(v)
    if view_decl is None:
        return None, "VitroView's card switch wasn't found"
    roots.setdefault("WebIslandCardView", set()).add(ISLAND)
    types, parent, queue = set(), {k: None for k in changed}, sorted(changed)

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
        if name in roots:
            types |= roots[name]
        who = {u for u in users.get(name, ()) if u != key and sees(u[0], key)}
        if not who:
            if key in private:
                continue  # private, and its file no longer names it: nothing runs it
            return None, f"{chain(key)}, and nothing in Vitro names `{name}`: an entry point"
        for u in sorted(who):
            if u[0] == view_path and u[1] == view_decl:
                if never_drawn(path):
                    continue  # VitroView opens a sheet with it: never on a device screen
                if name == "WebIslandCardView" or (name in card_views and name not in built_outside):
                    continue  # a card view the switch builds: its card types say who draws it
                if name not in outside:
                    continue  # named only in the switch (its arms' types count) or where a sheet opens
                return None, f"{chain(key)}, which Vitro's view uses outside its card switch"
            if never_drawn(u[0]) and not never_drawn(path):
                continue  # only a More Info sheet uses it from here
            if u[0] == ENGINE_FILE and never_drawn(path):
                continue  # the engine hands a sheet or Clarity its hooks: nothing drawn
            if u not in parent:
                parent[u] = key
                queue.append(u)
    return types, None


# ---------------------------------------------------------------------------------------------------------------- corpus

def load_cases(root):
    d = os.path.join(root, PARITY, "corpus")
    out = {}
    for f in sorted(os.listdir(d)):
        if f.endswith(".json"):
            with open(os.path.join(d, f), encoding="utf-8") as fh:
                out[f[:-5]] = json.load(fh)
    return out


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
    return not (case.get("more_info") or case.get("resources") or case.get("route") == "frontend"
                or case.get("compare") == "route")


def cases_for_types(cases, types):
    out = {}
    for cid, c in cases.items():
        hit = sorted(types & types_of(c))
        if ISLAND in types and in_islands(c):
            hit = hit + ["an island"]
        if hit:
            out[cid] = hit
    return out


# ---------------------------------------------------------------------------------------------------------------- git

def git(*args, root=ROOT):
    return subprocess.run(["git", "-C", root, *args], capture_output=True, text=True, check=True).stdout


def changed_files(base, head):
    """[(status, path, old path)] between the commits, renames split into a delete and an add."""
    out = []
    for line in git("diff", "--name-status", "--no-renames", base, head).splitlines():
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


def module_at(rev):
    files = {}
    listing = git("ls-tree", "-r", "--name-only", rev, "--", VITRO_SRC)
    for p in listing.splitlines():
        if p.endswith(".kt"):
            files[p] = git("show", f"{rev}:{p}")
    return Module(files)


# ---------------------------------------------------------------------------------------------------------------- choose

class Selection:
    def __init__(self):
        self.full = None        # why the whole corpus runs, or None
        self.affected = {}      # case -> [why]
        self.reasons = []       # what each change selected, for the summary
        self.smoke = list(SMOKE)

    def add(self, case, why):
        self.affected.setdefault(case, [])
        if why not in self.affected[case]:
            self.affected[case].append(why)

    def everything(self, why):
        if self.full is None:
            self.full = why


def choose(changes, cases, kotlin=None, device_known=None, native_options=None, full_label=False):
    """[changes]: [(status, path)]. [kotlin]: () -> (modules, {path: (old ranges, new ranges)}) for Vitro's Kotlin,
    read only when it changed. [device_known]: () -> the device-known.json keys that differ. [native_options]: () ->
    the card types whose native-options.json entry differs, or None when anything else in it does."""
    sel = Selection()
    if full_label:
        sel.everything("the pull request has the `device-full` label")
    paths = [p for _, p in changes]
    # Only what changes.py's vitro_parity rule matches can change the device run at all.
    relevant = [p for p in paths if ci_select([p])["vitro_parity"][0]]
    if not relevant:
        sel.reasons.append("nothing the device run draws changed")
    wide = DEVICE_WIDE + NOT_WIDE + HOST_ONLY
    kt = []
    for p in relevant:
        if matches(p, wide):
            sel.everything(f"`{p}`: every screen depends on it")
        elif p.startswith(VITRO_SRC) and p.endswith(".kt"):
            kt.append(p)
        elif p == NATIVE_OPTIONS:
            types = native_options() if native_options else None
            if types is None:
                sel.everything("`native-options.json`: the options every card shares changed")
                continue
            hit = cases_for_types(cases, set(types))
            sel.reasons.append(f"`native-options.json`: {', '.join(sorted(types)) or 'no card'}'s entries: {len(hit)} case(s)")
            for cid, ts in hit.items():
                sel.add(cid, "its native options changed (" + ", ".join(ts) + ")")
        elif p.startswith(ISLAND_RES + "/"):
            hit = cases_for_types(cases, {ISLAND})
            sel.reasons.append(f"`{p}`: the island page's, every island case ({len(hit)})")
            for cid in hit:
                sel.add(cid, "drawn in an island")
        elif p.startswith(PARITY + "/"):
            corpus_change(sel, p, cases, device_known)
        elif matches(p, ("tools/vitro-parity",)):
            sel.reasons.append(f"`{p}`: a host-only part of the harness (the smoke set checks it)")
        else:
            sel.reasons.append(f"`{p}`: the device run never reads it")
    if kt and sel.full is None:
        modules, ranges = kotlin()
        base, head = modules
        changed = set()
        for p in kt:
            old, new = ranges[p]
            changed |= base.at(p, old) | head.at(p, new)
        types, why = card_types(modules, changed)
        if types is None:
            sel.everything(why)
        else:
            names = ", ".join(sorted(f"`{n}`" for _, n in changed)) or "nothing"
            shown = ", ".join(sorted(t if t != ISLAND else "every island" for t in types)) or "no card type"
            hit = cases_for_types(cases, types)
            sel.reasons.append(f"Vitro's code: {names} reach {shown}: {len(hit)} case(s)")
            for cid, ts in hit.items():
                sel.add(cid, "draws " + ", ".join(ts))
    return sel


def corpus_change(sel, path, cases, device_known):
    rel = path[len(PARITY) + 1:]
    top = rel.split("/")[0]
    base = os.path.basename(rel)
    stem = base.split(".")[0]
    if rel.startswith("corpus/"):
        if stem in cases:
            sel.add(stem, "its case changed")
        sel.reasons.append(f"`{rel}`: its case" + ("" if stem in cases else " (removed)"))
    elif rel.startswith("refs/"):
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


def plan(sel, cases):
    """{mode: full|selected|skip, cases: [id], shards: [i], count, affected, smoke, affected_cases: [id], summary: [lines]}."""
    lines = ["### Device parity: which cases this pull request draws", ""]
    if sel.full:
        lines += [f"**The whole corpus, {FULL_SHARDS} shards:** {sel.full}.", ""]
        return {"mode": "full", "cases": [], "shards": list(range(FULL_SHARDS)), "count": FULL_SHARDS, "affected": 0, "smoke": 0,
                "affected_cases": [], "summary": lines + reason_lines(sel)}
    affected = {c: w for c, w in sel.affected.items() if c in cases and drawn(cases[c])}
    not_drawn = sorted(c for c in sel.affected if c in cases and not drawn(cases[c]))
    if not affected and not any(r for r in sel.reasons if "host-only" in r):
        lines += ["**Skipped:** nothing this pull request changes is drawn on the device.", ""]
        if not_drawn:
            lines += [f"{len(not_drawn)} affected case(s) the device run doesn't draw (a More Info case, a case with its own stylesheets, …): "
                  + ", ".join(not_drawn[:20]), ""]
        return {"mode": "skip", "cases": [], "shards": [], "count": 0, "affected": 0, "smoke": 0, "affected_cases": [],
                "summary": lines + reason_lines(sel)}
    smoke = [c for c in sel.smoke if c not in affected]
    ids = sorted(affected) + smoke
    n = max(1, min(FULL_SHARDS, math.ceil(len(ids) / CASES_PER_SHARD)))
    lines += [f"**{len(ids)} case(s) in {n} shard(s):** {len(affected)} this change can affect, {len(smoke)} from the "
              "smoke set (the device harness itself). Pushes to exp/vitro and main and the nightly draw the whole "
              f"corpus; the `device-full` label does it here.", ""]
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
    # affected_cases: the cases this change can affect, without the smoke set: where a stale device-known.json check
    # fails the run (DeviceParityReportTest, -PvitroDeviceAffected), since this change is what can have fixed it.
    return {"mode": "selected", "cases": ids, "shards": list(range(n)), "count": n, "affected": len(affected), "smoke": len(smoke),
            "affected_cases": sorted(affected), "summary": lines}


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
    a, b = load(base), load(head)
    if a is None or b is None:
        return None
    if any(a.get(k) != b.get(k) for k in set(a) | set(b) if k not in ("cards", "about")):
        return None
    ca, cb = a.get("cards", {}), b.get("cards", {})
    return {k for k in set(ca) | set(cb) if ca.get(k) != cb.get(k)}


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
    ap.add_argument("--base", required=True)
    ap.add_argument("--head", default="HEAD")
    ap.add_argument("--full-label", action="store_true", help="the PR has the device-full label: draw everything")
    ap.add_argument("--github-output")
    ap.add_argument("--summary")
    ap.add_argument("--cases-file")
    a = ap.parse_args(argv)
    cases = load_cases(ROOT)
    try:
        changes = changed_files(a.base, a.head)
    except subprocess.CalledProcessError as e:
        changes = None
        why = f"git couldn't compare {a.base} with {a.head} ({e.stderr.strip()[:200]})"

    def kotlin():
        kt = [p for _, p in changes if p.startswith(VITRO_SRC) and p.endswith(".kt")]
        return (module_at(a.base), module_at(a.head)), {p: hunks(a.base, a.head, p) for p in kt}

    if changes is None:
        sel = Selection()
        sel.everything(why)
    else:
        sel = choose(changes, cases, kotlin=kotlin, device_known=lambda: device_known_diff(a.base, a.head),
                     native_options=lambda: native_options_diff(a.base, a.head), full_label=a.full_label)
    p = plan(sel, cases)
    text = "\n".join(p["summary"]) + "\n"
    print(text)
    if a.summary:
        with open(a.summary, "a", encoding="utf-8") as fh:
            fh.write(text)
    if a.cases_file:
        with open(a.cases_file, "w", encoding="utf-8") as fh:
            fh.write("\n".join(p["cases"]) + ("\n" if p["cases"] else ""))
    if a.github_output:
        with open(a.github_output, "a", encoding="utf-8") as fh:
            fh.write(f"mode={p['mode']}\n")
            fh.write(f"shards={json.dumps(p['shards'])}\n")
            fh.write(f"count={p['count']}\n")
            fh.write(f"cases={','.join(p['cases'])}\n")
            fh.write(f"affected_cases={','.join(p['affected_cases'])}\n")
            fh.write(f"affected={p['affected']}\nsmoke={p['smoke']}\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())

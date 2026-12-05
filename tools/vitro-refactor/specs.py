#!/usr/bin/env python3
"""Writes Vitro's card specs from the per-type `when`s and sets they replace, copying each arm's text unchanged (#1417).

What it touches: reads the engine's main Kotlin. With --check it writes nothing and prints, per card type, the file its
spec goes to and the fields it gets. Without it, it appends one `internal object …Spec : CardSpec(…)` per card type to
the file of the view that type builds (two new files hold the specs of types with no card view of their own), adds the imports
those specs need, and fills CardSpecs' list. No git, no Gradle, no device, no network. It writes nothing unless every
table parsed and every check passed.

    python3 tools/vitro-refactor/specs.py --check
    python3 tools/vitro-refactor/specs.py [--root /some/checkout]

The plan is docs/research/vitro-card-registry-plan.md (section 2, step 2b). It reads these tables, each by its
anchor line, and takes each arm by its type literals in order, so the first arm that names a type wins, as in a `when`:
  - build:          VitroView's `} else when (card.type) {` (buildCardWithVars). The stacks', grid's and conditional's arms
                    stay in VitroView (their spec calls CardBuild's verticalStack() and the like); `else` is the island
  - masonry:        HaCardSize's `size()` arms (MasonrySize.Live) and `intSize()` arms (MasonrySize.Static)
  - grid:           HaGridSize's `minimums()` and `defaults()` arms
  - configError:    HaConfigErrors' `of(type, raw)` arms
  - optionCheck:    CardCompat's `checkOptions` arms
  - fullHeight, heavy, emptyWithoutEntity: HA_CARD_FULL_HEIGHT, VitroView's HEAVY_CARD_TYPES and isHeavyCard's
                    `entities` arm, and MUSHROOM_ENTITY_CARDS
An `in MUSHROOM_BASE_CARDS` arm becomes one shared lambda in MushroomShellCard.kt's MushroomBaseSizes that each member's
spec names, so the two Mushroom sets stay two (HaCardSize's leaves the cover card out on purpose). Each spec is an object,
not a top-level `val`: a `val` lives in its file's facade class, so the registry's first lookup would run every card
file's top-level initializers (some call Android, which the layouts' plain JVM tests don't have). Each arm's body is copied as text: a
block's statements become the lambda's, an expression becomes its body, and the comments above an arm go above its
field. The one edit to a body is a `return` in a configError arm, which returns from its lambda instead
(`return@configError`): the arm returned from `of()`, and that is the value the lambda gives back.
"""
import argparse
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
sys.path.insert(0, os.path.join(ROOT, "tools", "vitro-parity"))
from affected import decls_kinds, _code  # noqa: E402  one parser for every tool

ENGINE = "engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/"
CARDS = ENGINE + "cards/"
VIEW = ENGINE + "ui/VitroView.kt"
MODEL = ENGINE + "model/LovelaceModel.kt"
GRID = ENGINE + "ui/HaGridLayout.kt"
ERRORS = ENGINE + "model/HaConfigErrors.kt"
COMPAT = ENGINE + "compat/CardCompat.kt"
LAYOUTS = ENGINE + "ui/HaViewLayouts.kt"
SUPPORT = ENGINE + "compat/VitroSupport.kt"
SPECS = CARDS + "CardSpecs.kt"
SHELL = CARDS + "MushroomShellCard.kt"
STACKS = CARDS + "StackCards.kt"
MAP_CARD = CARDS + "MapCard.kt"
EMPTY = ENGINE + "ui/EmptyCardView.kt"

# HA's stacks, grid and conditional card: VitroView keeps building them (it owns their gaps and padding).
CONTAINERS = {"vertical-stack": "verticalStack()", "horizontal-stack": "horizontalStack()", "grid": "grid()",
              "conditional": "conditional()"}
# Where a type's spec goes when the view it builds doesn't say: no view of its own, or a view outside cards/.
FILE_OF = {t: STACKS for t in CONTAINERS}
FILE_OF.update({"map": MAP_CARD, "error": CARDS + "HaErrorCard.kt", "custom:mushroom-update-card": SHELL,
                "custom:mushroom-empty-card": EMPTY})
# The build switch's section headings: they describe the switch, which goes, not a card.
HEADINGS = {"// Layout containers", "// Tier 1: Built-in HA cards", "// Tier 2: Popular HACS Fast-Paths",
            "// Tier 3: Arbitrary unrecognized custom cards -> stripped Micro-Web Island"}
# Two specs would take one name: these keep their view's (CustomButtonCardView, LegacyWeatherCardView).
NAMES = {"custom:button-card": "CustomButtonCardSpec", "custom:weather-card": "LegacyWeatherCardSpec"}
# The shared Mushroom lambdas: (field, set's file, the lambda's name and its declared type).
SHARED = {
    "masonry": (MODEL, "MushroomBaseSizes.MASONRY", "MasonrySize"),
    "gridMinimums": (GRID, "MushroomBaseSizes.GRID_MINIMUMS", "HaGridSize.GridProbe.() -> HaGridSize"),
    "gridDefaults": (GRID, "MushroomBaseSizes.GRID_DEFAULTS", "HaGridSize.GridProbe.() -> HaGridSize"),
}
SHARED_HOLDER = "MushroomBaseSizes"
# Names a spec's code can use from outside the engine, which its file may not import yet.
EXTERNAL = {"JSONArray": "org.json", "JSONObject": "org.json"}
FIELDS = ("build", "masonry", "gridMinimums", "gridDefaults", "fullHeight", "heavy", "configError",
          "emptyWithoutEntity", "optionCheck")


class Refusal(Exception):
    pass


def indent_of(line):
    return len(line) - len(line.lstrip())


def depth_change(line):
    code = _code(line)
    return sum(code.count(c) for c in "({[") - sum(code.count(c) for c in ")}]")


def when_body(text, after, anchor, path):
    """The lines inside the `when` whose opening line matches [anchor], the first one after the line matching [after]."""
    lines = text.split("\n")
    start = next((i for i, l in enumerate(lines) if re.search(after, l)), None)
    if start is None:
        raise Refusal(f"{path}: no line matches {after!r}")
    open_at = next((i for i in range(start, len(lines)) if re.search(anchor, lines[i])), None)
    if open_at is None:
        raise Refusal(f"{path}: no `when` matches {anchor!r} after {after!r}")
    depth = 1
    for i in range(open_at + 1, len(lines)):
        d = depth_change(lines[i])
        if depth + d <= 0:
            return lines[open_at + 1:i]
        depth += d
    raise Refusal(f"{path}: the `when` at line {open_at + 1} never closes")


LABEL_RE = re.compile(r'"([^"]+)"|\bin\s+(\w+)|\b(ErrorCardView\.TYPE)\b|\b(else)\b')


def labels_of(text):
    out = []
    for m in LABEL_RE.finditer(text):
        if m.group(1):
            out.append(("type", m.group(1)))
        elif m.group(2):
            out.append(("set", m.group(2)))
        elif m.group(3):
            out.append(("type", "error"))
        else:
            out.append(("else", None))
    return out


def arms(body, path):
    """[(labels, comments, body lines, arm indent)]: each arm's labels, the comment lines above it, and its body (the
    text after `->` on its first line, then every line that continues it)."""
    first = next((l for l in body if l.strip() and not l.strip().startswith("//")), None)
    if first is None:
        raise Refusal(f"{path}: an empty `when`")
    at = indent_of(first)
    out, comments, pending, cur, depth = [], [], [], None, 0
    for line in body:
        s = line.strip()
        if cur is not None and (depth > 0 or (s and indent_of(line) > at) or (not s)):
            cur[2].append(line)
            depth += depth_change(line)
            continue
        if not s:
            continue
        if indent_of(line) != at:
            raise Refusal(f"{path}: a line out of place in a `when`: {line!r}")
        if s.startswith("//"):
            cur = None
            comments.append(s)
            continue
        if "->" not in _code(line):
            if not s.endswith(","):
                raise Refusal(f"{path}: an arm with no `->`: {line!r}")
            pending.append(s)
            cur = None
            continue
        head, rest = line.split("->", 1)
        labels = labels_of(" ".join(pending) + " " + head)
        if not labels:
            raise Refusal(f"{path}: an arm with no label: {line!r}")
        cur = (labels, comments, [rest.strip()], at)
        out.append(cur)
        comments, pending = [], []
        depth = depth_change(rest)
    for labels, _, lines, _ in out:
        while lines and not lines[-1].strip():
            lines.pop()
    return out


def set_literal(text, name, path):
    m = re.search(r"\b" + re.escape(name) + r"\s*(?::\s*Set<String>\s*)?=\s*setOf\(", text)
    if not m:
        raise Refusal(f"{path}: no `{name} = setOf(`")
    i, depth = m.end(), 1
    while depth:
        depth += {"(": 1, ")": -1}.get(text[i], 0)
        i += 1
    return re.findall(r'"([^"]+)"', _code_keep_strings(text[m.end():i - 1]))


def _code_keep_strings(text):
    return re.sub(r"//[^\n]*", " ", text)


def lambda_text(lines, at, receiverless=False, label=None):
    """A `when` arm's body as a lambda's text, indented for a spec's field (4 spaces), without the field's name."""
    first, rest = lines[0], lines[1:]
    head = f"{label}@" if label else ""
    if not first and rest:
        # The arm's body starts on the line below its label: that line's indent is the body's.
        first, rest, at = rest[0].strip(), rest[1:], indent_of(rest[0])
    if first == "{" and rest and rest[-1].strip() == "}" and indent_of(rest[-1]) == at:
        inner = rest[:-1]
        return head + "{\n" + "\n".join(shift(l, 4 - at) for l in inner) + "\n    }"
    if first.startswith("{") and not rest and first.endswith("}") and closes_at_end(first):
        return head + first
    if not rest:
        return head + "{ " + first + " }"
    return head + "{\n        " + first + "\n" + "\n".join(shift(l, 8 - at) for l in rest) + "\n    }"


def closes_at_end(text):
    code = _code(text)
    depth = 0
    for k, ch in enumerate(code):
        depth += ch == "{"
        depth -= ch == "}"
        if depth == 0:
            return k == len(code.rstrip()) - 1
    return False


def shift(line, by):
    if not line.strip():
        return ""
    if by >= 0:
        return " " * by + line
    if indent_of(line) < -by:
        raise Refusal(f"a line less indented than its arm: {line!r}")
    return line[-by:]


def val_name(t):
    if t in NAMES:
        return NAMES[t]
    n = "".join(w[:1].upper() + w[1:] for w in re.split(r"[^A-Za-z0-9]+", t.removeprefix("custom:")) if w)
    return (n if n.endswith("Card") else n + "Card") + "Spec"


def top_level_names(files):
    """{name: {package}} for every top-level declaration in the engine's main Kotlin."""
    out = {}
    for path, text in files.items():
        m = re.search(r"^package\s+([\w.]+)", text, re.M)
        pkg = m.group(1) if m else ""
        for name, *_ in decls_kinds(text):
            out.setdefault(name, set()).add(pkg)
    return out


class Specs:
    def __init__(self, root):
        self.root = root
        self.files = {}
        base = os.path.join(root, ENGINE)
        for d, _, names in os.walk(base):
            for n in names:
                if n.endswith(".kt"):
                    p = os.path.relpath(os.path.join(d, n), root)
                    with open(os.path.join(d, n), encoding="utf-8") as f:
                        self.files[p] = f.read()
        self.spec = {}      # type -> {field: (comments, text)}
        self.shared = {}    # lambda name -> (comments, declared type, text)
        self.target = {}    # type -> file

    def take(self, path, after, anchor, field, kind=None, label=None):
        """Each arm of one table into its types' [field], the first arm naming a type winning, as in a `when`."""
        for labels, comments, lines, at in arms(when_body(self.files[path], after, anchor, path), path):
            if labels[0][0] == "else":
                continue
            for k, value in labels:
                if k == "set":
                    owner, lname, decl = SHARED[field]
                    if lname in self.shared:
                        raise Refusal(f"two `in` arms for {field}")
                    text = lambda_text(lines, at, label=label)
                    self.shared[lname] = (comments, decl, f"MasonrySize.{kind} {text}" if kind else text)
                    for t in set_literal(self.files[owner], value, owner):
                        self.spec.setdefault(t, {}).setdefault(field, ([], lname))
                    continue
                fields = self.spec.setdefault(value, {})
                if field in fields:
                    continue  # an earlier arm named this type: `when` takes the first
                if field == "build" and value in CONTAINERS:
                    fields[field] = ([], "{ " + CONTAINERS[value] + " }")
                    continue
                kept = [c for c in comments if c not in HEADINGS] if field == "build" else comments
                body = lines
                if label and re.search(r"\breturn\b", _code("\n".join(lines))):
                    body = [re.sub(r"\breturn\b", f"return@{label}", l) for l in lines]
                    text = lambda_text(body, at, label=label)
                else:
                    text = lambda_text(body, at)
                fields[field] = (kept, f"MasonrySize.{kind} {text}" if kind else text)

    def read(self):
        v, m, g = VIEW, MODEL, GRID
        self.take(v, r"private fun buildCardWithVars\(", r"^\s*\} else when \(card\.type\) \{\s*$", "build")
        self.take(m, r"private fun size\(card: CardConfig", r"return when \(card\.type\) \{\s*$", "masonry", kind="Live")
        self.take(m, r"private fun intSize\(", r"return when \(card\.type\) \{\s*$", "masonry", kind="Static")
        self.take(g, r"fun minimums\(card: CardConfig", r"when \(card\.type\) \{\s*$", "gridMinimums")
        self.take(g, r"fun defaults\(card: CardConfig", r"return when \(card\.type\) \{\s*$", "gridDefaults")
        self.take(ERRORS, r"fun of\(type: String, raw: JSONObject\)", r"return when \(type\) \{\s*$", "configError",
                  label="configError")
        self.take(COMPAT, r"private fun checkOptions\(", r"^\s*when \(card\.type\) \{\s*$", "optionCheck")
        for t in set_literal(self.files[LAYOUTS], "HA_CARD_FULL_HEIGHT", LAYOUTS):
            self.spec.setdefault(t, {})["fullHeight"] = ([], "true")
        for t in set_literal(self.files[v], "HEAVY_CARD_TYPES", v):
            self.spec.setdefault(t, {})["heavy"] = ([], "{ true }")
        heavy = re.search(r'^\s*card\.type == "entities" -> (.*)$', self.files[v], re.M)
        if not heavy:
            raise Refusal("isHeavyCard's `entities` arm wasn't found")
        self.spec.setdefault("entities", {})["heavy"] = ([], "{ card -> " + heavy.group(1).strip() + " }")
        for t in set_literal(self.files[v], "MUSHROOM_ENTITY_CARDS", v):
            self.spec.setdefault(t, {})["emptyWithoutEntity"] = ([], "true")

    def place(self):
        classes = {}
        for path, text in self.files.items():
            for name, *_ in decls_kinds(text):
                classes.setdefault(name, path)
        for t, fields in self.spec.items():
            if t in FILE_OF:
                self.target[t] = FILE_OF[t]
                continue
            build = fields.get("build")
            if not build:
                raise Refusal(f"`{t}` is sized but never built, and FILE_OF doesn't place it")
            made = re.findall(r"\b([A-Z]\w*View)\s*\(", _code(build[1]))
            made = [c for c in made if c != "HaErrorCardView"] or made
            if not made or made[0] not in classes:
                raise Refusal(f"`{t}`: no card view in its build arm to place it by")
            self.target[t] = classes[made[0]]

    def check(self):
        support = self.files[SUPPORT]
        supported = set(set_literal(support, "CORE_CARD_TYPES", SUPPORT)) | set(set_literal(support, "HACS_CARD_TYPES", SUPPORT))
        built = {t for t, f in self.spec.items() if "build" in f}
        if built != supported:
            raise Refusal(f"built types and VitroSupport differ: only built {sorted(built - supported)}, "
                          f"only supported {sorted(supported - built)}")
        names = {}
        for t in self.spec:
            n = val_name(t)
            if n in names:
                raise Refusal(f"`{t}` and `{names[n]}` would both be {n}")
            names[n] = t
        taken = top_level_names(self.files)
        for n in list(names) + [SHARED_HOLDER]:
            if n in taken:
                raise Refusal(f"{n} is already a top-level name in the engine")

    def spec_text(self, t):
        out = [f"internal object {val_name(t)} : CardSpec(", f'    type = "{t}",']
        fields = self.spec[t]
        if "build" not in fields:
            out.append("    // Vitro never builds it: an island or HA's frontend draws it, and Vitro sizes it.")
            out.append("    build = null,")
        for f in FIELDS:
            if f not in fields:
                continue
            comments, text = fields[f]
            out += ["    " + c for c in comments]
            out.append(f"    {f} = {text},")
        out.append(")")
        return "\n".join(out)

    def shared_text(self):
        """The shared lambdas, in an object of their own (as each spec is), so a lookup reads them without running the
        file's other top-level initializers."""
        out = ["/** MushroomBaseCard's sizes, which each Mushroom base card's spec names (the masonry one leaves the cover card out, which answers 1). */",
               f"internal object {SHARED_HOLDER} {{"]
        for name in sorted(self.shared):
            comments, decl, text = self.shared[name]
            out += ["    " + c for c in comments]
            out.append(f"    val {name.split('.', 1)[1]}: {decl} = {text}")
        out.append("}")
        return "\n".join(out)

    def imports_for(self, path, text, new, taken):
        """The imports the [new] code needs in [path] (whose whole text is [text]): each capitalized name it uses that
        another package declares at top level, and the file neither declares nor imports."""
        own = re.search(r"^package\s+([\w.]+)", text, re.M).group(1)
        have = {i.split(".")[-1] for i in re.findall(r"^import\s+([\w.]+)", text, re.M)}
        out = []
        for name in sorted(set(re.findall(r"\b([A-Z]\w*)\b", _code(new)))):
            pkgs = taken.get(name) or ({EXTERNAL[name]} if name in EXTERNAL else None)
            if not pkgs or own in pkgs or name in have:
                continue
            if len(pkgs) > 1:
                raise Refusal(f"{path}: `{name}` is declared in {sorted(pkgs)}: import it by hand")
            out.append(f"import {next(iter(pkgs))}.{name}")
        return out

    def write_plan(self):
        """{path: new text} for every file the specs change."""
        taken = top_level_names(self.files)
        for t in self.spec:
            pkg = re.search(r"^package\s+([\w.]+)", self.files.get(self.target[t], "package dev.glassworks.engine.vitro.cards"), re.M)
            taken.setdefault(val_name(t), set()).add(pkg.group(1))
        taken.setdefault(SHARED_HOLDER, set()).add("dev.glassworks.engine.vitro.cards")
        by_file = {}
        for t in sorted(self.spec):
            by_file.setdefault(self.target[t], []).append(t)
        out, added = {}, {}
        header = self.files[CARDS + "CardSpec.kt"].split("package", 1)[0]
        new_files = {
            STACKS: "// HA's stacks, grid and conditional card: VitroView builds them (it owns their gaps and padding).",
            MAP_CARD: "// HA's map card: HA's frontend draws it, and Vitro sizes it in HA's layouts.",
        }
        for path, types in by_file.items():
            text = self.files.get(path)
            if text is None:
                text = header + "package dev.glassworks.engine.vitro.cards\n\n" + new_files[path] + "\n"
            blocks = []
            if path == SHELL:
                blocks.append(self.shared_text())
            if path == CARDS + "EntitiesCard.kt":
                const = re.search(r"\n((?:        /\*\*[^\n]*\n)?)        private const val HEAVY_ENTITY_ROWS = (\d+)\n",
                                  self.files[VIEW])
                if not const:
                    raise Refusal("VitroView's HEAVY_ENTITY_ROWS wasn't found")
                doc = const.group(1).replace("        ", "", 1).replace("([isHeavyCard])", "(its spec's `heavy`)")
                blocks.append(doc + f"private const val HEAVY_ENTITY_ROWS = {const.group(2)}")
            blocks += [self.spec_text(t) for t in types]
            added[path] = "\n\n".join(blocks)
            text = text.rstrip("\n") + "\n\n" + added[path] + "\n"
            out[path] = text
        all_names = sorted(val_name(t) for t in self.spec)
        specs = self.files[SPECS]
        listed = "listOf(\n" + "".join(f"        {n},\n" for n in all_names) + "    )"
        if "private val ALL: List<CardSpec> = listOf()" not in specs:
            raise Refusal("CardSpecs' list isn't empty")
        out[SPECS] = specs.replace("listOf()", listed, 1)
        added[SPECS] = listed
        for path, text in out.items():
            needed = self.imports_for(path, text, added[path], taken)
            if needed:
                lines = text.split("\n")
                last = max(i for i, l in enumerate(lines) if l.startswith("import ") or l.startswith("package "))
                gap = [""] if lines[last].startswith("package ") else []
                text = "\n".join(lines[:last + 1] + gap + needed + lines[last + 1:])
                out[path] = text
        return out


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--root", default=ROOT)
    ap.add_argument("--check", action="store_true", help="print the plan, write nothing")
    args = ap.parse_args(argv)
    s = Specs(args.root)
    try:
        s.read()
        s.place()
        s.check()
        plan = s.write_plan()
    except Refusal as e:
        print(f"specs: {e}", file=sys.stderr)
        return 1
    for t in sorted(s.spec):
        print(f"{t:44} {os.path.basename(s.target[t]):32} {', '.join(f for f in FIELDS if f in s.spec[t])}")
    print(f"{len(s.spec)} specs ({sum('build' in f for f in s.spec.values())} built), "
          f"{len(s.shared)} shared lambdas, {len(plan)} files")
    if args.check:
        return 0
    for path, text in plan.items():
        with open(os.path.join(args.root, path), "w", encoding="utf-8") as f:
            f.write(text)
    return 0


if __name__ == "__main__":
    sys.exit(main())

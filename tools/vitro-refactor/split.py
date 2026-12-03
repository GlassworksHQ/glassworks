#!/usr/bin/env python3
"""Splits Vitro's phase-named card files into one file per card, by moving whole top-level declarations (#1417).

What it touches: reads the Kotlin sources the move map names and the rest of the engine's main Kotlin (to check names).
With --check it writes nothing and prints the plan. Without it, it writes the new files, rewrites or deletes the source
files, and writes nothing else: no git, no Gradle, no device, no network. It writes only when every file it was asked
to split planned cleanly, so a refusal leaves the tree as it was.

    python3 tools/vitro-refactor/split.py --check                      # plan every file in the map, write nothing
    python3 tools/vitro-refactor/split.py --check --step 1f            # one step-1 commit's sources
    python3 tools/vitro-refactor/split.py HacsFastPathCards.kt         # split one file (a path, or a name in the map)
    python3 tools/vitro-refactor/split.py --root /some/checkout --step 1a

The plan is docs/research/vitro-card-registry-plan.md (section 3), and the map is move-map.json next to this file. For
each source file, it:
  - finds the top-level declarations with tools/vitro-parity/affected.py's parser (decls_kinds), so a declaration is
    exactly the lines affected.py gives it: its KDoc, its annotations and the blank lines after it;
  - refuses when a declaration in the file isn't in the map, or the map names one the file doesn't have;
  - moves each declaration's exact lines to its target, in source order. A new file gets the source's licence header
    (everything before `package`), its package line and its imports, the ones the moved code doesn't name pruned; an
    operator or delegate import (plus, getValue, …) is never pruned, because code uses it without spelling it. The
    file-level prose after the imports isn't copied (the plan's rule 5), and --check lists it. A target that exists
    already gets the declarations appended and the imports it lacks, and the two licence headers must match;
  - applies `visibility: internal` (the declaration's `private` becomes `internal`) and `rename` (the declaration and
    every `name(` or `::name` call in the source's code). It refuses a widening or a rename whose name another file of
    the module declares at top level, a rename that also matches a member or local `fun name(`, and a rename that would
    touch a comment or a string;
  - refuses when a declaration that stays private is used by one that moves to another file (it wouldn't compile);
  - keeps the declarations whose target is the source's own name in the source file, and deletes the source when none
    stays. A source that moves whole to one new file is written byte for byte (a rename git follows).
Several sources run in the map's order on one in-memory tree, so --check over the whole map sees what the earlier steps
created (CardText.kt grows over five steps).
"""
import argparse
import bisect
import json
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
sys.path.insert(0, os.path.join(ROOT, "tools", "vitro-parity"))
from affected import decls_kinds, _code, DECL_RE, LEAD_RE  # noqa: E402  one parser for both tools

MAP = os.path.join(HERE, "move-map.json")
MAIN_JAVA = "/src/main/java/"

# Imports code uses without spelling their name: operator functions and property delegates (plan, section 3.1 rule 5).
OPERATOR_NAMES = {
    "plus", "minus", "times", "div", "rem", "mod", "rangeTo", "rangeUntil", "unaryPlus", "unaryMinus", "not", "inc",
    "dec", "plusAssign", "minusAssign", "timesAssign", "divAssign", "remAssign", "modAssign", "get", "set", "contains",
    "invoke", "compareTo", "equals", "iterator", "next", "hasNext", "getValue", "setValue", "provideDelegate",
}
COMPONENT_RE = re.compile(r"^component\d+$")
IMPORT_RE = re.compile(r"^import\s+([\w.`]+)(?:\s+as\s+(\w+))?\s*;?\s*$")


class Refusal(Exception):
    pass


class Tree:
    """The files under a root, with this run's writes held in memory until [flush]."""

    def __init__(self, root):
        self.root = root
        self.overlay = {}  # rel path -> text, or None for a deletion

    def exists(self, rel):
        if rel in self.overlay:
            return self.overlay[rel] is not None
        return os.path.isfile(os.path.join(self.root, rel))

    def read(self, rel):
        if rel in self.overlay:
            if self.overlay[rel] is None:
                raise FileNotFoundError(rel)
            return self.overlay[rel]
        with open(os.path.join(self.root, rel), encoding="utf-8", newline="") as fh:
            return fh.read()

    def write(self, rel, text):
        self.overlay[rel] = text

    def delete(self, rel):
        self.overlay[rel] = None

    def kotlin_files(self, folder):
        out = set()
        base = os.path.join(self.root, folder)
        for d, _, fs in os.walk(base):
            for f in fs:
                if f.endswith(".kt"):
                    out.add(os.path.relpath(os.path.join(d, f), self.root).replace(os.sep, "/"))
        for rel, text in self.overlay.items():
            if rel.startswith(folder.rstrip("/") + "/") and rel.endswith(".kt"):
                (out.add if text is not None else out.discard)(rel)
        return sorted(out)

    def flush(self):
        for rel, text in self.overlay.items():
            path = os.path.join(self.root, rel)
            if text is None:
                if os.path.exists(path):
                    os.remove(path)
            else:
                os.makedirs(os.path.dirname(path), exist_ok=True)
                with open(path, "w", encoding="utf-8", newline="") as fh:
                    fh.write(text)


def load_map(path):
    with open(path, encoding="utf-8") as fh:
        data = json.load(fh)
    steps = data.get("_steps", {})
    files = {k: v for k, v in data.items() if not k.startswith("_")}
    return files, steps


def module_folder(rel):
    i = rel.find(MAIN_JAVA)
    if i < 0:
        raise Refusal(f"{rel}: not under a module's src/main/java")
    return rel[:i + len(MAIN_JAVA)]


# ------------------------------------------------------------------------------------------------------------ the parts

def split_header(header_lines):
    """The header's licence block (everything before `package`), package line, imports and the rest (file-level prose)."""
    licence, package, imports, prose = [], None, [], []
    for i, line in enumerate(header_lines):
        if package is None and line.startswith("package "):
            package = line
            licence = header_lines[:i]
        elif package is None:
            continue
        elif line.startswith("import "):
            imports.append(line)
        elif line.strip():
            prose.append(line)
    if package is None:
        licence = list(header_lines)
    while licence and not licence[-1].strip():
        licence = licence[:-1]
    return licence, package, imports, prose


def import_name(line):
    m = IMPORT_RE.match(line)
    if not m:
        return None
    return (m.group(2) or m.group(1).split(".")[-1]).strip("`")


def needed_imports(imports, body):
    """The imports [body] names (anywhere: KDoc links count), with operator and delegate imports always kept."""
    names = set(re.findall(r"\b\w+\b", body))
    out = []
    for line in imports:
        n = import_name(line)
        if n is None or n in OPERATOR_NAMES or COMPONENT_RE.match(n) or n in names:
            out.append(line)
    return out


def strip_trailing_blank(lines):
    lines = list(lines)
    while lines and not lines[-1].strip():
        lines.pop()
    return lines


def join_chunks(chunks):
    """Declarations in source order: neighbors in the source keep their spacing, others are one blank line apart."""
    out = []
    prev_end = None
    for first, last, lines in chunks:
        if out and prev_end is not None and first == prev_end + 1:
            out.extend(lines)
        else:
            out = strip_trailing_blank(out)
            if out:
                out.append("")
            out.extend(lines)
        prev_end = last
    return strip_trailing_blank(out)


def decl_line_index(lines, name):
    """The index in [lines] of the declaration line itself (after its KDoc and annotations)."""
    for i, line in enumerate(lines):
        if not line or line[0].isspace() or LEAD_RE.match(line) or line.startswith(" *"):
            continue
        if DECL_RE.match(line):
            return i
    raise Refusal(f"{name}: can't find its declaration line")


def widen(lines, name):
    i = decl_line_index(lines, name)
    m = DECL_RE.match(lines[i])
    mods = lines[i][:m.start(1)]
    if not re.search(r"\bprivate\b", mods):
        raise Refusal(f"{name}: `visibility: internal`, but it isn't private")
    lines = list(lines)
    lines[i] = re.sub(r"\bprivate\b", "internal", mods, count=1) + lines[i][m.start(1):]
    return lines


def call_re(name):
    """A call or reference of a top-level function [name]: `name(`, `name<…>(`, `::name`, not `x.name(`."""
    n = re.escape(name)
    return re.compile(r"(?<![\w.$])" + n + r"(?=\s*[(<])|(?<=::)" + n + r"\b")


def is_extension(lines, name):
    i = decl_line_index(lines, name)
    return re.search(r"\b(?:fun|val|var)\s+(?:<[^>]*>\s*)?[\w.<>?, *]*\.`?" + re.escape(name) + r"`?\b", lines[i]) is not None


def use_re(name, kind, extension):
    n = re.escape(name)
    if extension:
        return re.compile(r"\b" + n + r"\b")
    if kind == "fun":
        return call_re(name)
    if kind in ("val", "var"):
        return re.compile(r"(?<![\w.$])" + n + r"\b")
    return re.compile(r"(?<![\w$])" + n + r"\b")  # a class, object, interface or typealias


# -------------------------------------------------------------------------------------------------------------- planning

class FilePlan:
    def __init__(self, src):
        self.src = src
        self.targets = {}     # rel -> {"new": bool, "decls": [(name, first, last)], "imports_pruned": n}
        self.widened = []
        self.renamed = []
        self.kept = []
        self.deleted = False
        self.whole = None     # rel of a byte-for-byte move
        self.prose = []
        self.count = 0
        self.overloads = {}


def plan_file(tree, src, entries):
    """Plans one source file and applies it to [tree]. Raises Refusal with every problem found."""
    problems = []
    if not tree.exists(src):
        raise Refusal(f"{src}: no such file")
    text = tree.read(src)
    if "\r\n" in text:
        raise Refusal(f"{src}: CRLF line endings; the repo's sources are LF")
    lines = text.split("\n")
    ds = decls_kinds(text)
    if not ds:
        raise Refusal(f"{src}: no top-level declarations")
    folder = os.path.dirname(src)
    module = module_folder(src)
    p = FilePlan(src)
    header = lines[:ds[0][1] - 1]
    licence, package, imports, prose = split_header(header)
    if package is None:
        problems.append(f"{src}: no package line in its header")
    p.prose = prose

    # The map against the file.
    by_name = {}
    for e in entries:
        n = e.get("decl")
        if not n or not e.get("to"):
            problems.append(f"{src}: a map entry without decl or to: {e}")
            continue
        if n in by_name:
            problems.append(f"{src}: the map lists {n} twice")
        if set(e) - {"decl", "to", "visibility", "rename"}:
            problems.append(f"{src}: {n}: unknown keys {sorted(set(e) - {'decl', 'to', 'visibility', 'rename'})}")
        if e.get("visibility") not in (None, "internal"):
            problems.append(f"{src}: {n}: visibility can only be \"internal\"")
        if "/" in e["to"] or not e["to"].endswith(".kt"):
            problems.append(f"{src}: {n}: `to` must be a .kt file name in the same folder: {e['to']}")
        by_name[n] = e
    in_file = {}
    for name, a, b, private, kind in ds:
        in_file.setdefault(name, []).append((a, b, private, kind))
    for name in in_file:
        if name not in by_name:
            problems.append(f"{src}: {name} (line {in_file[name][0][0]}) isn't in the move map")
    for name in by_name:
        if name not in in_file:
            problems.append(f"{src}: the move map names {name}, which the file doesn't declare")
    if problems:
        raise Refusal("\n".join(problems))
    p.overloads = {n: len(v) for n, v in in_file.items() if len(v) > 1}

    # Names the rest of the module declares at top level, for widenings and renames.
    others = {}
    star = []
    for rel in tree.kotlin_files(module):
        if rel == src:
            continue
        t = tree.read(rel)
        if re.search(r"^import\s+[\w.]+\.\*\s*$", t, re.M):
            star.append(rel)
        for name, *_ in decls_kinds(t):
            others.setdefault(name, set()).add(rel)

    renames = {n: e["rename"] for n, e in by_name.items() if e.get("rename")}
    for n, e in by_name.items():
        if e.get("visibility") == "internal":
            if not all(d[2] for d in in_file[n]):
                problems.append(f"{src}: {n}: `visibility: internal`, but it isn't private")
            shown = renames.get(n, n)
            if shown in others:
                problems.append(f"{src}: {n}: widening it would share the name {shown} with {', '.join(sorted(others[shown]))}")
            if star:
                problems.append(f"{src}: {n}: the module has star imports ({', '.join(star[:3])}), so a widened name can take over a call")
            p.widened.append(n)
    for old, new in renames.items():
        if not re.match(r"^[A-Za-z_]\w*$", new):
            problems.append(f"{src}: {old}: rename to an invalid name {new!r}")
        if new in others or new in in_file:
            problems.append(f"{src}: {old}: the new name {new} is taken ({', '.join(sorted(others.get(new, {src})))})")
        if in_file[old][0][3] != "fun":
            problems.append(f"{src}: {old}: only a function can be renamed")
        defs = len(re.findall(r"\bfun\s+(?:<[^>]*>\s*)?(?:[\w.<>?]+\.)?" + re.escape(old) + r"\s*\(", _code(text)))
        if defs != len(in_file[old]):
            problems.append(f"{src}: {old}: another `fun {old}(` (a member or a local) is in the file, so a rename by name isn't safe")
        raw = len(call_re(old).findall(text))
        code = len(call_re(old).findall(_code(text)))
        if raw != code:
            problems.append(f"{src}: {old}: `{old}(` appears in a comment or a string ({raw - code} time(s)); rename those by hand first")
        p.renamed.append((old, new, code))

    # Where each declaration goes, and the chunks.
    target_of = {}
    for name, a, b, private, kind in ds:
        t = by_name[name]["to"]
        target_of[(name, a)] = os.path.join(folder, t).replace(os.sep, "/") if folder else t

    # A declaration that stays private must stay with every declaration that uses it.
    for name, a, b, private, kind in ds:
        if not private or by_name[name].get("visibility") == "internal":
            continue
        rx = use_re(name, kind, is_extension(lines[a - 1:b], name))
        here = target_of[(name, a)]
        for n2, a2, b2, _, _ in ds:
            if (n2, a2) == (name, a) or target_of[(n2, a2)] == here:
                continue
            if rx.search(_code("\n".join(lines[a2 - 1:b2]))):
                problems.append(f"{src}: {name} stays private in {os.path.basename(here)}, but {n2} uses it and moves to "
                                f"{os.path.basename(target_of[(n2, a2)])}")
    if problems:
        raise Refusal("\n".join(problems))

    def chunk(name, a, b):
        cl = lines[a - 1:b]
        if by_name[name].get("visibility") == "internal":
            cl = widen(cl, name)
        if renames:
            joined = "\n".join(cl)
            for old, new in renames.items():
                joined = call_re(old).sub(new, joined)
            cl = joined.split("\n")
        return (a, b, cl)

    groups = {}
    for name, a, b, private, kind in ds:
        groups.setdefault(target_of[(name, a)], []).append((name, a, b))
    p.count = len(ds)

    # A whole file to one new file: byte for byte, a rename git follows. (Into a file that exists, it appends below.)
    if len(groups) == 1 and not renames and not p.widened:
        (dest,) = groups
        if dest != src and not tree.exists(dest):
            tree.write(dest, text)
            tree.delete(src)
            p.whole = dest
            p.deleted = True
            p.targets[dest] = {"new": True, "decls": [(n, a, b) for n, a, b in groups[dest]], "imports_pruned": 0}
            return p

    for dest, members in groups.items():
        chunks = [chunk(n, a, b) for n, a, b in members]
        body = join_chunks(chunks)
        body_text = "\n".join(body)
        names = [n for n, _, _ in members]
        if dest == src:
            kept_imports = needed_imports(imports, body_text)
            new_header = rebuild_header(header, kept_imports)
            tree.write(src, "\n".join(new_header + [""] + body) + "\n")
            p.kept = names
            p.targets[dest] = {"new": False, "decls": members, "imports_pruned": len(imports) - len(kept_imports)}
            continue
        if tree.exists(dest):
            existing = tree.read(dest)
            merged, added, problem = append_to(existing, licence, package, needed_imports(imports, body_text), body, names)
            if problem:
                problems.append(f"{src} -> {os.path.basename(dest)}: {problem}")
                continue
            tree.write(dest, merged)
            p.targets[dest] = {"new": False, "decls": members, "imports_added": added}
        else:
            kept = needed_imports(imports, body_text)
            out = []
            if licence:
                out += licence + [""]
            out += [package, ""]
            if kept:
                out += kept + [""]
            out += body
            tree.write(dest, "\n".join(out) + "\n")
            p.targets[dest] = {"new": True, "decls": members, "imports_pruned": len(imports) - len(kept)}
    if problems:
        raise Refusal("\n".join(problems))
    if src not in groups:
        tree.delete(src)
        p.deleted = True
    return p


def rebuild_header(header, kept_imports):
    """[header] with only [kept_imports] among its imports, and the blank lines a dropped import block leaves folded."""
    keep = set(kept_imports)
    out = [line for line in header if not line.startswith("import ") or line in keep]
    folded = []
    for line in out:
        if not line.strip() and folded and not folded[-1].strip():
            continue
        folded.append(line)
    return strip_trailing_blank(folded)


def append_to(existing, licence, package, imports, body, names):
    """[existing] with [body] appended and the [imports] it lacks added: (text, how many imports added, problem)."""
    lines = existing.split("\n")
    ds = decls_kinds(existing)
    if not ds:
        return None, 0, "the target has no declarations to append after"
    header = lines[:ds[0][1] - 1]
    t_licence, t_package, t_imports, _ = split_header(header)
    if t_package != package:
        return None, 0, f"package differs ({t_package!r} vs {package!r})"
    if t_licence != licence:
        return None, 0, "the target's licence header differs from the source's; it would lose the source's attribution"
    have = {d[0] for d in ds}
    clash = [n for n in names if n in have]
    if clash:
        return None, 0, f"the target already declares {', '.join(clash)}"
    new = [i for i in imports if i not in set(t_imports)]
    rest = lines[ds[0][1] - 1:]
    header = list(header)
    for imp in new:
        idx = [i for i, line in enumerate(header) if line.startswith("import ")]
        if idx:
            block = [header[i] for i in idx]
            pos = bisect.bisect_left(block, imp)
            at = idx[pos] if pos < len(idx) else idx[-1] + 1
            header.insert(at, imp)
        else:
            at = header.index(package) + 1
            header[at:at] = ["", imp]
    header = strip_trailing_blank(header)
    rest = strip_trailing_blank(rest)
    return "\n".join(header + [""] + rest + [""] + body) + "\n", len(new), None


# ------------------------------------------------------------------------------------------------------------------ main

def resolve(files, arg):
    if arg in files:
        return arg
    hits = [k for k in files if k.endswith("/" + arg) or os.path.basename(k) == arg]
    if len(hits) != 1:
        raise SystemExit(f"split.py: {arg} names {'no' if not hits else 'more than one'} source in the move map")
    return hits[0]


def report(p, out):
    rel = lambda x: os.path.basename(x)  # noqa: E731
    end = "deleted" if p.deleted else "kept"
    out.write(f"{p.src}: {p.count} declarations -> {len([t for t in p.targets if t != p.src])} file(s); the source is {end}\n")
    if p.whole:
        out.write(f"  moved whole, byte for byte, to {rel(p.whole)}\n")
    for t, info in p.targets.items():
        state = "kept" if t == p.src else ("new" if info["new"] else "appended")
        ranges = ", ".join(f"{n} {a}-{b}" for n, a, b in info["decls"])
        extra = ""
        if "imports_pruned" in info and info["imports_pruned"]:
            extra = f" [{info['imports_pruned']} import(s) pruned]"
        if info.get("imports_added"):
            extra = f" [{info['imports_added']} import(s) added]"
        out.write(f"  {rel(t)} ({state}): {ranges}{extra}\n")
    if p.widened:
        out.write(f"  private -> internal: {', '.join(p.widened)}\n")
    for old, new, n in p.renamed:
        out.write(f"  renamed {old} -> {new} ({n} site(s), the declaration included)\n")
    if p.overloads:
        out.write(f"  overloads moved together: {', '.join(f'{k} x{v}' for k, v in p.overloads.items())}\n")
    if p.prose and not p.whole and p.targets and any(t != p.src for t in p.targets):
        out.write(f"  file-level prose not copied to the new files ({len(p.prose)} line(s)): {p.prose[0].strip()[:90]}\n")


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("files", nargs="*", help="source files to split (paths in the map, or file names); default: the whole map")
    ap.add_argument("--map", default=MAP)
    ap.add_argument("--root", default=ROOT, help="the checkout to split (default: this one)")
    ap.add_argument("--step", action="append", default=[], help="a step of the map's _steps (1a, …); repeatable")
    ap.add_argument("--check", action="store_true", help="print the plan and write nothing")
    args = ap.parse_args(argv)
    files, steps = load_map(args.map)
    chosen = [resolve(files, f) for f in args.files]
    for s in args.step:
        if s not in steps:
            raise SystemExit(f"split.py: no step {s} in the map ({', '.join(steps)})")
        chosen += steps[s]
    if not chosen:
        chosen = list(files)
    tree = Tree(args.root)
    refusals, plans = [], []
    for src in chosen:
        try:
            plans.append(plan_file(tree, src, files[src]))
        except Refusal as e:
            refusals.append(str(e))
    out = sys.stdout
    for p in plans:
        report(p, out)
    total = sum(p.count for p in plans)
    new = sorted({t for p in plans for t, i in p.targets.items() if i["new"]})
    out.write(f"\n{len(plans)} of {len(chosen)} source file(s) planned: {total} declarations, {len(new)} new file(s), "
              f"{sum(len(p.widened) for p in plans)} widened, {sum(len(p.renamed) for p in plans)} renamed.\n")
    if refusals:
        out.write(f"\nRefused ({len(refusals)} file(s)); nothing written:\n")
        for r in refusals:
            for line in r.split("\n"):
                out.write(f"  {line}\n")
        return 1
    if args.check:
        out.write("--check: nothing written.\n")
        return 0
    tree.flush()
    out.write(f"Written under {args.root}.\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())

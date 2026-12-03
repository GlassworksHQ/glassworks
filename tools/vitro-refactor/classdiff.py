#!/usr/bin/env python3
"""Whether two compiled trees of Vitro differ in anything but which file each declaration sits in (#1417's proof).

What it touches: reads two folders of .class files and runs the JDK's `javap` on them; writes nothing (it prints). It
compiles nothing: build each tree with Gradle first. No git, no device, no network.

    python3 tools/vitro-refactor/classdiff.py BEFORE_CLASSES AFTER_CLASSES [--map tools/vitro-refactor/move-map.json]
        [--rename GraphAndClimateCards.label=graphLabel] [--widen textView] [--javap /path/to/javap] [--max-lines 40]

The class folders are what `:engine-vitro:compileDebugKotlin` leaves in
engines/engine-vitro/build/intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes (copy the first one away
before building the second). Exit status: 0 when the trees are the same after normalizing, 1 when they differ.

Kotlin compiles a pure move of top-level declarations to the same bytecode, apart from these, which it normalizes away:
  - `Compiled from "X.kt"` (SourceFile), line numbers and @kotlin.Metadata (javap -c -p prints no line numbers or
    annotations; they're dropped if they appear);
  - file facades: `XKt`, the class of file X.kt's top-level functions and properties, becomes `$FACADE` everywhere, and
    so does the prefix of a class it owns (`XKt$foo$1`). Facade members, their anonymous classes and their static
    initializers are compared as one pooled multiset, since a split shares them out between files;
  - synthetic accessors: `access$name` (a class calling a private top-level function of its file) becomes `name`, and
    the accessor methods are dropped;
  - constant pool indexes (`#12`), and bytecode offsets: each instruction is numbered by its index instead, and branch
    targets, switch tables and exception tables follow, so a constant pool that grew can't shift them (`ldc_w` reads
    as `ldc` for the same reason);
  - the move map's renames (applied to the BEFORE tree, inside the source's own facade only, so a call that ends up on
    the other `label` still shows) and widenings (a private member that became internal: its `private`, or the
    package-private of its `$default`, reads as `public`).
Classes are compared one to one by name. Every difference is printed: a class only one side has, a member only one
side has, and the first lines of a member whose code differs.
"""
import argparse
import collections
import difflib
import json
import os
import re
import shutil
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
BATCH = 150  # classes per javap run

FACADE = "$FACADE"
REF_RE = re.compile(r"// (Method|InterfaceMethod|Field) ([^\s:]+):")
# An instruction: offset, then an opcode, which starts with a letter (a switch table's `12345: 224` isn't one).
INSN_RE = re.compile(r"^(\s*)(\d+): ([a-z_][a-z0-9_]*)(.*)$")
# The parameter checks Kotlin puts at the top of a non-private function: `aload_0; ldc "name"; invokestatic
# Intrinsics.checkNotNullParameter`, one per non-null reference parameter. A private function has none.
NULL_CHECK = (re.compile(r"^\s*\d+: aload(?:_\d+|\s+\d+)\s*$"),
              re.compile(r"^\s*\d+: ldc(?:_w)?\s+#\d+\s+// String "),
              re.compile(r"^\s*\d+: invokestatic\s+#\d+\s+// Method kotlin/jvm/internal/Intrinsics\.checkNotNullParameter:"))
BRANCH_OPS = {"ifeq", "ifne", "iflt", "ifge", "ifgt", "ifle", "if_icmpeq", "if_icmpne", "if_icmplt", "if_icmpge",
              "if_icmpgt", "if_icmple", "if_acmpeq", "if_acmpne", "goto", "goto_w", "jsr", "jsr_w", "ifnull", "ifnonnull"}
CP_RE = re.compile(r"#\d+(?:,\s*\d+)?(?=[\s:]|$)")


# --------------------------------------------------------------------------------------------------------------- parsing

class ClassDump:
    def __init__(self, name, source, header, members):
        self.name = name          # binary name with dots: dev.glassworks.engine.vitro.cards.TileCardView$Foo
        self.source = source      # "TileCard.kt" or None
        self.header = header      # the `public final class …` line
        self.members = members    # [(declaration line, [body lines])]

    @property
    def internal(self):
        return self.name.replace(".", "/")

    @property
    def simple(self):
        return self.name.rsplit(".", 1)[-1]


CLASS_HEAD_RE = re.compile(r"^(?:[\w$]+\s+)*(?:class|interface|enum|@interface)\s+([\w.$]+)")


def parse_javap(text):
    """javap -c -p output of one or more classes -> [ClassDump]."""
    out = []
    source, header, name, members, cur = None, None, None, [], None
    for line in text.split("\n"):
        if line.startswith("Compiled from "):
            source = line[len("Compiled from "):].strip().strip('"')
            continue
        if header is None:
            m = CLASS_HEAD_RE.match(line)
            if m:
                header, name, members, cur = line, m.group(1), [], None
            continue
        if line == "}":
            out.append(ClassDump(name, source, header, members))
            source, header, name, members, cur = None, None, None, [], None
            continue
        if not line.strip():
            continue
        if line.startswith("  ") and not line.startswith("   "):
            cur = (line.strip(), [])
            members.append(cur)
        elif cur is not None:
            cur[1].append(line)
    return out


def javap_tree(folder, javap):
    """Every class under [folder], parsed."""
    files = []
    for d, _, fs in os.walk(folder):
        for f in fs:
            if f.endswith(".class"):
                files.append(os.path.join(d, f))
    files.sort()
    out = []
    for i in range(0, len(files), BATCH):
        part = files[i:i + BATCH]
        r = subprocess.run([javap, "-c", "-p", "-constants"] + part, capture_output=True, text=True, encoding="utf-8")
        if r.returncode != 0:
            raise SystemExit(f"classdiff.py: javap failed on {part[0]}…: {r.stderr.strip()[:500]}")
        got = parse_javap(r.stdout)
        if len(got) != len(part):
            raise SystemExit(f"classdiff.py: javap printed {len(got)} classes for {len(part)} files from {part[0]}")
        out.extend(got)
    return out


# ------------------------------------------------------------------------------------------------------- normalizing

def facades(classes):
    """The binary names of the file facades among [classes]: `XKt` compiled from X.kt, not nested."""
    out = set()
    for c in classes:
        if c.source and c.source.endswith(".kt") and "$" not in c.simple and c.simple == c.source[:-3] + "Kt":
            out.add(c.name)
    return out


def qualify_refs(c):
    """javap leaves a reference to the class's own member unqualified (`// Method foo:()V`): give it its owner."""
    def fix(m):
        target = m.group(2)
        if "." in target:
            return m.group(0)
        return f"// {m.group(1)} {c.internal}.{target}:"
    c.members = [(d, [REF_RE.sub(fix, line) for line in body]) for d, body in c.members]


def member_name(decl):
    """A member's name from its javap declaration line; `static {}` is "<clinit>"."""
    if decl.startswith("static {}"):
        return "<clinit>"
    head = decl.split(" = ", 1)[0]  # a constant's value (javap -constants) can hold anything
    m = re.search(r"([\w$<>]+)\(", head)
    if m:
        return m.group(1)
    m = re.search(r"([\w$]+);?$", head)
    return m.group(1) if m else decl


def rename_member(name, old, new):
    """`old`, `old$default`, `old$lambda$0`, `access$old` -> the same with [new]."""
    m = re.match(r"^(access\$)?" + re.escape(old) + r"((?:\$[\w$]*)?)$", name)
    return (m.group(1) or "") + new + m.group(2) if m else None


def apply_renames(classes, renames):
    """[renames]: {facade binary name: {old: new}}, applied to that facade's members, its own classes, and every
    reference to them."""
    for facade, table in renames.items():
        internal = facade.replace(".", "/")
        for old, new in table.items():
            ref_rx = re.compile(re.escape(internal) + r"\.((?:access\$)?)" + re.escape(old) + r"(?=[$:])")
            cls_rx = re.compile(re.escape(internal) + r"\$" + re.escape(old) + r"(?=\$)")
            dot_cls_rx = re.compile(re.escape(facade) + r"\$" + re.escape(old) + r"(?=\$)")
            for c in classes:
                c.name = dot_cls_rx.sub(facade + "$" + new, c.name)
                c.header = dot_cls_rx.sub(facade + "$" + new, c.header)
                members = []
                for d, body in c.members:
                    if c.name == facade:
                        n = member_name(d)
                        nn = rename_member(n, old, new)
                        if nn:
                            d = d.replace(n + "(", nn + "(", 1) if n + "(" in d else re.sub(r"\b" + re.escape(n) + r"\b", nn, d, count=1)
                    body = [cls_rx.sub(internal + "$" + new, ref_rx.sub(lambda m: f"{internal}.{m.group(1)}{new}", line)) for line in body]
                    members.append((d, body))
                c.members = members


def normalize_code(body, relative=False):
    """Offsets -> instruction indexes (branch targets, switch tables and exception tables too); constant pool indexes
    dropped. [relative]: number from 0 within the body (used for a static initializer's pieces)."""
    index = {}
    n = 0
    for line in body:
        m = INSN_RE.match(line)
        if m:
            index[int(m.group(2))] = n
            n += 1
    end = n

    last = max(index) if index else -1

    def target(t):
        t = int(t)
        if t in index:
            return f"L{index[t]}"
        # An exception range's exclusive end past the last instruction; anything else is a malformed dump.
        return f"L{end}" if t > last else f"L?{t}"

    out = []
    in_switch = False
    in_exc = False
    for line in body:
        s = line.strip()
        if s.startswith(("LineNumberTable:", "LocalVariableTable:", "RuntimeVisibleAnnotations:", "RuntimeInvisibleAnnotations:")):
            in_exc = False
            continue
        if re.match(r"^line \d+: \d+$", s):
            continue
        if s == "Code:":
            out.append("Code:")
            continue
        if s.startswith("Exception table:"):
            in_exc = True
            out.append("Exception table:")
            continue
        if in_exc:
            if s.startswith("from"):
                continue
            m = re.match(r"^(\d+)\s+(\d+)\s+(\d+)\s+(.*)$", s)
            if m:
                out.append(f"  {target(m.group(1))} {target(m.group(2))} {target(m.group(3))} {m.group(4)}")
                continue
            in_exc = False
        m = INSN_RE.match(line)
        if m:
            op, rest = m.group(3), m.group(4)
            if op == "ldc_w":
                op = "ldc"
            # javap pads the `// …` comment to a column that moves with the index's width: collapse the padding.
            rest = re.sub(r"\s+", " ", CP_RE.sub("#", rest))
            if op in BRANCH_OPS:
                rest = re.sub(r"^\s*(\d+)", lambda x: " " + target(x.group(1)), rest)
            if op in ("tableswitch", "lookupswitch"):
                in_switch = True
                rest = re.sub(r"\s+", " ", rest)
            out.append(f"{index[int(m.group(2))]}: {op}{' ' + rest.strip() if rest.strip() else ''}")
            continue
        if in_switch:
            if s == "}":
                in_switch = False
                out.append("  }")
                continue
            m = re.match(r"^([\w-]+): (\d+)$", s)
            if m:
                out.append(f"  {m.group(1)}: {target(m.group(2))}")
                continue
        out.append(s)
    return out


def static_pieces(body):
    """A facade's `static {}` cut after each putstatic: each piece initializes one field, numbered from 0."""
    pieces, cur = [], []
    insns = []
    for line in body:
        if line.strip() == "Code:":
            continue
        insns.append(line)
    # Offsets -> indexes over the whole body first (branches inside a piece stay correct), then rebase each piece.
    norm = normalize_code(insns)
    for line in norm:
        cur.append(line)
        if re.match(r"^\d+: putstatic ", line):
            pieces.append(cur)
            cur = []
    if cur and not (len(cur) == 1 and re.match(r"^\d+: return$", cur[0])):
        pieces.append(cur)
    out = []
    for p in pieces:
        first = int(re.match(r"^(\d+):", p[0]).group(1)) if re.match(r"^(\d+):", p[0]) else 0

        def rebase(line):
            line = re.sub(r"^(\d+):", lambda m: f"{int(m.group(1)) - first}:", line)
            return re.sub(r"\bL(\d+)\b", lambda m: f"L{int(m.group(1)) - first}", line)
        out.append(tuple(rebase(x) for x in p))
    return out


VIS_RE = re.compile(r"^(?:(public|private|protected)\s+)?")


def drop_null_checks(body):
    """[body] without the parameter checks at its top (NULL_CHECK): what widening private -> internal adds, and all it
    adds. Kotlin callers never pass null there, so for them the function does what it did."""
    lines = list(body)
    start = 1 if lines and lines[0].strip() == "Code:" else 0
    i = start
    while i + 2 < len(lines) and all(rx.match(lines[i + k]) for k, rx in enumerate(NULL_CHECK)):
        i += 3
    return lines[:start] + lines[i:]


def normalize(classes, facade_names, widened):
    """Each class as (key, header, {member decl: code}), with facades and their own classes pooled under $FACADE."""
    names = sorted(facade_names, key=len, reverse=True)
    dotted = [(n, FACADE) for n in names]
    slashed = [(n.replace(".", "/"), FACADE) for n in names]

    def sub(s):
        for a, b in slashed:
            s = s.replace(a, b)
        for a, b in dotted:
            s = s.replace(a, b)
        # synthetic accessors of a facade's private members: `$FACADE.access$foo` -> `$FACADE.foo`
        return re.sub(r"(\$FACADE\.)access\$", r"\1", s)

    out = []
    for c in classes:
        is_facade = c.name in facade_names
        key = sub(c.name)
        header = sub(c.header)
        members = {}
        pooled_static = []
        for decl, body in c.members:
            n = member_name(decl)
            if is_facade and n.startswith("access$"):
                continue  # a synthetic accessor
            d = sub(decl)
            base = n.split("$", 1)[0]
            if base in widened and (is_facade or key.startswith(FACADE)):
                d = VIS_RE.sub("public ", d, count=1)
                body = drop_null_checks(body)
            if is_facade and n == "<clinit>":
                pooled_static.extend(static_pieces([sub(x) for x in body]))
                continue
            members[d] = normalize_code([sub(x) for x in body])
        if c.simple in widened or c.simple.split("$")[0] in widened:
            header = VIS_RE.sub("public ", header, count=1)
        out.append((key, header, members, pooled_static, is_facade or key.startswith(FACADE + "$")))
    return out


# ---------------------------------------------------------------------------------------------------------- comparing

def compare(before, after, max_lines=40, out=sys.stdout):
    """Prints every difference between two normalized trees; returns how many there are."""
    diffs = 0

    def say(s):
        nonlocal diffs
        diffs += 1
        out.write(s + "\n")

    def body_diff(a, b):
        lines = list(difflib.unified_diff(a, b, "before", "after", lineterm="", n=2))
        for line in lines[:max_lines]:
            out.write("      " + line + "\n")
        if len(lines) > max_lines:
            out.write(f"      … {len(lines) - max_lines} more diff lines\n")

    # Classes that aren't facades or theirs: one to one.
    b_cls = {k: (h, m) for k, h, m, _, pooled in before if not pooled}
    a_cls = {k: (h, m) for k, h, m, _, pooled in after if not pooled}
    for k in sorted(set(b_cls) | set(a_cls)):
        if k not in a_cls:
            say(f"class only before: {k}")
            continue
        if k not in b_cls:
            say(f"class only after: {k}")
            continue
        (hb, mb), (ha, ma) = b_cls[k], a_cls[k]
        if hb != ha:
            say(f"{k}: header differs\n      before: {hb}\n      after:  {ha}")
        for d in sorted(set(mb) | set(ma)):
            if d not in ma:
                say(f"{k}: member only before: {d}")
            elif d not in mb:
                say(f"{k}: member only after: {d}")
            elif mb[d] != ma[d]:
                say(f"{k}: code differs: {d}")
                body_diff(mb[d], ma[d])

    # Facade members, the classes facades own, and static initializer pieces: one pooled multiset per side.
    def pool(tree):
        members = collections.Counter()
        bodies = collections.defaultdict(list)
        statics = collections.Counter()
        classes = collections.Counter()
        for k, h, m, st, pooled in tree:
            if not pooled:
                continue
            if k == FACADE:
                for d, body in m.items():
                    members[(d, tuple(body))] += 1
                    bodies[d].append(body)
                statics.update(st)
            else:
                classes[(k, h, tuple((d, tuple(b)) for d, b in sorted(m.items())))] += 1
        return members, bodies, statics, classes

    bm, bb, bs, bc = pool(before)
    am, ab, as_, ac = pool(after)
    if bm != am:
        for d in sorted(set(bb) | set(ab)):
            cb = collections.Counter(tuple(x) for x in bb.get(d, []))
            ca = collections.Counter(tuple(x) for x in ab.get(d, []))
            if cb == ca:
                continue
            if not ca:
                say(f"$FACADE: member only before: {d}")
            elif not cb:
                say(f"$FACADE: member only after: {d}")
            else:
                say(f"$FACADE: code differs: {d}")
                body_diff(list(next(iter(cb - ca), ())), list(next(iter(ca - cb), ())))
    if bs != as_:
        for piece in sorted((bs - as_).elements()):
            say("$FACADE static {}: a field initializer only before: " + " / ".join(piece[-2:]))
        for piece in sorted((as_ - bs).elements()):
            say("$FACADE static {}: a field initializer only after: " + " / ".join(piece[-2:]))
    if bc != ac:
        for k, h, _ in sorted((bc - ac).elements(), key=lambda x: x[0]):
            say(f"facade-owned class only before (or different): {k}")
        for k, h, _ in sorted((ac - bc).elements(), key=lambda x: x[0]):
            say(f"facade-owned class only after (or different): {k}")
    return diffs


# ---------------------------------------------------------------------------------------------------------------- main

def map_renames_and_widenings(path, steps=None, through=None):
    """From move-map.json: ({source facade binary name: {old: new}}, {widened names, renamed ones as their new name}).
    [steps] or [through] (a step, and every one before it in `_steps`) limit it to the sources those steps split."""
    with open(path, encoding="utf-8") as fh:
        data = json.load(fh)
    order = data.get("_steps", {})
    wanted = None
    if steps or through:
        names = list(steps or [])
        if through:
            if through not in order:
                raise SystemExit(f"classdiff.py: no step {through} in the map ({', '.join(order)})")
            names += list(order)[:list(order).index(through) + 1]
        for s in names:
            if s not in order:
                raise SystemExit(f"classdiff.py: no step {s} in the map ({', '.join(order)})")
        wanted = {src for s in names for src in order[s]}
    renames, widened = {}, set()
    for src, entries in data.items():
        if src.startswith("_") or (wanted is not None and src not in wanted):
            continue
        rel = src.split("/src/main/java/", 1)[-1]
        facade = rel[:-3].replace("/", ".") + "Kt"
        for e in entries:
            if e.get("rename"):
                renames.setdefault(facade, {})[e["decl"]] = e["rename"]
            if e.get("visibility") == "internal":
                widened.add(e.get("rename") or e["decl"])
    return renames, widened


def find_javap(arg):
    if arg:
        return arg
    for env in ("JAVA_HOME",):
        if os.environ.get(env):
            p = os.path.join(os.environ[env], "bin", "javap")
            for cand in (p, p + ".exe"):
                if os.path.isfile(cand):
                    return cand
    p = shutil.which("javap")
    if not p:
        raise SystemExit("classdiff.py: no javap (set JAVA_HOME, put it on PATH, or pass --javap)")
    return p


def diff_trees(before_classes, after_classes, renames=None, widened=None, max_lines=40, out=sys.stdout):
    renames = renames or {}
    widened = set(widened or ())
    for c in before_classes + after_classes:
        qualify_refs(c)
    # After qualifying: a facade's calls to its own members name their owner now, so the renames find them.
    apply_renames(before_classes, renames)
    fac = facades(before_classes) | facades(after_classes)
    b = normalize(before_classes, fac, widened)
    a = normalize(after_classes, fac, widened)
    return compare(b, a, max_lines=max_lines, out=out)


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("before")
    ap.add_argument("after")
    ap.add_argument("--map", help="move-map.json: its renames and widenings (all of them, unless --step or --through)")
    ap.add_argument("--step", action="append", default=[], help="only the map's sources of this step (1a, …); repeatable")
    ap.add_argument("--through", help="only the map's sources of this step and the ones before it (1d: 1a to 1d)")
    ap.add_argument("--rename", action="append", default=[],
                    help="SourceFile.old=new (SourceFile without .kt, e.g. GraphAndClimateCards.label=graphLabel), in "
                         "package dev.glassworks.engine.vitro.cards unless qualified; repeatable")
    ap.add_argument("--widen", action="append", default=[], help="a member that went private -> internal; repeatable")
    ap.add_argument("--javap")
    ap.add_argument("--max-lines", type=int, default=40, help="diff lines shown per member")
    args = ap.parse_args(argv)
    renames, widened = ({}, set())
    if (args.step or args.through) and not args.map:
        raise SystemExit("classdiff.py: --step and --through need --map")
    if args.map:
        renames, widened = map_renames_and_widenings(args.map, args.step, args.through)
    for r in args.rename:
        lhs, new = r.split("=", 1)
        fileish, old = lhs.rsplit(".", 1)
        if "." not in fileish:
            fileish = "dev.glassworks.engine.vitro.cards." + fileish
        renames.setdefault(fileish + "Kt", {})[old] = new
    widened |= set(args.widen)
    javap = find_javap(args.javap)
    for d in (args.before, args.after):
        if not os.path.isdir(d):
            raise SystemExit(f"classdiff.py: {d} isn't a folder")
    b = javap_tree(args.before, javap)
    a = javap_tree(args.after, javap)
    sys.stdout.write(f"before: {len(b)} classes; after: {len(a)} classes\n")
    n = diff_trees(b, a, renames, widened, args.max_lines)
    sys.stdout.write("No differences.\n" if n == 0 else f"{n} difference(s).\n")
    return 0 if n == 0 else 1


if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
"""libprofile.py: baseline profile rules for the libraries a panel ran hot, from the panel's own ART profile (MIT).

The modules' baseline-prof.txt files list Glassworks' own packages, so a speed-profile compile leaves every library the
app calls to the interpreter: Kotlin's standard library, kotlinx.coroutines, media3 and Guava under Vitro's cameras.
On the NSPanel Pro 120 (Android 8.1) that was about a fifth of the main thread during a heavy open, and a third of six
camera players' threads (frames/sonoff-nspanel-pro-120/research/interpreted-libraries.md, #3059).

ART's JIT writes the methods it found hot into the app's current profile. This reads that profile, as profman dumps
it, and writes rules for the library classes in it: a class gets every method when it's small or mostly hot, else only
its hot methods (Kotlin's facade classes: ArraysKt___ArraysKt has 1,758). Each class also gets its class line, so the
compile puts it in the app image.

Inputs, from a rooted panel after the opens to cover (read-only):
  profman --dump-classes-and-methods --profile-file=/data/misc/profiles/cur/0/<package>/primary.prof \\
      --apk=<base.apk> --dex-location=<base.apk>                                     > hot.txt
  oatdump --oat-file=<oat/<isa>/base.odex> --no-disassemble --no-dump:vmap | grep -E '^[0-9]+: L|^  [0-9]+: '
                                                                                     > methods.txt
Usage:
  tools/perf/libprofile.py hot.txt methods.txt                  print the rules
  tools/perf/libprofile.py hot.txt methods.txt --write FILE     replace FILE's block between BEGIN and END
"""
import argparse
import collections
import re
import sys

# The libraries Vitro's open runs: Kotlin, coroutines, androidx.collection, and media3 with the Guava it calls.
KEEP = ("kotlin/", "kotlinx/coroutines/", "androidx/collection/", "androidx/media3/", "com/google/common/")
# A class this small, or this share hot, gets every method.
WHOLE_CLASS_MAX = 100
WHOLE_CLASS_HOT_SHARE = 0.25
BEGIN = "# libprofile: begin"
END = "# libprofile: end"


def method_counts(lines):
    """{class descriptor without L and ;: method count} from oatdump's class and method lines."""
    counts = collections.Counter()
    cls = None
    for line in lines:
        m = re.match(r"^\d+: L([^;]+);", line)
        if m:
            cls = m.group(1)
        elif cls and re.match(r"^  \d+: ", line):
            counts[cls] += 1
    return counts


def hot_methods(lines, keep=KEEP):
    """{class: {method descriptor}} of the hot methods (flag H) in a profman dump, in the kept libraries."""
    hot = collections.defaultdict(set)
    for line in lines:
        m = re.match(r"^([HSP]+)L([^;]+);->(\S+)$", line.strip())
        if m and "H" in m.group(1) and m.group(2).startswith(keep):
            hot[m.group(2)].add(m.group(3))
    return hot


def group(cls):
    """The comment a class's rules go under: its package, cut to the library."""
    pkg = cls.split("/")[:-1]
    return "/".join(pkg[:3] if pkg[0] in ("androidx", "com") else pkg[:2]).replace("/", ".")


def rules(hot, counts):
    """The rules' lines, by library, each class's methods first and then its class line."""
    missing = sorted(c for c in hot if not counts.get(c))
    if missing:
        sys.exit(f"libprofile: {len(missing)} hot classes aren't in the method list, e.g. {missing[0]}: is it the same "
                 "build's odex?")
    by = collections.defaultdict(list)
    for cls in sorted(hot):
        n = counts[cls]
        if n <= WHOLE_CLASS_MAX or len(hot[cls]) >= WHOLE_CLASS_HOT_SHARE * n:
            lines = [f"HSPL{cls};->**(**)**"]
        else:
            lines = [f"HSPL{cls};->{m}" for m in sorted(hot[cls])]
        by[group(cls)] += lines + [f"L{cls};"]
    out = []
    for g in sorted(by):
        out += [f"# {g}"] + by[g]
    return out


def write_block(path, body):
    """Replaces the lines between BEGIN and END in `path` with `body`, keeping both markers."""
    with open(path, encoding="utf-8") as f:
        text = f.read().split("\n")
    try:
        start, end = text.index(BEGIN), text.index(END)
    except ValueError:
        sys.exit(f"libprofile: {path} has no '{BEGIN}' and '{END}' lines")
    if end < start:
        sys.exit(f"libprofile: {path} has '{END}' before '{BEGIN}'")
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(text[:start + 1] + body + text[end:]))


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n", 1)[0])
    ap.add_argument("hot", help="profman --dump-classes-and-methods of the app's current profile")
    ap.add_argument("methods", help="oatdump's class and method lines for the app's odex")
    ap.add_argument("--write", metavar="FILE", help="replace FILE's libprofile block instead of printing")
    a = ap.parse_args(argv)
    with open(a.hot, encoding="utf-8", errors="replace") as f:
        hot = hot_methods(f)
    with open(a.methods, encoding="utf-8", errors="replace") as f:
        counts = method_counts(f)
    if not hot:
        sys.exit(f"libprofile: no hot library methods in {a.hot}: is it profman's --dump-classes-and-methods output?")
    body = rules(hot, counts)
    if a.write:
        write_block(a.write, body)
    else:
        print("\n".join(body))
    whole = sum(1 for line in body if line.endswith(";->**(**)**"))
    print(f"libprofile: {len(hot)} classes, {whole} with every method, {len(body)} lines", file=sys.stderr)


if __name__ == "__main__":
    main()

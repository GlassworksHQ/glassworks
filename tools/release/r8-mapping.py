#!/usr/bin/env python3
"""Checks an R8 mapping file (#2287): R8 made it, and no method of a package that must keep its code to itself landed
in a class outside that package, by inlining or class merging.

Core's VitroSentinel tells Vitro's crashes from the rest by the package in a stack frame's class name, so a Vitro
method running inside another package's class would make a Vitro crash look like someone else's. engine-vitro's
consumer-rules.pro keeps that from happening; this is what proves it on the built app.

  tools/release/r8-mapping.py --kept dev.glassworks.engine.vitro <mapping.txt>

Exits 1, listing the first offenders, when the file isn't R8's or a kept package's method is found elsewhere.
"""
import argparse
import re
import sys

# A member line inside a class: "    1:5:void a.b.C.m(int):12:16 -> x". The method's owner is named only when the code
# came from another class (inlined or merged); a method of the class itself has no owner before its name.
MEMBER = re.compile(r"^\s+(?:\d+:\d+:)?(?:\d+:)?[\w.$\[\]<>]+ ([\w.$]+)\.([\w$<>-]+)\(")


def offenders(lines, kept):
    """(class, owner.method) pairs: a [kept] package's method found in a class outside it."""
    prefix = kept + "."
    found = []
    seen = set()
    cls = None
    for line in lines:
        if line.startswith("#") or not line.strip():
            continue
        if not line.startswith((" ", "\t")):
            cls = line.split(" -> ")[0]
            continue
        m = MEMBER.match(line)
        if not m or cls is None:
            continue
        owner = m.group(1)
        if owner.startswith(prefix) and not cls.startswith(prefix):
            pair = (cls, f"{owner}.{m.group(2)}")
            if pair not in seen:
                seen.add(pair)
                found.append(pair)
    return found


def main():
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("--kept", action="append", required=True, help="a package whose code must stay in its own classes")
    p.add_argument("mapping")
    a = p.parse_args()
    with open(a.mapping, encoding="utf-8") as f:
        head = f.readline()
        if not head.startswith("# compiler: R8"):
            print(f"{a.mapping}: not an R8 mapping (first line {head.strip()!r})", file=sys.stderr)
            return 1
        f.seek(0)
        lines = f.readlines()
    bad = 0
    for kept in a.kept:
        found = offenders(lines, kept)
        if found:
            bad += len(found)
            print(f"{len(found)} method(s) of {kept} in classes outside it:", file=sys.stderr)
            for cls, method in found[:20]:
                print(f"  {cls} <= {method}", file=sys.stderr)
    if bad:
        return 1
    print(f"ok: R8 mapping, {', '.join(a.kept)} kept to {'its' if len(a.kept) == 1 else 'their'} own classes")
    return 0


if __name__ == "__main__":
    sys.exit(main())

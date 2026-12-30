#!/usr/bin/env python3
"""Checks that no text in the Play build's dex is the old name of a class R8 renamed or removed (engine-vitro's
IdleWarmup had 13 of them): Class.forName with such a name finds nothing, only in this build, and often without a word
when the caller tolerates a failure. Code names a class by reference (`TileCardView::class.java`), which R8 rewrites, or
the class is kept by name in the rules.

  tools/release/check_class_names.py --prefix dev.glassworks <aab>

Reads R8's mapping from the bundle. Exits 1, naming them, when a string is the whole original name of a class under
[prefix] that isn't called that any more. Anonymous classes (`SvgCheck$selectors$1`) don't count: no code names one, but
Kotlin writes the name of a sequence's or coroutine's class into its DebugMetadata.
"""
import argparse
import re
import struct
import sys
import zipfile

from check_jni_names import uleb128

ANONYMOUS = re.compile(r"\$\d+$")
MAPPING = "BUNDLE-METADATA/com.android.tools.build.obfuscation/proguard.map"


def gone(mapping, prefix):
    """The original names under [prefix] that no class has in the built app: R8 renamed it, or removed it."""
    old, kept = set(), set()
    for line in mapping.splitlines():
        if line.startswith(("#", " ", "\t")) or " -> " not in line:
            continue
        original, now = line.rstrip().rstrip(":").split(" -> ", 1)
        kept.add(now)
        if original != now and original.startswith(prefix + ".") and not ANONYMOUS.search(original):
            old.add(original)
    return old - kept


def strings(dex):
    """Every string of a dex file, as its string table lists them."""
    if dex[:4] != b"dex\n":
        raise ValueError("not a dex file")
    count, table = struct.unpack_from("<II", dex, 0x38)
    for (data,) in struct.iter_unpack("<I", dex[table:table + 4 * count]):
        _, start = uleb128(dex, data)
        yield dex[start:dex.index(b"\0", start)].decode("utf-8", errors="replace")


def check(archive, prefix):
    """The stale names in [archive]'s dex files, sorted. Raises ValueError when it has no mapping or no dex."""
    with zipfile.ZipFile(archive) as package:
        if MAPPING not in package.namelist():
            raise ValueError("no R8 mapping: built without R8")
        names = gone(package.read(MAPPING).decode("utf-8"), prefix)
        dexes = [n for n in package.namelist() if n.endswith(".dex")]
        if not dexes:
            raise ValueError("no DEX files in the package")
        return sorted({s for n in dexes for s in strings(package.read(n)) if s in names})


def main():
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("--prefix", required=True, help="the package whose classes must not be named by a string")
    p.add_argument("aab")
    a = p.parse_args()
    try:
        found = check(a.aab, a.prefix)
    except (OSError, ValueError, zipfile.BadZipFile) as error:
        print(f"::error::{a.aab}: {error}", file=sys.stderr)
        return 1
    if found:
        print(f"::error::{a.aab}: {len(found)} string(s) name a class that R8 renamed or removed. Use a reference "
              "(`Name::class.java`) instead of the name:", file=sys.stderr)
        for name in found[:50]:
            print(f"  {name}", file=sys.stderr)
        return 1
    print(f"ok: no string names a {a.prefix} class that R8 renamed or removed")
    return 0


if __name__ == "__main__":
    sys.exit(main())

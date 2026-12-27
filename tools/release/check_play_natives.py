"""Check the Google Play bundle's native code and size (#2483): what Play asks of it, and what the built-in shards add.

- Every 64-bit native library in it (`base/lib/arm64-v8a/*.so`, `x86_64`; GeckoView's and the Intercom shard's alike)
  has its LOAD segments 16 KB-aligned: Play asks this of an app targeting Android 15 and later, for 64-bit devices,
  where a 4 KB-aligned library doesn't load on a 16 KB-page kernel. 32-bit devices only ever have 4 KB pages, so a
  32-bit library (armeabi-v7a, x86) may be 4 KB-aligned, as GeckoView's are. Intercom's are 16 KB-aligned in every
  ABI anyway (shards/intercom/native/build.sh), so the .gwp and the Play app carry the same bytes.
- Each of the frame's ABIs has the Intercom shard's three libraries (libre, libbaresip, libintercom), which the Play
  build carries compiled in (core/build.gradle.kts, builtInShardJni).
- For each ABI, what a device downloads (every file of the bundle but the other ABIs' libraries and the bundle's own
  metadata, compressed as stored) is within frames/generic-android/budgets.json's `play.abi_max_bytes`.

  python3 tools/release/check_play_natives.py <aab> --abis arm64-v8a armeabi-v7a --budgets frames/generic-android/budgets.json
"""

import argparse
import json
import re
import struct
import zipfile

PAGE = 16 * 1024
# The ABIs whose devices may have 16 KB pages, which Play's rule covers.
SIXTEEN_K_ABIS = {"arm64-v8a", "x86_64"}
INTERCOM = ("libre.so", "libbaresip.so", "libintercom.so")
UNUSED_BC_RESOURCES = (
    "base/root/org/bouncycastle/pqc/crypto/picnic/",
    "base/root/org/bouncycastle/x509/CertPathReviewerMessages",
)
LIB = re.compile(r"^base/lib/([^/]+)/([^/]+\.so)$")
PT_LOAD = 1


def load_alignments(elf):
    """The p_align of each LOAD segment of ELF file [elf] (bytes), 32- or 64-bit, either byte order."""
    if elf[:4] != b"\x7fELF":
        raise ValueError("not an ELF file")
    bits = {1: 32, 2: 64}.get(elf[4])
    order = {1: "<", 2: ">"}.get(elf[5])
    if bits is None or order is None:
        raise ValueError("an ELF class or byte order this doesn't read")
    if bits == 64:
        phoff, = struct.unpack_from(order + "Q", elf, 0x20)
        phentsize, phnum = struct.unpack_from(order + "HH", elf, 0x36)
        entry = lambda off: struct.unpack_from(order + "I", elf, off)[0], lambda off: struct.unpack_from(order + "Q", elf, off + 0x30)[0]
    else:
        phoff, = struct.unpack_from(order + "I", elf, 0x1C)
        phentsize, phnum = struct.unpack_from(order + "HH", elf, 0x2A)
        entry = lambda off: struct.unpack_from(order + "I", elf, off)[0], lambda off: struct.unpack_from(order + "I", elf, off + 0x1C)[0]
    kind, align = entry
    out = []
    for i in range(phnum):
        off = phoff + i * phentsize
        if off + phentsize > len(elf):
            raise ValueError("a program header past the end of the file")
        if kind(off) == PT_LOAD:
            out.append(align(off))
    if not out:
        raise ValueError("no LOAD segments")
    return out


def check(aab, abis, budgets):
    """Checks [aab] (a path or file) for [abis] against [budgets] (budgets.json's `play`, or None). Raises ValueError."""
    with zipfile.ZipFile(aab) as z:
        infos = z.infolist()
        libs = {}
        for info in infos:
            m = LIB.match(info.filename)
            if not m:
                continue
            abi, name = m.groups()
            libs.setdefault(abi, set()).add(name)
            if abi not in SIXTEEN_K_ABIS:
                continue
            try:
                aligns = load_alignments(z.read(info))
            except (ValueError, struct.error) as e:
                raise ValueError(f"{info.filename}: {e}") from e
            low = [a for a in aligns if a < PAGE]
            if low:
                raise ValueError(f"{info.filename} has a LOAD segment aligned to {low[0]:#x}, not 16 KB: "
                                 "Play's 16 KB page rule refuses it")
        for abi in abis:
            missing = [n for n in INTERCOM if n not in libs.get(abi, set())]
            if missing:
                raise ValueError(f"{abi} lacks the Intercom shard's {', '.join(missing)}: the Play build carries them")
        unused_bc = [i.filename for i in infos if i.filename.startswith(UNUSED_BC_RESOURCES)]
        if unused_bc:
            raise ValueError(
                f"bundle carries unused Bouncy Castle resource(s): {', '.join(unused_bc[:5])} "
                "(exclude in root build.gradle.kts)"
            )
        sizes = {}
        for abi in abis:
            others = [a for a in libs if a != abi]
            sizes[abi] = sum(i.compress_size for i in infos
                             if not i.filename.startswith("BUNDLE-METADATA/")
                             and not any(i.filename.startswith(f"base/lib/{o}/") for o in others))
    if budgets is not None:
        limits = budgets.get("abi_max_bytes", {})
        for abi in abis:
            if abi not in limits:
                raise ValueError(f"budgets.json's play.abi_max_bytes has no {abi}")
            if sizes[abi] > limits[abi]:
                raise ValueError(f"the {abi} download is {sizes[abi]:,} bytes, over its {limits[abi]:,} budget "
                                 "(frames/generic-android/budgets.json, play)")
    return sizes


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("aab")
    parser.add_argument("--abis", nargs="+", required=True)
    parser.add_argument("--budgets", help="budgets.json; its `play` budgets are checked")
    args = parser.parse_args()
    try:
        play = None
        if args.budgets:
            with open(args.budgets, encoding="utf-8") as f:
                play = json.load(f).get("play")
            if play is None:
                raise ValueError(f"{args.budgets} has no play budgets")
        for abi, size in check(args.aab, args.abis, play).items():
            print(f"ok: {abi} download {size:,} bytes, Intercom's libraries in" + (", every library 16 KB-aligned" if abi in SIXTEEN_K_ABIS else ""))
    except (OSError, ValueError, zipfile.BadZipFile) as error:
        raise SystemExit(f"::error::{args.aab}: {error}") from error

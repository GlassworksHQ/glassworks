"""The Play bundle's native libraries are 16 KB-aligned, carry the Intercom shard, and fit the budget (#2483)."""

import io
import random
from pathlib import Path
import struct
import sys
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import check_play_natives as c


def elf(aligns, bits=64, little=True):
    """An ELF header and one program header per alignment in [aligns] (LOAD), plus a non-LOAD one with align 4."""
    o = "<" if little else ">"
    headers = [(1, a) for a in aligns] + [(6, 4)]
    if bits == 64:
        phoff, phentsize = 64, 56
        head = b"\x7fELF" + bytes([2, 1 if little else 2, 1]) + bytes(9) + struct.pack(o + "HHIQQQIHHHHHH", 3, 183, 1, 0, phoff, 0, 0, 64, phentsize, len(headers), 0, 0, 0)
        ph = b"".join(struct.pack(o + "IIQQQQQQ", t, 5, 0, 0, 0, 0, 0, a) for t, a in headers)
    else:
        phoff, phentsize = 52, 32
        head = b"\x7fELF" + bytes([1, 1 if little else 2, 1]) + bytes(9) + struct.pack(o + "HHIIIIIHHHHHH", 3, 40, 1, 0, phoff, 0, 0, 52, phentsize, len(headers), 0, 0, 0)
        ph = b"".join(struct.pack(o + "IIIIIIII", t, 0, 0, 0, 0, 0, 5, a) for t, a in headers)
    return head + ph


def bundle(libs, extra=None):
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        for name, data in libs.items():
            z.writestr(name, data)
        for name, data in (extra or {}).items():
            z.writestr(name, data)
    return out


def full(abis=("arm64-v8a", "armeabi-v7a"), align=0x4000):
    libs = {}
    for abi in abis:
        bits = 64 if "64" in abi else 32
        for n in c.INTERCOM + ("libxul.so",):
            libs[f"base/lib/{abi}/{n}"] = elf([align, align], bits)
    return libs


class PlayNatives(unittest.TestCase):
    def test_reads_32_and_64_bit_in_either_byte_order(self):
        for bits in (32, 64):
            for little in (True, False):
                with self.subTest(bits=bits, little=little):
                    self.assertEqual([0x4000, 0x10000], c.load_alignments(elf([0x4000, 0x10000], bits, little)))

    def test_a_good_bundle_passes_and_reports_each_abi(self):
        sizes = c.check(bundle(full()), ["arm64-v8a", "armeabi-v7a"], {"abi_max_bytes": {"arm64-v8a": 10**9, "armeabi-v7a": 10**9}})
        self.assertEqual({"arm64-v8a", "armeabi-v7a"}, set(sizes))

    def test_a_4k_library_fails_in_a_64_bit_abi_only(self):
        libs = full()
        libs["base/lib/arm64-v8a/libxul.so"] = elf([0x4000, 0x1000], 64)
        with self.assertRaisesRegex(ValueError, "arm64-v8a/libxul.so has a LOAD segment aligned to 0x1000, not 16 KB"):
            c.check(bundle(libs), ["arm64-v8a", "armeabi-v7a"], None)
        # 32-bit devices have 4 KB pages: GeckoView's armeabi-v7a libraries are 4 KB-aligned, and that's fine.
        libs = full()
        libs["base/lib/armeabi-v7a/libclearkey.so"] = elf([0x1000, 0x1000], 32)
        c.check(bundle(libs), ["arm64-v8a", "armeabi-v7a"], None)

    def test_an_abi_without_intercoms_libraries_fails(self):
        libs = full()
        del libs["base/lib/arm64-v8a/libbaresip.so"]
        with self.assertRaisesRegex(ValueError, "arm64-v8a lacks the Intercom shard's libbaresip.so"):
            c.check(bundle(libs), ["arm64-v8a", "armeabi-v7a"], None)

    def test_a_library_that_isnt_elf_fails(self):
        libs = full()
        libs["base/lib/arm64-v8a/libre.so"] = b"not elf"
        with self.assertRaisesRegex(ValueError, "arm64-v8a/libre.so: not an ELF file"):
            c.check(bundle(libs), ["arm64-v8a"], None)

    def test_each_abi_counts_its_own_libraries_not_the_others(self):
        libs = full()
        libs["base/lib/arm64-v8a/libbig.so"] = elf([0x4000]) + random.Random(1).randbytes(1_000_000)
        sizes = c.check(bundle(libs, {"BUNDLE-METADATA/x": random.Random(2).randbytes(1_000_000)}), ["arm64-v8a", "armeabi-v7a"], None)
        self.assertGreater(sizes["arm64-v8a"] - sizes["armeabi-v7a"], 900_000)
        with self.assertRaisesRegex(ValueError, "the arm64-v8a download is .* over its"):
            c.check(bundle(libs), ["arm64-v8a", "armeabi-v7a"], {"abi_max_bytes": {"arm64-v8a": sizes["armeabi-v7a"] + 1000, "armeabi-v7a": 10**9}})

    def test_a_budget_missing_an_abi_fails(self):
        with self.assertRaisesRegex(ValueError, "has no armeabi-v7a"):
            c.check(bundle(full()), ["arm64-v8a", "armeabi-v7a"], {"abi_max_bytes": {"arm64-v8a": 10**9}})

    def test_unused_bouncycastle_resources_fail(self):
        for path in (
            "base/root/org/bouncycastle/pqc/crypto/picnic/lowmcL5.bin.properties",
            "base/root/org/bouncycastle/x509/CertPathReviewerMessages.properties",
            "base/root/org/bouncycastle/x509/CertPathReviewerMessages_de.properties",
        ):
            with self.subTest(path=path):
                with self.assertRaisesRegex(ValueError, "unused Bouncy Castle resource"):
                    c.check(bundle(full(), {path: b"x"}), ["arm64-v8a", "armeabi-v7a"], None)


if __name__ == "__main__":
    unittest.main()

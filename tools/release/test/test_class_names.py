"""tools/release/check_class_names.py: a string that is the old name of a renamed class fails and is named. One of a
class that kept its name, a longer text, or another package's passes.

Run from the repo root: python3 -m unittest discover -s tools/release/test -v
"""
import pathlib
import struct
import subprocess
import sys
import tempfile
import unittest
import zipfile

ROOT = pathlib.Path(__file__).resolve().parents[3]
SCRIPT = ROOT / "tools/release/check_class_names.py"
MAPPING = "BUNDLE-METADATA/com.android.tools.build.obfuscation/proguard.map"
MAP = """# compiler: R8
dev.glassworks.vitro.cards.TileCardView -> dev.glassworks.vitro.cards.a:
# {"id":"sourceFile","fileName":"TileCard.kt"}
    1:4:void draw():1:4 -> a
dev.glassworks.MainActivity -> dev.glassworks.MainActivity:
dev.glassworks.vitro.Check$names$1 -> dev.glassworks.vitro.b:
dev.glassworks.vitro.Check$Part -> dev.glassworks.vitro.c:
dev.glassworks.vitro.Unused -> R8$$REMOVED$$CLASS$$7:
androidx.core.Thing -> androidx.core.b:
"""


def dex(*texts):
    """A dex file with only a string table: all the check reads."""
    header = bytearray(0x70)
    header[:4] = b"dex\n"
    struct.pack_into("<II", header, 0x38, len(texts), 0x70)
    at, offsets, data = 0x70 + 4 * len(texts), b"", b""
    for text in texts:
        offsets += struct.pack("<I", at + len(data))
        size, length = len(text), b""
        while size > 0x7F:
            length += bytes([size & 0x7F | 0x80])
            size >>= 7
        data += length + bytes([size]) + text.encode() + b"\0"
    return bytes(header) + offsets + data


class ClassNamesTest(unittest.TestCase):
    def run_on(self, *dexes, mapping=MAP):
        with tempfile.TemporaryDirectory() as folder:
            aab = pathlib.Path(folder) / "app.aab"
            with zipfile.ZipFile(aab, "w") as package:
                if mapping:
                    package.writestr(MAPPING, mapping)
                for i, content in enumerate(dexes):
                    package.writestr(f"base/dex/classes{i or ''}.dex", content)
            return subprocess.run([sys.executable, str(SCRIPT), "--prefix", "dev.glassworks", str(aab)], capture_output=True, text=True)

    def test_references_leave_no_old_name(self):
        r = self.run_on(dex("dev.glassworks.vitro.cards.a", "dev.glassworks.MainActivity", "androidx.core.Thing", "x" * 300))
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("ok: ", r.stdout)

    def test_the_old_name_of_a_renamed_class_fails_in_any_dex(self):
        r = self.run_on(dex("fine"), dex("a", "dev.glassworks.vitro.cards.TileCardView"))
        self.assertEqual(r.returncode, 1)
        self.assertIn("1 string(s)", r.stderr)
        self.assertIn("  dev.glassworks.vitro.cards.TileCardView", r.stderr)

    def test_the_name_of_a_removed_class_fails(self):
        self.assertEqual(self.run_on(dex("dev.glassworks.vitro.Unused")).returncode, 1)

    def test_kotlins_note_of_an_anonymous_class_passes_and_a_nested_class_fails(self):
        self.assertEqual(self.run_on(dex("dev.glassworks.vitro.Check$names$1")).returncode, 0)
        self.assertEqual(self.run_on(dex("dev.glassworks.vitro.Check$Part")).returncode, 1)

    def test_a_text_that_only_has_the_name_in_it_passes(self):
        self.assertEqual(self.run_on(dex("in dev.glassworks.vitro.cards.TileCardView: boom")).returncode, 0)

    def test_a_bundle_without_a_mapping_or_dex_fails(self):
        self.assertIn("built without R8", self.run_on(dex("a"), mapping=None).stderr)
        self.assertIn("no DEX files", self.run_on().stderr)


if __name__ == "__main__":
    unittest.main()

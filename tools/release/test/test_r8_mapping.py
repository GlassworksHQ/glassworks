"""tools/release/r8-mapping.py: an R8 mapping where Vitro's code stayed in Vitro's classes passes; one where a Vitro
method was inlined or merged into another package's class fails, naming it.

Run from the repo root: python3 -m unittest discover -s tools/release/test -v
"""
import pathlib
import subprocess
import sys
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[3]
SCRIPT = ROOT / "tools/release/r8-mapping.py"
HEAD = '# compiler: R8\n# compiler_version: 9.3.3\n# min_api: 26\n# pg_map_id: 0f1e2d3\n'

KEPT = HEAD + """dev.glassworks.MainActivity -> dev.glassworks.MainActivity:
# {"id":"sourceFile","fileName":"MainActivity.kt"}
    1:4:void onCreate(android.os.Bundle):120:123 -> onCreate
    5:5:void dev.glassworks.Helper.tidy():40:40 -> onCreate
    java.lang.String tag -> a
dev.glassworks.engine.vitro.VitroEngine -> dev.glassworks.engine.vitro.a:
    1:3:void load(java.lang.String):88:90 -> a
    4:4:void dev.glassworks.engine.vitro.cards.TileCardView.blink():12:12 -> a
    5:5:void kotlin.jvm.internal.Intrinsics.checkNotNull(java.lang.Object):0:0 -> a
"""

KEPT += """androidx.collection.ScatterMap -> R8$$REMOVED$$CLASS$$1:
"""

MOVED = KEPT + """androidx.media3.exoplayer.Lambda10 -> c.d:
    1:2:void run():0:0 -> run
    3:6:void dev.glassworks.engine.vitro.VitroEngine$VitroPage.signInChanged():201:204 -> run
    7:7:void dev.glassworks.engine.vitro.VitroEngine$VitroPage.signInChanged():205:205 -> run
dev.glassworks.MainActivity$$ExternalSyntheticLambda63 -> e.f:
    1:1:void dev.glassworks.engine.vitro.cards.TileCardView.access$getTimerBlink$p(dev.glassworks.engine.vitro.cards.TileCardView):0:0 -> a
"""


class R8MappingTest(unittest.TestCase):
    def run_on(self, text):
        with tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False, encoding="utf-8") as f:
            f.write(text)
        try:
            return subprocess.run([sys.executable, str(SCRIPT), "--kept", "dev.glassworks.engine.vitro", f.name],
                                  capture_output=True, text=True)
        finally:
            pathlib.Path(f.name).unlink()

    def test_vitro_code_in_vitro_classes_passes(self):
        r = self.run_on(KEPT)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("ok: R8 mapping", r.stdout)

    def test_a_vitro_method_in_another_package_fails_and_is_named_once(self):
        r = self.run_on(MOVED)
        self.assertEqual(r.returncode, 1)
        self.assertIn("2 method(s) of dev.glassworks.engine.vitro", r.stderr)
        self.assertIn("androidx.media3.exoplayer.Lambda10 <= dev.glassworks.engine.vitro.VitroEngine$VitroPage.signInChanged", r.stderr)
        self.assertIn("ExternalSyntheticLambda63 <= dev.glassworks.engine.vitro.cards.TileCardView.access$getTimerBlink$p", r.stderr)

    def test_a_class_moved_into_no_package_fails(self):
        r = self.run_on(KEPT + "org.yaml.snakeyaml.TypeDescription -> o52:\n    void <clinit>():0:0 -> <clinit>\n")
        self.assertEqual(r.returncode, 1)
        self.assertIn("1 class(es) moved out of their package", r.stderr)
        self.assertIn("org.yaml.snakeyaml.TypeDescription -> o52", r.stderr)

    def test_a_class_moved_into_another_named_package_fails(self):
        for line in ("dev.glassworks.engine.vitro.cards.TileCardView -> dev.glassworks.a:",
                     "dev.glassworks.shards.ShardHost -> dev.glassworks.manage.b:"):
            with self.subTest(line=line):
                r = self.run_on(KEPT + line + "\n    void blink():12:12 -> a\n")
                self.assertEqual(r.returncode, 1)
                self.assertIn("1 class(es) moved out of their package", r.stderr)
                self.assertIn(line.rstrip(":"), r.stderr)

    def test_a_file_r8_didnt_write_fails(self):
        r = self.run_on("dev.glassworks.MainActivity -> a:\n")
        self.assertEqual(r.returncode, 1)
        self.assertIn("not an R8 mapping", r.stderr)


if __name__ == "__main__":
    unittest.main()

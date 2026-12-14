"""tools/release/check-lib-deps.py: a library's dev.glassworks dependencies must be released, as the code it was built
against. Runs on a throwaway git repository in a temporary folder.

Run from the repo root: python3 -m unittest discover -s tools/release/test -v
"""
import pathlib
import subprocess
import sys
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[3]
SCRIPT = ROOT / "tools/release/check-lib-deps.py"

POM = """<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <groupId>dev.glassworks</groupId><artifactId>shard-sdk</artifactId><version>0.1.0</version>
  <dependencies>
    <dependency><groupId>dev.glassworks</groupId><artifactId>esphome-api</artifactId><version>0.2.0</version></dependency>
    <dependency><groupId>org.jetbrains.kotlin</groupId><artifactId>kotlin-stdlib</artifactId><version>2.1.21</version></dependency>
  </dependencies>
</project>
"""


class CheckLibDeps(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.repo = pathlib.Path(self.dir.name)
        self.git("init", "-q")
        self.write("libs/esphome-api/src/main/kotlin/Api.kt", "class Api\n")
        self.write("libs/esphome-api/api/esphome-api.api", "public final class Api {}\n")
        self.write("libs/esphome-api/README.md", "esphome-api\n")
        self.commit("esphome-api 0.2.0")
        self.pom = self.repo / "shard-sdk.pom"
        self.pom.write_text(POM)

    def tearDown(self):
        self.dir.cleanup()

    def git(self, *args):
        subprocess.run(["git", "-C", str(self.repo), "-c", "user.name=t", "-c", "user.email=t@example.com", *args],
                       check=True, capture_output=True)

    def write(self, path, text):
        f = self.repo / path
        f.parent.mkdir(parents=True, exist_ok=True)
        f.write_text(text)

    def commit(self, message):
        self.git("add", "-A")
        self.git("commit", "-q", "-m", message)

    def run_check(self):
        return subprocess.run([sys.executable, str(SCRIPT), str(self.pom), "--repo", str(self.repo)],
                              capture_output=True, text=True)

    def test_a_dependency_never_released_fails(self):
        r = self.run_check()
        self.assertEqual(r.returncode, 1)
        self.assertIn("esphome-api 0.2.0: no tag libs/esphome-api/v0.2.0", r.stderr)

    def test_the_released_code_passes_and_docs_may_change(self):
        self.git("tag", "libs/esphome-api/v0.2.0")
        self.write("libs/esphome-api/README.md", "esphome-api, better words\n")
        self.commit("docs")
        r = self.run_check()
        self.assertEqual(r.returncode, 0, r.stderr)

    def test_code_changed_since_the_release_fails(self):
        self.git("tag", "libs/esphome-api/v0.2.0")
        self.write("libs/esphome-api/src/main/kotlin/Api.kt", "class Api { fun invoke() {} }\n")
        self.commit("esphome-api: invoke")
        r = self.run_check()
        self.assertEqual(r.returncode, 1)
        self.assertIn("changed since libs/esphome-api/v0.2.0", r.stderr)
        self.assertIn("libs/esphome-api/src/main/kotlin/Api.kt", r.stderr)


if __name__ == "__main__":
    unittest.main()

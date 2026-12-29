"""tools/release/check-lib-deps.py: every dev.glassworks library a release reaches, directly or through another, must be
released, as the artifact it was built against. Runs on a throwaway git repository in a temporary folder.

Run from the repo root: python3 -m unittest discover -s tools/release/test -v
"""
import pathlib
import subprocess
import sys
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / "tools"))
import scratch_git  # noqa: E402

scratch_git.leave_the_real_one()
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

ESPHOME_BUILD = """dependencies {
    implementation(project(":zip-listing"))
    testImplementation(project(":test-only"))
}
"""


class CheckLibDeps(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.repo = pathlib.Path(self.dir.name)
        self.git("init", "-q")
        self.write("libs/zip-listing/gradle.properties", "version=0.1.0\n")
        self.write("libs/zip-listing/src/main/kotlin/Zip.kt", "class Zip\n")
        self.write("libs/test-only/gradle.properties", "version=0.1.0\n")
        self.write("libs/esphome-api/gradle.properties", "version=0.2.0\n")
        self.write("libs/esphome-api/build.gradle.kts", ESPHOME_BUILD)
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

    def release_both(self):
        self.git("tag", "libs/esphome-api/v0.2.0")
        self.git("tag", "libs/zip-listing/v0.1.0")

    def run_check(self, *extra):
        return subprocess.run([sys.executable, str(SCRIPT), str(self.pom), "--repo", str(self.repo), *extra],
                              capture_output=True, text=True)

    def test_dependencies_in_the_same_batch_pass_while_others_still_fail(self):
        # Neither esphome-api nor zip-listing is tagged yet: including only esphome-api still fails on zip-listing.
        r = self.run_check("--in-batch", "esphome-api")
        self.assertEqual(r.returncode, 1)
        self.assertIn("zip-listing 0.1.0: no tag libs/zip-listing/v0.1.0", r.stderr)
        self.assertNotIn("esphome-api", r.stderr)
        # Including both lets the whole bundle pass together.
        r = self.run_check("--in-batch", "esphome-api", "zip-listing")
        self.assertEqual(r.returncode, 0, r.stderr)

    def test_what_the_plugin_runs_must_be_released_too(self):
        self.release_both()
        self.write("libs/shard-studio/gradle.properties", "version=0.3.0\n")
        self.commit("shard-studio 0.3.0")
        self.assertEqual(self.run_check().returncode, 0)
        self.pom.write_text(POM.replace("<artifactId>shard-sdk<", "<artifactId>shard-gradle-plugin<"))
        r = self.run_check()
        self.assertEqual(r.returncode, 1)
        self.assertIn("shard-studio 0.3.0: no tag libs/shard-studio/v0.3.0", r.stderr)

    def test_a_dependency_never_released_fails(self):
        r = self.run_check()
        self.assertEqual(r.returncode, 1)
        self.assertIn("esphome-api 0.2.0: no tag libs/esphome-api/v0.2.0", r.stderr)

    def test_the_released_code_passes_and_docs_may_change(self):
        self.release_both()
        self.write("libs/esphome-api/README.md", "esphome-api, better words\n")
        self.commit("docs")
        r = self.run_check()
        self.assertEqual(r.returncode, 0, r.stderr)

    def test_code_changed_since_the_release_fails(self):
        self.release_both()
        self.write("libs/esphome-api/src/main/kotlin/Api.kt", "class Api { fun invoke() {} }\n")
        self.commit("esphome-api: invoke")
        r = self.run_check()
        self.assertEqual(r.returncode, 1)
        self.assertIn("changed since libs/esphome-api/v0.2.0", r.stderr)
        self.assertIn("libs/esphome-api/src/main/kotlin/Api.kt", r.stderr)

    def test_a_build_file_changed_since_the_release_fails(self):
        self.release_both()
        self.write("libs/esphome-api/build.gradle.kts",
                   ESPHOME_BUILD.replace("}\n", '    implementation("org.bouncycastle:bcprov-jdk18on:1.81")\n}\n'))
        self.commit("esphome-api: a newer Bouncy Castle")
        r = self.run_check()
        self.assertEqual(r.returncode, 1)
        self.assertIn("libs/esphome-api/build.gradle.kts", r.stderr)

    def test_a_library_reached_through_another_is_checked_too(self):
        self.release_both()
        self.write("libs/zip-listing/src/main/kotlin/Zip.kt", "class Zip { fun entries() {} }\n")
        self.commit("zip-listing: entries")
        r = self.run_check()
        self.assertEqual(r.returncode, 1)
        self.assertIn("zip-listing 0.1.0: changed since libs/zip-listing/v0.1.0", r.stderr)
        self.assertNotIn("esphome-api 0.2.0", r.stderr)

    def test_a_test_only_dependency_is_not_followed(self):
        self.release_both()
        r = self.run_check()
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertNotIn("test-only", r.stdout + r.stderr)


if __name__ == "__main__":
    unittest.main()

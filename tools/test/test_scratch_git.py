"""tools/scratch_git.py, and that every test that makes a git repository uses it (#3949)."""
import os
import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
import scratch_git  # noqa: E402

scratch_git.leave_the_real_one()
MAKES_A_REPO = re.compile(r"""\bgit init\b|\(\[?["']init["']|git["'], ["']init["']|\w+, ["']init["'], ["']-q["']""")


class ScratchGitTest(unittest.TestCase):
    def test_a_test_with_git_dir_set_leaves_that_repository_alone(self):
        with tempfile.TemporaryDirectory() as tmp:
            real = Path(tmp, "real")
            subprocess.run(["git", "init", "-q", str(real)], check=True)
            subprocess.run(["git", "-C", str(real), "config", "user.name", "Real"], check=True)

            def state():
                return {str(p.relative_to(real)): p.read_bytes() for p in sorted(real.rglob("*")) if p.is_file()}
            before = state()
            env = {**os.environ, "GIT_DIR": str(real / ".git"), "GIT_WORK_TREE": str(real), "GIT_INDEX_FILE": str(real / ".git/index")}
            name = "test_affected.ChooseTest.test_ref_provenance_only_paths_reads_real_git_diffs"  # the one that did it
            run = subprocess.run([sys.executable, "-m", "unittest", name], cwd=ROOT / "tools/vitro-parity/test", env=env,
                                 capture_output=True, text=True)
            self.assertEqual(run.returncode, 0, run.stderr)
            self.assertEqual(state(), before)

    def test_every_test_that_makes_a_repository_leaves_the_real_one(self):
        made = []
        for path in sorted([*ROOT.glob("tools/**/test/*"), *ROOT.glob("frames/*/tools/**/test/*"), *ROOT.glob("branding/**/test/*")]):
            if path.suffix not in (".py", ".mjs") or "node_modules" in path.parts:
                continue
            text = path.read_text(encoding="utf-8")
            if not MAKES_A_REPO.search(text):
                continue
            made.append(path.name)
            safe = "scratch_git.leave_the_real_one()" if path.suffix == ".py" else "if (name.startsWith('GIT_')) delete process.env[name]"
            with self.subTest(path=str(path.relative_to(ROOT))):
                self.assertIn(safe, text)
        for name in ("test_affected.py", "test_report_issues.py", "frontend-diff.test.mjs", "test_web_deploy.py",
                     "test_discord_blog.py", "test_tolgee.py", "test_check_lib_deps.py", "test_release_publish.py"):
            self.assertIn(name, made)


if __name__ == "__main__":
    unittest.main()

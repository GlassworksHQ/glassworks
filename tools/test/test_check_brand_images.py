"""Tests for tools/check-brand-images.py, on a made-up repo in a temporary folder and with a made-up site."""
import contextlib
import importlib.util
import io
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
import scratch_git  # noqa: E402

scratch_git.leave_the_real_one()
spec = importlib.util.spec_from_file_location('check_brand_images', HERE.parent / 'check-brand-images.py')
cb = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cb)

LIVE, OLD, NEW = (f'https://www.glassworks.dev/brand/{n}.svg' for n in ('live', 'old', 'new'))


class CheckBrandImagesTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.git('init', '-q')
        self.commit('README.md', f'![]({LIVE})\nwords\n![]({OLD}) as it was\n')

    def git(self, *args):
        subprocess.run(['git', '-c', 'user.name=T', '-c', 'user.email=t@example.com', '-c', 'commit.gpgsign=false', *args],
                       cwd=self.root, check=True, capture_output=True)

    def commit(self, name, text):
        (self.root / name).write_text(text, encoding='utf-8')
        self.git('add', '-A')
        self.git('commit', '-qm', name)

    def check(self, *args, missing=(OLD, NEW)):
        out = io.StringIO()
        with patch.object(cb, 'ROOT', self.root), patch.object(cb, 'status', lambda u: (404 if u in missing else 200, None)), \
                contextlib.redirect_stdout(out):
            return cb.main(list(args)), out.getvalue()

    def test_a_missing_image_fails_a_full_check(self):
        code, out = self.check()
        self.assertEqual(code, 1)
        self.assertIn(f'{OLD}: not on glassworks.dev (404); used in README.md', out)
        self.assertNotIn('::warning::', out)
        self.assertEqual(self.check(missing=())[0], 0)

    def test_a_pull_request_that_leaves_the_line_alone_is_only_warned(self):
        self.commit('README.md', f'![]({LIVE})\nother words\n![]({OLD}) as it was\n')
        code, out = self.check('--added-since', 'HEAD^1')
        self.assertEqual(code, 0)
        self.assertIn(f"::warning::Not this change's: {OLD}: not on glassworks.dev", out)

    def test_a_pull_request_that_adds_or_changes_the_line_fails(self):
        self.commit('b.md', f'![]({NEW})\n')
        code, out = self.check('--added-since', 'HEAD^1')
        self.assertEqual(code, 1)
        self.assertRegex(out, rf'(?m)^{NEW}: not on')
        self.assertIn(f"Not this change's: {OLD}", out)
        self.commit('README.md', f'![]({LIVE})\nwords\n![]({OLD}) in other words\n')
        self.assertEqual(self.check('--added-since', 'HEAD^1')[0], 1)

    def test_a_line_taken_away_or_a_live_image_does_not_fail(self):
        self.commit('README.md', f'![]({OLD}) as it was\n![]({LIVE}) again\n')
        self.assertEqual(self.check('--added-since', 'HEAD^1')[0], 0)

    def test_a_base_it_cannot_read_is_an_error(self):
        with self.assertRaises(subprocess.CalledProcessError):
            self.check('--added-since', 'nowhere')

    def test_ci_checks_everything_but_on_a_pull_request(self):
        yml = (HERE.parents[1] / '.github/workflows/pr.yml').read_text(encoding='utf-8')
        self.assertIn("check-brand-images.py ${{ github.event_name == 'pull_request' && '--added-since HEAD^1' || '' }}\n", yml)
        scripts = yml.split('\n  scripts:\n', 1)[1].split('- name:', 1)[0]
        self.assertIn('          fetch-depth: 2\n', scripts)


if __name__ == '__main__':
    unittest.main()

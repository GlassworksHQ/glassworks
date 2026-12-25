"""Tests for tools/check-brand-images.py, on made-up Markdown in a temporary folder and with a made-up site."""
import contextlib
import importlib.util
import io
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

HERE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location('check_brand_images', HERE.parent / 'check-brand-images.py')
cb = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cb)

LIVE, OLD, NEW = (f'https://www.glassworks.dev/brand/{n}.svg' for n in ('live', 'old', 'new'))


class CheckBrandImagesTest(unittest.TestCase):
    def check(self, *args, diff='', missing=(OLD, NEW)):
        out = io.StringIO()
        with tempfile.TemporaryDirectory() as tmp:
            page = Path(tmp) / 'README.md'
            page.write_text(f'![]({LIVE})\n![]({OLD}) as it was\n![]({NEW})\n', encoding='utf-8')
            with patch.object(cb, 'ROOT', Path(tmp)), patch.object(cb, 'status', lambda u: (404 if u in missing else 200, None)), \
                    patch.object(cb, 'markdown_diff', lambda commit: diff), contextlib.redirect_stdout(out):
                return cb.main([*args, str(page)]), out.getvalue()

    def test_a_missing_image_fails_a_full_check(self):
        code, out = self.check()
        self.assertEqual(code, 1)
        self.assertIn(f'{OLD}: not on glassworks.dev (404); used in README.md', out)
        self.assertNotIn('::warning::', out)
        self.assertEqual(self.check(missing=())[0], 0)

    def test_a_pull_request_that_leaves_the_line_alone_is_only_warned(self):
        for diff in ('', '@@ -4 +4 @@\n-words\n+other words\n', f'@@ -9 +8,0 @@\n-![]({OLD}) taken away here\n', f'@@ -1 +1 @@\n+![]({LIVE})\n'):
            code, out = self.check('--added-since', 'HEAD^1', diff=diff)
            self.assertEqual(code, 0, diff)
            self.assertIn(f"::warning::Not this change's: {OLD}: not on glassworks.dev", out)

    def test_a_pull_request_that_adds_or_changes_the_line_fails(self):
        code, out = self.check('--added-since', 'HEAD^1', diff=f'@@ -2,0 +3 @@\n+![]({NEW})\n')
        self.assertEqual(code, 1)
        self.assertRegex(out, rf'(?m)^{NEW}: not on')
        self.assertIn(f"Not this change's: {OLD}", out)
        changed = f'@@ -2 +2 @@\n-![]({OLD}) as it is\n+![]({OLD}) as it was\n'
        self.assertEqual(self.check('--added-since', 'HEAD^1', diff=changed)[0], 1)

    def test_ci_checks_everything_but_on_a_pull_request(self):
        yml = (HERE.parents[1] / '.github/workflows/pr.yml').read_text(encoding='utf-8')
        self.assertIn("check-brand-images.py ${{ github.event_name == 'pull_request' && '--added-since HEAD^1' || '' }}\n", yml)
        scripts = yml.split('\n  scripts:\n', 1)[1].split('- name:', 1)[0]
        self.assertIn('          fetch-depth: 2\n', scripts)


if __name__ == '__main__':
    unittest.main()

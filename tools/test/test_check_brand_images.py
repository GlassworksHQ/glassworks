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
    def check(self, *args, diff='', missing=(OLD, NEW), local_brand=(), changed_brand=()):
        out = io.StringIO()
        with tempfile.TemporaryDirectory() as tmp:
            page = Path(tmp) / 'README.md'
            page.write_text(f'![]({LIVE})\n![]({OLD}) as it was\n![]({NEW})\n', encoding='utf-8')
            brand_dir = Path(tmp) / 'site' / 'public' / 'brand'
            for name in local_brand:
                brand_dir.mkdir(parents=True, exist_ok=True)
                (brand_dir / name).write_text('<svg/>', encoding='utf-8')
            with patch.object(cb, 'ROOT', Path(tmp)), patch.object(cb, 'status', lambda u: (404 if u in missing else 200, None)), \
                    patch.object(cb, 'markdown_diff', lambda commit: diff), \
                    patch.object(cb, 'brand_diff', lambda commit: {f'site/public/brand/{n}' for n in changed_brand}), \
                    contextlib.redirect_stdout(out):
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

    def test_a_pull_request_that_adds_the_svg_and_its_link_passes_as_pending_deploy(self):
        diff = f'@@ -2,0 +3 @@\n+![]({NEW})\n'
        code, out = self.check('--added-since', 'HEAD^1', diff=diff, local_brand=('new.svg',), changed_brand=('new.svg',))
        self.assertEqual(code, 0, out)
        self.assertIn(f'{NEW}: pending deploy (added in site/public/brand/new.svg); used in README.md', out)
        self.assertIn('(1 pending deploy)', out)

    def test_an_existing_unchanged_local_svg_or_full_check_still_fails(self):
        diff = f'@@ -2,0 +3 @@\n+![]({NEW})\n'
        # Exists locally, but wasn't added or updated in this PR.
        self.assertEqual(self.check('--added-since', 'HEAD^1', diff=diff, local_brand=('new.svg',), changed_brand=())[0], 1)
        # Listed in git diff, but missing on disk.
        self.assertEqual(self.check('--added-since', 'HEAD^1', diff=diff, local_brand=(), changed_brand=('new.svg',))[0], 1)
        # Full check (main / nightly, without --added-since) still fails even when the SVG exists locally.
        self.assertEqual(self.check(local_brand=('new.svg', 'old.svg'), changed_brand=('new.svg', 'old.svg'))[0], 1)
        self.assertFalse(cb.pending_deploy('https://www.glassworks.dev/brand/..', {'site/public/brand/..'}))

    def test_a_url_with_extra_path_after_the_file_name_fails(self):
        for bad in (f'{NEW}/typo', f'{NEW}/brand/new.svg', f'{NEW}%2Ftypo'):
            out = io.StringIO()
            with tempfile.TemporaryDirectory() as tmp:
                page = Path(tmp) / 'README.md'
                page.write_text(f'![]({bad})\n', encoding='utf-8')
                brand_dir = Path(tmp) / 'site' / 'public' / 'brand'
                brand_dir.mkdir(parents=True)
                (brand_dir / 'new.svg').write_text('<svg/>', encoding='utf-8')
                diff = f'@@ -0,0 +1 @@\n+![]({bad})\n'
                with patch.object(cb, 'ROOT', Path(tmp)), patch.object(cb, 'status', lambda u: (404, None)), \
                        patch.object(cb, 'markdown_diff', lambda commit: diff), \
                        patch.object(cb, 'brand_diff', lambda commit: {'site/public/brand/new.svg'}), \
                        contextlib.redirect_stdout(out):
                    code = cb.main(['--added-since', 'HEAD^1', str(page)])
            self.assertEqual(code, 1, f'{bad}: {out.getvalue()}')
            self.assertIn(f'{bad}: not on glassworks.dev (404)', out.getvalue())

    def test_brand_diff_disables_rename_detection_so_git_mv_counts_as_added(self):
        seen = []

        class Result:
            stdout = 'site/public/brand/renamed.svg\n'

        def fake_run(cmd, **kwargs):
            seen.append(cmd)
            return Result()

        with patch.object(cb.subprocess, 'run', fake_run):
            got = cb.brand_diff('HEAD^1')
        self.assertEqual(got, {'site/public/brand/renamed.svg'})
        self.assertIn('--no-renames', seen[0])
        self.assertIn('--diff-filter=AM', seen[0])

    def test_ci_checks_everything_but_on_a_pull_request(self):
        yml = (HERE.parents[1] / '.github/workflows/pr.yml').read_text(encoding='utf-8')
        self.assertIn("check-brand-images.py ${{ github.event_name == 'pull_request' && '--added-since HEAD^1' || '' }}\n", yml)
        scripts = yml.split('\n  scripts:\n', 1)[1].split('- name:', 1)[0]
        self.assertIn('          fetch-depth: 2\n', scripts)


if __name__ == '__main__':
    unittest.main()

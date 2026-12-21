"""Unit tests for tools/check-repo-rules.py."""
import importlib.util
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location('check_repo_rules', ROOT / 'tools/check-repo-rules.py')
MOD = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MOD)


class CheckRepoRulesTest(unittest.TestCase):
    def test_repo_passes_all_rules(self):
        self.assertEqual(MOD.run_all(ROOT), [])

    def test_catches_unlisted_binary_and_allows_allowlisted(self):
        hits = MOD.check_no_vendor_binaries([
            'frames/lululemon-mirror/overlay/GlassworksFramework.apk',
            'frames/aqara-s1-plus/stock-boot.img',
            'vendor/foo.gbl',
        ])
        self.assertEqual(len(hits), 2)
        self.assertTrue(any('stock-boot.img' in h for h in hits))
        self.assertTrue(any('foo.gbl' in h for h in hits))

    def test_catches_mksh_bashisms_and_ignores_comments(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            p = root / 'frames/x/tools/root/bad.sh'
            p.parent.mkdir(parents=True)
            p.write_text(
                '#!/system/bin/sh\n'
                '# [[ fine in comment ]] [[:space:]]\n'
                'if [[ -n "$x" ]]; then\n'
                '  declare -a arr\n'
                '  x=${x#[[:space:]]}\n'
                'fi\n'
            )
            hits = MOD.check_mksh_scripts(root, ['frames/x/tools/root/bad.sh'])
            self.assertEqual(len(hits), 3)
            self.assertTrue(any('POSIX bracket class' in h for h in hits))

    def test_catches_oversized_agent_docs_and_non_symlink_claude_md(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            (root / 'AGENTS.md').write_text('x' * (MOD.ROOT_AGENTS_MAX_BYTES + 1))
            area = root / 'kiln/AGENTS.md'
            area.parent.mkdir(parents=True)
            area.write_text('x' * (MOD.AREA_AGENTS_MAX_BYTES + 1))
            (root / 'CLAUDE.md').write_text('# copy instead of symlink\n')
            hits = MOD.check_agent_docs(root, ['AGENTS.md', 'kiln/AGENTS.md', 'CLAUDE.md'])
            self.assertEqual(len(hits), 3)

    def test_catches_unpaired_brand_images_and_shields(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            p = root / 'README.md'
            p.write_text(
                '<img src="https://www.glassworks.dev/brand/banner-core-on-dark.svg">\n'
                '![](https://img.shields.io/badge/license-MIT-blue)\n'
            )
            hits = MOD.check_brand_markdown(root, ['README.md'])
            self.assertEqual(len(hits), 2)

    def test_catches_pr_ref_and_lab_date_in_user_docs(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            p = root / 'docs/getting-started.md'
            p.parent.mkdir(parents=True)
            p.write_text('See #240 for details (measured 2026-11-14).\n```sh\n#1234 in code fence is fine\n```\n')
            hits = MOD.check_user_docs_voice(root)
            self.assertEqual(len(hits), 2)

    def test_catches_hardcoded_kotlin_test_paths(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            p = root / 'core/src/test/java/dev/glassworks/FooTest.kt'
            p.parent.mkdir(parents=True)
            p.write_text(
                'val url = "../../evil.example"\n'
                'val f = File("frames/aqara-s1-plus/android/src/main/Foo.kt")\n'
                'val g = File("../../core/src/main/Bar.kt")\n'
            )
            hits = MOD.check_kotlin_test_paths(root, ['core/src/test/java/dev/glassworks/FooTest.kt'])
            self.assertEqual(len(hits), 2)

    def test_catches_binary_download_proxy_in_kiln_api(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            p = root / 'kiln/apps/kiln/src/app/api/apk/route.ts'
            p.parent.mkdir(parents=True)
            p.write_text('return new Response(buf, { headers: { "Content-Type": "application/vnd.android.package-archive" } });\n')
            hits = MOD.check_kiln_api_no_binary_proxy(root, ['kiln/apps/kiln/src/app/api/apk/route.ts'])
            self.assertEqual(len(hits), 1)


if __name__ == '__main__':
    unittest.main()

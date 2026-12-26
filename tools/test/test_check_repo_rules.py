"""Unit tests for tools/check-repo-rules.py."""
import importlib.util
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'tools'))
import scratch_git

scratch_git.leave_the_real_one()

SPEC = importlib.util.spec_from_file_location('check_repo_rules', ROOT / 'tools/check-repo-rules.py')
MOD = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MOD)


class CheckRepoRulesTest(unittest.TestCase):
    def test_changed_since_checks_tracked_edits_and_global_rules(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)

            MOD.git(root, 'init', '-q')
            (root / 'core').mkdir()
            (root / 'core/Test.kt').write_text(MOD.MPL_HEADER)
            (root / 'old.img').touch()
            (root / 'unchanged.img').touch()
            (root / 'docs').mkdir()
            (root / 'docs/manage.md').write_text('See #1234')
            MOD.git(root, 'add', '.')
            MOD.git(root, '-c', 'user.name=Test', '-c', 'user.email=test@example.invalid',
                    '-c', 'commit.gpgsign=false', 'commit', '-qm', 'base')
            MOD.git(root, 'mv', 'old.img', 'new name.img')
            (root / 'core/Test.kt').write_text('class Test')
            self.assertEqual(MOD.changed_files(root, 'HEAD'), ['core/Test.kt', 'new name.img'])
            hits = MOD.run_all(root, changed_since='HEAD')
            self.assertEqual({h.split(':')[0] for h in hits}, {'binaries', 'license', 'user-docs'})
            self.assertEqual(len(hits), 3)
            self.assertEqual(len(MOD.run_all(root)), 4)
            (root / 'unchanged.img').unlink()
            self.assertEqual(MOD.run_all(root, changed_since='HEAD'), MOD.run_all(root))
            self.assertEqual(len(MOD.run_all(root, changed_since='HEAD')), 4)
            MOD.git(root, 'add', '-u')
            self.assertEqual(len(MOD.run_all(root, changed_since='HEAD')), 3)
            with self.assertRaisesRegex(MOD.GitError, 'missing-revision'):
                MOD.changed_files(root, 'missing-revision')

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
            p = root / 'frame-agent/bad.sh'
            p.parent.mkdir(parents=True)
            p.write_text(
                '#!/system/bin/sh\n'
                '# [[ fine in comment ]] [[:space:]]\n'
                'if [[ -n "$x" ]]; then\n'
                '  declare -a arr\n'
                '  x=${x#[[:space:]]}\n'
                'fi\n'
            )
            hits = MOD.check_mksh_scripts(root, ['frame-agent/bad.sh'])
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

    def test_catches_core_files_without_a_license_header(self):
        ok = MOD.MPL_HEADER + '\npackage dev.glassworks.engine.vitro\n'
        texts = {
            'engines/engine-vitro/src/main/java/Ours.kt': (ok, 0),
            'engines/engine-vitro/src/main/java/Ported.kt': ('/* SPDX-License-Identifier: MIT\n *\n * Ported from a card. */\n\npackage x\n', 0),
            'engines/engine-vitro/src/main/java/Missing.kt': ('package x\n\n/** MIT is only mentioned here. */\nclass A\n', 1),
            'engines/engine-vitro-webrtc/src/main/java/Other.kt': ('/* A comment that names no license. */\npackage x\n', 1),
            'engines/engine-vitro/src/test/js/a.test.mjs': ('// A test.\n', 1),
            'engines/engine-vitro/src/main/java/Todo.kt': ('/* TODO: add an MIT license header. */\npackage x\n', 1),
            'engines/engine-vitro/src/main/java/TodoMpl.kt': ('/* TODO: add a Mozilla Public License header. */\npackage x\n', 1),
            'core/src/main/java/Core.kt': ('package x\n', 1),
            'panes/timers/src/main/java/Pane.kt': (ok, 0),
            'libs/ha/src/main/java/Lib.kt': ('package x\n', 0),
        }
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            for f, (text, hits) in texts.items():
                (root / f).parent.mkdir(parents=True, exist_ok=True)
                (root / f).write_text(text)
                self.assertEqual(len(MOD.check_core_license_headers(root, [f])), hits, f)
            self.assertEqual(MOD.check_core_license_headers(root, ['engines/engine-vitro/src/main/java/Deleted.kt']), [])


if __name__ == '__main__':
    unittest.main()

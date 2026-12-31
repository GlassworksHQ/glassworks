"""Signed APK test builds, using the repo's release lines and no signing key."""
import pathlib
import re
import sys
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / 'tools/release'))
import signed_build as build  # noqa: E402


class Selection(unittest.TestCase):
    def test_existing_pushes_still_build_everything(self):
        for name in ('fix', 'legacy', 'play-try', 'v0.4.3', 'all--fix'):
            self.assertEqual(('all', ''), build.select('test-build/' + name, ''))

    def test_version_prefix_builds_all_and_sets_only_the_s1_version(self):
        branch = 'test-build/v0.4.3--matter-thread-join'
        self.assertEqual(('all', '0.4.3'), build.select(branch, ''))
        self.assertEqual(('s1', '0.4.3'), build.select(branch, 's1'))

    def test_nested_branches_explain_the_signing_rule_before_building(self):
        for name in ('legacy/fix', 'v1.2.3/fix', 'generic--try/again', 'one/two'):
            with self.assertRaisesRegex(ValueError, 'release-signing.*test-build/legacy--.*test-build/v1.2.3--'):
                build.select('test-build/' + name, '')

    def test_scoped_pushes_accept_short_names_and_release_lines(self):
        for app, line in build.APPS.items():
            for name in (app, line):
                self.assertEqual((app, ''), build.select(f'test-build/{name}--try--again', ''))

    def test_dispatch_wins_even_for_all_and_an_unknown_branch_prefix(self):
        self.assertEqual(('all', ''), build.select('test-build/legacy--fix', 'all'))
        self.assertEqual(('legacy', ''), build.select('test-build/s1--fix', 'legacy'))
        self.assertEqual(('s1', ''), build.select('test-build/other--fix', 's1'))

    def test_unknown_app_cannot_fall_back_to_all_or_write_an_output(self):
        for name in ('legcy', 'v1.2', '$(whoami)', 'all\napp=s1'):
            with self.assertRaisesRegex(ValueError, 'Unknown app'):
                build.select('main', name)
            with self.assertRaisesRegex(ValueError, 'Unknown app'):
                build.select(f'test-build/{name}--fix', '')

    def test_dispatch_choices_match_the_selector(self):
        workflow = (ROOT / '.github/workflows/generic-test-build.yml').read_text(encoding='utf-8')
        choices = re.findall(r'^          - ([a-z0-9-]+)$', workflow.split('options:', 1)[1].split('      version:', 1)[0], re.M)
        self.assertEqual(['all', *[app for app in build.APPS if app != 's1']], choices)


class TestApks(unittest.TestCase):
    def rows(self, app, tags=(), version=''):
        return build.apks(app, tags, version, 'abc1234')

    def test_all_is_exactly_the_union_of_single_apps(self):
        singles = []
        for app, line in build.APPS.items():
            if app == 's1':
                continue
            rows = self.rows(app)
            self.assertEqual({line}, {r.line for r in rows})
            self.assertTrue(all(r.task.startswith(':') and r.source.endswith('.apk') for r in rows))
            singles.extend(rows)
        self.assertEqual(singles, self.rows('all'))
        with self.assertRaises(ValueError):
            self.rows('s1')

    def test_legacy_only_for_mirror_including_the_next_patch(self):
        rows = self.rows('legacy', ['generic-android-v2.0.0', 'generic-android-legacy-v1.99.99'])
        self.assertEqual(['glassworks-generic-legacy-test-1.99.99-arm64-v8a-abc1234.apk',
                          'glassworks-generic-legacy-test-2.0.0-arm64-v8a-abc1234.apk'], [r.apk for r in rows])
        self.assertEqual([19999, 20000], [r.code for r in rows])
        for r in rows:
            self.assertEqual((':generic-android:assembleLegacy', 23, 'yes'), (r.task, r.minimum, r.settings))

    def test_generic_each_abi_then_one_update_and_version_input_only_for_generic_and_legacy(self):
        tags = ['shelly-wall-display-xl-v0.4.0', 'shelly-wall-display-xl-v0.3.0']
        rows = self.rows('generic', tags, '1.2.99')
        self.assertEqual([('1.2.99', 'arm64-v8a'), ('1.2.99', 'armeabi-v7a'), ('1.3.0', 'arm64-v8a')],
                         [(r.version, r.abi) for r in rows])
        self.assertEqual('1.2.99', self.rows('legacy', tags, '1.2.99')[0].version)
        self.assertEqual('0.4.0', self.rows('shelly-xl', tags, '1.2.99')[0].version)
        self.assertEqual('0.1.0', self.rows('nspanel-pro-120')[0].version)

    def test_invalid_version_or_no_successor(self):
        for version in ('01.2.3', '1.100.0', '1.2.0-beta.1', '1.2.3\n', '9999.99.99'):
            with self.assertRaises(ValueError):
                self.rows('legacy', version=version)

    def test_empty_missing_or_unrequested_apk_fails(self):
        names = [r.apk for r in self.rows('legacy')]
        with tempfile.TemporaryDirectory() as tmp:
            dist = pathlib.Path(tmp)
            with self.assertRaises(ValueError):
                build.check_files([], dist)
            for name in names:
                with self.assertRaisesRegex(ValueError, name):
                    build.check_files(names, dist)
                (dist / name).touch()
            build.check_files(names, dist)
            (dist / 'extra.apk').touch()
            with self.assertRaisesRegex(ValueError, 'extra.apk'):
                build.check_files(names, dist)

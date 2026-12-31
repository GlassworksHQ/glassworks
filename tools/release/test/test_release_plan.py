"""tools/release/plan.py: given the frames' data, which app lines, frame releases and tags one Release run makes.

Runs on the repo's own frames, and on copies of them in a temporary folder with made-up changelogs. Touches
nothing else. Run from the repo root: python3 -m unittest discover -s tools/release/test -v
"""
import importlib.util
import json
import os
import pathlib
import re
import shutil
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[3]
spec = importlib.util.spec_from_file_location('plan', ROOT / 'tools/release/plan.py')
plan_mod = importlib.util.module_from_spec(spec)
spec.loader.exec_module(plan_mod)
PlanError = plan_mod.PlanError

MIRROR_VERSION_FILE = 'frames/lululemon-mirror/installer/src/image.ts'

CHANGELOGS = {
    'app': 'CHANGELOG.md',
    'generic': 'frames/generic-android/CHANGELOG.md',
    'shelly-x1i': 'frames/shelly-wall-display-x1i/CHANGELOG.md',
    'shelly-x1i-frame': 'frames/shelly-wall-display-x1i/FRAME-CHANGELOG.md',
    'shelly-x2i': 'frames/shelly-wall-display-x2i/CHANGELOG.md',
    'shelly-x2i-frame': 'frames/shelly-wall-display-x2i/FRAME-CHANGELOG.md',
    'shelly-xl': 'frames/shelly-wall-display-xl/CHANGELOG.md',
    'shelly-xl-frame': 'frames/shelly-wall-display-xl/FRAME-CHANGELOG.md',
    's1-frame': 'frames/aqara-s1-plus/FRAME-CHANGELOG.md',
    'mirror-frame': 'frames/lululemon-mirror/FRAME-CHANGELOG.md',
    'mirror11-frame': 'frames/lululemon-mirror-1.1/FRAME-CHANGELOG.md',
    'nspanel-frame': 'frames/sonoff-nspanel-pro-120/FRAME-CHANGELOG.md',
    'nspanel': 'frames/sonoff-nspanel-pro-120/CHANGELOG.md',
    'nspanel-gen2-frame': 'frames/sonoff-nspanel-pro-gen2/FRAME-CHANGELOG.md',
    'nspanel-gen2': 'frames/sonoff-nspanel-pro-gen2/CHANGELOG.md',
    'dahua-vth-frame': 'frames/dahua-vth5341g/FRAME-CHANGELOG.md',
    'dahua-vth': 'frames/dahua-vth5341g/CHANGELOG.md',
}


def by(p, kind, name):
    return next(i for i in p['items'] if i['kind'] == kind and i['name'] == name)


def due(p):
    return {(i['kind'], i['name']) for i in p['items'] if i['status'] == 'due'}


def s1_marked_latest():
    """The committed S1 line's `latest` (false for now, 1.0.0 included, docs/releasing.md#tags)."""
    data = json.loads((ROOT / 'frames/aqara-s1-plus/design/frame.json').read_text())
    return bool(data['release']['lines']['aqara-s1-plus'].get('latest'))


class Fixture(unittest.TestCase):
    """A copy of the repo's frames (design/frame.json only) and changelogs with the sections a test gives."""

    def setUp(self):
        self.root = pathlib.Path(tempfile.mkdtemp(prefix='release-plan-'))
        self.addCleanup(shutil.rmtree, self.root)
        for f in ROOT.glob('frames/*/design/frame.json'):
            d = self.root / f.relative_to(ROOT)
            d.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy(f, d)
        (self.root / 'tools/release').mkdir(parents=True)
        shutil.copy(ROOT / 'tools/release/changelog-section.sh', self.root / 'tools/release/')
        self.sections()
        self.mirror_version('1.0.0')

    def mirror_version(self, version):
        """Kiln's Mirror recipe, as committed, with MIRROR_FRAME at `version`: what freshly flashed Mirrors report."""
        text = (ROOT / MIRROR_VERSION_FILE).read_text()
        text, n = re.subn(r"(MIRROR_FRAME = \{ id: 'lululemon-mirror', version: ')[^']*(')", rf'\g<1>{version}\g<2>', text)
        self.assertEqual(1, n, 'MIRROR_FRAME is no longer declared as the plan reads it')
        p = self.root / MIRROR_VERSION_FILE
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(text)

    def sections(self, **versions):
        """Each changelog with an Unreleased section and a [<version>] section for the versions given (by key)."""
        for key, path in CHANGELOGS.items():
            text = '# Changelog\n\n## [Unreleased]\n\n- Something new.\n'
            for v in versions.get(key.replace('-', '_'), ()):
                text += f'\n## [{v}] - 2026-11-21\n\n**{key} {v}.** One line.\n'
            p = self.root / path
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(text)

    def frame(self, fid, data):
        p = self.root / 'frames' / fid / 'design/frame.json'
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(json.dumps(dict({'id': fid, 'abis': ['arm64-v8a']}, **data)))

    def edit(self, fid, change):
        p = self.root / 'frames' / fid / 'design/frame.json'
        data = json.loads(p.read_text())
        change(data)
        p.write_text(json.dumps(data))

    def plan(self, version='1.0.0', **kw):
        return plan_mod.plan(self.root, version, **kw)


class TheRepoFrames(unittest.TestCase):
    """The frames as committed: what they ship, and that the names stay the ones panels and Kiln read."""

    def setUp(self):
        self.frames = plan_mod.read_frames(ROOT)
        self.lines, self.users, self.frame_rel = plan_mod.lines_and_frames(self.frames)

    def test_three_app_lines_each_built_once(self):
        self.assertEqual(['aqara-s1-plus', 'dahua-vth5341g', 'generic-android', 'generic-android-legacy', 'shelly-wall-display-x1i',
                          'shelly-wall-display-x2i', 'shelly-wall-display-xl', 'sonoff-nspanel-pro-120', 'sonoff-nspanel-pro-gen2'], sorted(self.lines))
        self.assertEqual(['aqara-s1-plus'], self.users['aqara-s1-plus'])
        self.assertEqual(['dahua-vth5341g'], self.users['dahua-vth5341g'])
        self.assertEqual(['amazon-fire-tablet', 'apolosign-calendar', 'generic-android', 'google-pixel-tablet', 'lululemon-mirror-1.1', 'meta-portal', 'meta-portal-go', 'meta-portal-plus', 'samsung-galaxy-tab-a-10-1-2016', 'samsung-galaxy-tab-a-10-1-2019'], self.users['generic-android'])
        self.assertEqual(['generic-android', 'lululemon-mirror'], self.users['generic-android-legacy'])
        self.assertEqual(['shelly-wall-display-x1i'], self.users['shelly-wall-display-x1i'])
        self.assertEqual(['shelly-wall-display-x2i'], self.users['shelly-wall-display-x2i'])
        self.assertEqual(['shelly-wall-display-xl'], self.users['shelly-wall-display-xl'])
        self.assertEqual(['sonoff-nspanel-pro-120'], self.users['sonoff-nspanel-pro-120'])
        self.assertEqual(['sonoff-nspanel-pro-gen2'], self.users['sonoff-nspanel-pro-gen2'])

    def test_the_frame_releases(self):
        self.assertEqual({'aqara-s1-plus': 'signed', 'dahua-vth5341g': 'signed', 'lululemon-mirror': 'notice', 'lululemon-mirror-1.1': 'signed',
                          'shelly-wall-display-x1i': 'signed', 'shelly-wall-display-x2i': 'signed', 'shelly-wall-display-xl': 'signed',
                          'sonoff-nspanel-pro-120': 'signed', 'sonoff-nspanel-pro-gen2': 'signed'},
                         {k: v['bundle'] for k, v in self.frame_rel.items()})
        self.assertEqual('frames/lululemon-mirror/FRAME-CHANGELOG.md', self.frame_rel['lululemon-mirror']['changelog'])
        self.assertTrue((ROOT / self.frame_rel['lululemon-mirror']['changelog']).is_file())
        s1 = self.frame_rel['aqara-s1-plus']
        for k in ('script', 'pubkey', 'keyring', 'changelog'):
            self.assertTrue((ROOT / s1[k]).is_file(), s1[k])
        self.assertIn('Frame update', s1['note'])  # how panels install the zip: the summary says so
        xl = self.frame_rel['shelly-wall-display-xl']
        for k in ('script', 'keyring', 'changelog'):
            self.assertTrue((ROOT / xl[k]).is_file(), xl[k])
        self.assertEqual(s1['keyring'], xl['keyring'])
        self.assertNotIn('pubkey', xl)
        self.assertIn('Frame update', xl['note'])
        # the NSPanel Pro 120's bundle runs no app line of its own yet, so it names no needsApp
        ns = self.frame_rel['sonoff-nspanel-pro-120']
        for k in ('script', 'keyring', 'changelog'):
            self.assertTrue((ROOT / ns[k]).is_file(), ns[k])
        self.assertEqual(s1['keyring'], ns['keyring'])
        self.assertNotIn('pubkey', ns)
        self.assertNotIn('needsApp', ns)
        self.assertIn('Frame update', ns['note'])

    def test_the_s1_keyring_pairs_the_release_key_first(self):
        # #1430: line 1 is the CI pair, so its Ed25519 half is the key every boot image already trusts.
        s1 = self.frame_rel['aqara-s1-plus']
        lines = (ROOT / s1['keyring']).read_text().splitlines()
        self.assertTrue(1 <= len(lines) <= 4, 'glassworks_verify --hybrid takes 1 to 4 pairs')
        for l in lines:
            self.assertRegex(l, r'^[0-9a-f]{64} [0-9a-f]{64}$')
        self.assertEqual((ROOT / s1['pubkey']).read_text().strip(), lines[0].split()[0])
        self.assertEqual(len(lines), len({l.split()[1] for l in lines}), 'each pair has its own SLH-DSA key')
        p = plan_mod.plan(ROOT, '1.2.3', dry_run=True)
        item = next(i for i in p['items'] if (i['kind'], i['name']) == ('frame', 'aqara-s1-plus'))
        self.assertEqual(s1['keyring'], item['keyring'])

    def test_a_signed_frame_may_name_only_a_keyring(self):
        # #1432: the Shelly XL is hybrid from day one, with no Ed25519-only key of its own.
        frames = {'x': {'agent': {'capabilities': ['frame-bundle']},
                        'release': {'frame': {'bundle': 'signed', 'title': 't', 'changelog': 'c', 'script': 's',
                                              'keyring': 'k', 'assets': ['a.zip']}}}}
        self.assertEqual('k', plan_mod.lines_and_frames(frames)[2]['x']['keyring'])
        frames['x']['release']['frame'].pop('keyring')
        with self.assertRaises(plan_mod.PlanError):
            plan_mod.lines_and_frames(frames)

    def test_every_signed_frame_has_executable_script_valid_keys_and_root_loader_files(self):
        # Repo-wide invariant: no frame can ship a signed release.frame without its script, keys and root loader files.
        signed = [fid for fid, fr in self.frame_rel.items() if fr['bundle'] == 'signed']
        self.assertTrue(len(signed) >= 2, signed)
        for fid in signed:
            fr = self.frame_rel[fid]
            script = ROOT / fr['script']
            self.assertTrue(script.is_file(), f'{fid}: missing {fr["script"]}')
            self.assertTrue(os.access(script, os.X_OK), f'{fid}: {fr["script"]} is not executable')
            self.assertTrue((ROOT / fr['changelog']).is_file(), f'{fid}: missing {fr["changelog"]}')
            if fr.get('keyring'):
                with (ROOT / fr['keyring']).open(encoding='utf-8', newline='') as f:
                    raw = f.read()
                self.assertNotIn('\r', raw, f'{fid}: CRLF in {fr["keyring"]}')
                lines = raw.splitlines()
                self.assertTrue(1 <= len(lines) <= 4, f'{fid}: {fr["keyring"]} must have 1 to 4 lines')
                for line in lines:
                    self.assertRegex(line, r'^[0-9a-f]{64} [0-9a-f]{64}$', f'{fid}: bad keyring line')
                self.assertEqual(len(lines), len({line.split()[1] for line in lines}), f'{fid}: reused SLH-DSA key')
            rc = ROOT / 'frames' / fid / 'tools/root/glassworks.rc'
            self.assertTrue(rc.is_file(), f'{fid}: missing {rc}')
            self.assertRegex(rc.read_text(), r'(?m)^\s*service\s+\S+.*glassworks_loader\.sh\s+install\b',
                             f'{fid}: glassworks.rc lacks the bundle install service')
            frame_sh = ROOT / 'frames' / fid / 'tools/root/glassworks_frame.sh'
            self.assertTrue(frame_sh.is_file(), f'{fid}: missing {frame_sh}')
            sh_text = frame_sh.read_text()
            self.assertRegex(sh_text, rf'(?m)^FRAME_ID={re.escape(fid)}$')
            self.assertRegex(sh_text, r'(?m)^BOOT_FRAME_VERSION=\d+\.\d+\.\d+$')

    def test_the_mirror_names_where_kiln_sets_its_frame_version(self):
        mirror = self.frame_rel['lululemon-mirror']
        self.assertEqual(MIRROR_VERSION_FILE, mirror['versionFile'])
        # The declaration the plan reads is the one Kiln writes into build.prop (image.test.ts checks that part).
        v = plan_mod.device_version(ROOT, 'lululemon-mirror', mirror['versionFile'])
        self.assertRegex(v, r'^\d+\.\d+\.\d+(-dev)?$')
        # The S1 sets its frame version from the signed bundle at boot: nothing in the repo to compare.
        self.assertNotIn('versionFile', self.frame_rel['aqara-s1-plus'])

    def test_tags_and_assets_are_the_ones_panels_and_kiln_read(self):
        p = plan_mod.plan(ROOT, '1.2.3', dry_run=True)
        tags = {(i['kind'], i['name']): i['tag'] for i in p['items']}
        self.assertEqual({
            ('line', 'aqara-s1-plus'): 'aqara-s1-plus-v1.2.3',
            ('line', 'dahua-vth5341g'): 'dahua-vth5341g-v1.2.3',
            ('line', 'generic-android'): 'generic-android-v1.2.3',
            ('line', 'generic-android-legacy'): 'generic-android-legacy-v1.2.3',
            ('line', 'shelly-wall-display-x1i'): 'shelly-wall-display-x1i-v1.2.3',
            ('line', 'shelly-wall-display-x2i'): 'shelly-wall-display-x2i-v1.2.3',
            ('line', 'shelly-wall-display-xl'): 'shelly-wall-display-xl-v1.2.3',
            ('line', 'sonoff-nspanel-pro-120'): 'sonoff-nspanel-pro-120-v1.2.3',
            ('line', 'sonoff-nspanel-pro-gen2'): 'sonoff-nspanel-pro-gen2-v1.2.3',
            ('frame', 'aqara-s1-plus'): 'frames/aqara-s1-plus/v1.2.3',
            ('frame', 'dahua-vth5341g'): 'frames/dahua-vth5341g/v1.2.3',
            ('frame', 'lululemon-mirror'): 'frames/lululemon-mirror/v1.2.3',
            ('frame', 'lululemon-mirror-1.1'): 'frames/lululemon-mirror-1.1/v1.2.3',
            ('frame', 'shelly-wall-display-x1i'): 'frames/shelly-wall-display-x1i/v1.2.3',
            ('frame', 'shelly-wall-display-x2i'): 'frames/shelly-wall-display-x2i/v1.2.3',
            ('frame', 'shelly-wall-display-xl'): 'frames/shelly-wall-display-xl/v1.2.3',
            ('frame', 'sonoff-nspanel-pro-120'): 'frames/sonoff-nspanel-pro-120/v1.2.3',
            ('frame', 'sonoff-nspanel-pro-gen2'): 'frames/sonoff-nspanel-pro-gen2/v1.2.3',
        }, tags)
        # = Releases.kt: ApkAbi.apkName for the S1 app, ReleaseLine.apkName for the generic lines.
        self.assertEqual(['s1-kiosk-arm64-v8a-1.2.3.apk', 's1-kiosk-arm64-v8a-1.2.3.apk.sha256',
                          's1-kiosk-1.2.3.apk', 's1-kiosk-1.2.3.apk.sha256'],
                         by(p, 'line', 'aqara-s1-plus')['assets'])
        for line in ('generic-android', 'generic-android-legacy'):
            self.assertEqual([f'glassworks-{line}-arm64-v8a-1.2.3.apk', f'glassworks-{line}-arm64-v8a-1.2.3.apk.sha256',
                              f'glassworks-{line}-armeabi-v7a-1.2.3.apk', f'glassworks-{line}-armeabi-v7a-1.2.3.apk.sha256'],
                             by(p, 'line', line)['assets'])
        self.assertEqual(['glassworks-shelly-wall-display-xl-arm64-v8a-1.2.3.apk',
                          'glassworks-shelly-wall-display-xl-arm64-v8a-1.2.3.apk.sha256'],
                         by(p, 'line', 'shelly-wall-display-xl')['assets'])
        self.assertEqual(['glassworks-sonoff-nspanel-pro-120-arm64-v8a-1.2.3.apk', 'glassworks-sonoff-nspanel-pro-120-arm64-v8a-1.2.3.apk.sha256'],
                         by(p, 'line', 'sonoff-nspanel-pro-120')['assets'])
        self.assertEqual(['frame-bundle-aqara-s1-plus-1.2.3.zip', 'frame-bundle-aqara-s1-plus-1.2.3.zip.sha256'],
                         by(p, 'frame', 'aqara-s1-plus')['assets'])
        self.assertEqual(['frame-bundle-shelly-wall-display-xl-1.2.3.zip', 'frame-bundle-shelly-wall-display-xl-1.2.3.zip.sha256'],
                         by(p, 'frame', 'shelly-wall-display-xl')['assets'])
        self.assertEqual(['frame-bundle-sonoff-nspanel-pro-120-1.2.3.zip', 'frame-bundle-sonoff-nspanel-pro-120-1.2.3.zip.sha256'],
                         by(p, 'frame', 'sonoff-nspanel-pro-120')['assets'])
        self.assertEqual([], by(p, 'frame', 'lululemon-mirror')['assets'])

    def test_the_s1_apks_are_named_as_release_yml_names_them(self):
        fn = next(l.strip() for l in (ROOT / '.github/workflows/release.yml').read_text().splitlines()
                  if l.strip().startswith('apk_name() {'))
        item = by(plan_mod.plan(ROOT, '1.2.3', dry_run=True), 'line', 'aqara-s1-plus')
        for abi in item['abis']:
            out = subprocess.run(['bash', '-c', f'{fn}\napk_name "$1"', 'bash', abi], capture_output=True, text=True,
                                 env={'VERSION': '1.2.3', 'PATH': '/usr/bin:/bin'}).stdout.strip()
            self.assertIn(out, item['assets'], abi)

    def test_kilns_release_patterns_match_the_tags_and_apks(self):
        # Kiln's release route finds a line's releases with frames/<id>/design/installer.json's patterns (read here).
        p = plan_mod.plan(ROOT, '1.2.3', dry_run=True)
        for f in ROOT.glob('frames/*/design/installer.json'):
            for r in json.loads(f.read_text()).get('releases') or []:
                item = by(p, 'line', r['line'])
                self.assertEqual('1.2.3', re.match(r['tag'], item['tag']).group(1), r['line'])
                for a in r['assets']:
                    names = {a.replace('{abi}', abi).replace('{version}', '1.2.3') for abi in item['abis']}
                    self.assertTrue(names & set(item['assets']), f'{r["line"]}: {a}')

    def test_generic_android_is_releases_latest(self):
        # Stable generic-android releases become GitHub's releases/latest (docs/releasing.md#tags).
        self.assertEqual(['generic-android'], [n for n, l in self.lines.items() if l.get('latest')])

    def test_the_s1_app_builds_every_frames_abi_and_the_generic_lines_their_frames(self):
        p = plan_mod.plan(ROOT, '1.2.3', dry_run=True)
        abis = subprocess.run([str(ROOT / 'tools/release/frame-abis.sh')], capture_output=True, text=True, check=True).stdout.split()
        self.assertEqual(abis, by(p, 'line', 'aqara-s1-plus')['abis'])
        self.assertEqual(self.frames['generic-android']['abis'], by(p, 'line', 'generic-android')['abis'])

    def test_a_tested_device_carries_only_an_app_reference(self):
        # The Pixel Tablet's release block is one key, apart from the rest of its data (its status changes elsewhere).
        self.assertEqual({'app': ['generic-android']}, self.frames['google-pixel-tablet']['release'])


class Due(Fixture):
    def test_nothing_due_fails(self):
        p = self.plan()
        self.assertEqual(set(), due(p))
        self.assertTrue(any('nothing is due' in e for e in p['errors']))

    def test_one_point_oh_with_every_section(self):
        self.sections(app=['1.0.0'], generic=['1.0.0'], dahua_vth=['1.0.0'], dahua_vth_frame=['1.0.0'],
                      shelly_x1i=['1.0.0'], shelly_x1i_frame=['1.0.0'],
                      shelly_x2i=['1.0.0'], shelly_x2i_frame=['1.0.0'],
                      shelly_xl=['1.0.0'], shelly_xl_frame=['1.0.0'], s1_frame=['1.0.0'], mirror_frame=['1.0.0'],
                      mirror11_frame=['1.0.0'], nspanel=['1.0.0'], nspanel_frame=['1.0.0'],
                      nspanel_gen2=['1.0.0'], nspanel_gen2_frame=['1.0.0'])
        self.edit('aqara-s1-plus', lambda d: d['release']['frame'].pop('needsApp'))  # NeedsApp covers it
        self.edit('lululemon-mirror-1.1', lambda d: d['release']['frame'].pop('needsApp'))
        p = self.plan()
        self.assertEqual([], p['errors'])
        self.assertEqual({('line', 'aqara-s1-plus'), ('line', 'dahua-vth5341g'), ('line', 'generic-android'), ('line', 'generic-android-legacy'),
                          ('line', 'shelly-wall-display-x1i'), ('line', 'shelly-wall-display-x2i'), ('line', 'shelly-wall-display-xl'), ('line', 'sonoff-nspanel-pro-120'),
                          ('line', 'sonoff-nspanel-pro-gen2'),
                          ('frame', 'aqara-s1-plus'), ('frame', 'dahua-vth5341g'), ('frame', 'lululemon-mirror'), ('frame', 'lululemon-mirror-1.1'),
                          ('frame', 'shelly-wall-display-x1i'), ('frame', 'shelly-wall-display-x2i'), ('frame', 'shelly-wall-display-xl'), ('frame', 'sonoff-nspanel-pro-120'),
                          ('frame', 'sonoff-nspanel-pro-gen2')}, due(p))
        # One item per line, however many frames run it.
        self.assertEqual(18, len(p['items']))
        s1 = by(p, 'line', 'aqara-s1-plus')
        self.assertEqual(s1_marked_latest(), s1['latest'])
        self.assertTrue(by(p, 'line', 'generic-android')['latest'])
        self.assertEqual('Glassworks for the Aqara S1 Plus 1.0.0', s1['title'])
        self.assertEqual('Glassworks for generic Android, legacy build 1.0.0', by(p, 'line', 'generic-android-legacy')['title'])
        self.assertEqual('lululemon Mirror frame 1.0.0', by(p, 'frame', 'lululemon-mirror')['title'])
        self.assertEqual('Aqara S1 Plus frame 1.0.0', by(p, 'frame', 'aqara-s1-plus')['title'])
        self.assertEqual('Shelly Wall Display XL frame 1.0.0', by(p, 'frame', 'shelly-wall-display-xl')['title'])
        for i in p['items']:
            self.assertEqual('1.0.0', i['notes'])

    def test_a_partial_release_is_what_has_a_section(self):
        self.sections(app=['1.0.1'])
        p = self.plan('1.0.1')
        self.assertEqual({('line', 'aqara-s1-plus')}, due(p))
        self.assertEqual('no [1.0.1] section in frames/generic-android/CHANGELOG.md', by(p, 'line', 'generic-android')['why'])

    def test_a_released_tag_is_skipped(self):
        self.sections(app=['1.0.0'], generic=['1.0.0'])
        p = self.plan(released=['generic-android-v1.0.0'])
        self.assertEqual({('line', 'aqara-s1-plus'), ('line', 'generic-android-legacy')}, due(p))
        self.assertIn('released already', by(p, 'line', 'generic-android')['why'])

    def test_app_and_frame_versions_follow_their_own_rules(self):
        self.sections(app=['1.100.0'], s1_frame=['1.100.0'])
        p = self.plan('1.100.0')
        self.assertEqual({('frame', 'aqara-s1-plus')}, due(p))  # a frame part goes to 999; an app's minor stops at 99
        self.assertIn('not an app version', by(p, 'line', 'aqara-s1-plus')['why'])
        p = self.plan('1.100.0', what='aqara-s1-plus:app')
        self.assertTrue(any('not an app version' in e for e in p['errors']))
        self.sections(s1_frame=['0.0.0'])
        self.assertTrue(self.plan('0.0.0', what='aqara-s1-plus:frame')['errors'])


class NeedsApp(Fixture):
    """The S1 frame bundle is signed both ways, which apps before 1.1.0 refuse: it waits for an app that takes it."""

    def test_the_repo_s1_frame_needs_app_1_1(self):
        data = json.loads((ROOT / 'frames/aqara-s1-plus/design/frame.json').read_text())
        self.assertEqual('1.1.0', data['release']['frame']['needsApp'])

    def test_released_with_the_app_passes(self):
        self.sections(app=['1.1.0'], s1_frame=['1.1.0'])
        p = self.plan('1.1.0', what='aqara-s1-plus')
        self.assertEqual([], p['errors'])
        self.assertEqual({('line', 'aqara-s1-plus'), ('frame', 'aqara-s1-plus')}, due(p))

    def test_alone_before_any_such_app_fails(self):
        self.sections(app=['1.1.0'], s1_frame=['1.1.0'])
        for released in ([], ['aqara-s1-plus-v1.0.9']):
            p = self.plan('1.1.0', what='aqara-s1-plus:frame', released=released, stable=released)
            self.assertEqual(['frames/aqara-s1-plus/v1.1.0: its bundle needs the aqara-s1-plus app 1.1.0 or later, and '
                              'no such app is released (stable) or due in this run: release the app first, or both together'],
                             p['errors'], released)

    def test_alone_after_the_app_is_released_passes(self):
        self.sections(s1_frame=['1.1.1'])
        p = self.plan('1.1.1', what='aqara-s1-plus:frame', released=['aqara-s1-plus-v1.1.0'], stable=['aqara-s1-plus-v1.1.0'])
        self.assertEqual([], p['errors'])

    def test_alone_after_only_a_beta_of_the_app_fails(self):
        self.sections(s1_frame=['1.1.1'])
        p = self.plan('1.1.1', what='aqara-s1-plus:frame', released=['aqara-s1-plus-v1.1.0'])
        self.assertTrue(any('released (stable)' in e for e in p['errors']))
        self.assertEqual({('frame', 'aqara-s1-plus')}, due(p))

    def test_with_an_app_too_old_fails(self):
        self.sections(app=['1.0.5'], s1_frame=['1.0.5'])
        self.assertTrue(self.plan('1.0.5', what='aqara-s1-plus')['errors'])

    def test_a_dry_run_only_warns(self):
        self.sections(s1_frame=['1.1.0'])
        p = self.plan('1.1.0', what='aqara-s1-plus:frame', dry_run=True)
        self.assertEqual([], p['errors'])
        self.assertTrue(any('a real run would fail' in w for w in p['warnings']))

    def test_bad_data_fails(self):
        for bad in ('1.1', 7, ''):
            self.edit('aqara-s1-plus', lambda d: d['release']['frame'].__setitem__('needsApp', bad))
            with self.assertRaises(PlanError):
                self.plan('1.1.0')


class What(Fixture):
    def setUp(self):
        super().setUp()
        self.sections(app=['1.0.0'], generic=['1.0.0'], s1_frame=['1.0.0'], mirror_frame=['1.0.0'])

    def test_a_frame_is_its_app_lines_and_its_frame_release(self):
        p = self.plan(what='aqara-s1-plus')
        self.assertEqual({('line', 'aqara-s1-plus'), ('frame', 'aqara-s1-plus')}, due(p))
        self.assertEqual([], p['warnings'])

    def test_just_the_s1_app_or_just_its_frame(self):
        self.assertEqual({('line', 'aqara-s1-plus')}, due(self.plan(what='aqara-s1-plus:app')))
        self.assertEqual({('frame', 'aqara-s1-plus')}, due(self.plan(what='aqara-s1-plus:frame')))

    def test_the_mirrors_app_is_the_legacy_line_with_a_warning(self):
        p = self.plan(what='lululemon-mirror:app')
        self.assertEqual({('line', 'generic-android-legacy')}, due(p))
        self.assertEqual(['generic-android-legacy is also the app line of generic-android: releasing it for '
                          'lululemon-mirror updates those too'], p['warnings'])
        self.assertIn('**Warnings**', plan_mod.summary(p))

    def test_the_mirrors_frame_is_a_notice(self):
        p = self.plan(what='lululemon-mirror:frame')
        self.assertEqual({('frame', 'lululemon-mirror')}, due(p))
        self.assertEqual([], by(p, 'frame', 'lululemon-mirror')['assets'])

    def test_the_tablet_is_the_generic_line(self):
        p = self.plan(what='google-pixel-tablet')
        self.assertEqual({('line', 'generic-android')}, due(p))
        self.assertTrue(p['warnings'])

    def test_generic_android_is_both_its_lines(self):
        self.assertEqual({('line', 'generic-android'), ('line', 'generic-android-legacy')}, due(self.plan(what='generic-android')))

    def test_a_line_by_name_and_several_at_once(self):
        p = self.plan(what='generic-android-legacy, lululemon-mirror:frame aqara-s1-plus:frame')
        self.assertEqual({('line', 'generic-android-legacy'), ('frame', 'lululemon-mirror'), ('frame', 'aqara-s1-plus')}, due(p))

    def test_mistakes_fail(self):
        for what, words in [('nope', 'no frame or app line called nope'), ('google-pixel-tablet:frame', 'has no frame release'),
                            ('aqara-s1-plus:bundle', 'app or frame'), ('generic-android-legacy:frame', 'no frame or app line')]:
            with self.assertRaises(PlanError, msg=what) as e:
                self.plan(what=what)
            self.assertIn(words, str(e.exception), what)

    def test_a_named_item_must_be_due(self):
        self.sections(app=['1.0.0'])
        p = self.plan(what='lululemon-mirror:frame')
        self.assertEqual(['frames/lululemon-mirror/v1.0.0: no [1.0.0] section in frames/lululemon-mirror/FRAME-CHANGELOG.md'], p['errors'])
        self.sections(app=['1.0.0'], generic=['1.0.0'])
        p = self.plan(what='generic-android-legacy', released=['generic-android-legacy-v1.0.0'])
        self.assertTrue(any('released already' in e for e in p['errors']))


class MirrorFrameVersion(Fixture):
    """A Mirror frame release must be the version Kiln writes into the Mirrors it flashes (MIRROR_FRAME, #850)."""

    def setUp(self):
        super().setUp()
        self.sections(generic=['1.0.0'], mirror_frame=['1.0.0', '1.0.1'])

    def test_the_version_kiln_installs_passes(self):
        p = self.plan(what='lululemon-mirror:frame')
        self.assertEqual([], p['errors'])
        self.assertEqual({('frame', 'lululemon-mirror')}, due(p))

    def test_another_version_fails_named_or_with_all(self):
        self.mirror_version('1.0.0-dev')
        for what in ('lululemon-mirror:frame', 'lululemon-mirror', 'all'):
            p = self.plan(what=what)
            self.assertEqual([f"frames/lululemon-mirror/v1.0.0: {MIRROR_VERSION_FILE} installs frame version 1.0.0-dev, "
                              'not 1.0.0: bump it to 1.0.0 with the [1.0.0] section'], p['errors'], what)
        self.assertIn('**The plan fails**', plan_mod.summary(p))
        self.mirror_version('1.0.0')
        self.assertTrue(self.plan('1.0.1', what='lululemon-mirror:frame')['errors'])   # an older one fails too

    def test_a_dry_run_with_the_section_fails_too(self):
        self.mirror_version('1.0.0-dev')
        self.assertTrue(self.plan(dry_run=True)['errors'])

    def test_a_dry_run_on_the_unreleased_notes_only_warns(self):
        self.mirror_version('1.0.0-dev')
        p = self.plan('1.1.0', dry_run=True)
        self.assertEqual([], p['errors'])
        self.assertTrue(any(w.startswith(f'frames/lululemon-mirror/v1.1.0: {MIRROR_VERSION_FILE} installs frame version '
                                         '1.0.0-dev') and w.endswith('a real run would fail') for w in p['warnings']),
                        p['warnings'])

    def test_a_skipped_mirror_frame_is_not_checked(self):
        self.mirror_version('1.0.0-dev')
        self.sections(app=['1.0.0'], mirror_frame=['1.0.0'])
        p = self.plan(what='aqara-s1-plus:app')
        self.assertEqual([], p['errors'])
        self.assertEqual([], self.plan(what='lululemon-mirror:frame', released=['frames/lululemon-mirror/v1.0.0'])['warnings'])

    def test_the_declaration_is_read_once(self):
        p = self.root / MIRROR_VERSION_FILE
        p.write_text(p.read_text() + "\nexport const OTHER = { id: 'lululemon-mirror', version: '1.0.0' };\n")
        with self.assertRaises(PlanError) as e:
            self.plan(what='lululemon-mirror:frame')
        self.assertIn('not 2 times', str(e.exception))
        p.write_text('export const NOTHING = 1;\n')
        with self.assertRaises(PlanError) as e:
            self.plan(what='lululemon-mirror:frame')
        self.assertIn('not 0 times', str(e.exception))
        p.unlink()
        with self.assertRaises(PlanError) as e:
            self.plan(what='lululemon-mirror:frame')
        self.assertIn('does not exist', str(e.exception))

    def test_a_bad_version_file_entry(self):
        self.edit('lululemon-mirror', lambda d: d['release']['frame'].update(versionFile=''))
        with self.assertRaises(PlanError):
            self.plan()


class Channel(Fixture):
    def setUp(self):
        super().setUp()
        self.sections(app=['1.1.0'], generic=['1.1.0'], s1_frame=['1.1.0'], mirror_frame=['1.1.0'])

    def test_a_beta_is_a_pre_release_of_the_app_lines_only(self):
        p = self.plan('1.1.0', channel='beta')
        self.assertEqual({('line', 'aqara-s1-plus'), ('line', 'generic-android'), ('line', 'generic-android-legacy')}, due(p))
        s1 = by(p, 'line', 'aqara-s1-plus')
        self.assertTrue(s1['prerelease'])
        self.assertFalse(s1['latest'])  # never releases/latest
        self.assertFalse(by(p, 'line', 'generic-android')['latest'])  # beta is never releases/latest
        self.assertEqual('Glassworks for the Aqara S1 Plus 1.1.0 beta', s1['title'])
        self.assertEqual('frame releases have no betas', by(p, 'frame', 'aqara-s1-plus')['why'])

    def test_a_named_frame_on_beta_fails(self):
        self.assertTrue(self.plan('1.1.0', channel='beta', what='aqara-s1-plus:frame')['errors'])

    def test_a_semver_beta(self):
        self.sections(app=['1.1.0-beta.1'], generic=['1.1.0-beta.1'], s1_frame=['1.1.0'])
        p = self.plan('1.1.0-beta.1', channel='beta')
        self.assertEqual([], p['errors'])
        self.assertEqual({('line', 'aqara-s1-plus'), ('line', 'generic-android'), ('line', 'generic-android-legacy')}, due(p))
        s1 = by(p, 'line', 'aqara-s1-plus')
        self.assertEqual('aqara-s1-plus-v1.1.0-beta.1', s1['tag'])
        self.assertEqual('Glassworks for the Aqara S1 Plus 1.1.0-beta.1', s1['title'])
        self.assertTrue(s1['prerelease'])
        self.assertFalse(s1['latest'])
        self.assertIn('s1-kiosk-1.1.0-beta.1.apk', s1['assets'])

    def test_a_semver_beta_needs_the_beta_channel(self):
        self.sections(app=['1.1.0-beta.1'])
        p = self.plan('1.1.0-beta.1', what='aqara-s1-plus:app')
        self.assertTrue(any('release it on the beta channel' in e for e in p['errors']), p['errors'])

    def test_a_beta_without_a_version_code_fails(self):
        self.sections(app=['1.1.1-beta.1', '1.1.0-rc.1'])
        for v in ('1.1.1-beta.1', '1.1.0-rc.1'):
            p = self.plan(v, channel='beta', what='aqara-s1-plus:app')
            self.assertTrue(any('is not an app version' in e for e in p['errors']), p['errors'])

    def test_only_two_channels(self):
        with self.assertRaises(PlanError):
            self.plan('1.1.0', channel='nightly')


class DryRun(Fixture):
    def test_a_dry_run_before_the_sections_builds_everything_with_unreleased(self):
        p = self.plan(dry_run=True)
        self.assertEqual(18, len(due(p)))
        self.assertEqual({'Unreleased'}, {i['notes'] for i in p['items']})
        # One per item, and the S1 frame's: at 1.0.0 the S1 app is older than the 1.1.0 its bundle needs.
        self.assertEqual(19, len(p['warnings']))
        self.assertTrue(any('needs the aqara-s1-plus app 1.1.0' in w for w in p['warnings']))
        self.assertIn('dry run', plan_mod.summary(p))
        self.assertIn('not published', plan_mod.summary(p))

    def test_with_its_sections_a_dry_run_uses_them(self):
        self.sections(app=['1.0.0'])
        p = self.plan(dry_run=True, what='aqara-s1-plus:app')
        self.assertEqual('1.0.0', by(p, 'line', 'aqara-s1-plus')['notes'])
        self.assertEqual([], p['warnings'])


class NewFramesAreData(Fixture):
    def test_a_device_on_an_existing_line_adds_no_build(self):
        self.sections(generic=['1.0.0'])
        self.frame('example-tablet', {'release': {'app': ['generic-android']}})
        p = self.plan()
        self.assertEqual(['amazon-fire-tablet', 'apolosign-calendar', 'example-tablet', 'generic-android', 'google-pixel-tablet', 'lululemon-mirror-1.1', 'meta-portal', 'meta-portal-go', 'meta-portal-plus', 'samsung-galaxy-tab-a-10-1-2016', 'samsung-galaxy-tab-a-10-1-2019'],
                         by(p, 'line', 'generic-android')['frames'])
        self.assertEqual(1, sum(1 for i in p['items'] if i['name'] == 'generic-android' and i['kind'] == 'line'))
        self.assertIn('example-tablet', by(p, 'line', 'generic-android')['frames'])
        self.assertEqual({('line', 'generic-android'), ('line', 'generic-android-legacy')}, due(p))

    def test_a_frame_with_a_notice_adds_its_release(self):
        (self.root / 'frames/example-panel').mkdir(parents=True)
        (self.root / 'frames/example-panel/FRAME-CHANGELOG.md').write_text('## [Unreleased]\n\n## [1.0.0] - 2026-11-21\n\nFirst.\n')
        self.frame('example-panel', {'release': {'app': ['generic-android'], 'frame': {
            'bundle': 'notice', 'title': 'Example panel frame', 'changelog': 'frames/example-panel/FRAME-CHANGELOG.md'}}})
        p = self.plan(what='example-panel:frame')
        self.assertEqual({('frame', 'example-panel')}, due(p))
        self.assertEqual('frames/example-panel/v1.0.0', by(p, 'frame', 'example-panel')['tag'])


class BadData(Fixture):
    def test_a_line_no_frame_defines(self):
        self.frame('example-tablet', {'release': {'app': ['generic-android-tv']}})
        with self.assertRaises(PlanError) as e:
            self.plan()
        self.assertIn('no frame defines', str(e.exception))

    def test_a_line_defined_twice(self):
        line = json.loads((ROOT / 'frames/generic-android/design/frame.json').read_text())['release']['lines']['generic-android']
        self.frame('example-tablet', {'release': {'lines': {'generic-android': line}, 'app': ['generic-android']}})
        with self.assertRaises(PlanError) as e:
            self.plan()
        self.assertIn('defined by both', str(e.exception))

    def test_a_line_marked_latest_is_latest_on_a_stable_only(self):
        self.sections(generic=['1.1.0'])
        self.assertTrue(by(self.plan('1.1.0'), 'line', 'generic-android')['latest'])
        self.assertFalse(by(self.plan('1.1.0', channel='beta'), 'line', 'generic-android')['latest'])

    def test_two_latest_lines(self):
        self.edit('aqara-s1-plus', lambda d: d['release']['lines']['aqara-s1-plus'].update(latest=True))
        self.edit('generic-android', lambda d: d['release']['lines']['generic-android'].update(latest=True))
        with self.assertRaises(PlanError) as e:
            self.plan()
        self.assertIn('only one line', str(e.exception))

    def test_a_signed_bundle_names_its_script(self):
        self.edit('aqara-s1-plus', lambda d: d['release']['frame'].pop('script'))
        with self.assertRaises(PlanError):
            self.plan()

    def test_frame_bundle_capability_and_signed_release_must_agree(self):
        # #1432: declaring frame-bundle in agent.capabilities without a signed release.frame must fail loudly.
        self.edit('shelly-wall-display-xl', lambda d: d['release'].pop('frame'))
        with self.assertRaises(PlanError) as e:
            self.plan()
        self.assertIn('without a signed release.frame', str(e.exception))

    def test_signed_release_requires_frame_bundle_capability(self):
        self.edit('shelly-wall-display-xl', lambda d: d['agent']['capabilities'].remove('frame-bundle'))
        with self.assertRaises(PlanError) as e:
            self.plan()
        self.assertIn('lacks frame-bundle', str(e.exception))

    def test_an_unknown_recipe(self):
        self.edit('generic-android', lambda d: d['release']['lines']['generic-android'].update(build='make'))
        with self.assertRaises(PlanError):
            self.plan()


class Outputs(Fixture):
    def test_what_the_later_jobs_read(self):
        self.sections(app=['1.0.0'], generic=['1.0.0'], mirror_frame=['1.0.0'])
        out = plan_mod.github_outputs(self.plan())
        self.assertEqual('aqara-s1-plus', json.loads(out['kiosk'])['name'])
        self.assertEqual(['generic-android', 'generic-android-legacy'], [i['name'] for i in json.loads(out['apps'])['include']])
        self.assertEqual('true', out['has_apps'])
        self.assertEqual('[]', out['bundles'])
        self.assertEqual('true', out['sign'])   # the S1 app's radio bundle
        self.assertEqual('true', out['any'])
        for v in out.values():
            self.assertNotIn('\n', v)
        plan = json.loads(out['plan'])
        self.assertEqual({'aqara-s1-plus', 'generic-android', 'generic-android-legacy', 'lululemon-mirror'},
                         {i['name'] for i in plan['items']})

    def test_only_a_notice_signs_nothing(self):
        self.sections(mirror_frame=['1.0.0'])
        out = plan_mod.github_outputs(self.plan())
        self.assertEqual(('', 'false', 'false'), (out['kiosk'], out['has_apps'], out['sign']))

    def test_the_command_line(self):
        self.sections(app=['1.0.0'])
        tmp = self.root / 'out'
        tmp.mkdir()
        (tmp / 'released').write_text('v0.4.4\ngeneric-android-v0.2.0\n')
        r = subprocess.run(['python3', str(ROOT / 'tools/release/plan.py'), '--root', str(self.root), '--version', '1.0.0',
                            '--released', str(tmp / 'released'), '--summary', str(tmp / 'summary'),
                            '--github-output', str(tmp / 'out'), '--json', str(tmp / 'plan.json')],
                           capture_output=True, text=True)
        self.assertEqual(0, r.returncode, r.stderr)
        self.assertIn('| `aqara-s1-plus` | app line (s1-kiosk), for aqara-s1-plus | 1.0.0 | `aqara-s1-plus-v1.0.0` | **build, check; publish**' + (' (latest)' if s1_marked_latest() else '') + ' |',
                      (tmp / 'summary').read_text())
        self.assertIn('kiosk={', (tmp / 'out').read_text())
        r = subprocess.run(['python3', str(ROOT / 'tools/release/plan.py'), '--root', str(self.root), '--version', '9.9.9',
                            '--github-output', str(tmp / 'out2')], capture_output=True, text=True)
        self.assertEqual(1, r.returncode)
        self.assertFalse((tmp / 'out2').exists())   # no outputs, so no later job runs

    def test_one_item_from_the_commit(self):
        r = subprocess.run(['python3', str(ROOT / 'tools/release/plan.py'), '--root', str(self.root), '--version', '1.0.0',
                            '--item', 'line:generic-android-legacy'], capture_output=True, text=True)
        self.assertEqual(0, r.returncode, r.stderr)
        item = json.loads(r.stdout)
        self.assertEqual((':generic-android:assembleLegacy', 23, True), (item['task'], item['minSdk'], item['writeSettings']))
        for bad in ('line:../x', 'frame:google-pixel-tablet', 'bundle:aqara-s1-plus'):
            r = subprocess.run(['python3', str(ROOT / 'tools/release/plan.py'), '--root', str(self.root), '--version', '1.0.0',
                                '--item', bad], capture_output=True, text=True)
            self.assertEqual(1, r.returncode, bad)

    def test_a_frame_item_may_hold_a_dot(self):
        # The signing job asks for frame:lululemon-mirror-1.1 (1.1.5 stopped here before this was allowed).
        r = subprocess.run(['python3', str(ROOT / 'tools/release/plan.py'), '--root', str(self.root), '--version', '1.0.0',
                            '--item', 'frame:lululemon-mirror-1.1'], capture_output=True, text=True)
        self.assertEqual(0, r.returncode, r.stderr)
        self.assertEqual('frames/lululemon-mirror-1.1/v1.0.0', json.loads(r.stdout)['tag'])
        for bad in ('line:lululemon.mirror', 'frame:.hidden', 'frame:a/b', 'frame:../x', 'frame:a..b', 'frame:x.lock',
                    'frame:trailing.', 'frame:a--b', 'frame:a.-b'):
            r = subprocess.run(['python3', str(ROOT / 'tools/release/plan.py'), '--root', str(self.root), '--version', '1.0.0',
                                '--item', bad], capture_output=True, text=True)
            self.assertEqual(1, r.returncode, bad)

    def test_one_item_of_a_beta(self):
        # The build jobs ask for their item with no channel: a -beta.N version is the beta channel's.
        for line, task in (('aqara-s1-plus', None), ('generic-android', ':generic-android:assembleRelease')):
            r = subprocess.run(['python3', str(ROOT / 'tools/release/plan.py'), '--root', str(self.root), '--version',
                                '1.1.0-beta.1', '--item', f'line:{line}'], capture_output=True, text=True)
            self.assertEqual(0, r.returncode, r.stderr)
            item = json.loads(r.stdout)
            self.assertEqual('1.1.0-beta.1', item['version'])
            self.assertTrue(item['prerelease'])


if __name__ == '__main__':
    unittest.main()

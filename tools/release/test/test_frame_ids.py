"""Every real frame id and app line name, through every check the release path runs on it.

The Mirror 1.1's dotted id broke three of them one at a time, each on release day: plan.py (#2296), release.yml's
sign-bundle (#2298) and the Discord release feed (frames/lululemon-mirror-1.1/v1.1.5 and v1.1.6 never posted). Each had
a test with a hand-picked list of ids. This one reads the ids from frames/*/design/frame.json, so a new frame runs
through all of them in its first PR.

Run from the repo root: python3 -m unittest discover -s tools/release/test -v
"""
import importlib.util
import json
import pathlib
import re
import subprocess
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[3]


def load(name, rel):
    spec = importlib.util.spec_from_file_location(name, ROOT / rel)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


plan = load('plan', 'tools/release/plan.py')
appversion = load('appversion', 'tools/release/appversion.py')
make_bundle = load('make_bundle', 'frame-agent/make-bundle.py')
discord = load('discord_release', 'tools/ci/discord_release.py')

RELEASE_YML = (ROOT / '.github/workflows/release.yml').read_text()


def frames():
    """(frame id, its release data) for every frame folder."""
    for p in sorted(ROOT.glob('frames/*/design/frame.json')):
        yield p.parent.parent.name, json.loads(p.read_text()).get('release') or {}


FRAME_RELEASES = [(fid, r['frame']) for fid, r in frames() if r.get('frame')]
LINES = {name: line for _, r in frames() for name, line in (r.get('lines') or {}).items()}


def bash_test(condition, var, value):
    return subprocess.run(['bash', '-c', f'{var}="$1"; {condition}', '_', value]).returncode == 0


def yml_condition(marker):
    """The `[[ ... ]]` test on the line of release.yml that, failing, prints `marker`."""
    lines = RELEASE_YML.splitlines()
    out = []
    for i, line in enumerate(lines):
        if marker in line:
            text = line if '[[' in line else lines[i - 1]
            out.append(re.search(r'(\[\[.*\]\])', text).group(1))
    assert out, marker
    return out


class FrameIds(unittest.TestCase):
    def test_there_are_frame_releases_and_app_lines_to_check(self):
        self.assertGreaterEqual(len(FRAME_RELEASES), 4)
        self.assertGreaterEqual(len(LINES), 3)
        self.assertIn('lululemon-mirror-1.1', dict(FRAME_RELEASES))

    def test_every_frame_id_passes_every_check_on_the_release_path(self):
        sign = yml_condition('is not a frame id')
        # Every frame folder, released or not yet: a new frame meets these checks in its first PR, not on release day.
        for fid, r in frames():
            rel = r.get('frame') or {}
            tag = f'frames/{fid}/v1.2.3'
            with self.subTest(fid):
                self.assertTrue(plan.frame_id_ok(fid), 'plan.py --item frame:<id>')
                for cond in sign:
                    self.assertTrue(bash_test(cond, 'id', fid), f'release.yml sign-bundle: {cond}')
                if rel.get('bundle') == 'signed':
                    self.assertTrue(make_bundle.FRAME_RE.fullmatch(fid), 'make-bundle.py --frame')
                self.assertTrue(appversion.tag_pattern(f'frames/{fid}').match(tag), 'check-newer-than-released.sh')
                self.assertTrue(discord.is_release_tag(tag), 'discord_release.py (the Discord release feed)')

    def test_every_app_line_passes_every_check_on_the_release_path(self):
        conds = yml_condition("is not a line name")
        for name, line in LINES.items():
            tag = line['tag'].replace('{version}', '1.2.3')
            with self.subTest(name):
                self.assertTrue(plan.line_name_ok(name), 'plan.py --item line:<name>')
                for cond in conds:
                    self.assertTrue(bash_test(cond, 'LINE', name), f'release.yml: {cond}')
                self.assertTrue(appversion.tag_pattern(name).match(tag), 'check-newer-than-released.sh')
                self.assertTrue(discord.is_release_tag(tag), 'discord_release.py (the Discord release feed)')
                beta = line['tag'].replace('{version}', '1.3.0-beta.1')
                self.assertTrue(appversion.tag_pattern(name).match(beta), 'check-newer-than-released.sh (beta)')
                self.assertTrue(discord.is_release_tag(beta), 'discord_release.py (beta)')


if __name__ == '__main__':
    unittest.main()

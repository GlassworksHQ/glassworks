"""tools/release/mark_superseded_releases.py: Kiln banner on older releases after a stable publish.

Runs with a stand-in `gh` on PATH over a temporary directory. Touches nothing else.
Run from the repo root: python3 -m unittest discover -s tools/release/test -v
"""
import json
import os
import pathlib
import shutil
import stat
import subprocess
import sys
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[3]
SCRIPT = ROOT / 'tools/release/mark_superseded_releases.py'

FAKE_GH = r'''#!/usr/bin/env python3
import json, os, pathlib, sys
state = pathlib.Path(os.environ['FAKE_GH_STATE'])
with open(state / 'calls.log', 'a', encoding='utf-8') as f:
    f.write(json.dumps(sys.argv[1:]) + '\n')
args = sys.argv[1:]
def opt(name):
    return args[args.index(name) + 1] if name in args else None
def rel(tag):
    return state / 'releases' / tag.replace('/', '%')
cmd = args[:2]
if cmd == ['release', 'list']:
    for d in sorted((state / 'releases').iterdir()):
        m = json.loads((d / 'meta.json').read_text(encoding='utf-8'))
        if not m.get('draft'):
            print(m['tag'])
elif cmd == ['release', 'view']:
    tag = args[2]
    m = json.loads((rel(tag) / 'meta.json').read_text(encoding='utf-8'))
    sys.stdout.write(m['body'])
elif cmd == ['release', 'edit']:
    tag = args[2]
    if tag in os.environ.get('FAKE_GH_FAIL_EDIT', '').split():
        print('edit failed', file=sys.stderr)
        sys.exit(1)
    p = rel(tag) / 'meta.json'
    m = json.loads(p.read_text(encoding='utf-8'))
    m['body'] = pathlib.Path(opt('--notes-file')).read_text(encoding='utf-8')
    p.write_text(json.dumps(m), encoding='utf-8')
else:
    print(f'unexpected gh call: {args}', file=sys.stderr)
    sys.exit(2)
'''


class MarkSupersededTest(unittest.TestCase):
    def setUp(self):
        self.tmp = pathlib.Path(tempfile.mkdtemp(prefix='mark-superseded-'))
        self.addCleanup(shutil.rmtree, self.tmp)
        self.bin = self.tmp / 'bin'
        self.bin.mkdir()
        gh = self.bin / 'gh'
        gh.write_text(FAKE_GH, encoding='utf-8')
        gh.chmod(gh.stat().st_mode | stat.S_IXUSR)
        self.state = self.tmp / 'state'
        (self.state / 'releases').mkdir(parents=True)

    def add_release(self, tag, body='Original notes.\n', draft=False):
        d = self.state / 'releases' / tag.replace('/', '%')
        d.mkdir(parents=True, exist_ok=True)
        (d / 'meta.json').write_text(json.dumps({'tag': tag, 'body': body, 'draft': draft}), encoding='utf-8')

    def body_of(self, tag):
        p = self.state / 'releases' / tag.replace('/', '%') / 'meta.json'
        return json.loads(p.read_text(encoding='utf-8'))['body']

    def calls(self):
        log = self.state / 'calls.log'
        return [json.loads(l) for l in log.read_text(encoding='utf-8').splitlines()] if log.exists() else []

    def run_script(self, plan, extra_env=None, dry_run=False):
        plan_path = self.tmp / 'plan.json'
        plan_path.write_text(json.dumps(plan), encoding='utf-8')
        env = dict(os.environ, PATH=f'{self.bin}:{os.environ["PATH"]}', FAKE_GH_STATE=str(self.state))
        if extra_env:
            env.update(extra_env)
        cmd = ['python3', str(SCRIPT), str(plan_path), '--repo', 'GlassworksHQ/glassworks']
        if dry_run:
            cmd.append('--dry-run')
        return subprocess.run(cmd, env=env, capture_output=True, text=True)

    def test_marks_older_releases_in_same_line_and_skips_other_lines(self):
        self.add_release('generic-android-v1.1.8', 'Old generic notes.\n')
        self.add_release('generic-android-v1.2.0-beta.1', 'Beta notes.\n')
        self.add_release('generic-android-v1.2.0', 'New generic notes.\n')
        self.add_release('generic-android-legacy-v1.1.8', 'Legacy notes.\n')
        self.add_release('shelly-wall-display-x1i-v0.1.0', 'Alpha X1i notes.\n')
        self.add_release('frames/shelly-wall-display-x1i/v0.1.1', 'Old frame notes.\n')
        self.add_release('frames/shelly-wall-display-x1i/v1.0.0', 'New frame notes.\n')
        self.add_release('v0.4.4', 'Legacy S1 notes.\n')
        self.add_release('aqara-s1-plus-v1.2.0', 'New S1 notes.\n')

        plan = {
            'version': '1.2.0',
            'channel': 'stable',
            'items': [
                {'kind': 'line', 'name': 'generic-android', 'check': 'generic-android', 'tag': 'generic-android-v1.2.0',
                 'version': '1.2.0', 'status': 'due', 'prerelease': False},
                {'kind': 'line', 'name': 'aqara-s1-plus', 'check': 'aqara-s1-plus', 'tag': 'aqara-s1-plus-v1.2.0',
                 'version': '1.2.0', 'status': 'due', 'prerelease': False},
                {'kind': 'frame', 'name': 'shelly-wall-display-x1i', 'check': 'frames/shelly-wall-display-x1i',
                 'tag': 'frames/shelly-wall-display-x1i/v1.0.0', 'version': '1.0.0', 'status': 'due', 'prerelease': False},
            ],
        }
        r = self.run_script(plan)
        self.assertEqual(0, r.returncode, r.stderr)

        for marked in ('generic-android-v1.1.8', 'generic-android-v1.2.0-beta.1', 'v0.4.4',
                       'frames/shelly-wall-display-x1i/v0.1.1'):
            body = self.body_of(marked)
            self.assertIn('<!-- glassworks:superseded -->', body, marked)
            self.assertIn('https://kiln.glassworks.dev', body, marked)
            self.assertIn('Original' if 'Original' in body else 'notes.', body, marked)

        # Current releases and untouched lines must not be edited.
        for untouched in ('generic-android-v1.2.0', 'generic-android-legacy-v1.1.8',
                          'shelly-wall-display-x1i-v0.1.0', 'aqara-s1-plus-v1.2.0',
                          'frames/shelly-wall-display-x1i/v1.0.0'):
            self.assertNotIn('<!-- glassworks:superseded -->', self.body_of(untouched), untouched)

    def test_idempotent_and_respects_existing_important_banner(self):
        existing = '> [!IMPORTANT]\n> **Older alpha release.** Custom note.\n\nOriginal.\n'
        self.add_release('shelly-wall-display-x1i-v0.1.0', existing)
        self.add_release('shelly-wall-display-x1i-v1.1.0', 'Middle notes.\n')
        self.add_release('shelly-wall-display-x1i-v1.2.0', 'Latest notes.\n')
        plan = {
            'version': '1.2.0',
            'channel': 'stable',
            'items': [
                {'kind': 'line', 'name': 'shelly-wall-display-x1i', 'check': 'shelly-wall-display-x1i',
                 'tag': 'shelly-wall-display-x1i-v1.2.0', 'version': '1.2.0', 'status': 'due', 'prerelease': False},
            ],
        }
        r1 = self.run_script(plan)
        self.assertEqual(0, r1.returncode, r1.stderr)
        self.assertEqual(existing, self.body_of('shelly-wall-display-x1i-v0.1.0'))
        self.assertIn('<!-- glassworks:superseded -->', self.body_of('shelly-wall-display-x1i-v1.1.0'))

        # Second run makes zero edit calls.
        (self.state / 'calls.log').unlink()
        r2 = self.run_script(plan)
        self.assertEqual(0, r2.returncode, r2.stderr)
        edits = [c for c in self.calls() if c[:2] == ['release', 'edit']]
        self.assertEqual([], edits)

    def test_prerelease_marks_nothing(self):
        self.add_release('generic-android-v1.2.0', 'Stable notes.\n')
        self.add_release('generic-android-v1.3.0-beta.1', 'Beta notes.\n')
        plan = {
            'version': '1.3.0-beta.1',
            'channel': 'beta',
            'items': [
                {'kind': 'line', 'name': 'generic-android', 'check': 'generic-android',
                 'tag': 'generic-android-v1.3.0-beta.1', 'version': '1.3.0-beta.1', 'status': 'due', 'prerelease': True},
            ],
        }
        r = self.run_script(plan)
        self.assertEqual(0, r.returncode, r.stderr)
        self.assertEqual('Stable notes.\n', self.body_of('generic-android-v1.2.0'))
        edits = [c for c in self.calls() if c[:2] == ['release', 'edit']]
        self.assertEqual([], edits)

    def test_edit_failure_warns_and_continues(self):
        self.add_release('generic-android-v1.0.0', 'Notes 1.0.\n')
        self.add_release('generic-android-v1.1.0', 'Notes 1.1.\n')
        self.add_release('generic-android-v1.2.0', 'Notes 1.2.\n')
        plan = {
            'version': '1.2.0',
            'channel': 'stable',
            'items': [
                {'kind': 'line', 'name': 'generic-android', 'check': 'generic-android',
                 'tag': 'generic-android-v1.2.0', 'version': '1.2.0', 'status': 'due', 'prerelease': False},
            ],
        }
        r = self.run_script(plan, extra_env={'FAKE_GH_FAIL_EDIT': 'generic-android-v1.0.0'})
        self.assertEqual(0, r.returncode, r.stderr)
        self.assertIn('::warning::could not update generic-android-v1.0.0', r.stderr)
        self.assertEqual('Notes 1.0.\n', self.body_of('generic-android-v1.0.0'))
        self.assertIn('<!-- glassworks:superseded -->', self.body_of('generic-android-v1.1.0'))


if __name__ == '__main__':
    unittest.main()

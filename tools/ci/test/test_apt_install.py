""".github/actions/apt-install/install.sh with a fake apt-get: its order, its time limits and what it says (#3673)."""
import importlib.util
import os
import re
import subprocess
import tempfile
import time
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
ACTION = ROOT / '.github/actions/apt-install'
spec = importlib.util.spec_from_file_location('rerun_flakes', ROOT / 'tools/ci/rerun_flakes.py')
rf = importlib.util.module_from_spec(spec)
spec.loader.exec_module(rf)

# Each fake writes its call to $LOG. FAKE_<command><n> says what the nth call does: "hang", an exit code, or nothing (it works).
FAKES = {
    # Runs `timeout` for real; leaves the machine's own files alone.
    'sudo': 'case "$1" in rm | chown) exit 0 ;; esac\nexec "$@"\n',
    'apt-get': '''
case " $* " in
  *" update "*) what=update ;;
  *" --download-only "*) what=download ;;
  *" --no-download "*) what=install ;;
  *) what=unexpected ;;
esac
echo "$what $*" >> "$LOG"
n=$(grep -c "^$what " "$LOG")
do="FAKE_$what$n"
case "${!do:-}" in
  hang) sleep 30 ;;
  '') [ "$what" != download ] || touch "$HOME/.cache/apt-archives/ffmpeg_7_amd64.deb" ;;
  *) exit "${!do}" ;;
esac
''',
    'dpkg': 'echo "dpkg $*" >> "$LOG"\n',
    'dpkg-deb': 'case "$3" in Package) echo ffmpeg ;; Version) echo 7 ;; esac\n',
    'dpkg-query': 'printf 7\n',
}


class AptInstall(unittest.TestCase):
    def install(self, cached=False, **fakes):
        """Runs install.sh. Returns (exit code, output, the commands that ran in order, how long it took)."""
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            (tmp / 'bin').mkdir()
            for name, body in FAKES.items():
                (tmp / 'bin' / name).write_text('#!/usr/bin/env bash\n' + body)
                (tmp / 'bin' / name).chmod(0o755)
            archives = tmp / '.cache/apt-archives'
            archives.mkdir(parents=True)
            if cached:
                (archives / 'ffmpeg_7_amd64.deb').touch()
            log = tmp / 'log'
            log.touch()
            env = {**os.environ, 'PATH': f"{tmp / 'bin'}:{os.environ['PATH']}", 'HOME': str(tmp), 'LOG': str(log),
                   'PACKAGES': 'ffmpeg ninja-build', 'APT_DOWNLOAD_LIMIT': '1', 'APT_UPDATE_LIMIT': '1',
                   'APT_SECOND_DOWNLOAD_LIMIT': '1', 'APT_INSTALL_LIMIT': '1',
                   **{f'FAKE_{k}': v for k, v in fakes.items()}}
            start = time.monotonic()
            done = subprocess.run(['bash', str(ACTION / 'install.sh')], env=env, stdout=subprocess.PIPE,
                                  stderr=subprocess.STDOUT, text=True, timeout=25)
            self.calls = log.read_text().splitlines()
            return done.returncode, done.stdout, [c.split()[0] for c in self.calls], time.monotonic() - start

    def rerun_reason(self, output):
        """What rerun_flakes.py says of the job, whose log shows `::error::` as `##[error]`."""
        return rf.download_failure('##[group]Run bash install.sh\n##[endgroup]\n' + output.replace('::error::', '##[error]')
                                   + '##[error]Process completed with exit code 1.\n')

    def test_a_complete_cache_needs_no_network(self):
        code, out, calls, _ = self.install(cached=True)
        self.assertEqual((code, calls), (0, ['install']), out)
        self.assertIn('ffmpeg_7_amd64.deb', self.calls[0])
        self.assertIn('installed from the cached files; 1 .deb files restored, 1 kept', out)

    def test_an_incomplete_cache_falls_back_to_a_download(self):
        code, out, calls, _ = self.install(cached=True, install1='100')
        self.assertEqual((code, calls), (0, ['install', 'download', 'install']), out)

    def test_without_a_cache_it_downloads_then_installs_offline(self):
        code, out, calls, _ = self.install()
        self.assertEqual((code, calls), (0, ['download', 'install']), out)
        self.assertTrue(self.calls[0].endswith(' --download-only ffmpeg ninja-build'), self.calls[0])
        self.assertNotIn('updating them', out)

    def test_a_hung_download_is_stopped_and_tried_once_more_with_new_lists(self):
        code, out, calls, took = self.install(download1='hang')
        self.assertEqual((code, calls), (0, ['download', 'update', 'download', 'install']), out)
        self.assertIn('apt-install: downloading ffmpeg ninja-build timed out after 1 s', out)
        self.assertIn('installed from updated package lists', out)
        self.assertLess(took, 15)

    def test_a_hung_update_still_leaves_the_second_download(self):
        code, out, calls, _ = self.install(download1='100', update1='hang')
        self.assertEqual((code, calls), (0, ['download', 'update', 'download', 'install']), out)

    def test_a_mirror_that_hangs_every_time_fails_soon_as_a_download(self):
        code, out, calls, took = self.install(download1='hang', update1='hang', download2='hang')
        self.assertEqual((code, calls), (1, ['download', 'update', 'download']), out)
        self.assertIn('::error::apt-install: the download timed out after 1 s', out)
        self.assertLess(took, 20)
        self.assertTrue(self.rerun_reason(out).startswith('apt: a download timed out: '))

    def test_a_failed_install_fails_and_is_no_download(self):
        code, out, _, _ = self.install(install1='100', install2='100')
        self.assertEqual(code, 1, out)
        self.assertIn('::error::apt-install: the install failed with exit code 100', out)
        self.assertIsNone(self.rerun_reason(out))

    def test_dpkg_finishes_a_stopped_install_before_the_next(self):
        code, out, calls, _ = self.install(install1='hang')
        self.assertEqual((code, calls), (0, ['download', 'install', 'dpkg', 'update', 'download', 'install']), out)

    def test_each_command_says_it_starts_before_it_runs(self):
        _, out, _, _ = self.install(download1='100')
        self.assertEqual(re.findall(r'^apt-install: (.*) \(at most \d+ s\)$', out, re.M), [
            'downloading ffmpeg ninja-build', 'updating the package lists', 'downloading ffmpeg ninja-build',
            'installing ffmpeg ninja-build from updated package lists'])

    def test_a_slow_mirror_holds_a_job_for_less_than_five_minutes(self):
        script = (ACTION / 'install.sh').read_text()
        limits = [int(re.search(rf'\$\{{APT_{name}_LIMIT:-(\d+)\}}', script).group(1))
                  for name in ('DOWNLOAD', 'UPDATE', 'SECOND_DOWNLOAD')]
        self.assertLess(sum(limits) + 10 * len(limits), 301)

    def test_the_action_runs_this_script(self):
        self.assertIn('run: bash "$GITHUB_ACTION_PATH/install.sh"\n', (ACTION / 'action.yml').read_text())


if __name__ == '__main__':
    unittest.main()

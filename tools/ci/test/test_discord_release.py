"""tools/ci/discord_release.py: which channel a release goes to, and what it posts."""
import importlib.util
import io
import json
import os
import unittest
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[3]
spec = importlib.util.spec_from_file_location('discord_release', ROOT / 'tools/ci/discord_release.py')
dr = importlib.util.module_from_spec(spec)
spec.loader.exec_module(dr)

URL = 'https://github.com/GlassworksHQ/glassworks/releases/tag/v1.2.3'


class Channel(unittest.TestCase):
    def test_libraries_go_to_ecosystem_updates(self):
        self.assertEqual(dr.channel('libs/improv/v0.1.0'), 'DISCORD_ECOSYSTEM_WEBHOOK')
        self.assertEqual(dr.channel('npm/improv-serial/v0.1.0'), 'DISCORD_ECOSYSTEM_WEBHOOK')

    def test_apps_and_frames_go_to_glassworks_releases(self):
        for tag in ('v0.4.4', 'aqara-s1-plus-v1.0.0', 'generic-android-v0.2.0', 'generic-android-legacy-v0.2.0',
                    'frames/aqara-s1-plus/v1.0.0', 'frames/lululemon-mirror/v1.0.0'):
            self.assertEqual(dr.channel(tag), 'DISCORD_RELEASES_WEBHOOK', tag)


class Message(unittest.TestCase):
    def test_short_notes_are_posted_whole_without_a_link(self):
        body = dr.message({'name': 'Glassworks 1.2.3', 'tagName': 'v1.2.3', 'url': URL, 'body': '**Fixed** a thing.\n'})
        embed = body['embeds'][0]
        self.assertEqual(embed['title'], 'Glassworks 1.2.3')
        self.assertEqual(embed['url'], URL)
        self.assertEqual(embed['description'], '**Fixed** a thing.')
        self.assertEqual(embed['footer'], {'text': 'v1.2.3'})

    def test_long_notes_are_cut_at_a_line_and_link_the_release(self):
        notes = '\n'.join(f'- line {i} ' + 'x' * 40 for i in range(100))
        d = dr.message({'name': 'n', 'tagName': 'v1.2.3', 'url': URL, 'body': notes})['embeds'][0]['description']
        self.assertLess(len(d), 4096)
        self.assertTrue(d.endswith(f'[Full release notes]({URL})'))
        kept = d.split('\n…')[0]
        self.assertTrue(notes.startswith(kept))
        self.assertTrue(kept.endswith('x'))

    def test_no_notes_and_no_name_still_post(self):
        embed = dr.message({'name': '', 'tagName': 'v1.2.3', 'url': URL, 'body': None})['embeds'][0]
        self.assertEqual(embed['title'], 'v1.2.3')
        self.assertIsNone(embed['description'])

    def test_it_never_pings_anyone(self):
        body = dr.message({'name': 'n', 'tagName': 'v1', 'url': URL, 'body': '@everyone'})
        self.assertEqual(body['allowed_mentions'], {'parse': []})


class Webhook(unittest.TestCase):
    def test_only_discord_webhooks_are_accepted(self):
        self.assertTrue(dr.valid_webhook('https://discord.com/api/webhooks/1/abc'))
        self.assertFalse(dr.valid_webhook('https://example.com/api/webhooks/1/abc'))
        self.assertFalse(dr.valid_webhook('http://discord.com/api/webhooks/1/abc'))


class Tags(unittest.TestCase):
    def test_release_tags_are_accepted(self):
        for tag in (
            'v0.4.4', 'v0.1.0-beta.1', 'v1.3.0-beta.1', 'v1.3.0-beta.49',
            'aqara-s1-plus-v1.0.0', 'aqara-s1-plus-v1.3.0-beta.1',
            'generic-android-v1.3.0-beta.1', 'generic-android-legacy-v0.2.0', 'generic-android-legacy-v1.3.0-beta.2',
            'shelly-wall-display-x1i-v1.2.0-beta.2',
            'frames/lululemon-mirror/v1.0.0', 'frames/lululemon-mirror-1.1/v1.1.6',
            'libs/esphome-api/v0.1.1', 'npm/fel/v0.1.0', 'shards/photos/v1.2.0', 'blobs/verify/v2.0.0',
        ):
            self.assertTrue(dr.is_release_tag(tag), tag)

    def test_anything_else_is_refused_before_gh_runs(self):
        # The Release run's published-tags artifact is text: a line that isn't a release tag never reaches gh.
        for tag in (
            '--repo=evil/x', 'main', 'v1.2', 'v01.2.0', 'frames/../v1.0.0', 'V1.0.0', 'a b-v1.0.0', '',
            'v0.0.0-beta.1', 'v1.3.1-beta.1', 'v1.3.0-beta.0', 'v1.3.0-beta.50', 'v1.3.0-beta.01', 'v1.3.0-rc.1',
            'aqara-s1-plus-v1.3.1-beta.1', 'aqara-s1-plus-v1.3.0-rc.1',
            'frames/aqara-s1-plus/v1.3.0-beta.1', 'libs/esphome-api/v0.2.0-beta.1',
            'npm/fel/v0.2.0-beta.1', 'shards/photos/v1.2.0-beta.1', 'blobs/verify/v2.1.0-beta.1',
            'unknown/pkg/v1.0.0', 'aqara-s1-plusv1.0.0',
            '-a-v1.0.0', 'a--b-v1.0.0', 'frames/a.-b/v1.0.0', 'frames/a./v1.0.0', 'frames/a..b/v1.0.0', 'v1.0.0\n',
        ):
            with self.assertRaises(SystemExit, msg=tag):
                dr.main(tag)

    def test_beta_tag_is_accepted_and_skipped_as_prerelease_without_posting(self):
        payload = json.dumps({
            'name': 'Glassworks 1.3.0-beta.1', 'tagName': 'generic-android-v1.3.0-beta.1',
            'url': URL, 'body': 'Beta notes', 'isDraft': False, 'isPrerelease': True,
        })
        res = mock.Mock(stdout=payload)
        with mock.patch.dict(os.environ, {'GITHUB_REPOSITORY': 'GlassworksHQ/glassworks',
                                          'DISCORD_RELEASES_WEBHOOK': 'https://discord.com/api/webhooks/1/abc'}), \
             mock.patch.object(dr.subprocess, 'run', return_value=res) as run, \
             mock.patch.object(dr.urllib.request, 'urlopen') as urlopen, \
             mock.patch('sys.stdout', new_callable=io.StringIO) as out:
            dr.main('generic-android-v1.3.0-beta.1')
        run.assert_called_once()
        urlopen.assert_not_called()
        self.assertIn('draft or pre-release, not posted.', out.getvalue())


class Workflow(unittest.TestCase):
    def test_the_release_buttons_runs_are_posted_from_their_list(self):
        text = (ROOT / '.github/workflows/discord-releases.yml').read_text()
        self.assertIn('workflows: ["Release", "Library release", "npm release"]', text)
        self.assertIn("github.event.workflow_run.event == 'workflow_dispatch'", text)
        self.assertIn('-n published-tags', text)
        # Absent (a dry run) is nothing to post; present but not downloadable fails the job.
        self.assertIn('artifacts?name=published-tags', text)
        self.assertIn("won't download", text)
        self.assertNotIn('2>/dev/null ||', text)
        release = (ROOT / '.github/workflows/release.yml').read_text()
        self.assertIn('name: Release\n', release)
        self.assertIn('name: published-tags', release)


if __name__ == '__main__':
    unittest.main()

"""Tolgee's namespace mapping and the boundary between an export and the checkout."""
import csv
import io
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from test_check import REPO, Repo, check, write
import tolgee
import tolgee_glossary

sys.path.insert(0, str(REPO / 'tools'))
import scratch_git  # noqa: E402

scratch_git.leave_the_real_one()


SHARDS = {
    'shard-photos': 'shards/photos/src/main/shard/words',
    'shard-intercom': 'shards/intercom/src/main/shard/words',
    'shard-gestures': 'shards/gestures/src/main/shard/words',
    'shard-nowplaying': 'shards/nowplaying/src/main/shard/words',
    'shard-mcp': 'shards/mcp/src/main/shard/words',
}


class Configuration(unittest.TestCase):
    def test_config_covers_the_catalogs_checked_in_ci(self):
        config = json.loads((REPO / '.tolgeerc.json').read_text(encoding='utf-8'))
        self.assertEqual(['en'], config['push']['languages'])
        self.assertCountEqual(check.load_languages().keys() - {'en'}, config['pull']['languages'])
        self.assertIsNone(config['pull']['delimiter'])  # settings.screen.brightness stays one key
        kotlin = {c.folder for c in check.kotlin_catalogs(REPO)}
        web = {p for w in (check.WEB_DEFAULT, check.WEB_SITE) for p in (REPO / w[0]).iterdir() if p.is_dir()}
        expected = {folder.name: folder for folder in kotlin | web}
        expected.update({name: REPO / path for name, path in SHARDS.items()})
        self.assertEqual(expected, tolgee.catalogs(REPO))

    def test_only_official_shards_have_explicit_files_for_push_and_seed(self):
        config = json.loads((REPO / '.tolgeerc.json').read_text(encoding='utf-8'))
        expected = [{'path': f'{folder}/{tag}.json', 'language': tag, 'namespace': name}
                    for name, folder in SHARDS.items() for tag in check.load_languages()]
        self.assertCountEqual(expected, config['push']['files'])

    def test_workflow_publishes_shard_words_and_opens_prs_for_translations_only(self):
        workflow = (REPO / '.github/workflows/tolgee.yml').read_text(encoding='utf-8')
        triggers = workflow.split('paths:', 1)[1].split('schedule:', 1)[0]
        paths = [line.strip().removeprefix('- ').strip("'\"") for line in triggers.splitlines()]
        self.assertCountEqual([f'{folder}/*.json' for folder in SHARDS.values()],
                              [path for path in paths if path.startswith('shards/')])
        staged = [line.strip() for line in workflow.split('add-paths: |', 1)[1].splitlines()]
        self.assertCountEqual([f'{folder}/*.json' for folder in SHARDS.values()],
                              [path for path in staged if path.startswith('shards/')])
        self.assertIn(':(exclude)**/en.json', staged)


class Pull(unittest.TestCase):
    def setUp(self):
        repo = Repo({'demo.title': 'Title', 'demo.other': 'Other'}, {'de': {'demo.other': 'Anderes'}})
        self.addCleanup(repo.close)
        self.root = repo.root
        write(self.root, '.tolgeerc.json', (REPO / '.tolgeerc.json').read_text(encoding='utf-8'))
        self.folder = self.root / 'panes/demo/src/main/resources/dev/glassworks/i18n/demo'
        self.export = self.root / 'download'

    def test_only_translations_of_local_english_keys_can_land(self):
        original = (self.folder / 'en.json').read_bytes()
        write(self.export, 'demo/en.json', {'demo.title': 'Changed'})
        write(self.export, 'demo/de.json', {'demo.title': 'Titel', 'obsolete': 'Alt'})
        write(self.export, 'demo/xx.json', {'demo.title': 'Unknown language'})
        write(self.export, 'other/de.json', {'demo.title': 'Unknown namespace'})
        write(self.export, 'demo/pt-BR.json', {'demo.title': 'Título'})
        tolgee.apply_export(self.root, self.export)
        self.assertEqual(original, (self.folder / 'en.json').read_bytes())
        self.assertEqual({'demo.title': 'Titel', 'demo.other': 'Anderes'},
                         json.loads((self.folder / 'de.json').read_text(encoding='utf-8')))
        self.assertEqual({'demo.title': 'Título'}, json.loads((self.folder / 'pt-BR.json').read_text(encoding='utf-8')))
        self.assertEqual({'en.json', 'de.json', 'pt-BR.json'}, {p.name for p in self.folder.iterdir()})

    def commit(self, words):
        write(self.root, str((self.folder / 'de.json').relative_to(self.root)), words)
        for args in (['init', '-q'], ['add', '-A'], ['-c', 'user.name=t', '-c', 'user.email=t@example.com',
                                                    '-c', 'commit.gpgsign=false', 'commit', '-qm', 'words']):
            subprocess.run(['git', *args], cwd=self.root, check=True, capture_output=True)

    def test_text_git_already_replaced_does_not_come_back(self):
        self.commit({'demo.title': 'Alt', 'demo.other': 'Anderes'})
        self.commit({'demo.title': 'Neu', 'demo.other': 'Anderes'})
        write(self.export, 'demo/de.json', {'demo.title': 'Alt', 'demo.other': 'Community'})
        tolgee.apply_export(self.root, self.export)
        self.assertEqual({'demo.title': 'Neu', 'demo.other': 'Community'},
                         json.loads((self.folder / 'de.json').read_text(encoding='utf-8')))

    def test_rejects_accidentally_nested_exports(self):
        write(self.export, 'demo/de.json', {'demo': {'title': 'Titel'}})
        with self.assertRaisesRegex(ValueError, 'flat JSON'):
            tolgee.apply_export(self.root, self.export)

    def test_shard_pull_keeps_the_words_folders_separate_and_skips_hello(self):
        hello = 'shards/hello/src/main/shard/words'
        for folder in [*SHARDS.values(), hello]:
            write(self.root, f'{folder}/en.json', {'title': 'Title', 'other': 'Other'})
            write(self.root, f'{folder}/de.json', {'other': 'Anderes'})
        for namespace, title in [('shard-photos', 'Fotos'), ('shard-intercom', 'Sprechanlage'),
                                 ('shard-hello', 'Hallo'), ('words', 'Falsch')]:
            write(self.export, f'{namespace}/de.json', {'title': title, 'old': 'Alt'})
        write(self.export, 'shard-photos/en.json', {'title': 'Changed'})
        tolgee.apply_export(self.root, self.export)
        for namespace, title in [('shard-photos', 'Fotos'), ('shard-intercom', 'Sprechanlage')]:
            folder = self.root / SHARDS[namespace]
            self.assertEqual({'title': title, 'other': 'Anderes'},
                             json.loads((folder / 'de.json').read_text(encoding='utf-8')))
            self.assertEqual('Title', json.loads((folder / 'en.json').read_text(encoding='utf-8'))['title'])
        self.assertEqual({'other': 'Anderes'}, json.loads((self.root / hello / 'de.json').read_text(encoding='utf-8')))

    def test_shard_cannot_share_a_namespace_with_a_kotlin_catalog(self):
        write(self.root, f'{SHARDS["shard-photos"]}/en.json', {'title': 'Photos'})
        write(self.root, 'core/src/main/resources/dev/glassworks/i18n/shard-photos/en.json', {'title': 'Core'})
        with self.assertRaisesRegex(ValueError, 'Duplicate Tolgee namespace'):
            tolgee.catalogs(self.root)

    def test_two_catalogs_cannot_share_a_namespace(self):
        write(self.root, 'kiln/apps/kiln/src/i18n/catalogs/demo/en.json', {'title': 'Page'})
        with self.assertRaisesRegex(ValueError, 'Duplicate Tolgee namespace'):
            tolgee.catalogs(self.root)


class Glossary(unittest.TestCase):
    def test_the_tables_join_on_the_english_term_and_keep_quoted_notes(self):
        output = io.StringIO()
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            write(folder, 'nl.md', '| English | Dutch | Note |\n|---|---|---|\n| panel | paneel |  |')
            write(folder, 'pl.md', '| panel | panel | use "panel", singular |\n| backup | kopia |  |')
            tolgee_glossary.glossary(folder, output)
        rows = {row['term']: row for row in csv.DictReader(io.StringIO(output.getvalue()))}
        self.assertEqual({'panel', 'backup'}, set(rows))
        self.assertEqual('paneel', rows['panel']['nl'])
        self.assertEqual('panel', rows['panel']['pl'])
        self.assertEqual('', rows['backup']['nl'])
        self.assertIn('use "panel", singular', rows['panel']['description'])

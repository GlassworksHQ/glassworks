"""Tolgee's namespace mapping and the boundary between an export and the checkout."""
import csv
import io
import json
import tempfile
import unittest
from pathlib import Path

from test_check import REPO, Repo, check, write
import tolgee
import tolgee_glossary


class Configuration(unittest.TestCase):
    def test_config_covers_the_catalogs_checked_in_ci(self):
        config = json.loads((REPO / '.tolgeerc.json').read_text(encoding='utf-8'))
        self.assertEqual(['en'], config['push']['languages'])
        self.assertCountEqual(check.load_languages().keys() - {'en'}, config['pull']['languages'])
        self.assertIsNone(config['pull']['delimiter'])  # settings.screen.brightness stays one key
        kotlin = {c.folder for c in check.kotlin_catalogs(REPO)}
        web = {p for p in (REPO / check.WEB_DEFAULT[0]).iterdir() if p.is_dir()}
        self.assertEqual(kotlin | web, set(tolgee.catalogs(REPO).values()))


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

    def test_rejects_accidentally_nested_exports(self):
        write(self.export, 'demo/de.json', {'demo': {'title': 'Titel'}})
        with self.assertRaisesRegex(ValueError, 'flat JSON'):
            tolgee.apply_export(self.root, self.export)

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

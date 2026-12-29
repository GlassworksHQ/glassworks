"""Tolgee's namespace mapping and the boundary between an export and the checkout."""
import csv
import io
import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path
from unittest import mock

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
        # Turning down an edit replaces it in Tolgee without waiting for a catalog to change.
        self.assertIn('tools/i18n/refused.json', paths)

    def test_workflow_overwrites_only_behind_the_variable_and_a_dry_run_never_writes(self):
        workflow = (REPO / '.github/workflows/tolgee.yml').read_text(encoding='utf-8')
        push, rest = workflow.split('\n  push:\n', 2)[-1].split('\n  dry-run:\n')
        dry_run, pull = rest.split('\n  pull:\n')
        steps = push.split('\n      - ')
        gate = "if: vars.TOLGEE_OVERWRITE_ENABLED == 'true'"
        saved = next(i for i, step in enumerate(steps) if 'actions/upload-artifact@' in step)
        written = next(i for i, step in enumerate(steps) if 'tolgee.py overwrite' in step)
        self.assertLess(saved, written)
        self.assertIn(gate, steps[saved])
        self.assertIn(gate, steps[written])
        for command in ('tolgee.py publish', 'tolgee.py fill', 'tolgee.py overwrite', '--apply', 'create-pull-request', 'tolgee push'):
            self.assertNotIn(command, dry_run)
        self.assertNotIn('tolgee.py overwrite', pull)

    def test_every_push_fills_in_empty_texts_and_never_with_keep(self):
        workflow = (REPO / '.github/workflows/tolgee.yml').read_text(encoding='utf-8')
        steps = workflow.split('\n  push:\n', 2)[-1].split('\n  dry-run:\n')[0].split('\n      - ')
        fill = next(step for step in steps if 'tolgee.py fill' in step)
        # Neither the switch for overwriting nor a text the overwrite could not replace holds it back.
        self.assertIn("if: ${{ !cancelled() && steps.staged.outcome == 'success' }}", fill)
        staged = next(step for step in steps if '--stage' in step)
        self.assertIn('id: staged', staged)
        self.assertNotIn('if:', staged)
        code = [line for line in workflow.splitlines() if not line.lstrip().startswith('#')]
        self.assertNotIn('KEEP', '\n'.join(code))
        self.assertNotIn('KEEP', (REPO / 'tools/i18n/tolgee.py').read_text(encoding='utf-8'))

    def test_only_refused_english_lets_a_run_go_on_and_it_still_ends_red(self):
        workflow = (REPO / '.github/workflows/tolgee.yml').read_text(encoding='utf-8')
        steps = workflow.split('\n  push:\n', 2)[-1].split('\n  dry-run:\n')[0].split('\n      - ')
        publish = next(step for step in steps if 'tolgee.py publish' in step)
        self.assertIn('id: publish', publish)
        self.assertNotIn('continue-on-error', '\n'.join(steps))
        self.assertIn("if: ${{ !cancelled() && steps.publish.outputs.refused == 'true' }}", steps[-1])
        self.assertIn('exit 1', steps[-1])

    @unittest.skipUnless(shutil.which('bash') and os.name == 'posix', "runs the step's own script")
    def test_the_publish_step_goes_on_only_after_success_or_refused_english(self):
        workflow = (REPO / '.github/workflows/tolgee.yml').read_text(encoding='utf-8')
        publish = next(step for step in workflow.split('\n      - ') if 'tolgee.py publish' in step)
        # As Actions runs it, with publish ending each way it can.
        script = '\n'.join(line[10:] for line in publish.split('run: |\n')[1].splitlines())
        for ends, status, output in [(0, 0, ''), (tolgee.ONLY_REFUSED, 0, 'refused=true\n'), (1, 1, ''), (2, 2, '')]:
            with self.subTest(ends), tempfile.TemporaryDirectory() as tmp:
                Path(tmp, 'output').touch()
                Path(tmp, 'step.sh').write_text(f'python3() {{ return {ends}; }}\nGITHUB_OUTPUT=output\n{script}\n',
                                                encoding='utf-8', newline='\n')
                done = subprocess.run(['bash', '-e', 'step.sh'], cwd=tmp)
                self.assertEqual((status, output), (done.returncode, Path(tmp, 'output').read_text(encoding='utf-8')))

    def test_workflow_puts_no_expression_into_a_shell_command(self):
        workflow = (REPO / '.github/workflows/tolgee.yml').read_text(encoding='utf-8')
        indent = None
        for line in workflow.splitlines():
            here = len(line) - len(line.lstrip())
            if indent is not None and line.strip() and here <= indent:
                indent = None
            if line.lstrip(' -').startswith('run:'):
                indent = line.index('run:')
            if indent is not None:
                self.assertNotIn('${{', line)


class Sync(unittest.TestCase):
    """A repo with one catalog, `demo`, and an export from Tolgee beside it."""

    def setUp(self):
        repo = Repo({'demo.title': 'Title', 'demo.other': 'Other'}, {'de': {'demo.other': 'Anderes'}})
        self.addCleanup(repo.close)
        self.root = repo.root
        write(self.root, '.tolgeerc.json', (REPO / '.tolgeerc.json').read_text(encoding='utf-8'))
        self.folder = self.root / 'panes/demo/src/main/resources/dev/glassworks/i18n/demo'
        self.export = self.root / 'download'
        self.git('init', '-q')

    def git(self, *args):
        subprocess.run(['git', '-c', 'user.name=t', '-c', 'user.email=t@example.com', '-c', 'commit.gpgsign=false',
                        '-c', 'core.autocrlf=false', *args], cwd=self.root, check=True, capture_output=True)

    def commit(self, language='de', **words):
        """Commit [words] as the demo catalog's [language]: `title='Neu'` is `demo.title`."""
        write(self.folder, f'{language}.json', {f'demo.{key}': text for key, text in words.items()})
        self.git('add', '-A', '--', 'panes')
        self.git('commit', '-qm', 'words')

    def exported(self, language='de', **words):
        write(self.export, f'demo/{language}.json', {f'demo.{key}': text for key, text in words.items()})

    def compare(self):
        if not (self.root / '.git/logs/HEAD').exists():
            self.git('add', '-A', '--', 'panes')
            self.git('commit', '-qm', 'start')
        return tolgee.compare(self.root, self.export, ['HEAD'])

    def pull(self):
        differences = self.compare()
        with redirect_stdout(io.StringIO()):
            tolgee.apply(self.root, differences)
        return differences

    def statuses(self):
        return {(d.language, d.key): d.status for d in self.compare() if d.status not in ('missing', 'english')}

    def words(self, language='de'):
        return json.loads((self.folder / f'{language}.json').read_text(encoding='utf-8'))


class Pull(Sync):
    def test_only_translations_of_local_english_keys_can_land(self):
        original = (self.folder / 'en.json').read_bytes()
        write(self.export, 'demo/en.json', {'demo.title': 'Changed'})
        write(self.export, 'demo/de.json', {'demo.title': 'Titel', 'obsolete': 'Alt'})
        write(self.export, 'demo/xx.json', {'demo.title': 'Unknown language'})
        write(self.export, 'other/de.json', {'demo.title': 'Unknown namespace'})
        write(self.export, 'demo/pt-BR.json', {'demo.title': 'Título'})
        self.pull()
        self.assertEqual(original, (self.folder / 'en.json').read_bytes())
        self.assertEqual({'demo.title': 'Titel', 'demo.other': 'Anderes'},
                         json.loads((self.folder / 'de.json').read_text(encoding='utf-8')))
        self.assertEqual({'demo.title': 'Título'}, json.loads((self.folder / 'pt-BR.json').read_text(encoding='utf-8')))
        self.assertEqual({'en.json', 'de.json', 'pt-BR.json'}, {p.name for p in self.folder.iterdir()})

    def test_text_git_already_replaced_does_not_come_back(self):
        self.commit(title='Alt', other='Anderes')
        self.commit(title='Neu', other='Anderes')
        self.exported(title='Alt', other='Community')
        self.pull()
        self.assertEqual({'demo.title': 'Neu', 'demo.other': 'Community'}, self.words())

    def test_a_bad_translation_does_not_stop_the_good_ones(self):
        self.commit('en', title='{n, plural, one {# timer} other {# timers}}', other='Hello {name}', third='Third')
        self.commit(title='{n, plural, one {# Timer} other {# Timer}}', other='Hallo {name}')
        self.exported(title='{n, plural, other {# Wecker}}', other='Servus {nome}', third='Drittes')
        differences = self.pull()
        self.assertEqual({'demo.title': '{n, plural, one {# Timer} other {# Timer}}', 'demo.other': 'Hallo {name}',
                          'demo.third': 'Drittes'}, self.words())
        left_out = {d.key: (d.file, d.language, d.reasons) for d in differences if d.status == 'invalid'}
        file = (self.folder / 'de.json').relative_to(self.root).as_posix()
        self.assertEqual({'demo.title': (file, 'de', ['de needs plural form one too']),
                          'demo.other': (file, 'de', ["uses ['nome'], English ['name']"])}, left_out)
        catalogs = check.kotlin_catalogs(self.root)
        catalogs[0].used = set(json.loads((self.folder / 'en.json').read_text(encoding='utf-8')))
        self.assertEqual([], check.check_catalogs(catalogs, check.load_languages(), self.root))

    def test_every_kind_of_text_the_checks_refuse_is_left_out(self):
        self.commit('en', title='Title', other='{n, plural, one {# timer} other {# timers}}')
        for key, text in [('title', 'undefined'), ('title', 'Titel {'), ('title', '{n, date}'), ('title', 'Titel {x}'),
                          ('title', '{x, select, other {' * 2000), ('other', '{n, plural, one {#} few {#} other {# T}}')]:
            with self.subTest(text[:40]):
                self.exported(**{key: text})
                self.assertEqual({('de', f'demo.{key}'): 'invalid'}, self.statuses())

    def test_a_text_tolgee_only_wrote_differently_is_no_edit(self):
        # What Tolgee makes of a plural: the words around it go into each form, and a form like `other` is dropped.
        self.commit('en', title='Up to {n, plural, one {# try} other {# tries}} left', other='From {n} devices')
        self.commit(title='Noch {n, plural, one {# Versuch} other {# Versuch}} übrig', other='Von {n} Geräten')
        self.exported('en', title='{n, plural, one {Up to # try left} other {Up to # tries left}}',
                      other='{n, plural, other {From {n} devices}}')
        self.exported(title='{n, plural, other {Noch # Versuch übrig}}', other='{n, plural, other {Von {n} Geräten}}')
        self.assertEqual({}, self.statuses())
        self.assertNotIn('english', [d.status for d in self.compare()])

    def test_an_older_text_is_known_when_tolgee_wrote_it_differently(self):
        self.commit('en', title='{n, plural, one {# try} other {# tries}} left')
        self.commit(title='{n, plural, one {# Versuch} other {# Versuch}} über')
        self.commit(title='{n, plural, one {Noch # Versuch} other {Noch # Versuche}}')
        self.exported('en', title='{n, plural, one {# try left} other {# tries left}}')
        self.exported(title='{n, plural, other {# Versuch über}}')
        self.assertEqual({('de', 'demo.title'): 'replaced'}, self.statuses())

    def test_an_empty_form_that_tolgee_dropped_stays_in_git(self):
        words = '{n, plural, =0 {} one {# Timer} other {# Wecker}}'
        self.commit('en', title='{n, plural, =0 {} one {# timer} other {# timers}}')
        self.commit(title=words)
        self.exported('en', title='{n, plural, one {# timer} other {# timers}}')
        self.exported(title='{n, plural, one {# Timer} other {# Wecker}}')
        self.pull()
        self.assertEqual({'demo.title': words}, self.words())
        self.assertEqual([], [d for d in self.compare() if d.status != 'missing'])

    def test_a_text_from_resolving_a_merge_is_gits(self):
        self.commit(title='Anfang')
        self.git('checkout', '-q', '-b', 'side')
        self.commit(title='Dort')
        self.git('checkout', '-q', '-')
        self.commit(title='Hier')
        self.git('merge', '-q', '--no-commit', '-s', 'ours', 'side')
        self.commit(title='Beides')
        self.commit(title='Danach')
        self.exported(title='Beides')
        self.assertEqual({('de', 'demo.title'): 'replaced'}, self.statuses())

    def test_an_old_catalog_that_is_no_catalog_is_ignored(self):
        self.commit(title='Alt')
        for broken in ('[]', '"Alt"', 'null', '{', '[' * 100_000):
            write(self.folder, 'de.json', broken)
            self.git('add', '-A', '--', 'panes')
            self.git('commit', '-qm', 'broken')
        self.commit(title='Neu')
        self.exported(title='Alt')
        self.assertEqual({('de', 'demo.title'): 'replaced'}, self.statuses())

    def test_a_community_edit_that_was_turned_down_stays_out_and_another_one_comes_in(self):
        self.commit(title='Titel')
        self.exported(title='Tittel')
        self.assertEqual({('de', 'demo.title'): 'edit'}, self.statuses())
        write(self.root, 'tools/i18n/refused.json', {'demo/de': {'demo.title': 'Tittel'}})
        self.assertEqual({('de', 'demo.title'): 'replaced'}, self.statuses())
        self.pull()
        self.assertEqual({'demo.title': 'Titel'}, self.words())
        self.exported(title='{n, plural, other {Tittel}}')
        self.assertEqual({('de', 'demo.title'): 'replaced'}, self.statuses())
        self.exported(title='Überschrift')
        self.pull()
        self.assertEqual({'demo.title': 'Überschrift'}, self.words())

    def test_the_edits_turned_down_name_texts_git_has(self):
        folders = tolgee.catalogs(REPO)
        for where, keys in json.loads((REPO / 'tools/i18n/refused.json').read_text(encoding='utf-8')).items():
            namespace, language = where.split('/')
            texts = json.loads((folders[namespace] / f'{language}.json').read_text(encoding='utf-8'))
            for key, text in keys.items():
                self.assertNotEqual(tolgee.meaning(text), tolgee.meaning(texts[key]), key)

    def test_an_older_text_stays_out_after_english_changed(self):
        self.commit('en', title='Settings → Labs has the details.')
        self.commit(title='Details unter Einstellungen → Labor.')
        self.commit('en', title='Settings → {page} has the details.')
        self.exported('en', title='Settings → Labs has the details.')
        self.exported(title='Details unter Einstellungen → Labor.')
        # Git took the outdated translation out, and nobody has translated the new English yet.
        self.commit()
        self.assertEqual({('de', 'demo.title'): 'removed'}, self.statuses())
        self.pull()
        self.assertEqual({}, self.words())
        self.commit(title='Details unter Einstellungen → {page}.')
        self.assertEqual({('de', 'demo.title'): 'replaced'}, self.statuses())
        # A community edit of the old English has the old arguments: left out and listed, never overwritten.
        self.exported(title='Mehr dazu unter Einstellungen → Labor.')
        self.assertEqual({('de', 'demo.title'): 'invalid'}, self.statuses())

    def test_a_partial_export_changes_nothing_it_does_not_have(self):
        self.commit(title='Titel', other='Anderes')
        self.exported(other='Community')
        differences = self.pull()
        self.assertEqual({'demo.title': 'Titel', 'demo.other': 'Community'}, self.words())
        self.assertEqual({('de', 'demo.other'): 'edit', ('de', 'demo.title'): 'missing'},
                         {(d.language, d.key): d.status for d in differences if d.language != 'en'})
        self.export = self.root / 'nothing'
        self.assertEqual({'missing', 'english'}, {d.status for d in self.pull()})

    def test_texts_of_another_branch_and_an_earlier_folder_count_as_gits(self):
        self.commit(title='Titel')
        self.git('checkout', '-q', '-b', 'release')
        self.commit(title='Nur dort')
        self.git('checkout', '-q', '-')
        old = self.root / 'core/src/main/resources/dev/glassworks/i18n/demo/de.json'
        old.parent.mkdir(parents=True)
        write(old.parent, 'de.json', {'demo.other': 'Früher'})
        self.git('add', '-A', '--', 'core')
        self.git('commit', '-qm', 'elsewhere')
        old.unlink()
        self.git('add', '-A', '--', 'core')
        self.commit(title='Titel', other='Jetzt')
        self.exported(title='Nur dort', other='Früher')
        self.assertEqual({('de', 'demo.title'): 'edit', ('de', 'demo.other'): 'replaced'}, self.statuses())
        found = tolgee.compare(self.root, self.export, ['HEAD', 'release'])
        self.assertEqual({'replaced'}, {d.status for d in found if d.language == 'de'})

    def test_rejects_accidentally_nested_exports(self):
        write(self.export, 'demo/de.json', {'demo': {'title': 'Titel'}})
        with self.assertRaisesRegex(ValueError, 'flat JSON'):
            self.pull()

    def test_shard_pull_keeps_the_words_folders_separate_and_skips_hello(self):
        hello = 'shards/hello/src/main/shard/words'
        for folder in [*SHARDS.values(), hello]:
            write(self.root, f'{folder}/en.json', {'title': 'Title', 'other': 'Other'})
            write(self.root, f'{folder}/de.json', {'other': 'Anderes'})
        for namespace, title in [('shard-photos', 'Fotos'), ('shard-intercom', 'Sprechanlage'),
                                 ('shard-hello', 'Hallo'), ('words', 'Falsch')]:
            write(self.export, f'{namespace}/de.json', {'title': title, 'old': 'Alt'})
        write(self.export, 'shard-photos/en.json', {'title': 'Changed'})
        self.pull()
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


class FakeTolgee:
    """Tolgee behind its CLI: [texts] by language, namespace and key. It keeps the [protected] ones, as the real one."""

    def __init__(self, **texts):
        self.texts = {('de', 'demo', f'demo.{key}'): text for key, text in texts.items()}
        self.protected = set()
        self.silent = set()
        self.busy = 0
        self.pushed = []

    def run(self, command, **_):
        languages = command[command.index('--languages') + 1:]
        if 'pull' in command:
            for tag, namespace, key in self.texts:
                if tag in languages:
                    file = Path(command[command.index('--path') + 1], namespace, f'{tag}.json')
                    held = json.loads(file.read_text(encoding='utf-8')) if file.exists() else {}
                    write(file.parent, file.name, held | {key: self.texts[tag, namespace, key]})
            return self.answer()
        if self.busy:
            self.busy -= 1
            return mock.Mock(returncode=1, stdout='API reported a server error. [status: 500, code: x]')
        config = Path(command[command.index('--config') + 1])
        kept = []
        for file in json.loads(config.read_text(encoding='utf-8'))['push']['files']:
            for key, text in json.loads((config.parent / file['path']).read_text(encoding='utf-8')).items():
                where = file['language'], file['namespace'], key
                if file['language'] not in languages:
                    continue
                self.pushed.append(where)
                if where in self.silent:
                    continue
                if where in self.protected:
                    kept.append(f'{key} (namespace: {file["namespace"]}) {file["language"]}')
                else:
                    self.texts[where] = text
        return self.answer(*(['', '🟡 Some translations cannot be updated:', *kept, ''] if kept else []))

    def answer(self, *lines):
        return mock.Mock(returncode=0, stdout='\n'.join([*lines, '✅ Done!']))

    def send(self, repo, name, meanwhile=lambda: None):
        """Push what is staged as [name] to this Tolgee. [meanwhile] happens in each pause after a server error."""
        out = io.StringIO()
        with mock.patch.object(tolgee.subprocess, 'run', self.run), redirect_stdout(out), \
                mock.patch.object(tolgee.time, 'sleep', side_effect=lambda _: meanwhile()):
            return tolgee.send(repo / 'staged', repo / 'download', name), out.getvalue()

    def overwrite(self, repo, meanwhile=lambda: None):
        return self.send(repo, 'replace', meanwhile)


class Push(Sync):
    """What goes over Tolgee's text, and what never does."""

    def older(self):
        """Three texts Git has replaced, staged, and the Tolgee that still has the older ones."""
        self.commit('en', title='Title', other='{n, plural, one {# other} other {# others}}', third='Third')
        self.commit(title='Alt', other='{n, plural, one {# Alter} other {# Alte}}', third='Alt drei')
        self.commit(title='Neu', other='Noch {n, plural, one {#} other {#}} da', third='Neu drei')
        old = {'title': 'Alt', 'other': '{n, plural, one {# Alter} other {# Alte}}', 'third': 'Alt drei'}
        self.exported('en', other='{n, plural, one {# other} other {# others}}')
        self.exported(**old)
        self.assertEqual({'replaced'}, set(self.statuses().values()))
        self.staged()
        return FakeTolgee(**old)

    def held(self, server):
        return {key.removeprefix('demo.'): text for (_, _, key), text in server.texts.items()}

    def test_a_protected_text_stops_no_other_and_is_named(self):
        server = self.older()
        server.protected = {('de', 'demo', 'demo.title')}
        with tempfile.TemporaryDirectory() as tmp:
            summary = Path(tmp, 'summary')
            with mock.patch.dict(os.environ, {'GITHUB_STEP_SUMMARY': str(summary)}):
                failed, log = server.overwrite(self.root)
            self.assertEqual(["texts that still aren't Git's after the push: 1"], failed)
            told = summary.read_text(encoding='utf-8')
        self.assertEqual({'title': 'Alt', 'other': 'Noch {n, plural, one {#} other {#}} da', 'third': 'Neu drei'},
                         self.held(server))
        self.assertIn("Still not Git's text in Tolgee: 1\n  de demo.title in demo/de.json", log)
        self.assertIn("Still not Git's text in Tolgee", told)
        self.assertNotIn('third', told)

    def test_a_text_tolgee_only_writes_differently_counts_as_replaced(self):
        server = self.older()
        answer, server.answer = server.answer, lambda *lines: (server.texts.update({
            where: '{n, plural, other {Noch # da}}' for where, text in server.texts.items() if text.startswith('Noch')}),
            answer(*lines))[1]
        self.assertEqual([], server.overwrite(self.root)[0])

    def test_an_edit_since_the_comparison_is_left_alone(self):
        server = self.older()
        server.texts['de', 'demo', 'demo.title'] = 'Von der Community'
        del server.texts['de', 'demo', 'demo.third']
        failed, log = server.overwrite(self.root)
        self.assertEqual([], failed)
        self.assertEqual([('de', 'demo', 'demo.other')], server.pushed)
        self.assertEqual({'title': 'Von der Community', 'other': 'Noch {n, plural, one {#} other {#}} da'},
                         self.held(server))
        self.assertIn('Edited in Tolgee during this run: 1\n  de demo.title in', log)
        self.assertIn('Deleted or missing in Tolgee: 1\n  de demo.third in', log)

    def test_a_download_without_a_file_or_most_of_it_replaces_nothing_and_fails(self):
        whole = self.older().texts
        for gone in (['title', 'other'], ['title', 'other', 'third']):
            with self.subTest(len(gone)):
                server = FakeTolgee()
                server.texts = dict(whole)
                for key in gone:
                    del server.texts['de', 'demo', f'demo.{key}']
                failed, log = server.overwrite(self.root)
                self.assertEqual(['de'], failed)
                self.assertEqual([], server.pushed)
                self.assertIn(f'demo/de.json lacks {len(gone)} of the 3 texts', log)
                self.assertIn('Deleted or missing in Tolgee: 0', log)

    def test_a_result_that_cannot_be_downloaded_whole_is_no_success(self):
        server = self.older()
        run = server.run

        def cli(command, **how):
            if server.pushed:
                server.texts.clear()
            return run(command, **how)
        server.run = cli
        failed, log = server.overwrite(self.root)
        self.assertEqual(['the check of the result'], failed)
        self.assertIn("Still not Git's text in Tolgee: 0", log)

    def test_an_edit_or_a_deletion_right_after_the_overwrite_is_not_called_protection(self):
        server = self.older()
        run = server.run

        def cli(command, **how):
            if server.pushed:
                server.texts['de', 'demo', 'demo.title'] = 'Von der Community'
                server.texts.pop(('de', 'demo', 'demo.third'), None)
            return run(command, **how)
        server.run = cli
        with tempfile.TemporaryDirectory() as tmp, \
                mock.patch.object(tolgee, 'read_export', wraps=tolgee.read_export) as read:
            summary = Path(tmp, 'summary')
            with mock.patch.dict(os.environ, {'GITHUB_STEP_SUMMARY': str(summary)}):
                failed, log = server.overwrite(self.root)
            told = summary.read_text(encoding='utf-8')
        self.assertEqual(["texts that still aren't Git's after the push: 2"], failed)
        self.assertIn('Tolgee may protect them, or someone edited or deleted them right after it.', told)
        # The staged file, the first export, the look before the import and the one after it.
        self.assertEqual(4, read.call_count)

    def test_an_edit_an_earlier_try_found_is_still_reported_if_the_last_one_fails(self):
        server = self.older()
        server.busy = 1
        server.texts['de', 'demo', 'demo.title'] = 'Von der Community'

        def down():
            server.answer = lambda *_: mock.Mock(returncode=1, stdout='[status: 403]')
        failed, log = server.overwrite(self.root, down)
        self.assertEqual(['de'], failed)
        self.assertIn('Edited in Tolgee during this run: 1\n  de demo.title in', log)

    def test_an_edit_while_waiting_after_a_server_error_is_left_alone(self):
        server = self.older()
        server.busy = 1
        failed, _ = server.overwrite(self.root, lambda: server.texts.update(
            {('de', 'demo', 'demo.title'): 'Von der Community'}))
        self.assertEqual([], failed)
        self.assertEqual({'title': 'Von der Community', 'other': 'Noch {n, plural, one {#} other {#}} da',
                          'third': 'Neu drei'}, self.held(server))

    def test_a_language_that_cannot_be_downloaded_is_not_overwritten(self):
        server = self.older()
        server.answer = lambda *_: mock.Mock(returncode=1, stdout='[status: 403]')
        self.assertEqual(['de'], server.overwrite(self.root)[0])
        self.assertEqual([], server.pushed)

    def staged(self):
        folder = self.root / 'staged'
        tolgee.stage(self.root, self.compare(), folder)
        return {name: {path.relative_to(folder / name).as_posix(): json.loads(path.read_text(encoding='utf-8'))
                       for path in (folder / name).rglob('*.json')} for name in ('fill', 'replace', 'restore')}

    def test_stages_only_the_older_git_texts_and_a_way_back(self):
        self.commit('en', title='Title', other='Other {n}', third='Third', fourth='Fourth')
        self.commit(title='Alt', other='Anderes {n}', third='Drittes')
        self.commit(title='Neu', other='Anders {n}', third='Drittes', fourth='Viertes')
        self.exported(title='Alt', other='Von der Community {m}', third='Auch von der Community', retired='Weg')
        self.exported('xx', title='Alt')
        self.assertEqual({('de', 'demo.title'): 'replaced', ('de', 'demo.other'): 'invalid',
                          ('de', 'demo.third'): 'edit'}, self.statuses())
        staged = self.staged()
        config = staged['replace'].pop('tolgeerc.json')
        self.assertEqual({'demo/de.json': {'demo.title': 'Neu'}}, staged['replace'])
        self.assertEqual({'projectId': 37243, 'format': 'JSON_ICU', 'push': {
            'files': [{'path': 'demo/de.json', 'language': 'de', 'namespace': 'demo'}], 'languages': ['de'],
            'forceMode': 'OVERRIDE', 'overrideMode': 'ALL', 'overrideKeyDescriptions': False,
            'removeOtherKeys': False}}, config)
        self.assertEqual(config, staged['restore'].pop('tolgeerc.json'))
        self.assertEqual({'demo/de.json': {'demo.title': 'Alt'}}, staged['restore'])
        # The fourth has a German text in Git and none in Tolgee, but no English there either.
        self.assertEqual({'tolgeerc.json'}, set(staged['fill']))

    def test_fills_in_what_is_empty_in_tolgee_and_nothing_else(self):
        self.commit('en', title='Title', other='Other', third='Third', fourth='{n} timers', fifth='Fifth')
        self.commit(title='Titel', other='Anderes', third='Drittes',
                    fourth='{n, plural, one {# Timer} other {# Wecker}}')
        self.exported('en', title='Title', other='Other', third='Third', fourth='{n} timers', fifth='Fifth')
        self.exported(title='', third='Von der Community')
        self.assertEqual({'demo.title': 'missing', 'demo.other': 'missing', 'demo.third': 'edit', 'demo.fourth': 'held'},
                         {d.key: d.status for d in self.compare() if d.language == 'de'})
        self.assertEqual({'demo/de.json': {'demo.title': 'Titel', 'demo.other': 'Anderes'}},
                         {name: texts for name, texts in self.staged()['fill'].items() if name != 'tolgeerc.json'})
        server = FakeTolgee(title='', third='Von der Community')
        # Someone typed one of them since the comparison.
        server.texts['de', 'demo', 'demo.other'] = 'Eben getippt'
        failed, log = server.send(self.root, 'fill')
        self.assertEqual([], failed)
        self.assertEqual([('de', 'demo', 'demo.title')], server.pushed)
        self.assertEqual({'title': 'Titel', 'other': 'Eben getippt', 'third': 'Von der Community'}, self.held(server))
        self.assertIn("Now Git's text in Tolgee: 1\nEdited in Tolgee during this run: 1\n  de demo.other in", log)

    def test_a_cut_off_download_shows_in_another_namespace_when_the_staged_one_was_empty(self):
        self.commit('en', title='Title')
        self.commit(title='Titel')
        self.exported('en', title='Title')
        write(self.export, 'elsewhere/de.json', {'a': 'Eins', 'b': 'Zwei'})
        write(self.export, 'elsewhere/fr.json', {'a': 'Un'})
        self.staged()
        elsewhere = {('de', 'elsewhere', 'a'): 'Eins', ('de', 'elsewhere', 'b'): 'Zwei'}
        for gone_from in ('the look before the import', 'the check after it'):
            with self.subTest(gone_from):
                server = FakeTolgee()
                server.texts.update(elsewhere)
                run = server.run

                def cli(command, run=run, server=server, after=gone_from == 'the check after it', **how):
                    if not after or server.pushed:
                        server.texts = {where: text for where, text in server.texts.items() if where[1] != 'elsewhere'}
                    return run(command, **how)
                server.run = cli
                failed, log = server.send(self.root, 'fill')
                self.assertIn('elsewhere/de.json lacks 2 of the 2 texts', log)
                if gone_from == 'the look before the import':
                    self.assertEqual((['de'], []), (failed, server.pushed))
                else:
                    self.assertEqual(['the check of the result'], failed)
        server = FakeTolgee()
        server.texts.update(elsewhere)
        self.assertEqual([], server.send(self.root, 'fill')[0])
        self.assertEqual([('de', 'demo', 'demo.title')], server.pushed)

    def test_a_language_that_fails_costs_only_itself(self):
        self.commit('en', title='Title')
        for language, title in (('de', 'Titel'), ('fr', 'Titre'), ('es', 'Título')):
            self.commit(language, title=title)
        self.exported('en', title='Title')
        self.staged()
        server = FakeTolgee()
        run = server.run

        def cli(command, **how):
            if 'push' in command and command[-1] == 'fr':
                return mock.Mock(returncode=1, stdout='[status: 400]')
            return run(command, **how)
        server.run = cli
        failed, log = server.send(self.root, 'fill')
        self.assertEqual(['fr'], failed)
        self.assertEqual({'de', 'es'}, {language for language, _, _ in server.texts})
        self.assertIn("Now Git's text in Tolgee: 2", log)

    def test_a_push_that_leaves_a_text_empty_ends_red_and_names_it(self):
        self.commit('en', title='Title', other='Other')
        self.commit(title='Titel', other='Anderes')
        self.exported('en', title='Title', other='Other')
        self.staged()
        server = FakeTolgee()
        # As KEEP did with an empty translation: not a word, and success.
        server.silent = {('de', 'demo', 'demo.other')}
        failed, log = server.send(self.root, 'fill')
        self.assertEqual(["texts that still aren't Git's after the push: 1"], failed)
        self.assertIn("Still not Git's text in Tolgee: 1\n  de demo.other in demo/de.json", log)

    def test_a_text_that_cannot_be_pushed_is_a_warning(self):
        self.commit('en', title='{n} timers')
        self.commit(title='{n, plural, one {# Timer} other {# Wecker}}')
        self.exported('en', title='{n} timers')
        out = io.StringIO()
        with mock.patch.object(tolgee, 'compare', return_value=self.compare()), redirect_stdout(out), \
                mock.patch.object(check, 'ROOT', self.root), mock.patch.dict(os.environ, {'GITHUB_ACTIONS': 'true'}):
            os.environ.pop('GITHUB_STEP_SUMMARY', None)
            tolgee.main(['compare', str(self.export), '--stage', str(self.root / 'staged')])
        self.assertIn('\n::warning::1 Git texts cannot be pushed', out.getvalue())

    def test_nothing_to_replace_pushes_nothing(self):
        self.commit(title='Titel')
        self.exported(title='Community')
        self.assertEqual({'tolgeerc.json'}, set(self.staged()['replace']))
        with mock.patch.object(tolgee, 'run_cli', side_effect=AssertionError):
            self.assertEqual([], tolgee.send(self.root / 'staged', self.export, 'replace'))

    def test_a_plural_that_would_make_tolgee_rewrite_other_texts_is_held(self):
        self.commit('en', title='{n} timers')
        self.commit(title='{n} Uhren')
        self.commit(title='{n, plural, one {# Timer} other {# Wecker}}')
        self.exported('en', title='{n} timers')
        self.exported(title='{n} Uhren')
        self.assertEqual({('de', 'demo.title'): 'held'}, self.statuses())
        self.exported('en', title='{count, plural, other {{n} timers}}')
        self.exported(title='{count, plural, other {{n} Uhren}}')
        self.assertEqual({('de', 'demo.title'): 'held'}, self.statuses())
        self.exported('en', title='{n, plural, other {{n} timers}}')
        self.exported(title='{n, plural, other {{n} Uhren}}')
        self.assertEqual({('de', 'demo.title'): 'replaced'}, self.statuses())


class Meaning(unittest.TestCase):
    def same(self, a, b):
        return tolgee.meaning(a) == tolgee.meaning(b)

    def test_the_same_message_written_another_way(self):
        for a, b in [('{n, plural, one {#} other {#}}', '{n, plural, other {#}}'),
                     ('a {n, plural, one {x} other {y}} b', '{n, plural,\n one {a x b}\n other {a y b}\n}'),
                     ('{n, plural, one {x} other {y}}', '{n, plural, other {y} one {x}}'),
                     ('{n, plural, =0 {} one {x} other {y}}', '{n, plural, one {x} other {y}}'),
                     ('{ n }', '{n}'), ("don't", "don''t"), ("'{'x'}'", "'{x}'"), ('Plain', '{n, plural, other {Plain}}'),
                     ('{n, plural, =01 {x} other {y}}', '{n, plural, =1 {x} other {y}}')]:
            with self.subTest(a):
                self.assertTrue(self.same(a, b))

    def test_another_message(self):
        for a, b in [('{n, plural, one {x} other {y}}', '{n, plural, other {y}}'), ('{n}', '{m}'), ('Alt', 'alt'),
                     ('Alt', 'Alt '), ('{n, plural, one {x} other {y}}', '{m, plural, one {x} other {y}}'),
                     # Tolgee drops an empty form of a key's own plural only, and never one that has words around it.
                     ('{x, select, other {{n, plural, =0 {} other {b}}}}', '{x, select, other {{n, plural, other {b}}}}'),
                     ('a {n, plural, =0 {} other {b}}', '{n, plural, other {a b}}'),
                     # `#` groups the digits and `{n}` does not.
                     ('{n, plural, other {#}}', '{n, plural, other {{n}}}'), ("'{n}'", '{n}'),
                     ('{n, plural, one {x} other {y}}', '{n, select, one {x} other {y}}'), ('{', '{ ')]:
            with self.subTest(a):
                self.assertFalse(self.same(a, b))

    def test_every_catalog_text_survives_tolgees_way_of_writing_plurals(self):
        for folder in tolgee.catalogs(REPO).values():
            for path in folder.glob('*.json'):
                for key, text in json.loads(path.read_text(encoding='utf-8')).items():
                    if not tolgee.plural_argument(text):
                        self.assertTrue(self.same(text, f'{{n, plural, other {{{text}}}}}') or '#' in text, key)

    def test_a_long_row_of_plurals_does_not_grow_without_end(self):
        tolgee.meaning('{n, plural, one {a} other {b}}' * 200)


class Telling(unittest.TestCase):
    NASTY = '|<img src=x>`[a](http://b)\n::error::x\n##[command]x\u202e'

    def differences(self):
        return [tolgee.Difference('invalid', 'a/de.json', 'demo', 'de', 'demo.title', 'Titel', 'x', [self.NASTY])]

    def test_the_summary_shows_outside_text_as_text(self):
        text = tolgee.summary(self.differences())
        row = next(line for line in text.splitlines() if 'title' in line)
        self.assertEqual(5, row.count('|'))
        self.assertIn('| de | 0 | 1 |', text)
        for part in ('<img', '`', '](', '\u202e', '::error'):
            self.assertNotIn(part, text)

    def test_the_log_gives_the_runner_no_commands(self):
        out = io.StringIO()
        with redirect_stdout(out):
            tolgee.print_differences(self.differences())
        lines = out.getvalue().splitlines()
        self.assertFalse([line for line in lines if line.lstrip().startswith('::') or '##[' in line])
        self.assertEqual(len(tolgee.STATUSES) + 1, len(lines))


class Retries(unittest.TestCase):
    ERROR = 'API reported a server error. Please try again later [status: %d, code: x]'

    def run_with(self, action, *answers):
        """Run [action] with a CLI that fails with [answers] in turn, then succeeds. An empty answer is a success."""
        left = list(answers)
        calls = []

        def cli(command, **_):
            calls.append(' '.join(command))
            answer = left.pop(0) if left else ''
            return mock.Mock(returncode=1 if answer else 0, stdout=answer)
        with mock.patch.object(tolgee.subprocess, 'run', cli), mock.patch.object(tolgee.time, 'sleep') as sleep, \
                redirect_stdout(io.StringIO()):
            result = action()
        return result, calls, [call.args[0] for call in sleep.call_args_list]

    def test_a_server_error_is_tried_again_after_a_pause_and_nothing_else_is(self):
        def push():
            return tolgee.run_cli('push')
        self.assertEqual(('done', ['tolgee push'] * 3, [15, 30]), self.run_with(push, self.ERROR % 500, self.ERROR % 503))
        self.assertEqual(('busy', ['tolgee push'] * 4, [15, 30, 60]), self.run_with(push, *[self.ERROR % 500] * 9))
        self.assertEqual(('failed', ['tolgee push'], []), self.run_with(push, self.ERROR % 403))
        self.assertEqual(('failed', ['tolgee push'], []), self.run_with(push, 'Not authenticated'))

    def test_publish_sends_english_only_and_ends_differently_when_some_was_refused(self):
        refused = '🟡 Some translations cannot be updated:\ndemo.title en\n✅ Done!'
        for code, answer, status in ((0, '✅ Done!', 0), (0, refused, tolgee.ONLY_REFUSED), (1, '[status: 400]', 1)):
            with self.subTest(answer), redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()), \
                    mock.patch.object(tolgee.subprocess, 'run',
                                      return_value=mock.Mock(returncode=code, stdout=answer)) as cli:
                self.assertEqual(status, tolgee.main(['publish']))
                self.assertEqual([['tolgee', 'push']], [call.args[0] for call in cli.call_args_list])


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

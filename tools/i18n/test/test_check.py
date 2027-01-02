"""tools/i18n/check.py: the catalog checks and the ratchet, on made-up repos in a temporary folder."""
import json
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
import check  # noqa: E402

REPO = HERE.parents[2]


def write(root: Path, path: str, content) -> Path:
    p = root / path
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(content if isinstance(content, str) else json.dumps(content, ensure_ascii=False), encoding='utf-8')
    return p


class Repo:
    """A repo with pane-api's languages.json and one Kotlin module, `panes/demo`, whose code asks for [used]."""

    def __init__(self, en, others=None, used=('demo.title',), code=None):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        write(self.root, 'pane-api/src/main/resources/dev/glassworks/i18n/languages.json',
              check.LANGUAGES.read_text(encoding='utf-8'))
        write(self.root, 'panes/demo/build.gradle.kts', '')
        cat = 'panes/demo/src/main/resources/dev/glassworks/i18n/demo'
        write(self.root, f'{cat}/en.json', en)
        for lang, texts in (others or {}).items():
            write(self.root, f'{cat}/{lang}.json', texts)
        calls = '\n'.join(f'    val x{i} = T("{k}", "n" to 1)' for i, k in enumerate(used))
        write(self.root, 'panes/demo/src/main/java/dev/glassworks/demo/Demo.kt',
              code or f'package dev.glassworks.demo\n\nprivate val T = Catalog("demo")\n\nfun f() {{\n{calls}\n}}\n')

    def problems(self, *extra):
        import io
        from contextlib import redirect_stdout, redirect_stderr
        buf = io.StringIO()
        with redirect_stdout(buf), redirect_stderr(io.StringIO()):
            code = check.main(['--root', str(self.root), '--no-ratchet', *(extra or ['--no-web'])])
        return code, [l for l in buf.getvalue().splitlines() if l and not l.startswith('i18n:')]

    def close(self):
        self.tmp.cleanup()


class Subset(unittest.TestCase):
    def test_the_shared_cases_parse_or_fail_as_the_formatters_do(self):
        cases = json.loads((REPO / 'tools/i18n/message-vectors.json').read_text(encoding='utf-8'))['cases']
        for c in cases:
            with self.subTest(c['message']):
                if c.get('error'):
                    self.assertRaises(check.MessageError, check.parse, c['message'])
                else:
                    check.parse(c['message'])

    def test_arguments_nested_ones_too(self):
        p = check.parse('{a} {n, plural, one {# {b}} other {{c, select, x {{d}} other {}}}}')
        self.assertEqual({'a', 'b', 'c', 'd', 'n'}, p.arguments)
        self.assertEqual([['one', 'other']], p.plurals)


class Catalogs(unittest.TestCase):
    def test_each_shard_translation_has_all_its_english_keys_and_arguments(self):
        r = Repo({'demo.title': 'Timers'})
        self.addCleanup(r.close)
        folder = 'shards/demo/src/main/shard/words'
        write(r.root, f'{folder}/en.json', {'sound.rain': 'Rain', 'playing': 'Playing: {sound}'})
        write(r.root, f'{folder}/fr.json', {'playing': 'Lecture : {name}', 'extra': 'Autre'})
        code, problems = r.problems()
        self.assertEqual(1, code)
        self.assertIn(f'{folder}/fr.json: sound.rain is missing', problems)
        self.assertIn(f'{folder}/fr.json: extra is not in en.json', problems)
        self.assertIn(f"{folder}/fr.json: playing uses ['name'], English ['sound']", problems)

        write(r.root, f'{folder}/fr.json', {'sound.rain': 'Pluie', 'playing': 'Lecture : {sound}'})
        self.assertEqual((0, []), r.problems())

    def run_repo(self, *args, **kw):
        r = Repo(*args, **kw)
        self.addCleanup(r.close)
        return r.problems()

    def test_a_good_catalog_passes(self):
        code, problems = self.run_repo(
            {'demo.title': '{n, plural, one {# timer} other {# timers}}'},
            {'de': {'demo.title': '{n, plural, one {# Timer} other {# Timer}}'},
             'pl': {'demo.title': '{n, plural, one {# minutnik} few {# minutniki} many {# minutników} other {# minutnika}}'}})
        self.assertEqual((0, []), (code, problems))

    def test_a_language_with_a_key_english_lacks(self):
        _, problems = self.run_repo({'demo.title': 'Timers'}, {'de': {'demo.title': 'Timer', 'demo.extra': 'Mehr'}})
        self.assertTrue(any('demo.extra is not in en.json' in p for p in problems), problems)

    def test_undefined_is_not_a_translation(self):
        _, problems = self.run_repo({'demo.title': 'Timers'}, {'de': {'demo.title': 'undefined'}})
        self.assertTrue(any('demo.title' in p and 'undefined' in p for p in problems), problems)

    def test_placeholders_must_match_english(self):
        _, problems = self.run_repo({'demo.title': 'Timers · {n}'}, {'de': {'demo.title': 'Timer · {count}'}})
        self.assertTrue(any("uses ['count'], English ['n']" in p for p in problems), problems)

    def test_plural_forms_the_language_lacks_or_needs(self):
        _, problems = self.run_repo(
            {'demo.title': '{n, plural, one {# timer} other {# timers}}'},
            {'de': {'demo.title': '{n, plural, one {# Timer} few {# Timer} other {# Timer}}'},
             'pl': {'demo.title': '{n, plural, one {# minutnik} other {# minutnika}}'}})
        self.assertTrue(any('de has no plural form few' in p for p in problems), problems)
        self.assertTrue(any('pl needs plural form few, many too' in p for p in problems), problems)

    def test_english_plurals_are_checked_too(self):
        _, problems = self.run_repo({'demo.title': '{n, plural, =1 {a timer} other {# timers}}'})
        self.assertTrue(any('en needs plural form one too' in p for p in problems), problems)

    def test_text_outside_the_subset(self):
        _, problems = self.run_repo({'demo.title': '{n, date}'}, {'de': {'demo.title': '{n, plural, one {x}}'}})
        self.assertTrue(any('en.json: demo.title: unknown type date' in p for p in problems), problems)
        self.assertTrue(any('de.json: demo.title: plural needs other' in p for p in problems), problems)

    def test_an_unknown_language(self):
        _, problems = self.run_repo({'demo.title': 'Timers'}, {'xx': {'demo.title': 'Timers'}})
        self.assertTrue(any('xx is not a language in languages.json' in p for p in problems), problems)

    def test_a_key_the_code_asks_for_must_be_in_english_and_every_english_key_asked_for(self):
        _, problems = self.run_repo({'demo.title': 'Timers', 'demo.unused': 'Nobody'}, used=('demo.title', 'demo.missing'))
        self.assertTrue(any('Demo.kt:' in p and 'asks for demo.missing' in p for p in problems), problems)
        self.assertTrue(any('demo.unused is never asked for' in p for p in problems), problems)

    def test_only_a_name_bound_to_that_catalog_counts(self):
        code = ('private val T = Catalog("demo")\nprivate val O = Catalog("other")\n'
                'fun f() = T("demo.title") + O("other.key") + T.text("demo.more", emptyMap())\n')
        _, problems = self.run_repo({'demo.title': 'A', 'demo.more': 'B'}, code=code)
        # other.key is the other catalog's, not demo's; that catalog has no folder, which is its own problem.
        self.assertEqual(1, len(problems), problems)
        self.assertIn('Catalog("other") reads', problems[0])

    def test_a_key_in_a_comment_is_an_example_not_a_lookup(self):
        code = ('private val T = Catalog("demo")\n'
                '/** Ask for it by key: `T("demo.example", "n" to 4)`. */\n'
                '// T("demo.other")\n'
                'fun f() = T("demo.title")\n')
        _, problems = self.run_repo({'demo.title': 'A'}, code=code)
        self.assertEqual([], problems)

    def test_a_name_asks_the_catalog_its_own_file_binds(self):
        # Two files of one module each call their own catalog T, as `private val T` is the file's in Kotlin.
        r = Repo({'demo.title': 'A'}, code='private val T = Catalog("demo")\nfun f() = T("demo.title")\n')
        self.addCleanup(r.close)
        write(r.root, 'panes/demo/src/main/resources/dev/glassworks/i18n/other/en.json', {'other.key': 'B'})
        write(r.root, 'panes/demo/src/main/java/dev/glassworks/demo/Other.kt',
              'private val T = Catalog("other")\nfun g() = T("other.key")\n')
        self.assertEqual((0, []), r.problems())

    def test_a_catalog_the_code_names_must_exist(self):
        code = ('private val T = Catalog("demo")\nprivate val G = Catalog("ghost")\n'
                '/** e.g. `private val X = Catalog("example")`: a comment names no catalog. */\n'
                'fun f() = T("demo.title") + G("ghost.title")\n')
        _, problems = self.run_repo({'demo.title': 'A'}, code=code)
        self.assertEqual(1, len(problems), problems)
        self.assertRegex(problems[0], r'Demo\.kt:2: Catalog\("ghost"\) reads .*/i18n/ghost: no en\.json')

    def test_a_catalog_folder_without_english(self):
        r = Repo({'demo.title': 'A'})
        self.addCleanup(r.close)
        (r.root / 'panes/demo/src/main/resources/dev/glassworks/i18n/demo/en.json').unlink()
        _, problems = r.problems()
        self.assertTrue(any('Catalog("demo") reads' in p and 'no en.json' in p for p in problems), problems)

    def test_web_catalogs_take_any_root(self):
        r = Repo({'demo.title': 'Timers'})
        self.addCleanup(r.close)
        write(r.root, 'web/src/i18n/catalogs/setup/en.json',
              {'setup.title': 'Set up', 'setup.gone': 'Unused', 'setup.browser.ready': 'Ready', 'setup.browser.bad': 'No',
               'setup.bold': 'Choose {allow}'})
        write(r.root, 'web/src/i18n/catalogs/setup/de.json', {'setup.title': 'Einrichten {x}'})
        write(r.root, 'web/src/App.ts', "const a = t('setup.title'); const b = t(\"setup.nope\", { n: 1 });\n"
              # A key built from a literal start counts every key under it; a local helper's t('first-start') isn't a key.
              "const c = t(`setup.browser.${state}`); const d = t('first-start');\n"
              # A sentence with markup asks for its key too.
              "const e = rich(t, 'setup.bold', { allow: x });\n")
        code, problems = r.problems('--web', 'web/src/i18n/catalogs=web/src')
        self.assertEqual(1, code)
        self.assertTrue(any("uses ['x'], English []" in p for p in problems), problems)
        self.assertTrue(any('App.ts:1: asks for setup.nope' in p for p in problems), problems)
        self.assertTrue(any('setup.gone is never asked for' in p for p in problems), problems)
        self.assertEqual(3, len(problems), problems)

    def test_a_web_translation_may_name_a_form_its_language_has(self):
        r = Repo({'demo.title': 'Timers'})
        self.addCleanup(r.close)
        write(r.root, 'web/src/i18n/catalogs/kiln/en.json',
              {'k.off': 'Nothing changes on {the} yet', 'k.plug': 'Plug in {the}', 'k.bad': 'Undo {the}', 'k.drop': 'On {the}'})
        write(r.root, 'web/src/i18n/catalogs/kiln/de.json',
              {'k.off': 'An {the.dat} ändert sich nichts', 'k.plug': 'Steck {the} ein',
               'k.bad': 'Mit {the.ins}', 'k.drop': 'Auf {other.dat}'})
        write(r.root, 'web/src/App.ts', "t('k.off'); t('k.plug'); t('k.bad'); t('k.drop');\n")
        code, problems = r.problems('--web', 'web/src/i18n/catalogs=web/src')
        self.assertEqual(1, code)
        self.assertTrue(any("k.bad uses ['the.ins']" in p and 'forms de has: acc, dat, gen' in p for p in problems), problems)
        self.assertTrue(any("k.drop uses ['other.dat']" in p for p in problems), problems)
        self.assertEqual(2, len(problems), problems)

    def test_a_web_translation_merges_a_preposition_with_the_devices_article(self):
        r = Repo({'demo.title': 'Timers'})
        self.addCleanup(r.close)
        write(r.root, 'web/src/i18n/catalogs/kiln/en.json', {'k.files': 'The files of {the}', 'k.on': 'On {the}'})
        write(r.root, 'web/src/App.ts', "t('k.files'); t('k.on');\n")
        for lang, bad, good in (('es', 'Los archivos de {the}', 'Los archivos {the.de}'), ('es', 'Conectado a {the}', 'Conectado {the.a}'),
                                ('fr', 'Connecté à {the}', 'Connecté {the.a}'), ('it', 'Su {the}', 'I file {the.su}'),
                                ('pt-BR', 'Instale em {the}', 'Antes de {the} parar')):
            file = f'web/src/i18n/catalogs/kiln/{lang}.json'
            write(r.root, file, {'k.files': bad, 'k.on': 'Hola, {the}'})
            code, problems = r.problems('--web', 'web/src/i18n/catalogs=web/src')
            self.assertEqual((1, 1), (code, len(problems)), problems)
            self.assertIn('k.files has "', problems[0])
            write(r.root, file, {'k.files': good, 'k.on': 'Hola, {the}'})
            self.assertEqual((0, []), r.problems('--web', 'web/src/i18n/catalogs=web/src'), good)

    def test_a_kotlin_translation_names_no_form_yet(self):
        r = Repo({'demo.title': 'Close {the}'}, {'de': {'demo.title': 'Schließ {the.acc}'}})
        self.addCleanup(r.close)
        code, problems = r.problems()
        self.assertEqual(1, code)
        self.assertTrue(any("demo.title uses ['the.acc'], English ['the']" in p for p in problems), problems)

    def test_a_frames_words(self):
        r = Repo({'demo.title': 'Timers'})
        self.addCleanup(r.close)
        write(r.root, 'frames/demo/design/installer.json', {
            'route': '/demo',
            'flows': {'install': {'steps': [{'id': 'boot', 'title': 'First boot', 'transport': 'adb'}]}},
            'words': {'name': 'Demo Panel', 'the': 'the panel', 'felPick': 'USB Device (1f3a:efe8)',
                      'recoverySteps': ['**Unplug it**', '**Hold the button**'],
                      'time': {'total': 'about 10 minutes', 'why': 'the README'}}})
        write(r.root, 'frames/demo/design/words/de.json', {
            'flows': {'install': {'steps': [{'title': 'Erster Start'}]}},
            'words': {'the': 'das Panel', 'theForms': {'dat': 'dem Panel'}, 'time': {'total': 'etwa 10 Minuten'},
                      'recoverySteps': ['**Zieh den Stecker**', '**Halt die Taste**']}})
        self.assertEqual((0, []), r.problems())
        write(r.root, 'frames/demo/design/words/de.json', {
            'route': '/de',
            'flows': {'install': {'steps': [{'transport': 'usb'}]}},
            'words': {'theForms': {'ins': 'Panelem', 'gen': ''}, 'felPick': 'USB-Gerät', 'time': {'why': 'die README'},
                      'recoverySteps': ['nur einer'], 'nope': 'x'}})
        write(r.root, 'frames/demo/design/words/en.json', {'words': {'the': 'the panel'}})
        code, problems = r.problems()
        self.assertEqual(1, code)
        for want in ('de.json: route: not a section with text', 'steps[0].transport: not text a person reads',
                     'words.theForms.ins: not a form this language has (languages.json: acc, dat, gen)',
                     'words.theForms.gen: should be text', 'words.felPick: not text a person reads',
                     'words.time.why: not text a person reads', 'words.recoverySteps: should be a list of 2',
                     'words.nope: installer.json has none', 'en.json: en is not a translation'):
            self.assertTrue(any(want in p for p in problems), (want, problems))
        self.assertEqual(9, len(problems), problems)

    def test_a_frames_picker_and_recovery_words(self):
        r = Repo({'demo.title': 'Timers'})
        self.addCleanup(r.close)
        write(r.root, 'frames/demo/design/frame.json', {'summary': 'A tablet.', 'name': 'Demo'})
        write(r.root, 'frames/demo/design/words/de.json', {'frame': {'summary': 'Ein Tablet.'}})
        self.assertEqual((0, []), r.problems(), 'a tested device has no installer.json')
        write(r.root, 'frames/demo/design/words/de.json', {
            'frame': {'summary': 'Ein Tablet.', 'name': 'Vorschau', 'legacy': 'x'}, 'recovery': {'labels': {'hold': 'Halten'}}})
        code, problems = r.problems()
        self.assertEqual(1, code)
        self.assertTrue(any('frame.name: not text a person reads' in p for p in problems), problems)
        self.assertTrue(any('recovery: no recovery.json to translate' in p for p in problems), problems)
        write(r.root, 'frames/demo/design/recovery.json', {
            'steps': ['hold'], 'labels': {'hold': 'Hold it'}, 'button': {'what': 'the button', 'bridge': {'resistor': '220'}}})
        write(r.root, 'frames/demo/design/words/de.json', {
            'recovery': {'labels': {'hold': 'Halten', 'plug': 'x'}, 'button': {'what': 'die Taste', 'bridge': {'resistor': 'x'}}, 'steps': ['x']}})
        code, problems = r.problems()
        self.assertEqual(2, len(problems), problems)
        for want in ('recovery.button.bridge.resistor', 'recovery.steps'):
            self.assertTrue(any(f'{want}: not text a person reads' in p for p in problems), (want, problems))
        write(r.root, 'frames/demo/design/words/de.json', {'recovery': {'labels': {'hold': 'Halten', 'plug': 'x'}}})
        code, problems = r.problems()
        self.assertTrue(any('recovery.labels.plug: recovery.json has none' in p for p in problems), problems)

    def test_a_frames_words_leave_its_data_alone(self):
        r = Repo({'demo.title': 'Timers'})
        self.addCleanup(r.close)
        write(r.root, 'frames/demo/design/installer.json', {'device': {
            'short': 'tablet', 'the': 'the tablet', 'board': 'msm8916', 'apk': {'line': 'generic-android', 'abi': 'arm64-v8a'},
            'drivers': {'guide': 'https://example.com/x#y', 'win': 'Use Zadig once'},
            'storage': {'flag': 'kiln.mirror.flashed'}, 'silent': {'on': {'word': 'On', 'tone': 'y'}},
            'odd': {'name': 'glassworks-in-place', 'path': 'tools/x.sh'}}})
        write(r.root, 'frames/demo/design/words/de.json', {'device': {
            'short': 'Tablet', 'the': 'das Tablet', 'drivers': {'win': 'Nimm einmal Zadig'}, 'silent': {'on': {'word': 'An'}}}})
        self.assertEqual((0, []), r.problems())
        write(r.root, 'frames/demo/design/words/de.json', {'device': {
            'board': 'x', 'apk': {'line': 'x', 'abi': 'x'}, 'drivers': {'guide': 'x'}, 'storage': {'flag': 'x'},
            'silent': {'on': {'tone': 'w'}}, 'odd': {'name': 'x', 'path': 'x'}}})
        code, problems = r.problems()
        self.assertEqual(1, code)
        for want in ('device.board', 'device.apk.line', 'device.apk.abi', 'device.drivers.guide', 'device.storage',
                     'device.silent.on.tone', 'device.odd.name', 'device.odd.path'):
            self.assertTrue(any(f'{want}: not text a person reads' in p for p in problems), (want, problems))
        self.assertEqual(8, len(problems), problems)

    def test_a_line_is_text_under_silent_and_in_screen_lock_and_a_release_line_is_not(self):
        r = Repo({'demo.title': 'Timers'})
        self.addCleanup(r.close)
        write(r.root, 'frames/demo/design/installer.json', {'device': {
            'apk': {'line': 'generic-android'},
            'screenLock': {'line': 'This tablet has a PIN.', 'help': 'https://example.org/lock'},
            'silent': {'on': {'word': 'On', 'tone': 'y', 'line': 'Updates install by themselves.'}}}})
        write(r.root, 'frames/demo/design/words/de.json', {'device': {
            'screenLock': {'line': 'Dieses Tablet hat eine PIN.'},
            'silent': {'on': {'word': 'An', 'line': 'Updates installieren sich selbst.'}}}})
        self.assertEqual((0, []), r.problems())
        write(r.root, 'frames/demo/design/words/de.json', {'device': {'apk': {'line': 'x'}, 'screenLock': {'help': 'x'}, 'silent': {'on': {'tone': 'n'}}}})
        code, problems = r.problems()
        self.assertEqual(1, code)
        for want in ('device.apk.line: not text a person reads', 'device.screenLock.help: not text a person reads', 'device.silent.on.tone: not text a person reads'):
            self.assertTrue(any(want in p for p in problems), (want, problems))
        self.assertEqual(3, len(problems), problems)

    def test_a_panes_words(self):
        r = Repo({'demo.title': 'Timers'})
        self.addCleanup(r.close)
        pane = 'panes/timers/src/main/java/dev/glassworks/timers'
        write(r.root, f'{pane}/pane.json', {
            'id': 'timers', 'name': 'Timers', 'does': 'Kitchen timers on the panel.', 'requires': [], 'status': 'beta',
            'docs': 'docs/timers.md', 'blueprints': [{'file': 'blueprints/done.yaml', 'summary': 'Say when a timer is done'},
                                                     {'file': 'blueprints/start.yaml', 'summary': 'Start one by voice'}]})
        # any order, any part: a summary goes with its blueprint's file
        write(r.root, f'{pane}/words/de.json', {
            'name': 'Timer', 'does': 'Küchentimer auf dem Panel.',
            'blueprints': [{'file': 'blueprints/start.yaml', 'summary': 'Einen per Sprache starten'}]})
        self.assertEqual((0, []), r.problems())
        write(r.root, f'{pane}/words/de.json', {
            'id': 'uhr', 'status': 'stable', 'docs': 'x', 'name': '',
            'blueprints': [{'file': 'blueprints/old.yaml', 'summary': 'x'}, {'summary': 'ohne'},
                           {'file': 'blueprints/done.yaml', 'summary': ''}, {'file': 'blueprints/done.yaml', 'url': 'x'}, 'x']})
        write(r.root, f'{pane}/words/en.json', {'name': 'Timers'})
        write(r.root, f'{pane}/words/README.md', 'not a language')
        code, problems = r.problems()
        self.assertEqual(1, code)
        for want in ('de.json: id: not text a person reads', 'de.json: status: not text a person reads',
                     'de.json: docs: not text a person reads', 'de.json: name: should be text, as in pane.json',
                     "blueprints[0].file: names no blueprint of pane.json ('blueprints/old.yaml')",
                     'blueprints[1].file: names no blueprint of pane.json (None)',
                     'blueprints[2].summary: should be text', 'blueprints[3].file: blueprints/done.yaml twice',
                     'blueprints[3].url: not text a person reads', 'blueprints[4]: should be an object',
                     'en.json: not <lang>.json for a translation', 'README.md: not <lang>.json for a translation'):
            self.assertTrue(any(want in p for p in problems), (want, problems))
        self.assertEqual(12, len(problems), problems)
        write(r.root, f'{pane}/words/de.json', '{"name": ')
        (r.root / pane / 'words/en.json').unlink()
        (r.root / pane / 'words/README.md').unlink()
        code, problems = r.problems()
        self.assertEqual(1, len(problems), problems)
        self.assertIn('de.json: not JSON beside a pane.json', problems[0])

    def test_the_repo_passes(self):
        import io
        from contextlib import redirect_stdout
        buf = io.StringIO()
        with redirect_stdout(buf):
            code = check.main([])
        self.assertEqual(0, code, buf.getvalue())


class Loaders(unittest.TestCase):
    def test_partial_languages_and_stale_imports(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            catalogs = check.WEB_DEFAULT[0]
            languages = check.load_languages()
            for ns in ('kiln', 'setup'):
                write(root, f'{catalogs}/{ns}/en.json', {})
            write(root, f'{catalogs}/kiln/pt-BR.json', {})
            self.assertEqual(check.check_loaders(root, languages, True), ['setup/pt-BR.json: missing catalog for pt-BR'])

            write(root, f'{catalogs}/setup/pt-BR.json', {})
            (root / 'packages/frames/src').mkdir(parents=True)
            self.assertEqual(check.check_loaders(root, languages, True), [])
            self.assertEqual(check.check_loaders(root, languages, False), [])
            index = (root / catalogs).parent / 'loaders.generated.ts'
            self.assertIn('["en", "pt-BR"]', index.read_text(encoding='utf-8'))
            write(root, 'frames/aqara-s1-plus/design/words/pt-BR.json',
                  {'words': {'the': 'o painel', 'theForms': {'de': 'do painel'}, 'photoAlt': 'board photo'}})
            self.assertIn('words.generated.ts', check.check_loaders(root, languages, False)[0])
            self.assertEqual(check.check_loaders(root, languages, True), [])
            self.assertEqual(check.check_loaders(root, languages, False), [])
            frames = (root / 'packages/frames/src/words.generated.ts').read_text(encoding='utf-8')
            self.assertIn('do painel', frames)
            self.assertNotIn('board photo', frames)


class WebRatchet(unittest.TestCase):
    def test_what_counts_as_english_text_on_the_web(self):
        count = check.web_ui_literals
        self.assertEqual(1, count("<b>Nothing to do but wait</b>"))
        self.assertEqual(1, count("label={`Install ${app}`}"))
        self.assertEqual(1, count('aria-label="Steps"'))
        self.assertEqual(1, count("const s = cond ? 'Try again' : x;"))
        self.assertEqual(0, count("<h2>{t('wizard.title')}</h2>"))
        self.assertEqual(0, count("const c = 'btn ghost sm';"))
        self.assertEqual(0, count('className="btn ember"'))
        self.assertEqual(0, count("the = steps.the ?? 'the panel';"))
        self.assertEqual(0, count("throw new Error('No device here');"))
        self.assertEqual(0, count("console.log('Starting up')"))
        self.assertEqual(0, count("// 'A comment'"))
        self.assertEqual(0, count("const id = 'SETUP_SOCKET';"))
        self.assertEqual(0, count("async function timed<T>(url: string, read: (r: Response) => Promise<T>): Promise<T> {"))


class Ratchet(unittest.TestCase):
    def test_what_counts_as_english_text(self):
        count = check.ui_literals
        self.assertEqual(1, count('label.text = "Hide timers"'))
        self.assertEqual(1, count('switch("Full screen", { prefs.on })'))
        self.assertEqual(1, count('val x = "Paused"'))
        self.assertEqual(1, count('val x = "${a.name} is ready"'))
        self.assertEqual(0, count('fontFeatureSettings = "tnum"'))
        self.assertEqual(0, count('T("timers.board.title", "count" to n)'))
        self.assertEqual(0, count('val a = "${T("timers.more", "count" to more)}"'))
        self.assertEqual(0, count('Log.w(TAG, "Something broke")'))
        self.assertEqual(0, count('error("No such pane")'))
        self.assertEqual(0, count('throw IllegalStateException("Not ready")'))
        self.assertEqual(0, count('// "A comment"'))
        self.assertEqual(0, count('val url = "http://homeassistant.local:8123/x"'))
        self.assertEqual(0, count('EntityInfo(name = "Screen brightness")'))
        self.assertEqual(0, count('val m = "POST"'))

    def test_an_identifier_split_by_a_capital_or_a_digit_is_not_text(self):
        count = check.ui_literals
        self.assertEqual(0, count('KeyStore.getInstance("AndroidKeyStore")'))
        self.assertEqual(0, count('Signature.getInstance("SHA256withECDSA")'))
        # Still text: a capitalised plain word, a two-word phrase, and a phrase with a split word in it.
        self.assertEqual(1, count('val x = "Calling"'))
        self.assertEqual(1, count('val x = "Front door"'))
        self.assertEqual(1, count('val x = "Open AndroidKeyStore settings"'))
        # Names and units people read are text too, though a capital or a digit splits them.
        for shown in ("AirPlay", "ChromeOS", "Zigbee2MQTT", "MiB"):
            self.assertEqual(1, count(f'val x = "{shown}"'), shown)

    def test_a_count_may_only_go_down(self):
        self.assertEqual([], check.check_ratchet({'core': 3}, {'core': 3}))
        self.assertIn('new text goes through the catalog', check.check_ratchet({'core': 4}, {'core': 3})[0])
        self.assertIn('--update-ratchet', check.check_ratchet({'core': 2}, {'core': 3})[0])
        self.assertIn('new text goes through', check.check_ratchet({'panes/new': 1}, {})[0])

    def test_update_refuses_to_raise_a_count(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            write(root, 'panes/demo/build.gradle.kts', '')
            write(root, 'panes/demo/src/main/java/A.kt', 'val a = "Hide timers"\n')
            write(root, 'pane-api/src/main/resources/dev/glassworks/i18n/languages.json', check.LANGUAGES.read_text(encoding='utf-8'))
            base = write(root, 'tools/i18n/ratchet.json', {'panes/demo': 0})
            import io
            from contextlib import redirect_stdout
            with redirect_stdout(io.StringIO()):
                self.assertEqual(1, check.main(['--root', d, '--no-web', '--update-ratchet']))
            self.assertEqual({'panes/demo': 0}, json.loads(base.read_text(encoding='utf-8')))


if __name__ == '__main__':
    unittest.main()

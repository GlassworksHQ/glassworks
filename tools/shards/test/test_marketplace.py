"""The marketplace's checks (tools/shards/marketplace.py)."""
import copy
import hashlib
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path[:0] = [str(Path(__file__).resolve().parents[1]), str(Path(__file__).resolve().parents[2])]
import marketplace as m  # noqa: E402
import scratch_git  # noqa: E402

scratch_git.leave_the_real_one()

PUBLIC = 'a1' * 32 + ' ' + 'b2' * 32
BYTES = b'a package'
ENTRY = {
    'id': 'doorbell', 'name': 'Doorbell', 'description': 'Rings.', 'category': 'doorbell', 'version': '1.0.0', 'publisher': 'Ada', 'apiVersion': 1,
    'minSdk': 26, 'abis': [], 'uses': ['speaker'], 'requires': [], 'key': m.fingerprint(*PUBLIC.split(' ')), 'publicKey': PUBLIC, 'license': 'MIT',
    'source': 'https://github.com/ada/doorbell-shard',
    'gwp': {'url': 'https://github.com/ada/doorbell-shard/releases/download/v1.0.0/doorbell-1.0.0.gwp', 'sha256': hashlib.sha256(BYTES).hexdigest(), 'size': len(BYTES)},
}
OFFICIAL = ({'photos', 'intercom'}, {'c3' * 32 + ' ' + 'd4' * 32})
# Stands for shard-check: says of the package what this file says.
CHECKER = 'import json, sys; r = json.load(open(sys.argv[1])); print(json.dumps(r) if "--json" in sys.argv else "### " + r["name"])'


def entry(**changes):
    e = copy.deepcopy(ENTRY)
    e.update(changes)
    return e


class Entries(unittest.TestCase):
    def refused(self, e, why, name='doorbell'):
        with self.assertRaisesRegex(m.Problem, why):
            m.check_entry(e, name, OFFICIAL)

    def test_a_good_entry_passes_and_the_real_ones_do(self):
        m.check_entry(ENTRY, 'doorbell', OFFICIAL)
        self.assertEqual({}, m.run(m.ROOT)[0])

    def test_each_rule(self):
        self.refused(entry(), 'the id is "bell"', name='bell')
        self.refused(entry(id='photos'), "Glassworks' own", name='photos')
        self.refused(entry(name='Intercom'), "Glassworks' own")
        for mine in ('GlassWorks Team', 'Glass Works', 'Ｇｌａｓｓworks'):
            self.refused(entry(publisher=mine), 'carry its name')
        self.refused(entry(publisher='Gl\u0430ssworks'), 'mixes alphabets')
        m.check_entry(entry(name='\u0417\u0432\u043e\u043d\u043e\u043a', publisher='Zo\u00eb'), 'doorbell', OFFICIAL)
        self.refused(entry(name='Door\nbell'), 'one line')
        self.refused(entry(category='fun'), 'category')
        self.refused(entry(category=['doorbell']), 'category')
        self.refused(entry(extra=1), 'unknown field')
        self.refused(entry(version='1.0'), 'version')
        self.refused(entry(minSdk=True), 'minSdk')
        self.refused(entry(uses=['root']), 'uses')
        self.refused(entry(requires=['camera']), "uses doesn't")
        self.refused(entry(key='0000'), 'fingerprint')
        self.refused(entry(publicKey='c3' * 32 + ' ' + 'd4' * 32, key=m.fingerprint('c3' * 32, 'd4' * 32)), "Glassworks' own key")
        for source in ('https://example.com/x', 'https://github.com/ada/..', 'https://github.com/ada/.', ENTRY['source'] + '\n'):
            self.refused(entry(source=source), 'source')
        self.refused(entry(id='doorbell\n'), 'the id is', name='doorbell\n')
        self.refused(entry(homepage='javascript:alert(1)'), 'homepage')

    def test_the_package_is_a_release_of_the_source_under_its_own_version(self):
        for url in ('https://example.com/doorbell-1.0.0.gwp', 'https://github.com/ada/doorbell-shard/releases/latest/download/doorbell-1.0.0.gwp',
                    'https://github.com/eve/doorbell-shard/releases/download/v1/doorbell-1.0.0.gwp', 'https://github.com/ada/doorbell-shard/releases/download/v1/doorbell-1.0.1.gwp',
                    # GitHub serves these from another repository, or from a branch of this one.
                    'https://github.com/ada/doorbell-shard/releases/download/../../../../eve/evil/releases/download/v1/doorbell-1.0.0.gwp',
                    'https://github.com/ada/doorbell-shard/releases/download/%2e%2e/%2e%2e/raw/main/doorbell-1.0.0.gwp',
                    'https://github.com/ada/doorbell-shard/releases/download/../../raw/main/doorbell-1.0.0.gwp',
                    'https://github.com/ada/doorbell-shard/releases/download/../doorbell-1.0.0.gwp'):
            self.refused(entry(gwp={**ENTRY['gwp'], 'url': url}), 'gwp.url')
        self.refused(entry(gwp={**ENTRY['gwp'], 'size': m.MAX_ZIP + 1}), 'gwp.size')

    def test_what_an_update_may_not_do(self):
        def update(version='1.1.0', **changes):
            return entry(version=version, gwp={**ENTRY['gwp'], 'sha256': 'ff' * 32}, **changes)
        self.assertEqual([], m.check_change(ENTRY, update()))
        self.assertEqual([], m.check_change(ENTRY, entry(description='Rings twice.')))
        for new, why in ((update(version='1.0.0'), 'higher'), (update(version='0.9.0'), 'higher'), (update(publicKey='x'), 'another key'), (update(source='https://github.com/eve/x'), 'moved')):
            self.assertRegex(' '.join(m.check_change(ENTRY, new)), why)

    def test_a_strangers_text_stays_text(self):
        self.assertEqual('x%0A%3A%3Awarning%3A%3Ahi%2C 5%25', m.command('x\n::warning::hi, 5%', field=True))
        self.assertEqual(r'\[a\]\(b\) \<img\>', m.markdown('[a](b)\n<img>'))


class PullRequests(unittest.TestCase):
    """A repository with a base, and what a pull request does to it."""

    def setUp(self):
        d = tempfile.TemporaryDirectory()
        self.addCleanup(d.cleanup)
        self.root = Path(d.name)
        (self.root / m.FOLDER).mkdir(parents=True)
        (self.root / 'shards').mkdir()
        (self.root / 'shards/catalog.json').write_text('{"shards": [{"id": "photos", "name": "Photos"}]}')
        keys = self.root / 'core/src/withShards/java/dev/glassworks/shards/OfficialShards.kt'
        keys.parent.mkdir(parents=True)
        keys.write_text(f'key(ed25519 = "{"c3" * 32}", slhDsa = "{"d4" * 32}")')
        self.write('doorbell', ENTRY)
        for args in (['init', '-q'], ['add', '-A'], ['-c', 'user.name=t', '-c', 'user.email=t@example.com', 'commit', '-qm', 'base']):
            subprocess.run(['git', '-C', str(self.root), *args], check=True)
        self.fetched = []

    def write(self, name, e):
        (self.root / m.FOLDER / f'{name}.json').write_text(json.dumps(e))

    def run_check(self, everything=False, **says):
        package = {'passed': True, 'findings': [], **{theirs: ENTRY[ours] for ours, theirs in m.FROM_PACKAGE.items()}, **says}

        def fetch(url, size, to):
            self.fetched.append(url)
            Path(to).write_text(json.dumps(package))
            return hashlib.sha256(BYTES).hexdigest()
        return m.run(self.root, 'HEAD', [sys.executable, '-c', CHECKER], everything, fetch)

    def test_only_what_changed_is_downloaded(self):
        self.assertEqual(({}, {}), self.run_check())
        self.assertEqual([], self.fetched)
        self.assertEqual(({}, {'doorbell': '### Doorbell\n'}), self.run_check(everything=True))

    def test_the_package_wins_over_the_entry(self):
        self.write('doorbell', entry(description='New words.'))
        self.assertEqual({}, self.run_check()[0])
        self.assertIn('uses is ["speaker"] here and ["microphone"] in the package', self.run_check(uses=['microphone'])[0]['doorbell'])
        self.assertIn('a panel refuses the package', self.run_check(refused='no')[0]['doorbell'])
        found = [{'level': 'error', 'message': 'It records.', 'fix': 'Say so.'}]
        self.assertIn('It records. Say so.', self.run_check(passed=False, findings=found)[0]['doorbell'])

    def test_a_moved_source_still_has_its_package_checked(self):
        there = 'https://github.com/ada/bell'
        self.write('doorbell', entry(source=there, gwp={**ENTRY['gwp'], 'url': ENTRY['gwp']['url'].replace(ENTRY['source'], there)}))
        problems, reports = self.run_check()
        self.assertIn('source moved', problems['doorbell'])
        self.assertEqual(['doorbell'], list(reports))
        self.assertRegex(self.run_check(uses=['microphone'])[0]['doorbell'], 'source moved.*uses is')

    def test_a_name_is_the_first_ones(self):
        gwp = {**ENTRY['gwp'], 'url': ENTRY['gwp']['url'].replace('doorbell-1', 'bell-1')}
        self.write('bell', entry(id='bell', name='DOORBELL', gwp=gwp))
        self.assertEqual({'bell': 'doorbell.json has that name already'}, m.run(self.root, 'HEAD')[0])

    def test_one_package_the_checker_fails_on_hides_no_other(self):
        self.write('bell', entry(id='bell', name='Bell', gwp={**ENTRY['gwp'], 'url': ENTRY['gwp']['url'].replace('doorbell-1', 'bell-1')}))

        def fetch(url, size, to):
            Path(to).write_text('not JSON' if '/bell-' in url else json.dumps({'passed': True, 'findings': [], **{t: ENTRY[o] for o, t in m.FROM_PACKAGE.items()}}))
            return hashlib.sha256(BYTES).hexdigest()
        problems, reports = m.run(self.root, None, [sys.executable, '-c', CHECKER], True, fetch)
        self.assertIn("couldn't read the package", problems['bell'])
        self.assertEqual(['doorbell'], list(reports))

    def test_taking_one_off_the_list_needs_a_maintainer(self):
        (self.root / m.FOLDER / 'doorbell.json').unlink()
        self.assertIn('maintainer', self.run_check()[0]['doorbell'])

    def test_files_that_are_not_entries(self):
        (self.root / m.FOLDER / 'x.sh').write_text('')
        self.write('broken', '')
        (self.root / m.FOLDER / 'broken.json').write_text('{')
        problems = self.run_check()[0]
        self.assertIn('only <id>.json', problems['x'])
        self.assertIn('not valid JSON', problems['broken'])

    def test_combined_catalog_cap_matches_panel_limit(self):
        (self.root / 'shards/catalog.json').write_text(
            json.dumps({'shards': [{'id': f'o{i}', 'name': f'Official {i}'} for i in range(m.MAX_TOTAL)]}),
        )
        problems = m.run(self.root)[0]
        self.assertIn('exceeds panel limit', problems['_catalog'])


if __name__ == '__main__':
    unittest.main()

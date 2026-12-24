"""tools/ci/discord_blog.py: which blog posts count as newly published, and what it posts."""
import importlib.util
import os
import subprocess
import sys
import tempfile
import unittest
import urllib.error
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / 'tools'))
import scratch_git  # noqa: E402

scratch_git.leave_the_real_one()
spec = importlib.util.spec_from_file_location('discord_blog', ROOT / 'tools/ci/discord_blog.py')
db = importlib.util.module_from_spec(spec)
spec.loader.exec_module(db)


def post(title, draft, summary='A post.', author='Eduardo'):
    return (f'---\ntitle: "{title}"\ndate: x\nauthor: "{author}"\nsummary: "{summary}"\n'
            f'draft: {"true" if draft else "false"}\n---\n\nBody.\n')


class Repo:
    """A throwaway git repo whose commits are states of site/blog."""

    def __init__(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = self.tmp.name
        env = {'GIT_CONFIG_GLOBAL': os.devnull, 'GIT_CONFIG_NOSYSTEM': '1'}
        self.env = {**os.environ, **env}
        self.git('init', '-q', '-b', 'main')

    def git(self, *args):
        return subprocess.run(['git', '-c', 'user.name=t', '-c', 'user.email=t@example.com', *args], cwd=self.dir,
                              check=True, capture_output=True, text=True, env=self.env).stdout.strip()

    def commit(self, posts):
        """Make site/blog exactly `posts` ({folder: index.md text}) and commit it: the commit's SHA."""
        blog = Path(self.dir, 'site/blog')
        if blog.exists():
            self.git('rm', '-rq', '--ignore-unmatch', 'site/blog')
        for folder, text in posts.items():
            Path(blog, folder).mkdir(parents=True, exist_ok=True)
            Path(blog, folder, 'index.md').write_text(text)
        self.git('add', '-A')
        self.git('commit', '-qm', 'state', '--allow-empty')
        return self.git('rev-parse', 'HEAD')


class NewPosts(unittest.TestCase):
    def setUp(self):
        self.repo = Repo()
        self.addCleanup(self.repo.tmp.cleanup)

    def new(self, base, commit):
        return [p['slug'] for p in db.new_posts(base, commit, cwd=self.repo.dir)]

    def test_a_draft_flipped_to_published_is_new(self):
        a = self.repo.commit({'2026-12-01-one': post('One', False), '2026-12-08-two': post('Two', True)})
        b = self.repo.commit({'2026-12-01-one': post('One', False), '2026-12-08-two': post('Two', False)})
        self.assertEqual(self.new(a, b), ['two'])

    def test_a_draft_is_never_new(self):
        a = self.repo.commit({'2026-12-01-one': post('One', False)})
        b = self.repo.commit({'2026-12-01-one': post('One', False), '2026-12-08-two': post('Two', True)})
        self.assertEqual(self.new(a, b), [])

    def test_a_post_whose_folder_changes_date_on_publish_counts_once(self):
        a = self.repo.commit({'2026-12-17-shelly': post('Shelly', True)})
        b = self.repo.commit({'2026-12-20-shelly': post('Shelly', False)})
        self.assertEqual(self.new(a, b), ['shelly'])
        c = self.repo.commit({'2026-12-21-shelly': post('Shelly, edited', False)})
        self.assertEqual(self.new(b, c), [])

    def test_an_edit_to_a_published_post_is_not_new(self):
        a = self.repo.commit({'2026-12-01-one': post('One', False)})
        b = self.repo.commit({'2026-12-01-one': post('One, fixed', False, summary='Fixed.')})
        self.assertEqual(self.new(a, b), [])

    def test_several_new_posts_come_oldest_first(self):
        a = self.repo.commit({'2026-12-01-one': post('One', False)})
        b = self.repo.commit({'2026-12-01-one': post('One', False), '2026-12-10-c': post('C', False),
                              '2026-12-03-b': post('B', False)})
        self.assertEqual(self.new(a, b), ['b', 'c'])

    def test_a_base_without_a_blog_makes_every_published_post_new(self):
        a = self.repo.commit({})
        b = self.repo.commit({'2026-12-01-one': post('One', False)})
        self.assertEqual(self.new(a, b), ['one'])

    def test_folders_that_are_not_posts_are_ignored(self):
        a = self.repo.commit({})
        b = self.repo.commit({'drafts': post('No date', False), '2026-12-01-One': post('Capital', False)})
        self.assertEqual(self.new(a, b), [])

    def test_front_matter_is_read_like_the_site_reads_it(self):
        a = self.repo.commit({})
        b = self.repo.commit({'2026-12-01-one': post('Say \\"hi\\"', False, summary='Plain: with a colon.')})
        [p] = db.new_posts(a, b, cwd=self.repo.dir)
        self.assertEqual(p['title'], 'Say "hi"')
        self.assertEqual(p['summary'], 'Plain: with a colon.')
        self.assertEqual(p['date'], '2026-12-01')


class Message(unittest.TestCase):
    P = {'slug': 'vitro', 'date': '2026-12-10', 'title': 'Vitro', 'author': 'Eduardo', 'summary': 'A native engine.'}

    def test_the_post_links_the_live_page_and_its_card(self):
        body = db.message(self.P)
        e = body['embeds'][0]
        self.assertEqual(e['title'], 'Vitro')
        self.assertEqual(e['url'], 'https://www.glassworks.dev/blog/vitro')
        self.assertEqual(e['image'], {'url': 'https://www.glassworks.dev/blog/vitro/card.png'})
        self.assertEqual(e['description'], 'A native engine.')
        self.assertEqual(e['author'], {'name': 'Eduardo'})

    def test_it_never_pings_anyone(self):
        self.assertEqual(db.message(self.P)['allowed_mentions'], {'parse': []})

    def test_a_long_summary_is_cut_at_a_word(self):
        d = db.message({**self.P, 'summary': 'word ' * 400})['embeds'][0]['description']
        self.assertLessEqual(len(d), db.MAX_SUMMARY + 1)
        self.assertTrue(d.endswith('word…'))


class Live(unittest.TestCase):
    class Answer:
        def __init__(self, status):
            self.status = status

        def __enter__(self):
            return self

        def __exit__(self, *a):
            return False

    def test_it_waits_until_the_page_answers(self):
        answers = [urllib.error.HTTPError('u', 404, 'nf', {}, None), self.Answer(200)]

        def opener(req, timeout):
            a = answers.pop(0)
            if isinstance(a, Exception):
                raise a
            return a
        slept = []
        self.assertTrue(db.live('https://www.glassworks.dev/blog/x', opener=opener, sleep=slept.append))
        self.assertEqual(len(slept), 1)

    def test_it_gives_up(self):
        def opener(req, timeout):
            raise urllib.error.URLError('down')
        self.assertFalse(db.live('https://www.glassworks.dev/blog/x', tries=3, opener=opener, sleep=lambda s: None))


class Main(unittest.TestCase):
    def test_no_base_posts_nothing(self):
        # No git, no network, no webhook: it stops before any of them.
        db.main(['--commit', 'a' * 40])

    def test_it_refuses_anything_but_a_full_sha(self):
        with self.assertRaises(SystemExit):
            db.main(['--base', 'main', '--commit', 'a' * 40])


if __name__ == '__main__':
    unittest.main()

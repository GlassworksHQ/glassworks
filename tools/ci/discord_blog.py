#!/usr/bin/env python3
"""Post newly published blog posts to the Glassworks Discord server.

  tools/ci/discord_blog.py --base <sha> --commit <sha>

Run by .github/workflows/web-deploy.yml once glassworks.dev is deployed, never by hand. A post is new when it is
published (not `draft: true`) in site/blog at --commit, the commit that just went live, and wasn't at --base, the
commit the deploy before it took live. Posts are matched by slug, so a draft whose folder changes date when it
is published counts once. With no base (no earlier deploy on record) nothing is posted: that would repost the
whole blog.

Each new post is checked live on glassworks.dev first, then posted through the DISCORD_BLOG_WEBHOOK webhook (the
#blog channel). A missing secret skips the post, so a fork or a repo without it passes. It only reads git and
the live site and writes one Discord message per post. See docs/releasing.md#discord.
"""
import argparse
import json
import os
import re
import subprocess
import sys
import time
import urllib.error
import urllib.request

SITE = 'https://www.glassworks.dev'
BLOG = 'site/blog'
FOLDER = re.compile(r'^(\d{4}-\d{2}-\d{2})-([a-z0-9-]+)$')
SHA = re.compile(r'^[0-9a-f]{40}$')
SECRET = 'DISCORD_BLOG_WEBHOOK'

# Discord allows 4096 characters in an embed's description; a summary is a sentence or two.
MAX_SUMMARY = 600


def git(*args, cwd=None):
    return subprocess.run(['git', *args], check=True, capture_output=True, text=True, cwd=cwd).stdout


def front_matter(src):
    """`key: value` lines between `---` lines at the top, as site/src/lib/frontMatter.ts reads them."""
    m = re.match(r'^---\r?\n([\s\S]*?)\r?\n---\r?\n', src)
    if not m:
        return {}
    data = {}
    for line in m.group(1).splitlines():
        kv = re.match(r'^(\w+):\s*(.*)$', line)
        if not kv:
            continue
        v = kv.group(2).strip()
        data[kv.group(1)] = True if v == 'true' else False if v == 'false' else \
            re.sub(r'^"([\s\S]*)"$', r'\1', v).replace('\\"', '"')
    return data


def published(commit, cwd=None):
    """{slug: post} for every post in site/blog at `commit` that isn't a draft."""
    try:
        listing = git('ls-tree', '--name-only', '-z', '--end-of-options', f'{commit}:{BLOG}', cwd=cwd)
    except subprocess.CalledProcessError:
        return {}  # no blog at that commit
    posts = {}
    for folder in filter(None, listing.split('\0')):
        name = FOLDER.match(folder)
        if not name:
            continue
        try:
            data = front_matter(git('show', f'{commit}:{BLOG}/{folder}/index.md', cwd=cwd))
        except subprocess.CalledProcessError:
            continue
        if data.get('draft') is True or not data.get('title'):
            continue
        slug = name.group(2)
        posts[slug] = {'slug': slug, 'date': name.group(1), 'title': data['title'],
                       'author': data.get('author') or '', 'summary': data.get('summary') or ''}
    return posts


def new_posts(base, commit, cwd=None):
    """The posts published at `commit` that weren't at `base`, oldest first."""
    before = published(base, cwd)
    return sorted((p for s, p in published(commit, cwd).items() if s not in before),
                  key=lambda p: (p['date'], p['slug']))


def message(post):
    """The webhook body for one post."""
    url = f'{SITE}/blog/{post["slug"]}'
    summary = post['summary']
    if len(summary) > MAX_SUMMARY:
        summary = summary[:MAX_SUMMARY].rsplit(' ', 1)[0] + '…'
    embed = {
        'title': post['title'],
        'url': url,
        'description': summary or None,
        'image': {'url': f'{url}/card.png'},
        'footer': {'text': 'glassworks.dev/blog'},
    }
    if post['author']:
        embed['author'] = {'name': post['author']}
    return {'username': 'Glassworks blog', 'allowed_mentions': {'parse': []}, 'embeds': [embed]}


def valid_webhook(url):
    return url.startswith(('https://discord.com/api/webhooks/', 'https://discordapp.com/api/webhooks/'))


def live(url, tries=10, wait=15, opener=urllib.request.urlopen, sleep=time.sleep):
    """True once the page answers 200. Vercel can take a moment after the deploy reports done."""
    for i in range(tries):
        try:
            with opener(urllib.request.Request(url, method='HEAD', headers={'User-Agent': 'glassworks-blog-feed'}),
                        timeout=30) as r:
                if r.status == 200:
                    return True
        except (urllib.error.URLError, TimeoutError):
            pass
        if i < tries - 1:
            sleep(wait)
    return False


def main(argv=None):
    a = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    a.add_argument('--base', default='')
    a.add_argument('--commit', required=True)
    a = a.parse_args(argv)
    if not SHA.match(a.commit) or (a.base and not SHA.match(a.base)):
        sys.exit('::error::--base and --commit must be full commit SHAs')
    if not a.base:
        print('No earlier deploy on record: no blog posts posted (that would repost the whole blog).')
        return
    for c in (a.base, a.commit):
        try:
            git('cat-file', '-e', f'{c}^{{commit}}')
        except subprocess.CalledProcessError:
            # Without the base every post would look new: post nothing rather than repost the blog.
            sys.exit(f'::error::{c[:9]} is not in this checkout, so no blog posts were posted')
    posts = new_posts(a.base, a.commit)
    if not posts:
        print(f'No newly published blog posts between {a.base[:9]} and {a.commit[:9]}.')
        return
    hook = os.environ.get(SECRET, '')
    if not hook:
        for p in posts:
            print(f'{p["slug"]}: no {SECRET} secret, not posted.')
        return
    if not valid_webhook(hook):
        sys.exit(f'::error::{SECRET} is not a Discord webhook URL')
    failed = False
    for p in posts:
        url = f'{SITE}/blog/{p["slug"]}'
        if not live(url):
            print(f'::error::{url} is not live, so it was not posted. Rerun this job once it is.')
            failed = True
            continue
        req = urllib.request.Request(hook, data=json.dumps(message(p)).encode(), method='POST',
                                     headers={'Content-Type': 'application/json', 'User-Agent': 'glassworks-blog-feed'})
        with urllib.request.urlopen(req, timeout=30) as r:
            print(f'{p["slug"]}: posted (HTTP {r.status}).')
    if failed:
        sys.exit(1)


if __name__ == '__main__':
    main()

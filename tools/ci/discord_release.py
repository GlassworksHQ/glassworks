#!/usr/bin/env python3
"""Post GitHub releases to the Glassworks Discord server.

  tools/ci/discord_release.py <tag> [<tag> ...]

Run by .github/workflows/discord-releases.yml, never by hand. Reads the release with `gh release view`
(GH_TOKEN), then posts it through a Discord webhook: DISCORD_ECOSYSTEM_WEBHOOK for libraries (`libs/*` on Maven Central,
`npm/*` on npm),
DISCORD_RELEASES_WEBHOOK for everything else (the apps and the frames). Drafts and pre-releases are skipped.
A missing webhook secret skips the post, so a fork or a repo without the secrets passes. It only reads
from GitHub and writes one Discord message. See docs/releasing.md#discord.
"""
import json
import os
import re
import subprocess
import sys
import urllib.request

# A release tag (docs/releasing.md): an app line's (stable or MAJOR.MINOR.0-beta.1..49), a frame's, a library's,
# an npm package's, an official shard's, or a pinned blob release's. Anything else is refused before use.
# A frame id may hold a dot (frames/lululemon-mirror-1.1/v1.1.6): without it here, that frame's releases were never
# posted (2026-12-14). tools/release/test/test_frame_ids.py runs every real frame's and app line's tags through this.
_STABLE = re.compile(r'(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)')
_BETA = re.compile(r'(?:[1-9][0-9]*\.(?:0|[1-9][0-9]*)|0\.[1-9][0-9]*)\.0-beta\.(?:[1-9]|[1-4][0-9])')
_LINE_CHARS = re.compile(r'[a-z0-9-]+')
_FRAME_CHARS = re.compile(r'[a-z0-9.-]+')
_SCOPED = frozenset({'libs', 'npm', 'shards', 'blobs'})


def _valid_name(name, pattern):
    return (
        bool(pattern.fullmatch(name))
        and name[0].isalnum()
        and name[-1].isalnum()
        and '--' not in name
        and '..' not in name
        and '.-' not in name
        and '-.' not in name
    )


def is_release_tag(tag):
    if not isinstance(tag, str) or not tag:
        return False
    if '/' in tag:
        parts = tag.split('/')
        if len(parts) != 3 or not parts[2].startswith('v') or not _STABLE.fullmatch(parts[2][1:]):
            return False
        kind, name = parts[0], parts[1]
        if kind == 'frames':
            return _valid_name(name, _FRAME_CHARS)
        return kind in _SCOPED and _valid_name(name, _LINE_CHARS)
    if tag.startswith('v') and (_STABLE.fullmatch(tag[1:]) or _BETA.fullmatch(tag[1:])):
        return True
    line, sep, ver = tag.rpartition('-v')
    return bool(sep and _valid_name(line, _LINE_CHARS) and (_STABLE.fullmatch(ver) or _BETA.fullmatch(ver)))

# Discord allows 4096 characters in an embed's description. Keep the post short and link the rest.
MAX_NOTES = 1500


def channel(tag):
    """Which webhook secret a tag posts to."""
    return 'DISCORD_ECOSYSTEM_WEBHOOK' if tag.startswith(('libs/', 'npm/')) else 'DISCORD_RELEASES_WEBHOOK'


def trim(notes, limit=MAX_NOTES):
    """The notes up to `limit` characters, cut at a line break, with a marker when something was cut."""
    notes = notes.strip()
    if len(notes) <= limit:
        return notes
    cut = notes.rfind('\n', 0, limit)
    if cut < limit // 2:
        cut = limit
    return notes[:cut].rstrip() + '\n…'


def message(release):
    """The webhook body for a release from `gh release view --json name,tagName,url,body`."""
    notes = trim(release.get('body') or '')
    if notes != (release.get('body') or '').strip():
        notes += f'\n\n[Full release notes]({release["url"]})'
    return {
        'username': 'Glassworks releases',
        'allowed_mentions': {'parse': []},
        'embeds': [{
            'title': release.get('name') or release['tagName'],
            'url': release['url'],
            'description': notes or None,
            'footer': {'text': release['tagName']},
        }],
    }


def valid_webhook(url):
    return url.startswith(('https://discord.com/api/webhooks/', 'https://discordapp.com/api/webhooks/'))


def main(tag):
    if not is_release_tag(tag):
        sys.exit(f'::error::{tag!r} is not a release tag')
    out = subprocess.run(
        ['gh', 'release', 'view', tag, '-R', os.environ['GITHUB_REPOSITORY'],
         '--json', 'name,tagName,url,body,isDraft,isPrerelease'],
        check=True, capture_output=True, text=True).stdout
    release = json.loads(out)
    if release['isDraft'] or release['isPrerelease']:
        print(f'{tag}: draft or pre-release, not posted.')
        return
    secret = channel(tag)
    url = os.environ.get(secret, '')
    if not url:
        print(f'{tag}: no {secret} secret, not posted.')
        return
    if not valid_webhook(url):
        sys.exit(f'::error::{secret} is not a Discord webhook URL')
    req = urllib.request.Request(url, data=json.dumps(message(release)).encode(), method='POST',
                                 headers={'Content-Type': 'application/json', 'User-Agent': 'glassworks-release-feed'})
    with urllib.request.urlopen(req, timeout=30) as r:
        print(f'{tag}: posted ({secret}, HTTP {r.status}).')


if __name__ == '__main__':
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    for t in sys.argv[1:]:
        main(t)

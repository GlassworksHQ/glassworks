#!/usr/bin/env python3
"""Check that every glassworks.dev brand image the docs use is live.

Usage: tools/check-brand-images.py [--added-since COMMIT] [files...]   (default: every *.md git tracks)
Collects each glassworks.dev/brand/<file> in the Markdown (src, srcset, ![](...); http or https, with
or without www., which the site redirects to https://www.) and
asks the site for it (HEAD, read-only). Exits 1 and lists every image that is missing (HTTP 404/410)
with the files that use it: a README must not point at a banner or badge that isn't deployed yet
(docs/branding.md, "Adding a library"). With --added-since (CI, on a pull request), only an image on
a line that was added or changed since COMMIT fails, unless its file in site/public/brand/ was added
or updated in the same change (pending deployment); any other missing one is a warning, because it's
missing for everyone and main's own run fails for it. If the site can't be reached at all, it
warns and exits 0, so an outage there doesn't fail every pull request.
"""
import re
import subprocess
import sys
import time
import urllib.error
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
URL = re.compile(r'https?://(?:www\.)?glassworks\.dev/brand/[A-Za-z0-9._/%-]+')
BRAND_FILE = re.compile(r'[A-Za-z0-9._-]+')
MISSING = {404, 410}
TRIES = 3


def markdown_files(args):
    if args:
        return [Path(a) for a in args]
    out = subprocess.run(['git', 'ls-files', '-z', '*.md'], cwd=ROOT, capture_output=True, text=True, check=True).stdout
    return [ROOT / p for p in out.split('\0') if p]


def markdown_diff(commit):
    """What changed in the Markdown since [commit]; an error if git can't tell, so that the check never passes unread."""
    return subprocess.run(['git', 'diff', '--unified=0', '--no-color', '--no-ext-diff', commit, '--', '*.md'],
                          cwd=ROOT, capture_output=True, encoding='utf-8', check=True).stdout


def brand_diff(commit):
    """Relative paths under site/public/brand/ added, updated, or renamed since [commit]."""
    out = subprocess.run(
        ['git', 'diff', '--name-only', '--no-renames', '--diff-filter=AM', commit, '--', 'site/public/brand/'],
        cwd=ROOT, capture_output=True, encoding='utf-8', check=True,
    ).stdout
    return {line.strip() for line in out.splitlines() if line.strip()}


def pending_deploy(url, changed_brand):
    """True when [url]'s brand file was added or updated in this change and exists in site/public/brand/."""
    parts = url.split('/brand/', 1)
    if len(parts) != 2:
        return False
    name = parts[1]
    if not BRAND_FILE.fullmatch(name) or name in ('.', '..'):
        return False
    rel = f'site/public/brand/{name}'
    return rel in changed_brand and (ROOT / rel).is_file()


def added_images(diff):
    """The brand images on the lines a [diff] adds, a changed line being one taken away and one added."""
    return {url for line in diff.splitlines() if line.startswith('+') for url in URL.findall(line)}


def status(url):
    """(HTTP status, None), or (None, why) if the site couldn't be reached after [TRIES] tries."""
    req = urllib.request.Request(url, method='HEAD', headers={'User-Agent': 'glassworks-ci-brand-check'})
    why = ''
    for attempt in range(TRIES):
        try:
            with urllib.request.urlopen(req, timeout=15) as r:
                return r.status, None
        except urllib.error.HTTPError as e:
            if e.code in MISSING:
                return e.code, None
            why = f'HTTP {e.code}'
        except (urllib.error.URLError, TimeoutError, OSError) as e:
            why = str(getattr(e, 'reason', e))
        if attempt < TRIES - 1:
            time.sleep(2 * (attempt + 1))
    return None, why


def main(args):
    since = None
    if args[:1] == ['--added-since']:
        since, args = args[1], args[2:]
    used = {}
    for f in markdown_files(args):
        for url in URL.findall(f.read_text(encoding='utf-8')):
            used.setdefault(url, set()).add(str(f.relative_to(ROOT)) if f.is_relative_to(ROOT) else str(f))
    with ThreadPoolExecutor(max_workers=8) as pool:
        results = dict(zip(used, pool.map(status, used)))
    missing = sorted(u for u, (s, _) in results.items() if s in MISSING)
    unreachable = sorted(u for u, (s, _) in results.items() if s is None)
    if since is None:
        pending = set()
        fails = missing
    else:
        changed_brand = brand_diff(since)
        pending = {u for u in missing if pending_deploy(u, changed_brand)}
        fails = sorted((set(missing) - pending) & added_images(markdown_diff(since)))
    for u in missing:
        if u in pending:
            name = u.rsplit('/brand/', 1)[1]
            print(f'{u}: pending deploy (added in site/public/brand/{name}); used in {", ".join(sorted(used[u]))}')
            continue
        known = '' if u in fails else "::warning::Not this change's: "
        print(f'{known}{u}: not on glassworks.dev ({results[u][0]}); used in {", ".join(sorted(used[u]))}')
    if unreachable:
        why = results[unreachable[0]][1]
        print(f'::warning::glassworks.dev unreachable for {len(unreachable)} of {len(used)} brand images ({why}); those not checked')
    note = f' ({len(pending)} pending deploy)' if pending else ''
    print(f'{len(used)} brand images, {len(missing)} missing{note}')
    return 1 if fails else 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))

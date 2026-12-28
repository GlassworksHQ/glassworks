#!/usr/bin/env python3
"""Checks the community shards' entries, marketplace/shards/<id>.json (docs/shards/marketplace.md).

  python3 tools/shards/marketplace.py                          # every entry's own fields, offline
  python3 tools/shards/marketplace.py --base origin/main       # and what a pull request may change of what's there
  python3 tools/shards/marketplace.py --base REF --checker libs/shard-check/build/install/shard-check/bin/shard-check
        # and downloads each package the pull request adds or changes, and runs shard-check on it
  python3 tools/shards/marketplace.py --all --checker …        # every package again: a link that died, bytes that changed

An entry repeats what its package says, and the package wins: a difference is an error. Nothing of a shard is ever run.
"""
import argparse
import hashlib
import http.client
import json
import os
import re
import subprocess
import sys
import tempfile
import unicodedata
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'tools/release'))
from check_shard_catalog import ABIS, ID, MAX_TOTAL, MAX_ZIP, REQUIRES, SEMVER, SHA256, USES, fingerprint, official_keys, semver  # noqa: E402

FOLDER = 'marketplace/shards'
CATEGORIES = {'screensaver', 'doorbell', 'notifications', 'audio', 'camera', 'controls', 'information', 'other'}
REQUIRED = ['id', 'name', 'description', 'category', 'version', 'publisher', 'apiVersion', 'minSdk', 'abis', 'uses', 'requires', 'key', 'publicKey',
            'license', 'source', 'gwp']
OPTIONAL = ['homepage']
TEXT = {'name': 40, 'description': 200, 'publisher': 60, 'license': 60}
# What the package itself says, by shard-check's name for it.
FROM_PACKAGE = {'id': 'id', 'name': 'name', 'version': 'version', 'publisher': 'publisher', 'apiVersion': 'apiVersion', 'minSdk': 'minSdk',
                'abis': 'abis', 'uses': 'uses', 'publicKey': 'key', 'key': 'fingerprint'}
# Matched whole (fullmatch), as every pattern here is: `$` alone lets a line break by. No `.` or `..` for a name, and a tag
# that is one plain name: GitHub follows `../` and `%2e%2e/` in a link, out of this repository and into anyone's.
SOURCE = re.compile(r'https://github\.com/[A-Za-z0-9-]{1,39}/(?!\.\.?$)[A-Za-z0-9._-]{1,100}')
TAG = r'[A-Za-z0-9][A-Za-z0-9._-]{0,99}'


class Problem(ValueError):
    """What's wrong with an entry, for its author."""


def need(ok, message):
    if not ok:
        raise Problem(message)


def same_name(text):
    """[text] as a person would call it the same: whatever its case, its width and its spaces."""
    return ' '.join(unicodedata.normalize('NFKC', text).casefold().split())


def mixes_alphabets(text):
    """Whether [text] has Latin letters beside Cyrillic or Greek ones, which look like them."""
    scripts = {unicodedata.name(c, '').split(' ')[0] for c in unicodedata.normalize('NFKC', text) if c.isalpha()}
    return 'LATIN' in scripts and bool(scripts & {'CYRILLIC', 'GREEK'})


def check_entry(e, name, official):
    """Entry [e] of file [name].json on its own. [official]: (ids and names, keys) of Glassworks' own shards."""
    need(isinstance(e, dict), "it isn't a JSON object")
    for k in REQUIRED:
        need(k in e, f'no "{k}"')
    for k in e:
        need(k in REQUIRED or k in OPTIONAL, f'an unknown field "{k[:40]}"')
    for k, most in TEXT.items():
        v = e[k]
        need(isinstance(v, str) and v == v.strip() and 0 < len(v) <= most and v.isprintable(), f'{k} is one line of 1 to {most} characters')
    need(isinstance(e['id'], str) and ID.fullmatch(e['id']) and e['id'] == name, f'the file is {name}.json, so the id is "{name}"')
    names, keys = official
    need(e['id'] not in names and same_name(e['name']) not in names, f'{e["name"]} is one of Glassworks\' own shards')
    for k in ('name', 'publisher'):
        need(not mixes_alphabets(e[k]), f'{k} mixes alphabets whose letters look alike')
        need('glassworks' not in same_name(e[k]).replace(' ', ''), 'only Glassworks\' own shards carry its name')
    need(isinstance(e['category'], str) and e['category'] in CATEGORIES, f'category is one of {", ".join(sorted(CATEGORIES))}')
    need(isinstance(e['version'], str) and SEMVER.fullmatch(e['version']), 'version is MAJOR.MINOR.PATCH')
    for k in ('apiVersion', 'minSdk'):
        need(type(e[k]) is int and e[k] > 0, f'{k} is a whole number')
    for k, known in (('abis', ABIS), ('uses', USES), ('requires', REQUIRES)):
        need(isinstance(e[k], list) and all(isinstance(x, str) for x in e[k]) and set(e[k]) <= known and len(set(e[k])) == len(e[k]), f'{k} is a list of {", ".join(sorted(known))}')
    need(set(e['requires']) <= set(e['uses']), 'requires names something uses doesn\'t')
    halves = e['publicKey'].split(' ') if isinstance(e['publicKey'], str) else []
    need(len(halves) == 2 and all(SHA256.fullmatch(h) for h in halves), 'publicKey is the two halves of the key that signed it, as checkShard writes it')
    need(e['key'] == fingerprint(*halves), 'key isn\'t the fingerprint of publicKey')
    need(e['publicKey'] not in keys, 'it\'s signed with Glassworks\' own key')
    need(isinstance(e['source'], str) and SOURCE.fullmatch(e['source']), 'source is the shard\'s repository, https://github.com/<owner>/<repository>')
    if 'homepage' in e:
        need(isinstance(e['homepage'], str) and re.fullmatch(r'https://[^\s"<>]{1,200}', e['homepage']), 'homepage is an https:// link')
    g = e['gwp']
    need(isinstance(g, dict) and set(g) == {'url', 'sha256', 'size'}, 'gwp has a url, a sha256 and a size')
    # A release's own file, under its version's name, in the repository the site shows as its source.
    need(isinstance(g['url'], str) and re.fullmatch(re.escape(e['source']) + rf'/releases/download/{TAG}/' + re.escape(f'{e["id"]}-{e["version"]}.gwp'), g['url']),
         f'gwp.url is {e["source"]}/releases/download/<tag>/{e["id"]}-{e["version"]}.gwp')
    need(isinstance(g['sha256'], str) and SHA256.fullmatch(g['sha256']), 'gwp.sha256 is 64 lowercase hex digits')
    need(type(g['size']) is int and 0 < g['size'] <= MAX_ZIP, f'gwp.size is 1 to {MAX_ZIP} bytes')


def check_change(old, new):
    """What an update does that it may not, whoever sends it. A panel pins the key too, so these are about who the entry belongs to."""
    wrong = []
    if new['publicKey'] != old['publicKey']:
        wrong.append('it\'s signed with another key than the version listed now. Panels that have it would refuse it: that\'s a new shard, with a new id')
    if new['source'] != old['source']:
        wrong.append('source moved. Say so in the pull request, and a maintainer will check that it\'s still you')
    if (new['gwp'] != old['gwp'] or new['version'] != old['version']) and semver(new['version']) <= semver(old['version']):
        wrong.append(f'the version listed now is {old["version"]}: an update\'s is higher')
    return wrong


def https_only():
    """Opens https:// and nothing else, wherever a redirect leads: with no handler for them, http: and file: don't open."""
    opener = urllib.request.OpenerDirector()
    for handler in (urllib.request.HTTPSHandler, urllib.request.HTTPRedirectHandler, urllib.request.HTTPDefaultErrorHandler, urllib.request.HTTPErrorProcessor,
                    urllib.request.UnknownHandler):
        opener.add_handler(handler())
    return opener


def download(url, size, to):
    """At most [size] bytes of [url] into [to]; returns their SHA-256."""
    digest = hashlib.sha256()
    got = 0
    request = urllib.request.Request(url, headers={'User-Agent': 'glassworks-marketplace'})
    try:
        with https_only().open(request, timeout=60) as r, open(to, 'wb') as f:
            while chunk := r.read(1 << 16):
                got += len(chunk)
                need(got <= size, f'the package is larger than gwp.size, {size}')
                digest.update(chunk)
                f.write(chunk)
    except (OSError, http.client.HTTPException) as e:
        raise Problem(f'{url} didn\'t download: {e}') from e
    need(got == size, f'the package is {got} bytes, and gwp.size says {size}')
    return digest.hexdigest()


def check_package(e, checker, fetch=download):
    """Downloads the package and holds the entry to it. Returns shard-check's report for people."""
    with tempfile.TemporaryDirectory() as d:
        path = os.path.join(d, f'{e["id"]}.gwp')
        got = fetch(e['gwp']['url'], e['gwp']['size'], path)
        need(got == e['gwp']['sha256'], f'the package\'s SHA-256 is {got}, not gwp.sha256')
        extra = ['--requires', ','.join(e['requires'])] if e['requires'] else []

        def run(form):
            return subprocess.run([*checker, path, form, *extra], capture_output=True, text=True, encoding='utf-8', timeout=120).stdout
        try:
            report = json.loads(run('--json'))
        except (ValueError, OSError, subprocess.SubprocessError) as err:
            raise Problem(f'shard-check couldn\'t read the package: {type(err).__name__}') from err
        need('refused' not in report, f'a panel refuses the package: {report.get("refused")}')
        for k, theirs in FROM_PACKAGE.items():
            need(e[k] == report[theirs], f'{k} is {json.dumps(e[k])} here and {json.dumps(report[theirs])} in the package')
        errors = [f for f in report['findings'] if f['level'] == 'error']
        need(report['passed'], 'shard-check: ' + ' '.join(f'{f["message"]} {f["fix"]}' for f in errors))
        return run('--markdown')


def at_base(base, root):
    """The entries as they are at [base], by id."""
    def git(*args):
        return subprocess.run(['git', '-C', str(root), *args], capture_output=True, text=True, encoding='utf-8', check=True).stdout
    names = [n for n in git('ls-tree', '--name-only', base, f'{FOLDER}/').split() if n.endswith('.json')]
    return {Path(n).stem: json.loads(git('show', f'{base}:{n}')) for n in names}


def run(root, base=None, checker=None, everything=False, fetch=download):
    """Checks the entries under [root]. Returns (problems by id, reports by id)."""
    catalog = json.loads((root / 'shards/catalog.json').read_text(encoding='utf-8'))['shards']
    official = ({s['id'] for s in catalog} | {same_name(s['name']) for s in catalog}, set(official_keys(root).values()))
    before = at_base(base, root) if base else {}
    problems, reports, now, names = {}, {}, set(), {}
    for path in sorted((root / FOLDER).glob('*')):
        if path.name == '.gitkeep':
            continue
        name = path.stem
        now.add(name)
        try:
            need(path.suffix == '.json' and path.is_file(), 'only <id>.json files go here')
            try:
                e = json.loads(path.read_text(encoding='utf-8'))
            except ValueError as err:
                raise Problem(f'not valid JSON: {err}') from err
            check_entry(e, name, official)
        except Problem as p:
            problems[name] = str(p)
            continue
        changed = before.get(name) != e
        names.setdefault(same_name(e['name']), []).append((name, changed))
        # A maintainer may let a change through that this can't, a moved source say: its package is checked all the same.
        wrong = check_change(before[name], e) if changed and name in before else []
        if checker and (everything or changed):
            try:
                reports[name] = check_package(e, checker, fetch)
            except Problem as p:
                wrong.append(str(p))
        if wrong:
            problems[name] = '. '.join(wrong)
    for same in names.values():
        # The one that was there first keeps its name.
        for name, changed in same if len(same) > 1 else []:
            if changed:
                other = next(n for n, _ in same if n != name)
                problems[name] = '. '.join([*filter(None, [problems.get(name)]), f'{other}.json has that name already'])
    for gone in set(before) - now:
        problems[gone] = 'this takes it off the list. A maintainer has to agree: panels that have it stop getting updates'
    if len(catalog) + len(now) > MAX_TOTAL:
        problems['_catalog'] = f'combined official + community shards ({len(catalog) + len(now)}) exceeds panel limit ({MAX_TOTAL})'
    return problems, reports


def command(text, field=False):
    """[text] in a workflow command, where a stranger's can't start one of its own. [field]: in one of its fields, before the `::`."""
    for c in '%\r\n' + (':,' if field else ''):
        text = text.replace(c, f'%{ord(c):02X}')
    return text


def markdown(text):
    """[text] on one line of Markdown that shows it as it is."""
    return re.sub(r'([\\`*_{}\[\]()<>#+!|~&@])', r'\\\1', ' '.join(text.split()))


def main():
    a = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    a.add_argument('--base')
    a.add_argument('--checker')
    a.add_argument('--all', action='store_true')
    args = a.parse_args()
    problems, reports = run(ROOT, args.base, [args.checker] if args.checker else None, args.all)
    summary = os.environ.get('GITHUB_STEP_SUMMARY')
    if summary:
        with open(summary, 'a', encoding='utf-8') as f:
            f.write('\n\n'.join(reports.values()) + ''.join(f'\n\n**{markdown(n)}.json**: {markdown(p)}\n' for n, p in problems.items()) + '\n')
    for n, p in problems.items():
        print(f'::error file={command(f"{FOLDER}/{n}.json", field=True)}::{command(f"{n}.json: {p}")}' if summary else f'{n}.json: {p}')
    print(f'{len(problems)} problem(s), {len(reports)} package(s) checked')
    sys.exit(1 if problems else 0)


if __name__ == '__main__':
    main()

#!/usr/bin/env python3
"""Keep the flat catalogs and Tolgee in step (docs/i18n.md, "Syncing translations"). The Tolgee workflow runs it.

    tolgee.py export DIR               download every text Tolgee has
    tolgee.py compare DIR              list what differs from Git, and change nothing
    tolgee.py compare DIR --apply      write the community's valid edits to the catalogs
    tolgee.py compare DIR --stage OUT  stage Git's text for each one Tolgee has empty, or still has an older Git text for
    tolgee.py publish                  push English
    tolgee.py fill OUT DIR             push the staged texts that are empty in Tolgee, if they still are
    tolgee.py overwrite OUT DIR        push the staged texts over Tolgee's, where those are still the ones in DIR

After --apply, run check.py --update-loaders and check.py.
"""
import argparse
import functools
import json
import os
import re
import subprocess
import sys
import tempfile
import time
from collections import Counter
from collections.abc import Callable
from dataclasses import asdict, dataclass, field
from pathlib import Path

import check

# How long to wait before each new try when Tolgee answers with a server error, in seconds.
PAUSES = (15, 30, 60)

# What the CLI prints when Tolgee kept a protected text (printFailedKeys.js). It names the texts and still succeeds.
REFUSED = 'Some translations cannot be updated'
# publish's exit status when all English went through but such texts. Any other failure is 1.
ONLY_REFUSED = 3

# How a text in Tolgee can differ from Git's.
STATUSES = {
    'edit': 'Community edits for Git',
    'invalid': 'Community edits left out',
    'replaced': 'Older Git texts to replace in Tolgee',
    'held': 'Git texts to put in by hand',
    'removed': 'Texts Git has removed',
    'missing': 'Empty in Tolgee, to fill in',
    'english': 'English to publish',
}
SUMMARY_ROWS = 300


@dataclass
class Difference:
    status: str
    file: str
    namespace: str
    language: str
    key: str
    git: str
    tolgee: str
    reasons: list = field(default_factory=list)


# ------------------------------------------------------------------------------------------------ the catalogs

def configuration(root: Path) -> dict:
    return json.loads((root / '.tolgeerc.json').read_text(encoding='utf-8'))


def catalogs(root: Path) -> dict[str, Path]:
    """Only local English catalogs decide what a namespace can write."""
    found = {}

    def register(namespace: str, folder: Path) -> None:
        if namespace in found:
            raise ValueError(f'Duplicate Tolgee namespace {namespace}: {folder} and {found[namespace]}')
        found[namespace] = folder

    push = configuration(root)['push']
    for template in push['filesTemplate']:
        for source in root.glob(template.format(namespace='*', languageTag='en')):
            register(source.parent.name, source.parent)
    # The official shards all call their catalog folder "words". Use the same explicit names as the CLI.
    for entry in push.get('files', []):
        source = root / entry['path']
        if entry['language'] == 'en' and source.is_file():
            register(entry['namespace'], source.parent)
    return found


def git(root: Path, *args: str, given: str | None = None, env: dict | None = None) -> bytes:
    return subprocess.run(['git', *args], cwd=root, check=True, stdout=subprocess.PIPE, env=env and os.environ | env,
                          input=None if given is None else given.encode('utf-8')).stdout


def published(root: Path, refs: list[str]) -> dict[tuple[str, str], dict[str, set[str]]]:
    """Every text a catalog had in the history of [refs], by namespace and language, then key.

    By namespace and not by path: a catalog that moved to another module is still the same one in Tolgee.
    """
    push = configuration(root)['push']
    named = {entry['path']: (entry['namespace'], entry['language']) for entry in push.get('files', [])}
    patterns = [re.compile(re.escape(template).replace(re.escape('**/'), '(?:.*/)?')
                           .replace(re.escape('{namespace}'), '([^/]+)')
                           .replace(re.escape('{languageTag}'), '([^/]+)')) for template in push['filesTemplate']]
    specs = [f':(glob){t.format(namespace="*", languageTag="*")}' for t in push['filesTemplate']] + list(named)
    # Git shows no changes for a merge unless asked, and a text can come from resolving one.
    log = git(root, 'log', '--raw', '--no-abbrev', '--no-renames', '--full-history', '--diff-merges=separate',
              '--format=', '--diff-filter=AM', *refs, '--', *specs).decode('utf-8')
    blobs = {}
    for line in log.splitlines():
        change, _, path = line.partition('\t')
        match = next((m for m in (p.fullmatch(path) for p in patterns) if m), None)
        where = named.get(path) or (match and match.groups())
        if where:
            blobs.setdefault(change.split()[3], set()).add(where)
    texts = {}
    for blob, content in read_blobs(root, list(blobs)).items():
        try:
            catalog = json.loads(content)
        except (ValueError, RecursionError):
            catalog = None
        if not isinstance(catalog, dict):
            continue  # a catalog broken in some old commit says nothing about Tolgee
        for where in blobs[blob]:
            for key, text in catalog.items():
                if isinstance(text, str):
                    texts.setdefault(where, {}).setdefault(key, set()).add(text)
    # Community edits a maintainer has turned down: treated as texts Git has replaced.
    refused = root / 'tools/i18n/refused.json'
    for where, keys in json.loads(refused.read_text(encoding='utf-8')).items() if refused.is_file() else ():
        namespace, language = where.split('/')
        for key, text in keys.items():
            texts.setdefault((namespace, language), {}).setdefault(key, set()).add(text)
    return texts


def read_blobs(root: Path, ids: list[str]) -> dict[str, bytes]:
    if not ids:
        return {}
    given = '\n'.join(ids) + '\n'
    # The workflow's clone has no old file contents. Fetch the ones needed at once: Git would ask for them one by one.
    known = git(root, 'cat-file', '--batch-check', given=given, env={'GIT_NO_LAZY_FETCH': '1'}).decode('utf-8')
    missing = [line.split()[0] for line in known.splitlines() if line.endswith(' missing')]
    if missing:
        git(root, 'fetch', '--quiet', '--no-tags', '--no-write-fetch-head', '--filter=blob:none', '--stdin', 'origin',
            given='\n'.join(missing) + '\n')
    out, at, found = git(root, 'cat-file', '--batch', given=given), 0, {}
    for blob in ids:
        end = out.index(b'\n', at)
        size = int(out[at:end].split()[2])
        found[blob] = out[end + 1:end + 1 + size]
        at = end + size + 2
    return found


# ------------------------------------------------------------------------------------------------ what a text says

@functools.lru_cache(maxsize=None)
def tree(text: str):
    """[text] parsed as check.py does, or None if it can't be."""
    try:
        return check.parse(text).tree
    except (check.MessageError, RecursionError):
        return None


@functools.lru_cache(maxsize=None)
def meaning(text: str):
    """The same value for two texts that always read the same.

    Tolgee doesn't return a text the way Git wrote it. If any language of a key has a plural, the whole text becomes
    one plural in every language: the words around it move into each form, and a text without one becomes a plural with
    only `other`. And it drops each form that says the same as `other` or says nothing. So a text that lost its empty
    form is taken for Git's own.
    """
    nodes = tree(text)
    return text if nodes is None else said(nodes, whole=True)


def said(nodes: list, whole: bool = False) -> tuple:
    out = []
    at = next((i for i, node in enumerate(nodes) if node[0] == 'plural'), None) if whole else None
    if at is not None:
        # Only the first plural takes in the words around it, as in Tolgee. Doing it for each would double the text
        # every time, and this text comes from outside.
        kind, name, options = nodes[at]
        nodes = [(kind, name, {option: [*nodes[:at], *inner, *nodes[at + 1:]] for option, inner in options.items()})]
    for node in nodes:
        if len(node) == 3:
            kind, name, options = node
            options = {option: said(inner) for option, inner in options.items()}
            if kind == 'plural':
                # Tolgee leaves a plural inside another choice alone, so there an empty form still counts.
                options = {o: inner for o, inner in options.items()
                           if o == 'other' or inner != options['other'] and (inner or at is None)}
            parts = options['other'] if set(options) == {'other'} else [(kind, name, frozenset(options.items()))]
        else:
            parts = [node]
        for part in parts:
            if part[0] == 'text' and out and out[-1][0] == 'text':
                out[-1] = ('text', out[-1][1] + part[1])
            else:
                out.append(part)
    return tuple(out)


def plural_argument(text: str) -> str | None:
    """The argument of the plural Tolgee makes a text into: its first one outside any other choice."""
    return next((node[1] for node in tree(text) or () if node[0] == 'plural'), None)


def tolgee_argument(text: str) -> str | None:
    """The argument of an exported text whose key is a plural in Tolgee: one plural, with no words around it."""
    nodes = tree(text) or ()
    return nodes[0][1] if len(nodes) == 1 and nodes[0][0] == 'plural' else None


# ------------------------------------------------------------------------------------------------ Git against Tolgee

def read_export(source: Path) -> dict[str, str]:
    incoming = json.loads(source.read_text(encoding='utf-8')) if source.is_file() else {}
    if not isinstance(incoming, dict) or not all(isinstance(s, str) for s in incoming.values()):
        raise ValueError(f'{source}: expected a flat JSON catalog of strings')
    return {key: text for key, text in incoming.items() if text}


def problems_with(where: str, key: str, text: str, *rules) -> list[str]:
    """check.py's complaints about one text, without the file and key each starts with."""
    try:
        found = check.translation_problems(where, key, text, *rules)
    except RecursionError:
        return ['nested too deeply to read']
    return [problem.removeprefix(f'{where}: {key}').lstrip(': ') for problem in found]


def compare(root: Path, export: Path, refs: list[str]) -> list[Difference]:
    """Each text Tolgee and Git disagree about, for the keys English has now and the languages we translate to."""
    languages = check.load_languages(root / check.LANGUAGES.relative_to(check.ROOT))
    targets = [tag for tag in configuration(root)['pull']['languages'] if tag != 'en' and tag in languages]
    web = {root / where for where, _ in (check.WEB_DEFAULT, check.WEB_SITE)}
    history = None
    out = []
    for namespace, folder in sorted(catalogs(root).items()):
        english = json.loads((folder / 'en.json').read_text(encoding='utf-8'))
        parsed = {key: check.parse(text) for key, text in english.items()}
        exported = {tag: read_export(export / namespace / f'{tag}.json') for tag in ['en', *targets]}
        out += [Difference('english', check.rel(folder / 'en.json', root), namespace, 'en', key, text,
                           exported['en'].get(key, ''))
                for key, text in english.items() if meaning(text) != meaning(exported['en'].get(key, ''))]
        for tag in targets:
            target = folder / f'{tag}.json'
            where = check.rel(target, root)
            current = json.loads(target.read_text(encoding='utf-8')) if target.exists() else {}
            for key in english:
                ours, theirs = current.get(key, ''), exported[tag].get(key, '')
                if ours == theirs or (ours and theirs and meaning(ours) == meaning(theirs)):
                    continue
                difference = Difference('missing', where, namespace, tag, key, ours, theirs)
                out.append(difference)
                # Tolgee keeps one plural argument for a key. It rewrites a new plural to use that one, and if the key
                # had none it rewrites the key in every language.
                argument = plural_argument(ours)
                kept = {tolgee_argument(texts[key]) for texts in exported.values() if texts.get(key)}
                fits = not argument or kept == {argument}
                unfit = f'its plural counts {argument}, which this key does not in Tolgee'
                if not theirs:
                    if key not in exported['en']:
                        difference.reasons = ['the key has no English in Tolgee']
                    elif not fits:
                        difference.status, difference.reasons = 'held', [unfit]
                    continue
                if history is None:
                    history = published(root, refs)
                earlier = history.get((namespace, tag), {}).get(key, ())
                if any(meaning(text) == meaning(theirs) for text in earlier):
                    difference.status = 'replaced' if ours else 'removed'
                    if not fits:
                        difference.status, difference.reasons = 'held', [unfit]
                    continue
                difference.reasons = problems_with(where, key, theirs, english, parsed, tag, languages,
                                                   folder.parent in web)
                difference.status = 'invalid' if difference.reasons else 'edit'
    return out


def apply(root: Path, differences: list[Difference]) -> None:
    """Write the community's valid edits. Every other text stays as Git has it."""
    updates = {}
    for d in differences:
        if d.status == 'edit':
            updates.setdefault(d.file, {})[d.key] = d.tolgee
    for file, texts in updates.items():
        target = root / file
        current = json.loads(target.read_text(encoding='utf-8')) if target.exists() else {}
        target.write_text(json.dumps(current | texts, ensure_ascii=False, indent=2) + '\n',
                          encoding='utf-8', newline='\n')
        print(f'Updated {file}')


def stage(root: Path, differences: list[Difference], folder: Path) -> None:
    """Files with only the texts to push, and a CLI config that names only those files.

    `fill` has Git's texts for what is empty in Tolgee, `replace` those for its older Git texts. `restore` has what
    Tolgee holds for the same keys as `replace` now, to go back with.
    """
    for name, status, side in (('fill', 'missing', 'git'), ('replace', 'replaced', 'git'),
                               ('restore', 'replaced', 'tolgee')):
        texts = {}
        for d in differences:
            if d.status == status and not d.reasons:
                texts.setdefault((d.language, d.namespace), {})[d.key] = getattr(d, side)
        write_import(configuration(root), texts, folder / name)


def write_import(config: dict, texts: dict[tuple[str, str], dict[str, str]], folder: Path) -> Path:
    """[texts], by language and namespace, as files with the CLI config that pushes them and nothing else."""
    files = []
    for (tag, namespace), catalog in sorted(texts.items()):
        path = f'{namespace}/{tag}.json'
        write_json(folder / path, catalog)
        files.append({'path': path, 'language': tag, 'namespace': namespace})
    # Its own config: the CLI adds the repository's push.files to any --files-template, so pushing with that one
    # would send every shard's whole catalog along.
    write_json(folder / 'tolgeerc.json', {
        'projectId': config['projectId'], 'format': config['format'],
        'push': {'files': files, 'languages': sorted({tag for tag, _ in texts}), 'forceMode': 'OVERRIDE',
                 'overrideMode': config['push']['overrideMode'], 'overrideKeyDescriptions': False,
                 'removeOtherKeys': False}})
    return folder / 'tolgeerc.json'


def write_json(path: Path, content) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(content, ensure_ascii=False, indent=2) + '\n', encoding='utf-8', newline='\n')


# ------------------------------------------------------------------------------------------------ telling people

def log(text: str) -> None:
    """Print [text] on one line that is never a command to the Actions runner, which reads them from the log: `##[`
    anywhere, or `::` at the start, so each line has to begin with a word of ours."""
    print(''.join(c if c.isprintable() else ' ' for c in text).replace('##[', '# #['), flush=True)


def cell(text: str) -> str:
    """[text] in a Markdown table, with nothing in it read as Markdown or HTML."""
    short = text if len(text) <= 300 else text[:299] + '…'
    return ''.join(c if c.isalnum() or c == ' ' else f'&#{ord(c)};' if c.isprintable() else ' ' for c in short)


def print_differences(differences: list[Difference]) -> None:
    for status, title in STATUSES.items():
        found = [d for d in differences if d.status == status]
        print(f'{title}: {len(found)}')
        for d in found:
            log(f'  {d.language} {d.key} in {d.file}' + (f': {"; ".join(d.reasons)}' if d.reasons else ''))


def summary(differences: list[Difference]) -> str:
    counts = Counter((d.language, d.status) for d in differences)
    lines = ['### Git and Tolgee', '', '| Language | ' + ' | '.join(STATUSES.values()) + ' |',
             '|---|' + '---:|' * len(STATUSES)]
    for tag in sorted({d.language for d in differences}):
        lines.append(f'| {cell(tag)} | ' + ' | '.join(str(counts[tag, status]) for status in STATUSES) + ' |')
    for status, title, advice in (
            ('invalid', STATUSES['invalid'], 'Git keeps its own text for these. Correct them in Tolgee.'),
            ('held', STATUSES['held'], 'Their plural differs from the one Tolgee keeps for the key, so pushing them '
                                       'could change other texts. Type them in Tolgee.')):
        lines += table(title, advice, [(d.file, d.key, d.language, '; '.join(d.reasons))
                                       for d in differences if d.status == status])
    lines += table('Empty in Tolgee, and not to fill in', 'Pushing these would add a key without its English.',
                   [(d.file, d.key, d.language, '; '.join(d.reasons))
                    for d in differences if d.status == 'missing' and d.reasons])
    return '\n'.join(lines) + '\n\n'


def table(title: str, advice: str, rows: list[tuple]) -> list[str]:
    if not rows:
        return []
    lines = ['', f'#### {title}', '', advice, '', '| File | Key | Language | Reason |', '|---|---|---|---|']
    lines += ['| ' + ' | '.join(cell(part) for part in row) + ' |' for row in rows[:SUMMARY_ROWS]]
    if len(rows) > SUMMARY_ROWS:
        lines += ['', f'And {len(rows) - SUMMARY_ROWS} more, in the log.']
    return lines


def summarize(text: str) -> None:
    if os.environ.get('GITHUB_STEP_SUMMARY'):
        with open(os.environ['GITHUB_STEP_SUMMARY'], 'a', encoding='utf-8') as out:
            out.write(text)


# ------------------------------------------------------------------------------------------------ the Tolgee CLI

def attempt(*args: str) -> str:
    """Run the CLI once: `done`, `refused` (done, but Tolgee kept some protected texts), `busy` or `failed`."""
    done = subprocess.run(['tolgee', *args], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, encoding='utf-8',
                          errors='replace')
    for line in done.stdout.splitlines():
        log(f'tolgee: {line}')
    if done.returncode == 0:
        return 'refused' if REFUSED in done.stdout else 'done'
    return 'busy' if re.search(r'\bstatus: 5\d\d\b', done.stdout) else 'failed'


def patiently(action: Callable[[], str]) -> str:
    """Do [action], and again after a pause while Tolgee answers with a server error. Each push is one transaction."""
    for pause in PAUSES:
        state = action()
        if state != 'busy':
            return state
        print(f'Tolgee had a server error. Trying again in {pause} seconds.', flush=True)
        time.sleep(pause)
    return action()


def run_cli(*args: str) -> str:
    return patiently(functools.partial(attempt, *args))


def send(staged: Path, export: Path, name: str) -> list[str]:
    """Push the texts compare staged as [name] from [export], one import per language, so a failure costs only that one.
    Returns what went wrong.

    An import that skips a text is no error to Tolgee or its CLI. It says nothing when it keeps an empty one, and only
    prints the protected ones. So look at the result.
    """
    config = json.loads((staged / name / 'tolgeerc.json').read_text(encoding='utf-8'))
    after = {(f['language'], f['namespace']): read_export(staged / name / f['path']) for f in config['push']['files']}
    # Every file of these languages, not only the staged ones: a namespace that was empty can't show a cut-off download.
    before = {(file.stem, file.parent.name): read_export(file) for file in export.glob('*/*.json')
              if file.stem in config['push']['languages']}
    failed, pushed, left = [], [], {}
    for tag in config['push']['languages']:
        found = {}
        if patiently(functools.partial(replace, config, tag, before, after, found)) in ('done', 'refused'):
            pushed.append(tag)
        else:
            failed.append(tag)
        left |= found
    kept, landed = [], 0
    if pushed:
        with tempfile.TemporaryDirectory() as now:
            state = run_cli('pull', '--path', now, '--languages', *pushed)
            for tag in pushed if state == 'done' else ():
                held = download(tag, Path(now), before, after)
                if held is None:
                    state = 'failed'
                    continue
                for where, texts in after.items():
                    for key, text in texts.items() if where[0] == tag else ():
                        if (*where, key) in left:
                            continue
                        if meaning(held[where].get(key, '')) == meaning(text):
                            landed += 1
                        else:
                            kept.append((*where, key))
            if state != 'done':
                failed.append('the check of the result')
    print(f"Now Git's text in Tolgee: {landed}")
    for title, advice, found in (
            ('Edited in Tolgee during this run', 'These were left alone. The next push looks at them again.',
             [where for where, why in left.items() if why == 'edited']),
            ('Deleted or missing in Tolgee', 'Tolgee had these when the run started. They were left alone.',
             [where for where, why in left.items() if why == 'missing']),
            ("Still not Git's text in Tolgee", 'The push of these had no effect. Tolgee may protect them, or someone '
                                               'edited or deleted them right after it. Look at them there.', kept)):
        rows = sorted((f'{namespace}/{tag}.json', key, tag, '') for tag, namespace, key in found)
        print(f'{title}: {len(rows)}')
        for file, key, tag, _ in rows:
            log(f'  {tag} {key} in {file}')
        summarize('\n'.join([*table(title, advice, rows), '', '']))
    return failed + ([f"texts that still aren't Git's after the push: {len(kept)}"] if kept else [])


def download(tag: str, folder: Path, before: dict, after: dict) -> dict[tuple[str, str], dict[str, str]] | None:
    """One language's files in [folder], or None if the download, though it succeeded, lacks a file or most of one that
    Tolgee had when the run started."""
    now = {where: read_export(folder / where[1] / f'{tag}.json') for where in before.keys() | after.keys()
           if where[0] == tag}
    whole = True
    for where, held in sorted(now.items()):
        had = before.get(where, {})
        gone = len(had.keys() - held.keys())
        if gone * 2 > len(had):
            whole = False
            log(f'Incomplete download: {where[1]}/{tag}.json lacks {gone} of the {len(had)} texts it had.')
    return now if whole else None


def replace(config: dict, tag: str, before: dict, after: dict, left: dict) -> str:
    """Push one language's staged texts, but only where Tolgee still has what [before] has: the same text, or none.
    [left] gets the others, and why.

    Each new try after a server error looks again, so an edit is only lost if it comes between this export and import.
    A try that can't look keeps what an earlier one found.
    """
    with tempfile.TemporaryDirectory() as folder:
        state = attempt('pull', '--path', str(Path(folder, 'now')), '--languages', tag)
        if state != 'done':
            return state
        now = download(tag, Path(folder, 'now'), before, after)
        if now is None:
            return 'failed'
        left.clear()
        texts = {}
        for where, held in now.items():
            for key, text in after.get(where, {}).items():
                if held.get(key) == before.get(where, {}).get(key):
                    texts.setdefault(where, {})[key] = text
                elif key not in held:
                    left[*where, key] = 'missing'
                elif meaning(held[key]) != meaning(text):
                    left[*where, key] = 'edited'
        if not texts:
            return 'done'
        return attempt('--config', str(write_import(config, texts, Path(folder, 'import'))), 'push', '--languages', tag)


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest='command', required=True)
    commands.add_parser('export').add_argument('folder', type=Path)
    comparing = commands.add_parser('compare')
    comparing.add_argument('folder', type=Path, help='what tolgee.py export downloaded')
    comparing.add_argument('--history', action='append', default=[], metavar='REF',
                           help="another history that was published to Tolgee, beside this branch's")
    comparing.add_argument('--report', type=Path, help='write every difference, with both texts, to this JSON file')
    comparing.add_argument('--apply', action='store_true')
    comparing.add_argument('--stage', type=Path)
    commands.add_parser('publish')
    for name in ('fill', 'overwrite'):
        sending = commands.add_parser(name)
        sending.add_argument('folder', type=Path, help='what compare --stage wrote')
        sending.add_argument('export', type=Path, help='the export it compared')
    options = parser.parse_args(argv)

    if options.command == 'compare':
        differences = compare(check.ROOT, options.folder, ['HEAD', *options.history])
        print_differences(differences)
        summarize(summary(differences))
        if options.report:
            write_json(options.report, [asdict(d) for d in differences])
        if options.stage:
            stage(check.ROOT, differences, options.stage)
            by_hand = sum(d.status in ('held', 'missing') and bool(d.reasons) for d in differences)
            if by_hand and os.environ.get('GITHUB_ACTIONS'):
                print(f'::warning::{by_hand} Git texts cannot be pushed to Tolgee. The log and the summary name them.')
        if options.apply:
            apply(check.ROOT, differences)
        return 0
    refused = False
    if options.command == 'export':
        # English too: it shows which keys Tolgee keeps as plurals, and makes the download a full way back.
        languages = ['en', *configuration(check.ROOT)['pull']['languages']]
        state = run_cli('pull', '--path', str(options.folder), '--languages', *languages)
        failed = [] if state == 'done' else ['the export']
    elif options.command == 'publish':
        state = run_cli('push')
        failed, refused = [] if state in ('done', 'refused') else ['en'], state == 'refused'
    else:
        failed = send(options.folder, options.export, 'fill' if options.command == 'fill' else 'replace')
    if refused:
        print('Not published: some English texts that Tolgee protects. The CLI names them above.', file=sys.stderr)
    if failed:
        print(f'Failed: {", ".join(failed)}', file=sys.stderr)
    return 1 if failed else ONLY_REFUSED if refused else 0


if __name__ == '__main__':
    sys.exit(main())

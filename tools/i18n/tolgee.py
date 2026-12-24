#!/usr/bin/env python3
"""Apply a staged Tolgee export to the flat catalogs. Run check.py --update-loaders afterwards."""
import argparse
import json
import subprocess
from pathlib import Path

import check


def catalogs(root: Path) -> dict[str, Path]:
    """Only local English catalogs decide what a namespace can write."""
    found = {}

    def register(namespace: str, folder: Path) -> None:
        if namespace in found:
            raise ValueError(f'Duplicate Tolgee namespace {namespace}: {folder} and {found[namespace]}')
        found[namespace] = folder

    push = json.loads((root / '.tolgeerc.json').read_text(encoding='utf-8'))['push']
    for template in push['filesTemplate']:
        for source in root.glob(template.format(namespace='*', languageTag='en')):
            register(source.parent.name, source.parent)
    # The official shards all call their catalog folder "words". Use the same explicit names as the CLI.
    for entry in push.get('files', []):
        source = root / entry['path']
        if entry['language'] == 'en' and source.is_file():
            register(entry['namespace'], source.parent)
    return found


def earlier_versions(root: Path, catalog: Path) -> list[dict[str, str]]:
    """Every committed version of a catalog."""
    path = catalog.relative_to(root).as_posix()

    def git(*args: str) -> str:
        return subprocess.run(['git', *args], cwd=root, check=True, capture_output=True, encoding='utf-8').stdout

    commits = git('log', '--diff-filter=AM', '--format=%H', '--', path).split()
    return [json.loads(git('show', f'{commit}:./{path}')) for commit in commits]


def apply_export(root: Path, export: Path) -> None:
    languages = check.load_languages(root / check.LANGUAGES.relative_to(check.ROOT))
    for namespace, folder in catalogs(root).items():
        english = json.loads((folder / 'en.json').read_text(encoding='utf-8'))
        for tag in sorted(languages.keys() - {'en'}):
            source = export / namespace / f'{tag}.json'
            if not source.is_file():
                continue
            incoming = json.loads(source.read_text(encoding='utf-8'))
            if not isinstance(incoming, dict) or not all(isinstance(s, str) for s in incoming.values()):
                raise ValueError(f'{source}: expected a flat JSON catalog of strings')
            target = folder / source.name
            current = json.loads(target.read_text(encoding='utf-8')) if target.exists() else {}
            # A pull can be partial. Keep local drafts and skip keys retired from this branch.
            updates = {key: incoming[key] for key in english if incoming.get(key)}
            # Publishing never replaces a translation Tolgee has, so after a fix in Git it still holds the old
            # text. Text Git has already replaced isn't a community edit: don't bring it back.
            changed = [key for key in updates if current.get(key) and updates[key] != current[key]]
            versions = earlier_versions(root, target) if changed else []
            for key in changed:
                if any(version.get(key) == updates[key] for version in versions):
                    del updates[key]
                    print(f'Kept {key} in {target.relative_to(root)}: Tolgee has text Git already replaced')
            merged = current | updates
            if merged != current:
                target.write_text(json.dumps(merged, ensure_ascii=False, indent=2) + '\n',
                                  encoding='utf-8', newline='\n')
                print(f'Updated {target.relative_to(root)}')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('export', type=Path, help='directory passed to tolgee pull --path')
    apply_export(check.ROOT, parser.parse_args().export)

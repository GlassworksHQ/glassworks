#!/usr/bin/env python3
"""Apply a staged Tolgee export to the flat catalogs. Run check.py --update-loaders afterwards."""
import argparse
import json
from pathlib import Path

import check


def catalogs(root: Path) -> dict[str, Path]:
    """Only local English catalogs decide what a namespace can write."""
    found = {}
    config = json.loads((root / '.tolgeerc.json').read_text(encoding='utf-8'))
    for template in config['push']['filesTemplate']:
        for source in root.glob(template.format(namespace='*', languageTag='en')):
            folder = source.parent
            if folder.name in found:
                raise ValueError(f'Duplicate Tolgee namespace: {folder} and {found[folder.name]}')
            found[folder.name] = folder
    return found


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
            merged = current | updates
            if merged != current:
                target.write_text(json.dumps(merged, ensure_ascii=False, indent=2) + '\n',
                                  encoding='utf-8', newline='\n')
                print(f'Updated {target.relative_to(root)}')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('export', type=Path, help='directory passed to tolgee pull --path')
    apply_export(check.ROOT, parser.parse_args().export)

#!/usr/bin/env python3
"""Turn the glossary tables into one CSV for Tolgee's organization glossary import."""
import argparse
import csv
from pathlib import Path


def glossary(folder: Path, output) -> None:
    files = sorted(folder.glob('*.md'))
    terms = {}
    for path in files:
        for line in path.read_text(encoding='utf-8').splitlines():
            if not line.startswith('|') or line.startswith(('| English |', '|---')):
                continue
            english, translation, note = (cell.strip() for cell in line.strip('|').split('|'))
            row = terms.setdefault(english, {})
            row[path.stem] = translation
            if note:
                row.setdefault('notes', []).append(f'{path.stem}: {note}')

    writer = csv.writer(output)
    writer.writerow(['term', 'description', 'translatable', 'casesensitive', 'abbreviation', 'forbidden',
                     *(path.stem for path in files)])
    for english, row in terms.items():
        writer.writerow([english, ' / '.join(row.get('notes', [])), 'true', 'false', 'false', 'false',
                         *(row.get(path.stem, '') for path in files)])


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('csv', type=Path, help='output file to review before importing')
    with parser.parse_args().csv.open('w', encoding='utf-8', newline='') as output:
        glossary(Path(__file__).with_name('glossary'), output)

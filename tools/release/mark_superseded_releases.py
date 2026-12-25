#!/usr/bin/env python3
"""Prepend a Kiln redirect banner to older GitHub releases of every stable line or frame just published.

Runs in the Release workflow's publish job after publish.sh succeeds and the tag key is removed:

  python3 tools/release/mark_superseded_releases.py <plan.json> --repo <owner/repo> [--dry-run]

Only stable published items (`status == "due"`, not `prerelease`) mark older releases; a beta pre-release leaves
existing stable releases untouched. For each stable item, every published (non-draft) release whose tag matches
`appversion.tag_pattern(item["check"])` and whose SemVer is strictly lower than `item["version"]` gets a one-line
GitHub `[!IMPORTANT]` callout pointing newcomers to Kiln and the Releases page. Releases that already begin with
the marker or a `[!IMPORTANT]` callout are skipped, so reruns and subsequent releases only touch newly superseded
tags. A failure on one release emits a `::warning::` and continues rather than failing an already-published release.
"""
import argparse
import json
import pathlib
import subprocess
import sys
import tempfile

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import appversion  # noqa: E402

MARKER_START = '<!-- glassworks:superseded -->'
MARKER_END = '<!-- /glassworks:superseded -->'


def make_banner(repo):
    return (
        f'{MARKER_START}\n'
        '> [!IMPORTANT]\n'
        '> **Older release.** Install the current version directly in your browser with '
        f'[Kiln](https://kiln.glassworks.dev) (recommended), or see the '
        f'[Releases page](https://github.com/{repo}/releases) for the latest build.\n'
        f'{MARKER_END}\n\n'
    )


def already_marked(body):
    head = (body or '').lstrip()
    return head.startswith(MARKER_START) or head.startswith('> [!IMPORTANT]')


def superseded_tags(plan, existing_tags):
    """Return sorted unique tags strictly older than a stable due item in the same release line."""
    targets = set()
    for item in plan.get('items') or []:
        if item.get('status') != 'due' or item.get('prerelease'):
            continue
        check = item.get('check')
        version = item.get('version')
        if not check or not version:
            continue
        try:
            pat = appversion.tag_pattern(check)
            new_key = appversion.key(version)
        except ValueError as e:
            print(f'::warning::skipping {item.get("tag", check)}: {e}', file=sys.stderr)
            continue
        for tag in existing_tags:
            m = pat.match(tag.strip())
            if not m:
                continue
            try:
                if appversion.key(m.group(2)) < new_key:
                    targets.add(tag.strip())
            except ValueError:
                continue
    return sorted(targets)


def list_published_tags(repo):
    r = subprocess.run(
        ['gh', 'release', 'list', '--repo', repo, '--limit', '1000', '--exclude-drafts',
         '--json', 'tagName', '--jq', '.[].tagName'],
        capture_output=True, text=True, check=True,
    )
    return [line.strip() for line in r.stdout.splitlines() if line.strip()]


def mark_release(repo, tag, banner, dry_run=False):
    view = subprocess.run(
        ['gh', 'release', 'view', tag, '-R', repo, '--json', 'body', '--jq', '.body'],
        capture_output=True, text=True, check=True,
    )
    body = view.stdout
    if already_marked(body):
        print(f'{tag}: already marked')
        return 'skipped'
    if dry_run:
        print(f'{tag}: would add superseded banner')
        return 'would-mark'
    with tempfile.NamedTemporaryFile('w', encoding='utf-8', delete=False) as tf:
        tf.write(banner + body)
        notes_path = pathlib.Path(tf.name)
    try:
        subprocess.run(
            ['gh', 'release', 'edit', tag, '-R', repo, '--notes-file', str(notes_path)],
            capture_output=True, text=True, check=True,
        )
    finally:
        notes_path.unlink(missing_ok=True)
    print(f'{tag}: marked superseded')
    return 'marked'


def main(argv):
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('plan', type=pathlib.Path, help='plan.json written by tools/release/plan.py')
    ap.add_argument('--repo', required=True, help='owner/repo')
    ap.add_argument('--dry-run', action='store_true', help='report which releases would be updated without editing')
    args = ap.parse_args(argv)

    plan = json.loads(args.plan.read_text(encoding='utf-8'))
    try:
        tags = list_published_tags(args.repo)
    except subprocess.CalledProcessError as e:
        print(f'::warning::could not list releases for {args.repo}: {e.stderr.strip() or e}', file=sys.stderr)
        return 0

    targets = superseded_tags(plan, tags)
    if not targets:
        print('no older releases to mark')
        return 0

    banner = make_banner(args.repo)
    marked = skipped = warned = 0
    for tag in targets:
        try:
            status = mark_release(args.repo, tag, banner, dry_run=args.dry_run)
            if status in ('marked', 'would-mark'):
                marked += 1
            else:
                skipped += 1
        except subprocess.CalledProcessError as e:
            warned += 1
            print(f'::warning::could not update {tag}: {e.stderr.strip() or e}', file=sys.stderr)

    print(f'superseded banner summary: marked={marked} skipped={skipped} warned={warned}')
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))

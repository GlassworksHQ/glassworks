#!/usr/bin/env python3
"""Collect, sanitize, and summarize HotSpot JVM crash files after a failed CI test job (#5708).

Finds hs_err_pid*.log and replay_pid*.log under the workspace (each Gradle Test task runs with its
module directory as working directory) and HotSpot's /tmp fallback. Strips the "Environment Variables:"
section before printing the first ~40 lines of each crash file to stdout and staging the sanitized
copies in --out for actions/upload-artifact, so CI tokens can never reach the job log or the artifact.
Also prints the last test class started recorded by TestHangWatch (build.gradle.kts, #4577).

Never exits non-zero on missing files or read errors so a failure-handler step never hides or alters
the job's failure status.
"""
import argparse
import fnmatch
import os
import re
import shutil
import sys
from pathlib import Path

CRASH_PATTERNS = ('hs_err_pid*.log', 'replay_pid*.log')
PRUNE_DIRS = {'.git', '.gradle', 'build', 'src', 'node_modules', '.next', '.vercel'}

ENV_SECTION_START = re.compile(r'^\s*Environment Variables:\s*$')
# Recognized HotSpot sections that follow "Environment Variables:" in vmError.cpp.
# Stopping only on a known section header (never on a blank line) prevents multiline env values
# from breaking out of the strip block, and fails closed to EOF if the file is truncated.
ENV_SECTION_END = re.compile(
    r'^(?:'
    r'-{10,}\s+[A-Z](?: [A-Z])+\s+-{10,}\s*$'
    r'|Active Locale:\s*$'
    r'|Signal Handlers:\s*$'
    r'|Periodic native trim:\s*$'
    r'|OS:\s*$'
    r'|CPU:'
    r'|Memory:'
    r'|vm_info:'
    r'|END\.\s*$'
    r')'
)


def strip_environment_variables(text: str) -> str:
    """Remove every 'Environment Variables:' section from a HotSpot crash log."""
    out: list[str] = []
    stripping = False
    for line in text.splitlines():
        if not stripping:
            if ENV_SECTION_START.match(line):
                out.append('Environment Variables:')
                out.append('[stripped]')
                out.append('')
                stripping = True
            else:
                out.append(line)
        else:
            if ENV_SECTION_END.match(line):
                stripping = False
                out.append(line)
    return '\n'.join(out) + ('\n' if text.endswith(('\n', '\r')) else '')


def is_crash_filename(name: str) -> bool:
    return any(fnmatch.fnmatch(name, pat) for pat in CRASH_PATTERNS)


def find_crash_files(workspace: Path, tmp_dir: Path | None, out_dir: Path | None = None) -> list[tuple[str, Path]]:
    """Return sorted (relative_stage_path, source_path) pairs for crash and replay files."""
    found: list[tuple[str, Path]] = []
    ws_resolved = workspace.resolve()
    out_resolved = out_dir.resolve() if out_dir is not None else None

    if workspace.is_dir():
        for root, dirs, files in os.walk(workspace, followlinks=False):
            root_path = Path(root)
            kept_dirs = []
            for d in sorted(dirs):
                if d in PRUNE_DIRS:
                    continue
                child = root_path / d
                if child.is_symlink():
                    continue
                if out_resolved is not None and child.resolve() == out_resolved:
                    continue
                kept_dirs.append(d)
            dirs[:] = kept_dirs
            for name in sorted(files):
                if not is_crash_filename(name):
                    continue
                src = root_path / name
                if src.is_symlink() or not src.is_file():
                    continue
                rel = src.resolve().relative_to(ws_resolved).as_posix()
                found.append((rel, src))

    if tmp_dir is not None and tmp_dir.is_dir():
        tmp_resolved = tmp_dir.resolve()
        if tmp_resolved != ws_resolved:
            try:
                entries = sorted(tmp_dir.iterdir(), key=lambda p: p.name)
            except OSError:
                entries = []
            for src in entries:
                if not is_crash_filename(src.name):
                    continue
                if src.is_symlink() or not src.is_file():
                    continue
                found.append((f'tmp/{src.name}', src))

    return found


def find_last_started_classes(workspace: Path) -> list[str]:
    """Read last-test-class records written on failure by TestHangWatch (build.gradle.kts)."""
    lines: list[str] = []
    if not workspace.is_dir():
        return lines
    for root, dirs, _ in os.walk(workspace, followlinks=False):
        root_path = Path(root)
        dirs[:] = [d for d in sorted(dirs) if d not in PRUNE_DIRS and not (root_path / d).is_symlink()]
        watch_dir = root_path / 'build' / 'test-hang-watch'
        if watch_dir.is_symlink() or not watch_dir.is_dir():
            continue
        for src in sorted(watch_dir.iterdir(), key=lambda p: p.name):
            if not src.name.endswith('-last-class.txt'):
                continue
            if src.is_symlink() or not src.is_file():
                continue
            try:
                for line in src.read_text(encoding='utf-8', errors='replace').splitlines():
                    text = line.strip()
                    if text:
                        lines.append(text)
            except OSError:
                continue
    return lines


def collect(workspace: Path, out_dir: Path, tmp_dir: Path | None = Path('/tmp'), head_lines: int = 40) -> list[Path]:
    """Print last test class started and head of each sanitized crash file; stage sanitized copies in out_dir."""
    last_started = find_last_started_classes(workspace)
    if last_started:
        print('=== Last test class started ===')
        for entry in last_started:
            print(entry)

    if out_dir.exists():
        shutil.rmtree(out_dir, ignore_errors=True)

    crash_files = find_crash_files(workspace, tmp_dir, out_dir=out_dir)
    if not crash_files:
        print('No JVM crash files (hs_err_pid*.log / replay_pid*.log) found.')
        return []

    staged: list[Path] = []
    for rel, src in crash_files:
        try:
            raw = src.read_text(encoding='utf-8', errors='replace')
        except OSError as exc:
            print(f'Warning: could not read {rel}: {exc}')
            continue
        sanitized = strip_environment_variables(raw)
        dest = out_dir / rel
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_text(sanitized, encoding='utf-8')
        staged.append(dest)

        if fnmatch.fnmatch(src.name, 'hs_err_pid*.log'):
            lines = sanitized.splitlines()
            shown = lines[:head_lines]
            print(f'=== {rel} (first {len(shown)} of {len(lines)} lines) ===')
            for line in shown:
                print(line)
        else:
            print(f'=== {rel} (JIT replay file staged for upload) ===')

    return staged


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument('--workspace', default='.', help='Repository workspace root to search')
    parser.add_argument('--tmp', default='/tmp', help='Fallback temp directory (empty to disable)')
    parser.add_argument('--out', required=True, help='Staging directory for sanitized crash files')
    parser.add_argument('--head-lines', type=int, default=40, help='Leading lines of each hs_err log to print')
    parser.add_argument('--github-output', default='', help='Path to $GITHUB_OUTPUT to write has_files=true|false')
    args = parser.parse_args(argv)

    tmp_dir = Path(args.tmp) if args.tmp else None
    staged = collect(Path(args.workspace), Path(args.out), tmp_dir=tmp_dir, head_lines=args.head_lines)

    if args.github_output:
        try:
            with open(args.github_output, 'a', encoding='utf-8') as f:
                f.write(f"has_files={'true' if staged else 'false'}\n")
        except OSError as exc:
            print(f'Warning: could not write GITHUB_OUTPUT: {exc}')

    return 0


if __name__ == '__main__':
    sys.exit(main())

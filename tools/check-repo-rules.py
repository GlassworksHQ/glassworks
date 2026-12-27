#!/usr/bin/env python3
"""Check mechanically enforceable repository rules (read-only).

Usage: python3 tools/check-repo-rules.py [--changed-since REV]
For local iteration, --changed-since checks tracked changes from REV through the working tree.
Research indexes and user-facing guides are always checked. Omit the flag for the full CI check.
Checks invariants converted from unstructured agent prose into executable CI gates:
  1. No vendor firmware or binary blobs tracked in git (outside the small open-source allowlist).
  2. No bashisms ([[, declare, local -a, function foo, source) or POSIX bracket classes ([[:space:]]) in on-device mksh root/agent scripts.
  3. Brand SVGs in Markdown are paired (-on-dark.svg and -on-light.svg) and no shields.io status/license badges.
  4. Research notes under docs/research/ and frames/<id>/research/ are indexed in their README.
  5. User-facing docs stay free of bare PR numbers (#123) and dated lab timestamps (measured YYYY-MM-DD).
  6. Kotlin tests locate source-tree files via RepoFiles rather than hardcoded relative or S1 paths.
  7. Kiln's Next.js API routes do not stream large binary files (downloads go through Refract).
  8. Agent instruction files stay within byte budgets and CLAUDE.md files stay symlinks to AGENTS.md.
  9. Glassworks Core's source files (core/, pane-api/, engines/, panes/) start with the MPL-2.0 header, or say they are ported from an MIT project.

Exits 1 and lists each violation. Changes nothing.
"""
import argparse
import os
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

FORBIDDEN_BIN_EXTS = {
    '.img', '.elf', '.apk', '.so', '.odex', '.vdex', '.oat',
    '.mbn', '.fex', '.gbl', '.ota', '.fw',
}
# Self-built MIT/open-source binaries intentionally checked in for the Mirror overlay & probe.
ALLOWED_BINARIES = {
    'frames/lululemon-mirror/overlay/GlassworksFramework.apk',
    'frames/lululemon-mirror/overlay/GlassworksSettings.apk',
    'tools/mirror/stock-probe-app/prebuilt/libfiemap.so',
    'tools/mirror/stock-probe-app/prebuilt/stock-probe.apk',
}

# User-facing guide pages (must stay free of internal PR refs and lab dates).
USER_DOCS = (
    'docs/getting-started.md',
    'docs/manage.md',
    'docs/voice-and-timers.md',
    'docs/sendspin.md',
    'docs/airplay.md',
    'docs/notifications.md',
    'docs/video.md',
    'docs/esphome.md',
    'docs/updates.md',
    'docs/blueprints.md',
    'docs/clarity.md',
    'docs/principles.md',
    'docs/vitro.md',
)

# Existing Kotlin tests that intentionally mention specific S1 paths (either testing RepoFiles itself or fixed manifests/shims).
ALLOWED_HARDCODED_TEST_PATHS = {
    'core/src/test/java/dev/glassworks/OldPackageGuardTest.kt',
    'frames/aqara-s1-plus/android/src/test/java/dev/glassworks/s1/OrientationTest.kt',
    'frames/aqara-s1-plus/android/src/test/java/dev/glassworks/testing/RepoFilesTest.kt',
}

# Host-side build/packaging scripts in tools/{root,radio} that intentionally run in bash on the host, not mksh on-device.
HOST_SCRIPT_MARKERS = ('test', 'build-', 'bundle', 'patch-', 'bootwriter-files')

BASHISM_RE = re.compile(r'(^|[;&|\s])(\[\[|declare\s|local\s+-[aA]|function\s+[A-Za-z_]\w*\s*\(?|source\s+)')
MKSH_BRACKET_CLASS_RE = re.compile(r'\[\[:[a-z]+:\]\]')
ROOT_AGENTS_MAX_BYTES = 3500
AREA_AGENTS_MAX_BYTES = 2500
BRAND_DARK_RE = re.compile(r'brand/([A-Za-z0-9._-]+)-on-dark\.svg')
BRAND_LIGHT_RE = re.compile(r'brand/([A-Za-z0-9._-]+)-on-light\.svg')
SHIELDS_IMG_RE = re.compile(r'img\.shields\.io', re.I)
PR_REF_RE = re.compile(r'(?<![A-Za-z0-9/])#\d{2,5}\b')
LAB_DATE_RE = re.compile(r'\bmeasured\s+\d{4}-\d{2}-\d{2}\b', re.I)
HARDCODED_TEST_PATH_RE = re.compile(
    r'(?:File|Path\.of|Paths\.get)\s*\([^)]*"(?:\.\./\.\./|frames/aqara-s1-plus/android/src/main)'
    r'|"frames/aqara-s1-plus/android/src/main'
)
KILN_BINARY_PROXY_RE = re.compile(r'application/(?:vnd\.android\.package-archive|octet-stream|zip)', re.I)


class GitError(RuntimeError):
    """Git couldn't list the files to check."""


def git(root: Path, *args: str) -> bytes:
    try:
        return subprocess.check_output(['git', *args], cwd=root, stderr=subprocess.PIPE)
    except subprocess.CalledProcessError as error:
        raise GitError(os.fsdecode(error.stderr).strip()) from error


def tracked_files(root: Path) -> list[str]:
    return [os.fsdecode(path) for path in git(root, 'ls-files', '-z').split(b'\0') if path]


def check_no_vendor_binaries(files: list[str]) -> list[str]:
    bad = []
    for f in files:
        if Path(f).suffix.lower() in FORBIDDEN_BIN_EXTS and f not in ALLOWED_BINARIES:
            bad.append(f'binaries: tracked firmware/binary file not in allowlist: {f}')
    return bad


def check_mksh_scripts(root: Path, files: list[str]) -> list[str]:
    bad = []
    for f in files:
        if not f.endswith('.sh'):
            continue
        in_scope = (
            f.startswith('frame-agent/')
            or re.match(r'^frames/[^/]+/tools/(root|radio)/[^/]+\.sh$', f)
        )
        if not in_scope or any(m in Path(f).name for m in HOST_SCRIPT_MARKERS):
            continue
        p = root / f
        if not p.is_file():
            continue
        lines = p.read_text(encoding='utf-8', errors='ignore').splitlines()
        if not lines or 'bash' in lines[0]:
            continue
        for i, raw in enumerate(lines, 1):
            code = re.sub(r'(^|\s)#.*$', '', raw).strip()
            if not code:
                continue
            if BASHISM_RE.search(code):
                bad.append(f'mksh: {f}:{i}: bashism in on-device script: {code[:100]}')
            if MKSH_BRACKET_CLASS_RE.search(code):
                bad.append(f'mksh: {f}:{i}: POSIX bracket class (not portable across mksh builds): {code[:100]}')
    return bad


def check_brand_markdown(root: Path, files: list[str]) -> list[str]:
    bad = []
    for f in files:
        if not f.endswith('.md'):
            continue
        p = root / f
        if not p.is_file():
            continue
        text = p.read_text(encoding='utf-8', errors='ignore')
        darks = set(BRAND_DARK_RE.findall(text))
        lights = set(BRAND_LIGHT_RE.findall(text))
        for missing in sorted(darks - lights):
            bad.append(f'brand: {f}: banner/badge {missing}-on-dark.svg missing -on-light.svg pair')
        for missing in sorted(lights - darks):
            bad.append(f'brand: {f}: banner/badge {missing}-on-light.svg missing -on-dark.svg pair')
        if f != 'docs/branding.md':
            for i, line in enumerate(text.splitlines(), 1):
                if SHIELDS_IMG_RE.search(line):
                    bad.append(f'brand: {f}:{i}: use Glassworks brand badges instead of shields.io')
    return bad


def check_research_indexes(root: Path) -> list[str]:
    bad = []
    docs_res = root / 'docs/research'
    docs_readme = (docs_res / 'README.md').read_text(encoding='utf-8') if (docs_res / 'README.md').is_file() else ''
    for note in sorted(docs_res.glob('*.md')):
        if note.name in ('README.md', 'TEMPLATE.md'):
            continue
        if note.name not in docs_readme:
            bad.append(f'research-index: docs/research/{note.name} is not listed in docs/research/README.md')

    frames_dir = root / 'frames'
    if frames_dir.is_dir():
        for frame in sorted(frames_dir.iterdir()):
            rdir = frame / 'research'
            readme = frame / 'README.md'
            if rdir.is_dir() and readme.is_file():
                text = readme.read_text(encoding='utf-8')
                for note in sorted(rdir.glob('*.md')):
                    if note.name == 'README.md':
                        continue
                    if note.name not in text:
                        bad.append(f'research-index: frames/{frame.name}/research/{note.name} is not listed in frames/{frame.name}/README.md')
    return bad


def check_user_docs_voice(root: Path) -> list[str]:
    bad = []
    for rel in USER_DOCS:
        p = root / rel
        if not p.is_file():
            continue
        in_fence = False
        for i, line in enumerate(p.read_text(encoding='utf-8').splitlines(), 1):
            if line.lstrip().startswith(('```', '~~~')):
                in_fence = not in_fence
                continue
            if in_fence:
                continue
            stripped = re.sub(r'`[^`]*`', '', line)
            if PR_REF_RE.search(stripped):
                bad.append(f'user-docs: {rel}:{i}: internal PR/issue reference in user-facing doc: {line.strip()[:100]}')
            if LAB_DATE_RE.search(stripped):
                bad.append(f'user-docs: {rel}:{i}: dated lab timestamp in user-facing doc: {line.strip()[:100]}')
    return bad


def check_kotlin_test_paths(root: Path, files: list[str]) -> list[str]:
    bad = []
    for f in files:
        if not f.endswith('.kt') or '/src/test/' not in f or f in ALLOWED_HARDCODED_TEST_PATHS:
            continue
        p = root / f
        if not p.is_file():
            continue
        for i, line in enumerate(p.read_text(encoding='utf-8', errors='ignore').splitlines(), 1):
            code = line.split('//', 1)[0]
            if HARDCODED_TEST_PATH_RE.search(code):
                bad.append(f'repo-files: {f}:{i}: use RepoFiles instead of hardcoded repo path: {line.strip()[:100]}')
    return bad


def check_kiln_api_no_binary_proxy(root: Path, files: list[str]) -> list[str]:
    bad = []
    for f in files:
        if not f.startswith('kiln/apps/kiln/src/app/api/') or not f.endswith(('.ts', '.tsx')):
            continue
        p = root / f
        if not p.is_file():
            continue
        for i, line in enumerate(p.read_text(encoding='utf-8', errors='ignore').splitlines(), 1):
            if KILN_BINARY_PROXY_RE.search(line):
                bad.append(f'kiln-api: {f}:{i}: stream large binaries through Refract, not a Vercel API route')
    return bad


def check_agent_docs(root: Path, files: list[str]) -> list[str]:
    bad = []
    for f in files:
        name = Path(f).name
        p = root / f
        if name == 'AGENTS.md' and p.is_file():
            size = p.stat().st_size
            limit = ROOT_AGENTS_MAX_BYTES if f == 'AGENTS.md' else AREA_AGENTS_MAX_BYTES
            if size > limit:
                bad.append(
                    f'agent-docs: {f} is {size} bytes (limit {limit}): enforce rules via tests/lints instead of adding prose'
                )
        elif name == 'CLAUDE.md' and (p.is_symlink() or p.is_file()):
            if p.is_symlink():
                if os.readlink(p) != 'AGENTS.md':
                    bad.append(f'agent-docs: {f}: symlink must point to AGENTS.md, got {os.readlink(p)!r}')
            else:
                text = p.read_text(encoding='utf-8', errors='ignore').strip()
                if os.name != 'nt' or text != 'AGENTS.md':
                    bad.append(f'agent-docs: {f}: must be a symlink to AGENTS.md, not a separate file')
    return bad


MPL_HEADER = """/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
"""


def check_core_license_headers(root: Path, files: list[str]) -> list[str]:
    """Glassworks Core is MPL-2.0, and everything else MIT. A file with code from elsewhere names its license in its first comment instead."""
    bad: list[str] = []
    for f in files:
        code = f.startswith(('core/', 'pane-api/', 'engines/', 'panes/')) and f.endswith(('.kt', '.java'))
        if not code and not (f.startswith('engines/engine-vitro') and f.endswith(('.js', '.mjs'))):
            continue
        if not (root / f).is_file():  # deleted, but not staged yet
            continue
        text = (root / f).read_text(encoding='utf-8')
        if text.startswith(MPL_HEADER):
            continue
        first = text[:text.find('*/')] if text.startswith('/*') else ''
        if not re.search(r'SPDX-License-Identifier: MIT\b|under the MIT license|terms of the Mozilla Public License', first):
            bad.append(f'license: {f}: no MPL-2.0 header (copy the first three lines of a file next to it)')
    return bad


def changed_files(root: Path, revision: str) -> list[str]:
    # An unstaged deletion is still tracked, so path-only rules (e.g. vendor binaries)
    # still apply. A staged deletion or the old name of a staged rename is gone.
    out = git(root, 'diff', '--name-only', '-z', '--no-renames', '--end-of-options', revision, '--')
    changed = {os.fsdecode(path) for path in out.split(b'\0') if path}
    return [path for path in tracked_files(root) if path in changed]


def run_all(root: Path = ROOT, *, changed_since: str | None = None) -> list[str]:
    files = tracked_files(root) if changed_since is None else changed_files(root, changed_since)
    violations: list[str] = []
    violations.extend(check_no_vendor_binaries(files))
    violations.extend(check_mksh_scripts(root, files))
    violations.extend(check_brand_markdown(root, files))
    violations.extend(check_research_indexes(root))
    violations.extend(check_user_docs_voice(root))
    violations.extend(check_kotlin_test_paths(root, files))
    violations.extend(check_kiln_api_no_binary_proxy(root, files))
    violations.extend(check_agent_docs(root, files))
    violations.extend(check_core_license_headers(root, files))
    return violations


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--changed-since', metavar='REV', help='limit file checks to tracked changes since REV')
    args = parser.parse_args()
    try:
        violations = run_all(ROOT, changed_since=args.changed_since)
    except GitError as error:
        parser.error(str(error))
    for v in violations:
        print(v)
    scope = (f' (only tracked files changed since {args.changed_since}, plus all research indexes and user guides)'
             if args.changed_since is not None else '')
    print(f'repo rules{scope}: {len(violations)} violation(s)')
    return 1 if violations else 0


if __name__ == '__main__':
    sys.exit(main())

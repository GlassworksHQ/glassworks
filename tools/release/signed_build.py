#!/usr/bin/env python3
"""Select a signed test build, then plan the generic-key APKs from the same frame data as release.yml."""
import os
import pathlib
import re
import sys
from typing import NamedTuple

import appversion
import plan

ROOT = pathlib.Path(__file__).resolve().parents[2]
APPS = {
    's1': 'aqara-s1-plus',
    'generic': 'generic-android',
    'legacy': 'generic-android-legacy',
    'shelly-xl': 'shelly-wall-display-xl',
    'shelly-x1i': 'shelly-wall-display-x1i',
    'shelly-x2i': 'shelly-wall-display-x2i',
    'nspanel-pro-120': 'sonoff-nspanel-pro-120',
    'nspanel-pro-gen2': 'sonoff-nspanel-pro-gen2',
    'dahua-vth5341g': 'dahua-vth5341g',
}


def select(branch, requested):
    """Return the app and optional S1 version. Only one segment can follow test-build/."""
    name = branch.removeprefix('test-build/') if branch.startswith('test-build/') else ''
    if '/' in name:
        raise ValueError('The release-signing environment refuses a second slash. '
                         'Use test-build/legacy--fix or test-build/v1.2.3--fix.')
    prefix, separator, _ = name.partition('--')
    version = re.fullmatch(r'v([0-9]+\.[0-9]+\.[0-9]+)', prefix) if separator else None
    requested = requested or (prefix if separator and not version else 'all')
    s1_version = version[1] if version else ''
    if requested == 'all':
        return 'all', s1_version
    for app, line in APPS.items():
        if requested in (app, line):
            return app, s1_version
    raise ValueError(f'Unknown app {requested!r}. Choose all or one of {", ".join(APPS)}')


class Apk(NamedTuple):
    """One tab-separated row, read by both the build and verify steps."""
    apk: str
    line: str
    abi: str
    version: str
    task: str
    source: str
    package: str
    minimum: int
    settings: str
    code: int


def latest(line, tags):
    pattern = appversion.tag_pattern(line)
    for tag in tags:
        match = pattern.fullmatch(tag)
        if match and not appversion.is_prerelease(match[2]):
            return match[2]
    return '0.1.0'


def apks(selected, tags, version_input, sha):
    frames = plan.read_frames(ROOT)
    lines, _, _ = plan.lines_and_frames(frames)
    rows = []
    for app, line in APPS.items():
        if app == 's1' or selected not in ('all', app):
            continue
        data = lines[line]
        # Panel apps keep their own versionCode so they can still install their next release.
        updates = app in ('generic', 'legacy')
        version = (version_input if updates else '') or latest(line, tags)
        if not plan.APP_VERSION.fullmatch(version):
            raise ValueError(f'{line} needs MAJOR.MINOR.PATCH (major < 10000, minor/patch < 100)')
        abis = frames[data['owner']]['abis'] if app == 'generic' else ['arm64-v8a']
        builds = [(version, abi) for abi in abis]
        if updates:
            major, rest = divmod(appversion.code(version) + 1, 10000)
            if major >= 10000:
                raise ValueError(f'{line} {version} has no successor')
            builds.append((f'{major}.{rest // 100}.{rest % 100}', 'arm64-v8a'))
        stem = 'generic-legacy' if app == 'legacy' else app
        for v, abi in builds:
            name = f'glassworks-{stem}-test-{v}-{abi}-{sha}.apk'
            rows.append(Apk(name, line, abi, v, data['task'], data['apk'], data['package'], data['minSdk'],
                            'yes' if data['writeSettings'] else 'no', appversion.code(v)))
    if not rows:
        raise ValueError('No generic-key APKs selected')
    return rows


def check_files(names, dist):
    if not names:
        raise ValueError('No APKs planned')
    actual = {p.name for p in dist.iterdir() if p.is_file()}
    if actual != set(names):
        raise ValueError(f'Missing APKs: {sorted(set(names) - actual)}. Unexpected files: {sorted(actual - set(names))}')


def main(command):
    if command == 'select':
        branch = os.environ['GITHUB_REF_NAME']
        app, version = select(branch, os.environ.get('INPUT_APP'))
        print(f'app={app}')
        print(f's1_version={version}')
        if app == 'all' and 'legacy' in branch.lower():
            print('legacy_debug=true')
    elif command == 'plan':
        rows = apks(os.environ['APP'], sys.stdin.read().splitlines(), os.environ.get('INPUT_VERSION'),
                    os.environ['GITHUB_SHA'][:7])
        for row in rows:
            print(*row, sep='\t')
    elif command == 'check':
        check_files([line.split('\t')[0] for line in sys.stdin], pathlib.Path('generic-dist'))
    else:
        raise ValueError('Expected select, plan or check')


if __name__ == '__main__':
    try:
        main(sys.argv[1])
    except (ValueError, plan.PlanError) as e:
        sys.exit(str(e))

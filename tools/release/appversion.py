#!/usr/bin/env python3
"""An app release version and its Android versionCode: the rule of build-logic AppVersionCode.kt and core's
update/AppVersion.kt (docs/releasing.md "Versions"), for the Release workflow.

- `MAJOR.MINOR.PATCH`, minor and patch below 100: versionCode = major*10000 + minor*100 + patch.
- a beta `MAJOR.MINOR.0-beta.N`, N from 1 to 49: N plus the code 50 below its release's (1.1.0-beta.1 is 10051), so it
  installs over 1.0.x, a later beta over it, and 1.1.0 over every beta of it.

  tools/release/appversion.py code 1.1.0-beta.1                     # prints 10051; fails for anything else
  gh release list ... | tools/release/appversion.py newer generic-android 1.1.0   # check-newer-than-released.sh
"""
import re
import sys

APP_VERSION = re.compile(r'^(0|[1-9][0-9]{0,3})\.(0|[1-9][0-9]?)\.(0|[1-9][0-9]?)(?:-beta\.([1-9][0-9]?))?$')
# Any SemVer 2.0.0 core and pre-release (build metadata isn't used in tags): what a published tag may hold.
SEMVER = re.compile(r'^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?$')
BETA_ROOM = 50


def code(v):
    """The versionCode of app version `v`, or None if it has none (out of range, or a pre-release other than a beta)."""
    m = APP_VERSION.match(v or '')
    if not m:
        return None
    major, minor, patch = (int(x) for x in m.group(1, 2, 3))
    release = major * 10000 + minor * 100 + patch
    if m.group(4) is None:
        return release
    beta = int(m.group(4))
    if patch != 0 or beta >= BETA_ROOM or release < BETA_ROOM:
        return None
    return release - BETA_ROOM + beta


def is_prerelease(v):
    return '-' in v


def key(v):
    """A sort key in SemVer precedence: 1.1.0-beta.2 < 1.1.0-beta.10 < 1.1.0 < 1.1.1. ValueError if `v` isn't SemVer."""
    m = SEMVER.match(v)
    if not m:
        raise ValueError(f'{v} is not a version')
    core = tuple(int(x) for x in m.group(1, 2, 3))
    if m.group(4) is None:
        return core, (1,)
    # A pre-release sorts before its release; numeric identifiers before alphanumeric ones, each compared as such.
    ids = tuple((0, int(i), '') if i.isdigit() else (1, 0, i) for i in m.group(4).split('.'))
    return core, (0, ids)


def tag_pattern(line):
    """The tags of one release line, version in group 2 (check-newer-than-released.sh's lines)."""
    # An app line is lowercase letters, digits and -. A frame line is frames/<id>, and a frame id may also hold a
    # dot (lululemon-mirror-1.1). The name is escaped below, so a dot only ever matches itself.
    # A dot sits between letters or digits only, and no id ends in .lock: Git refuses '..' and '.lock' in a tag.
    if not (re.fullmatch(r'[a-z0-9-]+', line)
            or (re.fullmatch(r'frames/[a-z0-9]+(?:[.-]+[a-z0-9]+)*', line) and '..' not in line
                and not line.endswith('.lock'))):
        raise ValueError(f"release line '{line}' is not lowercase letters, digits and -, or frames/<id>")
    v = r'([0-9]+\.[0-9]+\.[0-9]+(?:-[0-9A-Za-z.-]+)?)'
    if line == 'aqara-s1-plus':
        return re.compile(rf'^(aqara-s1-plus-)?v{v}$')
    if line.startswith('frames/'):
        return re.compile(rf'^({re.escape(line)}/)v{v}$')
    return re.compile(rf'^({re.escape(line)}-)v{v}$')


def newer(line, version, tags):
    """Why `version` can't go out on `line` after the published `tags`, or None. It must be higher than every release and
    beta of the line, and an app line's versionCode must go up too (a beta's code is below its release's)."""
    pat = tag_pattern(line)
    found = []
    for t in tags:
        m = pat.match(t.strip())
        if m:
            try:
                found.append((key(m.group(2)), m.group(2)))
            except ValueError:
                pass
    last = max(found)[1] if found else None
    print(f'last {line} release or beta: {last or "none"}')
    if last is None:
        return None
    if key(version) <= key(last):
        return f"{version} is not higher than {line}'s last release or beta, {last}"
    if not line.startswith('frames/'):
        codes = [(c, v) for _, v in found if (c := code(v)) is not None]
        mine = code(version)
        top = max(codes) if codes else None
        if mine is not None and top is not None and mine <= top[0]:
            return (f"{version}'s versionCode {mine} is not higher than {top[1]}'s, {top[0]}: a beta X.Y.0-beta.N takes the "
                    f"codes of X.(Y-1).50 to 99, so release X.Y.0 instead (docs/releasing.md \"Versions\")")
    return None


def main(argv):
    if len(argv) == 2 and argv[0] == 'code':
        c = code(argv[1])
        if c is None:
            print(f'::error::{argv[1]} is not an app version: MAJOR.MINOR.PATCH with minor and patch below 100, '
                  f'or a beta MAJOR.MINOR.0-beta.N with N from 1 to 49', file=sys.stderr)
            return 1
        print(c)
        return 0
    if len(argv) == 3 and argv[0] == 'newer':
        try:
            key(argv[2])
            why = newer(argv[1], argv[2], sys.stdin.read().split())
        except ValueError as e:
            print(f'::error::{e}', file=sys.stderr)
            return 2
        if why:
            print(f'::error::{why}')
            return 1
        return 0
    print(__doc__, file=sys.stderr)
    return 2


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))

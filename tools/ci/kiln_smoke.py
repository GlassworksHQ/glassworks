#!/usr/bin/env python3
"""Post-deploy smoke check for kiln.glassworks.dev (#1560).

Reads every shipped frame's design/installer.json (status alpha, beta, or stable) and verifies
against live Kiln and Refract that:
  1. Every staged asset the frame needs is present in /assets/manifest.json with a 64-hex SHA-256.
  2. Every release-backed APK (wizard `apk` or device `device.apk`) resolves through
     /api/release/<line>/latest with a matching filename, a 64-hex GitHub SHA-256 digest, and an
     HTTP 200 HEAD response from Refract.
"""
import argparse
import json
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SHIPPED = frozenset(('alpha', 'beta', 'stable'))
HEX64 = re.compile(r'^[0-9a-f]{64}$')
STAGE_ASSET_NAME = re.compile(r"\{\s*name:\s*'([^']+)'")
UA = 'glassworks-web-deploy'


def collect_expectations(frames_dir=None, stage_assets_path=...):
    """Return (required_manifest_assets, required_releases) for all shipped frames and staged assets.

    required_manifest_assets: dict[asset_name, list[source]]
    required_releases: list[tuple[frame_id, line, abi_or_none]]
    """
    base = Path(frames_dir) if frames_dir is not None else ROOT / 'frames'
    if stage_assets_path is ...:
        stage_assets_path = ROOT / 'kiln/scripts/stage-assets.mjs' if frames_dir is None else None
    manifest_assets = {}
    releases = []
    dynamic_assets = set()
    for installer_path in sorted(base.glob('*/design/installer.json')):
        frame_dir = installer_path.parents[1]
        frame_id = frame_dir.name
        installer = json.loads(installer_path.read_text())
        apk_all = installer.get('apk')
        if isinstance(apk_all, dict) and isinstance(apk_all.get('asset'), str) and apk_all['asset']:
            dynamic_assets.add(apk_all['asset'])
        frame_json_path = installer_path.parent / 'frame.json'
        if not frame_json_path.exists():
            continue
        frame = json.loads(frame_json_path.read_text())
        if frame.get('status') not in SHIPPED:
            continue
        if 'device' in installer:
            dev = installer['device']
            for key, asset_name in (dev.get('assets') or {}).items():
                if key == 'why' or not isinstance(asset_name, str):
                    continue
                manifest_assets.setdefault(asset_name, []).append(frame_id)
            apk = dev.get('apk')
            if apk:
                releases.append((frame_id, apk['line'], apk.get('abi')))
        else:
            apk = installer.get('apk')
            dynamic_asset = apk.get('asset') if apk else None
            if apk:
                releases.append((frame_id, apk['line'], apk.get('abi')))
            for flow in (installer.get('flows') or {}).values():
                for step in flow.get('steps') or ():
                    for name in step.get('downloads') or ():
                        if name == dynamic_asset:
                            continue
                        manifest_assets.setdefault(name, []).append(frame_id)
    if stage_assets_path is not None and Path(stage_assets_path).exists():
        for name in STAGE_ASSET_NAME.findall(Path(stage_assets_path).read_text()):
            if name in dynamic_assets:
                continue
            manifest_assets.setdefault(name, []).append('stage-assets.mjs')
    return manifest_assets, releases


def pick_apk(release, abi=None):
    """Match kiln/apps/kiln/src/device/onDevice/model.ts download()."""
    version = release.get('version') or ''
    assets = release.get('assets') or []
    apks = [n for n in assets if n.endswith(f'-{version}.apk')]
    if abi:
        return next((n for n in apks if n.endswith(f'-{abi}-{version}.apk')), None)
    return apks[0] if len(apks) == 1 else None


def default_fetch_json(url):
    req = urllib.request.Request(url, headers={'User-Agent': UA, 'Accept': 'application/json'})
    with urllib.request.urlopen(req, timeout=30) as res:
        if res.status != 200:
            raise RuntimeError(f'HTTP {res.status}')
        return json.load(res)


def default_head_status(url):
    req = urllib.request.Request(url, method='HEAD', headers={'User-Agent': UA})
    try:
        with urllib.request.urlopen(req, timeout=30) as res:
            return res.status
    except urllib.error.HTTPError as e:
        return e.code


def check_once(kiln_url, refract_url, frames_dir=None, stage_assets_path=..., fetch_json=default_fetch_json, head_status=default_head_status):
    """Return list of error strings (empty means everything live checks out)."""
    kiln_url = kiln_url.rstrip('/')
    refract_url = refract_url.rstrip('/')
    manifest_assets, releases = collect_expectations(frames_dir, stage_assets_path=stage_assets_path)
    problems = []

    try:
        manifest = fetch_json(f'{kiln_url}/assets/manifest.json')
    except Exception as e:
        return [f'could not read {kiln_url}/assets/manifest.json: {e}']

    by_name = {a.get('name'): a for a in (manifest.get('assets') or []) if isinstance(a, dict)}
    for name, frame_ids in sorted(manifest_assets.items()):
        entry = by_name.get(name)
        who = ', '.join(sorted(set(frame_ids)))
        if not entry:
            problems.append(f'manifest.json is missing {name} (needed by {who})')
            continue
        if not HEX64.match(str(entry.get('sha256') or '')):
            problems.append(f'manifest.json entry {name} has invalid sha256 ({who})')
        if not isinstance(entry.get('size'), int) or entry['size'] <= 0:
            problems.append(f'manifest.json entry {name} has invalid size ({who})')

    release_cache = {}
    for frame_id, line, abi in releases:
        if line not in release_cache:
            url = f'{kiln_url}/api/release/{urllib.parse.quote(line, safe="")}/latest'
            try:
                release_cache[line] = (fetch_json(url), None)
            except Exception as e:
                release_cache[line] = (None, f'{frame_id}: {url} failed: {e}')
        payload, err = release_cache[line]
        if err:
            problems.append(err)
            continue
        release = payload.get('release') if isinstance(payload, dict) else None
        if not release:
            problems.append(f'{frame_id}: /api/release/{line}/latest returned no release')
            continue
        apk_name = pick_apk(release, abi)
        if not apk_name:
            problems.append(f'{frame_id}: release {release.get("tag")} has no matching APK (abi={abi})')
            continue
        digest = (release.get('digests') or {}).get(apk_name) or ''
        if not HEX64.match(str(digest)):
            problems.append(f'{frame_id}: release {release.get("tag")} has no valid SHA-256 digest for {apk_name}')
            continue
        tag = release.get('tag') or ''
        refract_file = f'{refract_url}/glassworks/{urllib.parse.quote(tag, safe="")}/{urllib.parse.quote(apk_name, safe="")}'
        try:
            code = head_status(refract_file)
        except Exception as e:
            problems.append(f'{frame_id}: HEAD {refract_file} failed: {e}')
            continue
        if code != 200:
            problems.append(f'{frame_id}: HEAD {refract_file} returned HTTP {code}')

    return problems


def main(argv):
    ap = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    ap.add_argument('--kiln-url', default='https://kiln.glassworks.dev')
    ap.add_argument('--refract-url', default='https://refract.glassworks.dev')
    ap.add_argument('--retries', type=int, default=3)
    ap.add_argument('--delay', type=float, default=5.0)
    args = ap.parse_args(argv)

    manifest_assets, releases = collect_expectations()
    for attempt in range(1, max(1, args.retries) + 1):
        problems = check_once(args.kiln_url, args.refract_url)
        if not problems:
            print(f'Kiln smoke check passed: {len(manifest_assets)} manifest asset(s) and {len(releases)} release APK(s) verified live.')
            return 0
        if attempt < args.retries:
            print(f'Kiln smoke check attempt {attempt}/{args.retries} found {len(problems)} issue(s); retrying in {args.delay:g}s...', file=sys.stderr)
            for p in problems:
                print(f'  - {p}', file=sys.stderr)
            time.sleep(args.delay)
        else:
            for p in problems:
                print(f'::error::Kiln smoke check: {p}', file=sys.stderr)
            return 1
    return 1


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))

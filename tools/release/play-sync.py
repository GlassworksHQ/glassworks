#!/usr/bin/env python3
"""The versions Google Play's production track serves to everyone (#1499, docs/releasing.md "The marker"), for
.github/workflows/play-sync.yml, which adds google-play-<version>.txt to each one's GitHub release.

  tools/release/play-sync.py          # one "<version> <versionCode>" line per version, oldest first

A version counts once both of Play's answers agree, so the update card never sends anyone to Play before Play has
the update for them:
  - its release is published: the track's release list (tracks.releases.list) says RELEASE_LIFECYCLE_STATE_PUBLISHED,
    not in review, approved but held back, or rejected. Published alone also covers a staged or halted rollout, so
  - the track's release that holds it is rolled out to everyone: status `completed` in an edit's copy of the track
    (not `inProgress`, `halted` or `draft`). The edit is only read, then dropped, and opened only when the first
    answer has something published. A new edit invalidates the service account's open one, so play-sync.yml runs
    this only while no Google Play bundle run (whose upload holds an edit) is under way.

A versionCode is major*10000 + minor*100 + patch (tools/release/appversion.py). Betas never go to Play, so each code
is read as that stable version; the workflow checks it is a stable release on GitHub before it adds anything.

Reads the service account's key from $PLAY_SERVICE_ACCOUNT_JSON and signs in as tools/release/play-upload.py does.
"""
import importlib.util
import json
import os
import pathlib
import sys

HERE = pathlib.Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("play_upload", HERE / "play-upload.py")
play = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(play)

TRACK = "production"
PUBLISHED = "RELEASE_LIFECYCLE_STATE_PUBLISHED"


def version_of(code: int):
    """The stable version a versionCode stands for (10108 → 1.1.8), or None for a code no version has."""
    if code < 1:
        return None
    return f"{code // 10000}.{code // 100 % 100}.{code % 100}"


def published_codes(token) -> set:
    url = f"{play.API_ROOT}/androidpublisher/v3/applications/{play.PACKAGE}/tracks/{TRACK}/releases"
    releases = play.request("GET", url, token=token).get("releases", [])
    return {int(a["versionCode"]) for r in releases if r.get("releaseLifecycleState") == PUBLISHED
            for a in r.get("activeArtifacts", []) if "versionCode" in a}


def completed_codes(token) -> set:
    edit = play.Edit(token)
    edit.open()
    try:
        tracks = edit.call("GET", f"/{edit.id}/tracks").get("tracks", [])
    finally:
        edit.drop()
    return {int(c) for t in tracks if t.get("track") == TRACK for r in t.get("releases", [])
            if r.get("status") == "completed" for c in r.get("versionCodes", [])}


def main():
    raw = os.environ.get("PLAY_SERVICE_ACCOUNT_JSON", "")
    if not raw.strip():
        raise play.PlayError("PLAY_SERVICE_ACCOUNT_JSON is not set (docs/releasing.md, Google Play)")
    try:
        key = json.loads(raw)
    except json.JSONDecodeError:
        raise play.PlayError("PLAY_SERVICE_ACCOUNT_JSON is not a service account's JSON key") from None

    token = play.access_token(key)
    published = published_codes(token)
    # No edit unless there's something to confirm: each edit invalidates the service account's other open edit.
    completed = completed_codes(token) if published else set()
    for code in sorted(published ^ completed):
        why = "not rolled out to everyone yet" if code in published else "not published yet (in review or held back)"
        print(f"versionCode {code} is on {TRACK} but {why}", file=sys.stderr)
    for code in sorted(published & completed):
        v = version_of(code)
        if v:
            print(f"{v} {code}")
        else:
            print(f"::warning::versionCode {code} on {TRACK} is no Glassworks version", file=sys.stderr)


if __name__ == "__main__":
    try:
        main()
    except play.PlayError as e:
        print(f"::error::{e}", file=sys.stderr)
        sys.exit(1)

#!/usr/bin/env python3
"""Download dashboard: GitHub release APK counts, plus local snapshots for same-age release comparisons.

Usage: tools/downloads/downloads.py [--open] [--out PATH] [--history PATH] [--no-snapshot | --snapshot-only]

  Reads every app release of GlassworksHQ/glassworks through `gh api` (one paginated call) and counts `.apk`
  assets only: `.sha256` counts are inflated by Kiln's builds. These counts are the accepted rough install
  number; they include silent updates from existing panels, and there is no telemetry behind them on purpose.

  GitHub only keeps running totals, so each run appends one snapshot (per-tag APK totals, no personal data) to
  the history file, by default $XDG_STATE_HOME/glassworks/downloads.jsonl (~/.local/state/...), shared by every
  worktree. Runs less than 15 minutes apart reuse the last snapshot. The "Launch curve" chart compares releases at
  the same age from those snapshots, so run it on release and launch days (or from cron with --snapshot-only).

  The dashboard is one self-contained HTML file (no network), written to --out (default: a temp file).
"""
import argparse
import json
import os
import re
import subprocess
import sys
import tempfile
import webbrowser
from datetime import datetime, timedelta, timezone
from pathlib import Path

REPO = "GlassworksHQ/glassworks"
# App release lines, in chart order. Bare vX.Y.Z tags are the S1's releases from before the line prefixes.
LINES = [
    ("generic-android", "Generic Android"),
    ("generic-android-legacy", "Generic Android legacy"),
    ("aqara-s1-plus", "Aqara S1"),
    ("shelly-wall-display-xl", "Shelly XL"),
]
TAG = re.compile(r"^(?:(aqara-s1-plus|generic-android-legacy|generic-android|shelly-wall-display-xl)-)?v(\d+\.\d+\.\d+)$")
SNAPSHOT_REUSE = timedelta(minutes=15)
JQ = (
    '.[] | select(.draft | not) | {tag: .tag_name, published: .published_at, pre: .prerelease,'
    ' apk: ([.assets[] | select(.name | endswith(".apk")) | .download_count] | add // 0)}'
)


def default_history() -> Path:
    base = os.environ.get("XDG_STATE_HOME") or str(Path.home() / ".local" / "state")
    return Path(base) / "glassworks" / "downloads.jsonl"


def fetch() -> list[dict]:
    try:
        out = subprocess.run(
            ["gh", "api", "--paginate", f"repos/{REPO}/releases?per_page=100", "--jq", JQ],
            capture_output=True, text=True, check=True,
        ).stdout
    except FileNotFoundError:
        sys.exit("downloads.py needs the GitHub CLI (gh), signed in.")
    except subprocess.CalledProcessError as e:
        sys.exit(f"gh api failed: {e.stderr.strip()}")
    releases = []
    for line in out.splitlines():
        r = json.loads(line)
        m = TAG.match(r["tag"])
        if not m or not r["published"]:
            continue
        releases.append({
            "tag": r["tag"], "line": m.group(1) or "aqara-s1-plus", "version": m.group(2),
            "published": r["published"], "pre": r["pre"], "apk": r["apk"],
        })
    return releases


def read_history(path: Path) -> list[dict]:
    if not path.exists():
        return []
    snaps = []
    for n, line in enumerate(path.read_text().splitlines(), 1):
        if not line.strip():
            continue
        try:
            snaps.append(json.loads(line))
        except json.JSONDecodeError:
            print(f"warning: skipping unreadable line {n} of {path}", file=sys.stderr)
    return snaps


def parse_ts(ts: str) -> datetime:
    return datetime.fromisoformat(ts.replace("Z", "+00:00"))


def snapshot(path: Path, history: list[dict], releases: list[dict], now: datetime) -> bool:
    if history and now - parse_ts(history[-1]["ts"]) < SNAPSHOT_REUSE:
        return False
    snap = {"ts": now.strftime("%Y-%m-%dT%H:%M:%SZ"), "releases": {r["tag"]: r["apk"] for r in releases}}
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("a") as f:
        f.write(json.dumps(snap, separators=(",", ":")) + "\n")
    history.append(snap)
    return True


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--out", type=Path, help="where to write the dashboard HTML (default: a temp file)")
    ap.add_argument("--history", type=Path, default=default_history(), help="snapshot file (JSON lines)")
    ap.add_argument("--open", action="store_true", help="open the dashboard in the browser")
    mode = ap.add_mutually_exclusive_group()
    mode.add_argument("--no-snapshot", action="store_true", help="don't record this run")
    mode.add_argument("--snapshot-only", action="store_true", help="record a snapshot, skip the dashboard")
    args = ap.parse_args()

    now = datetime.now(timezone.utc).replace(microsecond=0)
    releases = fetch()
    history = read_history(args.history)
    if not args.no_snapshot:
        recorded = snapshot(args.history, history, releases, now)
        print(f"snapshot {'recorded' if recorded else 'skipped (last one < 15 min old)'}: {args.history}")
    if args.snapshot_only:
        return

    data = {
        "generated": now.strftime("%Y-%m-%dT%H:%M:%SZ"), "repo": REPO, "lines": LINES,
        "releases": releases, "history": history,
        "historyPath": str(args.history).replace(str(Path.home()), "~", 1),
    }
    template = (Path(__file__).parent / "dashboard.html").read_text()
    # </ inside the JSON can't close the script element.
    html = template.replace("/*DATA*/null", json.dumps(data).replace("</", "<\\/"))
    out = args.out or Path(tempfile.gettempdir()) / "glassworks-downloads.html"
    out.write_text(html)
    total = sum(r["apk"] for r in releases)
    print(f"{total:,} APK downloads across {len(releases)} app releases → {out}")
    if args.open:
        webbrowser.open(out.resolve().as_uri())


if __name__ == "__main__":
    main()

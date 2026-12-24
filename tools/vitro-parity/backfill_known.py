#!/usr/bin/env python3
"""Gives every check in device-known.json that names no issue ("" or "pending") its issue, from the open "Vitro parity"
issues' markers.

What it touches: reads the open issues through `gh issue list` (or a saved list of them, --issues-file) and the corpus
(corpus/<case>.json, to know each card's type and route), and rewrites engines/engine-vitro/src/test/parity/
device-known.json in place unless --dry-run. It never adds or drops an entry or a check, and never changes a check that
already names an issue. No device, no HA, no writes to GitHub.

    python3 tools/vitro-parity/backfill_known.py --dry-run     # counts only
    python3 tools/vitro-parity/backfill_known.py               # writes the numbers

A check's issue is its family's (report_issues.py's `backfill_device_known`): the card type's issue, found by its
marker `<!-- vitro-parity-family: device · <route> · <card type> -->`, and for text weight and width the all-cards issue
that recorded the case (or, with --reports, the band the run found it in). A check whose card type has no open issue stays as it is, and the run says why: its issue
closed (the reporter reopens it when that family fails again, and `device.sh --prune-known` drops the check once the
card passes it) or none was ever filed.
"""
import argparse
import collections
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)  # python -I leaves the script's own folder off the path
import report_issues as R  # noqa: E402


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--corpus", default=R.PARITY, help="the parity corpus folder (device-known.json, corpus/)")
    ap.add_argument("--repo", default=os.environ.get("GITHUB_REPOSITORY", "GlassworksHQ/glassworks"))
    ap.add_argument("--gh", default="gh", help="the gh command (tests pass a fake)")
    ap.add_argument("--issues-file", help="read the issues from this file (`gh issue list --json number,title,body,comments,"
                                          "state,stateReason,author,labels` output) instead of from GitHub")
    ap.add_argument("--reports", nargs="*", default=[], metavar="DIR",
                    help="device run report folders (report.json, or the downloaded artifacts): a card that fails text weight or "
                         "width there is linked to the all-cards issue of its band")
    ap.add_argument("--dry-run", action="store_true", help="print what would be filled; write nothing")
    a = ap.parse_args(argv)
    path = os.path.join(a.corpus, "device-known.json")
    known = R.read_device_known(path)
    if known is None:
        print(f"backfill_known.py: can't read {path}", file=sys.stderr)
        return 1
    try:
        if a.issues_file:
            with open(a.issues_file, encoding="utf-8") as fh:
                issues = R.parse_issues(json.load(fh))
        else:
            issues = R.parse_issues(json.loads(R.Gh(a.gh, a.repo).run(
                "issue", "list", "--repo", a.repo, "--search", '"Vitro parity" in:title', "--state", "all", "--limit", "1000",
                "--json", "number,title,body,comments,state,stateReason,author,labels")))
    except (OSError, ValueError, RuntimeError) as e:
        print(f"backfill_known.py: can't read the issues: {e}", file=sys.stderr)
        return 1
    checks = sum(1 for k, e in known.items() if not k.startswith("_") and isinstance(e, dict) for c in e if c not in R.DEVICE_KNOWN_META)
    todo = sum(1 for k, e in known.items() if not k.startswith("_") and isinstance(e, dict) for c, v in e.items() if c not in R.DEVICE_KNOWN_META and R.unlinked(v))
    failing = {f.key: f.checks for f in R.load(a.reports, a.corpus)[0] if f.source == "device"} if a.reports else None
    filled, left = R.backfill_device_known(known, issues, a.corpus, failing)
    if not a.dry_run and filled:
        R.write_device_known(path, known)
    print(f"{checks} checks in device-known.json, {todo} without an issue: {len(filled)} {'would be ' if a.dry_run else ''}filled, "
          f"{len(left)} left.")
    by = collections.Counter(i for _, _, i in filled)
    print("Filled, by issue: " + (", ".join(f"{i} ×{n}" for i, n in sorted(by.items(), key=lambda x: (-x[1], x[0]))) or "none") + ".")
    why = collections.Counter(w for _, _, w in left)
    for w, n in sorted(why.items(), key=lambda x: (-x[1], x[0])):
        print(f"Left: {n} × {w}")
    return 0


if __name__ == "__main__":
    sys.exit(main())

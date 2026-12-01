#!/usr/bin/env python3
"""What a failed parity run shows whoever reads the check: the cases that fail, each with its HA | Vitro | diff strip.

What it touches: reads a harness report (report.json and its img/ folder) and prints Markdown; writes nothing. No
network, no HA, no device. Shared by pr.yml's app-tests and the device parity workflow, so both read the same.

    python3 tools/vitro-parity/summary.py engines/engine-vitro/build/reports/vitro-parity [--artifact-url URL] [--max 20]
    python3 tools/vitro-parity/summary.py <report dir> --strip s1/tile-light     # the strip's path, for an issue's --attach
    python3 tools/vitro-parity/summary.py <device report dir> --strip w320/tile-light   # a device card at a width

A failing case is a regression (new, or an open case worse than open.json records), an error or a missing reference.
GitHub's job summary doesn't render images it doesn't host (a `data:` image is stripped), so each case names its strip
inside the uploaded report, which --artifact-url links to; an issue gets the strip itself through `gh issue create
--attach '<strip>#<caption>'`.
"""
import argparse
import json
import os
import sys

FAILING = ("regression", "error", "no_reference")


def key(r):
    """A result's key: `<frame>/<case>` on the host, `<width>/<case>` on the device run (w320, or view)."""
    return f"{r.get('frame') or r.get('width')}/{r['case']}"


def failing(report):
    return [r for r in report["results"] if r["status"] in FAILING]


def strip(report_dir, want):
    """The HA | Vitro | diff strip of `frame/case` (the device run's `width/case`) in a report folder, or None."""
    with open(os.path.join(report_dir, "report.json"), encoding="utf-8") as fh:
        for r in json.load(fh)["results"]:
            if key(r) == want and r.get("image"):
                p = os.path.join(report_dir, r["image"])
                return p if os.path.isfile(p) else None
    return None


def markdown(report, artifact_url=None, limit=20):
    bad = failing(report)
    counts = {}
    for r in report["results"]:
        counts[r["status"]] = counts.get(r["status"], 0) + 1
    lines = ["## Vitro parity", "", ", ".join(f"{v} {k.replace('_', ' ')}" for k, v in sorted(counts.items())), ""]
    if not bad:
        return "\n".join(lines + ["No case fails."]) + "\n"
    where = f"[the report]({artifact_url})" if artifact_url else "the report artifact"
    lines += [f"**{len(bad)} case(s) fail.** Each one's HA | Vitro | diff strip is in {where}, at the path below "
              "(`index.html` shows them all side by side).", "",
              "| Case | Status | What differs | Strip |", "|---|---|---|---|"]
    for r in bad[:limit]:
        why = "; ".join(x for x in r.get("reasons", []) if "baseline.json" not in x)[:240].replace("|", "\\|")
        lines.append(f"| `{key(r)}` | {r['status'].replace('_', ' ')} | {why} | `{r.get('image') or '-'}` |")
    if len(bad) > limit:
        lines.append(f"| … | | {len(bad) - limit} more in the report | |")
    return "\n".join(lines) + "\n"


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("report", help="the report folder (report.json, img/)")
    ap.add_argument("--artifact-url", help="where the uploaded report is")
    ap.add_argument("--max", type=int, default=20, help="cases listed at most (default 20)")
    ap.add_argument("--strip", metavar="FRAME/CASE or WIDTH/CASE", help="print the path of one case's strip instead")
    a = ap.parse_args(argv)
    if a.strip:
        p = strip(a.report, a.strip)
        if not p:
            print(f"summary.py: no strip for {a.strip} in {a.report}", file=sys.stderr)
            return 1
        print(p)
        return 0
    path = os.path.join(a.report, "report.json")
    if not os.path.isfile(path):
        print("## Vitro parity\n\nThe harness wrote no report (it failed before comparing).")
        return 0
    with open(path, encoding="utf-8") as fh:
        print(markdown(json.load(fh), a.artifact_url, a.max), end="")
    return 0


if __name__ == "__main__":
    sys.exit(main())

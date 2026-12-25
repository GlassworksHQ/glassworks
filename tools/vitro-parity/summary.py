#!/usr/bin/env python3
"""What a failed parity run shows whoever reads the check: the cases that fail, each with its HA | Vitro | diff strip.

What it touches: reads a harness report (report.json and its img/ folder) and prints Markdown; writes nothing. No
network, no HA, no device. Shared by pr.yml's app-tests and the device parity workflow, so both read the same.

    python3 tools/vitro-parity/summary.py engines/engine-vitro/build/reports/vitro-parity [--artifact-url URL] [--max 20]
    python3 tools/vitro-parity/summary.py <report dir> --strip s1/tile-light     # the strip's path, for an issue's --attach
    python3 tools/vitro-parity/summary.py <device report dir> --strip w320/tile-light   # a device card at a width

A failing case is a regression (new, or an open case worse than open.json records), an error or a missing reference.
The device run's summary also lists its stale known checks: device-known.json lists them and they pass by a clear margin
now ("stale: remove from device-known.json"), and says which of them fail the run (a pull request's own cases). It also
lists the cards accepted with a part one device px from HA's place (`shifted`).
GitHub's job summary doesn't render images it doesn't host (a `data:` image is stripped), so each case names its strip
inside the uploaded report, which --artifact-url links to; an issue gets the strip itself through `gh issue create
--attach '<strip>#<caption>'`.
"""
import argparse
import glob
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
    for r in (load(report_dir) or {"results": []})["results"]:
        if key(r) == want and r.get("image"):
            p = os.path.join(report_dir, r["image"])
            return p if os.path.isfile(p) else None
    return None


def stale(report):
    """The device run's cards with known checks that pass by a clear margin now (DeviceParityReportTest's `stale`)."""
    return [r for r in report["results"] if r.get("stale")]


def stale_lines(report, limit=50):
    """What to remove from device-known.json, card-width by card-width, the ones that fail the run first."""
    st = sorted(stale(report), key=lambda r: (not r.get("staleFails"), key(r)))
    if not st:
        return []
    fails = [r for r in st if r.get("staleFails")]
    checks = sum(len(r["stale"]) for r in st)
    lines = ["### Stale: remove from device-known.json", "",
             f"{checks} known check(s) on {len(st)} card-width(s) pass by a clear margin now. "
             "Remove them from `engines/engine-vitro/src/test/parity/device-known.json` "
             "(`tools/vitro-parity/device.sh --compare-only --prune-known` drops exactly these)."]
    if fails:
        lines[-1] += (f" **{len(fails)} of them fail the run:** they're cases this pull request can affect, so its change is "
                      "what fixed them.")
    elif report.get("staleRule") == "fail":
        lines[-1] += " None is a case this pull request can affect, so none fails the run."
    else:
        lines[-1] += " Reported only: on a push or the nightly a stale check doesn't fail the run."
    lines += ["", "| Card | Remove | |", "|---|---|---|"]
    for r in st[:limit]:
        what = ", ".join(f"`{c}`" for c in r["stale"]) + (" (the whole entry)" if r.get("staleEntry") else "")
        lines.append(f"| `{key(r)}` | {what} | {'fails the run' if r.get('staleFails') else 'stale'} |")
    if len(st) > limit:
        lines.append(f"| … | {len(st) - limit} more in the report (`report.md`) | |")
    return lines + [""]


def shifted_lines(report, limit=50):
    """The device run's accepted cards: a part of each sits one device px from HA's place (PixelShift.kt), nothing else."""
    sh = sorted((r for r in report["results"] if r["status"] == "shifted"), key=key)
    if not sh:
        return []
    lines = ["### Accepted: one device px from HA's place", "",
             f"{len(sh)} card-width(s) match HA once a part of them moves by one device px. They don't fail the run "
             "(`PixelShift.MAX_PX`).", "", "| Card | Vitro's part |", "|---|---|"]
    lines += [f"| `{key(r)}` | {(r.get('shift') or {}).get('text', '')} |" for r in sh[:limit]]
    if len(sh) > limit:
        lines.append(f"| … | {len(sh) - limit} more in the report (`report.md`) |")
    return lines + [""]


def markdown(report, artifact_url=None, limit=20):
    bad = failing(report)
    counts = {}
    for r in report["results"]:
        counts[r["status"]] = counts.get(r["status"], 0) + 1
    lines = ["## Vitro parity", "", ", ".join(f"{v} {k.replace('_', ' ')}" for k, v in sorted(counts.items())), ""]
    if report.get("chartsNotJudged"):
        lines += [f"{report['chartsNotJudged']} chart(s) off the screen whose texts weren't judged (their cards' notes say which).", ""]
    if report.get("chartLabelsRebroken"):
        lines += [f"{report['chartLabelsRebroken']} chart label(s) under 6 px broken a letter apart, not failed (their cards' notes say which).", ""]
    if not bad:
        return "\n".join(lines + ["No case fails.", ""] + stale_lines(report) + shifted_lines(report)).rstrip("\n") + "\n"
    where = f"[the report]({artifact_url})" if artifact_url else "the report artifact"
    lines += [f"**{len(bad)} case(s) fail.** Each one's HA | Vitro | diff strip is in {where}, at the path below "
              "(`index.html` shows them all side by side).", "",
              "| Case | Status | What differs | Strip |", "|---|---|---|---|"]
    for r in bad[:limit]:
        why = "; ".join(x for x in r.get("reasons", []) if "baseline.json" not in x)[:240].replace("|", "\\|")
        lines.append(f"| `{key(r)}` | {r['status'].replace('_', ' ')} | {why} | `{r.get('image') or '-'}` |")
    if len(bad) > limit:
        lines.append(f"| … | | {len(bad) - limit} more in the report | |")
    s = stale_lines(report) + shifted_lines(report)
    return "\n".join(lines + ([""] + s if s else [])).rstrip("\n") + "\n"


def load(report_dir):
    """The report of a folder: its report.json, or its shards' (shard-<i>/report.json, the generated cases on CI) as one,
    each strip's path from the folder. None without any."""
    path = os.path.join(report_dir, "report.json")
    paths = [path] if os.path.isfile(path) else sorted(glob.glob(os.path.join(report_dir, "shard-*", "report.json")))
    whole = None
    for p in paths:
        with open(p, encoding="utf-8") as fh:
            one = json.load(fh)
        shard = os.path.relpath(os.path.dirname(p), report_dir)
        for r in one["results"] if shard != "." else ():
            if r.get("image"):
                r["image"] = f"{shard}/{r['image']}"
        if whole:
            whole["results"] += one["results"]
        else:
            whole = one
    return whole


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("report", help="the report folder (report.json, img/; or shard-<i>/ folders of them)")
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
    report = load(a.report)
    if report is None:
        print("## Vitro parity\n\nThe harness wrote no report (it failed before comparing).")
        return 0
    print(markdown(report, a.artifact_url, a.max), end="")
    return 0


if __name__ == "__main__":
    sys.exit(main())

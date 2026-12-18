#!/usr/bin/env python3
"""Which host parity results move between two runs (#3008): a pull request's against its base's, or any two.

What it touches: reads two harness reports and prints Markdown; writes nothing. No network, no HA, no device.

    python3 tools/vitro-parity/report_diff.py <base> <head>

Each side is a report.json, or a folder: every report.json under it is read as one run (a run in chunks, each with its
own -PvitroParityOut). CI's `app-tests (engine-vitro-parity)` uploads its report.json alone as the
`vitro-parity-host-report` artifact on every run that finishes:

    gh run download <base run> -n vitro-parity-host-report -D base
    gh run download <head run> -n vitro-parity-host-report -D head
    python3 tools/vitro-parity/report_diff.py base head

A ref (`frame/case`) moves when:
- its verdict changes (`status`), listed as a verdict change only;
- on the same verdict, its `reasons`, `missingTexts` or `extraTexts` change;
- or one of its HA texts changes whether Vitro found it, `elided`, `described` or `wrap`, or moves (`dx`, `dy`) by more
  than TOLERANCE CSS px. A text found on one side and not the other is that one change, not its position too. A ref
  whose HA texts differ (recaptured between the runs) is one change, its text set.

Pixel scores, bounds and font deltas aren't compared: what they decide shows in the verdict and its reasons.
"""
import argparse
import json
import os
import sys
from dataclasses import dataclass, field

# CSS px: a position closer than this is the same one (the harness's float noise is far smaller).
TOLERANCE = 0.001
LISTS = ("reasons", "missingTexts", "extraTexts")
FLAGS = ("elided", "described", "wrap")


@dataclass
class Diff:
    compared: int = 0
    verdicts: list = field(default_factory=list)   # (ref, base status, head status, head reasons)
    details: list = field(default_factory=list)    # (ref, what, base, head)
    only_base: list = field(default_factory=list)
    only_head: list = field(default_factory=list)


def key(r):
    """A result's key: `<frame>/<case>` on the host, `<width>/<case>` on the device run."""
    return f"{r.get('frame') or r.get('width')}/{r['case']}"


def load(path):
    """A run's results: one report.json, or every report.json under a folder."""
    if os.path.isfile(path):
        files = [path]
    else:
        files = sorted(os.path.join(d, "report.json") for d, _, names in os.walk(path) if "report.json" in names)
    results = []
    for f in files:
        with open(f, encoding="utf-8") as fh:
            results += json.load(fh)["results"]
    return {"results": results}


def moved(a, b):
    return (a is None) != (b is None) or (a is not None and abs(a - b) > TOLERANCE)


def text_changes(ref, base, head):
    if [t["text"] for t in base] != [t["text"] for t in head]:
        return [(ref, "texts", [t["text"] for t in base], [t["text"] for t in head])]
    out = []
    for a, b in zip(base, head):
        name = f"“{a['text']}”"
        found = (a.get("sizeVitro") is not None, b.get("sizeVitro") is not None)
        if found[0] != found[1]:
            out.append((ref, f"{name} found", *found))
            continue
        out += [(ref, f"{name} {f}", a.get(f), b.get(f)) for f in FLAGS if a.get(f) != b.get(f)]
        out += [(ref, f"{name} {f}", a.get(f), b.get(f)) for f in ("dx", "dy") if moved(a.get(f), b.get(f))]
    return out


def diff(base, head):
    b = {key(r): r for r in base["results"]}
    h = {key(r): r for r in head["results"]}
    d = Diff(only_base=sorted(set(b) - set(h)), only_head=sorted(set(h) - set(b)))
    for ref in sorted(set(b) & set(h)):
        x, y = b[ref], h[ref]
        d.compared += 1
        if x["status"] != y["status"]:
            d.verdicts.append((ref, x["status"], y["status"], list(y.get("reasons") or [])))
            continue
        d.details += [(ref, f, list(x.get(f) or []), list(y.get(f) or [])) for f in LISTS if (x.get(f) or []) != (y.get(f) or [])]
        d.details += text_changes(ref, x.get("texts") or [], y.get("texts") or [])
    return d


def markdown(d):
    lines = [f"{d.compared} ref(s) in both runs: {len(d.verdicts)} verdict change(s), "
             f"{len({c[0] for c in d.details})} ref(s) with detail changes."]
    if not (d.verdicts or d.details or d.only_base or d.only_head):
        lines.append("")
        lines.append("Results: none moved.")
    if d.verdicts:
        lines += ["", "### Verdict changes", ""]
        lines += [f"- `{ref}`: {a} → {b}" + (f" ({'; '.join(r)})" if r else "") for ref, a, b, r in d.verdicts]
    if d.details:
        lines += ["", "### Detail changes, same verdict", "", "| Ref | What | Base | Head |", "| --- | --- | --- | --- |"]
        lines += [f"| `{ref}` | {what} | {a} | {b} |" for ref, what, a, b in d.details]
    for title, refs in (("Only in the base run", d.only_base), ("Only in the head run", d.only_head)):
        if refs:
            lines += ["", f"### {title}", "", ", ".join(f"`{r}`" for r in refs)]
    return "\n".join(lines) + "\n"


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n", 1)[0])
    ap.add_argument("base", help="the base run's report.json, or a folder of them")
    ap.add_argument("head", help="the head run's report.json, or a folder of them")
    args = ap.parse_args(argv)
    return markdown(diff(load(args.base), load(args.head)))


if __name__ == "__main__":
    sys.stdout.write(main())

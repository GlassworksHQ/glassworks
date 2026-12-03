#!/usr/bin/env python3
"""Whether two device parity runs drew Vitro's side the same, card by card (#1417's device check).

What it touches: reads two folders of device run output and prints the cards that differ; with --write-noise it also
writes that list to a file. No device, no network, no git, no Gradle.

    python3 tools/vitro-refactor/compare_device_runs.py RUN_A RUN_B [--noise noise.txt] [--write-noise noise.txt]

A run folder is what the device parity job uploads, one artifact per shard (`gh run download <run id> -D RUN_A` puts
each in its own subfolder): every report.json with `"source": "device"` (DeviceParityReportTest's, under
engines/engine-vitro/build/reports/vitro-parity-device) and every batch folder (build/vitro-parity-device/<batch>, with
batch.json, vitro.json and vitro.png) below it is read, however deep.

Compared exactly, for each card (its `width/case` key: w320/tile-light, view/d-sections-home, dialog/…):
  - its `results` entry in report.json (status, checks, issues, reasons, image, stale);
  - its `cards` entry's `verdict`, `device` (the gates' numbers) and `image`;
  - the SHA-256 of its batch's vitro.png and of its batch's Vitro dump (vitro.json's `dump`, as canonical JSON: the
    file's timing fields, `ms` and the like, change on every run and aren't Vitro's drawing). A batch draws several
    cards, so a batch that differs lists each card it holds;
and whether a card or a batch is in one run only, and the runs' `skipped` lists.
HA's side (web.png, web.json) isn't compared: the refactor can't change it, and it moves from run to run.

--noise names cards to leave out (one `width/case` per line, `#` comments; or a JSON list): the cards that already
differ between two runs of the same commit. Make it by comparing two runs of the base with --write-noise. Exit status:
0 when no card differs outside the noise list, 1 when one does.
"""
import argparse
import hashlib
import json
import os
import sys

DIALOG = "dialog"


def width_key(width):
    return "view" if width is None else f"w{width}"


def card_keys(batch):
    """The `width/case` keys of the cards a batch.json draws (DeviceParityReportTest's units)."""
    if "more_info" in batch:
        return [f"{DIALOG}/{batch['cases'][0]}"]
    sections = batch.get("sections")
    if sections:
        return [f"{width_key(s.get('width'))}/{s['case']}" for s in sections]
    return [f"view/{batch['cases'][0]}"] if batch.get("cases") else []


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for block in iter(lambda: fh.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def sha256_json(obj):
    return hashlib.sha256(json.dumps(obj, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode("utf-8")).hexdigest()


class Run:
    def __init__(self, folder):
        self.folder = folder
        self.results = {}   # key -> [entry]
        self.cards = {}     # key -> [{verdict, device, image}]
        self.skipped = {}
        self.batches = {}   # batch id -> {"keys": [...], "png": sha or None, "dump": sha or None, "where": path}
        self.reports = 0
        self.problems = []
        for d, dirs, files in os.walk(folder):
            dirs.sort()
            if "report.json" in files:
                self._report(os.path.join(d, "report.json"))
            if "batch.json" in files:
                self._batch(d)
        if not self.reports:
            self.problems.append(f"{folder}: no device report.json found")

    def _report(self, path):
        try:
            with open(path, encoding="utf-8") as fh:
                data = json.load(fh)
        except (OSError, ValueError) as e:
            self.problems.append(f"{path}: {e}")
            return
        if data.get("source") != "device":
            return  # a host harness report, or something else
        self.reports += 1
        for r in data.get("results", []):
            self.results.setdefault(f"{r.get('width')}/{r.get('case')}", []).append(r)
        for c in data.get("cards", []):
            self.cards.setdefault(f"{c.get('width')}/{c.get('case')}", []).append(
                {k: c.get(k) for k in ("verdict", "device", "image")})
        self.skipped.update(data.get("skipped") or {})

    def _batch(self, d):
        try:
            with open(os.path.join(d, "batch.json"), encoding="utf-8") as fh:
                batch = json.load(fh)
        except (OSError, ValueError) as e:
            self.problems.append(f"{d}/batch.json: {e}")
            return
        bid = batch.get("id") or os.path.basename(d)
        png = os.path.join(d, "vitro.png")
        dump = None
        vj = os.path.join(d, "vitro.json")
        if os.path.isfile(vj):
            try:
                with open(vj, encoding="utf-8") as fh:
                    dump = sha256_json(json.load(fh).get("dump"))
            except (OSError, ValueError) as e:
                self.problems.append(f"{vj}: {e}")
        entry = {"keys": card_keys(batch), "png": sha256_file(png) if os.path.isfile(png) else None, "dump": dump, "where": d}
        if bid in self.batches:
            self.problems.append(f"batch {bid} is in two folders: {self.batches[bid]['where']} and {d}")
        self.batches[bid] = entry


def compare(a, b):
    """{card key: [reasons]} for every card that differs between runs [a] and [b]."""
    out = {}

    def add(key, why):
        out.setdefault(key, []).append(why)

    for key in sorted(set(a.results) | set(b.results)):
        ra, rb = a.results.get(key), b.results.get(key)
        if ra is None:
            add(key, "only in B's results")
        elif rb is None:
            add(key, "only in A's results")
        elif ra != rb:
            fields = sorted({f for x, y in zip(ra, rb) for f in set(x) | set(y) if x.get(f) != y.get(f)}) or ["count"]
            add(key, f"results differ: {', '.join(fields)}")
    for key in sorted(set(a.cards) | set(b.cards)):
        ca, cb = a.cards.get(key), b.cards.get(key)
        if ca is None or cb is None:
            add(key, f"only in {'B' if ca is None else 'A'}'s cards")
        elif ca != cb:
            fields = sorted({f for x, y in zip(ca, cb) for f in x if x.get(f) != y.get(f)}) or ["count"]
            add(key, f"cards differ: {', '.join(fields)}")
    for bid in sorted(set(a.batches) | set(b.batches)):
        ba, bb = a.batches.get(bid), b.batches.get(bid)
        if ba is None or bb is None:
            for key in (bb or ba)["keys"]:
                add(key, f"batch {bid} only in {'B' if ba is None else 'A'}")
            continue
        whats = []
        if ba["png"] != bb["png"]:
            whats.append("vitro.png")
        if ba["dump"] != bb["dump"]:
            whats.append("Vitro dump")
        if ba["keys"] != bb["keys"]:
            whats.append("its cards")
        if whats:
            for key in sorted(set(ba["keys"]) | set(bb["keys"])):
                add(key, f"batch {bid}: {' and '.join(whats)} differ")
    for case in sorted(set(a.skipped) | set(b.skipped)):
        if a.skipped.get(case) != b.skipped.get(case):
            add(f"skipped/{case}", f"skipped: A {a.skipped.get(case)!r}, B {b.skipped.get(case)!r}")
    return out


def load_noise(path):
    with open(path, encoding="utf-8") as fh:
        text = fh.read()
    if text.lstrip().startswith("["):
        return set(json.loads(text))
    return {line.split("#", 1)[0].strip() for line in text.splitlines() if line.split("#", 1)[0].strip()}


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("a", help="the base run's folder")
    ap.add_argument("b", help="the other run's folder")
    ap.add_argument("--noise", help="cards to leave out: one width/case per line, or a JSON list")
    ap.add_argument("--write-noise", help="write the differing cards' keys here (to make a noise list from two base runs)")
    args = ap.parse_args(argv)
    a, b = Run(args.a), Run(args.b)
    problems = a.problems + b.problems
    for p in problems:
        sys.stdout.write(f"problem: {p}\n")
    if any("no device report.json" in p for p in problems):
        return 2
    noise = load_noise(args.noise) if args.noise else set()
    diffs = compare(a, b)
    if args.write_noise:
        with open(args.write_noise, "w", encoding="utf-8", newline="\n") as fh:
            fh.write(f"# Cards that differ between {args.a} and {args.b} (compare_device_runs.py).\n")
            fh.writelines(f"{k}\n" for k in sorted(diffs))
    real = {k: v for k, v in diffs.items() if k not in noise}
    ignored = len(diffs) - len(real)
    sys.stdout.write(f"A: {len(a.results)} cards in {a.reports} report(s), {len(a.batches)} batches. "
                     f"B: {len(b.results)} cards in {b.reports} report(s), {len(b.batches)} batches.\n")
    for key in sorted(real):
        sys.stdout.write(f"{key}: {'; '.join(real[key])}\n")
    tail = f" ({ignored} more on the noise list)" if ignored else ""
    sys.stdout.write(f"{len(real)} card(s) differ{tail}.\n" if real else f"No card differs{tail}.\n")
    return 1 if real else 0


if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
"""Files Vitro's parity differences as GitHub issues, one per family of cases that share a cause.

What it touches: reads parity report folders (report.json and img/, the host harness's and the device run's, the same
ones summary.py reads) and the corpus (open.json, device-known.json, corpus/<case>.json). It prints Markdown (for a
job summary) and writes nothing else. With --apply it also files issues and comments through `gh` (GH_TOKEN with
`issues: write`); with --write-open-json it relinks open.json entries to the issues it filed, and with
--write-device-known it gives device-known.json's unlinked checks their family's issue. With --apply and
--strips-branch it pushes the HA | Vitro | diff strips those issues and comments show to that branch, one commit under
<run id>/, with plain git (STRIPS_TOKEN, `contents: write`); it never creates the branch and never force-pushes. No
device, no HA.

    python3 tools/vitro-parity/report_issues.py <report dir>...            # dry run: what it would file or comment
    python3 tools/vitro-parity/report_issues.py <report dir>... --apply    # files them (CI: pushes to main, nightly)

A report dir is a folder with report.json, or any folder above such folders (a downloaded artifact, the device run's
shards): every report.json under it is read.

The host harness's findings are structural (card count, bounds, font size, text position, texts), keyed `<frame>/<case>`; the device
run's are visual, keyed `<width>/<case>` (`w320/tile-light`: the card's width on the device canvas, or `view`).

A family is one source (host or device), one card type (custom: dropped; a Bubble Card's card_type; a generic
transition, such as an entity that disappears, is one subject across cards), one route (native or island), one failing
check (the one that fails worst) and one band of how far over its threshold it is (slight under 2×, clear under 5×,
far beyond). Each family is filed once. A family is linked to an issue when one of its cases is in open.json (a host case) or
device-known.json (a device case) with an `issue`, when an open issue carries the reporter's marker for its key, or when an open "Vitro parity" issue filed by
hand names one of its cases; it then gets a comment only when the run shows a case that issue doesn't know yet, or a
case worse than what was recorded for it. A device case device-known.json links to a hand-filed issue labeled
parity-keep-open (one that holds cases on purpose, such as the cases where the reference draws wrong) goes to that
issue ahead of its family's marker, and no longer holds its old family's issue open. Otherwise it's left alone. Only
regressions (including unlisted borderline differences) and open bugs are looked at:
known drift (baseline.json), errors and cases without a reference aren't filed. Cases from a local corpus are never
filed. A device case an issue recorded before the device run dropped its panel frames (`s1/<case>`) counts as known
at every width.

--split '#1077' treats open.json's links to that issue as not there, so its cases group into their own families: the
family with most of them keeps the issue (the reporter adds its marker in a comment) and the rest are filed new; with
--write-open-json the entries move to the new issues (their measures stay as they are).

It closes what a run shows fixed, as completed with a comment that links the run: an issue the reporter filed for a
device family once every case it recorded draws as a match in a complete device run (every shard's manifest and report
there, none with a card that failed or couldn't be compared, and the whole corpus drawn: a pull request's run of
selected cases never closes one), and a "Vitro parity" issue open.json pointed at in its
git history but no longer does (nor baseline.json names it). Nothing closes that this run's families still link to, or
when more than --max-close would (a broken run). A closed reporter-filed issue whose family fails again is reopened
with a comment instead of filed twice; one closed as not planned or a duplicate is left alone.
"""
import argparse
import base64
import glob
import shlex
import json
import os
import re
import subprocess
import sys
import tempfile
import time

HERE = os.path.dirname(os.path.abspath(__file__))
REPO_ROOT = os.path.dirname(os.path.dirname(HERE))
PARITY = os.path.join(REPO_ROOT, "engines", "engine-vitro", "src", "test", "parity")

MARKER = "vitro-parity-family"
STATE = "vitro-parity-state"
CLOSED = "vitro-parity-closed"  # in the reporter's closing comment: not a hand-written mention
MARKER_RE = re.compile(r"<!--\s*" + MARKER + r":\s*(.+?)\s*-->")
CLOSED_RE = re.compile(r"<!--\s*" + CLOSED + r"\b")
STATE_RE = re.compile(r"<!--\s*" + STATE + r":\s*(\{.*?\})\s*-->", re.S)

# The host harness's thresholds (Threshold in ParityModel.kt), structure only, and how much worse a known case may get
# before the harness calls it a regression (ParityBaseline's slack in ParityReport.kt). test_report_issues checks both
# against the Kotlin.
HOST_THRESHOLD = {"bounds": 3.0, "position": 8.0, "font": 1.0, "texts": 0, "text-extra": 0}
# The device run's gates (ParityGates.kt on the device run): ink share, worst square's SSIM, a text's weight and width.
DEVICE_GATES = {"ink": 0.15, "shape": 0.50, "region": 0.05, "stray": 0.10, "weight": 0.06, "width": 0.03, "size": 2.0,
                "chrome-pos": 2.0, "chrome-color": 0.05, "overflow": 1.0}
CLEAR_MARGIN = 1.3  # matches DeviceParityReportTest.CLEAR_MARGIN: borderline ceiling for "level": "borderline" entries
DEVICE_KNOWN_META = ("level",)
# How much worse (in each check's own unit, larger is worse) a recorded case may get before it's news.
SLACK = {"pixels": 0.02, "region": 0.02, "stray": 0.02, "bounds": 1.0, "font": 0.5, "texts": 0.5, "cards": 0.5, "ink": 0.02,
         "shape": 0.05, "weight": 0.02, "width": 0.01, "size": 1.0, "chrome-pos": 1.0, "chrome-color": 0.02,
         "overflow": 1.0, "text-missing": 0.5, "text-extra": 0.5, "text-cut": 0.5, "text-chars": 0.5, "text-wrap": 0.5, "text-color": 4.0, "text": 0.5}
UNBOUNDED = 1e9  # an infinite bounds Δ (a card one side lacks), as JSON can hold it

# The panel frames the device run drew at before it drew every card at a spread of widths: an issue's record of
# `s1/<case>` is that case at every width now (a one-time mapping, so no family is filed or commented again for it).
LEGACY_FRAMES = ("s1", "tablet", "mirror")

# Transitions the transitions generator makes for every card: one cause across card types.
GENERIC_TRANSITIONS = ("added-to-removed", "removed-to-added", "available-to-unavailable", "unavailable-to-available")

# Checks that come from how the two engines set type (font, weight, letter spacing), not from one card: their families
# group every card type, per source and band, and the issue lists the card types.
TYPESETTING = ("weight", "width")
ALL_CARDS = "all-cards"

# The device run's families are one per card type (maintainer, 2026-11-30): `device · <route> · <subject>`, every check
# its cards fail at every width in one issue, so 2,500 differing cards file about a hundred issues, not three hundred.
# A card that fails on text weight or width alone stays in its typesetting family (one cause across card types).
CARD = "card"

# Categorical checks rank first (a missing card or text is the cause, whatever the pixels say), in this order.
CATEGORICAL = ("cards", "texts", "text-missing", "text-extra", "text-cut", "text-chars", "text-wrap", "text")

CHECK_WORDS = {
    "pixels": "pixels", "region": "region color", "stray": "stray color", "bounds": "card bounds", "font": "font size", "position": "text position", "texts": "texts found",
    "cards": "card count", "ink": "ink", "shape": "shape (SSIM)", "weight": "text weight", "width": "text width",
    "size": "text size", "chrome-pos": "chrome position", "chrome-color": "chrome color",
    "overflow": "overflow past the card", "text-missing": "text missing", "text-extra": "extra text", "text-cut": "text cut",
    "text-chars": "text characters", "text-wrap": "line breaks", "text-color": "text color", "text": "text",
}


# ---------------------------------------------------------------------------------------------------------------- input

class Finding:
    """One case's difference in one report: which checks fail and by how much (each check's badness: larger is worse)."""

    def __init__(self, source, frame, case, status, checks, shown, image, reasons, report_dir):
        # [frame]: the host's panel (s1), or the device's card width (w320, view): the key's first part.
        self.source, self.frame, self.case, self.status = source, frame, case, status
        self.checks = checks          # check -> badness, only the failing ones
        self.shown = shown            # check -> text for the issue ("9.1% > 2.0%")
        self.image = image            # absolute path of the HA | Vitro | diff strip, or None
        self.reasons = reasons
        self.report_dir = report_dir
        self.primary = primary(source, checks)
        self.card = None              # the case's own subject (its card type), set when grouped
        self.slot_delta = 0           # Vitro's card slots minus HA's, signed (the harness's slotDelta)
        self.weight_tol = DEVICE_GATES["weight"]  # short-run weight tolerance from card["device"]["weightTol"]

    @property
    def key(self):
        return f"{self.frame}/{self.case}"

    @property
    def badness(self):
        return self.checks[self.primary]


def ratio(source, check, badness):
    """How far over its threshold a check is (1 = at it)."""
    if source == "host":
        if check in ("cards", "texts"):
            return badness
        if check == "text-color":
            return badness / 16.0
        return badness / (DEVICE_GATES[check] if check == "stray" else HOST_THRESHOLD[check])
    if check.startswith("text") or check == "cards":
        return badness
    if check == "shape":
        return badness / (1 - DEVICE_GATES["shape"])
    return badness / DEVICE_GATES[check]


def primary(source, checks):
    for c in CATEGORICAL:
        if c in checks:
            return c
    return max(checks, key=lambda c: (ratio(source, c, checks[c]), c))


def band(source, check, badness):
    if check in ("cards", "texts") or (check.startswith("text") and check != "text-color"):
        return "one" if badness <= 1 else "several"
    r = ratio(source, check, badness)
    return "slight" if r < 2 else "clear" if r < 5 else "far"


def pct(v):
    return f"{v * 100:.1f}%"


def host_checks(r, threshold):
    """The host harness's failing checks for one result, from its numbers (ParityMeasure.over in ParityReport.kt):
    structure (card count, bounds, font size, text position, texts missing and extra) and a color one side lacks. The rest
    of its pixels is shown, never judged."""
    if "pixelTolerant" not in r:
        return {}, {}
    t = dict(HOST_THRESHOLD, **{k: v for k, v in threshold.items() if k in HOST_THRESHOLD})
    if "missingText" in threshold:
        t["texts"] = threshold["missingText"]
    if "extraText" in threshold:
        t["text-extra"] = threshold["extraText"]
    checks, shown = {}, {}
    ha, vi = len(r.get("slotsHa") or []), len(r.get("slotsVitro") or [])
    checks["_slots"] = vi - ha  # carried to the Finding, not a check (load() takes it off)
    if ha != vi:
        checks["cards"] = abs(vi - ha)
        shown["cards"] = f"HA {ha}, Vitro {vi}"
    bounds = UNBOUNDED if r.get("bounds") is None else r["bounds"]
    if bounds > t["bounds"]:
        checks["bounds"] = bounds
        shown["bounds"] = f"Δ{'∞' if bounds >= UNBOUNDED else f'{bounds:.1f}'} px > {t['bounds']:.0f}"
    if r.get("fontDelta", 0) > t["font"]:
        checks["font"] = r["fontDelta"]
        shown["font"] = f"Δ{r['fontDelta']:.1f} px > {t['font']:.0f}"
    # positionDelta includes raw offsets due to font advances and slot reflow, even in old reports.
    if r.get("placementDelta", 0) > HOST_THRESHOLD["position"]:
        checks["position"] = r["placementDelta"]
        shown["position"] = f"Δ{r['placementDelta']:.1f} px > {HOST_THRESHOLD['position']:.0f}"
    missing = r.get("missingTexts") or []
    if len(missing) > t["texts"]:
        checks["texts"] = len(missing)
        shown["texts"] = f"{len(missing)} missing: " + ", ".join(f"“{m[:40]}”" for m in missing[:3])
    # Text only Vitro shows (#1814), as the device run's text-extra.
    extra = r.get("extraTexts") or []
    if len(extra) > t["text-extra"]:
        checks["text-extra"] = len(extra)
        shown["text-extra"] = f"{len(extra)} extra: " + ", ".join(f"“{m[:40]}”" for m in extra[:3])
    # A text HA and Vitro break into lines differently (#2589, ParityMeasure.wrapBreaks): no threshold takes it in.
    wraps = [t["wrap"] for t in r.get("texts") or [] if t.get("wrap")]
    if wraps:
        checks["text-wrap"] = len(wraps)
        shown["text-wrap"] = f"{len(wraps)} break differently: " + "; ".join(w[:120] for w in wraps[:2])
    # A color one side lacks (ColorCheck.kt), the one thing about looks the host judges: named only where it failed.
    if r.get("strayColor"):
        checks["stray"] = r["stray"]
        shown["stray"] = r["strayColor"]
    if r.get("textColor"):
        checks["text-color"] = r.get("textColorDelta", 17)
        shown["text-color"] = r["textColor"]
    return checks, shown


TEXT_KINDS = (("not in Vitro", "text-missing"), ("extra in Vitro", "text-extra"), ("cut differently", "text-cut"),
              ("shows other characters", "text-chars"))


def device_checks(card, reasons):
    """The device run's failing gates for one card (Gates.failures and Card.finding in DeviceParityReportTest.kt)."""
    checks, shown = {}, {}
    for x in reasons:
        if "card slot" in x or "draws a card" in x:
            m = re.search(r"(\d+) card slot\(s\), Vitro (\d+)", x)
            checks["cards"] = abs(int(m.group(2)) - int(m.group(1))) if m else 1
            shown["cards"] = x
    g = (card or {}).get("device") or {}
    if g:
        if g.get("ink", 0) > DEVICE_GATES["ink"]:
            checks["ink"] = g["ink"]
            shown["ink"] = f"{pct(g['ink'])} > {pct(DEVICE_GATES['ink'])}"
        if g.get("region") is not None and g["region"] > DEVICE_GATES["region"]:
            checks["region"] = g["region"]
            shown["region"] = f"Δ{g['region']:.2f} > {DEVICE_GATES['region']:.2f}"
        # One wrong color is one check: `stray` only where the region color passes (Gates.strayAlone).
        elif g.get("stray", 0) > DEVICE_GATES["stray"]:
            checks["stray"] = g["stray"]
            shown["stray"] = f"Δ{g['stray']:.2f} > {DEVICE_GATES['stray']:.2f}"
        if g.get("ssim") is not None and g["ssim"] < DEVICE_GATES["shape"]:
            checks["shape"] = 1 - g["ssim"]
            shown["shape"] = f"SSIM {g['ssim']:.2f} < {DEVICE_GATES['shape']:.2f}"
        for k in ("weight", "width"):
            v = g.get(k)
            # A run of a few glyphs has a wider weight gate of its own (DeviceParityReportTest.weightTolerance).
            gate = (g.get("weightTol") or DEVICE_GATES[k]) if k == "weight" else DEVICE_GATES[k]
            if v is not None and abs(v) > gate:
                checks[k] = abs(v)
                shown[k] = f"{v * 100:+.1f}% (“{(g.get(k + 'Text') or '')[:30]}”), past ±{pct(gate)}"
        if g.get("size") is not None and g["size"] > DEVICE_GATES["size"]:
            checks["size"] = g["size"]
            shown["size"] = f"Δ{g['size']:.1f} px > {DEVICE_GATES['size']:.0f}"
        chrome_missing = g.get("chromeMissing") or []
        if chrome_missing or (g.get("chromePos") is not None and g["chromePos"] > DEVICE_GATES["chrome-pos"]):
            checks["chrome-pos"] = UNBOUNDED if chrome_missing else g["chromePos"]
            shown["chrome-pos"] = "; ".join(chrome_missing[:2]) if chrome_missing else (
                f"Δ{g['chromePos']:.1f} px ({g.get('chromePosName') or 'chrome'}) > {DEVICE_GATES['chrome-pos']:.1f}")
        if g.get("chromeColor") is not None and g["chromeColor"] > DEVICE_GATES["chrome-color"]:
            checks["chrome-color"] = g["chromeColor"]
            shown["chrome-color"] = f"Δ{g['chromeColor']:.2f} ({g.get('chromeColorName') or 'chrome'}) > {DEVICE_GATES['chrome-color']:.2f}"
        # The card's own overflow past its crop's margin, against HA's (CardOverflow.kt): device px, past 1 fails (one is
        # two engines rounding the same half-pixel edge, #3082).
        if g.get("overflow") is not None and g["overflow"] > DEVICE_GATES["overflow"]:
            checks["overflow"] = g["overflow"]
            shown["overflow"] = f"Δ{g['overflow']:.1f} device px ({g.get('overflowSide') or 'a side'}) > {DEVICE_GATES['overflow']:.0f}"
        problems = g.get("textProblems") or []
    else:
        # No numbers (an older report): the gates' names from the reasons, at the threshold.
        problems = [x for x in reasons if any(x.startswith(p) for p, _ in TEXT_KINDS)]
        for x in reasons:
            for word, check in (("ink ", "ink"), ("shape SSIM ", "shape"), ("weight ", "weight"), ("width ", "width"), ("size Δ", "size")):
                if x.startswith(word):
                    checks[check] = 1 - DEVICE_GATES["shape"] if check == "shape" else DEVICE_GATES[check]
                    shown[check] = x
    by_kind = {}
    for p in problems:
        kind = next((c for w, c in TEXT_KINDS if p.startswith(w)), "text")
        by_kind.setdefault(kind, []).append(p)
    for kind, ps in by_kind.items():
        checks[kind] = len(ps)
        shown[kind] = "; ".join(ps[:2]) + (f"; and {len(ps) - 2} more" if len(ps) > 2 else "")
    return checks, shown


def report_files(paths):
    out = []
    for p in paths:
        if os.path.isfile(os.path.join(p, "report.json")):
            out.append(os.path.join(p, "report.json"))
        else:
            out += sorted(glob.glob(os.path.join(p, "**", "report.json"), recursive=True))
    return out


def load(paths, corpus_dir=PARITY):
    """Every regression and open bug in the reports under [paths], as Findings, and what was read."""
    findings, seen = [], {"host": 0, "device": 0, "reports": 0}
    for path in report_files(paths):
        with open(path, encoding="utf-8") as fh:
            rep = json.load(fh)
        d = os.path.dirname(path)
        source = "device" if "cards" in rep else "host"
        seen["reports"] += 1
        cards = {(c.get("width") or rep.get("frame"), c["case"]): c for c in rep.get("cards", [])}
        for r in rep.get("results", []):
            seen[source] += 1
            status = r.get("status")
            if status == "borderline":
                status = "regression"
            if status not in ("regression", "open"):
                continue
            if r.get("corpus", "committed") != "committed":
                continue  # a local corpus is a real home: never filed
            reasons = r.get("reasons") or []
            if source == "host":
                checks, shown = host_checks(r, case_json(corpus_dir, r["case"]).get("threshold") or {})
                card = None
            else:
                card = cards.get((r.get("width") or r.get("frame"), r["case"]))
                checks, shown = device_checks(card, reasons)
            slots = checks.pop("_slots", 0)
            if not checks:
                continue
            img = os.path.join(d, r["image"]) if r.get("image") else None
            f = Finding(source, r.get("width") or r["frame"], r["case"], status, checks, shown,
                        img if img and os.path.isfile(img) else None, reasons, d)
            f.slot_delta = slots
            if source == "device":
                f.weight_tol = ((card or {}).get("device") or {}).get("weightTol") or DEVICE_GATES["weight"]
            findings.append(f)
    return findings, seen


_CASES = {}


def case_json(corpus_dir, case):
    k = (corpus_dir, case)
    if k not in _CASES:
        p = os.path.join(corpus_dir, "corpus", case + ".json")
        try:
            with open(p, encoding="utf-8") as fh:
                _CASES[k] = json.load(fh)
        except (OSError, ValueError):
            _CASES[k] = {}
    return _CASES[k]


def subject(corpus_dir, case):
    """What a case draws, for its family: the card type, a Bubble Card's card_type, or a generic transition."""
    if case.startswith("t-"):
        for t in GENERIC_TRANSITIONS:
            if case.endswith("-" + t):
                return "transition:" + t
    if case.startswith("x-"):
        # A combination (combos.py: x-<container>-<child>-<cardmod|plain>-<theme>): the container and card_mod are the
        # cause, whatever the theme.
        parts = case[2:].rsplit("-", 2)
        if len(parts) == 3:
            return f"combo:{parts[0]}:{parts[1]}"
    c = case_json(corpus_dir, case)
    card = c.get("card")
    if isinstance(card, dict) and card.get("type"):
        t = str(card["type"]).removeprefix("custom:")
        if c.get("route") == "island" and str(card["type"]).startswith("custom:"):
            # An island draws the card with its own code in a web page: what differs comes from that page (its fonts,
            # HA's variables, its size), shared by every card of the package, so the package is the subject.
            return "package:" + t.split("-", 1)[0]
        if t == "bubble-card" and card.get("card_type"):
            t += ":" + str(card["card_type"])
        return t
    view = c.get("view_config")
    if isinstance(view, dict):
        return "view:" + str(view.get("type") or "masonry")
    panel = c.get("panel")
    if isinstance(panel, str) and panel.startswith("/"):
        return "panel:" + panel.lstrip("/").split("?", 1)[0].split("/", 1)[0]
    if case.startswith(("d-", "r-")):
        return "dashboard"
    return "case:" + case


def route(corpus_dir, case):
    return case_json(corpus_dir, case).get("route") or "native"


# ------------------------------------------------------------------------------------------------------------- families

class Family:
    def __init__(self, key, source, subject, route, check, band):
        self.key, self.source, self.subject, self.route, self.check, self.band = key, source, subject, route, check, band
        self.findings = []
        self.part = None

    def sorted(self):
        return sorted(self.findings, key=lambda f: (-f.badness, f.key))

    @property
    def cases(self):
        return [f.key for f in self.findings]


def family_key(source, subj, rt, check, bnd):
    return " · ".join((source, rt, subj, check, bnd))


def families(findings, corpus_dir=PARITY, part=lambda f: None):
    """The findings grouped into families. [part] keeps some apart under the same key (a catch-all being split)."""
    out = {}
    for f in findings:
        subj, rt = subject(corpus_dir, f.case), route(corpus_dir, f.case)
        f.card = subj
        if f.primary in TYPESETTING and (f.source == "host" or set(f.checks) <= set(TYPESETTING)):
            subj, rt = ALL_CARDS, "all"
        if f.source == "device" and subj != ALL_CARDS:
            k, check, b = " · ".join((f.source, rt, subj)), CARD, ""
        else:
            check, b = f.primary, band(f.source, f.primary, f.badness)
            k = family_key(f.source, subj, rt, check, b)
        g = (k, part(f))
        if g not in out:
            out[g] = Family(k, f.source, subj, rt, check, b)
            out[g].part = g[1]
        out[g].findings.append(f)
    return sorted(out.values(), key=lambda fam: (-len(fam.findings), fam.key, fam.part or 0))


def card_types(fam, fs=None):
    """The card types in a family, most cases first: [(name, count)]."""
    counts = {}
    for f in fs or fam.findings:
        counts[f.card] = counts.get(f.card, 0) + 1
    return [(card_name(c), n) for c, n in sorted(counts.items(), key=lambda x: (-x[1], x[0]))]


def card_name(subj):
    if subj == ALL_CARDS:
        return "Cards of every type"
    if subj.startswith("transition:"):
        t = subj.split(":", 1)[1]
        return {"added-to-removed": "A card whose entity disappears",
                "removed-to-added": "A card whose entity appears",
                "available-to-unavailable": "A card whose entity becomes unavailable",
                "unavailable-to-available": "A card whose entity comes back"}.get(t, t)
    if subj.startswith("combo:"):
        # combo:<container>-<child>:<cardmod|plain>, as combos.py names them
        _, kc, mod = subj.split(":", 2)
        container, _, child = kc.rpartition("-")
        what = "an island card" if child == "island" else f"a {child}"
        return f"{(container or kc).replace('-', ' ').capitalize()} holding {what}{' with card_mod' if mod == 'cardmod' else ''}"
    if subj.startswith("view:"):
        return f"The {subj[5:]} view"
    if subj == "dashboard":
        return "A whole dashboard"
    if subj.startswith("case:"):
        return f"`{subj[5:]}`"
    if subj.startswith("package:"):
        p = subj.split(":", 1)[1]
        return {"mushroom": "Mushroom card", "bubble": "Bubble Card", "button": "button-card"}.get(p, f"{p} card")
    if subj.startswith("bubble-card:"):
        return f"Bubble Card ({subj.split(':', 1)[1] or 'no card_type'})"
    words = subj.replace("-card", "").replace("-", " ").strip()
    name = words[:1].upper() + words[1:]
    if words.startswith("mushroom"):
        name = "Mushroom" + name[len("mushroom"):]
    return name + " card"


def title(fam):
    """A short plain title: which card, what goes wrong, roughly how much."""
    where = " (device)" if fam.source == "device" else ""
    if fam.subject == ALL_CARDS:
        what = {"weight": "bolder or lighter", "width": "wider or narrower"}[fam.check]
        how = {"slight": "slightly ", "clear": "clearly ", "far": "far "}.get(fam.band, "")
        return f"Vitro parity{where}: text drawn {how}{what} than HA's, across {len(card_types(fam))} card types"
    name = card_name(fam.subject)
    if fam.route == "island":
        name += " in an island"
    if fam.check == CARD:
        return f"Vitro parity{where}: {name} differs from HA's"
    how = {"slight": "slightly", "clear": "clearly", "far": "far"}.get(fam.band, "")
    what = {
        "cards": "draws a different number of cards than HA",
        "texts": "leaves out text HA shows" if fam.band == "one" else "leaves out several texts HA shows",
        "pixels": f"looks {how} different from HA's" if fam.band != "far" else "looks very different from HA's",
        "region": f"has an area colored {how} differently from HA's",
        "stray": "has a color HA's doesn't have there, or lacks one",
        "bounds": "is a few px off HA's size or place" if fam.band == "slight" else
                  "has a different size or place than HA's" if fam.band == "clear" else "is far off HA's size or place",
        "font": "draws its text at another size than HA",
        "position": "puts text in a different place than HA",
        "ink": f"draws {how} different shapes than HA (ink)",
        "shape": f"draws a shape {how} unlike HA's",
        "weight": "draws text bolder or lighter than HA",
        "width": "draws text wider or narrower than HA",
        "size": "draws its text at another size than HA",
        "text-missing": "leaves out text HA shows",
        "text-extra": "shows text HA doesn't",
        "text-cut": "cuts a long text at another character than HA",
        "text-chars": "shows other characters than HA",
        "text-wrap": "breaks a text into lines differently from HA",
        "text-color": "draws a text in another color than HA",
        "text": "shows its text differently from HA",
    }[fam.check]
    return f"Vitro parity{where}: {name} {what}"


# ---------------------------------------------------------------------------------------------------------------- links

def read_open_json(path, failed=None):
    """open.json's entries; {} when it can't be read (or [failed] when given: closing needs to tell the two apart)."""
    try:
        with open(path, encoding="utf-8") as fh:
            return {k: v for k, v in json.load(fh).items() if not k.startswith("_") and isinstance(v, dict)}
    except (OSError, ValueError, AttributeError):
        return {} if failed is None else failed


def is_clear_check(check, badness, weight_tol=None):
    """Whether a device check is past its gate by CLEAR_MARGIN (mirrors Gates.checks(clear = true) in Kotlin)."""
    if check == "cards" or check.startswith("text"):
        return True
    if check == "shape":
        return badness > (1 - DEVICE_GATES["shape"]) * CLEAR_MARGIN
    if check == "weight":
        return badness > (weight_tol or DEVICE_GATES["weight"]) * CLEAR_MARGIN
    if check == "chrome-pos":
        return badness >= UNBOUNDED or badness > DEVICE_GATES["chrome-pos"] * CLEAR_MARGIN
    return badness > DEVICE_GATES[check] * CLEAR_MARGIN


def device_entries(known, findings):
    """device-known.json's links in open.json's shape, for the device findings: links by card key (preferring the
    primary or a tripped check, then any listed check's issue on that card, since a card-type issue covers all checks).
    A borderline-ceiling entry (`"level": "borderline"`) marks the link `escalated` when any failing check is unlisted
    or past CLEAR_MARGIN, and any other entry (no level, or `"scoped"`) marks it `escalated` when any failing check is
    unlisted (#2340, #4070), so plan() reports it on the issue."""
    out = {}
    for f in findings:
        if f.source != "device":
            continue
        raw = known.get(f.key) or {}
        e = {c: v for c, v in raw.items() if c not in DEVICE_KNOWN_META}
        # A check that names no issue yet ("") links nothing: an entry with it would read as an issue that
        # tracks the case, with no number to compare the case's measures against, and a case that got worse (or is
        # new) would never be news.
        n = (e.get(f.primary) if issue_number(e.get(f.primary)) else
             next((v for c, v in sorted(e.items()) if c in f.checks and issue_number(v)), None) or
             next((v for _, v in sorted(e.items()) if issue_number(v)), None))
        if n:
            entry = {"issue": n}
            level = raw.get("level")
            if level == "borderline":
                excused = {c for c, v in e.items() if issue_number(v)}
                if any(c not in excused or is_clear_check(c, v, f.weight_tol) for c, v in f.checks.items()):
                    entry["escalated"] = True
            elif level in (None, "scoped"):
                excused = {c for c, v in e.items() if issue_number(v)}
                if any(c not in excused for c in f.checks):
                    entry["escalated"] = True
            out[f.key] = entry
    return out


def closed_known(device_known, issues, lookup):
    """{issue number: its cards} for each issue device-known.json names that is closed: the difference is fixed and the
    entry can go, or it isn't and nobody tracks it (#4070). One closed as not planned is a difference people decided to
    live with, so its entry stays and isn't listed. [lookup] loads an issue that isn't in [issues], None when it can't."""
    cards = {}
    for key, e in device_known.items():
        for n in {issue_number(v) for c, v in e.items() if c not in DEVICE_KNOWN_META} - {None}:
            cards.setdefault(n, []).append(key)
    named = {n: issues.get(n) or lookup(n) for n in sorted(cards)}
    return {n: sorted(cards[n]) for n, issue in named.items()
            if issue is not None and not issue.is_open and issue.state_reason.upper() != "NOT_PLANNED"}


def closed_known_markdown(closed, limit=5):
    if not closed:
        return ""
    lines = ["", "### Known differences whose issue is closed", "",
             "`device-known.json` still excuses these cards. Drop an entry whose card passes; one that still differs needs an open issue.", "",
             "| Issue | Cards |", "|---|---|"]
    for n, cards in closed.items():
        lines.append(f"| #{n} | " + ", ".join(f"`{k}`" for k in cards[:limit]) + (f" and {len(cards) - limit} more" if len(cards) > limit else "") + " |")
    return "\n".join(lines) + "\n"


def legacy_keys(f):
    """The keys an issue recorded a device case under before the run dropped its panel frames (`s1/<case>`)."""
    return [f"{fr}/{f.case}" for fr in LEGACY_FRAMES] if f.source == "device" else []


def issue_number(s):
    m = re.match(r"^#?(\d+)$", str(s or "").strip())
    return int(m.group(1)) if m else None


def open_record(entry):
    """What open.json recorded for a host case, in the reporter's units: every structural check, with the harness's
    defaults for an omitted measure (ParityOpen and ParityBaseline read 0), and the signed card-slot delta. An older
    entry's pixel and region aren't judged any more, so they aren't read."""
    b = entry.get("bounds", 0)
    return {"position": 0, "bounds": UNBOUNDED if isinstance(b, str) else (b or 0), "font": entry.get("font", 0) or 0,
            "texts": entry.get("missingText", 0) or 0, "text-extra": entry.get("extraText", 0) or 0,
            "slotDelta": entry.get("slotDelta", 0) or 0}


def merge_records(a, b):
    """Two records as one: the worse of each measure, and the card-slot delta [b] records, [b] being the later one
    (a comment after the issue's body, the reporter's records after open.json's). A delta isn't better or worse, only
    different, so the latest one reported is the one an unchanged run matches. Either may be None (known, no numbers)."""
    if a is None or b is None:
        return a if b is None else b
    out = dict(a)
    for c, v in b.items():
        out[c] = v if c == "slotDelta" else max(v, out.get(c, v))
    return out


# An issue with this label is never closed by the reporter, as fixed or as a duplicate: one a maintainer keeps open by
# hand because no run checks it yet (the device run doesn't draw More Info, for one).
KEEP_OPEN = "parity-keep-open"


class Issue:
    def __init__(self, number, title="", body="", comments=(), is_open=True, bot=False, state_reason="", labels=()):
        self.number, self.title, self.body, self.is_open = number, title, body, is_open
        self.labels = set(labels)
        self.keep_open = KEEP_OPEN in self.labels
        self.state_reason = (state_reason or "").upper()
        # Filed by the reporter: a bot (the job's token or the reports app) wrote it, and its body opens with the
        # marker. A hand-filed issue the reporter commented on carries the marker in a comment only. One whose body
        # opens with the marker but that a person's account filed (the reporter run by hand with --apply) is the
        # reporter's text, never closed by it: plan_closes says so (by_hand).
        self.reporter_body = bool(re.match(r"\s*<!--\s*" + MARKER + r":", body or ""))
        self.filed_by_reporter = bool(bot) and self.reporter_body
        self.comments = list(comments)
        texts = [body] + [c.get("body", "") for c in self.comments]
        self.keys = {m for t in texts for m in MARKER_RE.findall(t)}
        self.state = {}    # family key -> {case: {check: worst recorded}}, from the blocks that link a family here
        self.records = {}  # case -> {check: worst recorded}, from every block
        for t in texts:
            for s in STATE_RE.findall(t):
                try:
                    st = json.loads(s)
                except ValueError:
                    continue
                key = st.get("key", "")
                # A block with "link": false records cases worse on this issue for a family linked elsewhere.
                cases = self.state.setdefault(key, {}) if st.get("link", True) else {}
                for c, v in (st.get("cases") or {}).items():
                    if not isinstance(v, dict):  # an earlier state: the family's own check only
                        v = {} if v is None else {key_check(key): v}
                    cases[c] = merge_records(cases.get(c), v)
                    self.records[c] = merge_records(self.records.get(c), v)
        # The newest run the reporter's own texts on it link (a run ID only grows): a run older than that one (a rerun,
        # a run that waited) neither closes nor reopens it from its older reports.
        self.latest_run = max((int(n) for t in texts if MARKER_RE.search(t) or STATE_RE.search(t) or CLOSED_RE.search(t)
                               for n in re.findall(r"/actions/runs/(\d+)", t)), default=0)
        # A hand-filed parity issue names its cases in backticks; the reporter's issues carry a state instead. Which
        # run found it: the device run's issues say so ("device parity run", or "(device)" in the title).
        self.source = "device" if re.search(r"device parity run|\(device\)", title + "\n" + body, re.I) else "host"
        # Read from every hand-written text, before and after the reporter comments; its own (with a marker) carry
        # their cases in the state instead.
        self.mentions = set()
        if title.lower().startswith("vitro parity"):
            for t in texts:
                if MARKER_RE.search(t) or STATE_RE.search(t) or CLOSED_RE.search(t):
                    continue  # the reporter's own, a record-only or closing comment too
                for tok in re.findall(r"`([a-z0-9][a-z0-9_./-]*)`", t):
                    self.mentions.add(tok.split("/", 1)[1] if tok.count("/") == 1 else tok)


    def record(self, case):
        """Everything the reporter recorded for a case on this issue, under any family key, or None."""
        return self.records.get(case)

    @property
    def reopenable(self):
        """A closed issue the reporter filed and nobody closed as not planned or a duplicate: a family of it that
        fails again reopens it."""
        return not self.is_open and self.filed_by_reporter and self.state_reason not in ("NOT_PLANNED", "DUPLICATE")

    def recorded_cases(self):
        """The cases the blocks that link a family here recorded, any band: what a closing run has to see pass."""
        return sorted({c for cases in self.state.values() for c in cases})


def key_check(key):
    parts = key.split(" · ")
    return parts[3] if len(parts) == 5 else ""


def holds(issues, n):
    """Whether issue [n] holds device cases on purpose: an open, hand-filed issue labeled parity-keep-open, such as
    "Vitro parity: cases where the reference draws wrong". A case device-known.json links to one belongs there, not to
    the family its card type or transition puts it in."""
    i = issues.get(n)
    return i is not None and i.is_open and i.keep_open and not i.filed_by_reporter


def held_part(f, open_entries, issues):
    """The holding issue ([holds]) device-known.json links a device finding to, which keeps it apart from its family, or
    None."""
    n = issue_number((open_entries.get(f.key) or {}).get("issue"))
    return n if f.source == "device" and holds(issues, n) else None


def link(fam, open_entries, issues, split):
    """The issue a family belongs to, and how it was found (marker, open.json or mention), or (None, None).

    A family kept apart for a holding issue ([held_part]) is that issue's. Otherwise the reporter's own issue for the
    family's key comes first; otherwise the issue most of its cases link to in open.json; otherwise the hand-filed
    parity issue that names most of them. A closed issue (one the reporter filed: the only closed ones [issues] holds)
    links by its marker or recorded cases alone, after every open one."""
    if fam.part is not None and fam.part not in split and holds(issues, fam.part):
        return fam.part, "open.json"
    # Open issues first (marker, recorded cases, open.json / device-known.json, mention); closed reporter issues come
    # only after every open one so open entries in device-known.json never spuriously reopen a closed family issue.
    for i in sorted(issues.values(), key=lambda i: i.number):
        if i.is_open and fam.key in i.keys and i.number not in split:
            return i.number, "marker"
    # A case the reporter filed before whose measure moved to another band of the same check: still that issue's.
    open_votes, closed_votes = {}, {}
    for i in issues.values():
        if i.number in split or (not i.is_open and not i.filed_by_reporter):
            continue
        hits = sum(1 for f in fam.findings if any(f.key in cases or any(k2 in cases for k2 in legacy_keys(f))
                                                  for k, cases in i.state.items() if same_check(k, fam)))
        if hits:
            (open_votes if i.is_open else closed_votes)[i.number] = hits
    if open_votes:
        return max(open_votes, key=lambda n: (open_votes[n], -n)), "marker"
    votes, closed_open_votes = {}, {}
    # open.json links host cases, device-known.json device cases (device_entries): each family votes with its own.
    # A closed hand-filed issue never owns the family (it isn't reopenable and must not swallow untracked cases);
    # only closed reporter-filed issues fall back to closed_open_votes so plan() can reopen them when needed.
    for f in fam.findings:
        n = issue_number((open_entries.get(f.key) or {}).get("issue"))
        if n and n not in split:
            if n in issues and not issues[n].is_open:
                if issues[n].filed_by_reporter:
                    closed_open_votes[n] = closed_open_votes.get(n, 0) + 1
            else:
                votes[n] = votes.get(n, 0) + 1
    if votes:
        return max(votes, key=lambda n: (votes[n], -n)), "open.json"
    mention_votes = {}
    for i in sorted(issues.values(), key=lambda i: i.number):
        if i.number in split or i.source != fam.source or not i.is_open:
            continue
        hits = sum(1 for f in fam.findings if mentioned(f, i))
        if hits * 2 >= len(fam.findings):  # a hand-filed issue that names at least half of the family
            mention_votes[i.number] = hits
    if mention_votes:
        return max(mention_votes, key=lambda n: (mention_votes[n], -n)), "mention"
    for i in sorted(issues.values(), key=lambda i: i.number):
        if not i.is_open and i.filed_by_reporter and fam.key in i.keys and i.number not in split:
            return i.number, "marker"
    if closed_votes:
        return max(closed_votes, key=lambda n: (closed_votes[n], -n)), "marker"
    if closed_open_votes:
        return max(closed_open_votes, key=lambda n: (closed_open_votes[n], -n)), "open.json"
    return None, None


def same_check(key, fam):
    """Whether a family key names the same source, route, subject and check as [fam] (any band). A card type's family
    is its own key only: an older issue for one check of the card type is folded into it ([plan_duplicates])."""
    if fam.check == CARD:
        return key == fam.key
    return key.split(" · ")[:4] == fam.key.split(" · ")[:4]


def mentioned(f, issue):
    return issue.source == f.source and (f.case in issue.mentions or f.key in issue.mentions)


def known(issue_no, fam, open_entries, issues):
    """The cases the linked issue already knows: case -> what was recorded for it (None: known, no numbers)."""
    out = {}
    for k, e in open_entries.items():
        if issue_number(e.get("issue")) == issue_no:
            out[k] = open_record(e) if fam.source == "host" else None
    i = issues.get(issue_no)
    if i:
        for key, cases in i.state.items():
            if same_check(key, fam):
                for c in cases:
                    out[c] = merge_records(out.get(c), i.record(c))
                # A device case recorded under its old panel frame is known at every width, with no numbers (its
                # measures were another canvas's): never news again for that alone.
                for f in fam.findings:
                    if any(k in cases for k in legacy_keys(f)):
                        out.setdefault(f.key, None)
        for f in fam.findings:
            if mentioned(f, i):
                out.setdefault(f.key, None)
    return out


# ----------------------------------------------------------------------------------------------------------------- plan

class Action:
    def __init__(self, kind, fam, issue=None, how=None, new=(), worse=()):
        # kind: file, comment, adopt, reopen, tracked, capped
        self.kind, self.fam, self.issue, self.how = kind, fam, issue, how
        self.new = list(new)        # cases the linked issue doesn't know: commented there
        self.worse = list(worse)    # (finding, issue): known cases worse than recorded, commented on their own issue
        self.filed = None           # the number --apply got for a filed issue
        self.from_split = None      # the catch-all issue a filed family's cases were split from
        self.split_into = []        # for an adopted catch-all: the families filed out of it
        self.elsewhere = []         # for a filed family: issues open.json links some of its cases to


def tracked(f, open_entries, issues, split):
    """The issue that already tracks a case outside its family's link, or None: its open.json entry (for a device
    case too: the device run calls it open), or a hand-filed issue of the same run that names it."""
    n = issue_number((open_entries.get(f.key) or {}).get("issue"))
    if n is not None and n not in split:
        return n
    return next((i.number for i in sorted(issues.values(), key=lambda i: i.number)
                 if i.is_open and i.number not in split and mentioned(f, i)), None)


def worse_than(f, rec):
    """Whether a case is worse than [rec] records, check by check with the harness's slack (ParityBaseline.worseThan):
    a check past its record, or a card-slot delta other than the recorded one. A check [rec] doesn't hold isn't
    compared: open.json's record holds every host check, the reporter's holds the checks that failed when it wrote."""
    if not rec:
        return False
    for c, v in f.checks.items():
        if (c != "cards" or f.source == "device") and c in rec and v > rec[c] + SLACK.get(c, 0):
            return True
    return "slotDelta" in rec and f.slot_delta != 0 and f.slot_delta != rec["slotDelta"]


def run_id_of(run_id, run_url):
    """This run's ID, from --run-id (GITHUB_RUN_ID) or the run URL, or None."""
    for s in (run_id, run_url):
        m = re.search(r"(?:^|/actions/runs/)(\d+)(?:/|$)", str(s or ""))
        if m:
            return int(m.group(1))
    return None


def plan(fams, open_entries, issues, split=(), max_new=10, this_run=None):
    split = set(split)
    actions = []
    for fam in fams:
        n, how = link(fam, open_entries, issues, split)
        if n is None:
            # Filed with the cases nothing tracks yet; the ones open.json links elsewhere stay there.
            where = {f.key: tracked(f, open_entries, issues, split) for f in fam.findings}
            a = Action("file", fam, new=[f for f in fam.sorted() if where[f.key] is None])
            a.elsewhere = sorted({n for n in where.values() if n is not None})
            if not a.new:
                a.kind, a.issue, a.how = "tracked", a.elsewhere[0], "mention"
            actions.append(a)
            continue
        i = issues.get(n)
        if i is not None and not i.is_open:
            # The reporter closed (or someone closed) its issue, and the family fails again: reopened with every case
            # that fails now, never filed twice. Closed as not planned or a duplicate, it's left closed.
            if i.reopenable and (this_run or 0) > i.latest_run:
                actions.append(Action("reopen", fam, n, how, new=fam.sorted()))
            elif i.reopenable:
                actions.append(Action("tracked", fam, n, "closed by a newer run" if this_run else "closed; no run ID to reopen it"))
            else:
                actions.append(Action("tracked", fam, n, f"closed as {i.state_reason.lower().replace('_', ' ')}"))
            continue
        k = known(n, fam, open_entries, issues)
        new, worse = [], []
        for f in fam.sorted():
            entry = open_entries.get(f.key)
            own = issue_number((entry or {}).get("issue"))
            if entry and own not in split:
                # open.json tracks it (here or on its own issue): news only when it's worse than both open.json's
                # record (a host case) and whatever the reporter recorded for it on that issue before.
                rec = merge_records(open_record(entry) if f.source == "host" else None,
                                    issues[own].record(f.key) if own in issues else None)
                new_check = bool(entry.get("escalated")) and (
                    rec is None or any(c not in rec for c in f.checks if c != "cards" or f.source == "device")
                )
                if new_check or worse_than(f, rec):
                    worse.append((f, own))
            elif f.key not in k:
                new.append(f)
            elif worse_than(f, k[f.key]):
                worse.append((f, n))
        actions.append(Action("comment" if new or worse else "tracked", fam, n, how, new, worse))
    for s in sorted(split):
        # The catch-all's cases, regrouped: the family with most of them keeps the issue, the rest are filed new.
        mine = [a for a in actions if a.kind == "file" and any(
            issue_number((open_entries.get(f.key) or {}).get("issue")) == s for f in a.fam.findings)]
        for a in mine:
            a.from_split = s
        if mine:
            keep = max(mine, key=lambda a: (len(a.new), a.fam.key))
            keep.kind, keep.issue, keep.how = "adopt", s, "split"
            keep.split_into = [a for a in mine if a is not keep]
    filing = [a for a in actions if a.kind == "file"]
    filing.sort(key=lambda a: (-len(a.new), a.fam.key))
    for a in filing[max_new:]:
        a.kind = "capped"
    return actions


# -------------------------------------------------------------------------------------------------------------- closing

MANIFEST_RE = re.compile(r"^run-(\d+)-of-(\d+)\.json$")
NO_DEVICE_RUN = "no device report for this frame in the run"

# The device run draws no panel's frame since it draws every card at a spread of widths: its reports (`source:
# device`) and manifests (with `widths`) are one run, this, and its cases are keyed by width (`w324/<case>`, `view/…`).
DEVICE_RUN = "device"
WIDTH_KEY_RE = re.compile(r"^(w\d+|view|dialog|small|handset|phone|square|narrow|compact|wide|phone-tall|wide-tall)$")


def run_of(prefix):
    """The run a case key's first part belongs to: the device run for a width or viewport (`w324`, `view`, `dialog`,
    `small`, `handset`, `phone`, `square`, `narrow`, `compact`, `wide`, `phone-tall`, `wide-tall`), else that frame."""
    return DEVICE_RUN if WIDTH_KEY_RE.match(prefix) else prefix


class DeviceRun:
    """What the device run's reports and shard manifests say: each case's status in its shard's report, and for each
    frame whether the run is complete (None) or why not."""

    def __init__(self):
        self.status = {}    # frame/case -> 'match', 'open', 'regression' or 'error'
        self.complete = {}  # frame -> None (complete) or why it isn't

    def keys_of(self, case_key):
        """The keys a recorded case stands for in this run: itself, or for a panel frame the run dropped
        (LEGACY_FRAMES: `s1/<case>`) the case at every width this run drew it at. None drawn: the key itself, which
        then isn't a match."""
        fr, _, case = case_key.partition("/")
        if fr not in LEGACY_FRAMES:
            return [case_key]
        return sorted(k for k in self.status if k.partition("/")[2] == case and WIDTH_KEY_RE.match(k.partition("/")[0])) \
            or [case_key]


def device_run(paths):
    """Reads the device run's reports and the manifests device.mjs writes for each shard (run-<i>-of-<n>.json, at the
    end of a shard, also when its emulator was lost: then its `failures` list the cards it never drew). A frame's run is
    complete when every shard 0…n-1 has one manifest and one report beside it (the nearest one in the folders: in CI
    each shard's artifact holds both), no manifest lists a failed card and no report a card it couldn't compare."""
    run = DeviceRun()
    reports = []
    for path in report_files(paths):
        with open(path, encoding="utf-8") as fh:
            rep = json.load(fh)
        if "cards" not in rep:
            continue
        frame = DEVICE_RUN if rep.get("source") == "device" else rep.get("frame") or os.path.basename(os.path.dirname(path))
        reports.append((os.path.dirname(os.path.abspath(path)), frame, rep))
        for r in rep.get("results", []):
            k = f"{r.get('width') or r.get('frame', frame)}/{r['case']}"
            s = r.get("status")
            # A case in two reports (two runs' outputs mixed) counts as a match only when both say so.
            run.status[k] = s if run.status.get(k, "match") == "match" else run.status[k]
    manifests, broken = [], []
    for p in paths:
        for m in sorted(glob.glob(os.path.join(p, "**", "run-*-of-*.json"), recursive=True)):
            mm = MANIFEST_RE.match(os.path.basename(m))
            if not mm:
                continue
            try:
                with open(m, encoding="utf-8") as fh:
                    o = json.load(fh)
            except (OSError, ValueError):
                broken.append(os.path.basename(os.path.dirname(m)))
                continue
            manifests.append((os.path.dirname(os.path.abspath(m)),
                              DEVICE_RUN if "widths" in o else o.get("frame") or os.path.basename(os.path.dirname(m)),
                              int(mm.group(1)), int(mm.group(2)), o))
    for frame in sorted({f for _, f, _ in reports} | {m[1] for m in manifests} | set(broken)):
        mine = [m for m in manifests if m[1] == frame]
        reps = [r for r in reports if r[1] == frame]
        run.complete[frame] = _incomplete(mine, reps, frame in broken)
    return run


def _incomplete(manifests, reports, broken):
    """Why one frame's device run isn't complete, or None."""
    if broken:
        return "a shard's manifest can't be read"
    if not manifests:
        return "no shard manifest (run-<i>-of-<n>.json) beside its reports"
    counts = {m[3] for m in manifests}
    if len(counts) != 1:
        return "manifests of different shard counts (" + ", ".join(str(n) for n in sorted(counts)) + ")"
    n = counts.pop()
    seen = [m[2] for m in manifests]
    twice = sorted({i for i in seen if seen.count(i) > 1})
    if twice:
        return "shard " + ", ".join(map(str, twice)) + f" of {n} twice (two runs' outputs)"
    missing = sorted(set(range(n)) - set(seen))
    if missing:
        return f"{n - len(missing)} of {n} shards: shard " + ", ".join(map(str, missing)) + " missing"
    # Each report goes with the manifest nearest it (the longest shared folder), and each manifest with one report.
    paired = {}
    for d, _, _ in reports:
        depth = {m[2]: len(os.path.commonpath([d, m[0]])) for m in manifests}
        best = max(depth.values())
        near = [i for i, v in depth.items() if v == best]
        if len(near) != 1:
            return "a report that can't be told apart from another shard's"
        paired.setdefault(near[0], []).append(d)
    if any(len(v) > 1 for v in paired.values()):
        return "two reports beside one shard's manifest"
    partial = [o["partial"] for _, _, _, _, o in manifests if o.get("partial")]
    if partial:
        # A pull request's run draws the cases its change can affect (affected.py): the rest of the corpus wasn't drawn.
        p = partial[0]
        return f"a run of selected cases ({p.get('cases', '?')} of the corpus's {p.get('corpus', '?')}), not the whole corpus"
    for _, _, i, _, o in sorted(manifests, key=lambda m: m[2]):
        if i not in paired:
            return f"shard {i} of {n} has no report (its comparison didn't finish)"
        if o.get("failures"):
            return f"shard {i} of {n}: {len(o['failures'])} card(s) failed on the device (a crash, a hang or a lost emulator)"
    for d, _, rep in reports:
        errors = [r for r in rep.get("results", []) if r.get("status") == "error"]
        if errors:
            return f"{len(errors)} card(s) couldn't be compared (" + ", ".join(r["case"] for r in errors[:3]) + ")"
    return None


def open_json_history(corpus_dir):
    """Every issue an open.json entry pointed at in its git history (the lines its commits added or removed), or
    (None, why) when the history isn't there: not a git checkout, or a shallow one (CI's default checkout)."""
    path = os.path.join(corpus_dir, "open.json")

    def git(*args):
        return subprocess.run(["git", "-C", corpus_dir, *args], capture_output=True, text=True)

    p = git("rev-parse", "--is-shallow-repository")
    if p.returncode != 0:
        return None, "not a git checkout"
    if p.stdout.strip() != "false":
        return None, "a shallow checkout"
    p = git("log", "--follow", "-p", "--unified=0", "--format=%H", "HEAD", "--", os.path.basename(path))
    if p.returncode != 0:
        return None, f"git log failed: {p.stderr.strip()[:120]}"
    out = set()
    for line in p.stdout.splitlines():
        if line[:1] in "+-" and not line.startswith(("+++", "---")):
            out.update(int(n) for n in re.findall(r'"issue"\s*:\s*"?#?(\d+)', line))
    return out, None


def baseline_refs(corpus_dir):
    """The issues baseline.json names (in a drift's reason): a known drift still tracked there."""
    try:
        with open(os.path.join(corpus_dir, "baseline.json"), encoding="utf-8") as fh:
            return {int(n) for n in re.findall(r"#(\d+)\b", fh.read())}
    except OSError:
        return set()


class Close:
    def __init__(self, number, kind, cases=()):
        self.number, self.kind, self.cases = number, kind, list(cases)  # kind: device or host


# What each status of a recorded case that isn't a match says, for the note on an issue that stays open.
BLOCKED_WORDS = {"open": "still differs (known)", "regression": "still differs", "borderline": "still over a gate, by less than a clear margin",
                 "unsettled": "unsettled, not judged", "shifted": "one device px from HA's place (accepted)", "error": "couldn't be compared", "not in the run": "not in the run"}


def blocked_notes(blocked):
    """One note per device issue none of this run's families touch whose recorded cases aren't all a match, saying which
    case holds it open and why: without it, an issue that stays open for an unsettled or borderline case looks the same
    as one nobody checked. [blocked]: issue -> [(case key, status)]."""
    out = []
    for n in sorted(blocked):
        by = {}
        for c, st in blocked[n]:
            by.setdefault(st, []).append(c)
        parts = []
        for st, cs in sorted(by.items(), key=lambda x: (-len(x[1]), x[0])):
            shown = ", ".join(f"`{c}`" for c in cs[:3]) + (f" and {len(cs) - 3} more" if len(cs) > 3 else "")
            parts.append(f"{len(cs)} {BLOCKED_WORDS.get(st, st)} ({shown})")
        out.append(f"#{n} stays open: " + "; ".join(parts) + ".")
    return out


def by_hand_notes(by_hand):
    """One note per device issue whose body is the reporter's but that a person's account filed: the reporter never
    closes it, so the note says whether its recorded cases all match in this complete run (it can be closed by hand)
    or which don't. [by_hand]: issue -> [(case key, status)]."""
    out = []
    for n in sorted(by_hand):
        cases = by_hand[n]
        why = f"#{n} isn't closed by the reporter: a person's account filed it, and the reporter closes only what it filed itself"
        if all(st == "match" for _, st in cases):
            shown = ", ".join(f"`{c}`" for c, _ in cases[:3]) + (f" and {len(cases) - 3} more" if len(cases) > 3 else "")
            out.append(f"{why}. Every case it records matches ({shown}): close it by hand.")
        else:
            held = blocked_notes({n: [(c, st) for c, st in cases if st != "match"]})[0].split(": ", 1)[1]
            out.append(f"{why}. It would stay open anyway: {held}")
    return out


def plan_closes(actions, issues, open_entries, run, history, baseline=(), max_close=30, this_run=None):
    """The issues this run shows fixed, and notes on what kept others open: (closes, notes, capped).

    A device family's issue (filed by the reporter, every family on it a device one) closes when the run is complete
    for each frame its recorded cases are on and every one of them draws as a match there, leaving out the ones
    device-known.json has since moved to a holding issue ([holds]). A host issue closes when
    open.json pointed at it once (its git history) and no entry, and no drift in baseline.json, does any more. Neither
    closes an issue a family of this run still links to, or open.json points at, or one the reporter wrote on from a
    newer run than this one ([this_run]: a device issue needs it), or one labeled parity-keep-open (KEEP_OPEN). More than
    [max_close]: none closes."""
    touched = set()
    for a in actions:
        if a.issue is not None:
            touched.add(a.issue)
        touched.update(n for _, n in a.worse if n is not None)
        touched.update(a.elsewhere)
    pointed = None if open_entries is None else {issue_number(e.get("issue")) for e in open_entries.values()} - {None}
    closes, notes, held, kept, blocked, by_hand = [], [], {}, [], {}, {}
    device_keys = lambda i: i.keys and all(k.startswith("device · ") for k in i.keys)
    device_issue = lambda i: i.filed_by_reporter and device_keys(i)
    for i in sorted(issues.values(), key=lambda i: i.number):
        # The reporter's text under a person's account: never closed here (test_others_issues_are_never_closed), but
        # said, with what its cases show, so it doesn't read as an issue nobody checked (#1412, #1413).
        if i.is_open and i.number not in touched and i.reporter_body and not i.filed_by_reporter and device_keys(i):
            cases = [k for c in i.recorded_cases() for k in run.keys_of(c)]
            frames = sorted({run_of(c.split("/", 1)[0]) for c in cases})
            if cases and not any(run.complete.get(f, NO_DEVICE_RUN) for f in frames):
                by_hand[i.number] = [(c, run.status.get(c, "not in the run")) for c in cases]
            continue
        if not (i.is_open and device_issue(i)) or i.number in touched:
            continue
        if pointed is None:
            held["open.json can't be read"] = held.get("open.json can't be read", 0) + 1
            continue
        # A recorded case device-known.json now links to a holding issue ([holds]) is that issue's, not this one's.
        cases = [c for c in i.recorded_cases()
                 if not holds(issues, issue_number((open_entries.get(c) or {}).get("issue")))]
        if not cases or i.number in pointed:
            continue
        # A case recorded at a panel frame the run no longer draws (`s1/<case>`) is that case at every width it ran at.
        cases = [k for c in cases for k in run.keys_of(c)]
        frames = sorted({run_of(c.split("/", 1)[0]) for c in cases})
        why = next(((f, run.complete.get(f, NO_DEVICE_RUN)) for f in frames if run.complete.get(f, NO_DEVICE_RUN)), None)
        if why:
            k = f"the device run on {why[0]} isn't complete: {why[1]}"
            held[k] = held.get(k, 0) + 1
            continue
        if not all(run.status.get(c) == "match" for c in cases):
            blocked[i.number] = [(c, run.status.get(c, "not in the run")) for c in cases if run.status.get(c) != "match"]
            continue
        if this_run is None or this_run <= i.latest_run:
            k = "no run ID (--run-id or GITHUB_RUN_ID)" if this_run is None else "the reporter wrote on it from a newer run"
            held[k] = held.get(k, 0) + 1
            continue
        if i.keep_open:
            kept.append(i.number)
            continue
        closes.append(Close(i.number, "device", cases))
    for why, n in sorted(held.items()):
        notes.append(f"{n} device issue(s) whose cases pass left open: {why}." if why.startswith(("no run", "the reporter"))
                     else f"{n} device issue(s) not checked for closing: {why}.")
    if pointed is None:
        notes.append("open.json can't be read, so no host issue closes.")
    elif history[0] is None:
        notes.append(f"open.json's history isn't in this checkout ({history[1]}), so no host issue closes.")
    else:
        for n in sorted(history[0] & pointed):
            i = issues.get(n)
            if i is not None and i.is_open and n not in touched and not device_issue(i) and not i.keep_open:
                keys = sorted(k for k, e in open_entries.items() if issue_number(e.get("issue")) == n)
                notes.append(f"#{n} stays open: open.json still lists " + ", ".join(f"`{k}`" for k in keys[:3]) +
                             (f" and {len(keys) - 3} more" if len(keys) > 3 else "") + " (the host harness, which this run doesn't include).")
        for n in sorted(history[0] - pointed - set(baseline)):
            i = issues.get(n)
            if i is None or not i.is_open or n in touched or device_issue(i):
                continue
            if this_run is not None and this_run <= i.latest_run:
                continue
            if i.filed_by_reporter or i.title.lower().startswith("vitro parity"):
                if i.keep_open:
                    kept.append(n)
                    continue
                closes.append(Close(n, "host"))
    notes += blocked_notes(blocked)
    notes += by_hand_notes(by_hand)
    if kept:
        notes.append(f"{len(kept)} issue(s) left open: labeled {KEEP_OPEN}: " + ", ".join(f"#{n}" for n in sorted(kept)) + ".")
    capped = len(closes) > max_close
    if capped:
        notes.append(f"**{len(closes)} issues would close, more than {max_close} a run: none closes.** A run that "
                     "shows this many fixed at once is more likely broken; check it, then close them by hand or raise "
                     "--max-close.")
    return closes, notes, capped


# -------------------------------------------------------------------------------------------------------------- writing

SOURCE_WORDS = {
    "host": "the Vitro parity harness on the host, which checks structure (card count, bounds, font sizes, text position, texts): Vitro "
            "under Robolectric against Home Assistant's own render in headless Chromium, on the fake HA (made-up entities)",
    "device": "the device parity run: Home Assistant's frontend in GeckoView and Vitro on one API 29 emulator, every card "
              "at four card widths (150, 324, 498 and 672 CSS px) on one canvas, on the fake HA (made-up entities)",
}


def measures_line(f):
    return "; ".join(f"{CHECK_WORDS[c]} {f.shown.get(c, '')}".strip() for c in sorted(f.checks, key=lambda c: c != f.primary))


def case_table(findings, limit):
    lines = ["| Case | Measures against the thresholds |", "|---|---|"]
    for f in findings[:limit]:
        lines.append(f"| `{f.key}` | {measures_line(f).replace('|', '/')} |")
    if len(findings) > limit:
        lines.append(f"| and {len(findings) - limit} more | |")
    return lines


def value(check, v):
    """A check's badness in its own words."""
    if check in ("pixels", "ink", "weight", "width"):
        return pct(v)
    if check in ("region", "stray"):
        return f"Δ{v:.2f}"
    if check == "shape":
        return f"SSIM {1 - v:.2f}"
    if check in ("bounds", "font", "position", "size"):
        return "∞" if v >= UNBOUNDED else f"{v:.1f} px"
    if check == "text-color":
        return f"Δ{int(v)}"
    if check in ("texts", "text-missing"):
        return f"{int(v)} missing"
    return str(int(v))


def threshold(source, check):
    if source == "host":
        return {"bounds": f"{HOST_THRESHOLD['bounds']:.0f} px", "font": f"{HOST_THRESHOLD['font']:.0f} px",
                "position": f"{HOST_THRESHOLD['position']:.0f} px", "texts": "none missing", "text-extra": "none extra", "text-wrap": "the same line breaks",
                "cards": "the same count", "stray": f"Δ{DEVICE_GATES['stray']:.2f}", "text-color": "Δ16"}[check]
    return {"ink": pct(DEVICE_GATES["ink"]), "shape": f"at least SSIM {DEVICE_GATES['shape']:.2f}",
            "region": f"Δ{DEVICE_GATES['region']:.2f}", "stray": f"Δ{DEVICE_GATES['stray']:.2f}",
            "weight": "±" + pct(DEVICE_GATES["weight"]), "width": "±" + pct(DEVICE_GATES["width"]),
            "size": f"{DEVICE_GATES['size']:.0f} px", "cards": "the same count"}.get(check, "none")


def spread(fam, fs=None):
    fs = fs or fam.sorted()
    if fam.check == CARD:
        # A card type's family: which checks fail, in how many of its cards, and at which widths.
        checks, widths = {}, {}
        for f in fs:
            widths[f.frame] = widths.get(f.frame, 0) + 1
            for c in f.checks:
                checks[c] = checks.get(c, 0) + 1
        w = ", ".join(f"{k} in {n}" for k, n in sorted(
            widths.items(),
            key=lambda x: (not (x[0].startswith("w") and x[0][1:].isdigit()), int(x[0][1:]) if x[0].startswith("w") and x[0][1:].isdigit() else 0, x[0]),
        ))
        return ("Failing in " + ", ".join(f"{CHECK_WORDS.get(c, c)} {n}" for c, n in sorted(checks.items(), key=lambda x: (-x[1], x[0])))
                + f" of {len(fs)} card(s); by width: {w}.")
    vals = [f.badness for f in fs]
    others = {}
    for f in fs:
        for c in f.checks:
            if c != fam.check:
                others[c] = others.get(c, 0) + 1
    word, thr = CHECK_WORDS[fam.check], threshold(fam.source, fam.check)
    if len(vals) > 1 and min(vals) != max(vals):
        out = f"The {word} check fails in all {len(fs)}: {value(fam.check, min(vals))} to {value(fam.check, max(vals))}, against {thr}"
    elif len(vals) > 1:
        out = f"The {word} check fails in all {len(fs)}: {value(fam.check, vals[0])}, against {thr}"
    else:
        out = f"The {word} check fails: {value(fam.check, vals[0])}, against {thr}"
    if others:
        out += "; also failing: " + ", ".join(f"{CHECK_WORDS[c]} in {n}" for c, n in sorted(others.items(), key=lambda x: (-x[1], x[0])))
    return out + "."


def strips(findings, count):
    return [(f.image, f"HA, Vitro and the diff: {f.key}") for f in findings if f.image][:count]


def record_of(f):
    """What a state block records for a case: every failing check, and the signed card-slot delta when it has one."""
    rec = {c: round(v, 4) for c, v in f.checks.items() if c != "cards" or f.source == "device"}
    if f.slot_delta:
        rec["slotDelta"] = f.slot_delta
    return rec


def state_block(fam, findings, link=True):
    st = {"key": fam.key, "cases": {f.key: record_of(f) for f in findings}}
    if not link:
        st["link"] = False  # a record only: the family doesn't belong to this issue
    return f"<!-- {STATE}: {json.dumps(st, ensure_ascii=False, separators=(',', ':'))} -->"


def issue_body(a, run_url, limit, n_strips):
    fam = a.fam
    fs = a.new or fam.sorted()
    found = f"[this run]({run_url})" if run_url else "a parity run"
    lines = [f"<!-- {MARKER}: {fam.key} -->",
             f"Found by {SOURCE_WORDS[fam.source]}, in {found}.", "",
             (f"**Text {CHECK_WORDS[fam.check].split()[-1]}, across card types**: it comes from how the two engines "
              "set type (font, weight, letter spacing), not from one card, so every card type is one family. "
              if fam.subject == ALL_CARDS else
              f"**{card_name(fam.subject)}**{' drawn in an island' if fam.route == 'island' else ''}: ") +
             (f"{len(fs)} cases that fail the same check by about as much: one cause. " if len(fs) > 1 else "one case. ") +
             spread(fam, fs), "",
             f"**Parity cases** ({len(fs)}):", ""] + case_table(fs, limit)
    if fam.subject == ALL_CARDS:
        types = card_types(fam, fs)
        lines += ["", f"**Card types** ({len(types)}): " + ", ".join(f"{n} ({c})" for n, c in types) + "."]
    if a.elsewhere:
        lines += ["", f"{len(fam.findings) - len(fs)} more case(s) of this family are tracked by " +
                  ", ".join(f"#{n}" for n in a.elsewhere) + "."]
    att = strips(fs, n_strips)
    if att:
        lines += ["", "The strips below show HA, Vitro and the diff side by side for the worst cases."]
        lines += [f"\n![{alt}]({path})" for path, alt in att]
    lines += ["", f"Filed by `tools/vitro-parity/report_issues.py`, family `{fam.key}`. A later run comments here when "
              "a new case joins this family or one gets worse. List the cases in "
              "`engines/engine-vitro/src/test/parity/open.json` with `\"issue\"` set to this issue.", "",
              state_block(fam, fs)]
    return "\n".join(lines) + "\n", att


def comments(actions):
    """What each issue gets this run: {issue: [(action, kind, findings)]}, kind 'adopt', 'reopen', 'new' or 'worse'."""
    out = {}
    for a in actions:
        if a.kind == "adopt":
            out.setdefault(a.issue, []).append((a, "adopt", a.fam.sorted()))
        if a.kind == "reopen":
            out.setdefault(a.issue, []).append((a, "reopen", a.new))
        if a.kind == "comment":
            if a.new:
                out.setdefault(a.issue, []).append((a, "new", a.new))
            by = {}
            for f, n in a.worse:
                by.setdefault(n, []).append(f)
            for n, fs in by.items():
                out.setdefault(n, []).append((a, "worse", fs))
    return out


def comment_body(parts, run_url, limit, n_strips, number=None):
    found = f"[this run]({run_url})" if run_url else "this parity run"
    lines, att = [], []
    for a, kind, fs in parts:
        fam = a.fam
        # On the family's own issue the comment carries its marker; on another issue (a case open.json links there
        # got worse) it records the cases without linking the family to that issue.
        here = number is None or number == a.issue
        if here:
            lines += [f"<!-- {MARKER}: {fam.key} -->"]
        if kind == "adopt":
            lines += [f"Split by `tools/vitro-parity/report_issues.py`: of the cases this issue held, the family "
                      f"`{fam.key}` ({len(fs)} case(s)) stays here. {spread(fam, fs)}", ""] + case_table(fs, limit)
            if a.split_into:
                lines += ["", "The other causes are filed on their own: " + ", ".join(
                    f"#{x.filed}" if x.filed else f"“{title(x.fam)}”" for x in a.split_into) + "."]
        else:
            if kind == "reopen":
                lines += [f"Reopened by `tools/vitro-parity/report_issues.py`: family `{fam.key}` fails again in {found}, "
                          f"{len(fs)} case(s). {spread(fam, fs)}", ""]
            else:
                what = f"{len(fs)} new case(s)" if kind == "new" else f"{len(fs)} case(s) worse than recorded"
                lines += [f"Family `{fam.key}` in {found}: {what}.", ""]
            lines += case_table(fs, limit)
            for path, alt in strips(fs, n_strips):
                lines.append(f"\n![{alt}]({path})")
                att.append((path, alt))
        lines += ["", state_block(fam, fs, link=here), ""]
    return "\n".join(lines), att


def close_body(c, issue, run_url, limit):
    found = f"[this run]({run_url})" if run_url else "this parity run"
    if c.kind == "device":
        lines = [f"All {len(c.cases)} case(s) this family records pass in {found}: each draws as a match in a complete "
                 "device parity run (every shard there, none cut short); closing. A later run reopens this if one fails "
                 "again.", ""]
        lines += [f"- `{k}`" for k in c.cases[:limit]]
        if len(c.cases) > limit:
            lines.append(f"- and {len(c.cases) - limit} more")
    else:
        again = ("A later run reopens this if one of its families fails again." if issue and issue.filed_by_reporter else
                 "If one of its cases fails again, point its open.json entry here and reopen it.")
        lines = ["No entry in `engines/engine-vitro/src/test/parity/open.json` points at this issue any more (its fix "
                 f"dropped them), as of {found}; closing. {again}"]
    return "\n".join(lines + ["", f"<!-- {CLOSED}: {run_url or ''} -->"]) + "\n"


def closing_markdown(closes, notes, capped, actions, apply):
    reopen = [a for a in actions if a.kind == "reopen"]
    if not (closes or notes or reopen):
        return []
    lines = ["", "### Closing and reopening", ""]
    verb = ("closed" if apply else "would close") if not capped else "would close (over the cap: none does)"
    if closes:
        lines += [f"{len(closes)} issue(s) {verb}:", "", "| Issue | Why | Cases |", "|---|---|---|"]
        for c in closes:
            why = "every recorded case matches in a complete device run" if c.kind == "device" else "open.json no longer points at it"
            cases = ", ".join(f"`{k}`" for k in c.cases[:5]) + (f" and {len(c.cases) - 5} more" if len(c.cases) > 5 else "")
            lines.append(f"| #{c.number} | {why} | {cases} |")
        lines.append("")
    else:
        lines += ["Nothing to close.", ""]
    if reopen:
        lines += [f"{len(reopen)} issue(s) {'reopened' if apply else 'to reopen'}: " +
                  ", ".join(f"#{a.issue} (`{a.fam.key}`, {len(a.new)} case(s))" for a in reopen) + ".", ""]
    lines += [f"> {n}" for n in notes]
    return lines


def markdown(actions, seen, apply, limit=20, n_strips=3, run_url=None, details=30, closing=None):
    count = {}
    for a in actions:
        count[a.kind] = count.get(a.kind, 0) + 1
    mode = "" if apply else " (dry run)"
    lines = [f"## Vitro parity issues{mode}", "",
             f"Read {seen['reports']} report(s): {seen['host']} host and {seen['device']} device case(s). "
             f"{sum(len(a.fam.findings) for a in actions)} differing case(s) in {len(actions)} families: "
             f"{count.get('file', 0)} to file, {count.get('comment', 0) + count.get('adopt', 0)} to comment on, " +
             (f"{count['reopen']} to reopen, " if count.get("reopen") else "") +
             f"{count.get('tracked', 0)} already tracked" +
             (f", {count['capped']} left for a later run (at most this many new issues a run)" if count.get("capped") else "") + ".", ""]
    tail = closing_markdown(*closing, actions, apply) if closing else []
    if not actions:
        return "\n".join(lines + ["Nothing differs."] + tail) + "\n"
    order = {"file": 0, "adopt": 1, "reopen": 2, "comment": 3, "capped": 4, "tracked": 5}
    lines += ["| Action | Family | Cases | Title or issue |", "|---|---|---|---|"]
    for a in sorted(actions, key=lambda a: (order[a.kind], -(len(a.new) if a.kind in ("file", "capped") else len(a.fam.findings)), a.fam.key)):
        n = len(a.new) if a.kind in ("file", "capped") else len(a.fam.findings)
        if a.kind in ("file", "capped"):
            what = ("filed #%d: " % a.filed if a.filed else "") + title(a.fam)
            act = "file" if a.kind == "file" else "later"
        elif a.kind == "adopt":
            what, act = f"#{a.issue} keeps it (split)", "comment"
        elif a.kind == "reopen":
            what, act = f"#{a.issue} ({a.how}): closed, fails again", "reopen"
        elif a.kind == "comment":
            parts = []
            if a.new:
                parts.append(f"#{a.issue} ({a.how}): {len(a.new)} new")
            elsewhere = sorted({n for _, n in a.worse})
            if a.worse:
                parts.append(f"{len(a.worse)} worse (" + ", ".join(f"#{n}" for n in elsewhere) + ")")
            what, act = "; ".join(parts), "comment"
        else:
            what, act = f"#{a.issue} ({a.how})", "none"
        lines.append(f"| {act} | `{a.fam.key}` | {n} | {what.replace('|', '/')} |")
    shown = 0
    for a in actions:
        if a.kind != "file" or shown >= details:
            continue
        shown += 1
        body, att = issue_body(a, run_url, limit, n_strips)
        lines += ["", f"<details><summary>file: {title(a.fam)}</summary>", "", "```markdown", body.rstrip(), "```", "",
                  "Strips: " +(", ".join(f"`{os.path.basename(p)}`" for p, _ in att) or "none"), "", "</details>"]
    return "\n".join(lines + tail) + "\n"


# --------------------------------------------------------------------------------------------------------------- github

# The strips an issue or comment shows sit on an images-only branch and are embedded by a raw URL pinned to the commit
# that added them, so a later push can't change an issue's images. A strip measures 10–250 KB (the device run,
# 2026-11-29), so none is re-encoded: one over STRIP_MAX_BYTES, or past STRIPS_PER_RUN in a run, stays in the run's
# report artifact, named by its file there.
STRIP_MAX_BYTES = 1024 * 1024
STRIPS_PER_RUN = 60


class StripStore:
    """Pushes strips to [branch] on [remote] under <run id>/, in one commit on the branch's tip, and answers each
    strip's URL. It never creates the branch: when the branch can't be fetched it pushes nothing. A push that loses a
    race with another run fetches the new tip, rebuilds the same commit on it and tries again. Plumbing only (read-tree,
    hash-object, commit-tree), so the branch's older runs are never checked out."""

    def __init__(self, remote, branch, run_id, raw_base, token=None, git="git", tries=4, log=lambda m: None):
        self.remote, self.branch, self.run_id, self.raw_base = remote, branch, str(run_id), raw_base.rstrip("/")
        self.token, self.git, self.tries, self.log = token, git, tries, log

    def _env(self):
        env = {k: v for k, v in os.environ.items() if not k.startswith("GIT_")}
        env.update(GIT_TERMINAL_PROMPT="0", GIT_AUTHOR_NAME="glassworks-reports[bot]", GIT_COMMITTER_NAME="glassworks-reports[bot]",
                   GIT_AUTHOR_EMAIL="glassworks-reports[bot]@users.noreply.github.com",
                   GIT_COMMITTER_EMAIL="glassworks-reports[bot]@users.noreply.github.com")
        if self.token:
            # As actions/checkout authenticates: a header in the config that git reads from the environment, so the
            # token is never in a URL, an argument or the remote's config.
            basic = base64.b64encode(f"x-access-token:{self.token}".encode()).decode()
            env.update(GIT_CONFIG_COUNT="1", GIT_CONFIG_KEY_0="http.https://github.com/.extraheader",
                       GIT_CONFIG_VALUE_0=f"AUTHORIZATION: basic {basic}")
        return env

    def _git(self, cwd, *args, ok=False):
        p = subprocess.run([self.git, *args], cwd=cwd, env=self._env(), capture_output=True, text=True)
        err = p.stderr.strip()
        if self.token:
            err = err.replace(self.token, "***")
        if p.returncode != 0 and not ok:
            raise RuntimeError(f"git {args[0]} failed: {err[:300]}")
        return p.stdout.strip() if p.returncode == 0 else None, err

    @staticmethod
    def names(paths):
        """A file name under <run id>/ for each strip: its own, or with -2, -3… when two reports share one."""
        out, used = {}, set()
        for p in paths:
            stem, ext = os.path.splitext(os.path.basename(p))
            name, n = stem + ext, 1
            while name in used:
                n += 1
                name = f"{stem}-{n}{ext}"
            used.add(name)
            out[p] = name
        return out

    def pick(self, paths):
        """The strips worth pushing: each once, a file that exists and isn't over STRIP_MAX_BYTES, STRIPS_PER_RUN at most."""
        out = []
        for p in dict.fromkeys(paths):
            if not p or not os.path.isfile(p):
                continue
            if os.path.getsize(p) > STRIP_MAX_BYTES:
                self.log(f"strip {os.path.basename(p)} is over {STRIP_MAX_BYTES // 1024} KB: it stays in the report artifact")
                continue
            if len(out) >= STRIPS_PER_RUN:
                self.log(f"more than {STRIPS_PER_RUN} strips: the rest stay in the report artifact")
                break
            out.append(p)
        return out

    def publish(self, paths):
        """{path: URL} for every strip it pushed; {} when it pushed none (the issues then name them in the artifact)."""
        paths = self.pick(paths)
        if not paths:
            return {}
        names = self.names(paths)
        ref = f"refs/heads/{self.branch}"
        with tempfile.TemporaryDirectory(prefix="parity-strips-") as d:
            try:
                self._git(d, "init", "-q")
                blobs = {p: self._git(d, "hash-object", "-w", "--", os.path.abspath(p))[0] for p in paths}
                for attempt in range(1, self.tries + 1):
                    fetched, err = self._git(d, "fetch", "-q", "--depth=1", "--no-tags", self.remote, ref, ok=True)
                    if fetched is None:
                        self.log(f"can't fetch {self.branch} (it's never created here): {err[:200]}")
                        return {}
                    tip = self._git(d, "rev-parse", "--verify", "FETCH_HEAD^{commit}")[0]
                    self._git(d, "read-tree", tip)
                    for p in paths:
                        self._git(d, "update-index", "--add", "--cacheinfo", f"100644,{blobs[p]},{self.run_id}/{names[p]}")
                    tree = self._git(d, "write-tree")[0]
                    commit = self._git(d, "commit-tree", tree, "-p", tip, "-m",
                                       f"Vitro parity strips of run {self.run_id} ({len(paths)})")[0]
                    out, err = self._git(d, "push", "-q", "--no-verify", self.remote, f"{commit}:{ref}", ok=True)
                    if out is not None:
                        self.log(f"pushed {len(paths)} strip(s) to {self.branch} at {commit[:12]}")
                        return {p: f"{self.raw_base}/{commit}/{self.run_id}/{names[p]}" for p in paths}
                    if not re.search(r"rejected|non-fast-forward|fetch first|cannot lock ref|failed to update ref", err):
                        self.log(f"can't push to {self.branch}: {err[:200]}")
                        return {}
                    self.log(f"{self.branch} moved under this push (try {attempt} of {self.tries}): fetching it again")
                self.log(f"gave up pushing to {self.branch} after {self.tries} tries")
            except (RuntimeError, OSError) as e:
                self.log(f"can't push the strips: {e}")
        return {}


def place_strips(body, attach, urls):
    """The body with each strip embedded by its pushed URL, or named by its file in the run's report artifact."""
    for p, alt in attach:
        new = f"![{alt}]({urls[p]})" if p in urls else f"{alt}: `{os.path.basename(p)}` in the run's report artifact"
        body = body.replace(f"![{alt}]({p})", new)
    return body


# What GitHub answers when a write is refused for a moment rather than for good: its GraphQL "Something went wrong"
# (what a run of issue writes hit on 2026-12-01, twice, partway through), a secondary rate limit, a 5xx or a dropped
# connection. The reporter waits and tries again instead of dropping the rest of the run's issues.
TRANSIENT = re.compile(r"something went wrong|secondary rate limit|submitted too quickly|abuse detection|HTTP 5\d\d|"
                       r"502 Bad Gateway|timed? ?out|connection reset|unexpected EOF", re.I)
RETRY_WAITS = (15, 45, 90)


def parse_issues(rows, include_closed=False):
    """The issues the reporter matches against, from `gh issue list --json number,title,body,comments,state,stateReason,
    author,labels` rows: every open one, and every closed one the reporter filed (or any closed one when
    [include_closed] is set for a direct lookup). {number: Issue}."""
    issues = {}
    for i in rows:
        issue = Issue(i["number"], i.get("title", ""), i.get("body") or "", i.get("comments") or [],
                      is_open=(i.get("state") or "OPEN").upper() == "OPEN", bot=(i.get("author") or {}).get("is_bot", False),
                      state_reason=i.get("stateReason") or "",
                      labels=[l.get("name", "") for l in i.get("labels") or [] if isinstance(l, dict)])
        if include_closed or issue.is_open or issue.filed_by_reporter:
            issues[issue.number] = issue
    return issues


class Gh:
    def __init__(self, exe, repo, sleep=time.sleep, waits=RETRY_WAITS):
        self.exe, self.repo, self.sleep, self.waits = exe, repo, sleep, waits

    def run(self, *args, before_retry=None):
        """Runs gh. A transient failure (TRANSIENT) is tried again after each of [waits] seconds; [before_retry], if
        given, runs first and may return the answer instead (a write GitHub did although it answered with an error)."""
        for attempt in range(len(self.waits) + 1):
            p = subprocess.run([*shlex.split(self.exe), *args], capture_output=True, text=True)
            if p.returncode == 0:
                return p.stdout
            err = p.stderr.strip()
            if attempt == len(self.waits) or not TRANSIENT.search(err):
                raise RuntimeError(f"gh {' '.join(args[:2])} failed: {err[:300]}")
            print(f"gh {' '.join(args[:2])} failed ({err[:120]}); trying again in {self.waits[attempt]} s", file=sys.stderr)
            self.sleep(self.waits[attempt])
            if before_retry:
                done = before_retry()
                if done is not None:
                    return done

    def issues(self, label):
        """The issues the reporter matches against: every open one with [label], every open one titled "Vitro parity"
        whatever its labels (a hand-filed one may have none), and every closed one the reporter filed (to reopen
        instead of filing again)."""
        fields = ["--repo", self.repo, "--limit", "1000", "--json", "number,title,body,comments,state,stateReason,author,labels"]
        out = json.loads(self.run("issue", "list", "--label", label, "--state", "open", *fields))
        out += [i for i in json.loads(self.run("issue", "list", "--search", '"Vitro parity" in:title', "--state", "all", *fields))
                if i.get("title", "").lower().startswith("vitro parity")]
        return parse_issues(out)

    def issue(self, number):
        """Loads one issue by number regardless of state or title, to resolve open.json/device-known.json links
        absent from [issues] (for example a closed hand-filed issue)."""
        fields = "number,title,body,comments,state,stateReason,author,labels"
        raw = json.loads(self.run("issue", "view", str(number), "--repo", self.repo, "--json", fields))
        return parse_issues([raw], include_closed=True).get(number)

    def issue_or_none(self, number):
        try:
            return self.issue(number)
        except (RuntimeError, OSError, ValueError):
            return None

    def _with_body(self, args, body, before_retry=None):
        with tempfile.NamedTemporaryFile("w", suffix=".md", delete=False, encoding="utf-8") as fh:
            fh.write(body)
        try:
            return self.run(*args, "--body-file", fh.name, before_retry=before_retry)
        finally:
            os.unlink(fh.name)

    def _open_titled(self, title_):
        """The URL of an open issue titled exactly [title_], or None: a create GitHub did although it answered with an
        error, so a retry doesn't file it twice."""
        try:
            found = json.loads(self.run("issue", "list", "--repo", self.repo, "--state", "open", "--search",
                                        f'"{title_}" in:title', "--json", "number,title,url"))
        except (RuntimeError, ValueError):
            return None
        return next((i.get("url") or f"/issues/{i['number']}" for i in found if i.get("title") == title_), None)

    def create(self, title_, body, labels):
        out = self._with_body(["issue", "create", "--repo", self.repo, "--title", title_] +
                              [x for l in labels for x in ("--label", l)], body,
                              before_retry=lambda: self._open_titled(title_))
        m = re.search(r"/issues/(\d+)", out)
        if not m:
            raise RuntimeError(f"gh issue create printed no issue URL: {out.strip()[:200]}")
        return int(m.group(1))

    def comment(self, number, body):
        self._with_body(["issue", "comment", str(number), "--repo", self.repo], body)

    def close(self, number, body):
        """Closes an issue as completed, after a comment that says why."""
        self.comment(number, body)
        self.run("issue", "close", str(number), "--repo", self.repo, "--reason", "completed")

    def reopen(self, number):
        self.run("issue", "reopen", str(number), "--repo", self.repo)


def apply_actions(gh, actions, labels, run_url, limit, n_strips, log, store=None):
    # Every strip this run's issues and comments show goes up first, in one push; a comment's strips don't depend on
    # the issue numbers filed below.
    att = [p for a in actions if a.kind == "file" for p, _ in issue_body(a, run_url, limit, n_strips)[1]]
    att += [p for parts in comments(actions).values() for p, _ in comment_body(parts, run_url, limit, n_strips)[1]]
    urls = store.publish(att) if store and att else {}
    for a in actions:
        if a.kind == "file":
            body, att = issue_body(a, run_url, limit, n_strips)
            a.filed = gh.create(title(a.fam), place_strips(body, att, urls), labels)
            log(f"filed #{a.filed}: {title(a.fam)}")
    for n, parts in sorted(comments(actions).items()):
        body, att = comment_body(parts, run_url, limit, n_strips, n)
        if any(kind == "reopen" for _, kind, _ in parts):
            gh.reopen(n)
            log(f"reopened #{n}")
        gh.comment(n, place_strips(body, att, urls))
        log(f"commented on #{n}: {', '.join(a.fam.key for a, _, _ in parts)}")


def plan_duplicates(actions, issues, kept=None):
    """The older device issues each card type's issue takes over: [(old issue, action)]. An open issue the reporter filed
    for one check of a card type (`device · <route> · <subject> · <check> · <band>`) is a duplicate of that card type's
    issue (one per card type since 2026-11-30); its cases are in the card type's issue and device-known.json points there.
    One labeled parity-keep-open (KEEP_OPEN) stays open: its number goes in [kept], if given."""
    out = []
    for a in actions:
        if a.fam.source != "device" or a.fam.check != CARD or a.kind == "capped":
            continue
        src, rt, subj = a.fam.key.split(" · ")
        for i in sorted(issues.values(), key=lambda i: i.number):
            if not i.is_open or not i.filed_by_reporter or not i.keys or i.number == a.issue:
                continue
            if all(len(k.split(" · ")) == 5 and k.split(" · ")[:3] == [src, rt, subj] for k in i.keys):
                if i.keep_open:
                    if kept is not None:
                        kept.add(i.number)
                    continue
                out.append((i, a))
    return out


def duplicate_body(old, target, a):
    return (f"Folded into #{target}, the device run's issue for {card_name(a.fam.subject)}"
            f"{' in an island' if a.fam.route == 'island' else ''}: the run now files one issue per card type, with every "
            f"check its cards fail at every width ({', '.join(f'`{k}`' for k in sorted(old.keys))} is one of them). "
            "`device-known.json` points this card type's differences there.\n\n"
            "Filed by `tools/vitro-parity/report_issues.py`.")


def apply_duplicates(gh, dups, log):
    for old, a in dups:
        target = a.filed if a.kind == "file" else a.issue
        if not target:
            continue
        gh.comment(old.number, duplicate_body(old, target, a))
        gh.run("issue", "close", str(old.number), "--repo", gh.repo, "--duplicate-of", str(target))
        log(f"closed #{old.number} as a duplicate of #{target}")


def apply_closes(gh, closes, issues, run_url, limit, log):
    for c in closes:
        gh.close(c.number, close_body(c, issues.get(c.number), run_url, limit))
        log(f"closed #{c.number} ({c.kind})")


def relink_open_json(path, actions, split):
    """Points the open.json entries of each split family's cases at its issue, keeping everything else byte for byte."""
    with open(path, encoding="utf-8") as fh:
        text = fh.read()
    moved = 0
    for a in actions:
        target = a.filed if a.kind == "file" else a.issue if a.kind == "adopt" else None
        if not target:
            continue
        for f in a.fam.findings:
            m = re.search(r'\n {1,2}' + re.escape(json.dumps(f.key)) + r': \{(.*?)\n {1,2}\}', text, re.S)
            if not m:
                continue
            block = m.group(1)
            im = re.search(r'"issue": "#(\d+)"', block)
            if not im or int(im.group(1)) not in split or int(im.group(1)) == target:
                continue
            new_block = block[:im.start()] + f'"issue": "#{target}"' + block[im.end():]
            text = text[:m.start(1)] + new_block + text[m.end(1):]
            moved += 1
    with open(path, "w", encoding="utf-8") as fh:
        fh.write(text)
    return moved


def read_device_known(path):
    """device-known.json as a dict (its `_comment` first), or None when it can't be read."""
    try:
        with open(path, encoding="utf-8") as fh:
            known = json.load(fh)
    except (OSError, ValueError):
        return None
    return known if isinstance(known, dict) else None


def write_device_known(path, known):
    """Writes device-known.json as DeviceParityReportTest does: one line per card, keys as they come, metadata last."""
    def ordered(e):
        return [(c, v) for c, v in e.items() if c not in DEVICE_KNOWN_META] + [
            (c, e[c]) for c in DEVICE_KNOWN_META if c in e
        ]
    body = ",\n".join(" " + json.dumps(k) + ": {" + ", ".join(f"{json.dumps(c)}: {json.dumps(v)}" for c, v in ordered(e)) + "}"
                      for k, e in known.items() if not k.startswith("_"))
    head = ' "_comment": ' + json.dumps(known.get("_comment", ""), ensure_ascii=False)
    with open(path, "w", encoding="utf-8", newline="\n") as fh:
        fh.write("{\n" + head + (",\n" + body if body else "") + "\n}\n")


def unlinked(v):
    """A device-known.json check that names no issue yet: "" (from --update-known)."""
    return not v


def link_device_known(path, actions, issues=None, corpus_dir=PARITY):
    """Gives each device-known.json check without an issue ("") the issue that
    tracks it, and keeps the file's one-line-per-card layout. Returns how many checks it linked.

    First the families this run found: the one `--apply` filed or the one the run linked. A card type's family takes the
    card's other checks, which are its cause seen through other gates, but not text weight or width, which are one
    family across card types (the all-cards family takes only those). Then [issues] (open ones, with their markers and
    recorded cases) take what is left, whether or not its card differs in this run: [backfill_device_known]."""
    known = read_device_known(path)
    if known is None:
        return 0
    was_unlinked = {
        k: all(unlinked(v) for c, v in e.items() if c not in DEVICE_KNOWN_META)
        for k, e in known.items()
        if not k.startswith("_") and isinstance(e, dict)
    }
    linked = 0
    for a in actions:
        n = a.filed if a.kind == "file" else a.issue
        if not n or a.fam.source != "device":
            continue
        for f in a.fam.findings:
            e = known.get(f.key)
            if not isinstance(e, dict):
                continue
            for c in e:
                if c in DEVICE_KNOWN_META:
                    continue
                if unlinked(e[c]) and (c in TYPESETTING) == (a.fam.subject == ALL_CARDS):
                    e[c] = f"#{n}"
                    linked += 1
    if issues:
        failing = {f.key: f.checks for a in actions if a.fam.source == "device" for f in a.fam.findings}
        linked += len(backfill_device_known(known, issues, corpus_dir, failing)[0])
    # Newly linked entries default to `"level": "scoped"` so they excuse only their listed checks (#2340);
    # existing already-linked clear entries and explicit `"level": "borderline"` entries stay as they are.
    for k, e in known.items():
        if not was_unlinked.get(k) or "level" in e:
            continue
        if any(not unlinked(v) for c, v in e.items() if c not in DEVICE_KNOWN_META):
            e["level"] = "scoped"
    write_device_known(path, known)
    return linked


def backfill_device_known(known, issues, corpus_dir=PARITY, failing=None):
    """Fills the checks of [known] that name no issue from the open issues' markers, in place: (filled, left), where
    filled is [(case key, check, "#N")] and left is [(case key, check, why)].

    A check's issue is its family's, as `families` groups them: a card type's `device · <route> · <subject>` (found by
    its marker, which the reporter writes in the issue and its comments), else an older per-check issue of the card
    type for that very check (`device · <route> · <subject> · <check> · <band>`); and for text weight and width the
    all-cards issue of that check that recorded the case (any band, any frame: the older issues recorded a card at the S1's
    frame, `s1/<case>`). Only open issues count: a closed one's number would say a fix landed that the list still
    holds a difference for (the reporter reopens it when that family fails again).

    [failing] is what a run found, if given: case key -> {check: badness}. A card that fails text weight or width there
    is linked by the band it fails in (`device · all · all-cards · <check> · <band>`), with or without other checks
    failing too, which is when `families` files it under its card type."""
    by_key = {}
    for i in sorted(issues.values(), key=lambda i: i.number):
        for k in i.keys:
            by_key.setdefault(k, []).append(i)

    def open_one(k):
        return next((i for i in by_key.get(k, []) if i.is_open), None)

    filled, left = [], []
    for key, e in known.items():
        if key.startswith("_") or not isinstance(e, dict):
            continue
        case = key.split("/", 1)[1] if "/" in key else key
        subj, rt = subject(corpus_dir, case), route(corpus_dir, case)
        card_key = " · ".join(("device", rt, subj))
        for c in e:
            if c in DEVICE_KNOWN_META or not unlinked(e[c]):
                continue
            if c in TYPESETTING:
                found = None
                if c in (failing or {}).get(key, {}):
                    found = open_one(family_key("device", ALL_CARDS, "all", c, band("device", c, failing[key][c])))
                # Else the all-cards issues of this check that recorded the case, the newest run's first.
                cands = [] if found else sorted({i for i in issues.values() if i.is_open for fk, cs in i.state.items()
                                if fk.startswith("device · all · all-cards · ") and key_check(fk) == c
                                and any(x.split("/", 1)[-1] == case for x in cs)},
                               key=lambda i: (-i.latest_run, i.number))
                found, why = found or (cands[0] if cands else None), f"no open all-cards {c} issue found it"
            else:
                found = open_one(card_key) or next((i for k, v in sorted(by_key.items())
                                                    if k.startswith(card_key + " · ") and key_check(k) == c
                                                    for i in v if i.is_open), None)
                # The card type's own issue, or an older one for a check of it, closed: the newest says what happened.
                closed = max((i for k, v in by_key.items() if k == card_key or k.startswith(card_key + " · ")
                              for i in v if not i.is_open), key=lambda i: i.number, default=None)
                why = (f"its card type's issue #{closed.number} is closed ({(closed.state_reason or 'closed').lower().replace('_', ' ')})"
                       if closed else f"no issue for `{card_key}`")
            if found:
                e[c] = f"#{found.number}"
                filled.append((key, c, e[c]))
            else:
                left.append((key, c, why))
    return filled, left


def strip_store(a, log):
    """Where --apply pushes the strips, or None: no --strips-branch, no run id, or no STRIPS_TOKEN for GitHub."""
    if not a.strips_branch:
        return None
    if not a.run_id:
        log("no run id (--run-id or GITHUB_RUN_ID): the strips stay in the report artifact")
        return None
    remote = a.strips_remote or f"https://github.com/{a.repo}.git"
    token = os.environ.get("STRIPS_TOKEN") or None
    if remote.startswith("https://") and not token:
        log("no STRIPS_TOKEN: the strips stay in the report artifact")
        return None
    return StripStore(remote, a.strips_branch, a.run_id, f"https://raw.githubusercontent.com/{a.repo}", token, log=log)


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("reports", nargs="+", help="report folders (report.json, img/), or folders above them")
    ap.add_argument("--apply", action="store_true", help="file the issues and comments (needs GH_TOKEN with issues: write)")
    ap.add_argument("--repo", default=os.environ.get("GITHUB_REPOSITORY", "GlassworksHQ/glassworks"))
    ap.add_argument("--gh", default="gh", help="the gh command (tests pass a fake)")
    ap.add_argument("--corpus", default=PARITY, help="the parity corpus folder (open.json, corpus/)")
    ap.add_argument("--label", action="append", help="labels for a new issue (default: 'area: vitro' and 'bug')")
    ap.add_argument("--max-new", type=int, default=10, help="new issues a run files at most (default 10); the rest wait")
    ap.add_argument("--max-cases", type=int, default=20, help="cases an issue lists (default 20), then 'and N more'")
    ap.add_argument("--strips", type=int, default=3, help="strips shown in an issue or comment (default 3)")
    ap.add_argument("--strips-branch", default=None, metavar="BRANCH",
                    help="with --apply: push the strips to this existing branch and embed them by URL (CI: parity-strips)")
    ap.add_argument("--strips-remote", default=None, help="where the branch is (default: https://github.com/<repo>.git)")
    ap.add_argument("--run-id", default=os.environ.get("GITHUB_RUN_ID"), help="the folder the strips go in (default: $GITHUB_RUN_ID)")
    ap.add_argument("--run-url", default=None, help="the run that found them, linked from the issue")
    ap.add_argument("--split", action="append", default=[], metavar="ISSUE",
                    help="regroup the cases open.json links to this catch-all issue (see above)")
    ap.add_argument("--write-open-json", action="store_true", help="with --split and --apply: relink the moved entries")
    ap.add_argument("--write-device-known", action="store_true",
                    help="give device-known.json's checks without an issue their family's (filed with --apply, or linked)")
    ap.add_argument("--no-issues", action="store_true", help="don't read GitHub (plan from open.json alone)")
    ap.add_argument("--max-close", type=int, default=30,
                    help="issues a run closes at most (default 30); past it none closes, as a broken run would look")
    a = ap.parse_args(argv)
    labels = a.label or ["area: vitro", "bug"]
    split = {issue_number(s) for s in a.split if issue_number(s)}
    log = lambda m: print(m, file=sys.stderr)

    findings, seen = load(a.reports, a.corpus)
    if not seen["reports"]:
        print("## Vitro parity issues\n\nNo parity report to read (the harness failed before comparing).")
        return 0
    open_read = read_open_json(os.path.join(a.corpus, "open.json"), failed=False)
    open_entries = dict(open_read or {})
    device_known = read_open_json(os.path.join(a.corpus, "device-known.json"))
    open_entries.update(device_entries(device_known, findings))
    gh = Gh(a.gh, a.repo)
    issues, note = {}, ""
    if not a.no_issues:
        try:
            issues = gh.issues(labels[0])
        except (RuntimeError, OSError, ValueError) as e:
            if a.apply:
                log(f"report_issues.py: can't read the open issues, so nothing is filed: {e}")
                return 1
            note = f"\n> The open issues couldn't be read ({str(e)[:160]}), so markers and mentions weren't checked.\n"
        else:
            # Resolve any issue referenced by open.json / device-known.json for a current finding that wasn't in the
            # open + "Vitro parity" list (e.g. a closed hand-filed issue), so link() never treats a closed issue as open.
            missing_nums = sorted({
                n for f in findings
                for n in (issue_number((open_entries.get(f.key) or {}).get("issue")),)
                if n and n not in issues and n not in split
            })
            for n in missing_nums:
                resolved = gh.issue_or_none(n)
                if resolved is not None:
                    issues[n] = resolved
    # A catch-all being split keeps its cases apart, and so does a holding issue (held_part): read the issues first.
    fams = families(findings, a.corpus, lambda f: (lambda n: n if n in split else held_part(f, open_entries, issues))(
        issue_number((open_entries.get(f.key) or {}).get("issue"))))
    this_run = run_id_of(a.run_id, a.run_url)
    actions = plan(fams, open_entries, issues, split, a.max_new if not split else max(a.max_new, len(fams)), this_run)
    closing = None
    if not a.no_issues and not note:
        closing = plan_closes(actions, issues, None if open_read is False else open_entries, device_run(a.reports),
                              open_json_history(a.corpus), baseline_refs(a.corpus), a.max_close, this_run)
        if closing[2]:
            log(f"report_issues.py: warning: {len(closing[0])} issues would close, more than --max-close "
                f"{a.max_close}: none closes")
    kept_dups = set()
    dups = plan_duplicates(actions, issues, kept_dups)
    if a.apply:
        apply_actions(gh, actions, labels, a.run_url, a.max_cases, a.strips, log, strip_store(a, log))
        apply_duplicates(gh, dups, log)
        if closing and not closing[2]:
            apply_closes(gh, closing[0], issues, a.run_url, a.max_cases, log)
        if a.write_open_json and split:
            n = relink_open_json(os.path.join(a.corpus, "open.json"), actions, split)
            log(f"relinked {n} open.json entries")
    if a.write_device_known:
        n = link_device_known(os.path.join(a.corpus, "device-known.json"), actions, issues, a.corpus)
        log(f"linked {n} device-known.json check(s) to their family's issue")
    md = markdown(actions, seen, a.apply, a.max_cases, a.strips, a.run_url, closing=closing)
    if dups:
        md += ("\n### Folded into a card type's issue\n\n" + ("Closed" if a.apply else "Would close") + " as duplicates: "
               + ", ".join(f"#{o.number} → {('#' + str(x.issue)) if x.issue else 'the new issue for `' + x.fam.key + '`'}" for o, x in dups) + ".\n")
    if kept_dups:
        md += (("" if dups else "\n### Folded into a card type's issue\n\n") + f"\n{len(kept_dups)} duplicate(s) left open: labeled "
               f"{KEEP_OPEN}: " + ", ".join(f"#{n}" for n in sorted(kept_dups)) + ".\n")
    if a.apply and not a.no_issues:
        # A note, on main and at night only: a pull request's run changes neither the list nor the issues.
        md += closed_known_markdown(closed_known(device_known, issues, gh.issue_or_none))
    print(md + note, end="")
    return 0


if __name__ == "__main__":
    sys.exit(main())

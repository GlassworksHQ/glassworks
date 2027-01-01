"""python3 -m unittest discover -s tools/vitro-parity/test

The parity issue reporter (report_issues.py): families, dedupe against open.json, device-known.json and the reporter's
markers, the dry run's output and what --apply asks gh for. gh is test/fake_gh.py: no network. The host's findings
are structural (bounds, font, texts, card count): its pixels are never judged."""
import argparse
import contextlib
import io
import json
import os
import re
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
sys.path.insert(0, os.path.join(HERE, "..", ".."))
import report_issues as R  # noqa: E402
import scratch_git  # noqa: E402

scratch_git.leave_the_real_one()

FAKE_GH = f"{sys.executable} {os.path.join(HERE, 'fake_gh.py')}"
REPO = os.path.dirname(os.path.dirname(os.path.dirname(HERE)))
PARITY_SRC = os.path.join(REPO, "engines", "engine-vitro", "src", "test", "java", "dev", "glassworks", "engine", "vitro", "parity")

CARDS = {
    "tile-a": {"card": {"type": "tile", "entity": "light.a"}},
    "tile-b": {"card": {"type": "tile", "entity": "light.b"}},
    "tile-c": {"card": {"type": "tile", "entity": "light.c"}},
    "tile-far": {"card": {"type": "tile", "entity": "light.d"}},
    "glance-a": {"card": {"type": "glance", "entities": ["light.a"]}},
    "s-mushroom-light-x": {"route": "island", "card": {"type": "custom:mushroom-light-card", "entity": "light.a"}},
    "s-mushroom-fan-y": {"route": "island", "card": {"type": "custom:mushroom-fan-card", "entity": "fan.a"}},
    "s-mushroom-fan-z": {"route": "island", "card": {"type": "custom:mushroom-fan-card", "entity": "fan.b"}},
    "s-bubble-x": {"route": "island", "card": {"type": "custom:bubble-card", "card_type": "button"}},
    "t-tile-added-to-removed": {"card": {"type": "tile", "entity": "light.a"}},
    "t-glance-added-to-removed": {"card": {"type": "glance", "entities": ["light.a"]}},
    "x-grid-island-cardmod-dark": {"route": "island", "card": {"type": "custom:mushroom-lock-card"}},
    "m-tile-dev": {"card": {"type": "tile", "entity": "light.a"}},
    "m-tile-dev2": {"card": {"type": "tile", "entity": "light.b"}},
}


def host(case, pixel=0.01, region=0.05, bounds=0.0, font=0.0, missing=(), status="regression", frame="s1", corpus="committed", slots=(1, 1), extra=()):
    return {"corpus": corpus, "frame": frame, "case": case, "status": status, "pixelTolerant": pixel, "pixelStrict": pixel,
            "region": region, "bounds": bounds, "fontDelta": font, "missingTexts": list(missing), "extraTexts": list(extra),
            "slotsHa": [[0, 0, 10, 10]] * slots[0], "slotsVitro": [[0, 0, 10, 10]] * slots[1],
            "reasons": [], "image": f"img/committed/{frame}/{case}.png"}


def device_card(case, ink=0.0, ssim=0.95, region=0.0, weight=0.0, width=0.0, problems=(), status="regression", at="w320"):
    return {"case": case, "width": at, "status": status, "device": {"pixel": 0.0, "ink": ink, "region": region, "ssim": ssim, "weight": weight, "weightText": "On",
                                     "width": width, "widthText": "Kitchen", "textProblems": list(problems), "size": 0}}


def write(path, data):
    with open(path, "wb" if isinstance(data, bytes) else "w") as fh:
        fh.write(data)


def read(path):
    with open(path, encoding="utf-8") as fh:
        return fh.read()


class Fixture:
    """A corpus (corpus/*.json, open.json) and report folders in a temporary directory, and a fake gh."""

    def __init__(self, d, open_json=None, issues=(), device_known=None):
        self.d = d
        self.corpus = os.path.join(d, "parity")
        os.makedirs(os.path.join(self.corpus, "corpus"))
        for k, v in CARDS.items():
            write(os.path.join(self.corpus, "corpus", k + ".json"), json.dumps(v))
        self.open_json = os.path.join(self.corpus, "open.json")
        with open(self.open_json, "w") as fh:
            fh.write(json.dumps({"_comment": "x", **(open_json or {})}, indent=1) + "\n")
        self.device_known = os.path.join(self.corpus, "device-known.json")
        if device_known is not None:
            write(self.device_known, json.dumps({"_comment": "x", **device_known}, indent=1) + "\n")
        self.gh = os.path.join(d, "gh")
        os.makedirs(self.gh)
        write(os.path.join(self.gh, "issues.json"), json.dumps(list(issues)))
        os.environ["FAKE_GH_DIR"] = self.gh

    def host_report(self, results, name="host"):
        rd = os.path.join(self.d, name)
        for r in results:
            p = os.path.join(rd, r["image"])
            os.makedirs(os.path.dirname(p), exist_ok=True)
            write(p, b"png")
        write(os.path.join(rd, "report.json"), json.dumps({"haVersion": "2026.12.0", "results": results}))
        return rd

    def device_report(self, cards, name="device"):
        rd = os.path.join(self.d, name, "shard0")
        results = []
        for c in cards:
            os.makedirs(os.path.join(rd, "img", c["width"]), exist_ok=True)
            write(os.path.join(rd, "img", c["width"], c["case"] + ".png"), b"png")
            results.append({"width": c["width"], "case": c["case"], "status": c.pop("status", "regression"), "reasons": c.pop("reasons", []),
                            "image": f"img/{c['width']}/{c['case']}.png"})
        write(os.path.join(rd, "report.json"), json.dumps({"source": "device", "results": results, "cards": cards, "skipped": {}}))
        return os.path.join(self.d, name)

    def run(self, *args):
        out = io.StringIO()
        # Hermetic: on CI the job's own GITHUB_RUN_ID (and the like) would stand in for a test's --run-url.
        env = {k: v for k, v in os.environ.items() if not k.startswith("GITHUB_") and k != "STRIPS_TOKEN"}
        with mock.patch.dict(os.environ, env, clear=True), \
                contextlib.redirect_stdout(out), contextlib.redirect_stderr(io.StringIO()):
            code = R.main([*args, "--corpus", self.corpus, "--gh", FAKE_GH, "--repo", "example/repo"])
        return code, out.getvalue()

    def calls(self, verb=None):
        p = os.path.join(self.gh, "calls.jsonl")
        calls = [json.loads(line) for line in read(p).splitlines()] if os.path.isfile(p) else []
        return [c for c in calls if verb is None or c["args"][:2] == ["issue", verb]]


def entry(issue, bounds=0.0, missing=0):
    return {"owner": "#799", "issue": issue, "bounds": bounds, "font": 0, "missingText": missing, "reason": "made up"}


class FamilyTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.fx = Fixture(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def fams(self, results):
        fs, _ = R.load([self.fx.host_report(results)], self.fx.corpus)
        return {f.key: sorted(f.cases) for f in R.families(fs, self.fx.corpus)}

    def test_same_card_check_and_band_is_one_family(self):
        fams = self.fams([host("tile-a", bounds=4.5), host("tile-b", bounds=3.5), host("tile-far", bounds=30.0),
                          host("glance-a", bounds=4.5)])
        self.assertEqual(fams["host · native · tile · bounds · slight"], ["s1/tile-a", "s1/tile-b"])
        self.assertEqual(fams["host · native · tile · bounds · far"], ["s1/tile-far"])
        self.assertEqual(fams["host · native · glance · bounds · slight"], ["s1/glance-a"])

    def test_the_host_never_files_pixels(self):
        # How a card looks is the device run's: a host result past every old pixel and region threshold is no finding.
        self.assertEqual(self.fams([host("tile-a", pixel=0.9, region=0.9)]), {})

    def test_a_color_one_side_lacks_is_the_hosts_one_finding_about_looks(self):
        what = "a color Home Assistant doesn't have there: Vitro #ff00ff at (212, 96), where Home Assistant has #00c853; its nearest is #1c1c1c, Δ0.48 > 0.10"
        r = dict(host("tile-a"), stray=0.48, strayColor=what)
        self.assertEqual(self.fams([r]), {"host · native · tile · stray · clear": ["s1/tile-a"]})
        self.assertEqual(R.host_checks(r, {})[1]["stray"], what)
        # The number alone is in every result: only a color that failed is named.
        self.assertEqual(self.fams([dict(host("tile-a"), stray=0.41)]), {})

    def test_a_wrong_text_color_files_its_own_host_family(self):
        what = "“Desk lamp”: drawn color #f4f4f5 in Vitro against #ff5252 in Home Assistant (Δ163 > 16)"
        r = dict(host("tile-a"), textColor=what, textColorDelta=163)
        self.assertEqual(self.fams([r]), {"host · native · tile · text-color · far": ["s1/tile-a"]})
        self.assertEqual(R.host_checks(r, {})[1]["text-color"], what)

    def test_a_missing_text_or_card_outranks_the_bounds(self):
        fams = self.fams([host("tile-a", bounds=30.0, missing=["On"]), host("tile-b", bounds=30.0, slots=(1, 0))])
        self.assertIn("host · native · tile · texts · one", fams)
        self.assertIn("host · native · tile · cards · one", fams)

    def test_the_worst_check_by_its_threshold_names_the_family(self):
        # font 3.5 px is 3.5× its 1 px; bounds 4.5 px is 1.5× its 3 px: the font check names it.
        fams = self.fams([host("tile-a", bounds=4.5, font=3.5)])
        self.assertEqual(list(fams), ["host · native · tile · font · clear"])

    def test_island_cards_group_by_package_and_transitions_by_kind(self):
        fams = self.fams([host("s-mushroom-light-x", bounds=4.5), host("s-mushroom-fan-y", bounds=4.5),
                          host("s-bubble-x", bounds=4.5), host("t-tile-added-to-removed", missing=["Entity not found"]),
                          host("t-glance-added-to-removed", missing=["Entity not found"]),
                          host("x-grid-island-cardmod-dark", bounds=4.5)])
        self.assertEqual(fams["host · island · package:mushroom · bounds · slight"], ["s1/s-mushroom-fan-y", "s1/s-mushroom-light-x"])
        self.assertIn("host · island · package:bubble · bounds · slight", fams)
        self.assertEqual(fams["host · native · transition:added-to-removed · texts · one"],
                         ["s1/t-glance-added-to-removed", "s1/t-tile-added-to-removed"])
        self.assertIn("host · island · combo:grid-island:cardmod · bounds · slight", fams)
        self.assertEqual(R.card_name("combo:horizontal-stack-tile:plain"), "Horizontal stack holding a tile")
        self.assertEqual(R.card_name("combo:grid-island:cardmod"), "Grid holding an island card with card_mod")

    def test_only_regressions_and_open_bugs_from_the_committed_corpus(self):
        fams = self.fams([host("tile-a", bounds=4.5, status="drift"), host("tile-b", bounds=4.5, status="error"),
                          host("tile-c", bounds=4.5, corpus="local"), host("glance-a", bounds=1.0)])
        self.assertEqual(fams, {})

    def test_device_gates(self):
        rd = self.fx.device_report([device_card("m-tile-dev", width=0.05), device_card("m-tile-dev2", width=0.04),
                                    device_card("glance-a", ink=0.25, ssim=0.2, problems=["not in Vitro: “On”"])])
        fs, seen = R.load([rd], self.fx.corpus)
        self.assertEqual(seen["device"], 3)
        fams = {f.key: sorted(f.cases) for f in R.families(fs, self.fx.corpus)}
        self.assertEqual(fams["device · all · all-cards · width · slight"], ["w320/m-tile-dev", "w320/m-tile-dev2"])
        self.assertIn("device · native · glance", fams)  # one family per card type on the device

    def test_a_short_run_is_judged_by_its_own_weight_gate(self):
        # “°C” (two glyphs) has a ±12% gate of its own: 10% heavier is no finding, 14% is.
        light, heavy = device_card("tile-a", weight=0.10), device_card("tile-b", weight=0.14)
        for c in (light, heavy):
            c["device"].update(weightText="°C", weightTol=0.12)
        fs, _ = R.load([self.fx.device_report([light, heavy])], self.fx.corpus)
        self.assertEqual([f.key for f in fs], ["w320/tile-b"])

    def test_text_width_and_weight_group_across_card_types(self):
        # How the two engines set type, not one card: one family per check, source and band, listing the card types.
        rd = self.fx.device_report([device_card("m-tile-dev", width=0.05), device_card("glance-a", width=0.04),
                                    device_card("tile-a", weight=0.08), device_card("tile-b", width=0.12),
                                    device_card("tile-c", ink=0.2)])
        fs, _ = R.load([rd], self.fx.corpus)
        fams = {f.key: f for f in R.families(fs, self.fx.corpus)}
        self.assertEqual(sorted(fams), ["device · all · all-cards · weight · slight", "device · all · all-cards · width · clear",
                                        "device · all · all-cards · width · slight", "device · native · tile"])
        width = fams["device · all · all-cards · width · slight"]
        self.assertEqual(sorted(width.cases), ["w320/glance-a", "w320/m-tile-dev"])
        self.assertEqual(R.title(width), "Vitro parity (device): text drawn slightly wider or narrower than HA's, across 2 card types")
        body, _ = R.issue_body(R.Action("file", width, new=width.sorted()), None, 20, 3)
        self.assertIn("**Card types** (2): Glance card (1), Tile card (1).", body)

    def test_titles_are_plain(self):
        fs, _ = R.load([self.fx.host_report([host("tile-a", bounds=30.0), host("s-mushroom-fan-y", missing=["3 hours ago"])])], self.fx.corpus)
        titles = sorted(R.title(f) for f in R.families(fs, self.fx.corpus))
        self.assertEqual(titles, ["Vitro parity: Mushroom card in an island leaves out text HA shows",
                                  "Vitro parity: Tile card is far off HA's size or place"])

    def test_the_same_card_at_two_widths_is_one_family(self):
        # The device keys a case by its card width; the family is the card's, whatever widths show it.
        rd = self.fx.device_report([device_card("tile-a", ink=0.2, at="w224"), device_card("tile-a", ink=0.2, at="w464")])
        fs, _ = R.load([rd], self.fx.corpus)
        [fam] = R.families(fs, self.fx.corpus)
        self.assertEqual(sorted(fam.cases), ["w224/tile-a", "w464/tile-a"])


class DedupeTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()

    def tearDown(self):
        self.tmp.cleanup()

    def test_a_family_open_json_links_is_left_alone_until_something_new(self):
        fx = Fixture(self.tmp.name, {"s1/tile-a": entry("#1001", bounds=4.5), "s1/tile-b": entry("#1001", bounds=3.5)})
        rd = fx.host_report([host("tile-a", bounds=4.5, status="open"), host("tile-b", bounds=3.5, status="open")])
        code, md = fx.run(rd)
        self.assertEqual(code, 0)
        self.assertIn("| none | `host · native · tile · bounds · slight` | 2 | #1001 (open.json) |", md)
        self.assertNotIn("| file |", md)

    def test_a_new_case_in_a_linked_family_is_a_comment_not_an_issue(self):
        fx = Fixture(self.tmp.name, {"s1/tile-a": entry("#1001", bounds=4.5)})
        rd = fx.host_report([host("tile-a", bounds=4.5, status="open"), host("tile-b", bounds=3.5)])
        _, md = fx.run(rd, "--apply")
        self.assertEqual(fx.calls("create"), [])
        [c] = fx.calls("comment")
        self.assertEqual(c["args"][2], "1001")
        self.assertIn("s1/tile-b", c["body"])
        self.assertNotIn("`s1/tile-a`", c["body"])
        self.assertIn("<!-- vitro-parity-family: host · native · tile · bounds · slight -->", c["body"])

    def test_worse_than_open_json_comments_on_the_case_own_issue(self):
        fx = Fixture(self.tmp.name, {"s1/tile-a": entry("#1001", bounds=4.5), "s1/tile-b": entry("#1002", bounds=4.5)})
        rd = fx.host_report([host("tile-a", bounds=3.1, status="open"), host("tile-b", bounds=6.0, status="regression")])
        fx.run(rd, "--apply")
        [c] = fx.calls("comment")
        self.assertEqual(c["args"][2], "1002")
        self.assertIn("worse than recorded", c["body"])

    def test_a_measure_within_the_slack_is_not_worse(self):
        # As the harness does: 5.9 px is within the 5 px open.json recorded plus its 1 px slack.
        fx = Fixture(self.tmp.name, {"s1/tile-a": entry("#1001", bounds=5.0)})
        rd = fx.host_report([host("tile-a", bounds=5.9, status="open")])
        _, md = fx.run(rd)
        self.assertIn("#1001 (open.json) |", md)
        self.assertNotIn("worse", md)

    def test_a_worsening_is_commented_once_not_on_every_run(self):
        # open.json recorded 3 px; the run measures 8: one comment. The next run (the comment is on the issue now)
        # measures the same and says nothing; only a case worse than both the entry and that comment is news.
        fx = Fixture(self.tmp.name, {"s1/tile-a": entry("#1001", bounds=4.5), "s1/glance-a": entry("#1001", bounds=4.5)})
        rd = fx.host_report([host("tile-a", bounds=8.0, status="regression"), host("glance-a", bounds=4.5, status="open")])
        fx.run(rd, "--apply")
        [c] = fx.calls("comment")
        self.assertEqual(c["args"][2], "1001")
        write(os.path.join(fx.gh, "issues.json"), json.dumps([{"number": 1001, "title": "Vitro parity: tile", "body": "by hand",
                                                               "comments": [{"body": c["body"]}]}]))
        fx.run(rd, "--apply")
        self.assertEqual(len(fx.calls("comment")), 1)
        rd = fx.host_report([host("tile-a", bounds=8.5, status="regression"), host("glance-a", bounds=4.5, status="open")], "h2")
        fx.run(rd, "--apply")
        self.assertEqual(len(fx.calls("comment")), 1)  # within the slack of what the comment recorded
        rd = fx.host_report([host("tile-a", bounds=12.0, status="regression"), host("glance-a", bounds=4.5, status="open")], "h3")
        fx.run(rd, "--apply")
        self.assertEqual(len(fx.calls("comment")), 2)

    def test_a_worse_comment_on_another_issue_does_not_move_the_family(self):
        # tile-a's open.json issue is #1002, the family's is #1001: the comment on #1002 records the case but
        # carries no marker, so the family stays on #1001.
        fx = Fixture(self.tmp.name, {"s1/tile-a": entry("#1002", bounds=0.5), "s1/tile-b": entry("#1001", bounds=4.5),
                                     "s1/tile-c": entry("#1001", bounds=4.5)})
        rd = fx.host_report([host("tile-a", bounds=3.5), host("tile-b", bounds=3.1, status="open"), host("tile-c", bounds=3.1, status="open")])
        fx.run(rd, "--apply")
        [c] = fx.calls("comment")
        self.assertEqual(c["args"][2], "1002")
        self.assertNotIn("vitro-parity-family:", c["body"])
        self.assertIn('"link":false', c["body"])
        write(os.path.join(fx.gh, "issues.json"), json.dumps([{"number": 1002, "title": "Vitro parity: x", "body": "", "comments": [{"body": c["body"]}]}]))
        rd = fx.host_report([host("tile-a", bounds=3.5), host("tile-b", bounds=3.1, status="open"), host("tile-c", bounds=3.1, status="open"),
                             host("tile-far", bounds=3.2)], "h2")
        _, md = fx.run(rd)
        self.assertIn("| comment | `host · native · tile · bounds · slight` | 4 | #1001 (open.json): 1 new |", md)  # not #1002

    def test_mentions_survive_the_reporter_commenting_on_a_hand_filed_issue(self):
        reporter = ("<!-- vitro-parity-family: device · native · tile · shape · clear -->\n| `w320/m-tile-dev2` |\n"
                    '<!-- vitro-parity-state: {"key":"device · native · tile · shape · clear","cases":{"w320/m-tile-dev2":{"shape":0.4}}} -->')
        fx = Fixture(self.tmp.name, issues=[{"number": 1071, "title": "Vitro parity: an unavailable tile drops its circle",
                                             "body": "Found by the device parity run. `m-tile-dev` and `tile-a`.",
                                             "comments": [{"body": reporter}]}])
        issue = R.Issue(1071, "Vitro parity: an unavailable tile drops its circle", "Found by the device parity run. `m-tile-dev` and `tile-a`.",
                        [{"body": reporter}])
        self.assertEqual(issue.mentions, {"m-tile-dev", "tile-a"})  # the hand-written ones, not the reporter's table
        # Another family the hand-written text names: still linked by the mention, not filed again.
        rd = fx.device_report([device_card("m-tile-dev", ink=0.2), device_card("tile-a", ink=0.2)])
        _, md = fx.run(rd)
        self.assertIn("#1071 (mention)", md)
        self.assertNotIn("| file |", md)

    def test_an_unlabelled_hand_filed_issue_is_found_by_its_title(self):
        fx = Fixture(self.tmp.name, issues=[{"number": 1200, "title": "Vitro parity: tile rows", "labels": [],
                                             "body": "Host. `tile-a` and `tile-b`.", "comments": []},
                                            {"number": 1201, "title": "Something else", "labels": [], "body": "`tile-c`", "comments": []}])
        rd = fx.host_report([host("tile-a", bounds=4.5), host("tile-b", bounds=4.5), host("tile-c", bounds=30.0)])
        _, md = fx.run(rd)
        self.assertIn("#1200 (mention)", md)
        self.assertIn("| file | `host · native · tile · bounds · far` | 1 |", md)

    def test_omitted_measures_are_zero_and_the_slot_delta_is_signed(self):
        # As ParityOpen/ParityBaseline: an entry without font reads 0, so a font past the threshold is worse; a slot
        # delta that flips from -1 to +1 is worse though its size is the same.
        e = entry("#1001", bounds=5.0)
        del e["font"]
        e["slotDelta"] = -1
        fx = Fixture(self.tmp.name, {"s1/tile-a": e, "s1/tile-b": entry("#1001", bounds=5.0)})
        rd = fx.host_report([host("tile-a", bounds=5.0, font=3.0, status="regression"), host("tile-b", bounds=5.0, slots=(1, 2), status="regression")])
        fs, _ = R.load([rd], fx.corpus)
        opened = R.read_open_json(fx.open_json)
        a, b = sorted(fs, key=lambda f: f.key)
        self.assertEqual(R.open_record(opened["s1/tile-a"])["font"], 0)
        self.assertTrue(R.worse_than(a, R.open_record(opened["s1/tile-a"])))
        self.assertEqual(b.slot_delta, 1)
        self.assertTrue(R.worse_than(b, R.open_record(opened["s1/tile-b"])))
        e2 = dict(opened["s1/tile-b"], slotDelta=1)
        self.assertFalse(R.worse_than(b, R.open_record(e2)))

    def test_a_host_text_only_vitro_shows_is_its_own_family_and_a_known_count_holds_it(self):
        # #1814: the host's extraTexts, as the device run's text-extra. A case threshold or an open.json entry that
        # records extraText allows that many; the reporter reads both as the harness does (ParityBaseline.worseThan).
        checks, shown = R.host_checks(host("sensor-ping", extra=["ms"]), {})
        self.assertEqual(checks["text-extra"], 1)
        self.assertIn("“ms”", shown["text-extra"])
        self.assertNotIn("text-extra", R.host_checks(host("sensor-ping", extra=["ms"]), {"extraText": 1})[0])
        self.assertNotIn("text-extra", R.host_checks(host("sensor-ping"), {})[0])
        fx = Fixture(self.tmp.name)
        _, md = fx.run(fx.host_report([host("tile-a", extra=["ms"])]))
        self.assertIn("| file | `host · native · tile · text-extra · one` | 1 |", md)
        self.assertEqual(R.threshold("host", "text-extra"), "none extra")
        e = dict(entry("#1001"), extraText=1)
        fs, _ = R.load([fx.host_report([host("tile-a", extra=["ms", "Hz"])])], fx.corpus)
        self.assertEqual(R.open_record(e)["text-extra"], 1)
        self.assertTrue(R.worse_than(fs[0], R.open_record(e)))
        self.assertFalse(R.worse_than(fs[0], R.open_record(dict(e, extraText=2))))

    def test_host_position_uses_the_judged_offset_even_with_a_larger_raw_delta(self):
        r = dict(host("tile-a"), positionDelta=45)
        self.assertNotIn("position", R.host_checks(r, {})[0])  # older, diagnostic-only report
        self.assertNotIn("position", R.host_checks(dict(r, placementDelta=8), {})[0])
        r["placementDelta"] = 28
        self.assertEqual(28, R.host_checks(r, {"position": 44})[0]["position"])
        fx = Fixture(self.tmp.name)
        _, md = fx.run(fx.host_report([r]))
        self.assertIn("| file | `host · native · tile · position · clear` | 1 |", md)
        self.assertIn("text position Δ28.0 px > 8", md)
        self.assertEqual("8 px", R.threshold("host", "position"))

    def test_a_host_wrap_only_regression_is_a_finding_of_its_own(self):
        # #2589: a text HA and Vitro break into lines differently fails the host run on its own, and no threshold,
        # baseline or open.json entry takes it in: the reporter files it as its own check.
        wrap = "“Upstairs Guest Bedroom Reading Nook”: 1 line(s) in HA (text height 16.4 px), 2 in Vitro"
        r = dict(host("tile-a"), texts=[{"text": "Upstairs Guest Bedroom Reading Nook", "sizeHa": 14, "wrap": wrap},
                                        {"text": "On", "sizeHa": 14}])
        checks, shown = R.host_checks(r, {})
        self.assertEqual(checks["text-wrap"], 1)
        self.assertIn("2 in Vitro", shown["text-wrap"])
        self.assertNotIn("text-wrap", R.host_checks(host("tile-a"), {})[0])
        self.assertEqual(R.threshold("host", "text-wrap"), "the same line breaks")
        fx = Fixture(self.tmp.name)
        _, md = fx.run(fx.host_report([r]))
        self.assertIn("| file | `host · native · tile · text-wrap · one` | 1 |", md)

    def test_a_changed_slot_delta_is_commented_once(self):
        # open.json records one card fewer (-1); the run shows one more (+1): a comment. The next, unchanged run
        # matches the delta that comment recorded and plans nothing.
        e = dict(entry("#1001", bounds=4.5), slotDelta=-1)
        fx = Fixture(self.tmp.name, {"s1/tile-a": e})
        rd = fx.host_report([host("tile-a", bounds=4.5, slots=(1, 2), status="regression")])
        fx.run(rd, "--apply")
        [c] = fx.calls("comment")
        self.assertIn('"slotDelta":1', c["body"])
        write(os.path.join(fx.gh, "issues.json"), json.dumps([{"number": 1001, "title": "Vitro parity: tile", "body": "by hand",
                                                               "comments": [{"body": c["body"]}]}]))
        _, md = fx.run(rd, "--apply")
        self.assertEqual(len(fx.calls("comment")), 1)
        self.assertIn("0 to file, 0 to comment on", md)
        # A reporter issue's own states: a later state's delta replaces the earlier one.
        key = "host · native · tile · cards · one"
        st = lambda d: f"<!-- vitro-parity-state: " + json.dumps({"key": key, "cases": {"s1/tile-a": {"slotDelta": d}}}) + " -->"
        i = R.Issue(1500, "Vitro parity: x", f"<!-- vitro-parity-family: {key} -->\n" + st(1), [{"body": st(2)}])
        self.assertEqual(i.record("s1/tile-a")["slotDelta"], 2)

    def test_a_record_only_comment_is_not_a_mention(self):
        # The reporter's comment on another family's issue lists its cases in a table with a state block but no
        # marker: those backticked keys aren't hand-written mentions.
        record_only = ("Family `host · native · tile · bounds · slight` in this parity run: 1 case(s) worse than recorded.\n\n"
                       "| `s1/tile-a` | card bounds Δ3.5 px > 2 |\n\n"
                       '<!-- vitro-parity-state: {"key":"host · native · tile · bounds · slight","cases":{"s1/tile-a":{"bounds":3.5}},"link":false} -->')
        i = R.Issue(1002, "Vitro parity: x", "By hand: `glance-a`.", [{"body": record_only}])
        self.assertEqual(i.mentions, {"glance-a"})

    def test_the_reporter_marker_finds_its_issue(self):
        key = "host · native · tile · bounds · slight"
        body = f"<!-- vitro-parity-family: {key} -->\n<!-- vitro-parity-state: " + json.dumps(
            {"key": key, "cases": {"s1/tile-a": 3.0, "s1/tile-b": 3.0}}) + " -->"
        fx = Fixture(self.tmp.name, issues=[{"number": 1500, "title": "Vitro parity: Tile card is a few px off", "body": body, "comments": []}])
        rd = fx.host_report([host("tile-a", bounds=3.1), host("tile-b", bounds=3.5)])
        _, md = fx.run(rd, "--apply")
        self.assertEqual(fx.calls("create"), [])
        self.assertEqual(fx.calls("comment"), [])
        self.assertIn("#1500 (marker)", md)
        # A third case joins: a comment, never a second issue.
        rd = fx.host_report([host("tile-a", bounds=3.1), host("tile-b", bounds=3.5), host("tile-c", bounds=3.2)], "host2")
        fx.run(rd, "--apply")
        self.assertEqual(fx.calls("create"), [])
        [c] = fx.calls("comment")
        self.assertEqual(c["args"][2], "1500")
        self.assertIn("1 new case(s)", c["body"])

    def test_a_marker_in_a_comment_counts_and_its_state_records_the_worst(self):
        key = "host · native · tile · bounds · slight"
        st = lambda v: f"<!-- vitro-parity-family: {key} -->\n<!-- vitro-parity-state: " + json.dumps({"key": key, "cases": {"s1/tile-a": v}}) + " -->"
        fx = Fixture(self.tmp.name, issues=[{"number": 1500, "title": "Vitro parity: x", "body": "by hand", "comments": [{"body": st(2.5)}, {"body": st(3.1)}]}])
        rd = fx.host_report([host("tile-a", bounds=3.9)])  # within 1 px of the worst recorded
        _, md = fx.run(rd, "--apply")
        self.assertEqual(fx.calls("comment"), [])
        rd = fx.host_report([host("tile-a", bounds=3.95)], "h2")
        fx.run(rd, "--apply")
        self.assertEqual(fx.calls("comment"), [])
        # Much worse: its measure moves to the next band (another family key), and still goes to the issue that has it.
        rd = fx.host_report([host("tile-a", bounds=6.0)], "h3")
        fx.run(rd, "--apply")
        self.assertEqual(fx.calls("create"), [])
        [c] = fx.calls("comment")
        self.assertEqual(c["args"][2], "1500")
        self.assertIn("worse than recorded", c["body"])

    def test_a_hand_filed_issue_naming_the_cases_is_not_filed_again(self):
        fx = Fixture(self.tmp.name, issues=[{"number": 1071, "title": "Vitro parity: an unavailable tile drops its circle",
                                             "body": "Found by the device parity run (#1064). `m-tile-dev` and `m-tile-dev2`.", "comments": []},
                                            {"number": 1024, "title": "Vitro parity: sections", "body": "Host. `m-tile-dev`", "comments": []}])
        rd = fx.device_report([device_card("m-tile-dev", ssim=0.2), device_card("m-tile-dev2", ssim=0.22)])
        _, md = fx.run(rd)
        self.assertIn("#1071 (mention)", md)
        self.assertNotIn("| file |", md)

    def test_a_device_family_links_through_device_known(self):
        # device-known.json is the device run's own file, as open.json is the host's: a family whose cases it links
        # joins that issue, and a case it doesn't list yet is a comment there.
        fx = Fixture(self.tmp.name, {"s1/m-tile-dev": entry("#1002")}, device_known={"w320/m-tile-dev": {"width": "#1001"}})
        rd = fx.device_report([device_card("m-tile-dev", width=0.05, status="open"), device_card("m-tile-dev2", width=0.05)])
        _, md = fx.run(rd, "--apply")
        self.assertEqual(fx.calls("create"), [])
        [c] = fx.calls("comment")
        self.assertEqual(c["args"][2], "1001")  # never the host's #1002 for the same case
        self.assertIn("w320/m-tile-dev2", c["body"])
        self.assertNotIn("`w320/m-tile-dev`", c["body"])

    def test_a_check_with_no_issue_yet_is_not_a_link_and_hides_nothing(self):
        # "" (--update-known) names no issue. It used to read as an entry that tracks the case, with no number to compare
        # it to, so a case worse than the family's issue recorded was never news.
        key = "device · native · tile"
        body = f"<!-- vitro-parity-family: {key} -->\n<!-- vitro-parity-state: " + json.dumps(
            {"key": key, "cases": {"w320/m-tile-dev": {"ink": 0.16}}}) + " -->"
        with tempfile.TemporaryDirectory() as d:
            fx = Fixture(d, issues=[{"number": 1001, "title": "Vitro parity (device): Tile card differs from HA's", "body": body,
                                     "comments": []}], device_known={"w320/m-tile-dev": {"ink": ""}})
            rd = fx.device_report([device_card("m-tile-dev", ink=0.6, status="open")])
            fs, _ = R.load([rd], fx.corpus)
            self.assertEqual(R.device_entries(R.read_open_json(fx.device_known), fs), {})
            _, md = fx.run(rd, "--apply")
            [c] = fx.calls("comment")
            self.assertEqual(c["args"][2], "1001")
            self.assertIn("1 case(s) worse than recorded", c["body"])
        # A check that does name one still links, whichever check the case's primary one is; the one without isn't excused.
        self.assertEqual(R.device_entries({"w320/m-tile-dev": {"ink": "", "region": "#1005"}}, [R.Finding(
            "device", "w320", "m-tile-dev", "open", {"ink": 0.6, "region": 0.2}, {}, None, [], "")]),
            {"w320/m-tile-dev": {"issue": "#1005", "escalated": True}})

    def test_a_device_case_recorded_under_its_old_frame_is_known_at_every_width(self):
        # Before the device run dropped its panel frames, the reporter recorded `s1/<case>`: the same case at any width
        # in the same typesetting family is that issue's, and not news.
        key = "device · all · all-cards · width · slight"
        body = f"<!-- vitro-parity-family: {key} -->\n<!-- vitro-parity-state: " + json.dumps(
            {"key": key, "cases": {"s1/m-tile-dev": {"width": 0.04}}}) + " -->"
        fx = Fixture(self.tmp.name, issues=[{"number": 1128, "title": "Vitro parity (device): text drawn slightly wider or narrower than HA's",
                                             "body": body, "comments": []}])
        rd = fx.device_report([device_card("m-tile-dev", width=0.04, at="w224"), device_card("m-tile-dev", width=0.04, at="w704")])
        _, md = fx.run(rd, "--apply")
        self.assertEqual(fx.calls("create"), [])
        self.assertEqual(fx.calls("comment"), [])
        self.assertIn("#1128 (marker)", md)

    def test_a_card_type_is_one_issue_and_its_older_per_check_issues_fold_into_it(self):
        # One issue per card type (2026-11-30): a tile's shape and ink differences file one issue, and the reporter's
        # older issues for one check of the tile close as its duplicates. Text weight or width alone stays typesetting.
        old = "device · native · tile · shape · clear"
        body = f"<!-- vitro-parity-family: {old} -->\n<!-- vitro-parity-state: " + json.dumps(
            {"key": old, "cases": {"s1/m-tile-dev": {"shape": 0.4}}}) + " -->"
        other = "device · native · glance · ink · slight"
        fx = Fixture(self.tmp.name, issues=[
            {"number": 1117, "title": "Vitro parity (device): Tile card draws a shape slightly unlike HA's", "body": body, "comments": [],
             "author": {"login": "app/glassworks-reports", "is_bot": True}},
            {"number": 1147, "title": "Vitro parity (device): Glance card draws slightly different shapes than HA (ink)",
             "body": f"<!-- vitro-parity-family: {other} -->", "comments": [], "author": {"login": "app/glassworks-reports", "is_bot": True}}])
        rd = fx.device_report([device_card("m-tile-dev", ssim=0.2, at="w150"), device_card("tile-a", ink=0.2, at="w498"),
                               device_card("tile-b", width=0.05)])
        fs, _ = R.load([rd], fx.corpus)
        self.assertEqual(sorted(f.key for f in R.families(fs, fx.corpus)), ["device · all · all-cards · width · slight", "device · native · tile"])
        _, md = fx.run(rd, "--apply")
        creates = fx.calls("create")
        self.assertEqual(len(creates), 2)
        tile = next(c for c in creates if "Tile card differs" in c["args"][c["args"].index("--title") + 1])
        self.assertIn("shape (SSIM) 1 ", tile["body"])
        self.assertIn("by width: w150 in 1, w498 in 1", tile["body"])
        closes = [c["args"] for c in fx.calls("close")]
        self.assertEqual(len(closes), 1)  # the tile's shape issue, not the glance's
        self.assertEqual(closes[0][2], "1117")
        # The fake numbers what it files from 9001 in order: the old issue points at the tile's.
        self.assertEqual(closes[0][closes[0].index("--duplicate-of") + 1], str(9001 + creates.index(tile)))
        [dup] = [c for c in fx.calls("comment") if c["args"][2] == "1117"]
        self.assertIn("Folded into #", dup["body"])
        self.assertIn("Closed as duplicates: #1117", md)

    def test_write_device_known_links_each_check_to_its_family_issue(self):
        fx = Fixture(self.tmp.name, device_known={"w320/m-tile-dev": {"ink": "", "text-missing": ""}, "w224/tile-a": {"ink": "#1001"},
                                                  "w320/glance-a": {"shape": ""}})
        rd = fx.device_report([device_card("m-tile-dev", ink=0.2, problems=["not in Vitro: “On”"]), device_card("tile-a", ink=0.2, at="w224"),
                               device_card("glance-a", ssim=0.2)])
        fx.run(rd, "--apply", "--write-device-known")
        [c] = fx.calls("create")  # the glance's card type; the tile's links to #1001 through tile-a's entry
        known = json.loads(read(fx.device_known))
        self.assertEqual(known["w320/m-tile-dev"], {"ink": "#1001", "text-missing": "#1001", "level": "scoped"})
        self.assertEqual(known["w224/tile-a"], {"ink": "#1001"})
        self.assertEqual(known["w320/glance-a"], {"shape": "#9001", "level": "scoped"})
        self.assertEqual(len(read(fx.device_known).splitlines()), 6)  # one line a card

    def test_at_most_max_new_issues_a_run(self):
        fx = Fixture(self.tmp.name)
        rd = fx.host_report([host("tile-a", bounds=4.5), host("glance-a", bounds=4.5), host("tile-far", bounds=30.0)])
        _, md = fx.run(rd, "--apply", "--max-new", "2")
        self.assertEqual(len(fx.calls("create")), 2)
        self.assertIn("| later |", md)


class OutputTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.fx = Fixture(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def test_dry_run_prints_and_only_reads(self):
        rd = self.fx.host_report([host(c, bounds=4.5) for c in ("tile-a", "tile-b", "tile-c")] + [host("glance-a", font=3.0)])
        code, md = self.fx.run(rd, "--max-cases", "2", "--run-url", "https://example.invalid/run/1")
        self.assertEqual(code, 0)
        self.assertTrue(md.startswith("## Vitro parity issues (dry run)"))
        self.assertIn("| file | `host · native · tile · bounds · slight` | 3 | Vitro parity: Tile card is a few px off HA's size or place |", md)
        self.assertIn("<!-- vitro-parity-family: host · native · tile · bounds · slight -->", md)
        self.assertIn("| and 1 more | |", md)
        self.assertIn("[this run](https://example.invalid/run/1)", md)
        self.assertIn("card bounds Δ4.5 px > 3", md)
        self.assertIn("Strips: `tile-a.png`, `tile-b.png`, `tile-c.png`", md)
        self.assertEqual([c["args"][:2] for c in self.fx.calls()], [["issue", "list"]] * 2)  # a dry run only reads

    def test_apply_files_with_labels_and_a_state(self):
        rd = self.fx.host_report([host("tile-a", bounds=4.5), host("tile-b", bounds=3.5)])
        code, md = self.fx.run(rd, "--apply")
        self.assertEqual(code, 0)
        [c] = self.fx.calls("create")
        a = c["args"]
        self.assertEqual(a[a.index("--title") + 1], "Vitro parity: Tile card is a few px off HA's size or place")
        self.assertEqual([a[i + 1] for i, x in enumerate(a) if x == "--label"], ["area: vitro", "bug"])
        self.assertNotIn("--attach", a)
        st = json.loads(R.STATE_RE.search(c["body"]).group(1))
        self.assertEqual(st, {"key": "host · native · tile · bounds · slight", "cases": {"s1/tile-a": {"bounds": 4.5}, "s1/tile-b": {"bounds": 3.5}}})
        self.assertIn("filed #9001", md)

    def test_without_a_strips_branch_the_strips_are_named_in_the_artifact(self):
        rd = self.fx.host_report([host("tile-a", bounds=4.5)])
        self.fx.run(rd, "--apply")
        [c] = self.fx.calls("create")
        self.assertIn("HA, Vitro and the diff: s1/tile-a: `tile-a.png` in the run's report artifact", c["body"])
        self.assertNotIn("](", c["body"].split("Parity cases")[1].split("Filed by")[0])

    def test_no_report(self):
        code, md = self.fx.run(os.path.join(self.tmp.name, "nothing"))
        self.assertEqual(code, 0)
        self.assertIn("No parity report", md)

    def test_apply_stops_when_the_issues_cant_be_read(self):
        rd = self.fx.host_report([host("tile-a", bounds=4.5)])
        os.unlink(os.path.join(self.fx.gh, "issues.json"))
        with open(os.path.join(self.fx.gh, "issues.json"), "w") as fh:
            fh.write("not json")
        code, _ = self.fx.run(rd, "--apply")
        self.assertEqual(code, 1)
        self.assertEqual(self.fx.calls("create"), [])


def git(cwd, *args):
    p = subprocess.run(["git", *args], cwd=cwd, capture_output=True, text=True,
                       env={**{k: v for k, v in os.environ.items() if not k.startswith("GIT_")},
                            "GIT_AUTHOR_NAME": "t", "GIT_AUTHOR_EMAIL": "t@example.invalid",
                            "GIT_COMMITTER_NAME": "t", "GIT_COMMITTER_EMAIL": "t@example.invalid"})
    if p.returncode:
        raise AssertionError(f"git {args}: {p.stderr}")
    return p.stdout.strip()


def strips_origin(d, branch=True):
    """A local bare repo standing in for GitHub: main, and the images-only branch with its README (as the
    maintainer made it), unless [branch] is False."""
    origin = os.path.join(d, "origin.git")
    os.makedirs(origin)
    git(origin, "init", "-q", "--bare")
    work = os.path.join(d, "seed")
    os.makedirs(work)
    git(work, "init", "-q")
    write(os.path.join(work, "README.md"), "code\n")
    git(work, "add", ".")
    git(work, "commit", "-q", "-m", "main")
    git(work, "push", "-q", origin, "HEAD:refs/heads/main")
    if branch:
        git(work, "checkout", "-q", "--orphan", "strips")
        write(os.path.join(work, "README.md"), "Images only.\n")
        git(work, "add", ".")
        git(work, "commit", "-q", "-m", "strips")
        git(work, "push", "-q", origin, "HEAD:refs/heads/parity-strips")
    return origin


def refs(origin):
    return dict(reversed(l.split()) for l in git(origin, "for-each-ref", "--format=%(objectname) %(refname)").splitlines())


class StripsBranchTest(unittest.TestCase):
    """--strips-branch: the strips go to the images-only branch in one commit and the issues embed them by a URL pinned
    to that commit. The branch is a local bare repo: no network."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.fx = Fixture(self.tmp.name)
        self.origin = strips_origin(self.tmp.name)
        self.before = refs(self.origin)

    def tearDown(self):
        self.tmp.cleanup()

    def run_strips(self, rd, *args):
        return self.fx.run(rd, "--strips-branch", "parity-strips", "--strips-remote", self.origin, "--run-id", "4630", *args)

    def test_the_issue_embeds_the_strips_by_a_url_pinned_to_the_commit(self):
        rd = self.fx.host_report([host("tile-a", bounds=4.5), host("tile-b", bounds=3.5), host("glance-a", font=3.0)])
        code, _ = self.run_strips(rd, "--apply")
        self.assertEqual(code, 0)
        tip = refs(self.origin)["refs/heads/parity-strips"]
        self.assertEqual(git(self.origin, "rev-parse", tip + "^"), self.before["refs/heads/parity-strips"])  # one commit, on the tip
        self.assertEqual(refs(self.origin)["refs/heads/main"], self.before["refs/heads/main"])
        self.assertEqual(sorted(git(self.origin, "ls-tree", "-r", "--name-only", tip).splitlines()),
                         ["4630/glance-a.png", "4630/tile-a.png", "4630/tile-b.png", "README.md"])
        bodies = {c["args"][c["args"].index("--title") + 1]: c["body"] for c in self.fx.calls("create")}
        tile = next(b for t, b in bodies.items() if "Tile" in t)
        self.assertIn(f"![HA, Vitro and the diff: s1/tile-b](https://raw.githubusercontent.com/example/repo/{tip}/4630/tile-b.png)", tile)
        self.assertIn(f"](https://raw.githubusercontent.com/example/repo/{tip}/4630/tile-a.png)", tile)
        self.assertNotIn("report artifact", tile)
        self.assertNotIn(self.tmp.name, "".join(bodies.values()))  # no local path reaches an issue

    def test_only_the_strips_the_issues_show_are_pushed(self):
        rd = self.fx.host_report([host(c, bounds=4.5) for c in ("tile-a", "tile-b", "tile-c")])
        self.run_strips(rd, "--apply", "--strips", "1")
        tip = refs(self.origin)["refs/heads/parity-strips"]
        self.assertEqual(git(self.origin, "ls-tree", "-r", "--name-only", tip, "4630"), "4630/tile-a.png")

    def test_a_comment_embeds_its_strips_too(self):
        fx = Fixture(os.path.join(self.tmp.name, "c"), {"s1/tile-b": entry("#1001", bounds=4.5)})
        rd = fx.host_report([host("tile-a", bounds=4.5), host("tile-b", bounds=4.5, status="open")])
        fx.run(rd, "--apply", "--strips-branch", "parity-strips", "--strips-remote", self.origin, "--run-id", "4630")
        [k] = fx.calls("comment")
        tip = refs(self.origin)["refs/heads/parity-strips"]
        self.assertIn(f"](https://raw.githubusercontent.com/example/repo/{tip}/4630/tile-a.png)", k["body"])

    def test_a_dry_run_pushes_nothing(self):
        rd = self.fx.host_report([host("tile-a", bounds=4.5)])
        code, md = self.run_strips(rd)
        self.assertEqual(code, 0)
        self.assertIn("(dry run)", md)
        self.assertEqual(refs(self.origin), self.before)
        self.assertEqual(self.fx.calls("create"), [])

    def test_a_missing_branch_is_never_created_and_the_issue_still_files(self):
        os.makedirs(os.path.join(self.tmp.name, "nobranch"))
        origin = strips_origin(os.path.join(self.tmp.name, "nobranch"), branch=False)
        before = refs(origin)
        rd = self.fx.host_report([host("tile-a", bounds=4.5)])
        code, _ = self.fx.run(rd, "--apply", "--strips-branch", "parity-strips", "--strips-remote", origin, "--run-id", "4630")
        self.assertEqual(code, 0)
        self.assertEqual(refs(origin), before)
        [c] = self.fx.calls("create")
        self.assertIn("`tile-a.png` in the run's report artifact", c["body"])
        self.assertNotIn("raw.githubusercontent.com", c["body"])

    def test_a_refused_push_files_with_the_artifact_names(self):
        hook = os.path.join(self.origin, "hooks", "pre-receive")
        write(hook, "#!/bin/sh\necho 'protected branch' >&2\nexit 1\n")
        os.chmod(hook, 0o755)
        rd = self.fx.host_report([host("tile-a", bounds=4.5)])
        code, _ = self.run_strips(rd, "--apply")
        self.assertEqual(code, 0)
        self.assertEqual(refs(self.origin), self.before)
        [c] = self.fx.calls("create")
        self.assertIn("`tile-a.png` in the run's report artifact", c["body"])

    def test_a_push_that_loses_a_race_rebuilds_on_the_new_tip(self):
        # Another run pushes between this run's fetch and its push: the push is refused as not a fast-forward, and the
        # store fetches the new tip and pushes the same files on top of it, keeping the other run's.
        other = os.path.join(self.tmp.name, "other")
        git(self.tmp.name, "clone", "-q", "-b", "parity-strips", self.origin, other)
        os.makedirs(os.path.join(other, "4629"))
        write(os.path.join(other, "4629", "x.png"), b"png")
        git(other, "add", ".")
        git(other, "commit", "-q", "-m", "other run")
        wrapper = os.path.join(self.tmp.name, "git-race")
        write(wrapper, f"""#!/bin/sh
if [ "$1" = push ] && [ ! -e {other}/.raced ]; then
  touch {other}/.raced
  git -C {other} push -q origin HEAD:refs/heads/parity-strips
fi
echo "$@" >> {self.tmp.name}/git-args
exec git "$@"
""")
        os.chmod(wrapper, 0o755)
        img = os.path.join(self.tmp.name, "a.png")
        write(img, b"png")
        log = []
        store = R.StripStore(self.origin, "parity-strips", "4630", "https://raw.githubusercontent.com/example/repo",
                             token="t0ken-not-real", git=wrapper, log=log.append)
        urls = store.publish([img])
        tip = refs(self.origin)["refs/heads/parity-strips"]
        self.assertEqual(urls, {img: f"https://raw.githubusercontent.com/example/repo/{tip}/4630/a.png"})
        self.assertEqual(sorted(git(self.origin, "ls-tree", "-r", "--name-only", tip).splitlines()),
                         ["4629/x.png", "4630/a.png", "README.md"])
        self.assertTrue(any("moved under this push" in m for m in log), log)
        self.assertNotIn("t0ken-not-real", read(os.path.join(self.tmp.name, "git-args")))  # never in an argument
        self.assertNotIn("t0ken-not-real", "\n".join(log))

    def test_big_strips_stay_in_the_artifact_and_names_never_collide(self):
        big, small = os.path.join(self.tmp.name, "big.png"), os.path.join(self.tmp.name, "small.png")
        write(big, b"x" * (R.STRIP_MAX_BYTES + 1))
        write(small, b"png")
        log = []
        store = R.StripStore(self.origin, "parity-strips", "1", "https://raw.example.invalid", log=log.append)
        self.assertEqual(store.pick([big, small, small, None]), [small])
        self.assertEqual(R.StripStore.names(["h/s1/img/a.png", "d/s1/img/a.png", "b.png"]),
                         {"h/s1/img/a.png": "a.png", "d/s1/img/a.png": "a-2.png", "b.png": "b.png"})

    def test_github_without_a_token_pushes_nothing(self):
        os.environ.pop("STRIPS_TOKEN", None)
        log = []
        a = argparse.Namespace(strips_branch="parity-strips", run_id="1", strips_remote=None, repo="example/repo")
        self.assertIsNone(R.strip_store(a, log.append))
        self.assertIn("no STRIPS_TOKEN", log[0])
        self.assertIsNone(R.strip_store(argparse.Namespace(strips_branch=None), log.append))


RUN = "https://github.com/example/repo/actions/runs/{}"
TILE_SHAPE = "device · native · tile"  # a card type's family (one issue per card type on the device)


def reporter_issue(number, key, cases, run=100, state="OPEN", reason="", bot=True, comments=()):
    """An issue as the reporter files it: by a bot, its body opening with the family's marker and ending with its state."""
    st = json.dumps({"key": key, "cases": {c: {"shape": 0.4} for c in cases}}, ensure_ascii=False, separators=(",", ":"))
    body = (f"<!-- vitro-parity-family: {key} -->\nFound by the device parity run, in [this run]({RUN.format(run)}).\n\n"
            + "".join(f"| `{c}` | |\n" for c in cases) + f"\n<!-- vitro-parity-state: {st} -->\n")
    return {"number": number, "title": "Vitro parity (device): Tile card draws a shape clearly unlike HA's", "body": body,
            "comments": list(comments), "state": state, "stateReason": reason,
            "author": {"login": "app/glassworks-reports" if bot else "someone", "is_bot": bot}}


class CloseTest(unittest.TestCase):
    """Closing what a complete run shows fixed, reopening what fails again, and never anyone else's issue."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()

    def tearDown(self):
        self.tmp.cleanup()

    def fixture(self, issues, open_json=None, device_known=None):
        self.fx = Fixture(self.tmp.name, open_json, issues, device_known)
        return self.fx

    def shards(self, by_shard, n=None, failures=None, name="run", errors=(), partial=None):
        """The device run as CI's artifacts hold it: vitro-parity-<i>/ with the shard's manifest (build/…) and report
        (engines/…), every card keyed by its width. [by_shard]: shard -> {case: 'match' or a device_card(...)}; a shard
        not in it is missing."""
        n = n or len(by_shard)
        root = os.path.join(self.fx.d, name)
        for i, cases in by_shard.items():
            art = os.path.join(root, f"vitro-parity-{i}")
            man = os.path.join(art, "build", "vitro-parity-device")
            rd = os.path.join(art, "engines", "engine-vitro", "build", "reports", "vitro-parity-device")
            os.makedirs(man)
            os.makedirs(os.path.join(rd, "img", "w320"))
            write(os.path.join(man, f"run-{i}-of-{n}.json"), json.dumps(
                {"canvas": {}, "widths": [320], "shard": f"{i}/{n}", "skipped": {}, "frontend": {}, "screenMs": {"b000": 1},
                 "failures": (failures or {}).get(i, {}), **({"partial": partial} if partial else {})}))
            results, cards = [], []
            for case, c in cases.items():
                if c == "match":
                    c = device_card(case, status="match")
                status = "error" if case in errors else c.pop("status", "regression")
                write(os.path.join(rd, "img", "w320", case + ".png"), b"png")
                results.append({"width": c["width"], "case": case, "status": status, "reasons": [], "image": f"img/w320/{case}.png"})
                cards.append(c)
            write(os.path.join(rd, "report.json"), json.dumps({"source": "device", "results": results, "cards": cards, "skipped": {}}))
        return root

    def run_(self, rd, *args, run_id=200):
        return self.fx.run(rd, "--run-url", RUN.format(run_id), *args)

    def closed(self):
        return [c["args"][2] for c in self.fx.calls("close")]

    def test_a_complete_run_where_every_recorded_case_matches_closes_it(self):
        self.fixture([reporter_issue(1300, TILE_SHAPE, ["w320/tile-a", "w320/tile-b"])])
        rd = self.shards({0: {"tile-a": "match"}, 1: {"tile-b": "match", "glance-a": "match"}})
        _, md = self.run_(rd, "--apply")
        self.assertEqual(self.closed(), ["1300"])
        [close] = self.fx.calls("close")
        self.assertIn("--reason", close["args"])
        self.assertEqual(close["args"][close["args"].index("--reason") + 1], "completed")
        [c] = self.fx.calls("comment")
        self.assertEqual(c["args"][2], "1300")
        self.assertIn(f"All 2 case(s) this family records pass in [this run]({RUN.format(200)})", c["body"])
        self.assertIn("A later run reopens this if one fails again.", c["body"])
        self.assertIn("- `w320/tile-a`", c["body"])
        self.assertIn("<!-- vitro-parity-closed:", c["body"])
        self.assertIn("| #1300 | every recorded case matches in a complete device run |", md)
        # The comment comes before the close, so the issue says why it closed.
        calls = [x["args"][:2] for x in self.fx.calls() if x["args"][:2] != ["issue", "list"]]
        self.assertEqual(calls, [["issue", "comment"], ["issue", "close"]])

    def test_an_issue_closes_on_matching_cases_whether_or_not_device_known_still_lists_them(self):
        # A fix that drops its cases' device-known.json entries, and one that leaves them stale (the run reports them):
        # either way the issue closes once every case it records matches in a complete run. A stale entry never holds an
        # issue open, and an entry that's gone is never what closes one.
        for known in ({}, {"w320/tile-a": {"shape": "#1300"}, "w320/tile-b": {"shape": ""}}):
            with self.subTest(known=known), tempfile.TemporaryDirectory() as d:
                self.fx = Fixture(d, None, [reporter_issue(1300, TILE_SHAPE, ["w320/tile-a", "w320/tile-b"])], device_known=known)
                rd = self.shards({0: {"tile-a": "match"}, 1: {"tile-b": "match"}})
                self.run_(rd, "--apply")
                self.assertEqual(self.closed(), ["1300"])

    def test_a_case_still_failing_keeps_its_issue_open_after_its_entry_lost_a_stale_check(self):
        # A prune drops only the checks a card passes clearly: the card still differs, so its issue stays open.
        with tempfile.TemporaryDirectory() as d:
            self.fx = Fixture(d, None, [reporter_issue(1300, TILE_SHAPE, ["w320/tile-a"])], device_known={"w320/tile-a": {"shape": "#1300"}})
            rd = self.shards({0: {"tile-a": device_card("tile-a", ssim=-0.1, status="open")}})
            self.run_(rd, "--apply")
            self.assertEqual(self.closed(), [])

    def test_an_issue_held_open_by_a_case_that_isnt_a_match_says_which_and_why(self):
        # An unsettled or borderline case is never a match, so its issue stays open; the dry run names the case and its
        # status, so that doesn't read as an issue nobody checked.
        self.fixture([reporter_issue(1300, TILE_SHAPE, ["w320/tile-a", "w320/tile-b", "w320/glance-a"])])
        rd = self.shards({0: {"tile-a": "match", "tile-b": device_card("tile-b", status="unsettled"),
                              "glance-a": device_card("glance-a", status="borderline")}})
        _, md = self.run_(rd, "--apply")
        self.assertEqual(self.closed(), [])
        self.assertIn("> #1300 stays open: 1 ", md)
        self.assertIn("1 still over a gate, by less than a clear margin (`w320/glance-a`)", md)
        self.assertIn("1 unsettled, not judged (`w320/tile-b`)", md)

    def test_a_card_accepted_one_pixel_off_files_nothing_and_closes_nothing(self):
        # PixelShift.kt: accepted on the device, but not a match, so an issue that records it stays open.
        self.fixture([reporter_issue(1300, TILE_SHAPE, ["w320/tile-a", "w320/tile-b"])])
        rd = self.shards({0: {"tile-a": "match", "tile-b": device_card("tile-b", ssim=0.3, status="shifted"),
                              "glance-a": device_card("glance-a", ssim=0.3, status="shifted")}})
        _, md = self.run_(rd, "--apply")
        self.assertEqual(self.closed(), [])
        self.assertEqual(self.fx.calls("create"), [])
        self.assertIn("1 one device px from HA's place (accepted) (`w320/tile-b`)", md)

    def test_a_case_missing_from_the_run_is_named_too(self):
        self.fixture([reporter_issue(1300, TILE_SHAPE, ["w320/tile-a", "w320/gone"])])
        rd = self.shards({0: {"tile-a": "match"}})
        _, md = self.run_(rd, "--apply")
        self.assertEqual(self.closed(), [])
        self.assertIn("> #1300 stays open: 1 not in the run (`w320/gone`).", md)

    def test_a_host_issue_open_json_still_points_at_says_so(self):
        issue = {"number": 1050, "title": "Vitro parity: alert card with vertical: true", "body": "x", "comments": [], "state": "OPEN",
                 "author": {"login": "someone", "is_bot": False}}
        self.fixture([issue], open_json={"s1/s-alert-vertical-true": entry("#1050"), "s1/s-alert-other": entry("#1050")})
        rd = self.shards({0: {"tile-a": "match"}})
        with mock.patch.object(R, "open_json_history", return_value=({1050}, None)):
            _, md = self.run_(rd, "--apply")
        self.assertEqual(self.closed(), [])
        self.assertIn("> #1050 stays open: open.json still lists `s1/s-alert-other`, `s1/s-alert-vertical-true` "
                      "(the host harness, which this run doesn't include).", md)

    def test_a_missing_shard_closes_nothing(self):
        self.fixture([reporter_issue(1300, TILE_SHAPE, ["w320/tile-a"])])
        rd = self.shards({0: {"tile-a": "match"}}, n=2)  # shard 1 of 2 never uploaded
        _, md = self.run_(rd, "--apply")
        self.assertEqual(self.closed(), [])
        self.assertIn("the device run on device isn't complete: 1 of 2 shards: shard 1 missing", md)

    def test_a_shard_cut_short_or_a_report_without_its_manifest_closes_nothing(self):
        self.fixture([reporter_issue(1300, TILE_SHAPE, ["w320/tile-a"])])
        rd = self.shards({0: {"tile-a": "match"}, 1: {"tile-b": "match"}},
                         failures={1: {"glance-a": {"why": "the emulator was lost (gone)", "batch": "s1-b001"}}})
        _, md = self.run_(rd, "--apply")
        self.assertEqual(self.closed(), [])
        self.assertIn("shard 1 of 2: 1 card(s) failed on the device", md)
        # A card one shard couldn't compare: the report is partial.
        self.tmp.cleanup(); self.tmp = tempfile.TemporaryDirectory()
        self.fixture([reporter_issue(1300, TILE_SHAPE, ["w320/tile-a"])])
        rd = self.shards({0: {"tile-a": "match"}, 1: {"tile-b": "match"}}, errors=("tile-b",))
        _, md = self.run_(rd, "--apply")
        self.assertEqual(self.closed(), [])
        self.assertIn("1 card(s) couldn't be compared (tile-b)", md)
        # The report alone (a PR's shard dry run reads only engines/…): no manifest, nothing closes.
        _, md = self.run_(os.path.join(rd, "vitro-parity-0", "engines"), "--apply")
        self.assertEqual(self.closed(), [])
        self.assertIn("no shard manifest", md)

    def test_a_run_of_selected_cases_closes_nothing(self):
        # A pull request's run (affected.py's selection): every shard there and every recorded case a match, but only
        # part of the corpus drawn.
        self.fixture([reporter_issue(1300, TILE_SHAPE, ["w320/tile-a"])])
        rd = self.shards({0: {"tile-a": "match"}}, partial={"cases": 7, "corpus": 2004})
        _, md = self.run_(rd, "--apply")
        self.assertEqual(self.closed(), [])
        self.assertIn("a run of selected cases (7 of the corpus's 2004), not the whole corpus", md)

    def test_a_case_recorded_at_a_dropped_panel_frame_closes_when_it_matches_at_every_width_it_ran(self):
        # Issues filed before the run drew every card at a spread of widths record `s1/<case>`: that is the case at
        # each width the run drew it at now. 1300's case matches at both its widths; 1301's still differs at one;
        # 1302's case isn't drawn at all.
        self.fixture([reporter_issue(1300, TILE_SHAPE, ["s1/tile-a"]),
                      reporter_issue(1301, "device · native · glance · shape · far", ["s1/glance-a"]),
                      reporter_issue(1302, "device · native · gauge · shape · far", ["s1/gauge-a"])])
        rd = self.shards({0: {"tile-a": "match", "glance-a": device_card("glance-a", status="match", at="w150")},
                          1: {"tile-a": device_card("tile-a", status="match", at="w150"),
                              "glance-a": dict(device_card("glance-a", ssim=0.95), status="open")}})
        self.run_(rd, "--apply")
        self.assertEqual(self.closed(), ["1300"])
        [c] = self.fx.calls("comment")
        self.assertIn("- `w150/tile-a`", c["body"])
        self.assertIn("- `w320/tile-a`", c["body"])

    def test_a_case_that_did_not_run_or_still_differs_keeps_it_open(self):
        self.fixture([reporter_issue(1300, TILE_SHAPE, ["w320/tile-a", "w320/tile-c"]),
                      reporter_issue(1301, "device · native · glance", ["w320/glance-a"])])
        # tile-c isn't in the run at all; glance-a is "open" (open.json lists it, and it still differs).
        rd = self.shards({0: {"tile-a": "match"}, 1: {"glance-a": dict(device_card("glance-a", ssim=0.95), status="open")}})
        self.run_(rd, "--apply")
        self.assertEqual(self.closed(), [])

    def test_a_family_that_still_fails_or_open_json_points_at_stays_open(self):
        # 1300's family fails in this run (a new case: a comment), 1301 is what open.json links its case to.
        self.fixture([reporter_issue(1300, TILE_SHAPE, ["w320/tile-a"]),
                      reporter_issue(1301, "device · native · glance", ["w320/glance-a"])],
                     {"w320/glance-a": entry("#1301")})
        rd = self.shards({0: {"tile-a": "match", "tile-b": device_card("tile-b", ssim=-0.1)}, 1: {"glance-a": "match"}})
        self.run_(rd, "--apply")
        self.assertEqual(self.closed(), [])
        self.assertEqual([c["args"][2] for c in self.fx.calls("comment")], ["1300"])

    def test_more_than_the_cap_closes_none(self):
        keys = [f"device · native · tile · shape · {b}" for b in ("slight", "clear", "far")]
        self.fixture([reporter_issue(1300 + k, key, [c]) for k, (key, c) in enumerate(zip(keys, ["w320/tile-a", "w320/tile-b", "w320/tile-c"]))])
        rd = self.shards({0: {"tile-a": "match", "tile-b": "match"}, 1: {"tile-c": "match"}})
        _, md = self.run_(rd, "--apply", "--max-close", "2")
        self.assertEqual(self.closed(), [])
        self.assertEqual(self.fx.calls("comment"), [])
        self.assertIn("3 issues would close, more than 2 a run: none closes.", md)
        self.assertIn("3 issue(s) would close (over the cap: none does)", md)
        _, md = self.run_(rd, "--apply", "--max-close", "3")
        self.assertEqual(sorted(self.closed()), ["1300", "1301", "1302"])

    def test_others_issues_are_never_closed(self):
        hand = reporter_issue(1300, TILE_SHAPE, ["w320/tile-a"], bot=False)           # a person wrote it
        quoted = reporter_issue(1301, TILE_SHAPE, ["w320/tile-a"])
        quoted["body"] = "Seen in CI.\n\n" + quoted["body"]                       # a bot, but not the reporter's body
        commented = {"number": 1302, "title": "Vitro parity (device): tiles", "body": "By hand: `tile-a`.",
                     "comments": [{"body": reporter_issue(0, TILE_SHAPE, ["w320/tile-a"])["body"]}], "author": {"login": "app/x", "is_bot": True}}
        self.fixture([hand, quoted, commented])
        rd = self.shards({0: {"tile-a": "match"}, 1: {"tile-b": "match"}})
        self.run_(rd, "--apply")
        self.assertEqual(self.closed(), [])

    def test_the_reporters_text_a_person_filed_stays_open_and_the_run_says_why(self):
        # #1412 and #1413: the reporter's own text, filed under a person's account (run by hand with --apply). The run
        # never closes it, but says so, and what its cases show, instead of leaving it out of the notes altogether.
        GLANCE = "device · native · glance · shape · clear"
        self.fixture([reporter_issue(1300, TILE_SHAPE, ["w320/tile-a"], bot=False),
                      reporter_issue(1301, GLANCE, ["w320/glance-a"], bot=False)])
        rd = self.shards({0: {"tile-a": "match"}, 1: {"glance-a": device_card("glance-a", status="unsettled")}})
        _, md = self.run_(rd, "--apply")
        self.assertEqual(self.closed(), [])
        self.assertIn("#1300 isn't closed by the reporter: a person's account filed it, and the reporter closes only what "
                      "it filed itself. Every case it records matches (`w320/tile-a`): close it by hand.", md)
        self.assertIn("#1301 isn't closed by the reporter: a person's account filed it, and the reporter closes only what "
                      "it filed itself. It would stay open anyway: 1 unsettled, not judged (`w320/glance-a`).", md)
        # An incomplete run says nothing of it.
        self.tmp.cleanup(); self.tmp = tempfile.TemporaryDirectory()
        self.fixture([reporter_issue(1300, TILE_SHAPE, ["w320/tile-a"], bot=False)])
        _, md = self.run_(self.shards({0: {"tile-a": "match"}}, n=2), "--apply")
        self.assertNotIn("#1300", md)

    def test_an_older_run_neither_closes_nor_reopens_what_a_newer_one_wrote(self):
        self.fixture([reporter_issue(1300, TILE_SHAPE, ["w320/tile-a"], run=300)])
        rd = self.shards({0: {"tile-a": "match"}, 1: {"tile-b": "match"}})
        _, md = self.run_(rd, "--apply", run_id=200)
        self.assertEqual(self.closed(), [])
        self.assertIn("left open: the reporter wrote on it from a newer run", md)
        self.tmp.cleanup(); self.tmp = tempfile.TemporaryDirectory()
        self.fixture([reporter_issue(1300, TILE_SHAPE, ["w320/tile-a"], run=300, state="CLOSED", reason="COMPLETED")])
        rd = self.shards({0: {"tile-a": device_card("tile-a", ssim=-0.1)}, 1: {"tile-b": "match"}})
        _, md = self.run_(rd, "--apply", run_id=200)
        self.assertEqual(self.fx.calls("reopen"), [])
        self.assertEqual(self.fx.calls("create"), [])
        self.assertIn("closed by a newer run", md)

    def test_a_closed_family_that_fails_again_is_reopened_not_filed_twice(self):
        self.fixture([reporter_issue(1300, TILE_SHAPE, ["w320/tile-a"], state="CLOSED", reason="COMPLETED")])
        rd = self.shards({0: {"tile-a": device_card("tile-a", ssim=-0.1)}, 1: {"tile-b": "match"}})
        _, md = self.run_(rd, "--apply")
        self.assertEqual(self.fx.calls("create"), [])
        self.assertEqual([c["args"][2] for c in self.fx.calls("reopen")], ["1300"])
        [c] = self.fx.calls("comment")
        self.assertEqual(c["args"][2], "1300")
        self.assertIn(f"family `{TILE_SHAPE}` fails again in [this run]({RUN.format(200)}), 1 case(s)", c["body"])
        self.assertIn(f"<!-- vitro-parity-family: {TILE_SHAPE} -->", c["body"])
        self.assertIn("| reopen | `device · native · tile` | 1 | #1300 (marker): closed, fails again |", md)
        calls = [x["args"][:2] for x in self.fx.calls() if x["args"][:2] != ["issue", "list"]]
        self.assertEqual(calls, [["issue", "reopen"], ["issue", "comment"]])
        # The closed issue is read with --state all; open issues only from the label.
        lists = [x["args"] for x in self.fx.calls("list")]
        self.assertEqual(sorted(a[a.index("--state") + 1] for a in lists), ["all", "open"])

    def test_an_open_duplicate_wins_over_the_closed_issue(self):
        self.fixture([reporter_issue(1300, TILE_SHAPE, ["w320/tile-a"], state="CLOSED", reason="COMPLETED"),
                      reporter_issue(1310, TILE_SHAPE, ["w320/tile-a"])])
        rd = self.shards({0: {"tile-a": device_card("tile-a", ssim=-0.1)}, 1: {"tile-b": "match"}})
        _, md = self.run_(rd, "--apply")
        self.assertEqual(self.fx.calls("reopen"), [])
        self.assertEqual([c["args"][2] for c in self.fx.calls("comment")], ["1310"])

    def test_closed_as_not_planned_stays_closed_and_is_not_filed_again(self):
        self.fixture([reporter_issue(1300, TILE_SHAPE, ["w320/tile-a"], state="CLOSED", reason="NOT_PLANNED")])
        rd = self.shards({0: {"tile-a": device_card("tile-a", ssim=-0.1)}, 1: {"tile-b": "match"}})
        _, md = self.run_(rd, "--apply")
        self.assertEqual(self.fx.calls("reopen") + self.fx.calls("create") + self.fx.calls("comment"), [])
        self.assertIn("#1300 (closed as not planned)", md)

    def test_a_closed_hand_filed_issue_is_ignored(self):
        hand = {"number": 1300, "title": "Vitro parity (device): tiles", "body": "Device parity run: `tile-a`.", "comments": [],
                "state": "CLOSED", "stateReason": "COMPLETED", "author": {"login": "someone", "is_bot": False}}
        self.fixture([hand])
        rd = self.shards({0: {"tile-a": device_card("tile-a", ssim=-0.1)}, 1: {"tile-b": "match"}})
        _, md = self.run_(rd, "--apply")
        self.assertEqual(self.fx.calls("reopen"), [])
        self.assertEqual(len(self.fx.calls("create")), 1)  # a mention on a closed issue links nothing

    def test_the_dry_run_prints_what_it_would_close_and_reopen(self):
        self.fixture([reporter_issue(1300, TILE_SHAPE, ["w320/tile-a"]),
                      reporter_issue(1301, "device · native · glance", ["w320/glance-a"], state="CLOSED", reason="COMPLETED")])
        rd = self.shards({0: {"tile-a": "match"}, 1: {"glance-a": device_card("glance-a", ssim=-0.1)}})
        _, md = self.run_(rd)
        self.assertIn("### Closing and reopening", md)
        self.assertIn("1 issue(s) would close:", md)
        self.assertIn("| #1300 | every recorded case matches in a complete device run | `w320/tile-a` |", md)
        self.assertIn("1 issue(s) to reopen: #1301 (`device · native · glance`, 1 case(s)).", md)
        self.assertIn("1 to reopen", md)
        self.assertEqual([c["args"][:2] for c in self.fx.calls()], [["issue", "list"]] * 2)  # it only reads

    def git(self, *args):
        subprocess.run(["git", "-C", self.fx.corpus, "-c", "user.name=t", "-c", "user.email=t@example.invalid", *args],
                       check=True, capture_output=True)

    def test_a_host_issue_open_json_no_longer_points_at_closes(self):
        hand = lambda n, title="Vitro parity: tile rows": {"number": n, "title": title, "body": "By hand.", "comments": [],
                                                           "author": {"login": "someone", "is_bot": False}}
        self.fixture([hand(1400), hand(1401), hand(1402, "Vitro: something else"), hand(1403), hand(1404)],
                     {"w320/tile-a": entry("#1400"), "w320/tile-b": entry("#1401"), "w320/tile-c": entry("#1402"),
                      "w320/glance-a": entry("#1403")})
        write(os.path.join(self.fx.corpus, "baseline.json"), json.dumps({"w320/glance-a": {"reason": "drift, see #1403"}}))
        self.git("init", "-q")
        self.git("add", "-A")
        self.git("commit", "-qm", "open")
        # The fixes drop 1400's, 1402's and 1403's entries (1403's drift is in baseline.json); 1401's stays.
        write(self.fx.open_json, json.dumps({"_comment": "x", "w320/tile-b": entry("#1401")}, indent=1) + "\n")
        self.git("commit", "-qam", "fixed")
        rd = self.fx.host_report([host("tile-a", status="match")])
        _, md = self.run_(rd, "--apply")
        self.assertEqual(self.closed(), ["1400"])  # 1401 still pointed at, 1402 isn't a parity issue, 1403 in baseline, 1404 never pointed at
        [c] = self.fx.calls("comment")
        self.assertIn("No entry in `engines/engine-vitro/src/test/parity/open.json` points at this issue any more", c["body"])
        self.assertIn(f"as of [this run]({RUN.format(200)}); closing", c["body"])
        self.assertIn("| #1400 | open.json no longer points at it |", md)

    def test_an_issue_labeled_keep_open_is_never_closed(self):
        # parity-keep-open: a maintainer keeps it open by hand (the device run doesn't draw it yet). Neither a device
        # issue whose cases all match, nor a host issue open.json no longer points at, closes.
        kept = reporter_issue(1300, TILE_SHAPE, ["w320/tile-a"])
        kept["labels"] = ["area: vitro", "parity-keep-open"]
        hand = lambda n, labels: {"number": n, "title": "Vitro parity: More Info", "body": "By hand.", "comments": [],
                                  "author": {"login": "someone", "is_bot": False}, "labels": labels}
        self.fixture([kept, reporter_issue(1301, "device · native · glance", ["w320/glance-a"]),
                      hand(1400, ["area: vitro", "parity-keep-open"]), hand(1401, ["area: vitro"])],
                     {"w320/tile-b": entry("#1400"), "w320/tile-c": entry("#1401")})
        self.git("init", "-q")
        self.git("add", "-A")
        self.git("commit", "-qm", "open")
        write(self.fx.open_json, json.dumps({"_comment": "x"}, indent=1) + "\n")
        self.git("commit", "-qam", "dropped")
        rd = self.shards({0: {"tile-a": "match"}, 1: {"glance-a": "match"}})
        _, md = self.run_(rd)
        self.assertIn("2 issue(s) left open: labeled parity-keep-open: #1300, #1400.", md)
        self.assertIn("| #1301 |", md)
        self.assertNotIn("| #1300 |", md)
        _, md = self.run_(rd, "--apply")
        self.assertEqual(sorted(self.closed()), ["1301", "1401"])

    def test_a_keep_open_issue_is_not_closed_as_a_duplicate(self):
        old = "device · native · tile · shape · clear"
        body = f"<!-- vitro-parity-family: {old} -->\n<!-- vitro-parity-state: " + json.dumps(
            {"key": old, "cases": {"s1/m-tile-dev": {"shape": 0.4}}}) + " -->"
        self.fixture([{"number": 1117, "title": "Vitro parity (device): Tile card draws a shape clearly unlike HA's", "body": body,
                       "comments": [], "author": {"login": "app/glassworks-reports", "is_bot": True},
                       "labels": ["area: vitro", "parity-keep-open"]}])
        rd = self.fx.device_report([device_card("tile-a", ssim=0.2, at="w150")])
        _, md = self.fx.run(rd)
        self.assertIn("1 duplicate(s) left open: labeled parity-keep-open: #1117.", md)
        self.assertNotIn("as duplicates: #1117", md)
        self.fx.run(rd, "--apply")
        self.assertEqual(self.fx.calls("close"), [])
        self.assertEqual([c for c in self.fx.calls("comment") if c["args"][2] == "1117"], [])

    def test_host_issues_need_open_json_and_its_history(self):
        hand = {"number": 1400, "title": "Vitro parity: tile rows", "body": "By hand.", "comments": []}
        self.fixture([hand])
        rd = self.fx.host_report([host("tile-a", status="match")])
        _, md = self.run_(rd, "--apply")  # the fixture's corpus isn't a git checkout
        self.assertEqual(self.closed(), [])
        self.assertIn("open.json's history isn't in this checkout (not a git checkout), so no host issue closes.", md)
        write(self.fx.open_json, "{ broken")
        _, md = self.run_(rd, "--apply")
        self.assertIn("open.json can't be read, so no host issue closes.", md)


    def held(self, state="OPEN", reason=""):
        """#1300, the reporter's issue for a transition family with two cases, and #1500, the hand-filed keep-open
        issue device-known.json moved one of them to (the reference draws it wrong); that one still fails."""
        key = "device · native · transition:added-to-removed"
        hand = {"number": 1500, "title": "Vitro parity: cases where the reference draws wrong",
                "body": "Found by the device parity run: `t-tile-added-to-removed`.", "comments": [],
                "author": {"login": "someone", "is_bot": False}, "labels": ["area: vitro", "parity-keep-open"]}
        self.fixture([reporter_issue(1300, key, ["w320/t-tile-added-to-removed", "w320/t-glance-added-to-removed"],
                                     state=state, reason=reason), hand],
                     device_known={"w320/t-tile-added-to-removed": {"shape": "#1500"}})
        return self.shards({0: {"t-tile-added-to-removed": device_card("t-tile-added-to-removed", ssim=-0.1)},
                            1: {"t-glance-added-to-removed": "match"}})

    def test_a_case_moved_to_a_holding_issue_goes_there_and_lets_its_old_issue_close(self):
        rd = self.held()
        _, md = self.run_(rd, "--apply")
        self.assertIn("#1500 (open.json)", md)  # ahead of #1300's marker for the transition
        self.assertEqual(self.fx.calls("create"), [])
        self.assertEqual([c["args"][2] for c in self.fx.calls("comment")], ["1300"])  # only the closing comment
        self.assertEqual(self.closed(), ["1300"])  # its other case matches; the moved one is #1500's

    def test_a_case_moved_to_a_holding_issue_does_not_reopen_its_old_issue(self):
        rd = self.held(state="CLOSED", reason="COMPLETED")
        _, md = self.run_(rd, "--apply")
        self.assertEqual(self.fx.calls("reopen") + self.fx.calls("create") + self.fx.calls("close"), [])
        self.assertIn("#1500 (open.json)", md)

    def test_a_link_to_an_issue_without_keep_open_stays_in_its_family(self):
        # Only a keep-open, hand-filed issue holds a case apart: a plain one doesn't take it from the family's marker.
        rd = self.held()
        issues = json.loads(read(os.path.join(self.fx.gh, "issues.json")))
        issues[1]["labels"] = ["area: vitro"]
        write(os.path.join(self.fx.gh, "issues.json"), json.dumps(issues))
        _, md = self.run_(rd, "--apply")
        self.assertIn("#1300 (marker)", md)
        self.assertEqual(self.closed(), [])


class SplitTest(unittest.TestCase):
    def test_a_catch_all_keeps_its_largest_family_and_the_rest_move(self):
        with tempfile.TemporaryDirectory() as d:
            opened = {"s1/s-mushroom-light-x": entry("#1077", bounds=4.5), "s1/s-mushroom-fan-y": entry("#1077", bounds=4.5),
                      "s1/s-mushroom-fan-z": entry("#1077", missing=1), "s1/tile-a": entry("#1001", bounds=4.5)}
            fx = Fixture(d, opened)
            before = read(fx.open_json)
            rd = fx.host_report([host("s-mushroom-light-x", bounds=4.5, status="open"), host("s-mushroom-fan-y", bounds=4.5, status="open"),
                                 host("s-mushroom-fan-z", missing=["3 hours ago"], status="open"), host("tile-a", bounds=4.5, status="open")])
            _, md = fx.run(rd, "--split", "#1077")
            self.assertIn("| comment | `host · island · package:mushroom · bounds · slight` | 2 | #1077 keeps it (split) |", md)
            self.assertIn("| file | `host · island · package:mushroom · texts · one` | 1 |", md)
            self.assertEqual(read(fx.open_json), before)  # a dry run writes nothing
            fx.run(rd, "--split", "#1077", "--apply", "--write-open-json")
            [c] = fx.calls("create")
            [k] = fx.calls("comment")
            self.assertEqual(k["args"][2], "1077")
            self.assertIn("filed on their own: #9001", k["body"])
            after = json.loads(read(fx.open_json))
            self.assertEqual(after["s1/s-mushroom-fan-z"]["issue"], "#9001")
            self.assertEqual(after["s1/s-mushroom-light-x"]["issue"], "#1077")
            self.assertEqual(after["s1/tile-a"]["issue"], "#1001")
            # Only the issue changed: the measures and the file's layout stay.
            self.assertEqual(read(fx.open_json), before.replace(
                '"s1/s-mushroom-fan-z": {\n  "owner": "#799",\n  "issue": "#1077"',
                '"s1/s-mushroom-fan-z": {\n  "owner": "#799",\n  "issue": "#9001"'))


class WorkflowTest(unittest.TestCase):
    """pr.yml files issues only on main and the nightly, from one job that alone may write them."""

    def jobs(self):
        yml = read(os.path.join(REPO, ".github", "workflows", "pr.yml"))
        parts = re.split(r"^  ([a-z0-9-]+):\n", yml.split("\njobs:\n", 1)[1], flags=re.M)
        return dict(zip(parts[1::2], parts[2::2]))

    def test_apply_runs_in_one_job_never_on_a_pull_request(self):
        jobs = self.jobs()
        job = jobs["vitro-parity-issues"]
        self.assertIn("((github.event_name == 'push' && (github.ref == 'refs/heads/main' || github.ref == 'refs/heads/exp/vitro')) "
                      "|| github.event_name == 'schedule')", job)
        yml = read(os.path.join(REPO, ".github", "workflows", "pr.yml"))
        self.assertIn("  push:\n    branches: [main, exp/vitro]\n", yml)
        self.assertNotIn("pull_request", job)
        self.assertIn("report_issues.py \"$REPORTS\" --apply", job)
        # The strips go to the images-only branch with the app's token alone; the job's own token stays read-only.
        self.assertIn("--strips-branch parity-strips --run-id \"$GITHUB_RUN_ID\"", job)
        self.assertIn("STRIPS_TOKEN: ${{ steps.app-token.outputs.token }}\n", job)
        self.assertIn("    permissions:\n      contents: read\n      issues: write\n", job)
        self.assertNotIn("git push", job)
        self.assertRegex(job, r"needs: \[changes, app, vitro-parity-generated, vitro-parity\]")
        self.assertIn("    concurrency:\n      group: vitro-parity-issues\n      cancel-in-progress: false\n", job)
        # Host issues close from open.json's history: the checkout has to hold it.
        self.assertIn("          persist-credentials: false\n          fetch-depth: 0\n", job)
        for name, body in jobs.items():
            if name != "vitro-parity-issues":
                self.assertNotIn("--apply", body, name)
                self.assertNotIn("\n      issues: write\n", body, name)

    def test_pull_requests_get_a_dry_run_in_the_summary(self):
        jobs = self.jobs()
        for name, out in (("app-tests-vitro", "vitro-parity"), ("vitro-parity-generated", "vitro-parity"), ("vitro-parity", "vitro-parity-device")):
            body = jobs[name]
            when = body.split("Vitro parity issues (dry run)", 1)[1].split("run:", 1)[0]
            self.assertIn("github.event_name == 'pull_request'", when, name)
            if name == "app-tests-vitro":
                # Only app-tests-vitro's parity shard runs the harness and writes its report.
                self.assertIn("matrix.shard == 'engine-vitro-parity'", when, name)
            self.assertIn(f'report_issues.py engines/engine-vitro/build/reports/{out} >> "$GITHUB_STEP_SUMMARY"', body, name)


class KotlinConstantsTest(unittest.TestCase):
    """The thresholds the reporter judges by are the harness's own."""

    def src(self, name):
        p = os.path.join(PARITY_SRC, name)
        if not os.path.isfile(p):
            self.skipTest(f"{name} isn't on this branch")
        return read(p)

    def test_host_thresholds_and_slack(self):
        model = self.src("ParityModel.kt")
        m = re.search(r"data class Threshold\(val bounds: Double = ([\d.]+), val font: Double = ([\d.]+), val missingText: Int = (\d+), val extraText: Int = (\d+)\)", model)
        self.assertEqual([float(x) for x in m.groups()], [R.HOST_THRESHOLD[k] for k in ("bounds", "font", "texts", "text-extra")])
        self.assertEqual(sorted(R.HOST_THRESHOLD), ["bounds", "font", "position", "text-extra", "texts"])  # structure only
        report = self.src("ParityReport.kt")
        self.assertEqual(float(re.search(r"const val POSITION_LIMIT = ([\d.]+)", report).group(1)), R.HOST_THRESHOLD["position"])
        for name, check in (("BOUNDS_SLACK", "bounds"), ("FONT_SLACK", "font")):
            self.assertEqual(float(re.search(rf"const val {name} = ([\d.]+)", report).group(1)), R.SLACK[check], name)

    def test_device_gates(self):
        gates = self.src("ParityGates.kt")
        self.assertEqual(float(re.search(r"const val LIMIT = ([\d.]+)", self.src("StrayColor.kt")).group(1)), R.DEVICE_GATES["stray"])
        for name, check in (("MAX_INK_SHARE", "ink"), ("MIN_SSIM", "shape"), ("MAX_REGION", "region"), ("MAX_WEIGHT", "weight"), ("MAX_WIDTH", "width"), ("MAX_OVERFLOW_PX", "overflow")):
            self.assertEqual(float(re.search(rf"const val {name} = ([\d.]+)", gates).group(1)), R.DEVICE_GATES[check], name)
        # device-known.json's check names and clear margin are the reporter's.
        kt = self.src("DeviceParityReportTest.kt")
        names = re.search(r"val CHECKS = listOf\(([^)]*)\)", kt).group(1)
        self.assertEqual(sorted(re.findall(r'"([a-z-]+)"', names)), sorted(["cards", *R.DEVICE_GATES, *(c for _, c in R.TEXT_KINDS), "text"]))
        self.assertEqual(float(re.search(r"const val CLEAR_MARGIN = ([\d.]+)", kt).group(1)), R.CLEAR_MARGIN)


class GhRetryTest(unittest.TestCase):
    """GitHub's GraphQL "Something went wrong" ended two runs' issue writes partway through (2026-12-01): a transient
    failure is tried again after a wait, and a create GitHub did anyway isn't filed twice."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.d = self.tmp.name
        with open(os.path.join(self.d, "issues.json"), "w") as fh:
            fh.write("[]")
        self.env = mock.patch.dict(os.environ, {"FAKE_GH_DIR": self.d})
        self.env.start()
        self.waits = []
        self.gh = R.Gh(FAKE_GH, "example/repo", sleep=self.waits.append, waits=(1, 2, 3))

    def tearDown(self):
        self.env.stop()
        self.tmp.cleanup()

    def fail(self, n, issues=None):
        with open(os.path.join(self.d, "fail"), "w") as fh:
            fh.write(str(n))
        if issues is not None:
            with open(os.path.join(self.d, "issues.json"), "w") as fh:
                fh.write(json.dumps(issues))

    def creates(self):
        with open(os.path.join(self.d, "calls.jsonl")) as fh:
            return [c for c in map(json.loads, fh) if c["args"][:2] == ["issue", "create"]]

    def test_a_transient_failure_is_tried_again(self):
        self.fail(2)
        with contextlib.redirect_stderr(io.StringIO()):
            n = self.gh.create("Vitro parity (device): Entity card differs from HA's", "body", ["area: vitro"])
        self.assertEqual(n, 9001)
        self.assertEqual(self.waits, [1, 2])
        self.assertEqual(len(self.creates()), 1)

    def test_a_create_github_did_anyway_is_not_filed_twice(self):
        t = "Vitro parity (device): Clock card differs from HA's"
        self.fail(1, [{"number": 1347, "title": t, "url": "https://github.com/example/repo/issues/1347"},
                      {"number": 1300, "title": t + " (old)"}])
        with contextlib.redirect_stderr(io.StringIO()):
            n = self.gh.create(t, "body", ["area: vitro"])
        self.assertEqual(n, 1347)
        with open(os.path.join(self.d, "calls.jsonl")) as fh:
            self.assertFalse(any(c["args"][:2] == ["issue", "create"] for c in map(json.loads, fh)))

    def test_it_gives_up_after_the_last_wait(self):
        self.fail(9)
        with contextlib.redirect_stderr(io.StringIO()), self.assertRaisesRegex(RuntimeError, "Something went wrong"):
            self.gh.comment(5, "body")
        self.assertEqual(self.waits, [1, 2, 3])

    def test_a_lasting_failure_is_not_tried_again(self):
        with self.assertRaisesRegex(RuntimeError, "unexpected"):
            self.gh.run("repo", "view")
        self.assertEqual(self.waits, [])


class ChromeAndPanelTest(unittest.TestCase):
    def test_chrome_pos_and_color_checks_and_panel_subjects(self):
        self.assertEqual(R.DEVICE_GATES["chrome-pos"], 2.0)
        self.assertEqual(R.DEVICE_GATES["chrome-color"], 0.05)
        card = {"device": {"ink": 0.0, "region": 0.0, "ssim": 0.95, "size": 0.0, "textProblems": [],
                           "chromePos": 3.0, "chromePosName": "search", "chromeColor": 0.19, "chromeColorName": "handle"}}
        checks, shown = R.device_checks(card, [])
        self.assertEqual(checks["chrome-pos"], 3.0)
        self.assertEqual(checks["chrome-color"], 0.19)
        self.assertIn("search", shown["chrome-pos"])
        self.assertIn("handle", shown["chrome-color"])
        # One wrong color is one check: the finer one only where the region color passes.
        self.assertEqual(R.device_checks({"device": {**card["device"], "stray": 0.2}}, [])[0]["stray"], 0.2)
        self.assertNotIn("stray", R.device_checks({"device": {**card["device"], "stray": 0.1}}, [])[0])
        both = R.device_checks({"device": {**card["device"], "stray": 0.8, "region": 0.7}}, [])[0]
        self.assertIn("region", both)
        self.assertNotIn("stray", both)
        # A card's own overflow past its margin, against HA's (#3043): past 1 device px fails; 1 is two engines rounding
        # the same half-pixel edge (#3082), and passes.
        over, over_shown = R.device_checks({"device": {**card["device"], "overflow": 2.0, "overflowSide": "right"}}, [])
        self.assertEqual(over["overflow"], 2.0)
        self.assertIn("right", over_shown["overflow"])
        self.assertNotIn("overflow", R.device_checks({"device": {**card["device"], "overflow": 1.0}}, [])[0])
        self.assertNotIn("overflow", R.device_checks({"device": {**card["device"], "overflow": 0.9}}, [])[0])
        with tempfile.TemporaryDirectory() as d:
            corpus = os.path.join(d, "parity")
            os.makedirs(os.path.join(corpus, "corpus"))
            write(os.path.join(corpus, "corpus", "history-panel.json"), json.dumps({"panel": "/history?entity_id=a"}))
            write(os.path.join(corpus, "corpus", "logbook-panel.json"), json.dumps({"panel": "/logbook"}))
            self.assertEqual(R.subject(corpus, "history-panel"), "panel:history")
            self.assertEqual(R.subject(corpus, "logbook-panel"), "panel:logbook")


class BorderlineGateTest(unittest.TestCase):
    """Borderline differences need an issue in device-known.json, mirrored in report_issues.py."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()

    def tearDown(self):
        self.tmp.cleanup()

    def test_unlisted_borderline_is_loaded_as_regression_and_filed(self):
        fx = Fixture(self.tmp.name, device_known={"w320/tile-a": {"shape": ""}})
        # SSIM 0.45 is below 0.50 (borderline: above 0.35 clear fail); ink 0.17 is above 0.15 (borderline: below 0.195).
        rd = fx.device_report([
            device_card("tile-a", ssim=0.45, status="borderline"),
            device_card("glance-a", ink=0.17, status="borderline"),
        ])
        fs, _ = R.load([rd], fx.corpus)
        self.assertEqual({f.key: f.status for f in fs}, {"w320/tile-a": "regression", "w320/glance-a": "regression"})
        fx.run(rd, "--apply", "--write-device-known")
        self.assertEqual(len(fx.calls("create")), 2)
        known = json.loads(read(fx.device_known))
        self.assertRegex(known["w320/tile-a"]["shape"], r"^#\d+$")

    def test_listed_borderline_is_tracked_and_not_filed(self):
        fx = Fixture(self.tmp.name, issues=[{"number": 2201, "title": "Vitro parity (device): Tile card differs from HA's",
                                             "body": "hand-filed", "comments": []}],
                     device_known={"w320/tile-a": {"shape": "#2201", "level": "borderline"}})
        rd = fx.device_report([device_card("tile-a", ssim=0.45, status="open")])
        _, md = fx.run(rd, "--apply")
        self.assertEqual(fx.calls("create"), [])
        self.assertEqual(fx.calls("comment"), [])
        self.assertIn("#2201 (open.json)", md)

    def test_borderline_listed_card_comments_when_it_goes_clear_or_fails_another_check(self):
        # Borderline-listed entry excuses only borderline failures of that check; going past the 1.3x clear margin
        # (SSIM 0.20 < 0.35) or tripping another check (ink 17%) comments on its issue, while a clear-listed entry stays open.
        fx = Fixture(self.tmp.name,
                     issues=[
                         {"number": 2201, "title": "Vitro parity (device): Tile card differs from HA's", "body": "hand-filed", "comments": []},
                         {"number": 1333, "title": "Vitro parity (device): Glance card differs from HA's", "body": "hand-filed", "comments": []},
                     ],
                     device_known={
                         "w320/tile-a": {"shape": "#2201", "level": "borderline"},
                         "w320/glance-a": {"shape": "#1333"},
                     })
        rd = fx.device_report([
            device_card("tile-a", ssim=0.20, status="regression"),
            device_card("glance-a", ssim=0.10, status="open"),
        ])
        _, md = fx.run(rd, "--apply")
        self.assertEqual(fx.calls("create"), [])
        [c] = fx.calls("comment")
        self.assertEqual(c["args"][2], "2201")
        self.assertIn("worse than recorded", c["body"])
        self.assertIn("#1333 (open.json)", md)

        # Failing a different, unlisted check (ink 17%) while shape stays borderline also breaches the borderline ceiling.
        with tempfile.TemporaryDirectory() as d:
            fx2 = Fixture(d, issues=[{"number": 2201, "title": "Vitro parity (device): Tile card differs from HA's",
                                      "body": "hand-filed", "comments": []}],
                          device_known={"w320/tile-a": {"shape": "#2201", "level": "borderline"}})
            rd2 = fx2.device_report([device_card("tile-a", ssim=0.45, ink=0.17, status="regression")])
            fx2.run(rd2, "--apply")
            [c2] = fx2.calls("comment")
            self.assertEqual(c2["args"][2], "2201")

    def test_level_metadata_is_preserved_and_not_counted_as_unlinked(self):
        fx = Fixture(self.tmp.name, device_known={"w320/tile-a": {"shape": "", "level": "borderline"}})
        rd = fx.device_report([device_card("tile-a", ssim=0.45, status="regression")])
        fx.run(rd, "--apply", "--write-device-known")
        known = json.loads(read(fx.device_known))
        self.assertRegex(known["w320/tile-a"]["shape"], r"^#\d+$")
        self.assertEqual(known["w320/tile-a"]["level"], "borderline")

    def test_listed_card_flapping_to_another_check_links_by_card_key_without_filing_duplicate(self):
        # A listed card whose failing check flaps from shape to ink still links to its card-type issue (#2201),
        # never filing a duplicate issue. The entry doesn't name ink, so that's news there (#4070).
        fx = Fixture(self.tmp.name,
                     issues=[
                         {"number": 2201, "title": "Vitro parity (device): Tile card differs from HA's", "body": "hand-filed", "comments": []},
                         {"number": 2202, "title": "Vitro parity (device): Glance card differs from HA's", "body": "hand-filed", "comments": []},
                     ],
                     device_known={
                         "w320/tile-a": {"shape": "#2201"},
                         "w320/glance-a": {"shape": "#2202", "level": "borderline"},
                     })
        rd = fx.device_report([
            device_card("tile-a", ink=0.25, status="open"),
            device_card("glance-a", ink=0.17, status="regression"),
        ])
        _, md = fx.run(rd, "--apply")
        self.assertEqual(fx.calls("create"), [])
        self.assertIn("1 worse (#2201)", md)
        comments = {c["args"][2]: c["body"] for c in fx.calls("comment")}
        self.assertEqual(sorted(comments), ["2201", "2202"])
        for body in comments.values():
            self.assertIn("worse than recorded", body)

    def test_escalated_borderline_reports_newly_failing_check_even_after_prior_state_comment(self):
        # Even after #2201 already carries a state comment recording shape, a newly failing check (ink) on a
        # borderline-listed card still comments instead of being ignored by worse_than.
        key = "device · native · tile"
        state = json.dumps({"key": key, "cases": {"w320/tile-a": {"shape": 0.8}}}, separators=(",", ":"))
        fx = Fixture(self.tmp.name,
                     issues=[{"number": 2201, "title": "Vitro parity (device): Tile card differs from HA's",
                              "body": "hand-filed",
                              "comments": [{"body": f"<!-- vitro-parity-family: {key} -->\n<!-- vitro-parity-state: {state} -->"}]}],
                     device_known={"w320/tile-a": {"shape": "#2201", "level": "borderline"}})
        rd = fx.device_report([device_card("tile-a", ssim=0.20, ink=0.22, status="regression")])
        fx.run(rd, "--apply")
        self.assertEqual(fx.calls("create"), [])
        [c] = fx.calls("comment")
        self.assertEqual(c["args"][2], "2201")
        self.assertIn("worse than recorded", c["body"])

    def _closed_marker_fixture(self, extra_known=None, extra_issues=None):
        key = "device · native · tile"
        closed = reporter_issue(1309, key, ["w320/tile-b"], state="CLOSED", reason="COMPLETED", run=100)
        opened = {"number": 2201, "title": "Vitro device parity: tile borderline difference",
                  "body": "hand-filed", "comments": [], "state": "OPEN"}
        known = {"w320/tile-a": {"ink": "#2201", "level": "borderline"}}
        if extra_known:
            known.update(extra_known)
        return Fixture(self.tmp.name, issues=[closed, opened] + list(extra_issues or []), device_known=known)

    def test_closed_family_marker_is_not_reopened_when_open_device_known_issue_tracks_cases(self):
        # Run 49124257783: closed reporter issues #1305/#1309 carried the family marker while open hand-filed issues
        # (#2205/#2190/#2201) already tracked every failing case in device-known.json. link() must prefer open issues
        # over closed markers so the reporter never spuriously reopens closed issues.
        fx = self._closed_marker_fixture()
        rd = fx.device_report([device_card("tile-a", ink=0.162, status="open")])
        _, md = fx.run(rd, "--apply", "--run-id", "200")
        self.assertEqual(fx.calls("reopen"), [])
        self.assertEqual(fx.calls("create"), [])
        self.assertEqual(fx.calls("comment"), [])
        self.assertIn("#2201 (open.json)", md)

    def test_closed_family_marker_is_not_reopened_when_borderline_escalates_on_open_issue(self):
        fx = self._closed_marker_fixture()
        rd = fx.device_report([device_card("tile-a", ink=0.25, status="regression")])
        fx.run(rd, "--apply", "--run-id", "200")
        self.assertEqual(fx.calls("reopen"), [])
        self.assertEqual(fx.calls("create"), [])
        [c] = fx.calls("comment")
        self.assertEqual(c["args"][2], "2201")
        self.assertIn("worse than recorded", c["body"])

    def test_closed_hand_filed_link_absent_from_loaded_issues_does_not_beat_open_issue(self):
        # A closed hand-filed issue (#1900, whose title does not start with "Vitro parity" so neither open nor
        # "Vitro parity" list queries return it) linked on two cases in device-known.json must have its state resolved
        # and never outvote an open issue (#2201) linked on another case of the same family.
        closed_hand = {"number": 1900, "title": "Vitro: tile padding bug", "body": "hand-filed",
                       "comments": [], "state": "CLOSED", "stateReason": "COMPLETED"}
        fx = self._closed_marker_fixture(
            extra_known={
                "w320/tile-b": {"ink": "#1900", "level": "borderline"},
                "w498/tile-b": {"ink": "#1900", "level": "borderline"},
            },
            extra_issues=[closed_hand],
        )
        rd = fx.device_report([
            device_card("tile-a", ink=0.162, status="open"),
            device_card("tile-a", at="w498", ink=0.25, status="regression"),
            device_card("tile-b", ink=0.162, status="open"),
            device_card("tile-b", at="w498", ink=0.162, status="open"),
        ])
        _, md = fx.run(rd, "--apply", "--run-id", "200")
        self.assertEqual(fx.calls("reopen"), [])
        self.assertEqual(fx.calls("create"), [])
        [c] = fx.calls("comment")
        self.assertEqual(c["args"][2], "2201")
        self.assertIn("#2201", md)

    def test_closed_hand_filed_link_does_not_own_family_or_swallow_untracked_case(self):
        # A closed hand-filed issue (#1900) linked to tile-a in device-known.json must not own the whole family or
        # swallow an untracked failing tile-b: tile-b must get an open issue (filed new, or a closed reporter issue
        # reopened).
        closed_hand = {"number": 1900, "title": "Vitro: tile padding bug", "body": "hand-filed",
                       "comments": [], "state": "CLOSED", "stateReason": "COMPLETED"}
        fx = Fixture(self.tmp.name,
                     issues=[closed_hand],
                     device_known={"w320/tile-a": {"ink": "#1900", "level": "borderline"}})
        rd = fx.device_report([
            device_card("tile-a", ink=0.162, status="open"),
            device_card("tile-b", ink=0.25, status="regression"),
        ])
        _, md = fx.run(rd, "--apply", "--run-id", "200")
        self.assertEqual(fx.calls("reopen"), [])
        [created] = fx.calls("create")
        self.assertIn("tile-b", created["body"])
        self.assertNotIn("closed as completed", md)

        # When a closed reopenable reporter issue exists for the family, reopen it instead of letting #1900 swallow tile-b.
        with tempfile.TemporaryDirectory() as d:
            key = "device · native · tile"
            closed_rep = reporter_issue(1309, key, ["w320/tile-b"], state="CLOSED", reason="COMPLETED", run=100)
            fx2 = Fixture(d,
                          issues=[closed_rep, closed_hand],
                          device_known={"w320/tile-a": {"ink": "#1900", "level": "borderline"}})
            rd2 = fx2.device_report([
                device_card("tile-a", ink=0.162, status="open"),
                device_card("tile-b", ink=0.25, status="regression"),
            ])
            fx2.run(rd2, "--apply", "--run-id", "200")
            self.assertEqual([c["args"][2] for c in fx2.calls("reopen")], ["1309"])

    def test_viewport_and_dialog_units_close_when_listed_borderline_matches(self):
        for unit in ("dialog", "small", "handset", "phone", "square", "narrow", "compact", "wide", "phone-tall", "wide-tall"):
            with self.subTest(unit=unit), tempfile.TemporaryDirectory() as d:
                key = f"{unit}/tile-a"
                issue = reporter_issue(2210, "device · native · tile", [key])
                fx = Fixture(d, None, [issue], device_known={key: {"shape": "#2210"}})
                sd = os.path.join(d, "shards", "shard0")
                os.makedirs(sd, exist_ok=True)
                write(os.path.join(sd, "run-0-of-1.json"), json.dumps({"widths": [150, 324, 498, 672], "failures": {}}))
                write(os.path.join(sd, "report.json"), json.dumps({
                    "source": "device",
                    "results": [{"width": unit, "case": "tile-a", "status": "match", "stale": ["shape"], "staleEntry": True, "reasons": []}],
                    "cards": [{"case": "tile-a", "width": unit, "verdict": "match", "device": {"ssim": 0.85, "ink": 0.0, "region": 0.0, "textProblems": [], "size": 0.0}}],
                    "skipped": {},
                }))
                fx.run(os.path.join(d, "shards"), "--apply", "--run-id", "200")
                self.assertEqual([c["args"][2] for c in fx.calls("close")], ["2210"])


class ScopedEntryTest(unittest.TestCase):
    """Scoped device-known entries (#2340): excuse only listed checks and write new entries as scoped."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()

    def tearDown(self):
        self.tmp.cleanup()

    def test_scoped_entry_tracks_listed_checks_even_when_clear_and_escalates_unlisted_check(self):
        fx = Fixture(
            self.tmp.name,
            issues=[{"number": 2338, "title": "Vitro parity (device): Tile card differs from HA's", "body": "hand-filed", "comments": []}],
            device_known={"w320/tile-a": {"region": "#2338", "shape": "#2338", "level": "scoped"}},
        )
        # Clear failures on the listed checks only: tracked, no new issue, no comment.
        rd_ok = fx.device_report([device_card("tile-a", region=0.40, ssim=0.10, status="open")])
        _, md = fx.run(rd_ok, "--apply")
        self.assertEqual(fx.calls("create"), [])
        self.assertEqual(fx.calls("comment"), [])
        self.assertIn("#2338 (open.json)", md)

        # Recolored body tripping unlisted `ink` alongside listed `region`+`shape`: comments on #2338.
        rd_bad = fx.device_report([device_card("tile-a", ink=0.25, region=0.40, ssim=0.10, status="regression")])
        fx.run(rd_bad, "--apply")
        self.assertEqual(fx.calls("create"), [])
        [c] = fx.calls("comment")
        self.assertEqual(c["args"][2], "2338")
        self.assertIn("worse than recorded", c["body"])

        # Even after a prior state comment recording region+shape, a newly failing unlisted check still comments.
        key = "device · native · tile"
        state = json.dumps({"key": key, "cases": {"w320/tile-a": {"region": 0.4, "shape": 0.9}}}, separators=(",", ":"))
        with tempfile.TemporaryDirectory() as d:
            fx2 = Fixture(
                d,
                issues=[{
                    "number": 2338,
                    "title": "Vitro parity (device): Tile card differs from HA's",
                    "body": f"hand-filed\n<!-- vitro-parity-state: {state} -->",
                    "comments": [],
                }],
                device_known={"w320/tile-a": {"region": "#2338", "shape": "#2338", "level": "scoped"}},
            )
            rd2 = fx2.device_report([device_card("tile-a", ink=0.25, region=0.40, ssim=0.10, status="regression")])
            fx2.run(rd2, "--apply")
            [c2] = fx2.calls("comment")
            self.assertEqual(c2["args"][2], "2338")

    def test_an_entry_without_a_level_covers_only_its_checks(self):
        known = {"w320/tile-a": {"shape": "#1306"}, "w320/tile-b": {"ink": "#1306"}}
        fx = Fixture(self.tmp.name, device_known=known)
        rd = fx.device_report([device_card("tile-a", ink=0.3), device_card("tile-b", ink=0.3)])
        findings, _ = R.load([rd], fx.corpus)
        entries = R.device_entries(known, findings)
        self.assertEqual({k: e.get("escalated") for k, e in entries.items()}, {"w320/tile-a": True, "w320/tile-b": None})

    def test_entries_whose_issue_is_closed_are_a_note_on_main_and_never_on_a_pull_request(self):
        known = {
            "w320/tile-a": {"ink": "#1", "level": "scoped"}, "w224/tile-a": {"ink": "#1", "shape": "#2"},
            "w320/tile-b": {"ink": "#2"}, "w320/glance-a": {"ink": ""}, "w224/glance-a": {"ink": "#3"},
        }
        issues = [{"number": 1, "title": "Toasts differ", "body": "", "comments": [], "state": "CLOSED"},
                  {"number": 2, "title": "Vitro parity (device): Tile", "body": "", "comments": [], "state": "OPEN"},
                  {"number": 3, "title": "Accepted", "body": "", "comments": [], "state": "CLOSED", "stateReason": "NOT_PLANNED"}]
        fx = Fixture(self.tmp.name, issues=issues, device_known=known)
        rd = fx.device_report([device_card("tile-far", status="match")])
        code, out = fx.run(rd, "--apply")
        self.assertEqual(code, 0)
        self.assertIn("Known differences whose issue is closed", out)
        self.assertIn("| #1 | `w224/tile-a`, `w320/tile-a` |", out)
        self.assertNotIn("| #2 |", out)
        self.assertNotIn("| #3 |", out)
        self.assertNotIn("whose issue is closed", fx.run(rd)[1])

    def test_an_issue_that_cannot_be_read_is_not_called_closed(self):
        self.assertEqual(R.closed_known({"w320/tile-a": {"ink": "#7"}}, {}, lambda n: None), {})
        self.assertEqual(R.closed_known_markdown({}), "")

    def test_write_device_known_marks_new_entries_scoped_and_keeps_legacy_and_borderline_levels(self):
        fx = Fixture(
            self.tmp.name,
            device_known={
                "w320/m-tile-dev": {"ink": "", "text-missing": ""},
                "w224/tile-a": {"ink": "#1001"},
                "w320/glance-a": {"shape": "", "level": "borderline"},
            },
        )
        rd = fx.device_report([
            device_card("m-tile-dev", ink=0.2, problems=["not in Vitro: “On”"]),
            device_card("tile-a", ink=0.2, at="w224"),
            device_card("glance-a", ssim=0.45, status="regression"),
        ])
        fx.run(rd, "--apply", "--write-device-known")
        known = json.loads(read(fx.device_known))
        self.assertEqual(known["w320/m-tile-dev"], {"ink": "#1001", "text-missing": "#1001", "level": "scoped"})
        self.assertEqual(known["w224/tile-a"], {"ink": "#1001"})
        self.assertEqual(known["w320/glance-a"]["level"], "borderline")

    def test_scoped_entry_comments_once_when_unlisted_cards_check_fails_after_prior_state(self):
        # Scoped entry with region+shape already recorded in state: a new `cards` failure must comment once and
        # record `cards` in the state block so an unchanged rerun does not repeat the comment.
        key = "device · native · tile"
        state = json.dumps({"key": key, "cases": {"w320/tile-a": {"region": 0.4, "shape": 0.9}}}, separators=(",", ":"))
        fx = Fixture(
            self.tmp.name,
            issues=[{
                "number": 2338,
                "title": "Vitro parity (device): Tile card differs from HA's",
                "body": f"hand-filed\n<!-- vitro-parity-state: {state} -->",
                "comments": [],
            }],
            device_known={"w320/tile-a": {"region": "#2338", "shape": "#2338", "level": "scoped"}},
        )
        card = device_card("tile-a", region=0.40, ssim=0.10, status="regression")
        card["reasons"] = ["the web shows 1 card slot(s), Vitro 2"]
        rd = fx.device_report([card])
        fx.run(rd, "--apply")
        [c] = fx.calls("comment")
        self.assertEqual(c["args"][2], "2338")
        self.assertIn('"cards":1', c["body"])

        # Re-running with that comment recorded on #2338 must NOT post a duplicate comment for the same `cards` delta.
        with tempfile.TemporaryDirectory() as d:
            fx2 = Fixture(
                d,
                issues=[{
                    "number": 2338,
                    "title": "Vitro parity (device): Tile card differs from HA's",
                    "body": f"hand-filed\n<!-- vitro-parity-state: {state} -->",
                    "comments": [{"body": c["body"], "author": {"login": "github-actions"}}],
                }],
                device_known={"w320/tile-a": {"region": "#2338", "shape": "#2338", "level": "scoped"}},
            )
            card2 = device_card("tile-a", region=0.40, ssim=0.10, status="regression")
            card2["reasons"] = ["the web shows 1 card slot(s), Vitro 2"]
            rd2 = fx2.device_report([card2])
            fx2.run(rd2, "--apply")
            self.assertEqual(fx2.calls("comment"), [])

    def test_backfilled_entry_not_in_current_capture_gets_scoped_and_escalates_later_ink(self):
        # An unlinked entry linked via backfill_device_known (even when not drawn in the current capture) gets
        # `"level": "scoped"` so it never becomes a blanket clear excuse (#2340); a later unlisted `ink` failure
        # escalates and comments once.
        fx = Fixture(
            self.tmp.name,
            issues=[reporter_issue(1303, "device · native · glance", ["w320/glance-a"])],
            device_known={
                "w320/tile-a": {"ink": ""},
                "w320/glance-a": {"shape": ""},
            },
        )
        # Only tile-a is in the current capture; glance-a is linked only by backfill.
        rd = fx.device_report([device_card("tile-a", ink=0.25)])
        fx.run(rd, "--apply", "--write-device-known")
        known = json.loads(read(fx.device_known))
        self.assertEqual(known["w320/tile-a"]["level"], "scoped")
        self.assertEqual(known["w320/glance-a"], {"shape": "#1303", "level": "scoped"})

        # Because glance-a is scoped to `shape`, a later failure on an unlisted check (`ink`) comments once and
        # does not repeat on a second run with the updated state.
        with tempfile.TemporaryDirectory() as d:
            fx2 = Fixture(
                d,
                issues=[{"number": 1303, "title": "Vitro parity (device): Glance card differs from HA's", "body": "hand-filed", "comments": []}],
                device_known={"w320/glance-a": known["w320/glance-a"]},
            )
            rd2 = fx2.device_report([device_card("glance-a", ink=0.25, status="regression")])
            fx2.run(rd2, "--apply")
            [c] = fx2.calls("comment")
            self.assertEqual(c["args"][2], "1303")
            self.assertIn("ink", c["body"])
            # Second identical run with that comment recorded on #1303: does not comment a second time.
            with tempfile.TemporaryDirectory() as d2:
                fx3 = Fixture(
                    d2,
                    issues=[{
                        "number": 1303,
                        "title": "Vitro parity (device): Glance card differs from HA's",
                        "body": "hand-filed",
                        "comments": [{"body": c["body"], "author": {"login": "github-actions"}}],
                    }],
                    device_known={"w320/glance-a": known["w320/glance-a"]},
                )
                rd3 = fx3.device_report([device_card("glance-a", ink=0.25, status="regression")])
                fx3.run(rd3, "--apply")
                self.assertEqual(fx3.calls("comment"), [])


if __name__ == "__main__":
    unittest.main()

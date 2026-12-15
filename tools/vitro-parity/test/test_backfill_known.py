"""python3 -m unittest discover -s tools/vitro-parity/test

backfill_known.py and report_issues.py's --write-device-known: every device-known.json check that names no issue gets
the one its card type's marker (or, for text weight and width, the all-cards issue that recorded the card) names, and
nothing else about the file changes."""
import contextlib
import io
import json
import os
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
sys.path.insert(0, HERE)
import backfill_known as B  # noqa: E402
import report_issues as R  # noqa: E402
from test_report_issues import Fixture, device_card, read, reporter_issue  # noqa: E402

KNOWN = {
    "w150/tile-a": {"ink": "pending", "shape": "#1001", "width": "pending"},
    "w150/glance-a": {"ink": ""},
    "w324/glance-a": {"region": "pending"},
    "w150/s-mushroom-fan-y": {"ink": "pending", "shape": "pending"},
    "w498/t-glance-added-to-removed": {"weight": "pending", "size": "pending"},
}


def issues():
    return [
        reporter_issue(1300, "device · native · tile", ["w150/tile-a"]),
        # Text width is one family across card types: the older issues recorded the card at the S1's frame.
        reporter_issue(1301, "device · all · all-cards · width · slight", ["s1/tile-a"]),
        reporter_issue(1302, "device · native · glance", ["w150/glance-a"], state="CLOSED", reason="COMPLETED"),
        # An older per-check issue of a card type with no card type issue yet.
        reporter_issue(1303, "device · island · package:mushroom · ink · far", ["s1/s-mushroom-fan-y"]),
        reporter_issue(1304, "device · all · all-cards · weight · far", ["s1/some-other-card"]),
    ]


class BackfillTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.fx = Fixture(self.tmp.name, issues=issues(), device_known=KNOWN)
        # The Kotlin's layout: one line a card.
        R.write_device_known(self.fx.device_known, R.read_device_known(self.fx.device_known))
        self.issues_file = os.path.join(self.tmp.name, "issues.json")
        with open(self.issues_file, "w", encoding="utf-8") as fh:
            json.dump(issues(), fh)

    def tearDown(self):
        self.tmp.cleanup()

    def backfill(self, *args):
        out = io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(io.StringIO()):
            code = B.main(["--corpus", self.fx.corpus, "--issues-file", self.issues_file, *args])
        return code, out.getvalue()

    def known(self):
        return json.loads(read(self.fx.device_known))

    def test_each_check_gets_its_card_types_issue_and_text_width_its_all_cards_issue(self):
        code, out = self.backfill()
        self.assertEqual(code, 0)
        k = self.known()
        self.assertEqual(k["w150/tile-a"], {"ink": "#1300", "shape": "#1001", "width": "#1301"})  # shape: already linked, kept
        self.assertEqual(k["w150/s-mushroom-fan-y"], {"ink": "#1303", "shape": "pending"})  # the per-check issue of that check only
        self.assertIn("without an issue: 3 filled, 5 left.", out)

    def test_what_stays_pending_says_why(self):
        _, out = self.backfill()
        k = self.known()
        self.assertEqual(k["w150/glance-a"], {"ink": ""})
        self.assertEqual(k["w324/glance-a"], {"region": "pending"})
        self.assertEqual(k["w498/t-glance-added-to-removed"], {"weight": "pending", "size": "pending"})
        self.assertIn("Left: 2 × its card type's issue #1302 is closed (completed)", out)
        self.assertIn("Left: 1 × no open all-cards weight issue found it", out)
        self.assertIn("Left: 1 × no issue for `device · native · transition:added-to-removed`", out)
        self.assertIn("Left: 1 × no issue for `device · island · package:mushroom`", out)  # the fan's shape

    def test_no_entry_or_check_is_added_or_dropped_and_the_layout_stays(self):
        before = read(self.fx.device_known)
        self.backfill()
        after = read(self.fx.device_known)
        self.assertEqual([line.split(":")[0] for line in after.splitlines()], [line.split(":")[0] for line in before.splitlines()])
        self.assertEqual({k: sorted(v) for k, v in json.loads(after).items() if k != "_comment"},
                         {k: sorted(v) for k, v in json.loads(before).items() if k != "_comment"})
        self.assertEqual(json.loads(after)["_comment"], "x")
        self.assertNotIn("\r", after)
        # A second run changes nothing.
        self.backfill()
        self.assertEqual(read(self.fx.device_known), after)

    def test_a_dry_run_writes_nothing(self):
        before = read(self.fx.device_known)
        _, out = self.backfill("--dry-run")
        self.assertEqual(read(self.fx.device_known), before)
        self.assertIn("3 would be filled", out)

    def test_the_layout_is_device_parity_report_tests(self):
        # One line a card, the checks as they come: a file the Kotlin wrote is written back byte for byte.
        text = '{\n "_comment": "x",\n "w150/tile-a": {"ink": "pending", "width": "#1301"},\n "w324/tile-a": {"shape": "#1300"}\n}\n'
        with open(self.fx.device_known, "w", encoding="utf-8", newline="\n") as fh:
            fh.write(text)
        R.write_device_known(self.fx.device_known, R.read_device_known(self.fx.device_known))
        with open(self.fx.device_known, encoding="utf-8", newline="") as fh:
            self.assertEqual(fh.read(), text)

    def test_write_device_known_backfills_the_cards_that_pass_this_run_too(self):
        # tile-a fails ink in this run; the fan card and the rest don't differ at all.
        rd = self.fx.device_report([device_card("tile-a", ink=0.2, at="w150")])
        self.fx.run(rd, "--write-device-known")
        k = self.known()
        self.assertEqual(k["w150/tile-a"]["ink"], "#1300")
        self.assertEqual(k["w150/tile-a"]["width"], "#1301")  # not a card type's check: the all-cards issue's
        self.assertEqual(k["w150/s-mushroom-fan-y"]["ink"], "#1303")

    def test_a_typesetting_family_takes_only_text_weight_and_width(self):
        # tile-b fails only on width, so its family is the all-cards one: the card's stale ink waits for its card type.
        with tempfile.TemporaryDirectory() as d:
            fx = Fixture(d, issues=[reporter_issue(1301, "device · all · all-cards · width · slight", ["s1/tile-b"]),
                                    reporter_issue(1300, "device · native · tile", ["w150/tile-a"])],
                         device_known={"w150/tile-b": {"ink": "pending", "width": "pending"}})
            rd = fx.device_report([device_card("tile-b", width=0.05, at="w150")])
            fx.run(rd, "--write-device-known")
            self.assertEqual(json.loads(read(fx.device_known))["w150/tile-b"], {"ink": "#1300", "width": "#1301", "level": "scoped"})

    def test_a_card_failing_width_among_other_checks_is_linked_by_the_band_it_fails_in(self):
        # tile-c fails ink and width (it is a card type's family, not the all-cards one), and no all-cards issue recorded
        # it: the band says which all-cards issue its width belongs to (0.05 against 0.03 is slight, 0.2 is far).
        with tempfile.TemporaryDirectory() as d:
            fx = Fixture(d, issues=[reporter_issue(1300, "device · native · tile", ["w150/tile-a"]),
                                    reporter_issue(1301, "device · all · all-cards · width · slight", ["s1/other"]),
                                    reporter_issue(1302, "device · all · all-cards · width · far", ["s1/other"])],
                         device_known={"w150/tile-c": {"ink": "pending", "width": "pending"},
                                       "w324/tile-c": {"width": "pending"}})
            rd = fx.device_report([device_card("tile-c", ink=0.2, width=0.05, at="w150"), device_card("tile-c", width=0.2, at="w324")])
            fx.run(rd, "--write-device-known")
            k = json.loads(read(fx.device_known))
            self.assertEqual(k["w150/tile-c"], {"ink": "#1300", "width": "#1301", "level": "scoped"})
            self.assertEqual(k["w324/tile-c"], {"width": "#1302", "level": "scoped"})
            # The same through the tool, from the downloaded run.
            with open(fx.device_known, "w", encoding="utf-8") as fh:
                json.dump({"_comment": "x", "w150/tile-c": {"ink": "pending", "width": "pending"}}, fh)
            with open(os.path.join(d, "issues.json"), "w", encoding="utf-8") as fh:
                json.dump([reporter_issue(1300, "device · native · tile", []), reporter_issue(1301, "device · all · all-cards · width · slight", [])], fh)
            with contextlib.redirect_stdout(io.StringIO()):
                B.main(["--corpus", fx.corpus, "--issues-file", os.path.join(d, "issues.json"), "--reports", rd])
            self.assertEqual(json.loads(read(fx.device_known))["w150/tile-c"], {"ink": "#1300", "width": "#1301"})


if __name__ == "__main__":
    unittest.main()

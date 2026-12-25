"""python3 -m unittest discover -s tools/vitro-parity/test

The parity run's summary (summary.py): failing cases listed with their strips, nothing else."""
import json
import os
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
import summary as S  # noqa: E402


class SummaryTest(unittest.TestCase):
    def report(self, d):
        os.makedirs(os.path.join(d, "img", "committed", "s1"))
        open(os.path.join(d, "img", "committed", "s1", "tile.png"), "wb").write(b"png")
        rep = {"results": [
            {"frame": "s1", "case": "tile", "status": "regression", "reasons": ["pixels 9% > 2%", "not in baseline.json"], "image": "img/committed/s1/tile.png"},
            {"frame": "s1", "case": "clock", "status": "match", "reasons": []},
            {"frame": "s1", "case": "gauge", "status": "open", "reasons": ["pixels 5% > 2%"]},
        ]}
        json.dump(rep, open(os.path.join(d, "report.json"), "w"))
        return rep

    def test_lists_the_failing_cases_only(self):
        with tempfile.TemporaryDirectory() as d:
            md = S.markdown(self.report(d), "https://example.invalid/artifact")
        self.assertIn("`s1/tile`", md)
        self.assertNotIn("s1/clock", md)
        self.assertNotIn("s1/gauge", md)
        self.assertIn("img/committed/s1/tile.png", md)
        self.assertNotIn("not in baseline.json", md)
        self.assertIn("https://example.invalid/artifact", md)

    def test_charts_that_werent_judged_are_counted_and_none_isnt_said(self):
        rep = {"results": [{"width": "wide", "case": "history-panel", "status": "match", "reasons": []}], "chartsNotJudged": 2}
        self.assertIn("2 chart(s) off the screen whose texts weren't judged", S.markdown(rep))
        self.assertNotIn("weren't judged", S.markdown({**rep, "chartsNotJudged": 0}))

    def test_labels_broken_a_letter_apart_are_counted(self):
        rep = {"results": [{"width": "w150", "case": "energy-sankey", "status": "match", "reasons": []}], "chartLabelsRebroken": 3}
        self.assertIn("3 chart label(s) under 6 px broken a letter apart", S.markdown(rep))
        self.assertNotIn("broken a letter", S.markdown({**rep, "chartLabelsRebroken": 0}))

    def test_the_strip_of_a_case(self):
        with tempfile.TemporaryDirectory() as d:
            self.report(d)
            self.assertTrue(S.strip(d, "s1/tile").endswith("tile.png"))
            self.assertIsNone(S.strip(d, "s1/clock"))


    def test_a_device_card_is_keyed_by_its_width(self):
        with tempfile.TemporaryDirectory() as d:
            os.makedirs(os.path.join(d, "img", "w324"))
            open(os.path.join(d, "img", "w324", "tile.png"), "wb").write(b"png")
            rep = {"source": "device", "results": [
                {"width": "w324", "case": "tile", "status": "regression", "reasons": ["ink 9.0%"], "image": "img/w324/tile.png"}]}
            json.dump(rep, open(os.path.join(d, "report.json"), "w"))
            self.assertIn("`w324/tile`", S.markdown(rep))
            self.assertTrue(S.strip(d, "w324/tile").endswith("tile.png"))

    def device(self, staleRule="warn", **extra):
        return {"source": "device", "staleRule": staleRule, "results": [
            {"width": "w150", "case": "tile-a", "status": "match", "reasons": [], "stale": ["ink", "shape"], "staleEntry": True, "staleFails": False},
            {"width": "w324", "case": "glance-a", "status": "open", "reasons": ["ink 30%"], "stale": ["text-cut"], "staleEntry": False,
             "staleFails": extra.get("fails", False)},
            {"width": "w498", "case": "tile-a", "status": "match", "reasons": []},
        ]}

    def test_a_device_run_lists_its_stale_known_checks(self):
        md = S.markdown(self.device())
        self.assertIn("No case fails.", md)
        self.assertIn("### Stale: remove from device-known.json", md)
        self.assertIn("3 known check(s) on 2 card-width(s) pass by a clear margin now", md)
        self.assertIn("| `w150/tile-a` | `ink`, `shape` (the whole entry) | stale |", md)
        self.assertIn("| `w324/glance-a` | `text-cut` | stale |", md)
        self.assertNotIn("w498/tile-a", md)
        self.assertIn("Reported only", md)

    def test_a_pull_requests_own_stale_check_is_named_as_failing_first(self):
        md = S.markdown(self.device("fail", fails=True))
        self.assertIn("**1 of them fail the run:**", md)
        rows = [l for l in md.splitlines() if l.startswith("| `w")]
        self.assertEqual(rows[0], "| `w324/glance-a` | `text-cut` | fails the run |")
        self.assertIn("None is a case", S.markdown(self.device("fail")))

    def test_stale_checks_ride_after_the_failing_cases(self):
        rep = self.device()
        rep["results"].append({"width": "w672", "case": "tile-b", "status": "regression", "reasons": ["ink 30%"], "image": "img/w672/tile-b.png"})
        md = S.markdown(rep)
        self.assertLess(md.index("**1 case(s) fail.**"), md.index("### Stale"))

    def test_a_card_accepted_one_pixel_off_is_listed_and_never_fails(self):
        rep = {"source": "device", "results": [
            {"width": "w324", "case": "tile-a", "status": "shifted", "checks": ["ink"], "reasons": ["ink 19.1%"],
             "shift": {"px": 1, "text": "drawn 1 px up"}},
            {"width": "w498", "case": "tile-a", "status": "match", "reasons": []}]}
        md = S.markdown(rep)
        self.assertEqual([], S.failing(rep))
        self.assertIn("1 match, 1 shifted", md)
        self.assertIn("No case fails.", md)
        self.assertIn("| `w324/tile-a` | drawn 1 px up |", md)
        rep["results"].append({"width": "w150", "case": "tile-b", "status": "regression", "reasons": ["ink 30%"]})
        self.assertIn("| `w324/tile-a` | drawn 1 px up |", S.markdown(rep))
        self.assertNotIn("Accepted", S.markdown(self.device()))

    def test_no_stale_section_without_stale_checks(self):
        self.assertNotIn("Stale", S.markdown({"source": "device", "results": [{"width": "w150", "case": "a", "status": "match", "reasons": []}]}))

    def test_shards_beside_each_other_read_as_one_report(self):
        with tempfile.TemporaryDirectory() as d:
            for i, status in enumerate(("match", "regression")):
                os.makedirs(os.path.join(d, f"shard-{i}", "img", "s1"))
                with open(os.path.join(d, f"shard-{i}", "report.json"), "w", encoding="utf-8") as fh:
                    json.dump({"results": [{"frame": "s1", "case": f"s-tile-{i}", "status": status, "reasons": ["bounds 9 px"], "image": f"img/s1/s-tile-{i}.png"}]}, fh)
                open(os.path.join(d, f"shard-{i}", "img", "s1", f"s-tile-{i}.png"), "w").close()
            md = S.markdown(S.load(d))
            self.assertIn("1 match, 1 regression", md)
            self.assertIn("| `s1/s-tile-1` | regression | bounds 9 px | `shard-1/img/s1/s-tile-1.png` |", md)
            self.assertEqual(S.strip(d, "s1/s-tile-0"), os.path.join(d, "shard-0/img/s1/s-tile-0.png"))
            self.assertIsNone(S.load(os.path.join(d, "none")))


if __name__ == "__main__":
    unittest.main()

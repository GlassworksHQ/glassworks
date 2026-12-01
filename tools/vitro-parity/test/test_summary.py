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

if __name__ == "__main__":
    unittest.main()

"""compare_device_runs.py on made-up device run folders.

What it touches: temporary folders only.

    python3 -m unittest discover -s tools/vitro-refactor/test
"""
import copy
import io
import json
import os
import shutil
import sys
import tempfile
import unittest
from contextlib import redirect_stdout

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
import compare_device_runs as cdr  # noqa: E402

REPORT = {
    "source": "device", "widths": [320], "staleRule": "warn",
    "results": [
        {"width": "w320", "case": "tile-light", "status": "match", "checks": [], "issues": {}, "reasons": [], "image": "img/w320/tile-light.png"},
        {"width": "w320", "case": "entities", "status": "open", "checks": ["ink"], "issues": {"ink": 12}, "reasons": ["ink 3%"], "image": "img/w320/entities.png"},
        {"width": "view", "case": "d-home", "status": "match", "checks": [], "issues": {}, "reasons": [], "image": None},
    ],
    "cards": [
        {"case": "tile-light", "width": "w320", "batch": "b1", "verdict": "match", "device": {"ink": 0.001}, "notes": [], "error": None, "image": "img/w320/tile-light.png"},
        {"case": "entities", "width": "w320", "batch": "b1", "verdict": "open", "device": {"ink": 0.03}, "notes": ["n"], "error": None, "image": "img/w320/entities.png"},
        {"case": "d-home", "width": "view", "batch": "b2", "verdict": "match", "device": {"ink": 0.0}, "notes": [], "error": None, "image": None},
    ],
    "skipped": {},
}
BATCHES = {
    "b1": {"batch": {"id": "b1", "cases": ["tile-light", "entities"], "sections": [{"case": "tile-light", "width": 320}, {"case": "entities", "width": 320}]},
           "vitro": {"ms": 1234, "dump": {"slots": [{"x": 0, "y": 0, "w": 10, "h": 10}]}}, "png": b"\x89PNG one"},
    "b2": {"batch": {"id": "b2", "cases": ["d-home"]},
           "vitro": {"ms": 99, "dump": {"slots": []}}, "png": b"\x89PNG two"},
}


class CompareTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.tmp)

    def make(self, name, report=None, batches=None):
        """A run as the artifacts download it: one subfolder per shard, report and batches in their CI paths."""
        report = report or copy.deepcopy(REPORT)
        batches = batches or copy.deepcopy(BATCHES)
        run = os.path.join(self.tmp, name)
        rep = os.path.join(run, "vitro-parity-1", "engines/engine-vitro/build/reports/vitro-parity-device")
        os.makedirs(rep)
        with open(os.path.join(rep, "report.json"), "w", encoding="utf-8") as fh:
            json.dump(report, fh)
        for bid, b in batches.items():
            d = os.path.join(run, "vitro-parity-1", "build/vitro-parity-device", bid)
            os.makedirs(d)
            with open(os.path.join(d, "batch.json"), "w", encoding="utf-8") as fh:
                json.dump(b["batch"], fh)
            with open(os.path.join(d, "vitro.json"), "w", encoding="utf-8") as fh:
                json.dump(b["vitro"], fh)
            with open(os.path.join(d, "vitro.png"), "wb") as fh:
                fh.write(b["png"])
            with open(os.path.join(d, "web.png"), "wb") as fh:
                fh.write(os.urandom(8))  # HA's side: never compared
        return run

    def run_main(self, *args):
        out = io.StringIO()
        with redirect_stdout(out):
            code = cdr.main(list(args))
        return code, out.getvalue()

    def test_identical_runs_dont_differ(self):
        a, b = self.make("a"), self.make("b")
        code, out = self.run_main(a, b)
        self.assertEqual(code, 0, out)
        self.assertIn("No card differs", out)
        self.assertIn("3 cards in 1 report(s), 2 batches", out)

    def test_timing_fields_dont_count(self):
        batches = copy.deepcopy(BATCHES)
        batches["b1"]["vitro"]["ms"] = 999999
        code, out = self.run_main(self.make("a"), self.make("b", batches=batches))
        self.assertEqual(code, 0, out)

    def test_a_changed_screenshot_lists_every_card_of_its_batch(self):
        batches = copy.deepcopy(BATCHES)
        batches["b1"]["png"] = b"\x89PNG changed"
        code, out = self.run_main(self.make("a"), self.make("b", batches=batches))
        self.assertEqual(code, 1)
        self.assertIn("w320/tile-light: batch b1: vitro.png differ", out)
        self.assertIn("w320/entities: batch b1: vitro.png differ", out)
        self.assertNotIn("view/d-home", out)

    def test_a_changed_dump_shows(self):
        batches = copy.deepcopy(BATCHES)
        batches["b2"]["vitro"]["dump"]["slots"] = [{"x": 1}]
        code, out = self.run_main(self.make("a"), self.make("b", batches=batches))
        self.assertEqual(code, 1)
        self.assertIn("view/d-home: batch b2: Vitro dump differ", out)

    def test_a_changed_verdict_or_gate_shows(self):
        report = copy.deepcopy(REPORT)
        report["cards"][1]["device"]["ink"] = 0.04
        report["results"][0]["status"] = "regression"
        code, out = self.run_main(self.make("a"), self.make("b", report=report))
        self.assertEqual(code, 1)
        self.assertIn("w320/entities: cards differ: device", out)
        self.assertIn("w320/tile-light: results differ: status", out)

    def test_notes_arent_compared(self):
        report = copy.deepcopy(REPORT)
        report["cards"][1]["notes"] = ["something else"]
        code, out = self.run_main(self.make("a"), self.make("b", report=report))
        self.assertEqual(code, 0, out)

    def test_noise_list_leaves_cards_out_and_write_noise_makes_one(self):
        batches = copy.deepcopy(BATCHES)
        batches["b2"]["png"] = b"\x89PNG flaps"
        a, b = self.make("a"), self.make("b", batches=batches)
        noise = os.path.join(self.tmp, "noise.txt")
        code, out = self.run_main(a, b, "--write-noise", noise)
        self.assertEqual(code, 1)
        with open(noise, encoding="utf-8") as fh:
            self.assertIn("view/d-home\n", fh.read())
        code, out = self.run_main(a, b, "--noise", noise)
        self.assertEqual(code, 0, out)
        self.assertIn("1 more on the noise list", out)

    def test_a_card_only_one_run_has_shows(self):
        report = copy.deepcopy(REPORT)
        report["results"].pop(2)
        report["cards"].pop(2)
        code, out = self.run_main(self.make("a"), self.make("b", report=report))
        self.assertEqual(code, 1)
        self.assertIn("view/d-home: only in A's results", out)

    def test_card_keys_follow_the_report(self):
        self.assertEqual(cdr.card_keys({"cases": ["x"], "more_info": "light.a"}), ["dialog/x"])
        self.assertEqual(cdr.card_keys({"cases": ["x", "y"], "sections": [{"case": "x", "width": 320}, {"case": "y", "width": 480}]}),
                         ["w320/x", "w480/y"])
        self.assertEqual(cdr.card_keys({"cases": ["d-home"]}), ["view/d-home"])

    def test_a_folder_without_a_device_report_is_an_error(self):
        empty = os.path.join(self.tmp, "empty")
        os.makedirs(empty)
        code, out = self.run_main(self.make("a"), empty)
        self.assertEqual(code, 2)
        self.assertIn("no device report.json", out)


if __name__ == "__main__":
    unittest.main()

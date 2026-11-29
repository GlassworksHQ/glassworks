"""python3 -m unittest discover -s tools/vitro-parity/test

Combinations and real-shaped dashboards (combos.py): the committed x-* and r-* cases are what the generator makes, each
one Vitro draws has its references, and the 2026-11-28 miss (a card in an island, inside stack-in-card with card_mod)
is among them, drawn for real."""
import json
import os
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
import combos as C  # noqa: E402

PARITY = os.path.dirname(C.CORPUS)


class CombosTest(unittest.TestCase):
    def test_the_committed_cases_are_what_the_generator_makes(self):
        self.assertEqual(C.main(["--check"]), 0, "run python3 tools/vitro-parity/combos.py (and --routes), then refresh the new cases' refs")

    def test_every_case_vitro_draws_has_its_references(self):
        with open(os.path.join(PARITY, "frames.json"), encoding="utf-8") as f:
            frames = [fr["id"] for fr in json.load(f)["frames"]]
        cases = C.with_routes(C.all_cases(), None)
        missing = [f"{fr}/{cid}{ext}" for cid, c in cases.items() if c.get("route", "native") != "frontend"
                   for fr in c.get("frames", frames) for ext in (".png", ".json")
                   if not os.path.isfile(os.path.join(PARITY, "refs", fr, cid + ext))]
        self.assertEqual(missing, [], "tools/vitro-parity/run.sh --refresh --cases <ids>")

    def test_every_container_child_mod_and_theme_is_crossed(self):
        cases = C.combo_cases()
        self.assertEqual(len(cases), len(C.CONTAINERS) * 2 * 2 * 3)
        self.assertEqual(cases["x-stack-in-card-island-cardmod-glass"]["theme"], "Vitro Glass")
        miss = cases["x-stack-in-card-island-cardmod-dark"]
        self.assertTrue(miss["islands"], "an island child is drawn for real")
        self.assertEqual(miss["card"]["type"], "custom:stack-in-card")
        self.assertEqual(miss["card"]["cards"][0]["card_mod"], C.CARD_MOD)
        self.assertFalse(cases["x-stack-in-card-island-cardmod-light"]["dark"])

    def test_the_dashboards_run_on_every_frame(self):
        for cid, case in C.dashboard_cases().items():
            self.assertNotIn("frames", case, cid)
            self.assertIn("view_config", case, cid)


if __name__ == "__main__":
    unittest.main()

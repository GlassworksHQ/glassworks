"""python3 -m unittest discover -s tools/vitro-parity/test

Combinations and real-shaped dashboards (combos.py): the committed x-* and r-* cases are what the generator makes, each
one Vitro draws has its references, and the 2026-11-28 miss (a card in an island, inside stack-in-card with card_mod)
is among them, drawn for real."""
import json
import os
import re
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

    def test_the_census_shapes_are_on_the_s1_and_nest_cards(self):
        cases = C.census_cases()
        self.assertTrue(60 <= len(cases) <= 90, len(cases))
        for cid, case in cases.items():
            self.assertEqual(case["frames"], ["s1"], cid)
            self.assertEqual(case["generated"], C.MARK, cid)
        # The nestings real dashboards use most among the cards Vitro draws: stacks, a grid, a conditional card.
        self.assertLessEqual({"vertical-stack", "horizontal-stack", "grid", "conditional"}, {c["card"]["type"] for c in cases.values()})
        # Rebuilt with the fixture's made-up entities: every image is the fixtures' own.
        text = json.dumps(cases)
        self.assertNotIn("http", text)
        self.assertNotIn("/api/", text)

    def test_the_census_island_shapes_draw_their_islands(self):
        islands = {f"x-census-{s[0]}" for s in C.census_islands()}
        self.assertGreaterEqual(len(islands), 20)
        cases = C.with_routes(C.census_cases(), None)
        for cid, case in cases.items():
            # an island shape is drawn for real, and the strict rule sends it to an island (its stamped route)
            self.assertEqual(case.get("islands", False), cid in islands, cid)
            if cid in islands:
                self.assertEqual(case.get("route"), "island", f"{cid}: run ParityRoutesDumpTest, then combos.py --routes")
        types = {t for cid in islands for t in re.findall(r'"type": "(custom:[^"]+)"', json.dumps(cases[cid]["card"]))}
        self.assertLessEqual({"custom:mushroom-template-card", "custom:mini-graph-card", "custom:mini-media-player", "custom:bar-card",
                              "custom:bubble-card"}, types)
        # The capture's scrub refuses hex that could be part of a MAC, so the rebuilt shapes' colors are digits only.
        added = json.dumps([s[4] for s in C.census_shapes_2() + C.census_islands()])
        self.assertEqual(re.findall(r"#[0-9a-fA-F]{3,8}\b", added), re.findall(r"#[0-9]{3,8}\b", added))

    def test_the_dashboards_run_on_every_frame(self):
        for cid, case in C.dashboard_cases().items():
            self.assertNotIn("frames", case, cid)
            self.assertIn("view_config", case, cid)


if __name__ == "__main__":
    unittest.main()

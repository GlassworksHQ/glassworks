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
        self.assertTrue(80 <= len(cases) <= 110, len(cases))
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
        islands = {f"x-census-{s[0]}" for s in C.census_islands()} | {f"x-census-{s[0]}" for s in C.census_button_cards() if s[6]} | \
            {f"x-census-{s[0]}" for s in C.census_apexcharts()}
        self.assertGreaterEqual(len(islands), 20)
        cases = C.with_routes(C.census_cases(), None)
        for cid, case in cases.items():
            # an island shape is drawn for real, and the strict rule sends it to an island (its stamped route)
            self.assertEqual(case.get("islands", False), cid in islands, cid)
            if cid in islands and cid[len("x-census-"):] in C.NATIVE_SINCE:
                self.assertIsNone(case.get("route"), f"{cid}: Vitro draws it natively now")
            elif cid in islands:
                self.assertEqual(case.get("route"), "island", f"{cid}: run ParityRoutesDumpTest, then combos.py --routes")
        types = {t for cid in islands for t in re.findall(r'"type": "(custom:[^"]+)"', json.dumps(cases[cid]["card"]))}
        self.assertLessEqual({"custom:mushroom-template-card", "custom:mini-graph-card", "custom:mini-media-player", "custom:bar-card",
                              "custom:bubble-card", "custom:apexcharts-card"}, types)
        # The capture's scrub refuses hex that could be part of a MAC, so the rebuilt shapes' colors are digits only.
        added = json.dumps([s[4] for s in C.census_shapes_2() + C.census_islands() + C.census_apexcharts()] +
                           [[s[4], s[7]] for s in C.census_button_cards()])
        self.assertEqual(re.findall(r"#[0-9a-fA-F]{3,8}\b", added), re.findall(r"#[0-9]{3,8}\b", added))

    def test_the_census_button_cards_route_as_their_shapes_and_bring_their_templates(self):
        rows = C.census_button_cards()
        self.assertTrue(15 <= len(rows) <= 20, len(rows))
        cases = C.with_routes(C.census_cases(), None)
        for slug, _n, _dash, _what, card, _fx, islands, templates in rows:
            case = cases[f"x-census-{slug}"]
            self.assertEqual(case.get("route", "native"), "island" if islands and slug not in C.NATIVE_SINCE else "native", f"{slug}: run ParityRoutesDumpTest, then combos.py --routes")
            self.assertIn("custom:button-card", json.dumps(card), slug)
            # every template a card names is in the case's own button_card_templates, as in its dashboard
            named = set(re.findall(r'"template": "([^"]+)"', json.dumps(card)))
            self.assertEqual(named, set(case.get("button_card_templates", {})), slug)
            if templates:
                self.assertEqual(case["button_card_templates"], templates, slug)
        # Natively drawn and island shapes both, the JavaScript-template ones among the islands.
        self.assertGreaterEqual(sum(1 for r in rows if not r[6]), 10)
        js = [r[0] for r in rows if "[[[" in json.dumps(r[4])]
        self.assertGreaterEqual(len(js), 3)
        self.assertTrue(all(r[6] for r in rows if r[0] in js), "a card with JavaScript templates is drawn in an island")
        # One dashboard holds every case's templates: a name means one template.
        seen = {}
        for case in cases.values():
            for name, t in case.get("button_card_templates", {}).items():
                self.assertEqual(seen.setdefault(name, t), t, name)

    def test_dense_statistics_columns_keep_the_one_pixel_stroke_from_the_census(self):
        card = C.census_cases()["x-census-apexcharts-card-statistics-mean-column"]["card"]
        column, line = (card["all_series_config"] | s for s in card["series"])
        self.assertEqual(column["statistics"], {"type": "mean", "period": "5minute"})
        self.assertEqual(column["type"], "column")
        # ApexCharts clamps dense columns to 1 CSS px at both device widths. Equal inset edges
        # make its corner calculation divide by zero and leave almost every path empty (#1431).
        self.assertEqual(column["stroke_width"], 1, "keep the upstream zero-width path case in parity")
        self.assertEqual(line["stroke_width"], 1)

    def test_the_census_apexcharts_shapes_draw_from_the_fixtures_series(self):
        rows = C.census_apexcharts()
        self.assertTrue(10 <= len(rows) <= 15, len(rows))
        cases = C.with_routes(C.census_cases(), None)
        stats = 0
        for slug, _n, _dash, _what, card, fx, in rows:
            case = cases[f"x-census-{slug}"]
            self.assertEqual(card["type"], "custom:apexcharts-card", slug)
            self.assertTrue(case["islands"], slug)
            self.assertEqual(case.get("route"), "island", f"{slug}: run ParityRoutesDumpTest, then combos.py --routes")
            for s in card["series"]:
                e = s["entity"]
                self.assertIn(e, fx["states"], f"{slug}: {e}")
                # A chart over time draws the entity's history: a series in the fixture, not one flat state. A pie,
                # donut or radial bar shows each entity's state alone.
                if card.get("chart_type", "line") in ("line", "scatter"):
                    self.assertIn(e, fx.get("history", {}), f"{slug}: {e} has no history series")
                if "statistics" in s:
                    stats += 1
                    self.assertIn(fx["states"][e]["attributes"].get("state_class"), ("measurement", "total", "total_increasing"), slug)
            # Made-up names only: the House helpers and the matrix's entities.
            self.assertTrue(all(e.startswith(("sensor.house_", "input_boolean.house_")) or e in (C.TEMP, C.POWER)
                                for e in fx["states"]), slug)
        self.assertGreaterEqual(stats, 1, "a shape draws the recorder's statistics")

    def test_the_dashboards_run_on_every_frame(self):
        for cid, case in C.dashboard_cases().items():
            self.assertNotIn("frames", case, cid)
            self.assertIn("view_config", case, cid)


if __name__ == "__main__":
    unittest.main()

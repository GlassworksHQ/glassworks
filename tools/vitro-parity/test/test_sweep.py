"""python3 -m unittest discover -s tools/vitro-parity/test

The branch sweep (sweep.py): the committed s-* cases are what the generator makes from branches.json, each one Vitro
draws has a reference, every arm the source has is either a case or skipped with a reason, and the two misses of
2026-11-28 are among the cases."""
import json
import os
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
import sweep as S  # noqa: E402

PARITY = S.PARITY


class SweepTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.cases, cls.arms = S.plan()
        S.with_routes(cls.cases, None)

    def test_the_committed_cases_are_what_the_generator_makes(self):
        self.assertEqual(S.main(["--check"]), 0, "run python3 tools/vitro-parity/sweep.py (and --routes), then refresh the new cases' refs")

    def test_every_case_vitro_draws_has_its_references(self):
        # A case HA's frontend draws (route frontend), or one whose route alone is checked (an island's), needs none.
        missing = [f"s1/{cid}{ext}" for cid, c in self.cases.items() if c.get("route", "native") == "native"
                   for ext in (".png", ".json") if not os.path.isfile(os.path.join(PARITY, "refs", "s1", cid + ext))]
        self.assertEqual(missing, [], "tools/vitro-parity/run.sh --refresh --cases <ids>")

    def test_every_arm_has_a_case_or_a_reason(self):
        for a in self.arms:
            self.assertTrue(a.get("case") or a.get("skip"), a)
            if a.get("case"):
                self.assertIn(a["case"], self.cases, a)

    def test_every_case_says_which_arms_it_covers(self):
        for cid, c in self.cases.items():
            self.assertTrue(c["branches"], cid)
            self.assertEqual(c["frames"], ["s1"], cid)

    def test_a_field_left_out_is_a_case(self):
        # Mushroom 5.3.0's template card without `icon` draws none; Vitro drew a house (2026-11-28).
        base = self.cases["s-mushroom-template-base"]
        self.assertNotIn("icon", base["card"])
        self.assertIn({"field": "icon", "arm": "unset"}, base["branches"])
        # and an empty one, and the enum values a field is compared with
        self.assertIn("s-mushroom-template-icon-empty", self.cases)
        self.assertIn("s-tile-features_position-inline", self.cases)

    def test_a_committed_route_holds_only_for_the_same_inputs(self):
        # A case whose config or fixture changed under the same id needs a fresh route (ParityRoutesDumpTest).
        old = {"card": {"type": "custom:x"}, "fixture": {"states": {}}, "route": "island"}
        self.assertTrue(S.same_inputs(old, {"card": {"type": "custom:x"}, "fixture": {"states": {}}}))
        self.assertFalse(S.same_inputs(old, {"card": {"type": "custom:x", "icon": "mdi:lamp"}, "fixture": {"states": {}}}))

    def test_tap_behavior_gets_no_case(self):
        for a in self.arms:
            if a["field"] and a["field"].endswith("tap_action"):
                self.assertNotIn("case", a, a)

    def test_a_hand_written_case_with_a_generated_name_is_never_overwritten(self):
        cid = next(iter(self.cases))
        with tempfile.TemporaryDirectory() as d:
            # the bases read hand-written cases from the corpus: give the temporary one a copy of each
            for f in os.listdir(S.CORPUS):
                if not f.startswith(S.PREFIX):
                    with open(os.path.join(S.CORPUS, f), encoding="utf-8") as src, open(os.path.join(d, f), "w", encoding="utf-8") as dst:
                        dst.write(src.read())
            hand = os.path.join(d, cid + ".json")
            with open(hand, "w", encoding="utf-8") as f:
                f.write('{"id": "hand-written"}\n')
            saved = S.CORPUS
            S.CORPUS = d
            try:
                self.assertEqual(S.main([]), 1)
                self.assertEqual(S.main(["--check"]), 1)
            finally:
                S.CORPUS = saved
            with open(hand, encoding="utf-8") as f:
                self.assertEqual(f.read(), '{"id": "hand-written"}\n')

    def test_the_branch_list_names_its_sources_at_their_pins(self):
        with open(S.BRANCHES, encoding="utf-8") as fh:
            b = json.load(fh)
        import importlib.util
        spec = importlib.util.spec_from_file_location("frontend_pin", os.path.join(os.path.dirname(HERE), "frontend_pin.py"))
        fp = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(fp)
        pin = fp.RELEASES[fp.DEFAULT][0]
        self.assertEqual(b["sources"]["frontend"]["ref"], pin, "the frontend pin moved: node tools/vitro-parity/branches.mjs fetch && node tools/vitro-parity/branches.mjs")
        for s in b["sources"].values():
            self.assertRegex(s["commit"], r"^[0-9a-f]{40}$")

    def test_the_branch_list_is_from_the_current_targets_and_pins(self):
        # A card or option made native (native-options.json) or a card pin moved (cards.json) needs a new branch list:
        # node tools/vitro-parity/branches.mjs fetch && node tools/vitro-parity/branches.mjs && python3 tools/vitro-parity/sweep.py
        import hashlib
        with open(S.BRANCHES, encoding="utf-8") as fh:
            inputs = json.load(fh)["inputs"]
        native = os.path.join(os.path.dirname(HERE), "..", "..", "engines", "engine-vitro", "src", "main", "resources", "dev", "glassworks",
                              "engine", "vitro", "compat", "native-options.json")
        for name, path in (("native-options.json", native), ("cards.json", os.path.join(os.path.dirname(HERE), "cards.json"))):
            with open(path, "rb") as fh:
                self.assertEqual(inputs[name], hashlib.sha256(fh.read()).hexdigest(), f"{name} changed since branches.json was written")

    def test_coverage_counts_every_target(self):
        with tempfile.TemporaryDirectory() as d:
            report = os.path.join(d, "report.json")
            with open(report, "w", encoding="utf-8") as fh:
                json.dump({"results": [{"frame": "s1", "case": "s-tile-base", "status": "match"}]}, fh)
            out = os.path.join(d, "coverage.json")
            S.coverage(report, None, out)
            with open(out, encoding="utf-8") as fh:
                cov = json.load(fh)
        self.assertGreater(cov["total"]["found"], 0)
        self.assertGreaterEqual(cov["targets"]["card:tile"]["pass"], 1)

    def test_coverage_merges_the_shards_reports(self):
        # CI's vitro-parity-generated shards each write a report of their own cases; coverage reads them all from the
        # folder they're downloaded to, as one report holding every case would read.
        tile = [a["case"] for a in self.arms if a["target"] == "card:tile" and a.get("case")
                and self.cases[a["case"]].get("route", "native") == "native"]
        tile = sorted(set(tile))[:2]
        results = [{"frame": "s1", "case": c, "status": "match"} for c in tile]

        def cov(d, paths):
            out = os.path.join(d, "coverage.json")
            S.coverage(paths, None, out)
            with open(out, encoding="utf-8") as fh:
                return json.load(fh)

        with tempfile.TemporaryDirectory() as d:
            shards = os.path.join(d, "shards")
            for i, r in enumerate(results):
                os.makedirs(os.path.join(shards, f"vitro-parity-generated-report-{i}", "vitro-parity"))
                with open(os.path.join(shards, f"vitro-parity-generated-report-{i}", "vitro-parity", "report.json"), "w", encoding="utf-8") as fh:
                    json.dump({"results": [r]}, fh)
            whole = os.path.join(d, "report.json")
            with open(whole, "w", encoding="utf-8") as fh:
                json.dump({"results": results}, fh)
            merged, one, first = cov(d, [shards]), cov(d, whole), cov(d, os.path.join(shards, "vitro-parity-generated-report-0", "vitro-parity", "report.json"))
            self.assertEqual(merged, one)
            self.assertGreater(merged["targets"]["card:tile"]["pass"], first["targets"]["card:tile"]["pass"])
        self.assertEqual(S.report_files([os.path.join(d, "none")]), [])


if __name__ == "__main__":
    unittest.main()

"""python3 -m unittest discover -s tools/vitro-parity/test

Transition cases (transitions.py): the committed t-* cases are what the generator makes, each one Vitro draws has its
references, and every card family gets its availability flips and its entity removed and added."""
import json
import os
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
import transitions as T  # noqa: E402

PARITY = os.path.dirname(T.CORPUS)


class TransitionsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.cases = T.with_routes(T.transition_cases(), None)

    def test_the_committed_cases_are_what_the_generator_makes(self):
        self.assertEqual(T.main(["--check"]), 0, "run python3 tools/vitro-parity/transitions.py (and --routes), then refresh the new cases' refs")

    def test_every_case_vitro_draws_has_its_references(self):
        missing = [f"s1/{cid}{ext}" for cid, c in self.cases.items() if c.get("route", "native") == "native"
                   for ext in (".png", ".json") if not os.path.isfile(os.path.join(PARITY, "refs", "s1", cid + ext))]
        self.assertEqual(missing, [], "tools/vitro-parity/run.sh --refresh --cases <ids>")

    def test_the_misses_of_the_review_are_cases(self):
        # Mushroom's "?" badge that stayed after the entity came back, and a number card's controls live while unavailable.
        back = self.cases["t-mushroom-light-unavailable-to-available"]
        (eid, st), = back["transition"]["states"].items()
        self.assertEqual(back["fixture"]["states"][eid]["state"], "unavailable")
        self.assertNotEqual(st["state"], "unavailable")
        down = self.cases["t-mushroom-number-available-to-unavailable"]
        self.assertEqual(next(iter(down["transition"]["states"].values()))["state"], "unavailable")

    def test_every_family_flips_and_comes_and_goes(self):
        families = {cid.rsplit("-", 3)[0] for cid in self.cases if cid.endswith("-added-to-removed")}
        for fam in families:
            self.assertIn(f"{fam}-available-to-unavailable", self.cases)
        self.assertGreater(len(families), 40)

    def test_a_removed_entity_is_null(self):
        c = self.cases["t-tile-added-to-removed"]
        self.assertEqual(list(c["transition"]["states"].values()), [None])
        self.assertNotIn("expect", c) if not c.get("expect") else None


if __name__ == "__main__":
    unittest.main()

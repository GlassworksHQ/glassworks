"""The heavy dashboard fixture Vitro's guardrail tests build (engines/engine-vitro/src/test/resources/clarity) is
Clarity's own dashboard and states, as dashboards.py serves them: a change to either fails here until the fixture is
written again (the command is in HeavyViewGuardrailsTest's header)."""
import json
import os
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
import dashboards as d  # noqa: E402

FIXTURE = os.path.join(HERE, "..", "..", "..", "engines", "engine-vitro", "src", "test", "resources", "clarity")


class VitroFixture(unittest.TestCase):
    def test_the_fixture_is_claritys_dashboard(self):
        with open(os.path.join(FIXTURE, "clarity-lovelace.json")) as f:
            self.assertEqual(json.load(f), json.loads(json.dumps(d.lovelace(d.DASHBOARD))))

    def test_the_fixture_is_claritys_states(self):
        states = {k: {"s": v["state"], "a": v["attributes"], "lc": v["last_changed"]} for k, v in d.states().items()}
        with open(os.path.join(FIXTURE, "clarity-states.json")) as f:
            self.assertEqual(json.load(f), json.loads(json.dumps(states)))


if __name__ == "__main__":
    unittest.main()

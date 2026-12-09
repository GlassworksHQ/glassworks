"""Tests for .agents/skills/vitro-native-dashboard/scripts/audit_vitro_dashboard.py."""
import contextlib
import importlib.util
import io
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
SCRIPT = REPO / ".agents/skills/vitro-native-dashboard/scripts/audit_vitro_dashboard.py"
spec = importlib.util.spec_from_file_location("audit_vitro_dashboard", SCRIPT)
auditor = importlib.util.module_from_spec(spec)
spec.loader.exec_module(auditor)


def run_audit(data: dict) -> tuple[int, str, str]:
    out, err = io.StringIO(), io.StringIO()
    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
        rc = auditor.audit(data)
    return rc, out.getvalue(), err.getvalue()


class AuditVitroDashboardTest(unittest.TestCase):
    def test_plain_native_view_passes(self):
        rc, out, err = run_audit({"views": [{"path": "home", "cards": [{"type": "tile", "entity": "light.lamp"}]}]})
        self.assertEqual(rc, 0)
        self.assertEqual(err, "")
        self.assertIn("-> NATIVE", out)
        self.assertIn("PASS: 100% Vitro-native", out)

    def test_entities_buttons_header_footer_is_native_where_ha_draws_it(self):
        def card(**hf):
            return {"views": [{"path": "home", "cards": [{"type": "entities", "entities": ["light.a"], **hf}]}]}
        rc, out, _ = run_audit(card(header={"type": "buttons", "entities": ["light.a", {"entity": "scene.b", "tap_action": None}]},
                                    footer={"type": "buttons", "entities": [{"entity": "sensor.t", "name": "Temperature"}]}))
        self.assertEqual(rc, 0, out)
        # Where HA's processConfigEntities throws (no list, a single string, an entry without `entity`), HA draws an
        # error card: those, a graph of a light and a picture without an image (HA throws for them too), and a type HA
        # doesn't have, go to HA's frontend.
        for hf in ({"type": "buttons"}, {"type": "buttons", "entities": "light.a"},
                   {"type": "buttons", "entities": [{"name": "Lamp"}]}, {"type": "picture"}, {"type": "custom:banner"},
                   {"type": "graph", "entity": "light.a"}, {"type": "graph", "entity": "sensor.a", "hours_to_show": None},
                   {"type": "graph", "entity": " sensor.a"}):
            rc, out, _ = run_audit(card(footer=hf))
            self.assertEqual(rc, 1, f"{hf}: {out}")
            self.assertIn("TIER 3", out)

    def test_a_picture_url_the_browser_resolves_goes_to_the_frontend(self):
        # A leading space (the browser trims it) and a protocol-relative URL (`//host`, the page's scheme) are resolved
        # by HA's page, not by Vitro's image loader (#1783); a path on HA stays native.
        def card(image):
            return {"views": [{"path": "home", "cards": [{"type": "picture", "image": image}]}]}
        for image in (" /local/a.png", "//example.com/a.png"):
            rc, out, _ = run_audit(card(image))
            self.assertEqual(rc, 1, f"{image!r}: {out}")
            self.assertIn("TIER 3", out)
        rc, out, _ = run_audit(card("/local/a.png"))
        self.assertEqual(rc, 0, out)

    def test_original_states_view_reports_check_on_panel_not_pass_or_tier3(self):
        rc, out, err = run_audit({"views": [{"title": "Overview", "path": "overview", "strategy": {"type": "original-states"}}]})
        self.assertEqual(rc, 2)
        self.assertEqual(err, "")
        self.assertIn("-> CHECK ON PANEL", out)
        self.assertIn("CHECK ON PANEL:", out)
        self.assertNotIn("PASS:", out)
        self.assertNotIn("FAIL:", out)
        self.assertNotIn("TIER 3", out)
        self.assertIn(auditor.ORIGINAL_STATES_NOTE, out)

    def test_original_states_view_ignores_saved_cards_replaced_by_engine(self):
        rc, out, _ = run_audit({
            "views": [{
                "path": "overview",
                "strategy": {"type": "original-states"},
                "cards": [{"type": "custom:apexcharts-card"}],
            }]
        })
        self.assertEqual(rc, 2)
        self.assertIn("Tier1=0 Tier2=0 Tier3=0 -> CHECK ON PANEL", out)
        self.assertNotIn("TIER 3", out)

    def test_original_states_view_with_unsupported_view_option_still_fails(self):
        rc, out, _ = run_audit({
            "views": [{
                "path": "overview",
                "strategy": {"type": "original-states"},
                "footer": {"card": {"type": "markdown", "content": "hi"}},
            }]
        })
        self.assertEqual(rc, 1)
        self.assertIn("-> BOOTS GECKOVIEW", out)
        self.assertIn("footer", out)
        self.assertIn("FAIL:", out)

    def test_mixed_original_states_and_tier3_view_fails_overall(self):
        rc, out, _ = run_audit({
            "views": [
                {"path": "overview", "strategy": {"type": "original-states"}},
                {"path": "charts", "cards": [{"type": "custom:apexcharts-card"}]},
            ]
        })
        self.assertEqual(rc, 1)
        self.assertIn("View 'overview' (masonry): Tier1=0 Tier2=0 Tier3=0 -> CHECK ON PANEL", out)
        self.assertIn("View 'charts' (masonry): Tier1=0 Tier2=0 Tier3=1 -> BOOTS GECKOVIEW", out)
        self.assertIn("FAIL:", out)

    def test_other_view_strategies_still_boot_geckoview(self):
        for strategy in ({"type": "map"}, {"type": "custom:my-strategy"}, "original-states"):
            with self.subTest(strategy=strategy):
                rc, out, _ = run_audit({"views": [{"path": "other", "strategy": strategy}]})
                self.assertEqual(rc, 1)
                self.assertIn("-> BOOTS GECKOVIEW", out)
                self.assertIn("strategy", out)

    def test_dashboard_level_strategy_takes_precedence_over_views(self):
        for data in (
            {"strategy": {"type": "original-states"}},
            {"strategy": {"type": "original-states"}, "views": [{"cards": [{"type": "tile", "entity": "light.a"}]}]},
        ):
            with self.subTest(has_views="views" in data):
                rc, out, err = run_audit(data)
                self.assertEqual(rc, 2)
                self.assertEqual(out, "")
                self.assertIn(auditor.AUTO_GENERATED_DASHBOARD_ERROR, err)


if __name__ == "__main__":
    unittest.main()

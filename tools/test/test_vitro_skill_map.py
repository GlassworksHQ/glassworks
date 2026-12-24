"""The scripts job checks the actual skill and exercises changes to the engine rules."""
import contextlib
import io
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from tools.vitro import generate_skill_map as generator


class VitroSkillMapTest(unittest.TestCase):
    def test_committed_reference_is_current(self):
        self.assertEqual(generator.main(["--check"]), 0, "Run python3 tools/vitro/generate_skill_map.py")

    def test_new_rules_and_nested_reasons_reach_the_reference(self):
        rules = json.loads(generator.OPTIONS.read_text(encoding="utf-8"))
        defs = rules["defs"]
        defs["columnCount"]["range"][1] = 48
        rules["cards"]["example-core"] = {}
        rules["cards"]["custom:example-card"] = {}
        defs["tileFeature"]["cases"]["example-feature"] = {
            "keys": {"type": "any", "style": {"values": ["example-style"]}}
        }
        defs["mushroomChipInner"]["cases"]["example-chip"] = {}
        defs["mushroomChip"]["anyOf"].append({
            "keys": {"type": {"values": ["example-wrapper"]}}, "why": "wrapper reason"
        })
        defs["rowEntity"]["except"].append("example_domain")
        rules["view"]["keys"]["type"]["values"].append("example-view")
        rules["cards"]["example-core"]["why"] = "example | reason"
        rendered = generator.render(generator.MAP.read_text(encoding="utf-8"), rules)
        self.assertIn("`max_columns` (whole numbers from 1 to 48)", rendered)
        for token in ("example-core", "custom:example-card", "example-feature", "example-style",
                      "example-chip", "example-wrapper", "example_domain", "example-view"):
            self.assertIn(f"`{token}`", rendered)
        self.assertIn(r"`cards.example-core.why` | example \| reason", rendered)
        last = len(defs["mushroomChip"]["anyOf"]) - 1
        self.assertIn(f"`defs.mushroomChip.anyOf[{last}].why` | wrapper reason", rendered)

    def test_gap_cases_are_fallbacks_even_through_a_reference(self):
        rules = json.loads(generator.OPTIONS.read_text(encoding="utf-8"))
        defs = rules["defs"]
        defs["missing"] = {"gap": "example fallback"}
        defs["mushroomChipInner"]["cases"]["missing-chip"] = "@missing"
        defs["pictureElement"]["cases"]["missing-element"] = {"gap": "another fallback"}
        rules["cards"]["custom:missing-card"] = "@missing"
        rendered = generator.render(generator.MAP.read_text(encoding="utf-8"), rules)
        _, _, support = rendered.partition("<!-- BEGIN native-options support -->")
        lists, _, _ = support.partition("<!-- END native-options support -->")
        for name in ("missing-chip", "missing-element", "custom:missing-card"):
            self.assertNotIn(name, lists)
        self.assertIn("`defs.missing.gap` | example fallback", rendered)
        self.assertIn("another fallback", rendered)

    def test_card_options_follow_values_references_and_fallback_keys(self):
        rules = json.loads(generator.OPTIONS.read_text(encoding="utf-8"))
        rules["defs"]["exampleArtwork"] = {"values": ["cover", "full-cover"]}
        rules["defs"]["exampleCard"] = {"keys": {
            "artwork": "@exampleArtwork",
            "extra": {"gap": "not drawn"},
            "mode": {"values": ["fit", "fill"]},
            "visible": {"values": [True, False, "true", "false", "0", ""]},
        }}
        rules["cards"]["custom:example"] = "@exampleCard"
        rules["cards"]["example-layout"] = {"by": "layout", "cases": {"row": "@exampleCard"}}
        rendered = generator.render(generator.MAP.read_text(encoding="utf-8"), rules)
        for card in ("custom:example", "example-layout"):
            line = next((line for line in rendered.splitlines() if line.startswith(f"- `{card}`")), "")
            self.assertIn("`artwork: cover | full-cover`", line)
            self.assertIn("`mode: fit | fill`", line)
            self.assertIn('`visible: true | false | "true" | "false" | "0" | ""`', line)
            self.assertIn("`extra` (falls back)", line)
            if card == "example-layout":
                self.assertIn("`layout: row`", line)

    def test_missing_duplicate_and_reversed_markers_fail_clearly(self):
        rules = json.loads(generator.OPTIONS.read_text(encoding="utf-8"))
        current = generator.MAP.read_text(encoding="utf-8")
        for section in ("support", "reasons"):
            start = f"<!-- BEGIN native-options {section} -->"
            end = f"<!-- END native-options {section} -->"
            for name, broken in [
                ("missing", current.replace(start, "")),
                ("duplicate", current + end),
                ("reversed", end + current.replace(end, "")),
            ]:
                with self.subTest(section=section, problem=name):
                    with self.assertRaisesRegex(ValueError, f"native-options {section} markers"):
                        generator.render(broken, rules)

    def test_check_rejects_stale_output_without_rewriting_prose(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(generator, "MAP", Path(tmp) / "map.md"):
            stale = """Introduction
<!-- BEGIN native-options support -->
old list
<!-- END native-options support -->
Migration advice
<!-- BEGIN native-options reasons -->
old reasons
<!-- END native-options reasons -->
Theme example
"""
            generator.MAP.write_text(stale, encoding="utf-8")
            with contextlib.redirect_stderr(io.StringIO()):
                self.assertEqual(generator.main(["--check"]), 1)
            self.assertEqual(generator.MAP.read_text(encoding="utf-8"), stale)
            self.assertEqual(generator.main([]), 0)
            result = generator.MAP.read_text(encoding="utf-8")
            self.assertTrue(result.startswith("Introduction\n"))
            self.assertIn("\nMigration advice\n", result)
            self.assertTrue(result.endswith("\nTheme example\n"))
            self.assertEqual(generator.main(["--check"]), 0)

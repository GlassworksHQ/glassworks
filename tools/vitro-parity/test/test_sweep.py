"""python3 -m unittest discover -s tools/vitro-parity/test

The branch sweep (sweep.py): the committed s-* cases are what the generator makes from branches.json, each one Vitro
draws has a reference, every arm the source has is either a case or skipped with a reason, and the two misses of
2026-11-28 are among the cases."""
import fnmatch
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

    def test_shopping_list_selects_its_own_list_after_navigation(self):
        base = self.cases["s-shopping-list-base"]["card"]
        for arm in ("null", "unset"):
            with self.subTest(arm=arm):
                case = self.cases[f"s-shopping-list-entity-{arm}"]
                expected = {"type": "shopping-list", "item_tap_action": "toggle"}
                if arm == "null":
                    expected["entity"] = None
                self.assertEqual(expected, case["card"])
                self.assertEqual(base, case["warmup_card"])
                self.assertEqual({"todo.chores": "3"}, case["expect"])
        titled = self.cases["s-shopping-list-title-null"]
        self.assertIsNone(titled["card"]["title"])
        self.assertNotIn("warmup_card", titled)

    def test_shopping_list_replay_only_records_the_measured_view(self):
        # A warm visit has one subscription in the target view. Recording from page load
        # would include two more from the lazy upgrade in the first view (#2431).
        for arm in ("null", "unset"):
            cid = f"s-shopping-list-entity-{arm}"
            with open(os.path.join(PARITY, "refs", "s1", cid + ".json"), encoding="utf-8") as ref:
                snapshot = json.load(ref)
            self.assertEqual(["hui-shopping-list-card"], [slot["type"] for slot in snapshot["slots"]])
            item = self.cases[cid]["fixture"]["todo"]["todo.chores"][0]["summary"]
            self.assertIn(item, [text["text"] for text in snapshot["texts"]])
            requests = [call["request"] for call in snapshot["ws"]]
            self.assertEqual(["todo.chores"], [req["entity_id"] for req in requests if req["type"] == "todo/item/subscribe"])

    def assert_null_option(self, card, field):
        with self.subTest(card=card, field=field):
            slug = S.target_slug("card:" + card)
            case = self.cases[f"s-{slug}-{field}-null"]
            self.assertEqual(card, case["card"]["type"])
            self.assertIsNone(case["card"][field])
            self.assertEqual([{"field": field, "arm": "null"}], case["branches"])

    def test_containers_and_multi_entity_cards_keep_explicit_nulls(self):
        fields = {
            "entities": ("color", "title"),
            "glance": ("color", "title"),
            "toggle-group": ("color", "title"),
            "grid": ("title",),
            "history-graph": ("label_position", "title"),
            "logbook": ("name_detail", "title"),
            "calendar": ("add_event_size", "add_event_style", "title"),
            "todo-list": ("entity", "title"),
            "statistic": ("name", "period"),
            "statistics-graph": ("chart_type", "period", "stat_types", "unit"),
        }
        for card, keys in fields.items():
            for field in keys:
                self.assert_null_option(card, field)

    def test_a_field_left_out_is_a_case(self):
        # Mushroom 5.3.0's template card without `icon` draws none; Vitro drew a house (2026-11-28).
        base = self.cases["s-mushroom-template-base"]
        self.assertNotIn("icon", base["card"])
        self.assertIn({"field": "icon", "arm": "unset"}, base["branches"])
        # and an empty one, and the enum values a field is compared with
        self.assertIn("s-mushroom-template-icon-empty", self.cases)
        self.assertIn("s-tile-features_position-inline", self.cases)

    def test_empty_chip_options_exercise_the_label_they_control(self):
        content = self.cases["s-chip-entity-content_info-empty"]["card"]["chips"][0]
        self.assertEqual(content["content_info"], "")
        for arm in ("empty", "empty-list", "reading-lamp", "null"):
            chip = self.cases["s-chip-entity-name-" + arm]["card"]["chips"][0]
            self.assertEqual(chip["content_info"], "name")

    def test_default_chip_names_require_the_device_and_entity_registry(self):
        for cid in ("s-chip-entity-name-null", "s-chip-entity-content_info-name"):
            case = self.cases[cid]
            chip = case["card"]["chips"][0]
            self.assertEqual(chip["content_info"], "name")
            self.assertIsNone(chip.get("name"))
            fixture = case["fixture"]
            self.assertNotIn("friendly_name", fixture["states"][chip["entity"]]["attributes"])
            entry = next(e for e in fixture["entities"] if e["ei"] == chip["entity"])
            device = next(d for d in fixture["devices"] if d["id"] == entry["di"])
            self.assertTrue(device["name"] and entry["en"])

    def test_a_string_field_left_empty_is_a_case(self):
        # #1866: `name:` in YAML is JSON null, which HA's checks read as left out or as set, and Android's optString as
        # the text "null": each string field Vitro claims, on the null axis's targets, gets a case with it null.
        case = self.cases["s-tile-name-null"]
        self.assertIn("name", case["card"])
        self.assertIsNone(case["card"]["name"])
        self.assertEqual(case["branches"], [{"field": "name", "arm": "null"}])
        self.assertIsNone(self.cases["s-row-attribute-suffix-null"]["card"]["entities"][0]["suffix"])
        null_arms = [a for a in self.arms if a["arm"] is None]
        self.assertTrue(null_arms)
        b = json.load(open(S.BRANCHES, encoding="utf-8"))["targets"]
        native = S.load_native_options()
        for a in null_arms:
            # only string fields Vitro claims, never a tap's, and only on the targets NULL_AXIS names
            self.assertIn("string", b[a["target"]]["fields"][a["field"]]["kind"].split("|"), a)
            self.assertIn(a["field"], S.claimed_keys(a["target"], native), a)
            self.assertNotRegex(a["field"], S.BEHAVIOR, a)
            self.assertTrue(any(fnmatch.fnmatchcase(a["target"], g) for g in S.NULL_AXIS), a)
        # a boolean field gets none, nor does a target off the axis
        self.assertNotIn("s-tile-hide_state-null", self.cases)
        self.assertFalse(S.null_arm("card:unlisted", "title", {"kind": "string"}, {"title"}))
        # #1880: the Mushroom cards and chips are on it, the template card's own fields too
        self.assertIsNone(self.cases["s-mushroom-template-primary-null"]["card"]["primary"])
        self.assertIsNone(self.cases["s-chip-entity-content_info-null"]["card"]["chips"][0]["content_info"])

    def test_clock_and_date_cards_keep_explicit_null_options(self):
        # #1880: leave the clock digital, where the analog-only options must have no effect.
        for card, extra in (("clock", ("clock_style", "face_style", "ticks", "seconds_motion")), ("date", ())):
            for field in ("title", "time_zone", "date_format", f"{card}_size", *extra):
                with self.subTest(card=card, field=field):
                    case = self.cases[f"s-{card}-{field}-null"]
                    self.assertEqual({"type": card, field: None}, case["card"])
                    self.assertEqual([{"field": field, "arm": "null"}], case["branches"])

    def test_mini_media_player_keeps_explicit_null_options(self):
        # The card spreads config over its defaults. A present null and an omitted key can take different paths.
        for field in ("artwork", "entity", "icon", "info", "name", "replace_mute", "source"):
            with self.subTest(field=field):
                case = self.cases[f"s-mini-media-player-{field}-null"]
                self.assertEqual("custom:mini-media-player", case["card"]["type"])
                self.assertIsNone(case["card"][field])
                self.assertEqual([{"field": field, "arm": "null"}], case["branches"])

    def test_entity_cards_get_explicit_nulls_for_their_string_options(self):
        # #1880: keep the key in the config, even when it is required (entity) or has a default (unit).
        extra = {
            "light": ("icon",),
            "weather-forecast": ("forecast_type",),
            "gauge": ("attribute", "unit"),
            "sensor": ("graph", "icon", "unit"),
            "entity-button": ("color", "icon", "icon_height"),
        }
        for card in ("light", "thermostat", "humidifier", "alarm-panel", "media-control", "weather-forecast",
                     "gauge", "sensor", "plant-status", "entity-button"):
            for field in ("entity", "name", *extra.get(card, ())):
                self.assert_null_option(card, field)

    def test_home_cards_keep_explicit_null_options(self):
        # Required keys (entity, content, summary) need a real null too, even if HA rejects the card.
        fields = {
            "alert": ("entity", "icon", "name", "alert_color", "clear_color"),
            "empty-state": ("content", "icon", "icon_color", "title"),
            "home-summary": ("summary",),
            "shortcut": ("color", "description", "icon", "label"),
        }
        for card, keys in fields.items():
            for key in keys:
                with self.subTest(card=card, field=key):
                    case = self.cases[f"s-{card}-{key}-null"]
                    self.assertEqual(card, case["card"]["type"])
                    self.assertIsNone(case["card"][key])
                    self.assertEqual([{"field": key, "arm": "null"}], case["branches"])

    def test_webpage_and_community_cards_keep_explicit_null_options(self):
        fields = {
            "iframe": ("allow", "aspect_ratio", "title", "url"),
            "custom:auto-entities": ("card_param", "unique"),
            "custom:stack-in-card": ("mode", "title"),
        }
        for card, keys in fields.items():
            for field in keys:
                self.assert_null_option(card, field)

    def test_layout_card_keeps_octobers_columns_for_omitted_and_null_layout_types(self):
        arms = [a for a in self.arms if a["target"] == "card:custom:layout-card" and a["field"] == "layout_type"
                and a["arm"] in ("$unset", None)]
        self.assertCountEqual([a["arm"] for a in arms], ["$unset", None])
        for arm in arms:
            self.assertNotIn("case", arm)
            self.assertIn("#3369", arm["skip"])

    def test_energy_cards_keep_explicit_null_options(self):
        for resource in ("carbon-consumed", "grid-neutrality", "self-sufficiency", "solar-consumed"):
            self.assert_null_option(f"energy-{resource}-gauge", "collection_key")
        for field in ("collection_key", "opening_direction", "vertical_opening_direction"):
            self.assert_null_option("energy-date-selection", field)
        for card in ("energy-devices-detail-graph", "energy-devices-graph", "energy-distribution",
                     "energy-gas-graph", "energy-grid-balance", "energy-solar-graph", "energy-sources-table",
                     "energy-usage-graph", "energy-water-graph", "power-sources-graph"):
            for field in ("collection_key", "title"):
                self.assert_null_option(card, field)
        for card in ("energy-sankey", "power-sankey", "water-flow-sankey", "water-sankey"):
            for field in ("collection_key", "layout", "title"):
                self.assert_null_option(card, field)

    def test_tile_features_keep_explicit_null_options(self):
        fields = {
            "button": ("action_name",),
            "fan-speed": ("style",),
            "light-color": ("controls",),
            "numeric-input": ("style",),
            "precipitation-forecast": ("color", "forecast_type", "precipitation_type"),
            "target-humidity": ("style",),
            "target-temperature": ("style",),
            "temperature-forecast": ("color", "forecast_type"),
            "timer-presets": ("style",),
            "update-actions": ("backup",),
        }
        for feature, options in fields.items():
            for field in options:
                with self.subTest(feature=feature, field=field):
                    case = self.cases[f"s-feature-{feature}-{field}-null"]
                    self.assertEqual([{"type": feature, field: None}], case["card"]["features"])
                    self.assertEqual([{"field": field, "arm": "null"}], case["branches"])

    def test_area_and_markdown_keep_explicit_null_options(self):
        # #1880: area and content replace the base fixture's required values.
        fields = {
            "area": ("area", "aspect_ratio", "color", "display_type", "features_position", "name", "navigation_path"),
            "markdown": ("content", "entity_ids", "title"),
        }
        for card, options in fields.items():
            for field in options:
                self.assert_null_option(card, field)

    def test_picture_cards_keep_explicit_null_options(self):
        # #1880: a blank image key must reach the card, even if the base fixture supplies an image.
        shared = ("entity", "camera_image", "aspect_ratio", "fit_mode")
        fields = {
            "picture": ("alt_text", "image_entity"),
            "picture-elements": ("aspect_ratio",),
            "picture-entity": (*shared, "name"),
            "picture-glance": (*shared, "title"),
        }
        for card, options in fields.items():
            for field in ("image", *options):
                with self.subTest(card=card, field=field):
                    case = self.cases[f"s-{card}-{field}-null"]
                    self.assertEqual(card, case["card"]["type"])
                    self.assertIsNone(case["card"][field])
                    self.assertEqual([{"field": field, "arm": "null"}], case["branches"])

    def test_a_committed_route_holds_only_for_the_same_inputs(self):
        # A case whose config or fixture changed under the same id needs a fresh route (ParityRoutesDumpTest).
        old = {"card": {"type": "custom:x"}, "fixture": {"states": {}}, "route": "island"}
        self.assertTrue(S.same_inputs(old, {"card": {"type": "custom:x"}, "fixture": {"states": {}}}))
        self.assertFalse(S.same_inputs(old, {"card": {"type": "custom:x", "icon": "mdi:lamp"}, "fixture": {"states": {}}}))
        # Nor its own theme variables (#3438).
        self.assertFalse(S.same_inputs(old, {"card": {"type": "custom:x"}, "fixture": {"states": {}}, "theme_vars": {"row-height": "64px"}}))

    def test_an_arm_from_the_sample_tables_draws_something_its_control_doesnt(self):
        # A sample value that takes a path drawing what the base draws (a state_filter keyed on a state the card's
        # entity isn't in, sensor limits without `graph: line`) counts its arm as covered while nothing tests it
        # (2026-12-02). Each such case's reference must differ from its control's: the same config without the field.
        # The cases RECAPTURE.txt lists have stale references until the capture host takes them again.
        stale = set()
        recapture = os.path.join(os.path.dirname(HERE), "RECAPTURE.txt")
        if os.path.isfile(recapture):
            with open(recapture, encoding="utf-8") as fh:
                stale = {line.strip() for line in fh if line.strip()}
        same = [(c, ctrl) for c, ctrl in S.unchanged_drawings(self.cases, self.arms) if c not in stale and ctrl not in stale]
        self.assertEqual(same, [], "each draws what its control draws: give the sample a path that changes the drawing "
                                   "(FIELD_WITH, FIELD_CONTEXT, FIELD_ENTITIES), or leave the arm skipped with why (NO_SAMPLE)")

    def test_every_arm_from_the_sample_tables_names_a_control(self):
        for a in self.arms:
            if a.get("control"):
                self.assertIn(a["control"], self.cases, a)
        # an arm that only makes sense next to another field compares with the field left out, drawn with it too
        attr = next(a for a in self.arms if a["target"] == "card:custom:bubble-card" and a["field"] == "show_attribute" and a.get("control"))
        self.assertEqual(self.cases[attr["control"]]["card"].get("attribute"), "brightness")
        self.assertNotIn("show_attribute", self.cases[attr["control"]]["card"])

    def test_same_drawing_looks_past_the_hosts_fonts_only(self):
        # Two references whose pixels differ only inside a text box draw the same; a pixel outside one, or another
        # text, doesn't. The second PNG of each pair is written with PNG's Sub filter, so the decoder's unfiltering
        # is what makes it equal.
        import struct
        import zlib

        def png(path, rows, sub=False):
            raw = b""
            for r in rows:
                if sub:
                    raw += b"\x01" + bytes([r[0]]) + bytes((r[i] - r[i - 1]) & 255 for i in range(1, len(r)))
                else:
                    raw += b"\x00" + bytes(r)
            chunk = lambda k, d: struct.pack(">I", len(d)) + k + d + struct.pack(">I", zlib.crc32(k + d))  # noqa: E731
            with open(path, "wb") as fh:
                fh.write(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", len(rows[0]), len(rows), 8, 0, 0, 0, 0))
                         + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b""))

        def ref(d, cid, rows, text="Kitchen Pendant", w=4, sub=False, clipped=False):
            png(os.path.join(d, cid + ".png"), rows, sub)
            with open(os.path.join(d, cid + ".json"), "w", encoding="utf-8") as fh:
                json.dump({"viewport": {"density": 1}, "clip": {"x": 0, "y": 0, "width": 40, "height": 20},
                           "slots": [{"x": 0, "y": 0, "w": 40, "h": 20}],
                           "texts": [{"slot": 0, "text": text, "x": 10, "y": 10, "w": w, "h": 4, "size": 13, "weight": 600,
                                     "clipped": clipped}]}, fh)

        base = [[(x * 7 + y) & 255 for x in range(40)] for y in range(20)]
        in_text = [r[:] for r in base]
        in_text[11][12] ^= 255
        outside = [r[:] for r in base]
        outside[2][30] ^= 255
        with tempfile.TemporaryDirectory() as d:
            ref(d, "a", base)
            ref(d, "b", in_text, w=5, sub=True)
            ref(d, "c", outside, sub=True)
            ref(d, "e", base, text="Kitchen Pendant 66 %")
            self.assertTrue(S.same_drawing(d, "a", "b"))
            self.assertFalse(S.same_drawing(d, "a", "c"))
            self.assertFalse(S.same_drawing(d, "a", "e"))
            # the same text, cut on its line where the other wraps: only the boxes differ, and still not the same
            ref(d, "f", base, clipped=True)
            self.assertFalse(S.same_drawing(d, "a", "f"))

    def test_no_case_id_reads_as_a_mac_fragment(self):
        # The capture scrubs MAC fragments from what it records (lib/scrub.mjs), the case id among them: a generated id
        # holding one ("s-gauge-segments-db4437…" from a color) is refused at capture time, so none may.
        import re
        with open(os.path.join(os.path.dirname(HERE), "lib", "scrub.mjs"), encoding="utf-8") as fh:
            m = re.search(r"^const MAC_FRAGMENT = /(.+)/([a-z]*);$", fh.read(), re.M)
        mac = re.compile(m.group(1), re.I if "i" in m.group(2) else 0)
        self.assertTrue(mac.search("s-gauge-segments-from-0-color-db4437"))
        self.assertEqual([cid for cid in self.cases if mac.search(cid)], [])

    def test_a_sample_entity_joins_the_fixture_by_its_whole_id(self):
        # The sample switch joins a case's fixture when a value names it: as a whole string, not as part of a longer
        # id that starts with it.
        self.assertEqual(S.named_entities({"badges": [{"entity": S.F_SWITCH}]}), [("switch", "on")])
        self.assertEqual(S.named_entities(S.F_SWITCH + "_2"), [])
        self.assertEqual(S.named_entities(f"{{{{ states('{S.F_SWITCH}') }}}}"), [])
        heading = self.cases["s-heading-badges-type-entity-entity-switch-switch-on"]
        self.assertIn(S.F_SWITCH, heading["fixture"]["states"])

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

    def test_the_branch_list_is_from_the_current_upstream_pins(self):
        # A card pin moved (cards.json) needs a new branch list (native-options.json is Vitro-side, never an input):
        # node tools/vitro-parity/branches.mjs fetch && node tools/vitro-parity/branches.mjs && python3 tools/vitro-parity/sweep.py
        import hashlib
        with open(S.BRANCHES, encoding="utf-8") as fh:
            branches = json.load(fh)
        inputs = branches["inputs"]
        self.assertEqual(set(inputs.keys()), {"cards.json"})
        with open(os.path.join(os.path.dirname(HERE), "cards.json"), "rb") as fh:
            self.assertEqual(inputs["cards.json"], hashlib.sha256(fh.read()).hexdigest(), "cards.json changed since branches.json was written")
        for tid, target in branches["targets"].items():
            for fname, field in target.get("fields", {}).items():
                self.assertNotIn("claimed", field, f"{tid}.{fname} must not embed claimed in branches.json")

    def test_claimed_keys_matches_native_options_semantics(self):
        # Synthetic schema covering direct keys, @def indirection, cases, anyOf, and (entity:sensor) -> (entity).
        synth = {
            "cards": {
                "demo": {
                    "keys": {"entity": "any"},
                    "anyOf": ["@shared", {"cases": {"a": {"keys": {"alpha": "any"}}, "b": "@branchB"}}],
                },
            },
            "defs": {
                "shared": {"keys": {"icon": "any"}},
                "branchB": {"keys": {"beta": "any"}},
                "rowConfig": {"cases": {"(entity)": "@entityRow", "divider": {"keys": {"style": "any"}}}},
                "entityRow": {"anyOf": [{"keys": {"entity": "any", "name": "any"}}, "@shared"]},
                "tileFeature": {"cases": {"numeric-input": {"keys": {"style": "any"}}}},
                "mushroomChipInner": {"cases": {"entity": {"keys": {"entity": "any", "icon": "any"}}}},
            },
        }
        self.assertEqual(S.claimed_keys("card:demo", synth), {"entity", "icon", "alpha", "beta"})
        self.assertEqual(S.claimed_keys("row:(entity)", synth), {"entity", "name", "icon"})
        self.assertEqual(S.claimed_keys("row:(entity:sensor)", synth), {"entity", "name", "icon"})
        self.assertEqual(S.claimed_keys("row:divider", synth), {"style"})
        self.assertEqual(S.claimed_keys("feature:numeric-input", synth), {"style"})
        self.assertEqual(S.claimed_keys("chip:entity", synth), {"entity", "icon"})
        self.assertEqual(S.claimed_keys("card:missing", synth), set())

        # Real native-options.json semantics.
        tile_claimed = S.claimed_keys("card:tile")
        self.assertIn("entity", tile_claimed)
        self.assertIn("icon", tile_claimed)
        self.assertIn("features_position", tile_claimed)
        self.assertNotIn("not_a_real_option", tile_claimed)
        gauge_claimed = S.claimed_keys("card:gauge")
        self.assertIn("min", gauge_claimed)
        self.assertNotIn("color", gauge_claimed)
        self.assertEqual(S.claimed_keys("row:(entity:sensor)"), S.claimed_keys("row:(entity)"))
        self.assertIn("style", S.claimed_keys("feature:numeric-input"))
        self.assertIn("entity", S.claimed_keys("chip:entity"))

    def test_sweep_plan_marks_claimed_fields_from_native_options(self):
        tile_icon = [a for a in self.arms if a["target"] == "card:tile" and a["field"] == "icon"]
        self.assertTrue(tile_icon)
        self.assertTrue(all(a["claimed"] is True for a in tile_icon))
        gauge_color = [a for a in self.arms if a["target"] == "card:gauge" and a["field"] == "color"]
        self.assertTrue(gauge_color)
        self.assertTrue(all(a["claimed"] is False for a in gauge_color))

        # Claiming a string option adds just its null case. All source arms keep their original cases.
        self.assertNotIn("s-gauge-color-null", self.cases)
        with open(S.NATIVE_OPTIONS, encoding="utf-8") as fh:
            modified = json.load(fh)
        modified["cards"]["gauge"]["keys"]["color"] = "any"
        mod_cases, mod_arms = S.plan(native=modified)
        mod_gauge_color = [a for a in mod_arms if a["target"] == "card:gauge" and a["field"] == "color"]
        self.assertTrue(mod_gauge_color)
        self.assertTrue(all(a["claimed"] is True for a in mod_gauge_color))
        S.with_routes(mod_cases, None)
        added = mod_cases.pop("s-gauge-color-null")
        self.assertIsNone(added["card"]["color"])
        self.assertEqual(mod_cases, self.cases)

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

    def test_coverage_counts_the_null_axis_apart_from_the_source_arms(self):
        # #1866's null arms are the sweep's own, not branches.json's: "Arms found" stays what the source has, and the
        # null arms get their own columns.
        with tempfile.TemporaryDirectory() as d:
            report = os.path.join(d, "report.json")
            with open(report, "w", encoding="utf-8") as fh:
                json.dump({"results": [{"frame": "s1", "case": "s-tile-name-null", "status": "match"}]}, fh)
            out = os.path.join(d, "coverage.json")
            md = S.coverage(report, None, out)
            with open(out, encoding="utf-8") as fh:
                cov = json.load(fh)
        b = json.load(open(S.BRANCHES, encoding="utf-8"))["targets"]["card:tile"]
        tile = cov["targets"]["card:tile"]
        self.assertEqual(tile["found"], sum(len(f["arms"]) for f in b["fields"].values()))
        nulls = [a for a in self.arms if a["target"] == "card:tile" and a["arm"] is None]
        self.assertEqual(tile["null"], len(nulls))
        self.assertEqual(tile["nullMatch"], 1)
        self.assertEqual(cov["total"]["null"], len([a for a in self.arms if a["arm"] is None]))
        self.assertIn("Null arms", md)

    def test_coverage_merges_the_shards_reports(self):
        # CI's vitro-parity-generated shards each write a report of their own cases; coverage reads them all from the
        # folder they're downloaded to, as one report holding every case would read.
        # (the source's arms: a null arm's pass counts in its own column)
        tile = [a["case"] for a in self.arms if a["target"] == "card:tile" and a.get("case") and a["arm"] is not None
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

"""Tests for .agents/skills/vitro-native-dashboard/scripts/audit_vitro_dashboard.py."""
import contextlib
import importlib.util
import io
import json
import re
import tempfile
import time
import unittest
import unittest.mock
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
SCRIPT = REPO / ".agents/skills/vitro-native-dashboard/scripts/audit_vitro_dashboard.py"
OTHERS = r"  (?:HA PAGE|BROWSER VIEW)  "
spec = importlib.util.spec_from_file_location("audit_vitro_dashboard", SCRIPT)
auditor = importlib.util.module_from_spec(spec)
spec.loader.exec_module(auditor)


def run_audit(data: dict) -> tuple[int, str, str]:
    out, err = io.StringIO(), io.StringIO()
    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
        rc = auditor.audit(data)
    return rc, out.getvalue(), err.getvalue()


class AuditVitroDashboardTest(unittest.TestCase):
    def test_a_card_of_a_newer_home_assistant_says_so(self):
        for kind, noted in (("heat-devices-graph", True), ("energy-heat-graph", True), ("energy-devices-graph", False)):
            rc, out, _ = run_audit({"views": [{"path": "home", "cards": [{"type": kind}]}]})
            self.assertEqual(rc, 0, out)
            self.assertEqual("needs Home Assistant 2027.1" in out, noted, out)

    def test_markdown_alerts_and_task_lists_stay_native(self):
        """The same texts as CompatCheckerTest and vitroCompat.test.ts."""
        def code(content):
            return run_audit({"views": [{"cards": [{"type": "markdown", "content": content}]}]})[0]
        for kind in ("NOTE", "TIP", "IMPORTANT", "WARNING", "CAUTION", "note", "Warning"):
            for text in (f"> [!{kind}]\n> Door open", f"Hi\n\n>[!{kind}] Door open", f"- a\n    > [!{kind}]\n    > b", f"1. > [!{kind}]"):
                self.assertEqual(0, code(text), text)
        for text in ("> hi [!NOTE]", "> **[!NOTE]**", ">\n> [!NOTE]", "> # [!TIP]", "> > [!NOTE]", "- a\n\n  > [!NOTE]"):
            self.assertEqual(0, code(text), text)
        for text in ("- [ ] Filters", "* [x] Filters", "1. [X] Filters", "- a\n    - [ ] b", "> - [ ] b",
                     "- ```\n  literal\n  ```\n\n- [ ] real", "> ```\n> a\n\n- [ ] b", "1) [x] b", "a\n- [ ] b", "> a\n2) [ ] b"):
            self.assertEqual(0, code(text), text)
        for text in ("```\n> [!NOTE]\n- [ ] a\n```", "~~~ md\n> [!NOTE]\n~~~", "````\n```\n> [!NOTE]\n````", "    > [!NOTE]\n    - [ ] a",
                     "[!NOTE] no quote", "> [!HINT]", "> a quote", "- [link](/a)", "- []", "a - [ ] b", "[ ] a",
                     "```\n    ```\n- [ ] a\n```", "> ```\n> - [ ] a\n> ```", "- ```\n  - [ ] a\n  ```", "> a\n>\n> [!NOTE]", "> a\n> [!NOTE]",
                     "> - [!NOTE]", "- [ ]", "a\n2. [ ] b", "- - -", "* a\n\n      - [ ] code"):
            self.assertEqual(0, code(text), text)

    @staticmethod
    def template_cases():
        return json.loads((REPO / "site/src/lib/vitroTemplateCases.json").read_text(encoding="utf-8"))

    def run_text(self, text: str):
        """The script on a dashboard from stdin: its exit code and what it prints."""
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err), self.assertRaises(SystemExit) as ex, \
             unittest.mock.patch("sys.stdin", io.StringIO(text, newline="")), unittest.mock.patch("sys.argv", ["audit", "-"]):
            auditor.main()
        return ex.exception.code, out.getvalue(), err.getvalue()

    def test_plain_dashboards_mistakes_and_what_is_missing(self):
        """The same texts as vitroCompat.test.ts. The script doesn't fill in a template: it says how to get the finished one."""
        cases = self.template_cases()
        for case in cases["cases"] + [{**c, "template": auditor.template_line(c["yaml"])} for c in cases["fill"] + cases["fail"]]:
            with self.subTest(case=case["what"]):
                rc, out, err = self.run_text(case["yaml"])
                if "template" in case:
                    self.assertEqual(2, rc)
                    self.assertIn(auditor.template_error(case["template"]), err)
                    self.assertIn(auditor.EXPORT_COMMAND, err)
                elif "error" in case:
                    self.assertEqual(2, rc)
                    self.assertIn("error: can't read this as YAML: ", err)
                elif "unchecked" in case:
                    self.assertEqual(2, rc)
                    self.assertIn(f"aren't in this file: {', '.join(case['unchecked'])}.", out)
                    self.assertNotIn("-> ALL DRAWN BY VITRO", out)
                else:
                    self.assertEqual((0, ""), (rc, err))

    def test_the_sites_filled_in_texts_are_jinja2s(self):
        """vitroCompat.test.ts holds MiniJinja to the same texts."""
        import jinja2

        # lovelace_gen's jinja2 doesn't escape, and YAML isn't HTML
        plain = jinja2.Environment(loader=jinja2.FunctionLoader(lambda name: ""), autoescape=jinja2.select_autoescape(default_for_string=False))
        plain.filters["fromjson"] = json.loads
        for case in self.template_cases()["fill"]:
            with self.subTest(case=case["what"]):
                self.assertEqual(case["filled"], plain.from_string(case["yaml"]).render(_global={}))

    def test_follows_an_include_only_inside_the_dashboards_own_folder(self):
        with tempfile.TemporaryDirectory() as td:
            home = Path(td) / "home"
            (home / "cards").mkdir(parents=True)
            (Path(td) / "outside.yaml").write_text("type: custom:outside-card\n", encoding="utf-8")
            (home / "secrets.yaml").write_text("type: hunter2\n", encoding="utf-8")
            (home / "cards/tile.yaml").write_text("type: tile\nentity: light.a\ntap_action: !include tap.yaml\n", encoding="utf-8")
            (home / "cards/tap.yaml").write_text("action: more-info\n", encoding="utf-8")
            (home / "cards/made.yaml").write_text("# lovelace_gen\ntype: tile\nentity: light.b\n", encoding="utf-8")
            (home / "cards/itself.yaml").write_text("type: vertical-stack\ncards: [!include itself.yaml]\n", encoding="utf-8")
            dash = home / "dash.yaml"

            def read(*names):
                dash.write_text("views:\n  - cards:\n" + "".join(f"      - !include {n}\n" for n in names), encoding="utf-8")
                data, file = auditor.read_dashboard(str(dash))
                return data["views"][0]["cards"], file.unchecked

            tile = {"type": "tile", "entity": "light.a", "tap_action": {"action": "more-info"}}
            self.assertEqual(([tile], []), read("cards/tile.yaml"))
            missing = ["../outside.yaml", str(Path(td) / "outside.yaml"), "secrets.yaml", "cards/none.yaml", "cards/made.yaml"]
            cards, unchecked = read(*missing)
            self.assertEqual([f"!include {n}" for n in missing], unchecked)
            self.assertNotIn("hunter2", str(cards))
            self.assertEqual(["!include itself.yaml"], read("cards/itself.yaml")[1])
            (home / "cards/latin.yaml").write_bytes("type: markdown\ncontent: caf\u00e9\n".encode("latin-1"))
            self.assertEqual(["!include cards/latin.yaml"], read("cards/latin.yaml")[1])
            with unittest.mock.patch.object(Path, "read_text", side_effect=PermissionError("no access")):
                self.assertEqual("!include cards/tap.yaml", auditor.DashboardFile(dash)._include(home, "cards/tap.yaml", 0))
            for bad in (home / "cards/latin.yaml", home / "nowhere.yaml", home):
                err = io.StringIO()
                with self.subTest(bad=bad.name), contextlib.redirect_stderr(err), self.assertRaises(SystemExit) as ex:
                    auditor.read_dashboard(str(bad))
                self.assertEqual(2, ex.exception.code)
                self.assertTrue(err.getvalue().startswith("error: can't read "))
            with unittest.mock.patch.object(auditor, "MAX_INCLUDED_CHARS", 100):
                self.assertEqual(["!include cards/tile.yaml"], read(*["cards/tile.yaml"] * 3)[1])

    def test_empty_views_route_only_the_cards_ha_shows(self):
        path = REPO / "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/native-options-cases.json"
        for case in json.loads(path.read_text(encoding="utf-8"))["views"]:
            if case["what"].startswith("#5210:"):
                with self.subTest(case=case["what"]):
                    rc, out, _ = run_audit({"views": [case["view"]]})
                    self.assertEqual(0 if case["route"] == "native" else 1, rc, out)

    def test_unread_options_and_button_elements_match_engine(self):
        path = REPO / "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/native-options-cases.json"
        for case in json.loads(path.read_text(encoding="utf-8"))["cards"]:
            if case["what"].startswith("#5565:"):
                with self.subTest(case=case["what"]):
                    rc, out, _ = run_audit({"button_card_templates": case.get("templates", {}), "views": [{"cards": [case["card"]]}]})
                    self.assertEqual(0 if case["route"] == "native" else 1, rc, out)
                    self.assertEqual(case["route"] == "frontend", "HA PAGE" in out, out)
                    if "reason" in case:
                        self.assertIn(case["reason"], out)

    def test_layout_card_grids_match_engine_and_chromium(self):
        compat = REPO / "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat"
        cases = json.loads((compat / "native-options-cases.json").read_text(encoding="utf-8"))
        for case in cases["cards"] + cases["views"]:
            if case["what"].startswith("#5568:"):
                with self.subTest(case=case["what"]):
                    rc, out, _ = run_audit({"views": [case.get("view") or {"cards": [case["card"]]}]})
                    self.assertEqual(0 if case["route"] == "native" else 1, rc, out)
                    if "reason" in case:
                        self.assertIn(case["reason"], out)
        for case in json.loads((compat / "layout-grid-cases.json").read_text(encoding="utf-8"))["places"]:
            with self.subTest(grid=case["what"]):
                areas = auditor._parse_area_info(case.get("areas"))
                rows = max(case.get("rows", 0), areas[3] if areas else 0)
                columns = max(case.get("cols", 0), areas[0] if areas else 0)
                placed, _, _, width = auditor._place_in_grid(areas[2] if areas else {}, columns, rows, [auditor._grid_lines(c)[0] for c in case["cards"]])
                self.assertEqual(case["cells"], [list(p) for p in placed])
                self.assertEqual(case["size"][1], width)

    def test_only_a_gap_that_counts_is_noted(self):
        both = {"grid-row-gap": "4px", "grid-column-gap": "4px"}
        for layout, noted in (({"grid-gap": "var(--g)"}, True), ({"grid-gap": "var(--g)", **both}, False), ({**both, "grid-gap": "var(--g)"}, True),
                              ({"grid-gap": "var(--g)", "grid-row-gap": "4px"}, True),
                              ({**both, "mediaquery": {"(max-width: 800px)": {"grid-row-gap": "var(--g)", "grid-gap": "2px"}}}, False),
                              ({**both, "mediaquery": {"(max-width: 800px)": {"grid-row-gap": "var(--g)"}}}, True)):
            with self.subTest(layout=layout):
                _, out, _ = run_audit({"views": [{"type": "custom:grid-layout", "layout": layout, "cards": []}]})
                self.assertEqual(noted, "if the variable in one of the grid's gaps" in out, out)

    def test_markdown_alert_cases_match_engine(self):
        path = REPO / "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/native-options-cases.json"
        for case in json.loads(path.read_text(encoding="utf-8"))["cards"]:
            if case["what"].startswith(("#4571:", "#5017:")):
                rc, out, _ = run_audit({"views": [{"cards": [case["card"]]}]})
                self.assertEqual(0 if case["route"] == "native" else 1, rc, case["what"])
                if rc:
                    self.assertNotIn("ha-alert", out)
                    self.assertIn("video", out)

    def test_rows_that_dont_ask_for_their_confirmation_are_noted(self):
        sure = {"text": "Sure?"}
        asking = [{"entity": f"{d}.a", "confirmation": sure} for d in ("script", "scene", "button", "input_button", "lock")]
        self.assertEqual(auditor.confirmation_notes({"entities": asking}), [])
        notes = auditor.confirmation_notes({"entities": ["sun.sun", {"entity": "switch.pump", "confirmation": sure},
                                                       {"type": "conditional", "row": {"entity": "switch.pump", "confirmation": True}},
                                                       {"type": "button", "entity": "scene.a", "confirmation": True},
                                                       {"entity": "switch.pump", "confirmation": False}]})
        self.assertEqual([n.split(":")[0] for n in notes], ["`entities[1]`", "`entities[2].row`", "`entities[3]`"])
        for kind in ("lock-entity", "script-entity", "scene-entity", "button-entity", "input-button-entity", "custom:acme-row"):
            self.assertEqual(auditor.confirmation_notes({"entities": [{"type": kind, "entity": "lock.a", "confirmation": True}]}), [], kind)
        self.assertEqual(len(auditor.confirmation_notes({"entities": [{"type": "custom:slider-entity-row", "entity": "light.a", "confirmation": True}]})), 1)
        warnings = []
        auditor.walk_card({"type": "entities", "entities": [{"entity": "switch.pump", "confirmation": sure}]}, "v/card[0]",
                        {"tier1": 0, "tier2": 0, "tier3": 0}, [], warnings)
        self.assertEqual(len(warnings), 1)
        self.assertIn("Home Assistant doesn't ask", warnings[0])

    def test_host_classes_end_at_the_card(self):
        for selector in (":host(.hero)", ":host(.hero.warn) ha-card", ":host(.hero)>ha-card", ":host(.hero) > ha-card"):
            with self.subTest(selector=selector):
                card = {"type": "custom:button-card", "card_mod": {"class": "hero warn", "style": selector + " { opacity: .5 }"}}
                self.assertIsNone(auditor.card_mod_reason(card, card["type"]))
                card["card_mod"]["style"] = selector + " .label { opacity: .5 }"
                self.assertIsNotNone(auditor.card_mod_reason(card, card["type"]))

    def test_iframe_errors_do_not_open_an_island(self):
        for options, expected in [({}, "-> ALL DRAWN BY VITRO"), ({"url": None}, "-> ALL DRAWN BY VITRO"),
                                  ({"url": ""}, "  HA PAGE  "), ({"url": "/history"}, "  HA PAGE  "),
                                  ({"url": "https://example.com/"}, "  BROWSER VIEW  ")]:
            with self.subTest(options=options):
                _, out, _ = run_audit({"views": [{"cards": [{"type": "iframe", **options}]}]})
                self.assertIn(expected, out)

    def test_picture_element_styles_follow_the_panel(self):
        # CodeRabbit's #3417 review: the panel's Java regex has no no-break space in `\s`, nor Unicode digits in `\d`;
        # the checkers read the same patterns, so a style that falls back there falls back here too.
        def view(style):
            el = {"type": "icon", "icon": "mdi:home", "style": {"left": "50%", "top": "50%", **style}}
            return {"views": [{"path": "p", "cards": [{"type": "picture-elements", "image": "/local/p.png", "elements": [el]}]}]}
        for style in ({"left": "\u00a050%"}, {"left": "\u0665\u0660%"}, {"top": "1" + "0" * 400 + "px"},
                      {"color": "rgba(255,0,0,.)"}, {"color": "hsla(0, 100%, 50% / 50%)"}):
            with self.subTest(style=style):
                _, out, _ = run_audit(view(style))
                self.assertNotIn("-> ALL DRAWN BY VITRO", out)
        _, out, _ = run_audit(view({"color": "rgba(255, 0, 0, .5)", "left": "33.33333333%"}))
        self.assertIn("-> ALL DRAWN BY VITRO", out)
        # An opacity as text is read as the panel reads a number: ASCII digits, and only CSS whitespace around them.
        for opacity in ("\u00a00.25", "\u0660.\u0665"):
            with self.subTest(opacity=opacity):
                _, out, _ = run_audit(view({"opacity": opacity}))
                self.assertNotIn("-> ALL DRAWN BY VITRO", out)
        _, out, _ = run_audit(view({"opacity": " 0.25 "}))
        self.assertIn("-> ALL DRAWN BY VITRO", out)

    def test_icons_of_other_sets_are_noted_where_the_engine_draws_them(self):
        def noted(dashboard):
            out = run_audit(dashboard)[1]
            return [line.split("WARN  ")[1].split(":")[0] for line in out.splitlines() if "WARN" in line and "icon set" in line]
        tile = {"type": "tile", "entity": "light.a", "icon": "mdi:lamp"}
        badge = {"type": "entity", "entity": "light.a", "icon": "phu:ard"}
        cards = [{**tile, "icon": "MDI:lamp"}, {**tile, "icon": "Hass:lamp"}, {**tile, "icon": " PHU:Ard "}]
        self.assertEqual(noted({"views": [{"cards": cards}]}), ["view_0/card[2]"])
        sent = {"action": "perform-action", "perform_action": "script.a", "data": {"variables": {"icon": "phu:ard"}}}
        self.assertEqual(noted({"views": [{"cards": [{**tile, "tap_action": sent}]}]}), [])
        self.assertEqual(noted({"views": [{"type": "sections", "badges": ["light.b", badge]}]}), ["view_0/badge[1]"])
        self.assertEqual(noted({"views": [{"type": "panel", "cards": [tile], "badges": [badge]}]}), [])
        button = {"type": "custom:button-card", "entity": "light.a", "template": "room"}
        templates = {"room": {"icon": "phu:ard"}}
        self.assertEqual(noted({"button_card_templates": templates, "views": [{"cards": [button, {**button, "icon": "mdi:lamp"}]}]}), ["view_0/card[0]"])
        pop_up = {"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#a", "icon": "phu:ard", "cards": [{**tile, "icon": "phu:ard"}]}
        self.assertEqual(noted({"views": [{"cards": [pop_up]}]}), [])

    def test_plain_native_view_passes(self):
        rc, out, err = run_audit({"views": [{"path": "home", "cards": [{"type": "tile", "entity": "light.lamp"}]}]})
        self.assertEqual(rc, 0)
        self.assertEqual(err, "")
        self.assertIn("-> ALL DRAWN BY VITRO", out)
        self.assertIn("cards itself.\n", out)

    def test_button_card_templates_url_is_named_as_reason(self):
        local = {"ok": {"color_type": "card"}}
        for url in ("/local/templates.yaml", ["/local/a.yaml", "/local/b.yaml"]):
            rc, out, err = run_audit({
                "button_card_templates_url": url,
                "button_card_templates": local,
                "views": [{"path": "home", "cards": [
                    {"type": "custom:button-card", "template": "from_url", "entity": "light.a"},
                    {"type": "custom:button-card", "template": "ok", "entity": "light.a"},
                    {"type": "custom:button-card", "entity": "light.a"},
                ]}],
            })
            self.assertEqual(err, "")
            self.assertEqual(rc, 1, out)
            self.assertIn("button_card_templates_url", out)
            self.assertIn("home/card[0]", out)
            self.assertNotIn("home/card[1]", out)
            self.assertNotIn("home/card[2]", out)
            element = {"type": "custom:button-card", "template": "from_url", "style": {"left": "50%", "top": "50%", "width": "20%"}}
            for el in (element, {"type": "conditional", "conditions": [], "elements": [element]}):
                _, out, _ = run_audit({
                    "button_card_templates_url": url,
                    "views": [{"path": "home", "cards": [{"type": "picture-elements", "image": "/local/plan.png", "elements": [el]}]}],
                })
                self.assertRegex(out, r"a `custom:button-card` on a picture-elements card \(change this and Vitro draws it: .*button_card_templates_url")
        for empty in ("", [], [""]):
            rc, out, _ = run_audit({
                "button_card_templates_url": empty,
                "views": [{"path": "home", "cards": [{"type": "custom:button-card", "template": "missing", "entity": "light.a"}]}],
            })
            self.assertEqual(rc, 1, out)
            self.assertIn("button_card_templates", out)
            self.assertNotIn("button_card_templates_url", out)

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
            self.assertRegex(out, OTHERS)

    def test_picture_urls_the_browser_resolves_are_native(self):
        # ImageBody.resolve handles leading whitespace, tabs, protocol-relative URLs and backslashes as the browser
        # does (#3353); unsupported data: URIs and blank strings still go to HA's frontend.
        def card(image):
            return {"views": [{"path": "home", "cards": [{"type": "picture", "image": image}]}]}
        for image in (
            "/local/a.png",
            " /local/a.png",
            "//example.com/a.png",
            "\\\\example.com/a.png",
            "/\\example.com/a.png",
            "/\t/example.com/a.png",
        ):
            rc, out, _ = run_audit(card(image))
            self.assertEqual(rc, 0, f"{image!r}: {out}")
        for image in ("   ", "data:image/bmp;base64,AA=="):
            rc, out, _ = run_audit(card(image))
            self.assertEqual(rc, 1, f"{image!r}: {out}")
            self.assertRegex(out, OTHERS)

    def test_an_svg_picture_by_url_is_native(self):
        # Since #1804 Vitro draws an SVG by URL with AndroidSVG, and sends its view to HA's frontend once it has loaded
        # if it uses what AndroidSVG doesn't draw: the config alone can't say, so the checker passes it (#1804).
        def card(image):
            return {"views": [{"path": "home", "cards": [{"type": "picture", "image": image}]}]}
        for image in ("/local/plan.svg", "/local/PLAN.SVG?v=2", "/local/plan.svg ", "/local/plan.s\nv\tg", "/local/plan.svg\f"):
            rc, out, _ = run_audit(card(image))
            self.assertEqual(rc, 0, f"{image!r}: {out}")
        # Unsupported SVG data: URI still goes to HA's frontend.
        rc, out, _ = run_audit(card("data:image/svg+xml,<svg><foreignObject/></svg>"))
        self.assertEqual(rc, 1, out)
        self.assertRegex(out, OTHERS)
        for image in ("/local/svg/plan.png", "/local/plan.png?from=a.svg", "/local/a.png ", "/local/a.svg\u2028", "/local/a.svg\u0085"):
            rc, out, _ = run_audit(card(image))
            self.assertEqual(rc, 0, f"{image!r}: {out}")

    def test_original_states_view_reports_check_on_panel_not_pass_or_tier3(self):
        rc, out, err = run_audit({"views": [{"title": "Overview", "path": "overview", "strategy": {"type": "original-states"}}]})
        self.assertEqual(rc, 2)
        self.assertEqual(err, "")
        self.assertIn("-> CHECK ON PANEL", out)
        self.assertIn("CHECK ON PANEL:", out)
        self.assertNotIn("draws all", out)
        self.assertNotIn("still works", out)
        self.assertNotRegex(out, OTHERS)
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
        self.assertIn("0 cards -> CHECK ON PANEL", out)
        self.assertNotRegex(out, OTHERS)

    def test_original_states_view_with_unsupported_view_option_still_fails(self):
        rc, out, _ = run_audit({
            "views": [{
                "path": "overview",
                "strategy": {"type": "original-states"},
                "top_margin": True,
            }]
        })
        self.assertEqual(rc, 1)
        self.assertIn("-> OPENS IN HOME ASSISTANT'S OWN PAGE", out)
        self.assertIn("top_margin", out)
        self.assertIn("The rest still works:", out)

    def test_mixed_original_states_and_tier3_view_fails_overall(self):
        rc, out, _ = run_audit({
            "views": [
                {"path": "overview", "strategy": {"type": "original-states"}},
                {"path": "charts", "cards": [{"type": "custom:apexcharts-card"}]},
            ]
        })
        self.assertEqual(rc, 1)
        self.assertIn("View 'overview' (masonry): 0 cards -> CHECK ON PANEL", out)
        self.assertIn("View 'charts' (masonry): 1 cards -> 1 IN BROWSER VIEWS", out)
        self.assertIn("The rest still works:", out)

    def test_other_view_strategies_open_in_home_assistants_page(self):
        for strategy in ({"type": "map"}, {"type": "custom:my-strategy"}, "original-states"):
            with self.subTest(strategy=strategy):
                rc, out, _ = run_audit({"views": [{"path": "other", "strategy": strategy}]})
                self.assertEqual(rc, 1)
                self.assertIn("-> OPENS IN HOME ASSISTANT'S OWN PAGE", out)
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

    def test_mixed_colors_are_the_ones_the_engine_reads(self):
        cases_path = REPO / "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/css-color-mix-cases.json"
        cases = json.loads(cases_path.read_text(encoding="utf-8"))["cases"]
        self.assertGreater(len(cases), 350)
        for case in cases:
            read = case.get("vitro", True)
            self.assertEqual((read, read), (auditor.css_paint(case["css"], "mix"), auditor._is_plain_css_color(case["css"])), case["css"])
        self.assertTrue(auditor.css_paint("color-mix(in srgb, var(--a) 20%, transparent)", "color"))
        self.assertFalse(auditor.css_paint("color-mix(in srgb, var(--a) 20%, transparent)", "mix"), "a card's config has no theme behind it")

    def test_shadows_are_read_dropped_or_left_to_a_browser_as_the_engine_does(self):
        cases_path = REPO / "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/box-shadow-cases.json"
        cases = json.loads(cases_path.read_text(encoding="utf-8"))["cases"]
        self.assertGreater(len(cases), 60)
        for case in cases:
            self.assertEqual(auditor.shadow_kind(case["css"]), case["kind"], case["css"])

    def test_media_queries_in_a_sheet_are_read_as_the_engine_does(self):
        cases_path = REPO / "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/css-media-cases.json"
        for case in json.loads(cases_path.read_text(encoding="utf-8"))["cases"]:
            with self.subTest(what=case["what"]):
                self.assertEqual(auditor.resolve_media(case["css"], case["holds"].__contains__), case["out"])

    def test_color_cases_match_engine_shared_cases(self):
        # #3425: the shared HA color and bar-card color rules, value for value with the panel and the site.
        cases_path = REPO / "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/native-options-cases.json"
        cases = [c for c in json.loads(cases_path.read_text(encoding="utf-8"))["cards"] if c["what"].startswith(("#3425:", "#4069:"))]
        self.assertGreater(len(cases), 30)
        for case in cases:
            with self.subTest(what=case["what"]):
                rc, out, err = run_audit({"views": [{"cards": [case["card"]]}]})
                self.assertEqual(err, "")
                self.assertEqual("-> ALL DRAWN BY VITRO" in out, case["route"] == "native", out)

    def test_button_card_option_cases_match_engine_shared_cases(self):
        cases_path = REPO / "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/native-options-cases.json"
        cases = [c for c in json.loads(cases_path.read_text(encoding="utf-8"))["cards"] if c["what"].startswith("button-card options:")]
        self.assertEqual(len(cases), 55)
        for case in cases:
            with self.subTest(what=case["what"]):
                rc, out, err = run_audit({"views": [{"cards": [case["card"]]}]})
                self.assertEqual(err, "")
                self.assertEqual("-> ALL DRAWN BY VITRO" in out, case["route"] == "native", out)

    def test_button_card_rounded_cell_rotation_cases_match_engine_shared_cases(self):
        cases_path = REPO / "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/native-options-cases.json"
        cases = [c for c in json.loads(cases_path.read_text(encoding="utf-8"))["cards"] if c["what"].startswith("#5522:")]
        self.assertEqual(len(cases), 16)
        for case in cases:
            with self.subTest(what=case["what"]):
                rc, out, err = run_audit({"views": [{"cards": [case["card"]]}]})
                self.assertEqual(err, "")
                self.assertEqual("-> ALL DRAWN BY VITRO" in out, case["route"] == "native", out)

    def test_mushroom_card_mod_cases_match_engine_shared_cases(self):
        cases_path = REPO / "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/native-options-cases.json"
        cases = [c for c in json.loads(cases_path.read_text(encoding="utf-8"))["cards"] if any(f"(#{n})" in c["what"] for n in (3473, 4011, 4012, 4013))]
        self.assertGreater(len(cases), 15)
        for case in cases:
            with self.subTest(what=case["what"]):
                rc, out, err = run_audit({"views": [{"cards": [case["card"]]}]})
                self.assertEqual(err, "")
                self.assertEqual("-> ALL DRAWN BY VITRO" in out, case["route"] == "native", out)

    def test_the_clocks_date_matches_engine_shared_cases(self):
        path = REPO / "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/clock-date-style-cases.json"
        shared = json.loads(path.read_text(encoding="utf-8"))
        for case in shared["margins"]:
            with self.subTest(css=case["css"]):
                card = {**case.get("card", {"type": "clock"}), "card_mod": {"style": case["css"]}}
                rc, out, err = run_audit({"views": [{"cards": [card]}]})
                if case.get("island"):
                    self.assertEqual((rc, err), (1, ""), out)
                    self.assertIn("BROWSER VIEW", out)
                    continue
                self.assertEqual((rc, err), (0, ""), out)
                self.assertEqual("WARN" not in out, case["drawn"], out)
        for case in shared["cases"]:
            with self.subTest(what=case["what"]):
                card = {"type": "clock", "date_format": "long", "card_mod": {"style": {"hui-clock-card-digital$": case["css"]}}}
                rc, out, err = run_audit({"views": [{"cards": [card]}]})
                self.assertEqual((rc, err), (0, ""), out)
                self.assertEqual([" ".join(m) for m in re.findall(r"`(\S+) \{ ([\w-]+) \}` isn't drawn natively", out)], case["undrawn"], out)
                self.assertEqual("WARN" in out, bool(case["undrawn"]), out)

    def test_text_shadows_match_engine_shared_cases(self):
        path = REPO / "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/text-shadow-cases.json"
        cards = ({"type": "markdown", "content": "x"}, {"type": "custom:clock-weather-card", "entity": "weather.home"})
        shared = json.loads(path.read_text(encoding="utf-8"))
        for case in shared["styles"]:
            with self.subTest(style=case["style"]):
                self.assertEqual(auditor.card_mod_reason({**cards[0], "card_mod": {"style": case["style"]}}, "markdown") is None, case["drawn"])
        for case in shared["cases"]:
            for card in cards:
                with self.subTest(css=case["css"], card=card["type"]):
                    mod = {"card_mod": {"style": f"ha-card {{ text-shadow: {case['css']}; }}"}}
                    self.assertEqual(auditor.card_mod_reason({**card, **mod}, card["type"]) is None, case["drawn"])
        for kind in ("clock", "tile"):
            self.assertIsNotNone(auditor.card_mod_reason({"type": kind, "card_mod": {"style": "ha-card { text-shadow: 0 0 4px #000 }"}}, kind))
            self.assertIsNotNone(auditor.card_mod_reason({"type": kind, "card_mod": {"style": "ha-card { text-shadow: inherit }"}}, kind))

    def test_a_long_clock_sheet_takes_no_more_than_its_length(self):
        n = 400_000
        started = time.perf_counter()
        for text, part in ((".date" * (n // 5), ".date"), (".date-line" * (n // 10) + " x", None), ("(" * (n // 2) + ")" * (n // 2) + ".date", ".date"),
                           ("[" * n, None), (".date:is(" * 30_000, ".date"), ("." * n, None)):
            self.assertEqual(auditor.clock_date_part(text), part, text[:20])
            auditor.needs_interaction(text)
        for value in ("1" * n, "a-" * (n // 2), "1.1." * (n // 4), "-" * n, "10px " * (n // 5)):
            auditor.card_margin_undrawn(value)
            auditor.clock_date_leaves_out(".date-container", "margin-top", value)
        sheet = ".date," * 8_000 + ".date { " + "padding: 4px; " * 4_000 + "}"
        self.assertEqual(auditor.clock_date_undrawn(sheet), [".date { padding }"])
        self.assertLess(time.perf_counter() - started, 20)

    def test_auto_entities_inner_lists_match_engine_shared_cases(self):
        cases_path = REPO / "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/native-options-cases.json"
        cases = json.loads(cases_path.read_text(encoding="utf-8"))["cards"]
        for case in cases:
            card = case["card"]
            if card.get("type") != "custom:auto-entities" or card.get("card_param", "entities") not in card.get("card", {}):
                continue
            with self.subTest(what=case["what"]):
                rc, out, err = run_audit({"views": [{"cards": [card]}]})
                self.assertEqual(err, "")
                self.assertEqual(rc, 0 if case["route"] == "native" else 1, out)
                self.assertEqual("  HA PAGE  " in out, case["route"] == "frontend", out)
                self.assertNotIn(auditor.MATCHED_ROWS_NOTE, out)

    def test_filtered_badges_match_the_engine(self):
        path = REPO / "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/native-options-cases.json"
        cases = [case for case in json.loads(path.read_text(encoding="utf-8"))["views"]
                 if any(isinstance(b, dict) and b.get("type") == "entity-filter" for b in case["view"].get("badges", []))]
        self.assertTrue(cases)
        for case in cases:
            with self.subTest(what=case["what"]):
                rc, out, err = run_audit({"views": [case["view"]]})
                self.assertEqual(err, "")
                self.assertEqual(rc, 0 if case["route"] == "native" else 1, out)
                self.assertEqual("  HA PAGE  " in out, case["route"] == "frontend", out)

    def test_a_card_mod_that_names_home_assistants_own_variables_stays(self):
        """The same styles as CompatCheckerTest and vitroCompat.test.ts (#3984)."""
        for style in ("ha-card { --ha-tile-info-primary-font-size: var(--ha-font-size-l); }",
                      "ha-card { --ha-heading-card-title-font-size: var(--ha-font-size-xl); }",
                      "ha-card { padding: var(--ha-space-4); border-radius: var(--ha-border-radius-pill, 9px); }",
                      "ha-card { --grid-card-gap: var(--stack-card-gap); --stack-card-gap: var(--grid-card-gap); }"):
            for kind in ("tile", "heading", "entities"):
                self.assertIsNone(auditor.card_mod_reason({"type": kind, "card_mod": {"style": style}}, kind), f"{kind}: {style}")

    def test_a_named_theme_gets_a_note_on_its_other_card_mod_styles(self):
        tile = {"type": "tile", "entity": "light.a"}
        for view, notes in (({"cards": [tile]}, 0), ({"cards": [{**tile, "theme": "Glass"}]}, 0), ({"cards": [{**tile, "type": "button", "theme": "Glass"}]}, 1), ({"theme": "Glass", "cards": [tile]}, 1), ({"theme": "default", "cards": [tile]}, 0)):
            with self.subTest(view=view):
                rc, out, _ = run_audit({"views": [view]})
                self.assertEqual(rc, 0, "a note, not a reason")
                self.assertEqual(out.count(auditor.THEME_CARD_MOD_NOTE), notes, out)

    def test_routes_match_engine_shared_cases(self):
        path = REPO / "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/native-options-cases.json"
        cases = json.loads(path.read_text(encoding="utf-8"))["cards"]
        markdown = [c for c in cases if c["card"].get("type") == "markdown"]
        trends = [c for c in cases if c["card"].get("type") == "tile" and any(
            isinstance(f, dict) and f.get("type") == "trend-graph" for f in c["card"].get("features", []))]
        self.assertTrue(any(c["card"].get("card_size") == "2.5" for c in markdown))
        self.assertTrue(trends)
        self.assertTrue(any(c["card"].get("type") == "custom:clock-weather-card" for c in cases))
        self.assertTrue(any(c["card"].get("type") == "custom:mod-card" for c in cases))
        for case in cases:
            with self.subTest(what=case["what"]):
                rc, out, err = run_audit({"button_card_templates": case.get("templates", {}), "views": [{"cards": [case["card"]]}]})
                self.assertEqual(err, "")
                self.assertEqual(rc, 0 if case["route"] == "native" else 1, out)
                self.assertEqual("  HA PAGE  " in out, case["route"] == "frontend", out)
                if case["route"] == "island":
                    self.assertIn("  BROWSER VIEW  ", out)

    def test_pop_ups_and_their_links_match_engine_shared_views(self):
        path = REPO / "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/native-options-cases.json"
        cases = [c for c in json.loads(path.read_text(encoding="utf-8"))["views"] if '"pop-up"' in json.dumps(c["view"])]
        self.assertGreaterEqual(len(cases), 3)
        for case in cases:
            with self.subTest(what=case["what"]):
                rc, out, err = run_audit({"views": [case["view"]]})
                self.assertEqual(err, "")
                self.assertEqual(rc, 0 if case["route"] == "native" else 1, out)
                self.assertEqual("  HA PAGE  " in out, case["route"] == "frontend", out)
                self.assertIn(case.get("reason", ""), out)
                if case.get("nativePopUp"):
                    self.assertNotIn("the pop-up opens in Home Assistant's frontend", out)

    def test_a_pop_up_vitro_cannot_draw_is_named_but_leaves_its_view_native(self):
        pop_up = {"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#kitchen", "cards": [{"type": "tile", "entity": "light.a"}]}
        for change, why in (
            ({}, None),
            ({"popup_mode": "centered"}, "`popup_mode: centered`"),
            ({"shadow_opacity": 20}, "`shadow_opacity: 20`"),
            ({"close_on_click": True}, "`close_on_click: true`"),
            ({"cards": [{"type": "map"}]}, "the built-in `map` card"),
            ({"card_layout": "large-2-rows", "sub_button": {"main": [{"entity": "light.a"}], "bottom": [{"entity": "light.a", "sub_button_type": "slider"}]}}, None),
            ({"card_layout": "large-2-rows", "sub_button": {"main": [{"entity": "light.a", "content_layout": "icon-top"}]}}, "too short for both"),
            ({"card_layout": "large-2-rows", "sub_button": {"bottom": [{"entity": "light.a", "content_layout": "icon-top"}]}}, None),
        ):
            with self.subTest(change=change):
                rc, out, err = run_audit({"views": [{"cards": [{**pop_up, **change}]}]})
                self.assertEqual((rc, err), (0, ""), out)
                self.assertEqual("the pop-up opens in Home Assistant's frontend" in out, why is not None, out)
                self.assertIn(why or "", out)

    def test_gradient_key_uses_ecmascript_whitespace_and_digits(self):
        self.assertTrue(auditor._gradient_key("\ufeff \u2007-2.5e2\u2029\ufeff"))
        for key in ("\ufeff \t", "\x1c10", "10\u0085", "١٠", "0x" + "f" * 300):
            with self.subTest(key=key):
                self.assertFalse(auditor._gradient_key(key))

    def test_mod_card_checks_declarations_outside_keyframes(self):
        frames = '@-webkit-keyframes pulse { from { border-image: none } 50%, to { opacity: 1 } }'
        for css, frontend in (
            (frames + ' ha-card { animation: none !important }', False),
            (frames + ' ha-card { animation-name: pulse }', True),
            (frames + ' @media screen { ha-card { opacity: 1 } }', True),
            ('border-image: none; ha-card { opacity: .5 }', False),
            ('ha-card { --label: "}; border-image: none"; /* animation: pulse */ opacity: .5 }', False),
            ('ha-card { background: url(data:image/png;base64,AAA); BORDER-IMAGE: var(--frame) }', True),
            ('ha-card { --border-image: none; border: none }', False),
            ('ha-card { animation: {{ states("sensor.effect") }} }', True),
        ):
            with self.subTest(css=css):
                card = {"type": "custom:mod-card", "card_mod": {"style": {".": css}},
                        "card": {"type": "markdown", "content": "Hi"}}
                rc, out, err = run_audit({"views": [{"cards": [card]}]})
                self.assertEqual(err, "")
                self.assertEqual(rc, int(frontend), out)
                self.assertEqual("  HA PAGE  " in out, frontend, out)

    def test_mod_card_host_selectors_and_surface_values(self):
        for css, frontend in (
            ('ha-card:hover, ha-card:focus-visible { color: red }', False),
            ('ha-card:hover, :host { color: red }', True),
            ('ha-card:hover { filter: blur(1px) } ha-card { color: red }', True),
            ('ha-card[data-name="a,b"] { filter: none !important }', False),
            ('ha-card { cursor: pointer; backdrop-filter: blur(2px); --accent: red }', False),
            ('ha-card { --accent: red; font-size: 16px }', True),
            ('ha-card { unknown-property: var(--accent) }', True),
            ('ha-card { background: linear-gradient(red, blue); border-left: 1px solid red }', False),
            ('ha-card { background: red, blue }', True),
            ('ha-card { background-image: url(/local/test.png) }', True),
            ('ha-card { border-left-style: dotted }', True),
            ('ha-card { box-shadow: inset 0 0 1px red }', False),
            ('ha-card { box-shadow: inset 0 0 calc(2 * 1em) color-mix(in srgb, rgb(255, 0, 0) 50%, #000), 0 .2em 1rem }', False),
            ('ha-card { box-shadow: 0 2px 4px #000, inset 0 0 1vw red }', True),
            ('ha-card { box-shadow: 0 2 4px red }', False),
            ('ha-card { height: 10px }', True),
            ('ha-card { width: 50% }', True),
            ('ha-card { width: var(--card-width) }', True),
            (':host(.pinned) { position: fixed }', True),
            ('ha-card:not(:hover) { opacity: .7 }', True),
            ('ha-card { width: 300px !important; width: auto }', True),
            ('ha-card { position: fixed; left: 50%; top: 50%; transform: translate(-50%, -50%) }', False),
            ('ha-card { position: fixed; left: 50%; transform: translateX(-50%) translateX(-50%) }', True),
            ('ha-card { position: fixed; left: 50%; width: 40% !important } :host { width: auto; transform: translateX(-50%) }', False),
            ('ha-card { position: absolute; left: 0; right: 0 }', False),
            ('ha-card { position: absolute; top: 0; bottom: 0 }', True),
            ('ha-card { position: fixed; transform: translateX(-50%) }', True),
        ):
            with self.subTest(css=css):
                self.assertEqual(auditor.unsupported_sheet(css, "custom:mod-card", True), frontend)

    def test_bubble_card_state_items(self):
        card = {"type": "custom:bubble-card", "card_type": "button", "entity": "light.desk"}
        def reasons(items):
            return auditor.option_reasons(dict(card, state_content=items), card["type"])

        self.assertEqual([], reasons(["entity-id", "area_name", "last-updated", "missing", "fan_modes", "room.name", "items[0]", "forecast", "forecast[0].temperature", "days[0]['temp-zone']", "{{ value }}", "{% if on %}On{% endif %}"]))
        for item in ["${state}", "[[[ return foo ]]]", "days[bad]", "days['foo bar']", "days.constructor"]:
            with self.subTest(item=item):
                self.assertIn("state_content", reasons(["state", item])[0])

    def test_standalone_bottom_buttons_and_fixed_footers(self):
        path = REPO / "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/native-options-cases.json"
        cases = [c for c in json.loads(path.read_text(encoding="utf-8"))["cards"] if c["what"].startswith(("#4975:", "#3544:"))]

        def audit(value):
            return run_audit({"views": [{"path": "home", "cards": [value]}]})[1]

        for case in cases:
            out = audit(case["card"])
            if case["route"] == "native":
                self.assertNotRegex(out, OTHERS)
            else:
                self.assertIn("  BROWSER VIEW  " if case["route"] == "island" else "  HA PAGE  ", out)
                self.assertIn(case["reason"], out)
        footer = next(c["card"] for c in cases if c["route"] == "frontend")
        for built in [footer, {"type": "vertical-stack", "cards": [footer]},
                      {"type": "custom:auto-entities", "card": footer, "filter": {}}]:
            out = audit(built)
            self.assertIn("  HA PAGE  ", out)
            self.assertIn("footer", out)

    def test_a_stacked_menu_still_requires_room_in_a_two_row_layout(self):
        card = {"type": "custom:bubble-card", "card_type": "button", "button_type": "state", "entity": "select.mode",
                "card_layout": "large-2-rows", "sub_button": [{"icon": "mdi:cog", "content_layout": "icon-top"}]}
        reasons = auditor.option_reasons(card, "custom:bubble-card")
        self.assertEqual(1, len(reasons))
        self.assertIn("too short for both", reasons[0])

    def test_bubble_styles_match_engine_shared_cases(self):
        path = REPO / "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/bubble-styles-cases.json"
        cases = json.loads(path.read_text(encoding="utf-8"))
        why = "Vitro draws a fixed list of selectors, properties and values in a Bubble Card's styles"
        for def_name, ok_key, no_key in (("@bubbleStyles", "ok", "no"), ("@bubblePopUpStyles", "popUpOk", "popUpNo")):
            for css, reasons in [(c, []) for c in cases[ok_key]] + [(c["css"], [f"it ({c['why']}) isn't drawn natively: {why}"]) for c in cases[no_key]]:
                with self.subTest(def_name=def_name, css=css):
                    walk = auditor._Walk("it")
                    walk.check(css, def_name, "", None)
                    self.assertEqual(walk.reasons, reasons)

    def test_a_bubble_card_with_colors_from_the_theme_stays_native_with_a_note(self):
        def audit(styles, card_type="separator", extra=None):
            card = {"type": "custom:bubble-card", "card_type": card_type, "name": "Den", "styles": styles, **(extra or {})}
            return run_audit({"views": [{"path": "home", "cards": [card]}]})
        rc, out, _ = audit(".bubble-line { background: var(--my-panel) }")
        self.assertEqual(rc, 0, out)
        self.assertIn("colors from your theme: check on the panel", out)
        self.assertNotIn("colors from your theme", audit(".bubble-line { background: red }")[1])
        rc_p, out_p, _ = audit(".bubble-pop-up-background { background: var(--my-glow) }", card_type="pop-up", extra={"hash": "#den", "cards": []})
        self.assertEqual(rc_p, 0, out_p)
        self.assertIn("colors from your theme: check on the panel", out_p)
        self.assertNotIn("colors from your theme", audit(".bubble-pop-up-background { background: #123456 }", card_type="pop-up", extra={"hash": "#den", "cards": []})[1])
        old_pop_up = {"type": "vertical-stack", "cards": [{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#old", "styles": ".bubble-pop-up-background { background: var(--my-glow) }"}]}
        rc_o, out_o, _ = run_audit({"views": [{"path": "home", "cards": [old_pop_up]}]})
        self.assertEqual(rc_o, 0, out_o)
        self.assertIn("colors from your theme: check on the panel", out_o)

    def test_a_layout_card_grid_names_the_query_that_sends_it_away(self):
        card = {"type": "custom:layout-card", "layout_type": "grid", "cards": [{"type": "markdown", "content": "Hi", "view_layout": {"grid-area": "b"}}]}
        for areas, noted in ('"a a"', True), ('"b a"', False):
            layout = {"grid-template-columns": "1fr 1fr", "grid-template-areas": '"a b"',
                      "mediaquery": {"(max-width: 800px)": {"grid-template-areas": areas}}}
            for key in "layout", "layout_options":
                with self.subTest(areas=areas, key=key):
                    rc, out, err = run_audit({"views": [{"path": "home", "cards": [{"type": "vertical-stack", "cards": [{**card, key: layout}]}]}]})
                    self.assertEqual((rc, err), (0, ""), out)
                    self.assertEqual(noted, "while a `mediaquery` of the grid matches" in out)
            generated = {"type": "custom:auto-entities", "card_param": "cards", "card": {"type": "grid"},
                         "filter": {"include": [{"domain": "light", "options": {**card, "layout": layout}}]}}
            rc, out, err = run_audit({"views": [{"path": "home", "cards": [generated]}]})
            self.assertEqual((rc, err), (0, ""), out)
            self.assertEqual(noted, "card[0].generated: layout-card: while a `mediaquery` of the grid matches" in out)

    def test_a_layout_card_grid_whose_gap_is_a_variable_is_noted(self):
        for gap, noted in ("var(--g)", True), ("8px", False):
            rc, out, err = run_audit({"views": [{"path": "home", "type": "custom:grid-layout", "layout": {"grid-gap": gap}, "cards": []}]})
            self.assertEqual((rc, err), (0, ""), out)
            self.assertEqual(noted, "if the variable in one of the grid's gaps" in out)

    def test_a_lone_surrogate_does_not_stop_the_audit(self):
        self.assertEqual(auditor.css_sheet("/*\ud800*/"), ([], None))

    def test_mini_graph_card_cases_match_engine_shared_cases(self):
        cases_path = REPO / "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/native-options-cases.json"
        cases = json.loads(cases_path.read_text(encoding="utf-8"))["cards"]
        mg_cases = [c for c in cases if c.get("card", {}).get("type") == "custom:mini-graph-card"]
        self.assertGreaterEqual(len(mg_cases), 15)
        for c in mg_cases:
            with self.subTest(what=c["what"]):
                rc, out, err = run_audit({"views": [{"path": "home", "cards": [c["card"]]}]})
                self.assertEqual(err, "")
                if c["route"] == "native":
                    self.assertEqual(rc, 0, f"{c['what']}: expected native, got:\n{out}")
                    self.assertIn("-> ALL DRAWN BY VITRO", out)
                else:
                    self.assertEqual(rc, 1, f"{c['what']}: expected {c['route']}, got:\n{out}")
                    self.assertRegex(out, OTHERS)
                    if "reason" in c:
                        reasons = auditor.option_reasons(c["card"], "custom:mini-graph-card")
                        self.assertTrue(reasons, f"{c['what']}: expected reasons")
                        self.assertEqual(reasons[0], c["reason"])
                        self.assertIn(f"type='custom:mini-graph-card': {c['reason']}", out)

    def test_mini_graph_card_number_parsing_matches_kotlin_double(self):
        # Huge ints must not crash with OverflowError; +inf satisfies Math.rint(h) == h and h >= 1.
        self.assertEqual(
            auditor.mini_graph_card_reasons({"type": "custom:mini-graph-card", "entities": ["sensor.a"], "hours_to_show": 10 ** 400}),
            [],
        )
        # Negative huge int fails hours < 1.
        self.assertEqual(
            auditor.mini_graph_card_reasons({"type": "custom:mini-graph-card", "entities": ["sensor.a"], "hours_to_show": -(10 ** 400)}),
            ["mini-graph-card `hours_to_show` that isn't a whole number of hours"],
        )
        # Kotlin Double.toDoubleOrNull accepts "48.5d", "NaN", "Infinity", and rejects Python underscores ("1_0") and Arabic digits.
        self.assertEqual(
            auditor.mini_graph_card_reasons({"type": "custom:mini-graph-card", "entities": ["sensor.a"], "hours_to_show": "48.5d"}),
            ["mini-graph-card `hours_to_show` that isn't a whole number of hours"],
        )
        self.assertEqual(
            auditor.mini_graph_card_reasons({"type": "custom:mini-graph-card", "entities": ["sensor.a"], "hours_to_show": "NaN"}),
            ["mini-graph-card `hours_to_show` that isn't a whole number of hours"],
        )
        self.assertEqual(
            auditor.mini_graph_card_reasons({"type": "custom:mini-graph-card", "entities": ["sensor.a"], "hours_to_show": "Infinity"}),
            [],
        )
        # Hex floats and ASCII control characters <= 0x20 match Kotlin's ScreenFloatValueRegEx; BOM and NEL do not.
        self.assertEqual(
            auditor.mini_graph_card_reasons({"type": "custom:mini-graph-card", "entities": ["sensor.a"], "hours_to_show": "0x30.8p0"}),
            ["mini-graph-card `hours_to_show` that isn't a whole number of hours"],
        )
        self.assertEqual(
            auditor.mini_graph_card_reasons({"type": "custom:mini-graph-card", "entities": ["sensor.a"], "hours_to_show": "48.5\x01"}),
            ["mini-graph-card `hours_to_show` that isn't a whole number of hours"],
        )
        for bad_hours in ("48.5\ufeff", "48.5\x85"):
            with self.subTest(hours=bad_hours):
                self.assertEqual(
                    auditor.mini_graph_card_reasons({"type": "custom:mini-graph-card", "entities": ["sensor.a"], "hours_to_show": bad_hours}),
                    [],
                )
        for bad_val in ("1_0", "١٠"):
            with self.subTest(value=bad_val):
                self.assertEqual(
                    auditor.mini_graph_card_reasons({
                        "type": "custom:mini-graph-card",
                        "entities": ["sensor.a"],
                        "color_thresholds": [{"value": bad_val, "color": "#00ff00"}, {"value": 30, "color": "#ff0000"}],
                    }),
                    ["mini-graph-card `color_thresholds` without a first and last `value`"],
                )
        # Android's platform org.json returns "null" from optString("color") on JSON null (whereas JVM org.json returns "").
        self.assertEqual(
            auditor.mini_graph_card_reasons({"type": "custom:mini-graph-card", "entities": [{"entity": "sensor.a", "color": None}]}),
            ["Use a CSS color or theme variable. Vitro needs the web view for this mini-graph-card color."],
        )
        # Trailing-decimal channels ("1.") are accepted by Kotlin's toDoubleOrNull() in ThemeResolver.parseColor; "." and "1.2.3" are not.
        self.assertEqual(
            auditor.mini_graph_card_reasons({"type": "custom:mini-graph-card", "entities": ["sensor.a"], "line_color": ["rgb(1., 2, 3)", "hsl(180., 50.%, 50.%)"]}),
            [],
        )
        for bad_rgb in ("rgb(1.2.3, 2, 3)", "rgb(1 2 3 / calc(1 - .5))"):
            with self.subTest(color=bad_rgb):
                self.assertEqual(
                    auditor.mini_graph_card_reasons({"type": "custom:mini-graph-card", "entities": ["sensor.a"], "line_color": bad_rgb}),
                    ["Use a CSS color or theme variable. Vitro needs the web view for this mini-graph-card color."],
                )
        # Long invalid inputs must not backtrack quadratically.
        long_digits = "1" * 32000
        t0 = time.monotonic()
        for bad_color in (f"rgb({long_digits}x)", f"hsl({long_digits}x)"):
            self.assertEqual(
                auditor.mini_graph_card_reasons({"type": "custom:mini-graph-card", "entities": ["sensor.a"], "line_color": bad_color}),
                ["Use a CSS color or theme variable. Vitro needs the web view for this mini-graph-card color."],
            )
        self.assertEqual(
            auditor.mini_graph_card_reasons({"type": "custom:mini-graph-card", "entities": ["sensor.a"], "hours_to_show": f"{long_digits}x", "show": {"extrema": True}}),
            [],
        )
        self.assertLess(time.monotonic() - t0, 0.5)

    def test_an_unknown_types_other_options_are_not_read(self):
        """Home Assistant's error card reads only the type, so a card nested in it that would need HA's page doesn't count."""
        nested = {"type": "custom:acme", "collection_key": "energy_x"}
        for ctype, tiers in (("divider", (1, 0)), ("vertical-stack", (0, 1))):
            with self.subTest(type=ctype):
                counts, triggers = {"tier1": 0, "tier2": 0, "tier3": 0}, []
                auditor.walk_card({"type": ctype, "card": nested, "cards": [nested]}, "card", counts, triggers, [])
                self.assertEqual((counts["tier1"], counts["tier3"]), tiers, triggers)

    def test_entity_filter_nested_quantifier_regex_goes_to_ha_frontend(self):
        for label, card in (
            ("card-level", {"type": "entity-filter", "entities": ["sensor.a"], "state_filter": [{"operator": "regex", "value": "(a+)+$"}]}),
            ("per-entry", {"type": "entity-filter", "entities": [{"entity": "sensor.a", "state_filter": [{"operator": "regex", "value": "([a-z]*)*x"}]}]}),
            ("repeated-alternation", {"type": "entity-filter", "entities": ["sensor.a"], "state_filter": [{"operator": "regex", "value": "(a|aa)+$"}]}),
        ):
            with self.subTest(where=label):
                rc, out, err = run_audit({"views": [{"path": "home", "cards": [card]}]})
                self.assertEqual(err, "")
                self.assertEqual(rc, 1, out)
                self.assertIn("HA PAGE", out)
                self.assertIn("an entity-filter regex with nested quantifiers", out)
        for safe in (r"^kitchen_\d+$", "(a|b)?x", "^(on|off)$"):
            with self.subTest(safe=safe):
                rc, out, err = run_audit({
                    "views": [{"path": "home", "cards": [{"type": "entity-filter", "entities": ["sensor.a"], "state_filter": [{"operator": "regex", "value": safe}]}]}]
                })
                self.assertEqual(err, "")
                self.assertEqual(rc, 0, out)
                self.assertIn("-> ALL DRAWN BY VITRO", out)

    def test_auto_entities_unsafe_regex_and_dynamic_options_fall_back(self):
        unsafe_cards = [
            ("state-regex", {"type": "custom:auto-entities", "card": {"type": "entities"}, "filter": {"include": [{"state": "/^(a+)+$/"}]}}),
            ("glob-regex", {"type": "custom:auto-entities", "card": {"type": "entities"}, "filter": {"include": [{"entity_id": r"*(\w+)+x"}]}}),
            ("attr-regex", {"type": "custom:auto-entities", "card": {"type": "entities"}, "filter": {"include": [{"attributes": {"note": "/(a|aa)+$/"}}]}}),
            ("nested-not-or", {"type": "custom:auto-entities", "card": {"type": "entities"}, "filter": {"exclude": [{"not": {"or": [{"name": "/(a*)*b/"}]}}]}}),
        ]
        for label, card in unsafe_cards:
            with self.subTest(where=label):
                rc, out, err = run_audit({"views": [{"path": "home", "cards": [card]}]})
                self.assertEqual(err, "")
                self.assertEqual(rc, 1, out)
                self.assertIn("HA PAGE", out)
                self.assertIn("an auto-entities regex with nested quantifiers", out)
                custom = {**card, "card": {"type": "custom:mushroom-entity-card"}}
                rc2, out2, err2 = run_audit({"views": [{"path": "home", "cards": [custom]}]})
                self.assertEqual(err2, "")
                self.assertEqual(rc2, 1, out2)
                self.assertIn("an auto-entities regex with nested quantifiers", out2)

        dynamic_cards = [
            ("this-entity-id", {"type": "custom:auto-entities", "card": {"type": "entities"}, "filter": {"include": [{"domain": "scene", "options": {"tap_action": {"service_data": {"entity_id": "this.entity_id"}}}}]}}),
            ("eval-js", {"type": "custom:auto-entities", "card": {"type": "entities"}, "filter": {"include": [{"domain": "light", "options": {"eval_js": True}}]}}),
        ]
        for label, card in dynamic_cards:
            with self.subTest(where=label):
                rc, out, err = run_audit({"views": [{"path": "home", "cards": [card]}]})
                self.assertEqual(err, "")
                self.assertEqual(rc, 1, out)
                self.assertIn("HA PAGE", out)
                self.assertIn("auto-entities options with this.entity_id or eval_js", out)

        rc, out, err = run_audit({
            "views": [{"path": "home", "cards": [{"type": "custom:auto-entities", "card": {"type": "entities"}, "filter": {"include": [{"entity_id": r"/^(light|switch)\..+/", "attributes": {"room": "*kitchen*"}}]}}]}]
        })
        self.assertEqual(err, "")
        self.assertEqual(rc, 0, out)
        self.assertIn("-> ALL DRAWN BY VITRO", out)

    def test_analog_clock_face_background_selector_classes_and_strict_gradients(self):
        native_cards = [
            ("unmatched-no-background-class", {"type": "clock", "clock_style": "analog", "no_background": False, "card_mod": {"style": "ha-card.no-background { --ha-clock-card-analog-face-background: url(/local/dial.png); }"}}),
            ("supported-layered-gradient", {"type": "clock", "clock_style": "analog", "card_mod": {"style": "ha-card { --ha-clock-card-analog-face-background: linear-gradient(180deg, rgba(255,0,0,0.4), transparent), radial-gradient(circle at center, #112233, #000000); }"}}),
        ]
        for label, card in native_cards:
            with self.subTest(native=label):
                rc, out, err = run_audit({"views": [{"path": "home", "cards": [card]}]})
                self.assertEqual(err, "")
                self.assertEqual(rc, 0, out)
                self.assertIn("-> ALL DRAWN BY VITRO", out)

        fallback_cards = [
            ("matched-no-background-class", {"type": "clock", "clock_style": "analog", "no_background": True, "card_mod": {"style": "ha-card.no-background { --ha-clock-card-analog-face-background: url(/local/dial.png); }"}}),
            ("four-token-radial-pos", {"type": "clock", "clock_style": "analog", "card_mod": {"style": "ha-card { --ha-clock-card-analog-face-background: radial-gradient(circle at right 20px bottom 30px, red, blue); }"}}),
            ("mixed-valid-and-invalid-layers", {"type": "clock", "clock_style": "analog", "card_mod": {"style": "ha-card { --ha-clock-card-analog-face-background: linear-gradient(red, blue), radial-gradient(circle at right 20px bottom 30px, red, blue); }"}}),
        ]
        for label, card in fallback_cards:
            with self.subTest(fallback=label):
                rc, out, err = run_audit({"views": [{"path": "home", "cards": [card]}]})
                self.assertEqual(err, "")
                self.assertEqual(rc, 1, out)
                self.assertIn("HA PAGE", out)

    def test_mini_media_player_primitive_idle_view_and_template_card_font_weight(self):
        for val in (True, False, None, "on", 5):
            with self.subTest(idle_view=val):
                rc, out, err = run_audit({"views": [{"path": "home", "cards": [
                    {"type": "custom:mini-media-player", "entity": "media_player.kitchen", "idle_view": val}
                ]}]})
                self.assertEqual(err, "")
                self.assertEqual(rc, 0, out)
                self.assertIn("-> ALL DRAWN BY VITRO", out)
        for val in ([], {"after": 5}):
            with self.subTest(idle_view_fallback=val):
                rc, out, err = run_audit({"views": [{"path": "home", "cards": [
                    {"type": "custom:mini-media-player", "entity": "media_player.kitchen", "idle_view": val}
                ]}]})
                self.assertEqual(err, "")
                self.assertEqual(rc, 1, out)
                self.assertIn("BROWSER VIEW", out)

        fw = {"style": "ha-card { font-weight: 600; }"}
        for label, card in [
            ("plain", {"type": "custom:mushroom-template-card", "primary": "Alert", "secondary": "Check", "card_mod": fw}),
            ("vertical-multiline-badge", {
                "type": "custom:mushroom-template-card", "primary": "Alert", "secondary": "A\nB",
                "vertical": True, "multiline_secondary": True, "icon": "mdi:alert", "badge_text": "!",
                "card_mod": {"style": "ha-card { font-weight: bold; }"},
            }),
            ("empty-features", {"type": "custom:mushroom-template-card", "primary": "Empty", "features": [], "card_mod": fw}),
        ]:
            with self.subTest(template_fw_native=label):
                rc, out, err = run_audit({"views": [{"path": "home", "cards": [card]}]})
                self.assertEqual(err, "")
                self.assertEqual(rc, 0, out)
                self.assertIn("-> ALL DRAWN BY VITRO", out)
        rc, out, err = run_audit({"views": [{"path": "home", "cards": [
            {"type": "custom:mushroom-template-card", "entity": "light.a", "primary": "Lamp",
             "features": [{"type": "toggle"}], "card_mod": fw}
        ]}]})
        self.assertEqual(err, "")
        self.assertEqual(rc, 1, out)
        self.assertIn("BROWSER VIEW", out)

    def test_horizon_card_hc_card_mod_opens_in_a_browser_view(self):
        rc, out, err = run_audit({"views": [{"path": "home", "cards": [
            {"type": "custom:horizon-card"}
        ]}]})
        self.assertEqual(err, "")
        self.assertEqual(rc, 0, out)
        self.assertIn("-> ALL DRAWN BY VITRO", out)

        rc, out, err = run_audit({"views": [{"path": "home", "cards": [
            {"type": "custom:horizon-card", "card_mod": {"style": "ha-card { --hc-day-color: red; }"}}
        ]}]})
        self.assertEqual(err, "")
        self.assertEqual(rc, 1, out)
        self.assertIn("BROWSER VIEW", out)

    def test_bubble_pop_up_bottom_sub_buttons_match_set_config_validation(self):
        def dash(sub_button):
            return {"views": [{"path": "home", "cards": [
                {"type": "tile", "entity": "light.a", "tap_action": {"action": "navigate", "navigation_path": "#kitchen"}},
                {"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#kitchen", "name": "Kitchen",
                 "sub_button": sub_button, "cards": []},
            ]}]}
        for label, sub in [
            ("empty-bottom", {"main": [], "bottom": []}),
            ("valid-bottom-and-group", {"main_layout": "rows", "main": [{"icon": "mdi:fan"}],
                                        "bottom": [{"name": "Lamp", "icon": "mdi:lamp"}, {"group": [{"name": "A", "icon": "mdi:fan"}]}]}),
        ]:
            with self.subTest(native=label):
                rc, out, err = run_audit(dash(sub))
                self.assertEqual(err, "")
                self.assertEqual(rc, 0, out)
                self.assertNotIn("WARN", out)
        for label, sub in [
            ("non-list-string", {"main": [], "bottom": "not-a-list"}),
            ("non-list-object", {"main": [], "bottom": {"icon": "mdi:fan"}}),
            ("object-name", {"main": [], "bottom": [{"name": {"states('light.a')": None}}]}),
            ("object-icon", {"main": [], "bottom": [{"icon": {"mdi:fan": None}}]}),
            ("group-object-name", {"main": [], "bottom": [{"group": [{"name": {"bad": 1}}]}]}),
            ("group-object-icon", {"main": [], "bottom": [{"group": [{"icon": {"bad": 1}}]}]}),
        ]:
            with self.subTest(fallback=label):
                rc, out, err = run_audit(dash(sub))
                self.assertEqual(err, "")
                self.assertEqual(rc, 0, out)
                self.assertIn("the pop-up opens in Home Assistant's frontend", out)


if __name__ == "__main__":
    unittest.main()

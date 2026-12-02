"""tools/vitro-parity/affected.py: which corpus cases a pull request's device parity run draws, and in how many shards."""
import json
import os
import shutil
import subprocess
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
import affected as A  # noqa: E402

CARDS = A.VITRO_SRC + "dev/glassworks/engine/vitro/cards/"

VIEW = """package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.GaugeCardView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.SharedLayout

/** Draws a view. */
class VitroView {
    private fun build(card: CardConfig): View {
        val margin = SharedLayout.margin()
        return when (card.type) {
            "tile" -> TileCardView(ctx, card)
            "custom:mushroom-entity-card",
            "custom:mushroom-person-card" -> TileCardView(ctx, card)
            // a comment arm
            "gauge" -> GaugeCardView(ctx, card)
            else -> WebIslandCardView(ctx, card)
        }
    }

    internal fun openMoreInfo(id: String) {
        val sheet = MoreInfoSheet(ctx)
    }
}
"""

TILE = """package dev.glassworks.engine.vitro.cards

private const val UNUSED = 1

private fun tilePadding(): Int = 4

/** The tile. */
class TileCardView(ctx: Ctx, card: CardConfig) {
    val pad = tilePadding()
    val text = cutText("x")
}
"""

GAUGE = """package dev.glassworks.engine.vitro.cards

class GaugeCardView(ctx: Ctx, card: CardConfig) {
    val t = cutText("y")
    val dial = DialView()
}

internal fun cutText(s: String): String = s

class DialView

object SharedLayout {
    fun margin() = 8
}
"""

MORE_INFO = """package dev.glassworks.engine.vitro.cards

class MoreInfoSheet(ctx: Ctx) {
    val dial = DialView()
}
"""


def module(**over):
    files = {A.VIEW_FILE: VIEW, CARDS + "TileCard.kt": TILE, CARDS + "Gauge.kt": GAUGE, CARDS + "MoreInfoSheet.kt": MORE_INFO}
    files.update(over)
    return A.Module(files)


def decl(m, path, name):
    return (path, name)


class KotlinTest(unittest.TestCase):
    def test_top_level_declarations_own_their_comments_and_know_private(self):
        ds = A.decls(TILE)
        self.assertEqual([(n, p) for n, _, _, p in ds], [("UNUSED", True), ("tilePadding", True), ("TileCardView", False)])
        tile = next(d for d in ds if d[0] == "TileCardView")
        self.assertEqual(TILE.split("\n")[tile[1] - 1], "/** The tile. */")
        self.assertEqual(A._decl_name("fun", "<T> List<T>.firstOr(x: T): T"), "firstOr")
        self.assertEqual(A._decl_name("val", "CardConfig.columns: Int get() = 3"), "columns")

    def test_the_card_switch_maps_classes_to_card_types(self):
        built, named, (a, b) = A.dispatch(VIEW)
        self.assertEqual(built["TileCardView"], {"tile", "custom:mushroom-entity-card", "custom:mushroom-person-card"})
        self.assertEqual(built["GaugeCardView"], {"gauge"})
        self.assertEqual(built["WebIslandCardView"], {A.ISLAND})
        self.assertTrue(VIEW.split("\n")[a - 1].strip().startswith("return when (card.type)"))

    def test_the_real_switch_parses(self):
        with open(os.path.join(A.ROOT, A.VIEW_FILE), encoding="utf-8") as fh:
            built, _, _ = A.dispatch(fh.read())
        self.assertIn("plant-status", built["PlantStatusCardView"])
        self.assertIn("custom:mushroom-template-card", built["TileCardView"])
        self.assertIn("tile", built["TileCardView"])

    def climb(self, *changed, m=None):
        m = m or module()
        return A.card_types((m, m), set(changed))

    def test_a_card_reaches_its_types(self):
        self.assertEqual(self.climb((CARDS + "TileCard.kt", "TileCardView")),
                         ({"tile", "custom:mushroom-entity-card", "custom:mushroom-person-card"}, None))

    def test_a_private_helper_reaches_the_card_in_its_file(self):
        self.assertEqual(self.climb((CARDS + "TileCard.kt", "tilePadding"))[0],
                         {"tile", "custom:mushroom-entity-card", "custom:mushroom-person-card"})

    def test_a_shared_helper_reaches_every_card_that_names_it(self):
        self.assertEqual(self.climb((CARDS + "Gauge.kt", "cutText"))[0],
                         {"tile", "custom:mushroom-entity-card", "custom:mushroom-person-card", "gauge"})

    def test_a_more_info_sheet_doesnt_carry_a_helper_to_every_card(self):
        # DialView: GaugeCardView and the sheet use it, and the sheet is VitroView's (where it opens): the gauge only.
        self.assertEqual(self.climb((CARDS + "Gauge.kt", "DialView")), ({"gauge"}, None))
        # The sheet itself: only VitroView's openMoreInfo names it, which never runs on a device screen.
        self.assertEqual(self.climb((CARDS + "MoreInfoSheet.kt", "MoreInfoSheet")), (set(), None))

    def test_what_vitroview_uses_outside_its_switch_draws_everything(self):
        types, why = self.climb((CARDS + "Gauge.kt", "SharedLayout"))
        self.assertIsNone(types)
        self.assertIn("`SharedLayout`, which Vitro's view uses outside its card switch", why)
        types, why = self.climb((A.VIEW_FILE, "VitroView"))
        self.assertIsNone(types)

    def test_a_private_declaration_nothing_names_reaches_nothing_but_a_public_one_is_an_entry_point(self):
        self.assertEqual(self.climb((CARDS + "TileCard.kt", "UNUSED")), (set(), None))
        m = module(**{CARDS + "Extra.kt": "package dev.glassworks.engine.vitro.cards\n\nclass Nobody\n"})
        types, why = self.climb((CARDS + "Extra.kt", "Nobody"), m=m)
        self.assertIsNone(types)
        self.assertIn("an entry point", why)

    def test_a_name_from_another_package_counts_only_when_imported(self):
        # VitroView (package ui) has a local named cutText but doesn't import the cards' one: not a use.
        view = VIEW.replace("val margin = SharedLayout.margin()", "val margin = SharedLayout.margin()\n        val cutText = 3")
        m = module(**{A.VIEW_FILE: view})
        self.assertEqual(self.climb((CARDS + "Gauge.kt", "cutText"), m=m)[0],
                         {"tile", "custom:mushroom-entity-card", "custom:mushroom-person-card", "gauge"})

    def test_changed_lines_map_to_declarations(self):
        m = module()
        lines = TILE.split("\n")
        n = lines.index("    val pad = tilePadding()") + 1
        self.assertEqual(m.at(CARDS + "TileCard.kt", [(n, n)]), {(CARDS + "TileCard.kt", "TileCardView")})
        # An import touches every declaration in its file.
        self.assertEqual(len(m.at(CARDS + "TileCard.kt", [(1, 1)])), 3)

    def test_a_comment_in_the_real_plant_card_picks_the_plant_cases(self):
        files = {}
        for d, _, names in os.walk(os.path.join(A.ROOT, A.VITRO_SRC)):
            for n in names:
                if n.endswith(".kt"):
                    p = os.path.join(d, n)
                    with open(p, encoding="utf-8") as fh:
                        files[os.path.relpath(p, A.ROOT)] = fh.read()
        m = A.Module(files)
        path = next(p for p, ds in m.decls.items() for d in ds if d[0] == "PlantStatusCardView")
        _, first, last, _ = next(d for d in m.decls[path] if d[0] == "PlantStatusCardView")
        types, why = A.card_types((m, m), m.at(path, [(last - 1, last - 1)]))
        self.assertEqual((types, why), ({"plant-status"}, None))
        cases = A.load_cases(A.ROOT)
        hit = A.cases_for_types(cases, types)
        self.assertTrue(hit)
        self.assertTrue(all("plant-status" in A.types_of(cases[c]) for c in hit))


def ch(*paths):
    return [("M", p) for p in paths]


class ChooseTest(unittest.TestCase):
    cases = {
        "tile-a": {"card": {"type": "tile", "entity": "light.a"}},
        "stack-a": {"card": {"type": "vertical-stack", "cards": [{"type": "tile"}, {"type": "gauge"}]}},
        "island-a": {"card": {"type": "custom:bar-card"}, "route": "island"},
        "pic-a": {"card": {"type": "picture", "image": "/local/pic-a.png"}},
        "mi-tile": {"card": {"type": "tile"}, "more_info": "light.a"},
        "t-tile": {"card": {"type": "tile", "entity": "light.a"}, "transition": {"states": {"light.a": None}}},
        **{c: {"card": {"type": "tile"}} for c in A.SMOKE},
    }

    def choose(self, *paths, **kw):
        return A.choose(ch(*paths), self.cases, **kw)

    def test_the_workflow_the_harness_and_the_label_draw_everything(self):
        for p in (".github/workflows/pr.yml", "tools/vitro-parity/device.mjs", "tools/vitro-parity/lib/batches.mjs",
                  "tools/vitro-parity/fakehome.py", "tools/perf/fakeha.py", "tools/vitro-parity/affected.py",
                  "engines/engine-vitro/src/androidTest/java/dev/glassworks/engine/vitro/device/DeviceParityRun.kt",
                  "engines/engine-vitro/src/test/java/dev/glassworks/engine/vitro/parity/DeviceParityReportTest.kt",
                  "engines/engine-vitro/build.gradle.kts", "engines/engine-gecko/src/main/java/X.kt",
                  "core/src/main/java/dev/glassworks/MainActivity.kt", "engines/engine-vitro/src/test/parity/home.json"):
            self.assertIsNotNone(self.choose(p).full, p)
        sel = self.choose("docs/ci.md", full_label=True)
        self.assertIn("device-full", sel.full)
        self.assertEqual(A.plan(sel, self.cases)["count"], A.FULL_SHARDS)

    def test_what_the_device_never_reads_skips_the_run(self):
        p = A.plan(self.choose("docs/vitro.md", "kiln/src/x.ts", "engines/engine-vitro/src/test/java/dev/glassworks/engine/vitro/parity/ParityRenderer.kt",
                               "engines/engine-vitro/src/test/parity/open.json"), self.cases)
        self.assertEqual((p["mode"], p["shards"]), ("skip", []))
        self.assertIn("**Skipped:**", "\n".join(p["summary"]))

    def test_a_host_only_harness_change_runs_the_smoke_set(self):
        p = A.plan(self.choose("tools/vitro-parity/report_issues.py"), self.cases)
        self.assertEqual((p["mode"], p["cases"], p["count"], p["affected"]), ("selected", list(A.SMOKE), 1, 0))
        # The smoke set is never this change's own: a stale known check there doesn't fail the run.
        self.assertEqual(p["affected_cases"], [])

    def test_corpus_changes_pick_their_cases(self):
        root = "engines/engine-vitro/src/test/parity/"
        sel = self.choose(root + "corpus/tile-a.json", root + "refs/s1/island-a.png", root + "fixtures/images/pic-a.png",
                          root + "device-known.json", device_known=lambda: {"w150/stack-a", "_comment"})
        self.assertIsNone(sel.full)
        self.assertEqual(sorted(sel.affected), ["island-a", "pic-a", "stack-a", "tile-a"])
        # A fixture no case names is shared: everything.
        self.assertIsNotNone(self.choose(root + "fixtures/fonts/shared.ttf").full)

    def test_native_options_pick_the_card_types_whose_entry_changed(self):
        sel = self.choose(A.NATIVE_OPTIONS, native_options=lambda: {"gauge"})
        self.assertEqual(sorted(sel.affected), ["stack-a"])
        self.assertIsNotNone(self.choose(A.NATIVE_OPTIONS, native_options=lambda: None).full)

    def test_the_island_page_picks_every_island(self):
        sel = self.choose(A.ISLAND_RES + "/frontend-watch.js")
        self.assertEqual(sorted(sel.affected), ["island-a"])

    def test_vitro_code_picks_the_cases_of_the_types_it_reaches(self):
        def kotlin():
            m = module()
            lines = GAUGE.split("\n")
            n = lines.index("    val t = cutText(\"y\")") + 1
            return (m, m), {CARDS + "Gauge.kt": ([(n, n)], [(n, n)])}
        sel = self.choose(CARDS + "Gauge.kt", kotlin=kotlin)
        self.assertEqual(sorted(sel.affected), ["stack-a"])
        p = A.plan(sel, self.cases)
        self.assertEqual((p["mode"], p["affected"], p["smoke"], p["count"]), ("selected", 1, len(A.SMOKE), 1))
        self.assertEqual(p["cases"], ["stack-a", *A.SMOKE])
        self.assertEqual(p["affected_cases"], ["stack-a"])

    def test_a_case_the_device_doesnt_draw_isnt_selected(self):
        sel = self.choose("engines/engine-vitro/src/test/parity/corpus/mi-tile.json")
        p = A.plan(sel, self.cases)
        self.assertEqual(p["mode"], "skip")
        self.assertIn("mi-tile", "\n".join(p["summary"]))

    def test_a_transition_is_drawn_on_the_device(self):
        sel = self.choose("engines/engine-vitro/src/test/parity/corpus/t-tile.json")
        p = A.plan(sel, self.cases)
        self.assertEqual(p["mode"], "selected")
        self.assertEqual(p["cases"], ["t-tile", *A.SMOKE])

    def test_shards_follow_the_case_count(self):
        many = {f"c{i:04d}": {"card": {"type": "tile"}} for i in range(2000)}
        many.update({c: {"card": {"type": "tile"}} for c in A.SMOKE})
        for n, want in ((1, 1), (A.CASES_PER_SHARD - len(A.SMOKE), 1), (A.CASES_PER_SHARD, 2), (300, 3), (1900, A.FULL_SHARDS)):
            sel = A.Selection()
            for i in range(n):
                sel.add(f"c{i:04d}", "x")
            p = A.plan(sel, many)
            self.assertEqual((p["count"], p["shards"]), (want, list(range(want))), n)


class CorpusTest(unittest.TestCase):
    cases = A.load_cases(A.ROOT)

    def test_the_smoke_set_is_in_the_corpus_and_drawn_on_the_device(self):
        for c in A.SMOKE:
            self.assertIn(c, self.cases)
            self.assertTrue(A.drawn(self.cases[c]), c)
        self.assertTrue(any(A.in_islands(self.cases[c]) for c in A.SMOKE))
        self.assertTrue(any(self.cases[c].get("view_config", {}).get("type") == "sections" for c in A.SMOKE))
        self.assertTrue(any(self.cases[c].get("transition") for c in A.SMOKE))

    @unittest.skipUnless(shutil.which("node"), "needs node")
    def test_drawn_is_batches_mjs_skip_reason(self):
        script = ("import { skipReason } from './lib/batches.mjs'; import { readFileSync } from 'node:fs';"
                  "const ids = JSON.parse(readFileSync(0, 'utf8')); const dir = process.argv[1];"
                  "console.log(JSON.stringify(ids.filter((id) => skipReason(JSON.parse(readFileSync(`${dir}/${id}.json`, 'utf8'))) === null)));")
        corpus = os.path.join(A.ROOT, A.PARITY, "corpus")
        out = subprocess.run(["node", "--input-type=module", "-e", script, corpus], cwd=os.path.dirname(HERE),
                             input=json.dumps(sorted(self.cases)), capture_output=True, text=True, check=True).stdout
        self.assertEqual(json.loads(out), sorted(c for c, v in self.cases.items() if A.drawn(v)))


    def test_the_github_output_names_the_affected_cases_apart_from_the_smoke_set(self):
        import tempfile
        with tempfile.TemporaryDirectory() as d:
            out = os.path.join(d, "out")
            # No change between a commit and itself: skipped, and no case is this change's own.
            with open(os.devnull, "w") as null:
                old, sys.stdout = sys.stdout, null
                try:
                    A.main(["--base", "HEAD", "--head", "HEAD", "--github-output", out])
                finally:
                    sys.stdout = old
            lines = open(out).read().splitlines()
        self.assertIn("mode=skip", lines)
        self.assertIn("affected_cases=", lines)

if __name__ == "__main__":
    unittest.main()

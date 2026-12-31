"""tools/vitro-parity/affected.py: which corpus cases a pull request's device parity run draws, and what it passes to the planner."""
import asyncio
import io
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
sys.path.insert(0, os.path.join(HERE, "..", ".."))
import affected as A  # noqa: E402
import scratch_git  # noqa: E402

scratch_git.leave_the_real_one()

ROOT = os.path.abspath(os.path.join(HERE, "..", "..", ".."))

CARDS = A.VITRO_SRC + "dev/glassworks/engine/vitro/cards/"

VIEW = """package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.SharedLayout

/** Draws a view. */
class VitroView {
    private fun build(card: CardConfig): View {
        val margin = SharedLayout.margin()
        return CardSpecs[card.type]?.build?.invoke(CardBuild(ctx, card)) ?: WebIslandCardView(ctx, card)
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

# The card specs: each type's build, and a helper two of them share.
SPECS = """package dev.glassworks.engine.vitro.cards

internal val MUSHROOM_SIZE = 1

internal object TileCardSpec : CardSpec(
    type = "tile",
    // The tile.
    build = { TileCardView(ctx, card) },
    masonry = 1,
)

internal object MushroomEntityCardSpec : CardSpec(
    type = "custom:mushroom-entity-card",
    build = {
        TileCardView(ctx, card)
    },
    masonry = MUSHROOM_SIZE,
)

internal object MushroomPersonCardSpec : CardSpec(
    type = "custom:mushroom-person-card",
    build = { TileCardView(ctx, card) },
    masonry = MUSHROOM_SIZE,
)

internal object GaugeCardSpec : CardSpec(
    type = "gauge",
    build = { GaugeCardView(ctx, card) },
)

internal object MapCardSpec : CardSpec(
    type = "map",
    build = null,
    fullHeight = true,
)

internal object EntitiesCardSpec : CardSpec(
    type = "entities",
    build = null,
)

internal object ErrorCardSpec : CardSpec(
    type = "error",
    build = null,
)
"""

REGISTRY = """package dev.glassworks.engine.vitro.cards

internal object CardSpecs {
    private val ALL = listOf(EntitiesCardSpec, ErrorCardSpec, GaugeCardSpec, MapCardSpec, MushroomEntityCardSpec, MushroomPersonCardSpec, TileCardSpec)
    operator fun get(type: String): CardSpec? = ALL.firstOrNull { it.type == type }
}
"""

MORE_INFO = """package dev.glassworks.engine.vitro.cards

class MoreInfoSheet(ctx: Ctx) {
    val dial = DialView()
}
"""


def module_files(**over):
    files = {A.VIEW_FILE: VIEW, CARDS + "TileCard.kt": TILE, CARDS + "Gauge.kt": GAUGE, CARDS + "MoreInfoSheet.kt": MORE_INFO,
             CARDS + "Specs.kt": SPECS, A.SPECS_FILE: REGISTRY}
    files.update(over)
    return files


def module(**over):
    return A.Module(module_files(**over))



_REAL = None


def real_module():
    """Vitro's own sources, read once."""
    global _REAL
    if _REAL is None:
        files = {}
        for d, _, names in os.walk(os.path.join(A.ROOT, A.VITRO_SRC)):
            for n in names:
                if n.endswith(".kt"):
                    p = os.path.join(d, n)
                    with open(p, encoding="utf-8") as fh:
                        files[os.path.relpath(p, A.ROOT).replace(os.sep, "/")] = fh.read()
        _REAL = A.Module(files)
    return _REAL


class KotlinTest(unittest.TestCase):
    def test_module_reads_committed_kotlin_in_one_batch(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(A, "ROOT", tmp):
            A.git("init", "-q")
            self.commit_files(tmp, {CARDS + "ignore.txt": "skip"})
            with self.assertRaisesRegex(ValueError, "No Kotlin sources"):
                A.module_at("HEAD")
            files = {CARDS + "A B.kt": "// café\r\nclass One", CARDS + "Other.kt": "class Two\n"}
            self.commit_files(tmp, files)
            os.remove(os.path.join(tmp, CARDS, "Other.kt"))
            with patch.object(A, "read_blobs", wraps=A.read_blobs) as read:
                self.assertEqual(A.module_at("HEAD").files, {
                    CARDS + "A B.kt": "// café\nclass One",
                    CARDS + "Other.kt": "class Two\n",
                })
                read.assert_called_once()
            with patch.object(A, "read_blobs", return_value=[None, None]):
                with self.assertRaisesRegex(ValueError, "Missing Kotlin source"):
                    A.module_at("HEAD")

    def commit_files(self, root, files):
        for path, text in files.items():
            dest = os.path.join(root, path)
            os.makedirs(os.path.dirname(dest), exist_ok=True)
            with open(dest, "wb") as f:
                f.write(text.encode())
        A.git("add", ".")
        A.git("-c", "user.name=Test", "-c", "user.email=test@example.invalid",
              "-c", "commit.gpgsign=false", "commit", "-qm", "fixture")

    def test_main_selects_the_case_for_a_committed_kotlin_edit(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(A, "ROOT", tmp):
            A.git("init", "-q")
            files = module_files()
            for card in ("tile", "gauge"):
                files[A.PARITY + "/corpus/" + card + "-a.json"] = json.dumps({"card": {"type": card}})
            self.commit_files(tmp, files)
            self.commit_files(tmp, {CARDS + "TileCard.kt": TILE.replace("Int = 4", "Int = 6")})
            out = os.path.join(tmp, "affected")
            with patch.object(sys, "stdout", new_callable=io.StringIO):
                A.main(["--base", "HEAD^", "--head", "HEAD", "--pr-no-full", "--affected-file", out])
            with open(out, encoding="utf-8") as f:
                self.assertEqual(f.read().splitlines(), ["tile-a"])
            incomplete = module_files()
            del incomplete[CARDS + "TileCard.kt"]
            with patch.object(A, "module_at", return_value=A.Module(incomplete)):
                with self.assertRaisesRegex(ValueError, "Missing changed Kotlin source"):
                    A.main(["--base", "HEAD^", "--head", "HEAD", "--pr-no-full"])

    def test_top_level_declarations_own_their_comments_and_know_private(self):
        ds = A.decls(TILE)
        self.assertEqual([(n, p) for n, _, _, p in ds], [("UNUSED", True), ("tilePadding", True), ("TileCardView", False)])
        tile = next(d for d in ds if d[0] == "TileCardView")
        self.assertEqual(TILE.split("\n")[tile[1] - 1], "/** The tile. */")
        self.assertEqual(A._decl_name("fun", "<T> List<T>.firstOr(x: T): T"), "firstOr")
        self.assertEqual(A._decl_name("val", "CardConfig.columns: Int get() = 3"), "columns")

    def test_the_registry_maps_classes_to_card_types(self):
        specs, built = A.dispatch(module())
        self.assertEqual(built["TileCardView"], {"tile", "custom:mushroom-entity-card", "custom:mushroom-person-card"})
        self.assertEqual(built["GaugeCardView"], {"gauge"})
        self.assertNotIn("MUSHROOM_SIZE", built)  # named outside a build
        self.assertEqual(specs[(CARDS + "Specs.kt", "TileCardSpec")], "tile")
        self.assertEqual(specs[(CARDS + "Specs.kt", "MapCardSpec")], "map")  # sizing only: no build
        self.assertEqual(len(specs), 7)

    def test_the_real_registry_parses(self):
        specs, built = A.dispatch(real_module())
        self.assertIn("plant-status", built["PlantStatusCardView"])
        self.assertIn("custom:mushroom-template-card", built["TileCardView"])
        self.assertIn("tile", built["TileCardView"])
        self.assertEqual(built["MushroomLightCardView"], {"custom:mushroom-light-card"})
        # Every spec CardSpecs lists, and each type once: the 78 types Vitro builds and the 3 it only sizes.
        with open(os.path.join(A.ROOT, A.SPECS_FILE), encoding="utf-8") as fh:
            listed = set(re.findall(r"^        (\w+),$", fh.read(), re.M))
        self.assertEqual({name for _, name in specs}, listed)
        self.assertEqual(len(set(specs.values())), len(specs))
        self.assertEqual(len(specs), 118)

    def climb(self, *changed, m=None):
        m = m or module()
        return A.card_types((m, m), set(changed))

    def test_a_tap_only_dialog_is_never_on_a_device_screen(self):
        # #1565 + #2212, on the real sources: HaButton → ConfirmView → HaConfirmDialog → VitroEngine must not force the
        # whole corpus; HaConfirmDialog and HaCodeDialog now run on the device via `dialog` cases (A.DIALOG), while
        # HaToast stays TAP_ONLY until #2213.
        m = real_module()
        types, why = self.climb((CARDS + "HaButton.kt", "HaButton"), m=m)
        self.assertIsNone(why)
        self.assertTrue(types)
        self.assertIn(A.DIALOG, types)
        self.assertEqual(self.climb((CARDS + "HaConfirmDialog.kt", "HaConfirmDialog"), m=m), ({A.DIALOG}, None))
        self.assertEqual(self.climb((CARDS + "HaCodeDialog.kt", "HaCodeDialog"), m=m), ({A.DIALOG}, None))
        self.assertEqual(self.climb((CARDS + "LogbookDetailView.kt", "LogbookDetailView"), m=m), ({A.DIALOG}, None))
        self.assertFalse(A.tap_only(A.VITRO_SRC + "dev/glassworks/engine/vitro/clarity/VitroClarity.kt"))
        dialog_cases = {"dialog-confirm-dark": {"dialog": "confirm"}, "tile-a": {"card": {"type": "tile"}}}
        self.assertEqual(A.cases_for_types(dialog_cases, {A.DIALOG}), {"dialog-confirm-dark": ["its dialog"]})
        # #2213: HaToast / HaToastHost run on toast cases (A.TOAST), rather than being skipped or forcing full corpus.
        self.assertTrue(A.toast_code(A.VITRO_SRC + "dev/glassworks/engine/vitro/ui/HaToast.kt"))
        for name in ("HaToast", "HaToastHost"):
            self.assertEqual(self.climb((A.VITRO_SRC + "dev/glassworks/engine/vitro/ui/HaToast.kt", name), m=m), ({A.TOAST}, None), name)
        toast_cases = {"toast-single-dark": {"toast": {"message": "Saved"}}, "tile-a": {"card": {"type": "tile"}}}
        self.assertEqual(A.cases_for_types(toast_cases, {A.TOAST}), {"toast-single-dark": ["its toast notification"]})

    def test_no_case_shows_the_welcome_bar(self):
        # Home's welcome bar (HomeWelcome.kt) is in A.NEVER_DRAWN because it's on Home Assistant's Home page alone (`/home`),
        # and no case opens that. The first one that does (#5447) takes the file off that list and gets its own route.
        self.assertTrue(A.never_drawn(A.VITRO_SRC + "dev/glassworks/engine/vitro/ui/HomeWelcome.kt"))
        corpus = os.path.join(A.ROOT, A.PARITY, "corpus")
        opened = set()
        for name in os.listdir(corpus):
            if name.endswith(".json"):
                with open(os.path.join(corpus, name), encoding="utf-8") as fh:
                    opened.add(re.split("[/?]", (json.load(fh).get("panel") or "/").lstrip("/"))[0])
        self.assertIn("security", opened)
        self.assertNotIn("home", opened)

    def test_loading_a_class_ahead_isnt_drawing_it(self):
        # IdleWarmup names cards, controls and tables to load them before the first page is prepared. Vitro's view starts
        # it, so a climb through it would call every change to one of them "on every card" (#5499).
        m = real_module()
        ui = A.VITRO_SRC + "dev/glassworks/engine/vitro/ui/"
        warmup = (ui + "IdleWarmup.kt", "IdleWarmup")
        code = m.code[warmup]
        for name in ("EntityRowControls", "HaSwitchView", "ClockCardView"):
            self.assertIn(name, m.uses[warmup], f"{name} is on the list")
            types, why = self.climb((next(p for p, ds in m.decls.items() if any(d[0] == name for d in ds)), name), m=m)
            self.assertIsNone(why, name)
            self.assertTrue(types, name)
        # The clock is loaded ahead by a call of its own, and still reaches only what draws a clock.
        self.assertEqual(self.climb((CARDS + "ClockCard.kt", "ClockCardView"), m=m)[0], {"clock"})
        # What it stands on: it builds nothing that could be on a screen. A new call here has to be a decision.
        self.assertEqual(set(re.findall(r"\b([A-Z]\w*)\s*\(", code)), {"AtomicBoolean", "AtomicInteger", "Runnable"})
        # A change to IdleWarmup itself still draws everything: it decides what a page finds loaded.
        self.assertIsNone(self.climb(warmup, m=m)[0])

    def test_a_native_page_reaches_the_panel_cases(self):
        # #2122: native panels (History, Activity, Add target picker) run on the device, so a change under panels/
        # reaches the panel cases (A.PANEL) rather than being ignored or forcing the full corpus, and a shared control
        # like HaButton reaches its card types plus A.PANEL.
        m = real_module()
        panels = A.VITRO_SRC + "dev/glassworks/engine/vitro/panels/"
        self.assertTrue(A.panel_code(panels + "SourcesPaneView.kt"))
        types, why = self.climb((CARDS + "HaButton.kt", "HaButton"), m=m)
        self.assertIsNone(why)
        self.assertIn(A.PANEL, types)
        for path, name in ((panels + "SourcesPaneView.kt", "SourcesPaneView"),
                           (panels + "HistoryPanelView.kt", "HistoryPanelView"),
                           (panels + "TargetPickerView.kt", "TargetPickerView")):
            self.assertEqual(self.climb((path, name), m=m), ({A.PANEL}, None), name)
        panel_cases = {"history-panel": {"panel": "/history"}, "tile-a": {"card": {"type": "tile"}}}
        self.assertEqual(A.cases_for_types(panel_cases, {A.PANEL}), {"history-panel": ["its native panel"]})
        self.assertIn("history-panel-picker-layout-dark", A.SMOKE)

    # Who names each declaration of the TAP_ONLY files, outside the More Info sheet and those files themselves: each a tap
    # handler, an error's toast, or the engine closing a dialog. affected.py stops the climb at these declarations
    # whoever names them, so a new user (a card drawing with HaCodeDialog's KeypadGrid) must be a decision: it fails here.
    TAP_ONLY_USERS = {
        ("HaCodeDialog.kt", "HaCodeDialog"): {"EntityRowControls.kt:EntityRowControls",
                                               "AlarmModes.kt:AlarmModeRequests",
                                               "IslandCodes.kt:IslandCodes",
                                               "TileCardModeFeatures.kt:protectedLock", "VitroEngine.kt:VitroEngine"},
        ("HaConfirmDialog.kt", "HaConfirmDialog"): {"EntityRowControls.kt:EntityRowControls",
                                                     "IslandActions.kt:confirm",
                                                     "AlarmModes.kt:AlarmModeRequests",
                                                     "TileButtonFeatures.kt:buildButtonFeature",
                                                     "TodoItemEditDialog.kt:TodoItemEditDialog",
                                                     "TodoListCard.kt:TodoListCardView",
                                                     "VitroCardContext.kt:VitroCardContext", "VitroEngine.kt:VitroEngine"},
        # The media card's button with the speakers opens it, as More Info's does (#4416).
        ("GroupSpeakersDialog.kt", "GroupSpeakersDialog"): {"MediaControlCard.kt:MediaControlCardView"},
        # A row's tap opens its entry's detail, its card closes it when it goes, and the engine when the page does (#3989).
        ("LogbookDetailDialog.kt", "LogbookDetailDialog"): {"VitroEngine.kt:VitroEngine"},
        ("LogbookDetailDialog.kt", "LogbookDetails"): {"LogbookCard.kt:LogbookCardView", "LogbookRows.kt:LogbookRows"},
    }

    def test_who_names_a_tap_only_declaration_is_pinned(self):
        m = real_module()
        found = {}
        for path, ds in m.decls.items():
            if not (A.tap_only(path) or A.dialog_code(path)):
                continue
            for name, _, _, _ in ds:
                users = {f"{k[0].split('/')[-1]}:{k[1]}" for k, names in m.uses.items()
                         if name in names and not A.never_drawn(k[0])}
                if users:
                    found[(path.split("/")[-1], name)] = users
        self.assertEqual(found, self.TAP_ONLY_USERS,
                         "a TAP_ONLY/DIALOG_FILES declaration has another user: if it draws with it, take its file out")

    def test_a_card_reaches_its_types(self):
        self.assertEqual(self.climb((CARDS + "TileCard.kt", "TileCardView")),
                         ({"tile", "custom:auto-entities", "custom:mushroom-entity-card", "custom:mushroom-person-card"}, None))

    def test_a_private_helper_reaches_the_card_in_its_file(self):
        self.assertEqual(self.climb((CARDS + "TileCard.kt", "tilePadding"))[0],
                         {"tile", "custom:auto-entities", "custom:mushroom-entity-card", "custom:mushroom-person-card"})

    def test_a_spec_reaches_its_own_type_alone(self):
        # The climb stops at a spec: the registry's lookup runs it for its type, not for every card VitroView builds.
        self.assertEqual(self.climb((CARDS + "Specs.kt", "MapCardSpec")), ({"map"}, None))
        # A helper only specs name reaches theirs.
        self.assertEqual(self.climb((CARDS + "Specs.kt", "MUSHROOM_SIZE")),
                         ({"custom:mushroom-entity-card", "custom:mushroom-person-card"}, None))

    def test_a_spec_a_card_looks_up_for_a_type_it_makes_up_reaches_that_cards_cases(self):
        # auto-entities builds a tile per entity, and an entities card when its config names none; entity-filter sizes
        # the entities card it makes; a card whose build failed is sized as `error`, any card.
        self.assertEqual(self.climb((CARDS + "Specs.kt", "TileCardSpec")), ({"tile", "custom:auto-entities"}, None))
        self.assertEqual(self.climb((CARDS + "Specs.kt", "EntitiesCardSpec")),
                         ({"entities", "custom:auto-entities", "entity-filter"}, None))
        types, why = self.climb((CARDS + "Specs.kt", "ErrorCardSpec"))
        self.assertIsNone(types)
        self.assertIn("`error`", why)

    def test_the_registrys_list_draws_everything(self):
        types, why = self.climb((A.SPECS_FILE, "CardSpecs"))
        self.assertIsNone(types)
        self.assertIn("the card registry's list changed", why)

    def test_a_shared_helper_reaches_every_card_that_names_it(self):
        self.assertEqual(self.climb((CARDS + "Gauge.kt", "cutText"))[0],
                         {"tile", "custom:auto-entities", "custom:mushroom-entity-card", "custom:mushroom-person-card", "gauge"})

    def test_a_more_info_sheet_doesnt_carry_a_helper_to_every_card(self):
        # DialView: GaugeCardView and the sheet use it, and the sheet is VitroView's (where it opens): the gauge and the
        # More Info cases, whose screens open the sheet.
        self.assertEqual(self.climb((CARDS + "Gauge.kt", "DialView")), ({"gauge", A.MORE_INFO}, None))
        # The sheet itself: only VitroView's openMoreInfo names it, which runs on a More Info case's screen alone.
        self.assertEqual(self.climb((CARDS + "MoreInfoSheet.kt", "MoreInfoSheet")), ({A.MORE_INFO}, None))

    def test_what_vitroview_names_only_where_its_sheet_opens_reaches_the_more_info_cases(self):
        view = (VIEW.replace("        val sheet = MoreInfoSheet(ctx)\n", "        val sheet = MoreInfoSheet(ctx)\n        val at = SheetPlace.top()\n")
                .replace("import dev.glassworks.engine.vitro.cards.SharedLayout\n",
                         "import dev.glassworks.engine.vitro.cards.SharedLayout\nimport dev.glassworks.engine.vitro.cards.SheetPlace\n"))
        gauge = GAUGE + "\nobject SheetPlace {\n    fun top() = 40\n}\n"
        m = module(**{A.VIEW_FILE: view, CARDS + "Gauge.kt": gauge})
        self.assertEqual(self.climb((CARDS + "Gauge.kt", "SheetPlace"), m=m), ({A.MORE_INFO}, None))

    def test_what_vitroview_uses_draws_everything(self):
        types, why = self.climb((CARDS + "Gauge.kt", "SharedLayout"))
        self.assertIsNone(types)
        self.assertIn("`SharedLayout`, which Vitro's view uses to draw every card", why)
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
                         {"tile", "custom:auto-entities", "custom:mushroom-entity-card", "custom:mushroom-person-card", "gauge"})

    def test_changed_lines_map_to_declarations(self):
        m = module()
        lines = TILE.split("\n")
        n = lines.index("    val pad = tilePadding()") + 1
        self.assertEqual(m.at(CARDS + "TileCard.kt", [(n, n)]), {(CARDS + "TileCard.kt", "TileCardView")})
        # An import touches every declaration in its file.
        self.assertEqual(len(m.at(CARDS + "TileCard.kt", [(1, 1)])), 3)

    def test_a_comment_in_the_real_plant_card_picks_the_plant_cases(self):
        m = real_module()
        path = next(p for p, ds in m.decls.items() for d in ds if d[0] == "PlantStatusCardView")
        _, first, last, _ = next(d for d in m.decls[path] if d[0] == "PlantStatusCardView")
        types, why = A.card_types((m, m), m.at(path, [(last - 1, last - 1)]))
        self.assertEqual((types, why), ({"plant-status"}, None))
        cases = A.Corpus(A.ROOT)
        hit = A.cases_for_types(cases, types)
        self.assertTrue(hit)
        self.assertTrue(all("plant-status" in A.types_of(cases[c]) for c in hit))

    # ---- narrowings (2026-12-02): what used to draw everything and doesn't, each with what still does

    def test_a_raw_strings_javascript_is_not_a_declaration(self):
        # JavaScript at column 0 in a Kotlin raw string: its `class` lines belong to the declaration holding the string.
        text = ("package dev.glassworks.engine.vitro.cards\n\nclass IslandPage {\n    val js = \"\"\"\n"
                "class VitroSlider extends HTMLElement {\n}\nfun x() {}\n\"\"\".trimIndent()\n}\n\nclass After\n")
        self.assertEqual([d[0] for d in A.decls(text)], ["IslandPage", "After"])
        # A file that doesn't lex (an unclosed string) keeps every column-0 declaration, as before.
        self.assertEqual([d[0] for d in A.decls("class A {\n    val s = \"\"\"\n}\nclass B\n")], ["A", "B"])

    def test_a_class_named_only_as_a_type_doesnt_carry_the_climb(self):
        # Culling checks `v is TileCardView`, and VitroView uses the cull: a tile change reaches only the tile's
        # types, since a TileCardView exists only where a spec's build made one.
        cull = ("package dev.glassworks.engine.vitro.ui\n\nimport dev.glassworks.engine.vitro.cards.TileCardView\n\n"
                "class Cull {\n    fun keep(v: View): Boolean = v is TileCardView || (v as? TileCardView.Inner) != null\n}\n")
        view = VIEW.replace("val margin = SharedLayout.margin()", "val margin = SharedLayout.margin()\n        val c = Cull()")
        tile = TILE.replace("    val text = cutText(\"x\")\n}", "    val text = cutText(\"x\")\n    class Inner\n}")
        m = module(**{A.VIEW_FILE: view, A.VITRO_SRC + "dev/glassworks/engine/vitro/ui/Cull.kt": cull, CARDS + "TileCard.kt": tile})
        self.assertEqual(self.climb((CARDS + "TileCard.kt", "TileCardView"), m=m)[0],
                         {"tile", "custom:auto-entities", "custom:mushroom-entity-card", "custom:mushroom-person-card"})
        # Building one, a subclass, its companion, an object in it, `X::class` or a typealias all carry it.
        for use in ("TileCardView(ctx, card)", "TileCardView.forCard(card)", "TileCardView.Defaults",
                    "TileCardView::class", "TileCardView.Inner()", "TileCardView.PADDING"):
            c = cull.replace("v is TileCardView ||", f"{use} != null ||")
            m = module(**{A.VIEW_FILE: view, A.VITRO_SRC + "dev/glassworks/engine/vitro/ui/Cull.kt": c, CARDS + "TileCard.kt": tile})
            types, why = self.climb((CARDS + "TileCard.kt", "TileCardView"), m=m)
            self.assertIsNone(types, use)
            self.assertIn("`Cull`, which Vitro's view uses to draw every card", why)
        for user in ("class Big(ctx: Ctx) : TileCardView(ctx, card)", "typealias Tile2 = TileCardView"):
            c = f"package dev.glassworks.engine.vitro.ui\n\nimport dev.glassworks.engine.vitro.cards.TileCardView\n\n{user}\n"
            m = module(**{A.VITRO_SRC + "dev/glassworks/engine/vitro/ui/Big.kt": c, CARDS + "TileCard.kt": tile})
            types, why = self.climb((CARDS + "TileCard.kt", "TileCardView"), m=m)
            self.assertIsNone(types, user)
            self.assertIn("an entry point", why)
        # Only classes: an interface's default code runs in whatever implements it.
        self.assertFalse(A.names_as_type_only("class Y : X", "X", set()))

    def test_a_member_imported_from_a_class_counts_as_using_it(self):
        # `import ….SharedLayoutHolder.Companion.margin`: the file names `margin`, never the class.
        holder = "package dev.glassworks.engine.vitro.cards\n\nclass SharedLayoutHolder {\n    companion object {\n        fun margin() = 8\n    }\n}\n"
        view = VIEW.replace("import dev.glassworks.engine.vitro.cards.SharedLayout\n",
                            "import dev.glassworks.engine.vitro.cards.SharedLayout\nimport dev.glassworks.engine.vitro.cards.SharedLayoutHolder.Companion.margin\n"
                            ).replace("val margin = SharedLayout.margin()", "val margin = margin()")
        m = module(**{A.VIEW_FILE: view, CARDS + "Holder.kt": holder})
        types, why = self.climb((CARDS + "Holder.kt", "SharedLayoutHolder"), m=m)
        self.assertIsNone(types)
        self.assertIn("which Vitro's view uses to draw every card", why)

    def test_the_view_layout_arm_draws_layout_card_for_its_view_types(self):
        layout = ("package dev.glassworks.engine.vitro.cards\n\nclass LayoutCardView(ctx: Ctx, card: CardConfig, b: Any, w: Int) {\n"
                  "    class PinnedSlot(ctx: Ctx)\n}\n")
        model = ("package dev.glassworks.engine.vitro.model\n\nclass ViewConfig(val type: String) {\n"
                 "    val layoutCardType: String? get() = type.takeIf { it in LAYOUT_CARD_VIEW_TYPES }?.removePrefix(\"custom:\")\n}\n\n"
                 "val LAYOUT_CARD_VIEW_TYPES: Set<String> =\n    setOf(\"custom:grid-layout\", \"custom:vertical-layout\")\n")
        tree = ("    private fun buildViewTree(view: ViewConfig): View {\n"
                "        val layoutCard = view.layoutCardType\n"
                "        val container: View = when {\n"
                "            layoutCard != null -> LayoutCardView(ctx, card, { child ->\n"
                "                LayoutCardView.PinnedSlot(context)\n"
                "            }, widthDp)\n"
                "            else -> masonry()\n"
                "        }\n"
                "    }\n\n")
        view = (VIEW.replace("import dev.glassworks.engine.vitro.cards.SharedLayout\n",
                             "import dev.glassworks.engine.vitro.cards.SharedLayout\nimport dev.glassworks.engine.vitro.cards.LayoutCardView\n")
                .replace("    internal fun openMoreInfo", tree + "    internal fun openMoreInfo"))
        spec = '\ninternal object LayoutCardSpec : CardSpec(\n    type = "custom:layout-card",\n    build = { LayoutCardView(ctx, card, b, 1) },\n)\n'
        files = {A.VIEW_FILE: view, CARDS + "Layout.kt": layout + spec, A.MODEL_FILE: model}
        types, why = self.climb((CARDS + "Layout.kt", "LayoutCardView"), m=module(**files))
        self.assertEqual((types, why), ({"custom:layout-card", "custom:grid-layout", "custom:vertical-layout"}, None))
        # VitroView names it anywhere else: everything.
        other = view.replace("        val layoutCard = view.layoutCardType\n", "        val layoutCard = view.layoutCardType\n        val pre = LayoutCardView.PinnedSlot(context)\n")
        types, why = self.climb((CARDS + "Layout.kt", "LayoutCardView"), m=module(**{**files, A.VIEW_FILE: other}))
        self.assertIsNone(types)
        self.assertIn("which Vitro's view uses to draw every card", why)
        # The view types can't be read: everything.
        types, _ = self.climb((CARDS + "Layout.kt", "LayoutCardView"), m=module(**{**files, A.MODEL_FILE: model.replace("LAYOUT_CARD_VIEW_TYPES }", "KINDS }")}))
        self.assertIsNone(types)

    def test_the_real_view_layout_arm_parses(self):
        with open(os.path.join(A.ROOT, A.VIEW_FILE), encoding="utf-8") as fh:
            view = fh.read()
        with open(os.path.join(A.ROOT, A.MODEL_FILE), encoding="utf-8") as fh:
            model = fh.read()
        m = A.Module({A.VIEW_FILE: view})
        name, x, y, _ = next(d for d in m.decls[A.VIEW_FILE] if d[0] == "VitroView")
        outside = A.drawing_lines(view.split("\n"), x, y, index=True)
        self.assertIn("custom:grid-layout", A.view_layout_types(view, outside, model))


def ch(*paths):
    return [("M", p) for p in paths]


class ChooseTest(unittest.TestCase):
    cases = {
        "tile-a": {"card": {"type": "tile", "entity": "light.a"}},
        "stack-a": {"card": {"type": "vertical-stack", "cards": [{"type": "tile"}, {"type": "gauge"}]}},
        "island-a": {"card": {"type": "custom:bar-card"}, "route": "island"},
        "pic-a": {"card": {"type": "picture", "image": "/local/pic-a.png"}},
        "mi-tile": {"card": {"type": "tile"}, "more_info": "light.a"},
        "fe-tile": {"card": {"type": "tile"}, "route": "frontend"},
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
        # Non-pr.yml workflows do not trigger or widen the device parity run.
        for p in (".github/workflows/core-emulators.yml", ".github/workflows/web-deploy.yml",
                  ".github/workflows/release.yml", ".github/workflows/discord-releases.yml"):
            self.assertIsNone(self.choose(p).full, p)
            self.assertEqual(A.plan(self.choose(p), self.cases)["mode"], "skip", p)
        sel = self.choose("docs/ci.md", full_label=True)
        self.assertIn("device-full", sel.full)
        self.assertEqual(A.plan(sel, self.cases)["mode"], "full")
        # With pr_no_full, shared changes draw smoke (+ directly affected) unless device-full is set.
        shared = self.choose("core/src/main/java/dev/glassworks/MainActivity.kt")
        downgraded = A.plan(shared, self.cases, pr_no_full=True)
        self.assertEqual(downgraded["mode"], "selected")
        self.assertEqual(downgraded["cases"], list(A.SMOKE))
        self.assertEqual(downgraded["affected_cases"], [])
        self.assertIn("device-full", "\n".join(downgraded["summary"]))
        # Explicit full label still draws everything even when pr_no_full is active.
        with patch.object(A, "changed_files", return_value=[("M", "core/src/main/java/dev/glassworks/MainActivity.kt")]):
            with patch.object(sys, "stdout", new_callable=io.StringIO) as out:
                A.main(["--base", "HEAD", "--pr-no-full", "--full-label", "--json"])
                self.assertEqual(json.loads(out.getvalue())["mode"], "full")
            with patch.object(sys, "stdout", new_callable=io.StringIO) as out:
                A.main(["--base", "HEAD", "--pr-no-full", "--json"])
                self.assertEqual(json.loads(out.getvalue()), {"mode": "selected", "cases": list(A.SMOKE)})

    def test_a_shared_change_keeps_the_cards_the_rest_of_the_change_reaches(self):
        # #3949: a chart's change drew no chart once the same pull request also changed the card list or pr.yml.
        m = module()

        def lines(path, name):
            return next([(x, y)] for n, x, y, _ in m.decls[path] if n == name)
        dial = {CARDS + "Gauge.kt": lines(CARDS + "Gauge.kt", "DialView")}  # the gauge, and the More Info sheet
        listed = {A.SPECS_FILE: lines(A.SPECS_FILE, "CardSpecs")}
        margin = {CARDS + "Gauge.kt": dial[CARDS + "Gauge.kt"] + lines(CARDS + "Gauge.kt", "SharedLayout")}
        gauges = ["mi-tile", "stack-a"]
        for shared, ranges in (((), dial), ((), {**dial, **listed}), ((), margin), ((".github/workflows/pr.yml",), dial)):
            sel = self.choose(*shared, *ranges, kotlin=lambda r=ranges: ((m, m), {p: (x, x) for p, x in r.items()}), pr_no_full=True)
            plan = A.plan(sel, self.cases, pr_no_full=True)
            self.assertEqual((plan["mode"], plan["affected_cases"]), ("selected", gauges), (shared, list(ranges)))
            self.assertEqual(sel.full is None, not shared and ranges is dial)
            # With the label everything is drawn, and the change's own cases are the same ones (#1612).
            sel = self.choose(*shared, *ranges, kotlin=lambda r=ranges: ((m, m), {p: (x, x) for p, x in r.items()}),
                              full_label=True, pr_no_full=True)
            plan = A.plan(sel, self.cases, full_label=True)
            self.assertEqual((plan["mode"], plan["cases"], plan["affected"], plan["affected_cases"]), ("full", [], 2, gauges))
            # A push that draws everything has none.
            self.assertEqual(A.plan(sel, self.cases)["affected_cases"], [])
        # A declaration more cases than the limit draw with is shared too: the smoke set checks it.
        with patch.object(A, "SHARED_CASES", 1):
            sel = self.choose(*dial, kotlin=lambda: ((m, m), {p: (x, x) for p, x in dial.items()}), pr_no_full=True)
        self.assertIn("`DialView`, which 2 cases draw with", sel.full)
        self.assertEqual(A.plan(sel, self.cases, pr_no_full=True)["cases"], list(A.SMOKE))
        summary = "\n".join(A.plan(sel, self.cases, pr_no_full=True)["summary"])
        self.assertIn("**1 changed declaration(s) left out as shared.**", summary)
        self.assertIn("- `Gauge.kt`, `DialView`: 2 cases, not drawn", summary)
        # Anywhere else, one shared change still draws everything.
        ranges = {**dial, **listed}
        sel = self.choose(*ranges, kotlin=lambda: ((m, m), {p: (x, x) for p, x in ranges.items()}))
        self.assertEqual(A.plan(sel, self.cases)["mode"], "full")

    def test_the_summary_names_every_declaration_left_out(self):
        # #3949: what isn't drawn on the pull request is said, so its author can ask for the full draw.
        def lines(left_out):
            sel = A.Selection()
            sel.everything("shared")
            sel.left_out = left_out
            return [x for x in A.plan(sel, self.cases, pr_no_full=True)["summary"] if "not drawn" in x or " more, " in x]
        self.assertEqual(lines([]), [])
        few = [((CARDS + "Few.kt", "few"), 151, "w"), ((CARDS + "Chart.kt", "ChartView"), 949, "w"), ((A.VIEW_FILE, "VitroView"), None, "w")]
        self.assertEqual(lines(few), ["- `VitroView.kt`, `VitroView`: every case, not drawn",
                                      "- `Chart.kt`, `ChartView`: 949 cases, not drawn", "- `Few.kt`, `few`: 151 cases, not drawn"])
        many = lines([((CARDS + "Many.kt", f"d{n}"), n, "w") for n in range(200, 225)])
        self.assertEqual((len(many), many[0], many[19], many[20]), (21, "- `Many.kt`, `d224`: 224 cases, not drawn",
                         "- `Many.kt`, `d205`: 205 cases, not drawn", "- … and 5 more, 25 in all"))

    def test_what_the_device_comparison_scores_with_draws_everything(self):
        # DeviceParityReportTest, the comparison the device job runs, and every object of the harness's test tree it
        # calls (NeighbourSpill's masks, ParityGates' thresholds, ParityDiff's crops) stay device-wide: a change to
        # one changes the device run's scores (PR #799's review, finding 6).
        tree = os.path.join(ROOT, "engines/engine-vitro/src/test/java/dev/glassworks/engine/vitro/parity")
        objects = {m for f in os.listdir(tree) if f.endswith(".kt")
                   for m in re.findall(r"(?m)^(?:internal )?object (\w+)", open(os.path.join(tree, f), encoding="utf-8").read())
                   if f == m + ".kt"}
        with open(os.path.join(tree, "DeviceParityReportTest.kt"), encoding="utf-8") as f:
            report = f.read()
        used = {o for o in objects if re.search(rf"\b{o}\.", report)}
        self.assertTrue({"NeighbourSpill", "ParityGates", "ParityDiff"} <= used, used)
        # ParityGates also delegates scoring to helpers such as LocalInk.
        with open(os.path.join(tree, "ParityGates.kt"), encoding="utf-8") as f:
            gates = f.read()
        used.update(o for o in objects if re.search(rf"\b{o}\.", gates))
        self.assertIn("LocalInk", used)
        for o in sorted(used):
            p = f"engines/engine-vitro/src/test/java/dev/glassworks/engine/vitro/parity/{o}.kt"
            self.assertIsNotNone(self.choose(p).full, p)

    def test_what_the_device_never_reads_skips_the_run(self):
        p = A.plan(self.choose("docs/vitro.md", "kiln/src/x.ts", "engines/engine-vitro/src/test/java/dev/glassworks/engine/vitro/parity/ParityRenderer.kt",
                               "engines/engine-vitro/src/test/parity/open.json"), self.cases)
        self.assertEqual((p["mode"], p["cases"]), ("skip", []))
        self.assertIn("**Skipped:**", "\n".join(p["summary"]))

    def test_the_oracles_running_has_own_code_are_host_only(self):
        # They run HA's frontend on the host for the unit tests' fixtures (HomeOverviewOracleTest, EnergyOracleTest): no
        # device screen reads them, so a change to one draws the smoke set, not the whole corpus.
        for oracle in ("tools/vitro-parity/home-overview-oracle.mjs", "tools/vitro-parity/energy-oracle.mjs"):
            p = A.plan(self.choose(oracle), self.cases)
            self.assertEqual((p["mode"], p["cases"]), ("selected", list(A.SMOKE)), oracle)

    def test_the_element_theme_generator_is_host_only(self):
        p = A.plan(self.choose("tools/vitro-parity/ha-element-vars.mjs"), self.cases)
        self.assertEqual((p["mode"], p["cases"]), ("selected", list(A.SMOKE)))

    def test_a_host_only_harness_change_runs_the_smoke_set(self):
        p = A.plan(self.choose("tools/vitro-parity/report_issues.py"), self.cases)
        self.assertEqual((p["mode"], p["cases"], p["affected"]), ("selected", list(A.SMOKE), 0))
        # The smoke set is never this change's own: a stale known check there doesn't fail the run.
        self.assertEqual(p["affected_cases"], [])

    def test_the_panels_own_text_and_pages_run_the_smoke_set(self):
        # A language's catalogs (docs/i18n.md) are read by the panel's settings, overlays and setup, never by a card.
        cat = "core/src/main/resources/dev/glassworks/i18n/onboarding/fr.json"
        p = A.plan(self.choose(cat), self.cases)
        self.assertEqual((p["mode"], p["cases"], p["affected"]), ("selected", list(A.SMOKE), 0))
        # So do the pages the panel serves a browser: Manage's script and the /setup bundle.
        for page in ("core/src/main/assets/setup/setup.js", "core/src/main/assets/manage/panels.js"):
            self.assertEqual(A.plan(self.choose(page), self.cases)["mode"], "selected", page)
            self.assertIsNone(self.choose(page).full, page)
        # ... but the core's code still draws everything, alongside a catalog or alone.
        self.assertIsNotNone(self.choose(cat, "core/src/main/java/dev/glassworks/MainActivity.kt").full)
        self.assertIsNotNone(self.choose("core/src/main/resources/dev/glassworks/other.json").full)

    def test_corpus_changes_pick_their_cases(self):
        root = "engines/engine-vitro/src/test/parity/"
        sel = self.choose(root + "corpus/tile-a.json", root + "refs/s1/island-a.png", root + "fixtures/images/pic-a.png",
                          root + "device-known.json", device_known=lambda: {"w150/stack-a", "_comment"})
        self.assertIsNone(sel.full)
        self.assertEqual(sorted(sel.affected), ["island-a", "pic-a", "stack-a", "tile-a"])
        # A fixture no case names is shared: everything.
        self.assertIsNotNone(self.choose(root + "fixtures/fonts/shared.ttf").full)

    def test_ref_json_provenance_only_diff_does_not_affect_case(self):
        root = "engines/engine-vitro/src/test/parity/"
        base = {"case": "tile-a", "frame": "s1", "stable": True, "viewport": {"width": 498, "height": 120}}
        prov_only = {**base, "source": "fakeha", "haVersion": "2026.12.0b2", "now": 1794499680000, "pngSha256": "a" * 64}
        self.assertTrue(A.ref_json_diff_is_provenance_only(base, prov_only))
        self.assertTrue(A.ref_json_diff_is_provenance_only(prov_only, {**prov_only, "pngSha256": "b" * 64}))
        # A stamp of the capture environment's revision (#1869) records where it was taken, not what was drawn.
        self.assertTrue(A.ref_json_diff_is_provenance_only(base, {**base, "captureEnv": 2}))
        # Any non-provenance change (added, modified, removed, nested) still affects the case.
        self.assertFalse(A.ref_json_diff_is_provenance_only(base, {**prov_only, "stable": False}))
        self.assertFalse(A.ref_json_diff_is_provenance_only(base, {**prov_only, "viewport": {"width": 498, "height": 121}}))
        self.assertFalse(A.ref_json_diff_is_provenance_only(base, {**prov_only, "extra": 1}))
        self.assertFalse(A.ref_json_diff_is_provenance_only(None, prov_only))
        self.assertFalse(A.ref_json_diff_is_provenance_only([base], [prov_only]))

        # Provenance-only ref JSON does not select its case; host-only + provenance-only runs only smoke.
        ref_json = root + "refs/s1/tile-a.json"
        ref_png = root + "refs/s1/tile-a.png"
        sel = self.choose(ref_json, ref_provenance_only=lambda p: p == ref_json)
        self.assertEqual(sel.affected, {})
        self.assertEqual(A.plan(sel, self.cases)["mode"], "skip")
        sel_with_host = self.choose(ref_json, "tools/vitro-parity/capture.mjs", ref_provenance_only=lambda p: p == ref_json)
        p_host = A.plan(sel_with_host, self.cases)
        self.assertEqual((p_host["mode"], p_host["affected"], p_host["affected_cases"]), ("selected", 0, []))
        # Non-provenance ref JSON change, missing predicate, or any PNG change still affects the case.
        self.assertEqual(sorted(self.choose(ref_json, ref_provenance_only=lambda p: False).affected), ["tile-a"])
        self.assertEqual(sorted(self.choose(ref_json).affected), ["tile-a"])
        self.assertEqual(sorted(self.choose(ref_png, ref_provenance_only=lambda p: True).affected), ["tile-a"])

    def test_ref_provenance_only_paths_reads_real_git_diffs(self):
        with tempfile.TemporaryDirectory() as tmp:
            def run_git(*args):
                subprocess.run(["git", "-C", tmp, *args], check=True, capture_output=True, text=True)

            run_git("init", "-q")
            run_git("config", "user.email", "test@example.invalid")
            run_git("config", "user.name", "Test")
            refs = os.path.join(tmp, A.PARITY, "refs", "s1")
            os.makedirs(refs, exist_ok=True)
            base_obj = {"case": "c", "frame": "s1", "stable": True, "height": 100}
            for name in ("prov-only.json", "real-change.json", "broken.json"):
                with open(os.path.join(refs, name), "w", encoding="utf-8") as fh:
                    json.dump(base_obj, fh)
            with open(os.path.join(refs, "prov-only.png"), "wb") as fh:
                fh.write(b"\x89PNG\r\n\x1a\nbase")
            run_git("add", ".")
            run_git("commit", "-q", "-m", "base")

            # Modify prov-only.json with provenance keys only.
            with open(os.path.join(refs, "prov-only.json"), "w", encoding="utf-8") as fh:
                json.dump({**base_obj, "source": "fakeha", "haVersion": "2026.12.0b2", "now": 1794499680000, "pngSha256": "0" * 64}, fh)
            # Modify real-change.json with provenance + a real field change.
            with open(os.path.join(refs, "real-change.json"), "w", encoding="utf-8") as fh:
                json.dump({**base_obj, "source": "fakeha", "height": 101}, fh)
            # Modify broken.json to invalid JSON.
            with open(os.path.join(refs, "broken.json"), "w", encoding="utf-8") as fh:
                fh.write("{broken")
            # Add a new ref JSON (must always count as affected).
            with open(os.path.join(refs, "added.json"), "w", encoding="utf-8") as fh:
                json.dump({**base_obj, "source": "fakeha"}, fh)
            # Modify a PNG (must always count as affected).
            with open(os.path.join(refs, "prov-only.png"), "wb") as fh:
                fh.write(b"\x89PNG\r\n\x1a\nhead")
            run_git("add", ".")
            run_git("commit", "-q", "-m", "head")

            changes = A.changed_files("HEAD~1", "HEAD", root=tmp)
            got = A.ref_provenance_only_paths("HEAD~1", "HEAD", changes, root=tmp)
            self.assertEqual(got, {f"{A.PARITY}/refs/s1/prov-only.json"})

    def test_native_options_pick_the_card_types_whose_entry_changed(self):
        sel = self.choose(A.NATIVE_OPTIONS, native_options=lambda: {"gauge"})
        self.assertEqual(sorted(sel.affected), ["stack-a"])
        self.assertIsNotNone(self.choose(A.NATIVE_OPTIONS, native_options=lambda: None).full)

    def test_native_options_follow_the_defs_a_card_names(self):
        a = {"version": 1, "about": "x", "defs": {"icon": "any", "buttonCard": {"keys": {"icon": "@icon"}}, "bool": {"values": [True, False]}},
             "common": {"type": "any", "theme": "@bool"}, "cards": {"button": "@buttonCard", "gauge": {"keys": {"x": "any"}}, "tile": {"keys": {"icon": "@icon"}}},
             "view": {"keys": {"title": "any"}}}
        b = json.loads(json.dumps(a))
        b["defs"]["buttonColor"] = {"values": ["red"]}
        b["defs"]["buttonCard"]["keys"]["color"] = "@buttonColor"
        self.assertEqual(A.native_options_types(a, b), {"button"})
        # A def two cards name, through another def: both.
        b2 = json.loads(json.dumps(a))
        b2["defs"]["icon"] = {"pattern": "^mdi:"}
        self.assertEqual(A.native_options_types(a, b2), {"button", "tile"})
        # A def `common` names, `common`, `view` or the version: every card.
        for change in (lambda d: d["defs"].update(bool={"values": [True]}), lambda d: d["common"].update(x="any"),
                       lambda d: d["view"]["keys"].update(icon="any"), lambda d: d.update(version=2)):
            b3 = json.loads(json.dumps(a))
            change(b3)
            self.assertIsNone(A.native_options_types(a, b3))
        # Only `about`: no card.
        self.assertEqual(A.native_options_types(a, {**a, "about": "y"}), set())

    def test_a_vitro_resource_picks_the_cards_whose_code_reads_it(self):
        res = A.VITRO_RES + "/calendar/fullcalendar-locales.json"
        reader = ('package dev.glassworks.engine.vitro.cards\n\nobject GaugeWords {\n'
                  '    private const val RESOURCE = "/dev/glassworks/engine/vitro/calendar/fullcalendar-locales.json"\n'
                  '    val table = GaugeWords::class.java.getResourceAsStream(RESOURCE)\n}\n')
        gauge = GAUGE.replace('val t = cutText("y")', 'val t = GaugeWords.table')

        def kotlin(files):
            def k():
                m = module(**files)
                return (m, m), {}
            return k
        files = {CARDS + "Words.kt": reader, CARDS + "Gauge.kt": gauge}
        sel = self.choose(res, kotlin=kotlin(files))
        self.assertIsNone(sel.full)
        self.assertEqual(sorted(sel.affected), ["stack-a"])
        self.assertTrue(any("read by `GaugeWords`" in r for r in sel.reasons))
        # A folder named in a path (`"$ROOT/${tag}.json"`) reads every file in it.
        folder = reader.replace("calendar/fullcalendar-locales.json", "calendar").replace("(RESOURCE)", '("$RESOURCE/${tag}.json")')
        self.assertEqual(sorted(self.choose(res, kotlin=kotlin({**files, CARDS + "Words.kt": folder})).affected), ["stack-a"])
        # Nothing names it, or some code reads a resource by a path with no folder in it: everything.
        self.assertIn("no Kotlin in Vitro names it", self.choose(res, kotlin=kotlin({CARDS + "Gauge.kt": GAUGE})).full)
        blind = reader.replace("    val table", '    val other = GaugeWords::class.java.getResourceAsStream(name + ".json")\n    val table')
        blind = blind.replace('private const val RESOURCE = "/dev/glassworks/engine/vitro/calendar/fullcalendar-locales.json"', 'private const val RESOURCE = "fullcalendar-locales.json"')
        self.assertIn("can't be traced", self.choose(res, kotlin=kotlin({**files, CARDS + "Words.kt": blind})).full)
        # Resources outside Vitro's own folder stay device-wide.
        self.assertIsNotNone(self.choose("engines/engine-vitro/src/main/resources/META-INF/x.txt").full)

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
        self.assertEqual((p["mode"], p["affected"], p["smoke"]), ("selected", 1, len(A.SMOKE)))
        self.assertEqual(p["cases"], ["stack-a", *A.SMOKE])
        self.assertEqual(p["affected_cases"], ["stack-a"])

    def test_a_case_the_device_doesnt_draw_isnt_selected(self):
        sel = self.choose("engines/engine-vitro/src/test/parity/corpus/fe-tile.json")
        p = A.plan(sel, self.cases)
        self.assertEqual(p["mode"], "skip")
        self.assertIn("fe-tile", "\n".join(p["summary"]))

    def test_a_more_info_case_is_drawn_on_the_device_and_its_sheet_selects_it(self):
        p = A.plan(self.choose("engines/engine-vitro/src/test/parity/corpus/mi-tile.json"), self.cases)
        self.assertEqual((p["mode"], p["cases"]), ("selected", ["mi-tile", *A.SMOKE]))
        self.assertEqual(A.cases_for_types(self.cases, {A.MORE_INFO}), {"mi-tile": ["its More Info sheet"]})

    def test_a_transition_is_drawn_on_the_device(self):
        sel = self.choose("engines/engine-vitro/src/test/parity/corpus/t-tile.json")
        p = A.plan(sel, self.cases)
        self.assertEqual(p["mode"], "selected")
        self.assertEqual(p["cases"], ["t-tile", *A.SMOKE])

    def test_ci_selection_never_launches_the_planner(self):
        with patch.object(sys, "stdout", new_callable=io.StringIO) as out, patch.object(A.subprocess, "run") as run:
            A.main(["--full", "nightly", "--json"])
            run.assert_not_called()
            self.assertEqual(json.loads(out.getvalue()), {"mode": "full", "cases": []})

    def test_ci_selection_includes_smoke_ids_but_no_case_data(self):
        change = [("M", A.PARITY + "/corpus/clock.json")]
        with patch.object(sys, "stdout", new_callable=io.StringIO) as out, patch.object(A, "changed_files", return_value=change):
            A.main(["--base", "HEAD", "--json"])
            self.assertEqual(json.loads(out.getvalue()), {"mode": "selected", "cases": ["clock", *A.SMOKE]})

    def test_pr_yml_and_affected_share_shard_sizing(self):
        with open(os.path.join(A.ROOT, ".github", "workflows", "pr.yml"), encoding="utf-8") as fh:
            pr_yml = fh.read()
        selection = pr_yml.split("  vitro-parity-select:", 1)[1].split("  vitro-parity-apk:", 1)[0]
        self.assertIn("bash tools/vitro-parity/select-ci.sh", selection)
        self.assertNotIn("outputs.count || 12", pr_yml)
        self.assertIn("SHARDS: ${{ strategy.job-total }}", pr_yml)


@unittest.skipUnless(sys.platform == "linux", "the selection job uses Linux bash and jq")
class SelectionWorkflowTest(unittest.IsolatedAsyncioTestCase):
    # select-ci.sh runs in this checkout, and a real `git fetch --depth=1` there cuts the history of every worktree of it.
    # So no fetch is a real one: it succeeds and leaves everything as it is.
    GIT = ('git() {\n'
           '  case "$1 $2" in\n'
           '    "fetch "*) return 0 ;;\n'
           '    "rev-parse FETCH_HEAD") echo ' + "f" * 40 + ' ;;\n'
           '    *) command git "$@" ;;\n'
           '  esac\n'
           '}\n')

    def shallow(self):
        """The commits this checkout's history is cut off at: none in one that has all of it."""
        path = subprocess.run(["git", "rev-parse", "--git-path", "shallow"], cwd=ROOT, capture_output=True, text=True, check=True).stdout.strip()
        try:
            with open(os.path.join(ROOT, path), encoding="utf-8") as f:
                return set(f.read().split())
        except FileNotFoundError:
            return set()

    def setUp(self):
        before = self.shallow()
        self.addCleanup(lambda: self.assertEqual(self.shallow() - before, set(), "a test cut this checkout's history: stub its git fetch"))

    async def test_bad_plans_warn_and_publish_nothing(self):
        # Run the workflow's own jq filters. The planner can exit zero with a truncated or empty result.
        with tempfile.TemporaryDirectory() as tmp:
            # Bash sources the gh and planner stubs from a regular file. The jq pipeline runs unchanged.
            stubs = os.path.join(tmp, "stubs.bash")
            with open(stubs, "w", encoding="utf-8") as f:
                f.write(self.GIT +
                        'gh() { return 1; }\n'
                        'timeout() {\n'
                        '  [[ "$*" == "60s node tools/vitro-parity/plan-screens.mjs --matrix" ]] || return 1\n'
                        '  cat >/dev/null\n'
                        '  printf "%s\\n" "$PLAN"\n'
                        '}\n')
            output = os.path.join(tmp, "outputs")
            env = dict(os.environ, BASH_ENV=stubs, BEFORE="",
                       GITHUB_OUTPUT=output, GITHUB_STEP_SUMMARY=os.path.join(tmp, "summary"), RUNNER_TEMP=tmp)

            async def run(event, plan):
                with open(output, "w", encoding="utf-8"):
                    pass
                proc = await asyncio.create_subprocess_exec(
                    "bash", "tools/vitro-parity/select-ci.sh", cwd=ROOT, env=dict(env, EVENT=event, PLAN=plan),
                    stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE)
                stdout, stderr = await asyncio.wait_for(proc.communicate(), timeout=30)
                self.assertEqual(proc.returncode, 0, stderr)
                with open(output, encoding="utf-8") as fh:
                    return stdout.decode(), fh.read()

            for event, plan in [("push", ""), ("schedule", "invalid"), ("schedule", "{}"),
                                ("schedule", '{"sizes":[],"seconds":[]}'), ("push", '{"sizes":[2],"seconds":[0]}'),
                                ("schedule", '{"sizes":[1,1],"seconds":[40]}'), ("push", '{"sizes":[1.5],"seconds":[2]}')]:
                with self.subTest(event=event, plan=plan):
                    log, result = await run(event, plan)
                    self.assertIn("::warning", log)
                    self.assertIn("emergency", log)
                    self.assertEqual(result, "")
            log, result = await run("schedule", '{"sizes":[2,1],"seconds":[40,20]}')
            self.assertNotIn("::warning", log)
            self.assertIn("shards=[0,1]", result)
            self.assertIn("count=2\nbig=false", result)
            _, result = await run("schedule", json.dumps({"sizes": [2] * 10, "seconds": [40] * 10}))
            self.assertIn("count=10\nbig=true", result)

    async def test_a_failed_selection_fails_a_pull_request_without_the_full_label(self):
        with tempfile.TemporaryDirectory() as tmp:
            stubs, out, calls = (os.path.join(tmp, n) for n in ("stubs.bash", "out", "calls"))
            with open(stubs, "w", encoding="utf-8") as f:
                f.write(
                    self.GIT +
                    'gh() { [[ "$2" == */labels ]] && printf "%s" "$NOW" || return 1; }\n'
                    'python3() {\n'
                    '  printf "%s\\n" "$*" >> "$CALLS"\n'
                    '  [[ " $* " == *" --full "* ]] || return 1\n'
                    '  printf "mode=full\\n" >> "$RUNNER_TEMP/select.out"\n'
                    '  printf \'{"mode":"full","cases":[]}\'\n'
                    '}\n'
                    'timeout() { cat >/dev/null; echo \'{"sizes":[4,4],"seconds":[40,40]}\'; }\n'
                )
            env = dict(os.environ, BASH_ENV=stubs, REPO="o/r", PR="1", LABELS="", BEFORE="", BRANCH="exp/vitro",
                       DISPATCH_BASE="main", CALLS=calls, GITHUB_OUTPUT=out,
                       GITHUB_STEP_SUMMARY=os.path.join(tmp, "md"), RUNNER_TEMP=tmp)

            async def run(event, now=""):
                for p in (out, calls):
                    open(p, "w").close()
                proc = await asyncio.create_subprocess_exec(
                    "bash", "tools/vitro-parity/select-ci.sh", cwd=ROOT, env=dict(env, EVENT=event, NOW=now),
                    stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE)
                stdout, stderr = await asyncio.wait_for(proc.communicate(), timeout=30)
                return proc.returncode, stdout.decode() + stderr.decode(), open(out, encoding="utf-8").read(), open(calls, encoding="utf-8").read()

            code, log, result, ran = await run("pull_request", now="")
            self.assertEqual(code, 1, log)
            self.assertIn("::error title=Device parity::", log)
            self.assertEqual(result, "")
            self.assertNotIn("--full ", ran)

            for event, now in [("pull_request", "device-full\n"), ("schedule", ""), ("push", ""), ("workflow_dispatch", "")]:
                with self.subTest(event=event, now=now):
                    code, log, result, ran = await run(event, now=now)
                    self.assertEqual(code, 0, log)
                    self.assertIn("mode=full", result)
                    self.assertIn("--full", ran)

    async def test_the_labels_as_they_are_now_beat_the_events(self):
        with tempfile.TemporaryDirectory() as tmp:
            stubs, args = os.path.join(tmp, "stubs.bash"), os.path.join(tmp, "args")
            with open(stubs, "w", encoding="utf-8") as f:
                f.write(self.GIT +
                        'gh() { [[ "$2" == */labels ]] || { echo 0; return; }; printf "%s" "$NOW"; return "$ANSWER"; }\n'
                        'python3() { printf "%s\\n" "$*" >> "$ARGS"; }\n'
                        'timeout() { cat >/dev/null; echo \'{"sizes":[],"seconds":[]}\'; }\n')
            env = dict(os.environ, BASH_ENV=stubs, EVENT="pull_request", REPO="o/r", PR="1", WEB_SET="7", ARGS=args,
                       GITHUB_OUTPUT=os.path.join(tmp, "out"), GITHUB_STEP_SUMMARY=os.path.join(tmp, "md"), RUNNER_TEMP=tmp)
            # (labels now, gh's exit code, the event's labels): the flag the selection gets.
            for now, answer, event, flag in [("", "0", "device-full", "--pr-no-full"),
                                             ("device-full\n", "0", "", "--full-label"),
                                             ("", "1", "device-full", "--full-label"),
                                             ("", "1", "", "--pr-no-full")]:
                with self.subTest(now=now, answer=answer, event=event):
                    open(args, "w").close()
                    proc = await asyncio.create_subprocess_exec(
                        "bash", "tools/vitro-parity/select-ci.sh", cwd=ROOT,
                        env=dict(env, NOW=now, ANSWER=answer, LABELS=event),
                        stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE)
                    await asyncio.wait_for(proc.communicate(), timeout=30)
                    with open(args, encoding="utf-8") as fh:
                        self.assertIn(flag, fh.readline().split())

    async def test_device_fresh_turns_reuse_off_and_lifts_the_warm_cap(self):
        with tempfile.TemporaryDirectory() as tmp:
            stubs, args, out = (os.path.join(tmp, n) for n in ("stubs.bash", "args", "out"))
            with open(stubs, "w", encoding="utf-8") as f:
                # A stored set exists (WEB_SET), so only the label keeps the shards uncapped.
                f.write(self.GIT +
                        'gh() { [[ "$2" == */labels ]] && printf "%s" "$NOW" || echo 1; }\n'
                        'python3() { :; }\n'
                        'timeout() { cat >/dev/null; printf "%s\\n" "$*" >> "$ARGS"; echo \'{"sizes":[],"seconds":[]}\'; }\n')
            env = dict(os.environ, BASH_ENV=stubs, EVENT="pull_request", REPO="o/r", PR="1", WEB_SET="7", ARGS=args, LABELS="",
                       GITHUB_OUTPUT=out, GITHUB_STEP_SUMMARY=os.path.join(tmp, "md"), RUNNER_TEMP=tmp)
            for now, fresh in [("area: ci\ndevice-fresh\n", True), ("area: ci\n", False)]:
                with self.subTest(now=now):
                    for path in (args, out):
                        open(path, "w").close()
                    proc = await asyncio.create_subprocess_exec(
                        "bash", "tools/vitro-parity/select-ci.sh", cwd=ROOT, env=dict(env, NOW=now),
                        stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE)
                    await asyncio.wait_for(proc.communicate(), timeout=30)
                    with open(out, encoding="utf-8") as fh:
                        self.assertEqual("web_fresh=true" in fh.read().splitlines(), fresh)
                    with open(args, encoding="utf-8") as fh:
                        self.assertEqual("--max-shards" in fh.readline(), not fresh)

    async def test_a_run_that_proves_an_older_set_draws_the_days_sample_too(self):
        with tempfile.TemporaryDirectory() as tmp:
            stubs, args, out, plan = (os.path.join(tmp, n) for n in ("stubs.bash", "args", "out", "plan"))
            with open(stubs, "w", encoding="utf-8") as f:
                # affected.py picks one case, or none; the sample and the planner's input are the real script's.
                f.write(self.GIT +
                        'gh() { [[ "$2" == */labels ]] && printf "%s" "$NOW" || echo 1; }\n'
                        'python3() { printf "mode=%s\\ncases=%s\\naffected=1\\n" "$MODE" "$PICKED" >> "$RUNNER_TEMP/select.out"; printf \'{"mode":"%s","cases":[%s]}\' "$MODE" "${PICKED:+\\"$PICKED\\"}"; }\n'
                        'timeout() { cat > "$PLANNED"; printf "%s\\n" "$*" >> "$ARGS"; echo \'{"sizes":[3],"seconds":[30]}\'; }\n')
            env = dict(os.environ, BASH_ENV=stubs, EVENT="pull_request", REPO="o/r", PR="1", WEB_SET="7", ARGS=args, LABELS="",
                       PLANNED=plan, GITHUB_OUTPUT=out, GITHUB_STEP_SUMMARY=os.path.join(tmp, "md"), RUNNER_TEMP=tmp)
            for prove, now, mode, picked in [("true", "", "selected", "tile-light"), ("true", "", "skip", ""),
                                             ("true", "device-fresh\n", "selected", "tile-light"), ("false", "", "selected", "tile-light")]:
                with self.subTest(prove=prove, now=now, mode=mode):
                    for path in (args, out):
                        open(path, "w").close()
                    proc = await asyncio.create_subprocess_exec(
                        "bash", "tools/vitro-parity/select-ci.sh", cwd=ROOT, env=dict(env, NOW=now, PROVE=prove, MODE=mode, PICKED=picked),
                        stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE)
                    log = b"".join(await asyncio.wait_for(proc.communicate(), timeout=30)).decode()
                    self.assertNotIn("::warning", log)
                    with open(out, encoding="utf-8") as fh:
                        got = dict(line.split("=", 1) for line in fh.read().splitlines())
                    with open(plan, encoding="utf-8") as fh:
                        planned = json.load(fh)
                    self.assertEqual(got["cases"], ",".join(planned["cases"]), "the draw gets what was planned")
                    self.assertEqual(got["mode"], planned["mode"])
                    if prove == "true" and not now:
                        sample = got["kept_sample"].split(",")
                        self.assertGreater(len(sample), 39)
                        self.assertEqual(planned["mode"], "selected")
                        self.assertLessEqual({*sample, *filter(None, [picked])}, set(planned["cases"]))
                    else:
                        self.assertEqual((planned["cases"], "kept_sample" in got), ([picked], False))
                    # A run that draws every screen of its own accord needs a cold run's shards.
                    with open(args, encoding="utf-8") as fh:
                        self.assertEqual("--max-shards" in fh.read(), prove == "false")


class CorpusTest(unittest.TestCase):
    cases = A.Corpus(A.ROOT)

    def test_case_bodies_are_read_only_when_needed(self):
        with tempfile.TemporaryDirectory() as tmp:
            directory = os.path.join(tmp, A.PARITY, "corpus")
            os.makedirs(directory)
            for name, text in [("broken.json", "{"), ("clock.json", "{}"), ("other.txt", "")]:
                with open(os.path.join(directory, name), "w", encoding="utf-8") as f:
                    f.write(text)
            cases = A.Corpus(tmp)
            self.assertEqual(list(cases), ["broken", "clock"])
            self.assertIn("broken", cases)
            self.assertEqual(cases["clock"], {})
            os.remove(os.path.join(directory, "clock.json"))
            self.assertEqual(cases["clock"], {})
            with self.assertRaises(KeyError):
                cases["missing"]
            with self.assertRaises(json.JSONDecodeError):
                list(cases.items())

    def test_kotlin_option_checks_reach_island_cards_but_renderer_edits_do_not(self):
        path = CARDS + "CustomButtonCard.kt"
        fixture = "x-census-button-card-js-card-styles"
        cases = {fixture: self.cases[fixture], "native": {"card": {"type": "custom:button-card"}}}
        source = """package dev.glassworks.engine.vitro.cards
class CustomButtonCardView(ctx: Ctx, card: CardConfig, enabled: Boolean)
object ButtonCardCompat { fun check() = true }
internal object CustomButtonCardSpec : CardSpec(
    type = "custom:button-card",
    build = { CustomButtonCardView(ctx, card, ButtonCardCompat.check()) },
    optionCheck = { ButtonCardCompat.check() },
)
"""
        m = module(**{path: source})

        def selected(*edits):
            ranges = [(i, i) for i, line in enumerate(source.splitlines(), 1) if line.strip().startswith(edits)]
            self.assertEqual(len(ranges), len(edits))
            result = A.choose(ch(path), cases, kotlin=lambda: ((m, m), {path: (ranges, ranges)}))
            return set(result.affected)

        self.assertEqual(selected("class CustomButtonCardView"), {"native"})
        self.assertEqual(selected("optionCheck"), set(cases))
        # A helper can affect both construction and eligibility. Keep the optionCheck edge.
        self.assertEqual(selected("object ButtonCardCompat"), set(cases))
        self.assertEqual(selected("class CustomButtonCardView", "object ButtonCardCompat"), set(cases))

    def test_island_cards_use_the_island_renderer_but_still_follow_routing_changes(self):
        mushroom = "custom:mushroom-template-card"
        # No Mushroom template card of the corpus is an island any more: the same card, sent to one.
        islands = {"mushroom-template-island"}
        color = self.cases["mushroom-template-color"]
        cases = {"mushroom-template-color": color, "mushroom-template-island": dict(color, route="island", islands=True)}
        self.assertEqual(A.cases_for_types(cases, {mushroom}), {"mushroom-template-color": [mushroom]})
        self.assertEqual(A.cases_for_types(cases, {A.ISLAND}), {key: ["an island"] for key in islands})
        resource = A.choose([("M", A.ISLAND_RES + "/frontend-watch.js")], cases)
        self.assertEqual(set(resource.affected), islands)
        routing = A.choose([("M", A.NATIVE_OPTIONS)], cases, native_options=lambda: {mushroom})
        self.assertEqual(set(routing.affected), set(cases))

    def test_an_island_child_does_not_hide_the_native_container(self):
        cases = {key: self.cases[key] for key in ("mod-card-panel-shape", "x-census-vertical-stack-markdown-mushroom-cardmod")}
        hit = A.cases_for_types(cases, {"vertical-stack", A.ISLAND})
        self.assertEqual(hit, {key: ["vertical-stack", "an island"] for key in cases})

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

    def test_affected_file_writes_only_affected_cases_without_smoke(self):
        with tempfile.TemporaryDirectory() as d:
            cases_file = os.path.join(d, "cases.txt")
            affected_file = os.path.join(d, "affected.txt")
            orig_changed = A.changed_files
            try:
                A.changed_files = lambda base, head: [("M", "engines/engine-vitro/src/test/parity/corpus/clock.json")]
                with open(os.devnull, "w") as null:
                    old, sys.stdout = sys.stdout, null
                    try:
                        A.main(["--base", "HEAD", "--head", "HEAD", "--cases-file", cases_file, "--affected-file", affected_file])
                    finally:
                        sys.stdout = old
            finally:
                A.changed_files = orig_changed
            with open(cases_file, encoding="utf-8") as f:
                drawn_cases = f.read().splitlines()
            with open(affected_file, encoding="utf-8") as f:
                affected_only = f.read().splitlines()
        self.assertEqual(affected_only, ["clock"])
        self.assertEqual(drawn_cases, ["clock", *A.SMOKE])

    def test_the_full_label_still_names_the_changes_own_cases(self):
        # #1612: with `device-full` the list was empty, so nothing of the pull request's own could fail its run.
        change = [("M", "engines/engine-vitro/src/test/parity/corpus/clock.json"), ("M", ".github/workflows/pr.yml")]
        with tempfile.TemporaryDirectory() as d, patch.object(A, "changed_files", return_value=change):
            for flag, mode, own in (("--full-label", "full", "clock"), ("--pr-no-full", "selected", "clock"), (None, "full", "")):
                out = os.path.join(d, f"out{flag}")
                with patch.object(sys, "stdout", new_callable=io.StringIO):
                    A.main(["--base", "HEAD", "--github-output", out, *filter(None, [flag])])
                with open(out, encoding="utf-8") as f:
                    got = dict(line.split("=", 1) for line in f.read().splitlines())
                self.assertEqual((got["mode"], got["affected_cases"]), (mode, own), flag)
        with open(os.path.join(ROOT, ".github/workflows/pr.yml"), encoding="utf-8") as f:
            step = f.read().split("- name: The change's own cases\n")[1].split("- name:")[0]
        self.assertIn("if: github.event_name != 'push' && (", step)  # a push's own cases only warn
        self.assertIn("|| needs.vitro-parity-select.outputs.affected_cases != '')", step)
        self.assertIn("-PvitroDeviceAffected=$RUNNER_TEMP/device-affected.txt", step)


if __name__ == "__main__":
    unittest.main()

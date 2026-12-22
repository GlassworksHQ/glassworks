/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.Context
import android.view.View
import android.view.View.MeasureSpec
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.cards.LayoutCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityFiles
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * `custom:layout-card` reports its exact height ([ExactHeight], #3510) when every card it holds does: each grid row is
 * its tallest card plus exact row gaps and paddings, and column layouts (masonry, horizontal, vertical) are their
 * tallest column with exact margins/paddings. Fixed/percentage heights, `cellHeight`/EXACTLY slots, unmodelled row
 * properties, or rows where a filler decides the height report NaN.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w1080dp-h5400dp-port-hdpi")
class LayoutCardExactHeightTest {
    private val ctx by lazy {
        VitroCardContext(
            context = RuntimeEnvironment.getApplication(),
            haBase = "http://homeassistant.local:8123",
            store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(),
            accessToken = { "made-up-token" },
            callService = { _, _, _, _ -> },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, _ -> },
            subscribeTemplate = { _, _ -> {} },
        )
    }

    /** A stub card whose exact height is [exactPx] (or NaN) and whose natural measured height is [measuredPx]. */
    private class StubExactCard(
        context: Context,
        private val measuredPx: Int,
        override val exactHeightPx: Float,
    ) : View(context), ExactHeight {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
                MeasureSpec.getSize(heightMeasureSpec)
            } else {
                measuredPx
            }
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), h)
        }
    }

    private fun measureLayoutCard(
        json: String,
        widthPx: Int = 600,
        heightSpec: Int = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
        build: (CardConfig) -> View,
    ): LayoutCardView {
        val cfg = LovelaceParser.parseCard(JSONObject(json))
        val view = LayoutCardView(ctx, cfg, build, widthDp = (widthPx / ctx.dp).toInt())
        view.measure(MeasureSpec.makeMeasureSpec(widthPx, MeasureSpec.EXACTLY), heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    private fun stubBuilder(specs: Map<String, Pair<Int, Float>>): (CardConfig) -> View = { c ->
        val (measured, exact) = specs.getValue(c.entity!!)
        StubExactCard(ctx.context, measured, exact)
    }

    private fun loadB730aFixtures(): Pair<EntityStore, Map<String, JSONObject>> {
        val corpus = File(ParityFiles.committed, "corpus")
        val caseIds = listOf(
            "tile-update-installing",
            "tile-vertical-in-stack",
            "vertical-stack-in-card-children",
            "vertical-stack-in-card-horizontal-divider",
            "vertical-stack-in-card-horizontal-rows",
            "vertical-stack-in-card-layout-card",
            "vertical-stack-in-card-nested",
            "vertical-stack-in-card-rows",
        )
        val store = EntityStore()
        val cards = LinkedHashMap<String, JSONObject>()
        for (id in caseIds) {
            val doc = JSONObject(File(corpus, "$id.json").readText())
            cards[id] = doc.getJSONObject("card")
            val states = doc.optJSONObject("fixture")?.optJSONObject("states") ?: continue
            for (eid in states.keys()) {
                val obj = states.getJSONObject(eid)
                val attrs = LinkedHashMap<String, Any?>()
                obj.optJSONObject("attributes")?.let { a ->
                    for (k in a.keys()) attrs[k] = if (a.isNull(k)) null else a.get(k)
                }
                store.putLocal(EntityState(eid, obj.getString("state"), attrs))
            }
        }
        return store to cards
    }

    private fun b730aViewJson(cards: Map<String, JSONObject>): JSONObject {
        val plan = listOf(
            "tile-update-installing" to 4,
            "tile-update-installing" to 1,
            "vertical-stack-in-card-layout-card" to 1,
            "tile-vertical-in-stack" to 4,
            "tile-update-installing" to 2,
            "vertical-stack-in-card-children" to 4,
            "tile-vertical-in-stack" to 2,
            "vertical-stack-in-card-horizontal-divider" to 4,
            "vertical-stack-in-card-children" to 2,
            "vertical-stack-in-card-horizontal-rows" to 4,
            "vertical-stack-in-card-horizontal-divider" to 2,
            "vertical-stack-in-card-layout-card" to 4,
            "vertical-stack-in-card-horizontal-rows" to 2,
            "vertical-stack-in-card-nested" to 4,
            "vertical-stack-in-card-layout-card" to 2,
            "vertical-stack-in-card-rows" to 4,
            "vertical-stack-in-card-nested" to 2,
            "tile-update-installing" to 3,
            "tile-vertical-in-stack" to 3,
            "vertical-stack-in-card-children" to 3,
            "vertical-stack-in-card-horizontal-divider" to 3,
            "vertical-stack-in-card-horizontal-rows" to 3,
            "vertical-stack-in-card-layout-card" to 3,
            "vertical-stack-in-card-nested" to 3,
            "vertical-stack-in-card-rows" to 3,
            "vertical-stack-in-card-rows" to 2,
            "tile-vertical-in-stack" to 1,
            "vertical-stack-in-card-children" to 1,
            "vertical-stack-in-card-horizontal-divider" to 1,
            "vertical-stack-in-card-horizontal-rows" to 1,
            "vertical-stack-in-card-nested" to 1,
            "vertical-stack-in-card-rows" to 1,
        )
        val sections = JSONArray()
        for ((caseId, span) in plan) {
            val card = JSONObject(cards.getValue(caseId).toString())
            val go = card.optJSONObject("grid_options") ?: JSONObject().also { card.put("grid_options", it) }
            if (!go.has("columns")) go.put("columns", "full")
            sections.put(
                JSONObject()
                    .put("type", "grid")
                    .put("column_span", span)
                    .put("cards", JSONArray().put(card)),
            )
        }
        return JSONObject()
            .put("title", "b730a")
            .put("path", "b730a")
            .put("type", "sections")
            .put("max_columns", 6)
            .put("theme", "Device parity grid")
            .put("sections", sections)
    }

    @Test
    fun b730aSlot4NameDrawsAt439() {
        val (store, cards) = loadB730aFixtures()
        val viewJson = b730aViewJson(cards)
        val gridTheme = ThemeCatalog(
            themes = mapOf(
                "Device parity grid" to ThemeCatalog.ThemeDefinition(
                    base = mapOf(
                        "ha-view-sections-column-min-width" to "150px",
                        "ha-view-sections-column-max-width" to "150px",
                        "ha-view-sections-column-gap" to "24px",
                    ),
                ),
            ),
        )
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val vitro = VitroView(controller.get(), store, 0xFF000000.toInt()).apply {
                useTestSession()
                holdFirstBuildForStatesMs = 0
                setThemes(gridTheme)
                setUserTheme(null, dark = true)
            }
            controller.get().setContentView(vitro)
            vitro.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(viewJson))), null)
            val w = 1620
            val h = 8100
            repeat(3) {
                ShadowLooper.idleMainLooper()
                vitro.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
                vitro.layout(0, 0, w, h)
            }
            val outerGrid = ParityViews.all(vitro).filterIsInstance<HaGridLayout>().first()
            val slotCards = (0 until outerGrid.childCount).map { i ->
                val sec = outerGrid.getChildAt(i)
                val innerGrid = ParityViews.all(sec).filterIsInstance<HaGridLayout>().first()
                innerGrid.getChildAt(0)
            }
            assertEquals(32, slotCards.size)
            val expectedTops = listOf(
                36, 36, 36,
                420, 420,
                610, 610,
                1142, 1142,
                1675, 1675,
                1987, 1987,
                2328, 2328,
                2761, 2761,
                3195, 3195,
                3384, 3384,
                3917, 3917,
                4258, 4258,
                4691, 4691, 4691, 4691, 4691,
                5224, 5224,
            )
            assertEquals(
                "all 32 b730a slots match HA's captured positions",
                expectedTops,
                slotCards.map { ParityViews.offsetIn(vitro, it).second.roundToInt() },
            )

            // Slot 4: w324 tile-update-installing under slot 2 starts at 420.4 (drawn at 420, fy = 0.4),
            // so "Speaker Firmware" (+18.2 px) draws at 439, not 438 (RunBox.glyphs formula).
            val slot4 = slotCards[4]
            val nameView = ParityViews.all(slot4).filterIsInstance<TextView>()
                .first { it.text.toString() == "Speaker Firmware" }
            val (_, nameViewY) = ParityViews.offsetIn(vitro, nameView)
            val baseline = nameViewY + nameView.totalPaddingTop - nameView.scrollY +
                ((nameView as? GeckoCutText)?.lineBoxShiftPx ?: 0) + nameView.layout.getLineBaseline(0)
            val nameGlyphTop = floor(baseline - ceil(-nameView.paint.fontMetrics.ascent)).toInt()
            assertEquals("slot 4 Speaker Firmware top", 439, nameGlyphTop)

            // Slot 2: w150 vertical-stack-in-card-layout-card must report exact 348.4 px.
            val slot2 = slotCards[2]
            val slot2Exact = ExactHeight.of(slot2, slot2.measuredHeight)
            assertEquals("slot 2 exact height", 348.4, slot2Exact, 0.05)
        }
    }

    @Test
    fun gridLayoutReportsTallestPerRowPlusExactRowGaps() {
        // Two rows with grid-gap: 5px at 1.5x (7.5 px exact vs 8 px rounded), default padding 4px top + 4px bottom (12 px),
        // default card_margin 4px top + 8px bottom (18 px per row).
        // Row 0: max(38.4, 84.0) + 18 = 102.0; Row 1: 38.4 + 18 = 56.4; Row 2: 38.4 + 18 = 56.4.
        // Total exact = 12 + 102.0 + 7.5 + 56.4 + 7.5 + 56.4 = 241.8 px.
        val view = measureLayoutCard(
            """{
                "type":"custom:layout-card",
                "layout_type":"custom:grid-layout",
                "layout":{"grid-template-columns":"1fr 1fr","grid-gap":"5px"},
                "cards":[
                    {"type":"tile","entity":"light.a"},
                    {"type":"tile","entity":"light.b"},
                    {"type":"tile","entity":"light.c"},
                    {"type":"tile","entity":"light.d"},
                    {"type":"tile","entity":"light.e"}
                ]
            }""",
            build = stubBuilder(
                mapOf(
                    "light.a" to (38 to 38.4f),
                    "light.b" to (84 to 84.0f),
                    "light.c" to (38 to 38.4f),
                    "light.d" to (30 to 30.0f),
                    "light.e" to (38 to 38.4f),
                ),
            ),
        )
        assertEquals(241.8, ExactHeight.of(view, view.measuredHeight), 0.05)
        // Row 2's top: 6 (padTop) + 102.0 + 7.5 + 56.4 + 7.5 = 179.4 -> snapped to 179 (whole px gave 180).
        assertEquals(179, view.tracks[2].top)
    }

    @Test
    fun gridLayoutReportsNaNWhenChildReportsNaN() {
        val view = measureLayoutCard(
            """{
                "type":"custom:layout-card",
                "layout_type":"custom:grid-layout",
                "layout":{"grid-template-columns":"1fr 1fr"},
                "cards":[
                    {"type":"tile","entity":"light.a"},
                    {"type":"tile","entity":"light.b"}
                ]
            }""",
            build = stubBuilder(mapOf("light.a" to (84 to 84f), "light.b" to (40 to Float.NaN))),
        )
        assertTrue(ExactHeight.of(view, view.measuredHeight).isNaN())
    }

    @Test
    fun gridLayoutReportsNaNWhenFillerDecidesRowHeight() {
        // A row with only a 0-height PinnedSlot and a 1-px Space filler: the filler decides the row height -> NaN.
        val view = measureLayoutCard(
            """{
                "type":"custom:layout-card",
                "layout_type":"custom:grid-layout",
                "layout":{"grid-template-columns":"1fr 1fr"},
                "cards":[{"type":"tile","entity":"light.pinned"}]
            }""",
            build = { LayoutCardView.PinnedSlot(ctx.context) },
        )
        assertTrue(ExactHeight.of(view, view.measuredHeight).isNaN())
    }

    @Test
    fun columnLayoutsReportTallestColumnWithExactMargins() {
        // horizontal-layout with 2 columns (width: 200 in 600 px = 400 dp -> 2 cols).
        // Default padding: 4px top + 4px bottom = 12 px.
        // card_margin: "5px 4px 5px" -> 7.5 px top, 7.5 px bottom, collapsed gap between cards = 7.5 px (since 5 - 5 = 0).
        // Col 0: card a (38.4) + card c (38.4): top 7.5 + 38.4 + 7.5 + 38.4 + 7.5 = 99.3 px.
        // Col 1: card b (60.0): top 7.5 + 60.0 + 7.5 = 75.0 px.
        // Tallest column = 99.3, plus 12 px padding = 111.3 px.
        val view = measureLayoutCard(
            """{
                "type":"custom:layout-card",
                "layout_type":"custom:horizontal-layout",
                "layout":{"width":200,"card_margin":"5px 4px 5px"},
                "cards":[
                    {"type":"tile","entity":"light.a"},
                    {"type":"tile","entity":"light.b"},
                    {"type":"tile","entity":"light.c"}
                ]
            }""",
            widthPx = 600,
            build = stubBuilder(
                mapOf(
                    "light.a" to (38 to 38.4f),
                    "light.b" to (60 to 60.0f),
                    "light.c" to (38 to 38.4f),
                ),
            ),
        )
        assertEquals(111.3, ExactHeight.of(view, view.measuredHeight), 0.05)
    }

    @Test
    fun columnLayoutReportsNaNWhenAnyColumnHasUnknownChild() {
        val view = measureLayoutCard(
            """{
                "type":"custom:layout-card",
                "layout_type":"custom:horizontal-layout",
                "layout":{"width":200},
                "cards":[
                    {"type":"tile","entity":"light.a"},
                    {"type":"tile","entity":"light.b"}
                ]
            }""",
            widthPx = 600,
            build = stubBuilder(mapOf("light.a" to (120 to 120f), "light.b" to (40 to Float.NaN))),
        )
        assertTrue(ExactHeight.of(view, view.measuredHeight).isNaN())
    }

    @Test
    fun masonryAndVerticalColumnLayoutsReportTallestColumnWithPinnedSlot() {
        // Default padding 4px top + 4px bottom = 12 px; default card_margin 4px top + 8px bottom -> 6 top, 12 bottom.
        // Vertical layout with break splits into 2 cols: col 0 has PinnedSlot (0) + a (38.4): edge top 12 + 38.4 + 12 = 62.4;
        // col 1 has b (60.0): top 6 + 60.0 + 12 = 78.0. Tallest = 78.0, plus 12 px padding = 90.0 px.
        val vertical = measureLayoutCard(
            """{
                "type":"custom:layout-card",
                "layout_type":"custom:vertical-layout",
                "layout":{"width":200},
                "cards":[
                    {"type":"tile","entity":"light.pinned"},
                    {"type":"tile","entity":"light.a"},
                    {"type":"custom:layout-break"},
                    {"type":"tile","entity":"light.b"}
                ]
            }""",
            widthPx = 600,
            build = { c ->
                when (c.entity) {
                    "light.pinned" -> LayoutCardView.PinnedSlot(ctx.context)
                    "light.a" -> StubExactCard(ctx.context, 38, 38.4f)
                    else -> StubExactCard(ctx.context, 60, 60.0f)
                }
            },
        )
        assertEquals(90.0, ExactHeight.of(vertical, vertical.measuredHeight), 0.05)

        // Masonry layout with width 200 in 600 px (2 cols), min_height 1: card a (38.4) in col 0, card b (50.4) in col 1.
        // Col 1 = 6 + 50.4 + 12 = 68.4, plus 12 px padding = 80.4 px.
        val masonry = measureLayoutCard(
            """{
                "type":"custom:layout-card",
                "layout_type":"custom:masonry-layout",
                "layout":{"width":200,"min_height":1},
                "cards":[
                    {"type":"tile","entity":"light.a"},
                    {"type":"tile","entity":"light.b"}
                ]
            }""",
            widthPx = 600,
            build = stubBuilder(mapOf("light.a" to (38 to 38.4f), "light.b" to (50 to 50.4f))),
        )
        assertEquals(80.4, ExactHeight.of(masonry, masonry.measuredHeight), 0.05)
    }

    @Test
    fun fixedOrUnmodelledHeightsReportNaN() {
        val builder = stubBuilder(mapOf("light.a" to (84 to 84f), "light.b" to (84 to 84f)))
        // EXACTLY height spec (fixed / cellHeight slot).
        val exactSpec = measureLayoutCard(
            """{"type":"custom:layout-card","layout_type":"custom:grid-layout","layout":{"grid-template-columns":"1fr 1fr"},"cards":[{"type":"tile","entity":"light.a"}]}""",
            heightSpec = MeasureSpec.makeMeasureSpec(150, MeasureSpec.EXACTLY),
            build = builder,
        )
        assertTrue("EXACTLY spec must report NaN", ExactHeight.of(exactSpec, exactSpec.measuredHeight).isNaN())

        // Fixed grid_options.rows, layout height / percentage / row tracks, card_mod height.
        val unmodelled = listOf(
            """{"type":"custom:layout-card","layout_type":"custom:grid-layout","grid_options":{"rows":2},"layout":{"grid-template-columns":"1fr"},"cards":[{"type":"tile","entity":"light.a"}]}""",
            """{"type":"custom:layout-card","layout_type":"custom:grid-layout","layout":{"grid-template-columns":"1fr","height":"200px"},"cards":[{"type":"tile","entity":"light.a"}]}""",
            """{"type":"custom:layout-card","layout_type":"custom:grid-layout","layout":{"grid-template-columns":"1fr","height":"100%"},"cards":[{"type":"tile","entity":"light.a"}]}""",
            """{"type":"custom:layout-card","layout_type":"custom:grid-layout","layout":{"grid-template-columns":"1fr","grid-template-rows":"80px"},"cards":[{"type":"tile","entity":"light.a"}]}""",
            """{"type":"custom:layout-card","layout_type":"custom:grid-layout","layout":{"grid-template-columns":"1fr","grid-auto-rows":"56px"},"cards":[{"type":"tile","entity":"light.a"}]}""",
            """{"type":"custom:layout-card","layout_type":"custom:grid-layout","layout":{"grid-template-columns":"1fr","padding":"10% 0"},"cards":[{"type":"tile","entity":"light.a"}]}""",
            """{"type":"custom:layout-card","layout_type":"custom:grid-layout","layout":{"grid-template-columns":"1fr"},"card_mod":{"style":"ha-card { height: 200px; }"},"cards":[{"type":"tile","entity":"light.a"}]}""",
        )
        for (json in unmodelled) {
            val v = measureLayoutCard(json, build = builder)
            val exact = ExactHeight.of(v, v.measuredHeight)
            assertTrue("expected NaN for $json, got $exact", exact.isNaN())
        }
    }

    @Test
    fun sectionsUnderLayoutCardStartAtExactRoundedTop() {
        // Two sections in a single-column sections view:
        // Section 0: layout-card grid with two headings stacked (2 rows of 38.4 + 18 = 56.4 each, 8px = 12px gap, 12px pad) -> 136.8 px.
        // Section 1: heading 24 CSS px (36 px) below -> 172.8 px -> drawn at 173 (whole px gave 172).
        val viewJson = """{
            "type":"sections","max_columns":1,"sections":[
                {"type":"grid","cards":[{
                    "type":"custom:layout-card",
                    "layout_type":"custom:grid-layout",
                    "layout":{"grid-template-columns":"1fr","grid-gap":"8px"},
                    "cards":[
                        {"type":"heading","heading":"A"},
                        {"type":"heading","heading":"B"}
                    ]
                }]},
                {"type":"grid","cards":[{"type":"heading","heading":"C"}]}
            ]
        }"""
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val vitro = VitroView(controller.get(), EntityStore(), 0xFF000000.toInt()).apply {
                useTestSession()
                holdFirstBuildForStatesMs = 0
            }
            controller.get().setContentView(vitro)
            vitro.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[$viewJson]}""")), null)
            repeat(3) {
                ShadowLooper.idleMainLooper()
                vitro.measure(MeasureSpec.makeMeasureSpec(720, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(2400, MeasureSpec.EXACTLY))
                vitro.layout(0, 0, 720, 2400)
            }
            val layoutCard = ParityViews.all(vitro).filterIsInstance<LayoutCardView>().single()
            val headingC = ParityViews.all(vitro).filterIsInstance<HeadingCardView>().last()
            val (_, lcY) = ParityViews.offsetIn(vitro, layoutCard)
            val (_, cY) = ParityViews.offsetIn(vitro, headingC)
            assertEquals(136.8, ExactHeight.of(layoutCard, layoutCard.measuredHeight), 0.05)
            assertEquals(173, (cY - lcY).roundToInt())
        }
    }
}

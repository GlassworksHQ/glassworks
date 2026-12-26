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
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.cards.LayoutCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.VerticalStackInCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityFiles
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.ExactRow
import dev.glassworks.engine.vitro.ui.ExactStackColumn
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.LaysOutFromOriginY
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.view.ViewGroup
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
        var measuredPx: Int,
        override var exactHeightPx: Float,
    ) : View(context), ExactHeight {
        var measures = 0
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            measures++
            val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
                MeasureSpec.getSize(heightMeasureSpec)
            } else {
                measuredPx
            }
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), h)
        }
    }

    /** A card that reads its vertical origin fraction only in layout ([LaysOutFromOriginY]), like a tile card. */
    private class StubOriginLayoutCard(
        context: Context,
        var measuredPx: Int,
        override var exactHeightPx: Float,
    ) : View(context), ExactHeight, LaysOutFromOriginY {
        var measures = 0
        var lastFractionY = 0f
        var layoutPasses = 0

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            measures++
            val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
                MeasureSpec.getSize(heightMeasureSpec)
            } else {
                measuredPx
            }
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), h)
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            lastFractionY = ExactOrigin.ofY(this)
            layoutPasses++
        }

        override fun layOutFromOriginY() {
            lastFractionY = ExactOrigin.ofY(this)
            layoutPasses++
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
    fun aNegativeMarginInsideItsPaddingAndPercentSidesKeepTheExactHeight() {
        // `layout-card-css-lengths` (#4023): 3 px over and under, 7 px round two cards of 83 device px, at 1.5x.
        val build = stubBuilder(mapOf("a.one" to (83 to 83f), "a.two" to (83 to 83f)))
        fun card(margin: String, padding: String) = measureLayoutCard(
            """{"type":"custom:layout-card","layout_type":"custom:masonry-layout","layout":{"margin":"$margin","padding":"$padding","card_margin":"0.5em 0"},
               "cards":[{"type":"tile","entity":"a.one"},{"type":"tile","entity":"a.two"}]}""", widthPx = 486, build = build)
        assertEquals(2 * 83 + ctx.dp * (2 * 3 + 3 * 7f), card("-4px 1em", "0.5rem 2%").exactHeightPx, 0.01f)
        assertTrue("a margin past the padding", card("-14px 1em", "0.5rem 2%").exactHeightPx.isNaN())
        assertTrue("a percentage above and below", card("0", "2%").exactHeightPx.isNaN())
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
        // Vertical layout with break splits into 2 cols: col 0 has PinnedSlot (0) + a (50.4): edge top max(4,8)=8dp=12px
        // + 50.4 + 12 = 74.4 (without the PinnedSlot edge margin it would be 6 + 50.4 + 12 = 68.4);
        // col 1 has b (38.4): top 6 + 38.4 + 12 = 56.4. Tallest = 74.4, plus 12 px padding = 86.4 px.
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
                    "light.a" -> StubExactCard(ctx.context, 50, 50.4f)
                    else -> StubExactCard(ctx.context, 38, 38.4f)
                }
            },
        )
        assertEquals(86.4, ExactHeight.of(vertical, vertical.measuredHeight), 0.05)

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
        // Fixed grid_options.rows, layout height / percentage / row tracks, card_mod height:
        // assert exactHeightPx.isNaN() directly so the check proves exactModelled=false even when
        // measuredHeight equals natural height (114 px).
        val unmodelled = listOf(
            """{"type":"custom:layout-card","layout_type":"custom:grid-layout","grid_options":{"rows":2},"layout":{"grid-template-columns":"1fr"},"cards":[{"type":"tile","entity":"light.a"}]}""",
            """{"type":"custom:layout-card","layout_type":"custom:grid-layout","layout":{"grid-template-columns":"1fr","height":"114px"},"cards":[{"type":"tile","entity":"light.a"}]}""",
            """{"type":"custom:layout-card","layout_type":"custom:grid-layout","layout":{"grid-template-columns":"1fr","height":"100%"},"cards":[{"type":"tile","entity":"light.a"}]}""",
            """{"type":"custom:layout-card","layout_type":"custom:grid-layout","layout":{"grid-template-columns":"1fr","grid-template-rows":"50%"},"cards":[{"type":"tile","entity":"light.a"}]}""",
            """{"type":"custom:layout-card","layout_type":"custom:grid-layout","layout":{"grid-template-columns":"1fr","grid-auto-rows":"56px"},"cards":[{"type":"tile","entity":"light.a"}]}""",
            """{"type":"custom:layout-card","layout_type":"custom:grid-layout","layout":{"grid-template-columns":"1fr","padding":"10% 0"},"cards":[{"type":"tile","entity":"light.a"}]}""",
            """{"type":"custom:layout-card","layout_type":"custom:grid-layout","layout":{"grid-template-columns":"1fr"},"card_mod":{"style":"ha-card { height: 114px; }"},"cards":[{"type":"tile","entity":"light.a"}]}""",
        )
        for (json in unmodelled) {
            val v = measureLayoutCard(json, build = builder)
            assertTrue("expected exactHeightPx NaN for $json, got ${v.exactHeightPx}", v.exactHeightPx.isNaN())
            assertTrue("expected ExactHeight.of NaN for $json", ExactHeight.of(v, v.measuredHeight).isNaN())
        }
    }

    @Test
    fun stretchedLayoutCardKeepsExactRowTopsAndReportsNaNWhenStretched() {
        // M1: three 38.4 px rows in one column at 1.5x (default 18 px card margins, 6 px top padding).
        // Row 2 exact top = 6 + (38.4 + 18) + (38.4 + 18) = 118.8 -> drawn at 119 (whole px gives 118).
        val cfg = LovelaceParser.parseCard(
            JSONObject(
                """{
                    "type":"custom:layout-card",
                    "layout_type":"custom:grid-layout",
                    "layout":{"grid-template-columns":"1fr"},
                    "cards":[
                        {"type":"tile","entity":"light.a"},
                        {"type":"tile","entity":"light.b"},
                        {"type":"tile","entity":"light.c"}
                    ]
                }""",
            ),
        )
        val view = LayoutCardView(ctx, cfg, { StubExactCard(ctx.context, 38, 38.4f) }, widthDp = 400)
        // First measure natural (UNSPECIFIED), then stretch to EXACTLY 250 (as HaGridLayout or isFillViewport does).
        view.measure(MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        view.measure(MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(250, MeasureSpec.EXACTLY))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        assertEquals("row 2 keeps exact rounded top when stretched", 119, view.tracks[2].top)
        assertEquals("natural exactHeightPx preserved for cache reuse", 181.2f, view.exactHeightPx, 0.05f)
        assertTrue("ExactHeight.of returns NaN for stretched height 250", ExactHeight.of(view, view.measuredHeight).isNaN())
    }

    @Test
    fun stretchedChildInExactRowKeepsExactHeightAfterSiblingUpdates() {
        // M2 case 1: short LayoutCardView beside a taller sibling in ExactRow; taller sibling requests layout.
        val shortCfg = LovelaceParser.parseCard(
            JSONObject(
                """{
                    "type":"custom:layout-card",
                    "layout_type":"custom:grid-layout",
                    "layout":{"grid-template-columns":"1fr"},
                    "cards":[{"type":"tile","entity":"light.a"}]
                }""",
            ),
        )
        val shortLc = LayoutCardView(ctx, shortCfg, { StubExactCard(ctx.context, 38, 38.4f) }, widthDp = 200)
        val tall = StubExactCard(ctx.context, 120, 120.4f)
        val row1 = ExactRow(ctx.context, stretchToTallest = true).apply {
            addView(shortLc, LinearLayout.LayoutParams(300, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(tall, LinearLayout.LayoutParams(300, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val wSpec = MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY)
        val uSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        row1.measure(wSpec, uSpec)
        row1.layout(0, 0, row1.measuredWidth, row1.measuredHeight)
        assertEquals(120.4, ExactHeight.of(row1, row1.measuredHeight), 0.05)

        // Only the taller sibling updates and requests layout (shortLc hits Android's measure cache).
        tall.measuredPx = 124
        tall.exactHeightPx = 124.4f
        tall.requestLayout()
        row1.measure(wSpec, uSpec)
        row1.layout(0, 0, row1.measuredWidth, row1.measuredHeight)
        assertEquals("layout-card in ExactRow stays exact after sibling update", 124.4, ExactHeight.of(row1, row1.measuredHeight), 0.05)

        // M2 case 2: horizontal VerticalStackInCardView beside a taller sibling in a LayoutCardView grid row.
        val vsicCfg = LovelaceParser.parseCard(
            JSONObject(
                """{
                    "type":"custom:vertical-stack-in-card",
                    "horizontal":true,
                    "cards":[
                        {"type":"tile","entity":"light.x"},
                        {"type":"tile","entity":"light.y"}
                    ]
                }""",
            ),
        )
        val vsic = VerticalStackInCardView(ctx, vsicCfg) { StubExactCard(ctx.context, 50, 50.4f) }
        val tall2 = StubExactCard(ctx.context, 140, 140.4f)
        val gridCfg = LovelaceParser.parseCard(
            JSONObject(
                """{
                    "type":"custom:layout-card",
                    "layout_type":"custom:grid-layout",
                    "layout":{"grid-template-columns":"1fr 1fr"},
                    "cards":[
                        {"type":"tile","entity":"light.left"},
                        {"type":"tile","entity":"light.right"}
                    ]
                }""",
            ),
        )
        val grid = LayoutCardView(ctx, gridCfg, { c -> if (c.entity == "light.left") vsic else tall2 }, widthDp = 400)
        grid.measure(wSpec, uSpec)
        grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
        // Row: 140.4 + 18 (card margins) + 12 (outer padding) = 170.4.
        assertEquals(170.4, ExactHeight.of(grid, grid.measuredHeight), 0.05)

        // Sibling updates while vsic was stretched; vsic must not report a stale NaN from its stretched column.
        tall2.measuredPx = 144
        tall2.exactHeightPx = 144.4f
        tall2.requestLayout()
        grid.measure(wSpec, uSpec)
        grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
        assertEquals("horizontal vertical-stack-in-card in grid row stays exact after sibling update", 174.4, ExactHeight.of(grid, grid.measuredHeight), 0.05)
    }

    @Test
    fun unmodelledViewLayoutKeysReportNaN() {
        val builder = stubBuilder(mapOf("light.a" to (38 to 38.4f), "light.b" to (38 to 38.4f)))
        val cases = listOf(
            """{"type":"custom:layout-card","layout_type":"custom:grid-layout","layout":{"grid-template-columns":"1fr 1fr"},"cards":[{"type":"tile","entity":"light.a","view_layout":{"grid-row":"1 / 3"}}]}""",
            """{"type":"custom:layout-card","layout_type":"custom:grid-layout","layout":{"grid-template-columns":"1fr"},"cards":[{"type":"tile","entity":"light.a","view_layout":{"grid-row-start":"1"}}]}""",
            """{"type":"custom:layout-card","layout_type":"custom:grid-layout","layout":{"grid-template-columns":"1fr"},"cards":[{"type":"tile","entity":"light.a","view_layout":{"grid-row-end":"2"}}]}""",
        )
        for (json in cases) {
            val v = measureLayoutCard(json, build = builder)
            assertTrue("expected NaN for $json, got ${v.exactHeightPx}", v.exactHeightPx.isNaN())
        }
    }

    /** `view_layout.show: never` leaves the card out (#3727): the rest is as tall as without it. */
    @Test
    fun aCardThatIsNeverShownTakesNoHeight() {
        val builder = stubBuilder(mapOf("light.a" to (38 to 38.4f), "light.b" to (38 to 38.4f)))
        val shown = """{"type":"tile","entity":"light.a"}"""
        val never = """{"type":"tile","entity":"light.b","view_layout":{"show":"never"}}"""
        for (layout in listOf(""""layout_type":"custom:grid-layout","layout":{"grid-template-columns":"1fr"}""", """"layout_type":"custom:masonry-layout","layout":{"width":200}""")) {
            fun height(cards: String) = measureLayoutCard("""{"type":"custom:layout-card",$layout,"cards":[$cards]}""", build = builder).exactHeightPx
            // Its padding alone: 4 px above and below, at 1.5x.
            assertEquals(layout, 12f, height(never), 0.01f)
            assertEquals(layout, height(shown), height("$shown,$never"), 0.01f)
            assertTrue(layout, !height(shown).isNaN())
        }
    }

    @Test
    fun hiddenCardsReportNaNAtBuildTimeAndWhenVisibilityChangesLater() {
        val wSpec = MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY)
        val uSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

        // L2 column layout: first card hidden at build time -> NaN.
        val colBuiltHidden = measureLayoutCard(
            """{
                "type":"custom:layout-card",
                "layout_type":"custom:vertical-layout",
                "layout":{"width":400},
                "cards":[
                    {"type":"tile","entity":"light.a"},
                    {"type":"tile","entity":"light.b"}
                ]
            }""",
            build = { c ->
                StubExactCard(ctx.context, 38, 38.4f).apply {
                    if (c.entity == "light.a") visibility = View.GONE
                }
            },
        )
        assertTrue("hidden first card in column must report NaN", colBuiltHidden.exactHeightPx.isNaN())

        // L2 grid layout: all-hidden row at build time -> NaN.
        val gridBuiltHidden = measureLayoutCard(
            """{
                "type":"custom:layout-card",
                "layout_type":"custom:grid-layout",
                "layout":{"grid-template-columns":"1fr","grid-gap":"8px"},
                "cards":[
                    {"type":"tile","entity":"light.a"},
                    {"type":"tile","entity":"light.b"}
                ]
            }""",
            build = { c ->
                StubExactCard(ctx.context, 38, 38.4f).apply {
                    if (c.entity == "light.a") visibility = View.GONE
                }
            },
        )
        assertTrue("hidden card in grid must report NaN", gridBuiltHidden.exactHeightPx.isNaN())

        // Dynamic toggle: visible -> hidden -> visible for both column and grid layouts.
        val firstColCard = StubExactCard(ctx.context, 38, 38.4f)
        val secondColCard = StubExactCard(ctx.context, 38, 38.4f)
        val dynCol = LayoutCardView(
            ctx,
            LovelaceParser.parseCard(
                JSONObject(
                    """{
                        "type":"custom:layout-card",
                        "layout_type":"custom:vertical-layout",
                        "layout":{"width":400},
                        "cards":[
                            {"type":"tile","entity":"light.a"},
                            {"type":"tile","entity":"light.b"}
                        ]
                    }""",
                ),
            ),
            { c -> if (c.entity == "light.a") firstColCard else secondColCard },
            widthDp = 400,
        )
        dynCol.measure(wSpec, uSpec)
        dynCol.layout(0, 0, dynCol.measuredWidth, dynCol.measuredHeight)
        assertEquals(118.8, ExactHeight.of(dynCol, dynCol.measuredHeight), 0.05)

        firstColCard.visibility = View.GONE
        dynCol.measure(wSpec, uSpec)
        dynCol.layout(0, 0, dynCol.measuredWidth, dynCol.measuredHeight)
        assertTrue("column flips to NaN when card hides later", dynCol.exactHeightPx.isNaN())

        firstColCard.visibility = View.VISIBLE
        dynCol.measure(wSpec, uSpec)
        dynCol.layout(0, 0, dynCol.measuredWidth, dynCol.measuredHeight)
        assertEquals("column returns to exact when card shows again", 118.8, ExactHeight.of(dynCol, dynCol.measuredHeight), 0.05)

        val firstGridCard = StubExactCard(ctx.context, 38, 38.4f)
        val secondGridCard = StubExactCard(ctx.context, 38, 38.4f)
        val dynGrid = LayoutCardView(
            ctx,
            LovelaceParser.parseCard(
                JSONObject(
                    """{
                        "type":"custom:layout-card",
                        "layout_type":"custom:grid-layout",
                        "layout":{"grid-template-columns":"1fr","grid-gap":"8px"},
                        "cards":[
                            {"type":"tile","entity":"light.a"},
                            {"type":"tile","entity":"light.b"}
                        ]
                    }""",
                ),
            ),
            { c -> if (c.entity == "light.a") firstGridCard else secondGridCard },
            widthDp = 400,
        )
        dynGrid.measure(wSpec, uSpec)
        dynGrid.layout(0, 0, dynGrid.measuredWidth, dynGrid.measuredHeight)
        assertEquals(136.8, ExactHeight.of(dynGrid, dynGrid.measuredHeight), 0.05)

        firstGridCard.visibility = View.GONE
        dynGrid.measure(wSpec, uSpec)
        dynGrid.layout(0, 0, dynGrid.measuredWidth, dynGrid.measuredHeight)
        assertTrue("grid flips to NaN when row hides later", dynGrid.exactHeightPx.isNaN())

        firstGridCard.visibility = View.VISIBLE
        dynGrid.measure(wSpec, uSpec)
        dynGrid.layout(0, 0, dynGrid.measuredWidth, dynGrid.measuredHeight)
        assertEquals("grid returns to exact when row shows again", 136.8, ExactHeight.of(dynGrid, dynGrid.measuredHeight), 0.05)
    }

    @Test
    fun exactRowPassesMainHeightSoNaNLayoutCardMatchesMainHeight() {
        // L3: two-column layout at 1.5x: col 0 has two 38.4 px cards (whole px = 6+38+12+38+12 = 106,
        // exact = 106.8 -> col 0 grows to 107 with mainHeightPx = 106); col 1 has a shorter NaN card (40 px).
        // LayoutCardView reports NaN and MUST shrink back to main's height (106 + 12 = 118, not 119).
        val view = measureLayoutCard(
            """{
                "type":"custom:layout-card",
                "layout_type":"custom:vertical-layout",
                "layout":{"width":200},
                "cards":[
                    {"type":"tile","entity":"light.a"},
                    {"type":"tile","entity":"light.b"},
                    {"type":"custom:layout-break"},
                    {"type":"tile","entity":"light.nan"}
                ]
            }""",
            widthPx = 600,
            build = stubBuilder(
                mapOf(
                    "light.a" to (38 to 38.4f),
                    "light.b" to (38 to 38.4f),
                    "light.nan" to (40 to Float.NaN),
                ),
            ),
        )
        assertTrue(view.exactHeightPx.isNaN())
        assertEquals("NaN layout-card stays at main's whole-px height", 118, view.measuredHeight)
    }

    @Test
    fun aGridCardsMarginKeepsItsFractionAndANestedVerticalLayoutMarginReportsNaN() {
        // L4: grid-layout with masonry-view-card-margin: 5px at 1.5x: 7.5 px over and under each card, in 6 px of padding (#3493).
        val theme5 = ThemeResolver.resolve(
            ThemeCatalog(themes = mapOf("m5" to ThemeCatalog.ThemeDefinition(base = mapOf("masonry-view-card-margin" to "5px")))),
            dark = true,
            overrideTheme = "m5",
        )
        val ctx5 = VitroCardContext(ctx.session, ctx.scope.copy(theme = theme5))
        val gridCfg = LovelaceParser.parseCard(
            JSONObject("""{"type":"custom:layout-card","layout_type":"custom:grid-layout","layout":{"grid-template-columns":"1fr"},"cards":[{"type":"tile","entity":"light.a"}]}"""),
        )
        val grid5 = LayoutCardView(ctx5, gridCfg, { StubExactCard(ctx5.context, 38, 38.4f) }, widthDp = 400)
        grid5.measure(MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        assertEquals(6 + 7.5f + 38.4f + 7.5f + 6, grid5.exactHeightPx, 1e-3f)

        // The same in a grid of named areas: the card from 7.5 to 45.9 px of it.
        lateinit var card: View
        val areas = LayoutCardView(ctx5, LovelaceParser.parseCard(JSONObject("""{"type":"custom:layout-card","layout_type":"custom:grid-layout","layout":{"grid-template-columns":"1fr","grid-template-areas":"\"a\""},"cards":[{"type":"tile","entity":"light.a","view_layout":{"grid-area":"a"}}]}""")),
            { StubExactCard(ctx5.context, 38, 38.4f).also { card = it } }, widthDp = 400)
        areas.measure(MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        areas.layout(0, 0, 600, areas.measuredHeight)
        assertEquals(6 + 7.5f + 38.4f + 7.5f + 6, areas.exactHeightPx, 1e-3f)
        assertEquals(8 to 46, card.top to card.bottom)

        // L5: nested layout-card with vertical layout.margin inside a layout-card column -> NaN.
        val innerCfg = LovelaceParser.parseCard(
            JSONObject("""{"type":"custom:layout-card","layout_type":"custom:grid-layout","layout":{"grid-template-columns":"1fr","margin":"8px 0"},"cards":[{"type":"tile","entity":"light.inner"}]}"""),
        )
        val outer = measureLayoutCard(
            """{"type":"custom:layout-card","layout_type":"custom:vertical-layout","layout":{"width":400},"cards":[{"type":"tile","entity":"light.nested"}]}""",
            build = { LayoutCardView(ctx, innerCfg, { StubExactCard(ctx.context, 38, 38.4f) }, widthDp = 400) },
        )
        assertTrue("nested layout-card with vertical layout.margin must report NaN", outer.exactHeightPx.isNaN())
    }

    /** A card that reads its vertical origin fraction during measure ([MeasuresFromOriginY]), like Markdown. */
    private class StubOriginMeasureCard(
        context: Context,
        var measuredPx: Int,
        override var exactHeightPx: Float,
    ) : View(context), ExactHeight, dev.glassworks.engine.vitro.ui.MeasuresFromOriginY {
        var measures = 0
        var lastFractionY = 0f

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            measures++
            lastFractionY = ExactOrigin.ofY(this)
            val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
                MeasureSpec.getSize(heightMeasureSpec)
            } else {
                measuredPx
            }
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), h)
        }
    }

    @Test
    fun fractionOnlyPassUpdatesLayoutReaderWithoutRemeasuringStretchedSibling() {
        // L6 + fraction-only test: layout-card under an ExactHeight predecessor in ExactStackColumn.
        // Grid row holds a stretched non-reader (50px), a taller LaysOutFromOriginY reader (100px), and a
        // MeasuresFromOriginY reader (60px) so the row remeasures on a fraction-only pass.
        val above = StubExactCard(ctx.context, 100, 100f)
        val stretchedNonReader = StubExactCard(ctx.context, 50, 50f)
        val tallReader = StubOriginLayoutCard(ctx.context, 100, 100f)
        val measureReader = StubOriginMeasureCard(ctx.context, 60, 60f)
        val lcCfg = LovelaceParser.parseCard(
            JSONObject(
                """{
                    "type":"custom:layout-card",
                    "layout_type":"custom:grid-layout",
                    "layout":{"grid-template-columns":"1fr 1fr 1fr"},
                    "cards":[
                        {"type":"tile","entity":"light.nonreader"},
                        {"type":"tile","entity":"light.reader"},
                        {"type":"tile","entity":"light.measure"}
                    ]
                }""",
            ),
        )
        val lc = LayoutCardView(
            ctx,
            lcCfg,
            { c ->
                when (c.entity) {
                    "light.nonreader" -> stretchedNonReader
                    "light.reader" -> tallReader
                    else -> measureReader
                }
            },
            widthDp = 400,
        )
        val root = ExactStackColumn(ctx.context).apply {
            addView(above, ExactStackColumn.CardParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(lc, ExactStackColumn.CardParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val wSpec = MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY)
        val uSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        root.measure(wSpec, uSpec)
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        assertEquals(0f, tallReader.lastFractionY, 1e-4f)
        assertEquals(0f, measureReader.lastFractionY, 1e-4f)
        val nonReaderMeasuresBefore = stretchedNonReader.measures
        val readerMeasuresBefore = tallReader.measures
        val readerLayoutsBefore = tallReader.layoutPasses

        // Fraction-only change above: 100.0 -> 100.4 (whole px stays 100).
        above.exactHeightPx = 100.4f
        above.requestLayout()
        root.measure(wSpec, uSpec)
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)

        assertEquals("layout reader gets new 0.4 fraction", 0.4f, tallReader.lastFractionY, 1e-3f)
        assertEquals("measure reader gets new 0.4 fraction", 0.4f, measureReader.lastFractionY, 1e-3f)
        assertTrue("reader laid out again for new fraction", tallReader.layoutPasses > readerLayoutsBefore)
        assertEquals("reader not remeasured on fraction-only pass", readerMeasuresBefore, tallReader.measures)
        assertEquals("stretched non-reader not remeasured on fraction-only pass", nonReaderMeasuresBefore, stretchedNonReader.measures)
    }

    @Test
    fun childInsideColumnStillMeasuresAfterFractionOnlyChangeAbove() {
        // #3501 / #3511 check: a LaysOutFromOriginY child inside ExactStackColumn must not keep a stale
        // layout-requested mark after a fraction-only change above it, so a later content change still measures it.
        val above = StubExactCard(ctx.context, 100, 100f)
        val reader = StubOriginLayoutCard(ctx.context, 60, 60f)
        val col = ExactStackColumn(ctx.context).apply {
            addView(above, ExactStackColumn.CardParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(reader, ExactStackColumn.CardParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            controller.get().setContentView(
                FrameLayout(controller.get()).apply {
                    addView(col, FrameLayout.LayoutParams(600, ViewGroup.LayoutParams.WRAP_CONTENT))
                },
            )
            ShadowLooper.idleMainLooper()
            assertEquals(60, reader.height)
            assertEquals(0f, reader.lastFractionY, 1e-4f)

            // Fraction-only change above: 100.0 -> 100.4.
            above.exactHeightPx = 100.4f
            above.requestLayout()
            ShadowLooper.idleMainLooper()
            assertEquals(0.4f, reader.lastFractionY, 1e-3f)
            assertEquals(
                "no view left waiting for a layout after fraction-only pass",
                emptyList<String>(),
                ParityViews.all(col).filter { it.isLayoutRequested }.map { it.javaClass.simpleName }.toList(),
            )

            // Now the reader's own content grows: requestLayout() must propagate and remeasure it to 90 px.
            reader.measuredPx = 90
            reader.exactHeightPx = 90f
            reader.requestLayout()
            ShadowLooper.idleMainLooper()
            assertEquals("reader measured to its new height", 90, reader.height)
        }
    }

    @Test
    fun nanLayoutCardPassesEnclosingTopFractionToItsCardsLikeMain() {
        val wSpec = MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY)
        val uSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

        // Case A: hidden card in column layout under a 100.4 px predecessor in a sections grid (fy = 0.4).
        val aboveCol = StubExactCard(ctx.context, 100, 100.4f)
        val hiddenColCard = StubExactCard(ctx.context, 38, 38.4f).apply { visibility = View.GONE }
        val visibleColReader = StubOriginLayoutCard(ctx.context, 38, 38.4f)
        val colLc = LayoutCardView(
            ctx,
            LovelaceParser.parseCard(
                JSONObject(
                    """{
                        "type":"custom:layout-card",
                        "layout_type":"custom:vertical-layout",
                        "layout":{"width":400},
                        "cards":[
                            {"type":"tile","entity":"light.hidden"},
                            {"type":"tile","entity":"light.visible"}
                        ]
                    }""",
                ),
            ),
            { c -> if (c.entity == "light.hidden") hiddenColCard else visibleColReader },
            widthDp = 400,
        )
        val colRoot = HaGridLayout(ctx.context, 1, 0, 0, stretch = true).apply {
            addView(aboveCol, HaGridLayout.LayoutParams(1))
            addView(colLc, HaGridLayout.LayoutParams(1))
        }
        colRoot.measure(wSpec, uSpec)
        colRoot.layout(0, 0, colRoot.measuredWidth, colRoot.measuredHeight)
        assertTrue(colLc.exactHeightPx.isNaN())
        assertEquals("enclosing cell gave layout-card 0.4", 0.4f, ExactOrigin.ofY(colLc), 1e-3f)
        assertEquals("hidden-card column layout keeps enclosing 0.4 fraction", 0.4f, ExactOrigin.ofY(visibleColReader), 1e-3f)
        assertEquals("layout reader saw enclosing 0.4 fraction", 0.4f, visibleColReader.lastFractionY, 1e-3f)

        // When the predecessor's fraction changes later (0.4 -> 0.2), the NaN layout-card forwards 0.2 too.
        aboveCol.exactHeightPx = 100.2f
        aboveCol.requestLayout()
        colRoot.measure(wSpec, uSpec)
        colRoot.layout(0, 0, colRoot.measuredWidth, colRoot.measuredHeight)
        assertEquals("updated enclosing 0.2 fraction reaches column child", 0.2f, visibleColReader.lastFractionY, 1e-3f)

        // Case B: a grid card with a margin of 7.5 px (5px at 1.5x) in 6 px of padding, under a 100.4 px predecessor: its top is at 113.9.
        val theme5 = ThemeResolver.resolve(
            ThemeCatalog(themes = mapOf("m5" to ThemeCatalog.ThemeDefinition(base = mapOf("masonry-view-card-margin" to "5px")))),
            dark = true,
            overrideTheme = "m5",
        )
        val ctx5 = VitroCardContext(ctx.session, ctx.scope.copy(theme = theme5))
        val aboveGrid = StubExactCard(ctx5.context, 100, 100.4f)
        val gridReader = StubOriginLayoutCard(ctx5.context, 38, 38.4f)
        val gridLc = LayoutCardView(
            ctx5,
            LovelaceParser.parseCard(
                JSONObject(
                    """{
                        "type":"custom:layout-card",
                        "layout_type":"custom:grid-layout",
                        "layout":{"grid-template-columns":"1fr"},
                        "cards":[{"type":"tile","entity":"light.a"}]
                    }""",
                ),
            ),
            { gridReader },
            widthDp = 400,
        )
        val gridRoot = HaGridLayout(ctx5.context, 1, 0, 0, stretch = true).apply {
            addView(aboveGrid, HaGridLayout.LayoutParams(1))
            addView(gridLc, HaGridLayout.LayoutParams(1))
        }
        gridRoot.measure(wSpec, uSpec)
        gridRoot.layout(0, 0, gridRoot.measuredWidth, gridRoot.measuredHeight)
        assertEquals("enclosing cell gave grid layout-card 0.4", 0.4f, ExactOrigin.ofY(gridLc), 1e-3f)
        assertEquals("its own margin's half px on top", -0.1f, ExactOrigin.ofY(gridReader), 1e-3f)
        assertEquals("grid layout reader saw it", -0.1f, gridReader.lastFractionY, 1e-3f)
        val at = generateSequence(gridReader as View) { it.parent as? View }.takeWhile { it !== gridRoot }.sumOf { it.top }
        assertEquals("and is drawn there", 114, at)
    }

    /**
     * Named areas with a card margin of 5 px (7.5 at 1.5x) in a grid 105.6 px down: the card from 113.1 to 151.5 px is drawn from 113 to 152,
     * where a margin rounded by itself put it at 114. When only what's above changes, the grid rounds again.
     */
    @Test
    fun aNamedAreaGridRoundsBothEdgesAgainForANewFraction() {
        val theme5 = ThemeResolver.resolve(
            ThemeCatalog(themes = mapOf("m5" to ThemeCatalog.ThemeDefinition(base = mapOf("masonry-view-card-margin" to "5px")))), dark = true, overrideTheme = "m5",
        )
        val ctx5 = VitroCardContext(ctx.session, ctx.scope.copy(theme = theme5))
        // 6 px of the 105.6 are layout-card's own padding.
        val above = StubExactCard(ctx5.context, 100, 99.6f)
        val card = StubOriginLayoutCard(ctx5.context, 38, 38.4f)
        val lc = LayoutCardView(ctx5, LovelaceParser.parseCard(JSONObject(
            """{"type":"custom:layout-card","layout_type":"custom:grid-layout","layout":{"grid-template-columns":"1fr","grid-template-areas":"\"a\""},
                "cards":[{"type":"tile","entity":"light.a","view_layout":{"grid-area":"a"}}]}""")), { card }, widthDp = 400)
        val root = HaGridLayout(ctx5.context, 1, 0, 0, stretch = true).apply {
            addView(above, HaGridLayout.LayoutParams(1))
            addView(lc, HaGridLayout.LayoutParams(1))
        }
        fun edges(): Pair<Int, Int> {
            root.measure(MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
            val top = generateSequence(card as View) { it.parent as? View }.takeWhile { it !== root }.sumOf { it.top }
            return top to top + card.height
        }
        assertEquals(113 to 152, edges())
        assertEquals(ExactOrigin.fraction(113.1), card.lastFractionY, 1e-3f)
        // 100.2 px: the card from 113.7 to 152.1, a px lower at the top alone.
        above.exactHeightPx = 100.2f
        above.requestLayout()
        assertEquals(114 to 152, edges())
        assertEquals(ExactOrigin.fraction(113.7), card.lastFractionY, 1e-3f)
    }

    /**
     * Two tiles beside a card over both rows, 255.2 px high: each is 112.6 px, laid out as 113 and 112, and its state is centred in the 112.6.
     * GeckoView's state is 79.1 px under each tile's exact top at 1.5x; the second was drawn a px high (`view-layout-grid-areas`), and at 2x both names.
     * Measured again, when the tiles answer from their cache and stand stretched, it's the same.
     */
    @Test
    fun aStretchedTileInNamedAreasCentresItsLinesInItsExactHeight() = stretchedTilesInNamedAreas(1.5f)

    @Test
    @Config(qualifiers = "w960dp-h2400dp-port-xhdpi")
    fun aStretchedTileInNamedAreasCentresItsLinesInItsExactHeightAt2x() = stretchedTilesInNamedAreas(2f)

    private fun stretchedTilesInNamedAreas(dp: Float) {
        assertEquals(dp, ctx.dp, 0f)
        for (id in listOf("light.a", "light.b")) ctx.store.putLocal(EntityState(id, "on", mapOf("friendly_name" to "Lamp", "brightness" to 128, "supported_color_modes" to listOf("brightness"))))
        for (tenth in 0..20) {
            val side = 169.6f * dp + tenth / 10f
            val tiles = ArrayList<TileCardView>()
            val lc = LayoutCardView(ctx, LovelaceParser.parseCard(JSONObject(
                """{"type":"custom:layout-card","layout_type":"custom:grid-layout","layout":{"grid-template-columns":"1fr 1fr","grid-gap":"8px","grid-template-areas":"\"side a\" \"side b\""},
                    "cards":[{"type":"button","view_layout":{"grid-area":"side"}},{"type":"tile","entity":"light.a","view_layout":{"grid-area":"a"}},{"type":"tile","entity":"light.b","view_layout":{"grid-area":"b"}}]}""")),
                { c -> if (c.type == "tile") TileCardView(ctx, c).also { tiles += it } else StubExactCard(ctx.context, side.roundToInt(), side) }, widthDp = 800)
            for (pass in 1..2) {
                for (p in generateSequence(tiles.firstOrNull()?.parent as? View) { it.parent as? View }) p.forceLayout()
                lc.measure(MeasureSpec.makeMeasureSpec((800 * dp).toInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                lc.layout(0, 0, lc.measuredWidth, lc.measuredHeight)
                // Its least width for the `1fr` columns, its own height, and stretched: however often the grid goes over its rows for the fractions.
                if (pass == 1) assertEquals(listOf(3, 3), tiles.map { it.measures })
            }
            assertEquals(2, tiles.size)
            // Less the 4 and 8 px margins and the 8 px gap of the two rows.
            val tall = (side - 20.0 * dp) / 2
            val name = (tall - 36.8 * dp) / 2
            for ((i, tile) in tiles.withIndex()) {
                for ((line, top, high) in listOf(Triple(tile.titleView, name, 22.4f * dp), Triple(tile.stateView, name + 22.4 * dp, 14.4f * dp))) {
                    val at = generateSequence(line as View) { it.parent as View }.takeWhile { it !== tile }.sumOf { it.top }
                    val fm = line.paint.fontMetrics
                    val exact = top + CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, line.textSize, high, line.typeface)
                    assertEquals("side $side, tile $i of ${tile.height}: ${line.text}", ExactOrigin.snap(ExactOrigin.ofY(tile), exact), (at + line.baseline + line.translationY).roundToInt())
                }
            }
        }
    }

    /** A grid of named areas under a card that ends at 100.4 px: each card rounds from its own exact top, and is measured once. */
    @Test
    fun aNamedAreaGridBetweenPixelsRoundsEachCardOnce() {
        val above = StubExactCard(ctx.context, 100, 100.4f)
        val readers = listOf("a", "b").associateWith { StubOriginLayoutCard(ctx.context, 38, 38.4f) }
        val lc = LayoutCardView(ctx, LovelaceParser.parseCard(JSONObject(
            """{"type":"custom:layout-card","layout_type":"custom:grid-layout","layout":{"grid-template-columns":"1fr","grid-template-areas":"\"a\" \"b\""},
                "cards":[{"type":"tile","entity":"light.a","view_layout":{"grid-area":"a"}},{"type":"tile","entity":"light.b","view_layout":{"grid-area":"b"}}]}""")),
            { c -> readers.getValue(c.entity!!.substringAfter('.')) }, widthDp = 400)
        val root = HaGridLayout(ctx.context, 1, 0, 0, stretch = true).apply {
            addView(above, HaGridLayout.LayoutParams(1))
            addView(lc, HaGridLayout.LayoutParams(1))
        }
        root.measure(MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        // 100.4 px, layout-card's 6 of padding, a margin of 6 over each card and 12 under it, cards of 38.4: tops at 112.4 and 168.8.
        for ((name, top) in listOf("a" to 112.4, "b" to 168.8)) {
            val card = readers.getValue(name)
            assertEquals(name, ExactOrigin.fraction(top), card.lastFractionY, 1e-3f)
            assertEquals(name, ExactOrigin.roundHalfUp(top), generateSequence(card as View) { it.parent as? View }.takeWhile { it !== root }.sumOf { it.top })
        }
    }

    @Test
    fun horizontalVerticalStackInGridRowStaysExactAcrossHideShowWidthChangeAndUnstretch() {
        fun makePair(): Triple<LayoutCardView, View, StubExactCard> {
            val vsicCfg = LovelaceParser.parseCard(
                JSONObject(
                    """{
                        "type":"custom:vertical-stack-in-card",
                        "horizontal":true,
                        "cards":[
                            {"type":"tile","entity":"light.x"},
                            {"type":"tile","entity":"light.y"}
                        ]
                    }""",
                ),
            )
            val vsic = VerticalStackInCardView(ctx, vsicCfg) { StubExactCard(ctx.context, 50, 50.4f) }
            val tall = StubExactCard(ctx.context, 140, 140.4f)
            val gridCfg = LovelaceParser.parseCard(
                JSONObject(
                    """{
                        "type":"custom:layout-card",
                        "layout_type":"custom:grid-layout",
                        "layout":{"grid-template-columns":"1fr 1fr"},
                        "cards":[
                            {"type":"tile","entity":"light.left"},
                            {"type":"tile","entity":"light.right"}
                        ]
                    }""",
                ),
            )
            val grid = LayoutCardView(ctx, gridCfg, { c -> if (c.entity == "light.left") vsic else tall }, widthDp = 400)
            return Triple(grid, vsic, tall)
        }

        val wA = MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY)
        val wB = MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY)
        val uSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

        // Sequence A: hide and show horizontal stack while nothing inside it requests layout.
        run {
            val (grid, vsic, _) = makePair()
            grid.measure(wA, uSpec)
            grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
            assertEquals(170.4, ExactHeight.of(grid, grid.measuredHeight), 0.05)

            vsic.visibility = View.GONE
            grid.measure(wA, uSpec)
            grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
            assertTrue(grid.exactHeightPx.isNaN())

            vsic.visibility = View.VISIBLE
            grid.measure(wA, uSpec)
            grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
            assertEquals("sequence A: hide/show keeps exact height", 170.4, ExactHeight.of(grid, grid.measuredHeight), 0.05)
        }

        // Sequence B: width A -> width B -> width A (column's measure cache still holds width A).
        run {
            val (grid, _, tall) = makePair()
            grid.measure(wA, uSpec)
            grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
            assertEquals(170.4, ExactHeight.of(grid, grid.measuredHeight), 0.05)

            grid.measure(wB, uSpec)
            grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
            assertEquals(170.4, ExactHeight.of(grid, grid.measuredHeight), 0.05)

            grid.measure(wA, uSpec)
            grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
            // Requesting a layout on tall after returning to wA forces the row to re-read the un-stretched stack.
            tall.requestLayout()
            grid.measure(wA, uSpec)
            grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
            assertEquals("sequence B: width A -> B -> A keeps exact height", 170.4, ExactHeight.of(grid, grid.measuredHeight), 0.05)
        }

        // Sequence C: taller sibling becomes shorter than stack, then a second measure runs before layout.
        run {
            val (grid, vsic, tall) = makePair()
            grid.measure(wA, uSpec)
            grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
            assertEquals(170.4, ExactHeight.of(grid, grid.measuredHeight), 0.05)

            tall.measuredPx = 30
            tall.exactHeightPx = 30.0f
            tall.requestLayout()
            grid.measure(wA, uSpec)
            // Second measure before layout(): must still see stack's 50.4 (plus 2px border + 18px margin + 12px pad).
            val expectedExact = ExactHeight.of(grid, grid.measuredHeight)
            assertTrue("sequence C pass 1 is exact (got $expectedExact)", !expectedExact.isNaN())
            tall.requestLayout()
            grid.measure(wA, uSpec)
            assertEquals("sequence C pass 2 before layout keeps exact height", expectedExact, ExactHeight.of(grid, grid.measuredHeight), 0.05)
            grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
            assertEquals(
                "no stale layout request left inside horizontal stack",
                emptyList<String>(),
                ParityViews.all(vsic).filter { it.isLayoutRequested }.map { it.javaClass.simpleName }.toList(),
            )
        }
    }

    @Test
    fun firstBuildGridRowDoesNotDoubleMeasureNonReadersOnFractionSettle() {
        // Row 0 is 38.4 px (giving Row 1 a 0.4 fraction); Row 1 has a 38.4 px card beside an 84 px tile reader.
        // On a first build, Row 1's children must be measured 3 times total (2 natural + 1 stretch), not 6.
        val row0 = StubExactCard(ctx.context, 38, 38.4f)
        val row1Short = StubExactCard(ctx.context, 38, 38.4f)
        val row1Tall = StubOriginLayoutCard(ctx.context, 84, 84.0f)
        val view = measureLayoutCard(
            """{
                "type":"custom:layout-card",
                "layout_type":"custom:grid-layout",
                "layout":{"grid-template-columns":"1fr 1fr"},
                "cards":[
                    {"type":"tile","entity":"light.r0","view_layout":{"grid-column":"1 / -1"}},
                    {"type":"tile","entity":"light.r1a"},
                    {"type":"tile","entity":"light.r1b"}
                ]
            }""",
            build = { c ->
                when (c.entity) {
                    "light.r0" -> row0
                    "light.r1a" -> row1Short
                    else -> row1Tall
                }
            },
        )
        assertEquals("row 1 short card measured twice (natural + stretch)", 2, row1Short.measures)
        assertEquals("row 1 tall card measured once", 1, row1Tall.measures)
        assertEquals("row 1 tile reader still gets 0.4 fraction on first layout", 0.4f, row1Tall.lastFractionY, 1e-3f)
        assertEquals(170.4, ExactHeight.of(view, view.measuredHeight), 0.05)
    }

    @Test
    fun exactRowSlowPathAndHiddenChildPropagateNewFractionToReaders() {
        val wSpec = MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY)
        val uSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

        // Case (a): sibling updates in the same pass as a fraction change (slow path in ExactRow).
        run {
            val above = StubExactCard(ctx.context, 100, 100.4f)
            val siblingA = StubExactCard(ctx.context, 38, 38.0f)
            val readerB = StubOriginMeasureCard(ctx.context, 84, 84.0f)
            val gridCfg = LovelaceParser.parseCard(
                JSONObject(
                    """{
                        "type":"custom:layout-card",
                        "layout_type":"custom:grid-layout",
                        "layout":{"grid-template-columns":"1fr 1fr"},
                        "cards":[
                            {"type":"tile","entity":"light.a"},
                            {"type":"tile","entity":"light.b"}
                        ]
                    }""",
                ),
            )
            val grid = LayoutCardView(ctx, gridCfg, { c -> if (c.entity == "light.a") siblingA else readerB }, widthDp = 400)
            val parent = HaGridLayout(ctx.context, 1, 0, 0, stretch = true).apply {
                addView(above, HaGridLayout.LayoutParams(1))
                addView(grid, HaGridLayout.LayoutParams(1))
            }
            parent.measure(wSpec, uSpec)
            parent.layout(0, 0, parent.measuredWidth, parent.measuredHeight)
            assertEquals(0.4f, readerB.lastFractionY, 1e-3f)

            // Above changes 100.4 -> 100.7 (fraction 0.4 -> -0.3) while sibling A requests layout in the same pass.
            above.measuredPx = 101
            above.exactHeightPx = 100.7f
            above.requestLayout()
            siblingA.requestLayout()
            parent.measure(wSpec, uSpec)
            parent.layout(0, 0, parent.measuredWidth, parent.measuredHeight)
            assertEquals("case (a): measure-time reader gets new fraction on ExactRow slow path", -0.3f, readerB.lastFractionY, 1e-3f)
        }

        // Case (b): sibling A hides (making layout-card NaN -> fraction 0) then shows again (slow path back to 0.4).
        run {
            val row0 = StubExactCard(ctx.context, 38, 38.4f)
            val siblingA = StubExactCard(ctx.context, 38, 38.0f)
            val readerB = StubOriginMeasureCard(ctx.context, 84, 84.0f)
            val gridCfg = LovelaceParser.parseCard(
                JSONObject(
                    """{
                        "type":"custom:layout-card",
                        "layout_type":"custom:grid-layout",
                        "layout":{"grid-template-columns":"1fr 1fr"},
                        "cards":[
                            {"type":"tile","entity":"light.r0","view_layout":{"grid-column":"1 / -1"}},
                            {"type":"tile","entity":"light.a"},
                            {"type":"tile","entity":"light.b"}
                        ]
                    }""",
                ),
            )
            val grid = LayoutCardView(
                ctx,
                gridCfg,
                { c ->
                    when (c.entity) {
                        "light.r0" -> row0
                        "light.a" -> siblingA
                        else -> readerB
                    }
                },
                widthDp = 400,
            )
            grid.measure(wSpec, uSpec)
            grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
            assertEquals(0.4f, readerB.lastFractionY, 1e-3f)

            siblingA.visibility = View.GONE
            grid.measure(wSpec, uSpec)
            grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
            assertEquals("hidden sibling -> NaN layout-card -> fraction 0", 0f, readerB.lastFractionY, 1e-3f)

            siblingA.visibility = View.VISIBLE
            grid.measure(wSpec, uSpec)
            grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
            assertEquals("case (b): showing sibling restores 0.4 fraction on reader B", 0.4f, readerB.lastFractionY, 1e-3f)
        }

        // Case (c): tallest nested stack B hides while enclosing fraction changes 0.4 -> 0.2, then shows again.
        run {
            val above = StubExactCard(ctx.context, 100, 100.4f)
            val siblingA = StubExactCard(ctx.context, 38, 38.0f)
            val innerReader = StubOriginLayoutCard(ctx.context, 84, 84.0f)
            val vsicCfg = LovelaceParser.parseCard(
                JSONObject("""{"type":"custom:vertical-stack-in-card","cards":[{"type":"tile","entity":"light.inner"}]}"""),
            )
            val stackB = VerticalStackInCardView(ctx, vsicCfg) { innerReader }
            val gridCfg = LovelaceParser.parseCard(
                JSONObject(
                    """{
                        "type":"custom:layout-card",
                        "layout_type":"custom:grid-layout",
                        "layout":{"grid-template-columns":"1fr 1fr"},
                        "cards":[
                            {"type":"tile","entity":"light.a"},
                            {"type":"tile","entity":"light.b"}
                        ]
                    }""",
                ),
            )
            val grid = LayoutCardView(ctx, gridCfg, { c -> if (c.entity == "light.a") siblingA else stackB }, widthDp = 400)
            val parent = HaGridLayout(ctx.context, 1, 0, 0, stretch = true).apply {
                addView(above, HaGridLayout.LayoutParams(1))
                addView(grid, HaGridLayout.LayoutParams(1))
            }
            parent.measure(wSpec, uSpec)
            parent.layout(0, 0, parent.measuredWidth, parent.measuredHeight)
            assertEquals(0.4f, innerReader.lastFractionY, 1e-3f)

            // Hide B and change enclosing fraction 0.4 -> 0.2.
            stackB.visibility = View.GONE
            above.exactHeightPx = 100.2f
            above.requestLayout()
            parent.measure(wSpec, uSpec)
            parent.layout(0, 0, parent.measuredWidth, parent.measuredHeight)
            assertEquals(
                "no stale layout request left inside hidden stack B",
                emptyList<String>(),
                ParityViews.all(stackB).drop(1).filter { it.isLayoutRequested }.map { it.javaClass.simpleName }.toList(),
            )

            // Show B again: row's fraction is already 0.2 (no change in this pass), so B must still update to 0.2.
            stackB.visibility = View.VISIBLE
            parent.measure(wSpec, uSpec)
            parent.layout(0, 0, parent.measuredWidth, parent.measuredHeight)
            assertEquals("case (c): re-shown nested stack receives updated 0.2 fraction", 0.2f, innerReader.lastFractionY, 1e-3f)
            assertEquals(
                "no stale layout request left after showing stack B",
                emptyList<String>(),
                ParityViews.all(stackB).filter { it.isLayoutRequested }.map { it.javaClass.simpleName }.toList(),
            )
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

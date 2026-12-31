/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.cards.LayoutCardAreaGrid
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.HaCssGrid
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.SectionsViewLayout
import dev.glassworks.engine.vitro.ui.SidebarColumn
import dev.glassworks.engine.vitro.ui.ViewFooterLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.sectionSlices
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * Fractional CSS row-gap accumulation (#4767): row gaps stay Float until an edge is snapped, so
 * multi-row grids, sidebars, slices, and layout-card auto-row grids never drift by a pixel per gap
 * at 213 dpi (4/3x, 1.33125x) or 420 dpi (60/23x, 2.625x), while 1x, 1.5x, and 2x stay exact.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h1600dp-mdpi")
class FractionalRowGapTest {
    private val store = EntityStore().apply {
        putLocal(EntityState("light.hall", "on", mapOf("friendly_name" to "Hall")))
        putLocal(EntityState("light.kitchen", "off", mapOf("friendly_name" to "Kitchen")))
        markSnapshot(setOf("light.hall", "light.kitchen"))
    }

    private data class DensityCase(val label: String, val dpi: Int, val dp: Float)

    private val densities = listOf(
        DensityCase("1x", 160, 1f),
        DensityCase("213dpi-raw", 213, 213f / 160f),
        DensityCase("213dpi-gecko", 213, 60f / 45f),
        DensityCase("1.5x", 240, 1.5f),
        DensityCase("2x", 320, 2f),
        DensityCase("420dpi-raw", 420, 2.625f),
        DensityCase("420dpi-gecko", 420, 60f / 23f),
    )

    private fun <T> withView(
        dc: DensityCase,
        viewJson: String,
        widthCss: Int = 500,
        heightCss: Int = 2400,
        borderPxCss: Float = 1f,
        read: (VitroView, Float) -> T,
    ): T {
        RuntimeEnvironment.setQualifiers("w${widthCss}dp-h${heightCss}dp-${dc.dpi}dpi")
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            activity.resources.displayMetrics.density = dc.dp
            val vitro = VitroView(activity, store, 0xFF000000.toInt()).apply {
                useTestSession()
                holdFirstBuildForStatesMs = 0
                if (borderPxCss != 1f) {
                    setThemes(
                        ThemeCatalog(
                            defaultTheme = "custom",
                            defaultDarkTheme = "custom",
                            themes = mapOf("custom" to ThemeCatalog.ThemeDefinition(base = mapOf("ha-card-border-width" to "${borderPxCss.toInt()}px"))),
                        ),
                    )
                }
            }
            activity.setContentView(vitro)
            vitro.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[$viewJson]}""")), null)
            val w = ExactOrigin.roundHalfUp(widthCss * dc.dp.toDouble())
            val h = ExactOrigin.roundHalfUp(heightCss * dc.dp.toDouble())
            repeat(3) {
                ShadowLooper.idleMainLooper()
                vitro.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
                vitro.layout(0, 0, w, h)
            }
            return read(vitro, dc.dp)
        }
    }

    private fun topIn(view: View, ancestor: View): Int {
        val a = IntArray(2)
        val b = IntArray(2)
        view.getLocationInWindow(a)
        ancestor.getLocationInWindow(b)
        return a[1] - b[1]
    }

    private fun elevenRowSectionJson(withUnreportedAtRow5: Boolean): String {
        val cards = ArrayList<String>()
        // Rows 0-1: a 2-row spanning tile on the left, two 1-row tiles stacked on the right.
        cards += """{"type":"tile","entity":"light.hall","grid_options":{"columns":6,"rows":2}}"""
        cards += """{"type":"tile","entity":"light.kitchen","grid_options":{"columns":6,"rows":1}}"""
        cards += """{"type":"tile","entity":"light.kitchen","grid_options":{"columns":6,"rows":1}}"""
        // Rows 2-10: nine full-width rows (optional unreported card at row 5).
        for (r in 2..10) {
            cards += if (withUnreportedAtRow5 && r == 5) {
                UNREPORTED
            } else {
                """{"type":"tile","entity":"light.hall","grid_options":{"columns":12,"rows":1}}"""
            }
        }
        return """{"type":"sections","max_columns":1,"sections":[{"type":"grid","cards":[${cards.joinToString(",")}]}]}"""
    }

    @Test fun fractionalRowGapsKeepRow11ExactAcrossDensitiesAndBorders() {
        for (dc in densities) {
            for (border in listOf(0f, 1f, 4f)) {
                val viewJson = elevenRowSectionJson(withUnreportedAtRow5 = false)
                withView(dc, viewJson, widthCss = 500, borderPxCss = border) { vitro, dp ->
                    val section = ParityViews.all(vitro).filterIsInstance<HaGridLayout>().drop(1).first()
                    val tiles = ParityViews.all(section).filterIsInstance<TileCardView>().toList()
                    assertEquals("12 tiles in 11 rows (${dc.label}, border=$border)", 12, tiles.size)
                    // Row 10 (the 11th row, 12th tile): 10 rows of 56 CSS px + 10 gaps of 8 CSS px = 640 CSS px.
                    val fy = ExactOrigin.ofY(section)
                    val expectedRow10 = ExactOrigin.snap(fy, 640.0 * dp)
                    val actualRow10 = topIn(tiles.last(), section)
                    assertEquals(
                        "row 11 top (${dc.label}, border=$border): 10*(56+8)*dp = ${640.0 * dp}",
                        expectedRow10,
                        actualRow10,
                    )
                }
            }
        }
    }

    @Test fun unreportedCardMidSectionStillAccumulatesFractionalGapsWithoutPerGapDrift() {
        for (dc in densities) {
            for (border in listOf(0f, 1f, 4f)) {
                val viewJson = elevenRowSectionJson(withUnreportedAtRow5 = true)
                withView(dc, viewJson, widthCss = 500, borderPxCss = border) { vitro, dp ->
                    val section = ParityViews.all(vitro).filterIsInstance<HaGridLayout>().drop(1).first()
                    val entities = ParityViews.all(section).filterIsInstance<EntitiesCardView>().single()
                    val tiles = ParityViews.all(section).filterIsInstance<TileCardView>().toList()
                    assertEquals(11, tiles.size)
                    val rowFixed = ExactOrigin.snap(0f, 56.0 * dp)
                    val row2Span = ExactOrigin.snap(0f, 120.0 * dp)
                    val rowGap = 8.0 * dp
                    // Rows 0-1 sized by HaCssGrid whole rows (2-row span vs 2x 1-row tiles), rows 2-4 & 6-9 are rowFixed, row 5 is entities.height.
                    val wholeHeights = HaCssGrid.rows(
                        11,
                        listOf(
                            HaCssGrid.Item(0, 2, row2Span),
                            HaCssGrid.Item(0, 1, rowFixed),
                            HaCssGrid.Item(1, 1, rowFixed),
                            HaCssGrid.Item(2, 1, rowFixed),
                            HaCssGrid.Item(3, 1, rowFixed),
                            HaCssGrid.Item(4, 1, rowFixed),
                            HaCssGrid.Item(5, 1, entities.height),
                            HaCssGrid.Item(6, 1, rowFixed),
                            HaCssGrid.Item(7, 1, rowFixed),
                            HaCssGrid.Item(8, 1, rowFixed),
                            HaCssGrid.Item(9, 1, rowFixed),
                            HaCssGrid.Item(10, 1, rowFixed),
                        ),
                        rowGap,
                    )
                    // Expected row 10 top when gaps are accumulated unrounded: sum(row 0..9 whole heights) + 10 * rowGap.
                    var expectedAt = 0.0
                    for (r in 0 until 10) expectedAt += wholeHeights[r] + rowGap
                    val actualRow10 = topIn(tiles.last(), section)
                    assertEquals(
                        "row 11 top with unreported row 5 (${dc.label}, border=$border)",
                        ExactOrigin.roundHalfUp(expectedAt),
                        actualRow10,
                    )
                }
            }
        }
    }

    @Test fun sidebarColumnAndSectionsViewLayoutAccumulateFractionalRowGaps() {
        val sixSections = (1..6).joinToString(",") {
            """{"type":"grid","cards":[{"type":"tile","entity":"light.hall","grid_options":{"columns":12,"rows":1}}]}"""
        }
        val viewJson = """{"type":"sections","max_columns":2,"sections":[$sixSections],"sidebar":{"sections":[$sixSections]}}"""
        for (dc in densities) {
            withView(dc, viewJson, widthCss = 1000, heightCss = 2400) { vitro, dp ->
                val frame = ParityViews.all(vitro).filterIsInstance<SectionsViewLayout>().single()
                val sidebar = frame.sidebar as SidebarColumn
                val sideSections = (0 until sidebar.childCount).map { sidebar.getChildAt(it) }
                assertEquals(6, sideSections.size)
                // Each section is 56 CSS px tall, 24 CSS px gap between them -> section 5 starts at 5 * (56 + 24) = 400 CSS px.
                val expectedBody = ExactOrigin.roundHalfUp(24.0 * dp)
                assertEquals("bodyTop (${dc.label})", expectedBody, frame.content.top)
                val fy = ExactOrigin.ofY(sidebar)
                val expectedSide5 = ExactOrigin.snap(fy, 400.0 * dp)
                assertEquals("sidebar section 5 top (${dc.label})", expectedSide5, sideSections[5].top)
                // Main grid section 5 starts at the same 400 CSS px below main grid top.
                val mainGrid = frame.content as HaGridLayout
                val mainSections = (0 until mainGrid.childCount).map { mainGrid.getChildAt(it) }
                assertEquals("main section 5 top (${dc.label})", ExactOrigin.snap(ExactOrigin.ofY(mainGrid), 400.0 * dp), mainSections[5].top)
            }
        }
    }

    @Test fun sectionSlicesPredictsFractionalGapsWithoutDrift() {
        val viewJson = elevenRowSectionJson(withUnreportedAtRow5 = false)
        val view = LovelaceParser.parseDashboard(JSONObject("""{"views":[$viewJson]}""")).views.single()
        for (dc in densities) {
            withView(dc, viewJson, widthCss = 500, heightCss = 2400) { vitro, dp ->
                val cardCtx = VitroCardContext(
                    context = vitro.context, haBase = FakeHaServer.BASE, store = store,
                    theme = ThemeResolver.resolve(ThemeCatalog(), dark = true), resources = emptyList(),
                    haConfig = { JSONObject() }, accessToken = { FakeHaServer.TOKEN },
                    callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
                    fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, callWs = { _, _ -> },
                )
                val slices = vitro.sectionSlices(view, cardCtx, { 1 }, 24f)
                val plannedRow10 = slices[0].queueAt.last()
                val frame = ParityViews.all(vitro).filterIsInstance<SectionsViewLayout>().single()
                val section = ParityViews.all(vitro).filterIsInstance<HaGridLayout>().drop(1).first()
                val tiles = ParityViews.all(section).filterIsInstance<TileCardView>().toList()
                // Planned top of row 11 must match live HaGridLayout (no truncation of fixed row heights:
                // at 4/3x both are 885, not 879 planned vs 885 laid out).
                val liveRow10 = topIn(tiles.last(), frame)
                assertEquals("sectionSlices queueAt row 11 (${dc.label})", liveRow10, plannedRow10)
            }
        }
    }

    @Test fun layoutCardAreaGridUsesFractionalRowGapForSpanningAutoRows() {
        val tracks = LayoutCardAreaGrid.parseRowTracks("auto auto", 14f)
        // 2-row spanning item of exact height 160 px with fractional rowGap = 10.6667 (8 * 4/3):
        // Each row gets (160 - 10.6667) / 2 = 74.6667, NOT (160 - 11) / 2 = 74.5.
        val gap = 8.0 * (60.0 / 45.0)
        val rows = LayoutCardAreaGrid.sizeRows(2, tracks, listOf(HaCssGrid.Item(0, 2, 160, 160.0)), gap, 60f / 45f)
        assertEquals(74.6667, rows[0], 0.01)
        assertEquals(74.6667, rows[1], 0.01)
    }

    @Test fun bigMixedSectionsPageInvarianceAt1x15x2x() {
        val titledStack = """{"type":"vertical-stack","title":"Kitchen","grid_options":{"columns":6},"cards":[{"type":"tile","entity":"light.hall"},{"type":"heading","heading":"Sub","heading_style":"subtitle"}]}"""
        val headingStack = """{"type":"vertical-stack","grid_options":{"columns":6},"cards":[{"type":"heading","heading":"H1"},{"type":"heading","heading":"H2"},{"type":"heading","heading":"H3"}]}"""
        val sec0 = """{"type":"grid","cards":[
            {"type":"heading","heading":"Main"},
            {"type":"tile","entity":"light.hall","grid_options":{"columns":6,"rows":2}},
            {"type":"tile","entity":"light.kitchen","grid_options":{"columns":6,"rows":1}},
            {"type":"tile","entity":"light.kitchen","grid_options":{"columns":6,"rows":1}},
            $titledStack,$headingStack,
            $UNREPORTED,
            {"type":"tile","entity":"light.hall","grid_options":{"columns":12,"rows":1}}
        ]}"""
        val sec1 = """{"type":"grid","cards":[{"type":"heading","heading":"Second"},{"type":"tile","entity":"light.hall","grid_options":{"columns":12,"rows":1}}]}"""
        val side0 = """{"type":"grid","cards":[{"type":"heading","heading":"Side A"},{"type":"tile","entity":"light.hall","grid_options":{"columns":12,"rows":1}}]}"""
        val side1 = """{"type":"grid","cards":[{"type":"heading","heading":"Side B"},{"type":"heading","heading":"Side C"}]}"""
        val footer = """{"card":{"type":"heading","heading":"Pinned footer"}}"""
        val dockedView = """{"type":"sections","max_columns":2,"sections":[$sec0,$sec1],"sidebar":{"sections":[$side0,$side1]},"footer":$footer}"""
        val stackedView = """{"type":"sections","max_columns":1,"sections":[$sec0,$sec1],"sidebar":{"sections":[$side0,$side1]},"footer":$footer}"""

        fun snapshot(dc: DensityCase, viewJson: String, widthCss: Int): List<String> = withView(dc, viewJson, widthCss = widthCss, heightCss = 1800) { vitro, _ ->
            val frame = ParityViews.all(vitro).filterIsInstance<SectionsViewLayout>().single()
            val out = ArrayList<String>()
            fun rec(tag: String, v: View) {
                val at = IntArray(2)
                v.getLocationInWindow(at)
                out += "$tag:${at[0]},${at[1]},${v.width},${v.height},${v.translationY.toInt()}"
            }
            rec("frame", frame)
            rec("content", frame.content)
            frame.sidebar?.let { rec("sidebar", it) }
            frame.footer?.let { rec("footer", it) }
            ParityViews.all(frame).forEachIndexed { idx, v ->
                if (v is HaGridLayout || v is HeadingCardView || v is TileCardView || v is EntitiesCardView) {
                    rec("${v.javaClass.simpleName}#$idx", v)
                }
            }
            out
        }

        val checkDensities = listOf(
            DensityCase("1x", 160, 1f),
            DensityCase("1.5x", 240, 1.5f),
            DensityCase("2x", 320, 2f),
        )
        // Exact pre-change (origin/main d0c1eb7116) positions captured before switching rowGap to Float:
        // every view on a big mixed page (spans, titled & untitled stacks, headings, unreported card,
        // docked & stacked sidebar columns, pinned footer) must stay 0 px changed at 1x, 1.5x, and 2x.
        val expected = mapOf(
            "DOCKED 1x" to "[frame:0,64,1000,1800,0, content:32,88,452,651,0, sidebar:516,88,452,173,0, footer:32,1798,936,42,-24, HaGridLayout#1:32,88,452,651,0, HaGridLayout#2:32,88,452,537,0, HeadingCardView#4:32,88,452,26,0, TileCardView#8:32,122,222,120,0, TileCardView#17:262,122,222,56,0, TileCardView#26:262,186,222,56,0, TileCardView#40:32,318,222,56,0, HeadingCardView#50:32,382,222,24,0, HeadingCardView#57:262,250,222,26,0, HeadingCardView#62:262,283,222,26,0, HeadingCardView#67:262,317,222,26,0, EntitiesCardView#71:32,414,452,147,0, TileCardView#83:32,569,452,56,0, HaGridLayout#92:32,649,452,90,0, HeadingCardView#94:32,649,452,26,0, TileCardView#98:32,683,452,56,0, HaGridLayout#108:516,88,452,90,0, HeadingCardView#110:516,88,452,26,0, TileCardView#114:516,122,452,56,0, HaGridLayout#123:516,202,452,59,0, HeadingCardView#125:516,202,452,26,0, HeadingCardView#130:516,235,452,26,0, HeadingCardView#136:200,1806,600,26,0]",
            "STACKED 1x" to "[frame:0,56,500,1800,0, content:8,80,484,651,0, sidebar:8,755,484,173,0, footer:8,1790,484,42,-24, HaGridLayout#1:8,80,484,651,0, HaGridLayout#2:8,80,484,537,0, HeadingCardView#4:8,80,484,26,0, TileCardView#8:8,114,238,120,0, TileCardView#17:254,114,238,56,0, TileCardView#26:254,178,238,56,0, TileCardView#40:8,310,238,56,0, HeadingCardView#50:8,374,238,24,0, HeadingCardView#57:254,242,238,26,0, HeadingCardView#62:254,275,238,26,0, HeadingCardView#67:254,309,238,26,0, EntitiesCardView#71:8,406,484,147,0, TileCardView#83:8,561,484,56,0, HaGridLayout#92:8,641,484,90,0, HeadingCardView#94:8,641,484,26,0, TileCardView#98:8,675,484,56,0, HaGridLayout#108:8,755,484,90,0, HeadingCardView#110:8,755,484,26,0, TileCardView#114:8,789,484,56,0, HaGridLayout#123:8,869,484,59,0, HeadingCardView#125:8,869,484,26,0, HeadingCardView#130:8,902,484,26,0, HeadingCardView#136:8,1798,484,26,0]",
            "DOCKED 1.5x" to "[frame:0,96,1500,2700,0, content:48,132,678,974,0, sidebar:774,132,678,259,0, footer:48,2698,1404,62,-36, HaGridLayout#1:48,132,678,974,0, HaGridLayout#2:48,132,678,804,0, HeadingCardView#4:48,132,678,38,0, TileCardView#8:48,182,333,180,0, TileCardView#17:393,182,333,84,0, TileCardView#26:393,278,333,84,0, TileCardView#40:48,478,333,83,0, HeadingCardView#50:48,573,333,36,0, HeadingCardView#57:393,374,333,38,0, HeadingCardView#62:393,425,333,38,0, HeadingCardView#67:393,475,333,38,0, EntitiesCardView#71:48,621,678,219,0, TileCardView#83:48,852,678,84,0, HaGridLayout#92:48,972,678,134,0, HeadingCardView#94:48,972,678,38,0, TileCardView#98:48,1022,678,84,0, HaGridLayout#108:774,132,678,134,0, HeadingCardView#110:774,132,678,38,0, TileCardView#114:774,182,678,84,0, HaGridLayout#123:774,302,678,89,0, HeadingCardView#125:774,302,678,39,0, HeadingCardView#130:774,353,678,38,0, HeadingCardView#136:300,2710,900,38,0]",
            "STACKED 1.5x" to "[frame:0,84,750,2700,0, content:12,120,726,974,0, sidebar:12,1130,726,259,0, footer:12,2686,726,62,-36, HaGridLayout#1:12,120,726,974,0, HaGridLayout#2:12,120,726,804,0, HeadingCardView#4:12,120,726,38,0, TileCardView#8:12,170,357,180,0, TileCardView#17:381,170,357,84,0, TileCardView#26:381,266,357,84,0, TileCardView#40:12,466,357,83,0, HeadingCardView#50:12,561,357,36,0, HeadingCardView#57:381,362,357,38,0, HeadingCardView#62:381,413,357,38,0, HeadingCardView#67:381,463,357,38,0, EntitiesCardView#71:12,609,726,219,0, TileCardView#83:12,840,726,84,0, HaGridLayout#92:12,960,726,134,0, HeadingCardView#94:12,960,726,38,0, TileCardView#98:12,1010,726,84,0, HaGridLayout#108:12,1130,726,134,0, HeadingCardView#110:12,1130,726,38,0, TileCardView#114:12,1180,726,84,0, HaGridLayout#123:12,1300,726,89,0, HeadingCardView#125:12,1300,726,39,0, HeadingCardView#130:12,1351,726,38,0, HeadingCardView#136:12,2698,726,38,0]",
            "DOCKED 2x" to "[frame:0,128,2000,3600,0, content:64,176,904,1302,0, sidebar:1032,176,904,346,0, footer:64,3597,1872,83,-48, HaGridLayout#1:64,176,904,1302,0, HaGridLayout#2:64,176,904,1075,0, HeadingCardView#4:64,176,904,51,0, TileCardView#8:64,243,444,240,0, TileCardView#17:524,243,444,112,0, TileCardView#26:524,371,444,112,0, TileCardView#40:64,637,444,112,0, HeadingCardView#50:64,765,444,48,0, HeadingCardView#57:524,499,444,51,0, HeadingCardView#62:524,566,444,51,0, HeadingCardView#67:524,634,444,51,0, EntitiesCardView#71:64,829,904,294,0, TileCardView#83:64,1139,904,112,0, HaGridLayout#92:64,1299,904,179,0, HeadingCardView#94:64,1299,904,51,0, TileCardView#98:64,1366,904,112,0, HaGridLayout#108:1032,176,904,179,0, HeadingCardView#110:1032,176,904,51,0, TileCardView#114:1032,243,904,112,0, HaGridLayout#123:1032,403,904,119,0, HeadingCardView#125:1032,403,904,51,0, HeadingCardView#130:1032,470,904,52,0, HeadingCardView#136:400,3613,1200,51,0]",
            "STACKED 2x" to "[frame:0,112,1000,3600,0, content:16,160,968,1302,0, sidebar:16,1510,968,346,0, footer:16,3581,968,83,-48, HaGridLayout#1:16,160,968,1302,0, HaGridLayout#2:16,160,968,1075,0, HeadingCardView#4:16,160,968,51,0, TileCardView#8:16,227,476,240,0, TileCardView#17:508,227,476,112,0, TileCardView#26:508,355,476,112,0, TileCardView#40:16,621,476,112,0, HeadingCardView#50:16,749,476,48,0, HeadingCardView#57:508,483,476,51,0, HeadingCardView#62:508,550,476,51,0, HeadingCardView#67:508,618,476,51,0, EntitiesCardView#71:16,813,968,294,0, TileCardView#83:16,1123,968,112,0, HaGridLayout#92:16,1283,968,179,0, HeadingCardView#94:16,1283,968,51,0, TileCardView#98:16,1350,968,112,0, HaGridLayout#108:16,1510,968,179,0, HeadingCardView#110:16,1510,968,51,0, TileCardView#114:16,1577,968,112,0, HaGridLayout#123:16,1737,968,119,0, HeadingCardView#125:16,1737,968,51,0, HeadingCardView#130:16,1804,968,52,0, HeadingCardView#136:16,3597,968,51,0]",
        )
        for (dc in checkDensities) {
            assertEquals("DOCKED ${dc.label}", expected["DOCKED ${dc.label}"], snapshot(dc, dockedView, 1000).toString())
            assertEquals("STACKED ${dc.label}", expected["STACKED ${dc.label}"], snapshot(dc, stackedView, 500).toString())
        }

        // All-exact big mixed page (no unreported card): docked stays 0 px changed at 1x/1.5x/2x,
        // and stacked carries the main section's exact fraction into the sidebar as Gecko does.
        val exactSec0 = """{"type":"grid","cards":[
            {"type":"heading","heading":"Main"},
            {"type":"tile","entity":"light.hall","grid_options":{"columns":6,"rows":2}},
            {"type":"tile","entity":"light.kitchen","grid_options":{"columns":6,"rows":1}},
            {"type":"tile","entity":"light.kitchen","grid_options":{"columns":6,"rows":1}},
            $titledStack,$headingStack,
            {"type":"tile","entity":"light.hall","grid_options":{"columns":12,"rows":1}}
        ]}"""
        val exactDocked = """{"type":"sections","max_columns":2,"sections":[$exactSec0,$sec1],"sidebar":{"sections":[$side0,$side1]},"footer":$footer}"""
        val exactStacked = """{"type":"sections","max_columns":1,"sections":[$exactSec0,$sec1],"sidebar":{"sections":[$side0,$side1]},"footer":$footer}"""
        for (dc in checkDensities) {
            val dp = dc.dp
            withView(dc, exactDocked, widthCss = 1000, heightCss = 1800) { vitro, _ ->
                val frame = ParityViews.all(vitro).filterIsInstance<SectionsViewLayout>().single()
                assertEquals("exact docked bodyTop (${dc.label})", (24 * dp).toInt(), frame.content.top)
                assertEquals("exact docked sideTop (${dc.label})", (24 * dp).toInt(), frame.sidebar!!.top)
                assertEquals("exact docked originFractionY (${dc.label})", 0f, ExactOrigin.ofY(frame.content), 0f)
                assertEquals("exact docked side originFractionY (${dc.label})", 0f, ExactOrigin.ofY(frame.sidebar!!), 0f)
            }
            withView(dc, exactStacked, widthCss = 500, heightCss = 1800) { vitro, _ ->
                val frame = ParityViews.all(vitro).filterIsInstance<SectionsViewLayout>().single()
                val mainExact = ExactHeight.of(frame.content, frame.content.measuredHeight)
                assertTrue("all-exact main grid reports exact height (${dc.label})", !mainExact.isNaN())
                val sideExactTop = 24.0 * dp + mainExact + 24.0 * dp
                assertEquals("exact stacked sideTop (${dc.label})", ExactOrigin.roundHalfUp(sideExactTop), frame.sidebar!!.top)
                assertEquals("exact stacked side fraction (${dc.label})", ExactOrigin.fraction(sideExactTop), ExactOrigin.ofY(frame.sidebar!!), 1e-4f)
            }
        }
    }

    @Test fun stackedSidebarUnderMainHeadingMatchesGecko107At1x() {
        // Verified in Firefox 1x: main heading 25.6 px (24..49.6) + 24 px gap -> stacked sidebar at 73.6,
        // sidebar heading 25.6 px (73.6..99.2) + 8 px gap -> tile top 107.2 -> 107 px (main rounded content
        // height to 26 and put the tile at 108; keeping 107 is an intentional parity fix).
        val viewJson = """{"type":"sections","max_columns":1,
            "sections":[{"type":"grid","cards":[{"type":"heading","heading":"Main"}]}],
            "sidebar":{"sections":[{"type":"grid","cards":[{"type":"heading","heading":"Side"},{"type":"tile","entity":"light.hall","grid_options":{"columns":12,"rows":1}}]}]}}"""
        withView(DensityCase("1x", 160, 1f), viewJson, widthCss = 500, heightCss = 600) { vitro, _ ->
            val frame = ParityViews.all(vitro).filterIsInstance<SectionsViewLayout>().single()
            val tile = ParityViews.all(frame.sidebar!!).filterIsInstance<TileCardView>().single()
            assertEquals("Gecko 1x stacked sidebar tile top", 107, topIn(tile, frame))
        }
    }

    @Test fun sidebarCardExpandingInSameFrameAsMainHeadingAppearsStillMeasuresExpandedHeight() {
        // #4767 review #1: when a 25.6 px main heading appears at 1x while a sidebar card's legend expands
        // in the same frame, setFractionY must use remeasureY (not relayoutY/fractionOnly) so HaGridLayout
        // still measures the pending layout request on the non-reader card.
        RuntimeEnvironment.setQualifiers("w500dp-h900dp-mdpi")
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val heading = object : View(activity), ExactHeight {
                override val exactHeightPx = 25.6f
                override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), 26)
            }.apply { visibility = View.GONE }
            val mainSection = HaGridLayout(activity, 12, 8f, 8f, stretch = true).apply {
                addView(heading, HaGridLayout.LayoutParams(12))
            }
            val mainGrid = HaGridLayout(activity, 1, 8f, 24f, stretch = false).apply {
                addView(mainSection, HaGridLayout.LayoutParams(1))
            }
            var cardH = 100
            val graph = object : View(activity) {
                override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), cardH)
            }
            val sideSection = HaGridLayout(activity, 12, 8f, 8f, stretch = true).apply {
                addView(graph, HaGridLayout.LayoutParams(12))
            }
            val sidebar = SidebarColumn(activity, 24f).apply {
                addView(sideSection, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            val layout = SectionsViewLayout(activity, 8f, 24f, 500f, mainGrid, null, sidebar).apply {
                singleColumn = true
                columnCount = 1
            }
            fun pass() {
                layout.measure(MeasureSpec.makeMeasureSpec(500, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                layout.layout(0, 0, 500, layout.measuredHeight)
            }
            pass()
            assertEquals(100, graph.height)

            // Same frame: main heading appears (changes sidebar originFractionY 0 -> -0.4) AND sidebar card expands 100 -> 180.
            heading.visibility = View.VISIBLE
            cardH = 180
            graph.requestLayout()
            pass()
            assertEquals("expanded sidebar card must not keep collapsed height", 180, graph.height)
        }
    }

    @Test fun dockedSectionsLayoutKeepsExactBottomBeforeFooterAt420DpiGecko() {
        // #4767 review #5: at 60/23x, bodyTop is 62.6087 (63, fraction -0.3913). A docked content grid
        // with exact height 980.4 measures 980 from -0.3913; adding its rounded measuredHeight before the
        // bottom 62.6087 gap put the footer at 1105 instead of 1106 (round(62.6087 + 980.4 + 62.6087)).
        val dp = 60f / 23f
        RuntimeEnvironment.setQualifiers("w1000dp-h1600dp-420dpi")
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            activity.resources.displayMetrics.density = dp
            val rowGap = 24f * dp
            val block = object : View(activity), ExactHeight {
                override val exactHeightPx = 980.4f
                override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), 980)
            }
            val mainGrid = HaGridLayout(activity, 1, 32f * dp, rowGap, stretch = false).apply {
                addView(block, HaGridLayout.LayoutParams(1))
            }
            val sideBlock = object : View(activity), ExactHeight {
                override val exactHeightPx = 400.4f
                override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), 400)
            }
            val sidebar = SidebarColumn(activity, rowGap).apply {
                addView(sideBlock, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            val footerCard = object : View(activity) {
                override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), 80)
            }
            val footer = ViewFooterLayout(activity, footerCard, maxWidthPx = 600, padV = 0, fitHeightPx = 80, viewportHeightPx = { 4000 })
            val layout = SectionsViewLayout(activity, 32f * dp, rowGap, 500f * dp, mainGrid, null, sidebar, footer = footer).apply {
                singleColumn = false
                columnCount = 2
            }
            val w = ExactOrigin.roundHalfUp(1000.0 * dp)
            layout.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            layout.layout(0, 0, w, layout.measuredHeight)
            val expectedFooterTop = ExactOrigin.roundHalfUp(rowGap.toDouble() + 980.4 + rowGap.toDouble())
            assertEquals(1106, expectedFooterTop)
            assertEquals("docked bottom keeps exact fraction before footer", expectedFooterTop, footer.top)
        }
    }

    private companion object {
        const val UNREPORTED = """{"type":"entities","entities":["light.hall"],"footer":{"type":"buttons","entities":["light.hall"]}}"""
    }
}

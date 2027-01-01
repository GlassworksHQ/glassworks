/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.cards.CssMinContent
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.LayoutCardAreaGrid
import dev.glassworks.engine.vitro.cards.LayoutCardAreaGrid.Companion.parseAreas
import dev.glassworks.engine.vitro.cards.LayoutCardView
import dev.glassworks.engine.vitro.cards.LayoutCardView.GridItem
import dev.glassworks.engine.vitro.cards.LayoutCardView.Track
import dev.glassworks.engine.vitro.cards.LightCardView
import dev.glassworks.engine.vitro.cards.ThermostatCardView
import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.GridPlaces
import dev.glassworks.engine.vitro.model.GridPlaces.Cells
import dev.glassworks.engine.vitro.model.GridPlaces.Line
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.HaCssGrid
import dev.glassworks.engine.vitro.ui.HorizontalStackRow
import dev.glassworks.engine.vitro.ui.HostViewport
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.math.roundToInt

/**
 * Native `custom:grid-layout` with `grid-template-areas`, `grid-template-rows`, `view_layout.grid-area`,
 * `mediaquery` area switching, and `auto` column tracks (#4202). Every geometry expectation is checked against
 * Chromium on the same CSS Grid rules.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class LayoutCardAreaGridTest {
    private fun ctx(store: EntityStore = EntityStore()): VitroCardContext = VitroCardContext(
        context = RuntimeEnvironment.getApplication(),
        haBase = FakeHaServer.BASE,
        store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> },
        navigate = {},
        openMoreInfo = {},
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} },
    )

    private class StubBox(
        context: android.content.Context,
        private val naturalH: Int,
        private val minW: Int = 0,
        private val maxW: Int = minW,
    ) : View(context), CssMinContent, ExactHeight {
        override val exactHeightPx: Float get() = naturalH.toFloat()
        override fun minContentWidthPx(): Int = minW
        override fun maxContentWidthPx(): Int = maxW
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else naturalH
            setMeasuredDimension(w, h)
        }
    }

    private fun area(text: String) = GridPlaces.of(JSONObject().put("grid-area", text))

    private fun layOut(v: View, widthPx: Int) {
        v.measure(MeasureSpec.makeMeasureSpec(widthPx, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }

    private fun relRect(child: View, root: View): IntArray {
        var x = 0
        var y = 0
        var cur: View? = child
        while (cur != null && cur !== root) {
            x += cur.left
            y += cur.top
            cur = cur.parent as? View
        }
        return intArrayOf(x, y, child.width, child.height)
    }

    @Test fun parseAreasRejectsInvalidAndNormalizesDotsAndUnicode() {
        val valid = parseAreas("\"sidebar vardagsrum .\"\n\"sidebar övrigt ...\"")
        assertEquals(listOf(listOf("sidebar", "vardagsrum", "."), listOf("sidebar", "övrigt", ".")), valid)
        assertNull(parseAreas("none"))
        assertNull(parseAreas(""))
        assertNull("uneven rows", parseAreas("\"a b\" \"c\""))
        assertNull("non-rectangular L-shape", parseAreas("\"a a\" \"a b\""))
        assertNull("diagonal non-rectangular", parseAreas("\"a b\" \"b a\""))
        assertNull("unquoted junk", parseAreas("a b"))
    }

    @Test fun multiRowSpanAndUnnamedDotCellsAndAutoPlacement() {
        val c = ctx()
        val boxes = LinkedHashMap<String, StubBox>()
        val cfg = LovelaceParser.parseCard(
            JSONObject(
                """{
                    "type": "custom:layout-card",
                    "layout_type": "custom:grid-layout",
                    "layout": {
                        "margin": 0,
                        "padding": 0,
                        "grid-template-columns": "100px 200px",
                        "grid-gap": "10px",
                        "grid-template-areas": "\"side top\"\n\"side .\""
                    },
                    "cards": [
                        {"type": "tile", "entity": "light.side", "view_layout": {"grid-area": "side"}},
                        {"type": "tile", "entity": "light.top", "view_layout": {"grid-area": "top"}},
                        {"type": "tile", "entity": "light.auto"}
                    ]
                }""",
            ),
        )
        val heights = mapOf("light.side" to 120, "light.top" to 40, "light.auto" to 30)
        val view = LayoutCardView(c, cfg, { card ->
            StubBox(c.context, heights[card.entity]!!).also { boxes[card.entity!!] = it }
        }, widthDp = 310)
        layOut(view, 310)

        // Default card margin: top=4, right=4, bottom=8, left=4 (vertical=12, horizontal=8).
        // Row 0 = 40+12 = 52; Row 1 = 30+12 = 42; side needs 120+12 = 132 over 2 rows + 10 gap = 104 -> lack 28 -> +14 each!
        // Row 0 = 66, Row 1 = 56, total = 66 + 10 + 56 = 132.
        assertEquals(132, view.measuredHeight)
        // side: col 0 [0..100], rows 0..1 [0..132] -> box x=4, y=4, w=92, h=120.
        assertArrayEquals(intArrayOf(4, 4, 92, 120), relRect(boxes["light.side"]!!, view))
        // top: col 1 [110..310], row 0 [0..66] -> stretches to 66-12 = 54!
        assertArrayEquals(intArrayOf(114, 4, 192, 54), relRect(boxes["light.top"]!!, view))
        // auto-placed card fills the `.` cell at col 1, row 1 [76..132] -> stretches to 56-12 = 44!
        assertArrayEquals(intArrayOf(114, 80, 192, 44), relRect(boxes["light.auto"]!!, view))
    }

    @Test fun hugeCoordinatesMeasureAtGeckosLastTrackOnBothAxes() {
        val raw = "2147483647 / 2147483647"
        // Fail before measuring if unbounded input could reach the allocator.
        assertEquals(GridPlaces.Place(rowStart = Line.At(10000), columnStart = Line.At(10000)), area(raw))
        val metrics = RuntimeEnvironment.getApplication().resources.displayMetrics
        val original = metrics.density
        try {
            for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
                metrics.density = dp
                val c = ctx()
                val grid = LayoutCardAreaGrid(c, "1fr", "", "", 0f, 1f, 16f, FloatArray(4)) { true }
                val box = StubBox(c.context, 30, minW = 40)
                grid.addEntry(box, area(raw))
                layOut(grid, 480)
                assertArrayEquals(intArrayOf(440, (9998 * dp.toDouble()).roundToInt(), 40, 30), relRect(box, grid))
                assertEquals(box.bottom, grid.height)
            }
        } finally {
            metrics.density = original
        }
    }

    @Test fun oversizedEndsSpansAndNegativeLinesAreClampedBeforePlacement() {
        val far = area("9998 / 9999 / span 2147483647 / 99999999999999999999")
        val before = area("-2147483648 / -99999999999999999999 / 1 / 1")
        assertEquals(GridPlaces.Place(Line.At(9998), Line.Span(10000), Line.At(9999), Line.At(10000)), far)
        assertEquals(GridPlaces.Place(Line.At(-10000), Line.At(1), Line.At(-10000), Line.At(1)), before)
        assertEquals(Cells(9997, 9998, 9999, 9999), GridPlaces.place(null, 2, 2, listOf(far)).cells.single())
        val shifted = GridPlaces.place(null, 2, 2, listOf(before, area("2 / 1 / 3 / -1")))
        assertEquals(Cells(0, 0, 9997, 9997), shifted.cells[0])
        assertEquals(Cells(9998, 9997, 9999, 9999), shifted.cells[1])
    }

    @Test fun aFullGridClampsAutoItemsAndReversedLinesStillSpanToTheEdge() {
        val placed = GridPlaces.place(null, 1, 0, listOf(area("10001 / 2 / 1 / 1"), GridPlaces.Place(), GridPlaces.Place(columnStart = Line.At(1))))
        assertEquals(Cells(0, 0, 9999, 1), placed.cells.first())
        assertEquals(9999, placed.rows)
        assertEquals(listOf(Cells(9998, 0, 9999, 1), Cells(9998, 0, 9999, 1)), placed.cells.drop(1))
    }

    @Test fun unknownGridAreaCreatesImplicitTrackMatchingChromium() {
        // Matches Chromium probe u1/u3: explicit 2 cols x 2 rows -> unknown `gap` goes to row 3, col 3 (0-indexed).
        val areas = parseAreas("\"a b\"\n\"c d\"")
        val placement = GridPlaces.place(areas, 2, 2, listOf(area("a"), area("gap")))
        assertEquals(4, placement.rows)
        assertEquals(4, placement.columns)
        assertEquals(Cells(0, 0, 1, 1), placement.cells[0])
        assertEquals(Cells(3, 3, 4, 4), placement.cells[1])
    }

    @Test fun twoCardsInSameAreaOverlapAndStretchToTallest() {
        val c = ctx()
        val boxes = ArrayList<StubBox>()
        val cfg = LovelaceParser.parseCard(
            JSONObject(
                """{
                    "type": "custom:layout-card",
                    "layout_type": "custom:grid-layout",
                    "layout": {
                        "margin": 0,
                        "padding": 0,
                        "grid-template-columns": "200px",
                        "grid-template-areas": "\"main\""
                    },
                    "cards": [
                        {"type": "tile", "entity": "light.short", "view_layout": {"grid-area": "main"}},
                        {"type": "tile", "entity": "light.tall", "view_layout": {"grid-area": "main"}}
                    ]
                }""",
            ),
        )
        val view = LayoutCardView(c, cfg, { card ->
            StubBox(c.context, if (card.entity == "light.short") 40 else 90).also { boxes += it }
        }, widthDp = 200)
        layOut(view, 200)

        assertEquals(102, view.measuredHeight) // 90 + 12 margin
        assertArrayEquals(intArrayOf(4, 4, 192, 90), relRect(boxes[0], view))
        assertArrayEquals(intArrayOf(4, 4, 192, 90), relRect(boxes[1], view))
    }

    @Test fun numericGridAreaAndFixedRowTracksMatchChromium() {
        // Chromium g1: 0, fit-content(100%), 0fr, 40px rows with 10px gap.
        val c = ctx()
        val boxes = ArrayList<StubBox>()
        val cfg = LovelaceParser.parseCard(
            JSONObject(
                """{
                    "type": "custom:layout-card",
                    "layout_type": "custom:grid-layout",
                    "layout": {
                        "margin": 0,
                        "padding": 0,
                        "grid-template-columns": "1fr 1fr",
                        "grid-template-rows": "0 fit-content(100%) 0fr 40px",
                        "grid-gap": "10px"
                    },
                    "cards": [
                        {"type": "tile", "entity": "light.a", "view_layout": {"grid-area": "2 / 1 / 3 / -1"}},
                        {"type": "tile", "entity": "light.b", "view_layout": {"grid-area": "3 / 2"}},
                        {"type": "tile", "entity": "light.c", "view_layout": {"grid-area": "4 / 1"}}
                    ]
                }""",
            ),
        )
        val view = LayoutCardView(c, cfg, { card ->
            val h = when (card.entity) { "light.a" -> 38; "light.b" -> 28; else -> 20 }
            StubBox(c.context, h).also { boxes += it }
        }, widthDp = 410)
        layOut(view, 410)

        // Row 0 = 0, gap 10 -> Row 1 y=10, h=38+12=50 -> Row 2 y=70, h=28+12=40 -> Row 3 y=120, h=40 (fixed!). Total = 160.
        assertEquals(160, view.measuredHeight)
        assertEquals(160.0, ExactHeight.of(view, view.measuredHeight), 0.01)
        assertArrayEquals(intArrayOf(4, 14, 402, 38), relRect(boxes[0], view))
        assertArrayEquals(intArrayOf(214, 74, 192, 28), relRect(boxes[1], view))
        assertArrayEquals(intArrayOf(4, 124, 192, 28), relRect(boxes[2], view)) // stretched to 40 - 12 = 28
    }

    /** Fixed and `auto` rows mixed, with spanning cards: Chromium 155 and Firefox 159's rows, with an 8 px gap. */
    @Test fun autoRowsBesideFixedOnesGrowAsBrowsersGrowThem() {
        fun rows(tracks: String, vararg items: Triple<Int, Int, Int>) = LayoutCardAreaGrid.parseRowTracks(tracks, 14f).let { t ->
            LayoutCardAreaGrid.sizeRows(t.size, t, items.map { (row, span, h) -> HaCssGrid.Item(row, span, h) }, 8.0, 1f)
        }
        // A taller card grows the row nothing filled yet, not the two a shorter card beside it did.
        assertArrayEquals(doubleArrayOf(40.0, 56.0, 56.0, 56.0), rows("40px auto auto auto", Triple(0, 1, 30), Triple(1, 2, 120), Triple(1, 3, 184)), 0.01)
        // A row one card sized keeps its height while another can grow.
        assertArrayEquals(doubleArrayOf(48.0, 119.0, 19.0), rows("auto 119px auto", Triple(0, 3, 202), Triple(0, 1, 48), Triple(0, 3, 57)), 0.01)
        assertArrayEquals(doubleArrayOf(40.0, 145.0, 88.0), rows("40px auto auto", Triple(2, 1, 88), Triple(1, 2, 241), Triple(0, 1, 227)), 0.01)
        assertArrayEquals(doubleArrayOf(0.0, 102.0, 163.0), rows("auto 102px auto", Triple(0, 3, 281), Triple(0, 2, 25), Triple(1, 1, 127)), 0.01)
        // Two cards of one span count together: the taller share, not their sum.
        assertArrayEquals(doubleArrayOf(102.0, 141.0, 135.5), rows("102px auto auto", Triple(0, 3, 190), Triple(0, 2, 251), Triple(1, 2, 279)), 0.51)
    }

    private fun aShortCardKeepsItsHeightBesideATallerOne() {
        val c = ctx()
        val d = c.context.resources.displayMetrics.density
        val boxes = LinkedHashMap<String, StubBox>()
        val cfg = LovelaceParser.parseCard(
            JSONObject(
                """{"type": "custom:layout-card", "layout_type": "custom:grid-layout",
                    "layout": {"margin": 0, "padding": 0, "grid-template-columns": "1fr 1fr", "grid-gap": "8px",
                        "grid-template-rows": "40px auto auto auto", "grid-template-areas": "\"head head\"\n\"short tall\"\n\"short tall\"\n\". tall\""},
                    "cards": [{"type": "tile", "entity": "light.head", "view_layout": {"grid-area": "head"}},
                        {"type": "tile", "entity": "light.short", "view_layout": {"grid-area": "short"}},
                        {"type": "tile", "entity": "light.tall", "view_layout": {"grid-area": "tall"}}]}""",
            ),
        )
        val view = LayoutCardView(c, cfg, { card ->
            // Each with its card margin, 4 px above and 8 below: 120 and 184.
            val h = when (card.entity) { "light.short" -> 108; "light.tall" -> 172; else -> 20 }
            StubBox(c.context, (h * d).roundToInt()).also { boxes[card.entity!!] = it }
        }, widthDp = 410)
        layOut(view, (410 * d).roundToInt())
        fun near(what: String, css: Int, px: Int) = assertTrue("$what at $d: $px px for $css CSS px", kotlin.math.abs(px - css * d) <= 1.01f)
        near("the header", 28, boxes.getValue("light.head").height)
        near("the short card", 108, boxes.getValue("light.short").height)
        near("the tall card", 172, boxes.getValue("light.tall").height)
        near("the grid", 232, view.measuredHeight)
    }

    @Test fun aShortCardBesideATallerOneUnderAFixedRow() = aShortCardKeepsItsHeightBesideATallerOne()

    @Test @Config(qualifiers = "213dpi") fun aShortCardBesideATallerOneUnderAFixedRowAt1_33() = aShortCardKeepsItsHeightBesideATallerOne()

    @Test @Config(qualifiers = "hdpi") fun aShortCardBesideATallerOneUnderAFixedRowAt1_5() = aShortCardKeepsItsHeightBesideATallerOne()

    @Test @Config(qualifiers = "xhdpi") fun aShortCardBesideATallerOneUnderAFixedRowAt2() = aShortCardKeepsItsHeightBesideATallerOne()

    @Test @Config(qualifiers = "420dpi") fun aShortCardBesideATallerOneUnderAFixedRowAt2_625() = aShortCardKeepsItsHeightBesideATallerOne()

    @Test fun mediaQuerySwitchesAreasWithoutRebuildingCards() {
        val c = ctx()
        val built = LinkedHashMap<String, StubBox>()
        val cfg = LovelaceParser.parseCard(
            JSONObject(
                """{
                    "type": "custom:layout-card",
                    "layout_type": "custom:grid-layout",
                    "layout": {
                        "margin": 0,
                        "padding": 0,
                        "grid-template-columns": "1fr 1fr",
                        "grid-template-areas": "\"a b\"",
                        "mediaquery": {
                            "(max-width: 600px)": {
                                "grid-template-columns": "1fr",
                                "grid-template-areas": "\"b\"\n\"a\""
                            }
                        }
                    },
                    "cards": [
                        {"type": "tile", "entity": "light.a", "view_layout": {"grid-area": "a"}},
                        {"type": "tile", "entity": "light.b", "view_layout": {"grid-area": "b"}}
                    ]
                }""",
            ),
        )
        val page = HostViewport(c.context.resources).also { c.session.viewport = it }
        page.resized(900, 600)
        val view = LayoutCardView(c, cfg, { card ->
            StubBox(c.context, 40).also { built[card.entity!!] = it }
        })
        page.roots += view
        layOut(view, 900)
        val aFirst = built["light.a"]!!
        val bFirst = built["light.b"]!!
        // Wide: a on left, b on right.
        assertTrue(relRect(aFirst, view)[0] < relRect(bFirst, view)[0])
        assertEquals(relRect(aFirst, view)[1], relRect(bFirst, view)[1])

        // Narrow (<= 600): b on top, a below; same View instances!
        page.resized(500, 600)
        layOut(view, 500)
        assertSame(aFirst, built["light.a"])
        assertSame(bFirst, built["light.b"])
        assertTrue("b moves above a", relRect(bFirst, view)[1] < relRect(aFirst, view)[1])
        assertEquals(492, relRect(aFirst, view)[2])
    }

    @Test fun autoTrackSizingMatchesChromiumRules() {
        val auto = Track(0f, 0f, autoMin = true, autoMax = true)
        // d67 v3: two auto entities (356, 162) in 760 -> stretched equally +121 each -> 477, 283.
        assertArrayEquals(
            floatArrayOf(477f, 283f),
            LayoutCardView.trackSizes(listOf(auto, auto), 0f, 760f, listOf(GridItem(0, 1, 356f), GridItem(1, 1, 162f))),
            0.01f,
        )
        // d67 v2: three auto thermostats (346 each) in 760 -> overflow 346, 346, 346.
        assertArrayEquals(
            floatArrayOf(346f, 346f, 346f),
            LayoutCardView.trackSizes(listOf(auto, auto, auto), 0f, 760f, listOf(GridItem(0, 1, 346f), GridItem(1, 1, 346f), GridItem(2, 1, 346f))),
            0.01f,
        )
        // d67 v0: hstack (min=284, max=484), blue (213), basement (356) in 760 -> sum(min)=853 > 760 -> stays at min!
        assertArrayEquals(
            floatArrayOf(284f, 213f, 356f),
            LayoutCardView.trackSizes(
                listOf(auto, auto, auto), 0f, 760f,
                listOf(GridItem(0, 1, 284f, maxContentDp = 484f), GridItem(1, 1, 213f), GridItem(2, 1, 356f)),
            ),
            0.01f,
        )
        // Chromium g3: spanned `up` (360) over cols 1..2 in 600 -> 146.67, 216.67, 236.67.
        assertArrayEquals(
            floatArrayOf(146.67f, 216.67f, 236.67f),
            LayoutCardView.trackSizes(
                listOf(auto, auto, auto), 0f, 600f,
                listOf(GridItem(0, 1, 100f), GridItem(1, 2, 360f), GridItem(0, 1, 80f), GridItem(1, 1, 100f), GridItem(2, 1, 120f)),
            ),
            0.05f,
        )
        // Chromium g4: `1fr 1fr` + implicit `auto` col2 (100) in 600 -> 250, 250, 100 (auto does NOT stretch when fr exists).
        val fr = Track(1f, 0f, autoMin = true)
        assertArrayEquals(
            floatArrayOf(250f, 250f, 100f),
            LayoutCardView.trackSizes(listOf(fr, fr, auto), 0f, 600f, listOf(GridItem(0, 1, 50f), GridItem(1, 1, 50f), GridItem(2, 1, 100f))),
            0.01f,
        )
    }

    @Test fun intrinsicWidthsOfThermostatLightHorizontalStackAndEntities() {
        val store = EntityStore()
        store.putLocal(EntityState("climate.a", "heat", mapOf("friendly_name" to "Living", "current_temperature" to 21, "temperature" to 22, "hvac_modes" to listOf("off", "heat"))))
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Ceiling", "brightness" to 200, "supported_color_modes" to listOf("brightness"))))
        store.putLocal(EntityState("light.b", "off", mapOf("friendly_name" to "Desk", "supported_color_modes" to listOf("onoff"))))
        store.putLocal(EntityState("sensor.long", "21.4", mapOf("friendly_name" to "Living Room Temperature Sensor", "unit_of_measurement" to "°C")))
        store.putLocal(EntityState("sensor.short", "45", mapOf("friendly_name" to "Hum", "unit_of_measurement" to "%")))
        val c = ctx(store)

        val therm = ThermostatCardView(c, LovelaceParser.parseCard(JSONObject("""{"type":"thermostat","entity":"climate.a"}""")))
        assertEquals(338, CssMinContent.widthPx(therm))
        assertEquals(338, CssMinContent.maxWidthPx(therm))

        val lightA = LightCardView(c, LovelaceParser.parseCard(JSONObject("""{"type":"light","entity":"light.a"}""")))
        val lightB = LightCardView(c, LovelaceParser.parseCard(JSONObject("""{"type":"light","entity":"light.b"}""")))
        assertEquals(134, CssMinContent.widthPx(lightA))
        assertEquals(234, CssMinContent.maxWidthPx(lightA))

        val hstack = HorizontalStackRow(c.context, 8).apply {
            addView(lightA)
            addView(lightB)
        }
        assertEquals(276, CssMinContent.widthPx(hstack))
        assertEquals(476, CssMinContent.maxWidthPx(hstack))

        val entLong = EntitiesCardView(c, LovelaceParser.parseCard(JSONObject("""{"type":"entities","title":"Temperature","entities":["sensor.long"]}""")))
        val entShort = EntitiesCardView(c, LovelaceParser.parseCard(JSONObject("""{"type":"entities","title":"H","entities":["sensor.short"]}""")))
        assertTrue("short entities includes row chrome (> 90 px)", CssMinContent.widthPx(entShort) > 90)
        assertTrue(
            "long entities (${CssMinContent.widthPx(entLong)}) wider than short (${CssMinContent.widthPx(entShort)})",
            CssMinContent.widthPx(entLong) > CssMinContent.widthPx(entShort) + 20,
        )
    }

    @Test fun rtlMirrorsAreaColumnsPhysically() {
        val saved = HaLocale.current
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        try {
            val c = ctx()
            val boxes = ArrayList<StubBox>()
            val cfg = LovelaceParser.parseCard(
                JSONObject(
                    """{
                        "type": "custom:layout-card",
                        "layout_type": "custom:grid-layout",
                        "layout": {
                            "margin": 0,
                            "padding": 0,
                            "grid-template-columns": "100px 200px",
                            "grid-gap": "10px",
                            "grid-template-areas": "\"a b\""
                        },
                        "cards": [
                            {"type": "tile", "entity": "light.a", "view_layout": {"grid-area": "a"}},
                            {"type": "tile", "entity": "light.b", "view_layout": {"grid-area": "b"}}
                        ]
                    }""",
                ),
            )
            val view = LayoutCardView(c, cfg, { StubBox(c.context, 40).also { boxes += it } }, widthDp = 310)
            layOut(view, 310)

            // In 310 px RTL: col 0 (100 px) sits at [210..310], col 1 (200 px) sits at [0..200].
            assertArrayEquals(intArrayOf(214, 4, 92, 40), relRect(boxes[0], view))
            assertArrayEquals(intArrayOf(4, 4, 192, 40), relRect(boxes[1], view))
        } finally {
            HaLocale.set(saved, notify = false)
        }
    }

    @Test fun pinnedSlotAndHiddenCardAndNativeOptionsRules() {
        val c = ctx()
        val cfg = LovelaceParser.parseCard(
            JSONObject(
                """{
                    "type": "custom:layout-card",
                    "layout_type": "custom:grid-layout",
                    "layout": {
                        "margin": 0,
                        "padding": 0,
                        "grid-template-columns": "1fr",
                        "grid-template-areas": "\"pin\"\n\"body\""
                    },
                    "cards": [
                        {"type": "tile", "entity": "light.pin", "view_layout": {"grid-area": "pin"}},
                        {"type": "tile", "entity": "light.body", "view_layout": {"grid-area": "body"}}
                    ]
                }""",
            ),
        )
        val body = StubBox(c.context, 50)
        val view = LayoutCardView(c, cfg, { card ->
            if (card.entity == "light.pin") LayoutCardView.PinnedSlot(c.context) else body
        }, widthDp = 200)
        layOut(view, 200)
        // PinnedSlot keeps its 12 px vertical margins, body is 50 + 12 = 62 -> total 74.
        assertEquals(74, view.measuredHeight)
        assertEquals(16, relRect(body, view)[1])

        // Hiding a card collapses its row and reports NaN exact height.
        body.visibility = View.GONE
        layOut(view, 200)
        assertEquals(12, view.measuredHeight)
        assertTrue(view.exactHeightPx.isNaN())

        // NativeOptions accepts d67-like multi-col auto with thermostat + entities + hstack(light) and rejects markdown.
        val ok = JSONObject(
            """{"type":"custom:grid-layout","layout":{"grid-template-columns":"auto","grid-template-rows":"auto","grid-template-areas":"\"a b\"\n\"c c\""},"cards":[
                {"type":"thermostat","entity":"climate.a","view_layout":{"grid-area":"a"}},
                {"type":"horizontal-stack","cards":[{"type":"light","entity":"light.a"}],"view_layout":{"grid-area":"b"}},
                {"type":"custom:auto-entities","card":{"type":"entities","title":"F"},"filter":{"include":[]},"view_layout":{"grid-area":"c"}}
            ]}""",
        )
        assertEquals(emptyList<String>(), NativeOptions.viewReasons(ok))
        val bad = JSONObject(
            """{"type":"custom:grid-layout","layout":{"grid-template-columns":"auto","grid-template-areas":"\"a b\""},"cards":[
                {"type":"markdown","content":"Hi","view_layout":{"grid-area":"a"}}
            ]}""",
        )
        assertTrue(NativeOptions.viewReasons(bad).any { "auto" in it })
    }

    @Test fun autoColumnRemeasureDoesNotCorruptSiblingTitleOrRowState() {
        val store = EntityStore()
        store.putLocal(EntityState("sensor.a", "21.4", mapOf("friendly_name" to "Living Room Sensor", "unit_of_measurement" to "°C")))
        val c = ctx(store)
        val cardA = EntitiesCardView(
            c,
            LovelaceParser.parseCard(
                JSONObject("""{"type":"entities","title":"Very Long Header Title That Must Stay Ellipsized","entities":["sensor.a"]}"""),
            ),
        )
        var boxBH = 40
        val cardB = object : View(c.context), CssMinContent {
            override fun minContentWidthPx(): Int = 100
            override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), boxBH)
        }
        val cfg = LovelaceParser.parseCard(
            JSONObject(
                """{
                    "type": "custom:layout-card",
                    "layout_type": "custom:grid-layout",
                    "layout": {"margin": 0, "padding": 0, "grid-template-columns": "auto auto", "grid-template-areas": "\"a b\""},
                    "cards": [
                        {"type": "entities", "title": "A", "entities": ["sensor.a"], "view_layout": {"grid-area": "a"}},
                        {"type": "tile", "entity": "light.b", "view_layout": {"grid-area": "b"}}
                    ]
                }""",
            ),
        )
        val view = LayoutCardView(c, cfg, { card -> if (card.type == "entities") cardA else cardB }, widthDp = 240)
        layOut(view, 240)

        fun findTitle(v: View): android.widget.TextView? {
            if (v is android.widget.TextView && v.tag == dev.glassworks.engine.vitro.cards.CARD_TITLE) return v
            if (v is android.view.ViewGroup) {
                for (i in 0 until v.childCount) findTitle(v.getChildAt(i))?.let { return it }
            }
            return null
        }
        val titleBefore = requireNotNull(findTitle(cardA))
        val widthBefore = titleBefore.measuredWidth
        val layoutWBefore = titleBefore.layout?.width ?: -1
        assertTrue("narrow title measured narrower than 200 px ($widthBefore)", widthBefore in 1..200)

        // Only B changes height (still shorter than A, so row 0 height and A's specs do not change and Android skips A.onMeasure).
        boxBH = 50
        cardB.requestLayout()
        view.requestLayout()
        layOut(view, 240)

        assertEquals("A's title measuredWidth must not be corrupted by auto re-measure", widthBefore, titleBefore.measuredWidth)
        assertEquals("A's title layout width must not be corrupted by auto re-measure", layoutWBefore, titleBefore.layout?.width ?: -1)
    }

    @Test fun fixedRowShorterThanCardConstrainsCardHeight() {
        val c = ctx()
        val tall = StubBox(c.context, 150)
        val short = StubBox(c.context, 40)
        val cfg = LovelaceParser.parseCard(
            JSONObject(
                """{
                    "type": "custom:layout-card",
                    "layout_type": "custom:grid-layout",
                    "layout": {
                        "margin": 0,
                        "padding": 0,
                        "grid-template-columns": "1fr 1fr",
                        "grid-template-rows": "60px",
                        "grid-template-areas": "\"a b\""
                    },
                    "cards": [
                        {"type": "tile", "entity": "light.a", "view_layout": {"grid-area": "a"}},
                        {"type": "tile", "entity": "light.b", "view_layout": {"grid-area": "b"}}
                    ]
                }""",
            ),
        )
        val view = LayoutCardView(c, cfg, { card -> if (card.entity == "light.a") tall else short }, widthDp = 300)
        layOut(view, 300)
        // Row is 60 px minus 12 px vertical margins = 48 px: BOTH the 150 px card and the 40 px card stretch to 48 px.
        assertEquals(60, view.measuredHeight)
        assertEquals(48, tall.measuredHeight)
        assertEquals(48, short.measuredHeight)
    }

    @Test
    fun upperCaseGridUnitsKeepTheirTrackSizes() {
        assertEquals(List(2) { LayoutCardView.Track(0f, 100f) },
            LayoutCardView.parseColumns("REPEAT(2, 100PX)", 400))
        assertEquals(LayoutCardView.parseColumns("minmax(2em, 3fr) 25% 2fr", 400),
            LayoutCardView.parseColumns("MINMAX(2EM, 3FR) 25% 2Fr", 400))
        assertEquals(LayoutCardAreaGrid.parseRowTracks("repeat(2, 15px 1em)", 14f),
            LayoutCardAreaGrid.parseRowTracks("REPEAT(2, 15PX 1EM)", 14f))
    }

    @Test
    fun gridFunctionsIgnoreCaseInBothAxes() {
        assertEquals(LayoutCardView.parseColumns("repeat(2, minmax(100px, 1fr))", 400),
            LayoutCardView.parseColumns("REPEAT(2, MinMax(100px, 1fr))", 400))
        assertEquals(LayoutCardAreaGrid.parseRowTracks("repeat(2, 32px)", 14f),
            LayoutCardAreaGrid.parseRowTracks("Repeat(2, 32px)", 14f))
    }

    @Test fun minmaxWithAutoMaxGrowsAndStretches() {
        val tracks = LayoutCardView.parseColumns("minmax(100px, auto) 100px", 400)
        assertArrayEquals(
            floatArrayOf(300f, 100f),
            LayoutCardView.trackSizes(tracks, 0f, 400f, listOf(GridItem(0, 1, minContentDp = 180f, maxContentDp = 250f))),
            0.01f,
        )
        // Fixed 100 px minimum is NOT pushed up by minContent when container is narrow (220 px -> 120 + 100).
        assertArrayEquals(
            floatArrayOf(120f, 100f),
            LayoutCardView.trackSizes(tracks, 0f, 220f, listOf(GridItem(0, 1, minContentDp = 180f, maxContentDp = 180f))),
            0.01f,
        )
    }

    @Test fun negativeLinesAndUnknownAreaWithNoExplicitTracksMatchChromium() {
        // -5 in a 2-col explicit grid adds 2 implicit pre-tracks before col 1.
        val neg5 = GridPlaces.place(null, 2, 0, listOf(area("1 / -5"), area("1 / 1")))
        assertEquals(4, neg5.columns)
        assertEquals(2, neg5.columnShift)
        assertEquals(listOf(Cells(0, 0, 1, 1), Cells(0, 2, 1, 3)), neg5.cells)

        // -1 row start with 0 explicit rows resolves to row 0 (beside 1 / 2).
        val rowNeg1 = GridPlaces.place(null, 2, 0, listOf(area("-1 / 1"), area("1 / 2")))
        assertEquals(1, rowNeg1.rows)
        assertEquals(listOf(Cells(0, 0, 1, 1), Cells(0, 1, 1, 2)), rowNeg1.cells)

        // Unknown area name with no explicit columns or areas creates 2 cols (0 implicit + 1 unknown), not 3.
        val unknown = GridPlaces.place(null, 0, 0, listOf(area("missing")))
        assertEquals(2, unknown.rows)
        assertEquals(2, unknown.columns)
        assertEquals(Cells(1, 1, 2, 2), unknown.cells.single())
    }
}

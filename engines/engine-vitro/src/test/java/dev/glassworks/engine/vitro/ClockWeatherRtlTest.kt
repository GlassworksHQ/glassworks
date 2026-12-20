/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ClockWeatherCardView
import dev.glassworks.engine.vitro.cards.ListGrid
import dev.glassworks.engine.vitro.cards.MeteoconView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * clock-weather-card mirrors its header, temperature row (keeping "12°C" in order), date row, and forecast list in a
 * right-to-left HA language on a panel without `supportsRtl` (#3112). In English it stays left to right.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class ClockWeatherRtlTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    @After fun english() = HaLocale.set(FrontendLocale(), notify = false)

    private fun hebrew() = HaLocale.set(FrontendLocale(language = "he"), notify = false)

    private fun card(stripCount: Int = 0, hourlyCount: Int = 0, nowMs: Long = 1794499680000L, timeZone: String? = null): ClockWeatherCardView {
        val store = EntityStore().apply {
            putLocal(
                EntityState(
                    "weather.forecast_home", "partlycloudy",
                    mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 3, "friendly_name" to "Home"),
                ),
            )
        }
        val days = org.json.JSONArray()
            .put(JSONObject().put("datetime", "2026-11-12T12:00:00+00:00").put("condition", "partlycloudy").put("temperature", 14.0).put("templow", 8.0))
            .put(JSONObject().put("datetime", "2026-11-13T12:00:00+00:00").put("condition", "rainy").put("temperature", 10.0).put("templow", 6.0))
        val hours = org.json.JSONArray().apply {
            for (h in 0 until hourlyCount) {
                put(
                    JSONObject()
                        .put("datetime", "2026-11-12T%02d:00:00+00:00".format(9 + h))
                        .put("condition", if (h % 2 == 0) "partlycloudy" else "rainy")
                        .put("temperature", 11.0 + h * 0.5)
                        .put("precipitation_probability", 10 + h * 5),
                )
            }
        }
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            subscribeWs = { req, onEvent, _ ->
                val list = if (req.optString("forecast_type") == "hourly") hours else days
                onEvent(JSONObject().put("forecast", list)); ({})
            },
            now = { nowMs },
        )
        val sections = JSONObject().put("header", JSONObject().put("animated_icons", false))
        if (stripCount > 0) sections.put("forecast_strip", JSONObject().put("count", stripCount))
        val raw = JSONObject()
            .put("type", "custom:clock-weather-card")
            .put("entity", "weather.forecast_home")
            .put("forecast_rows", 2)
            .put("time_format", 24)
            .apply { if (timeZone != null) put("time_zone", timeZone) }
            .put("sections", sections)
        return ClockWeatherCardView(ctx, CardConfig("custom:clock-weather-card", raw))
    }

    private fun show(view: View, widthPx: Int = 516): View {
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(view, FrameLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        repeat(3) { ShadowLooper.idleMainLooper() }
        assertEquals("a panel lays every view out left to right", View.LAYOUT_DIRECTION_LTR, view.layoutDirection)
        return view
    }

    private fun x(v: View): Int = IntArray(2).also { v.getLocationInWindow(it) }[0]

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    @Test
    fun verticalShiftKeepsHebrewStripFlingMoving() {
        hebrew()
        val strip = all(show(card(stripCount = 10, hourlyCount = 12), widthPx = 300))
            .filterIsInstance<HorizontalScrollView>().single()
        val end = strip.getChildAt(0).width - strip.width
        assertTrue("strip overflows", end > 0)
        strip.scrollTo(end, 0)
        ShadowLooper.idleMainLooper()
        strip.fling(-1000)
        strip.layout(strip.left, strip.top + 10, strip.right, strip.bottom + 10)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(50))
        strip.computeScroll()
        assertTrue("a vertical shift left the fling at ${strip.scrollX} of $end", strip.scrollX < end)
    }

    @Test
    fun hebrewMirrorsTemperatureDateAndHeaderOrder() {
        hebrew()
        val views = all(show(card()))
        val therm = views.filterIsInstance<MdiIconView>().first { it.icon == "mdi:thermometer" }
        val cal = views.filterIsInstance<MdiIconView>().first { it.icon == "mdi:calendar" }
        val tempNum = views.filterIsInstance<TextView>().first { it.text.toString() == "12" }
        val tempUnit = views.filterIsInstance<TextView>().first { it.text.toString() == "°C" }
        val calRow = (cal.parent as View).parent as ViewGroup
        val dateText = all(calRow).filterIsInstance<TextView>().single()

        assertTrue("thermometer sits right of temperature in Hebrew (${x(therm)} vs ${x(tempUnit)})", x(therm) > x(tempUnit))
        assertTrue("temperature keeps '12' left of '°C' in Hebrew (${x(tempNum)} vs ${x(tempUnit)})", x(tempNum) < x(tempUnit))
        assertTrue("calendar icon sits right of date in Hebrew (${x(cal)} vs ${x(dateText)})", x(cal) > x(dateText))
        val headerIcon = views.filterIsInstance<MeteoconView>().first()
        val timeView = views.filterIsInstance<TextView>().first { it.text.toString().contains(":") }
        assertTrue("header weather icon sits right of clock in Hebrew (${x(headerIcon)} vs ${x(timeView)})", x(headerIcon) > x(timeView))
        val low = views.filterIsInstance<TextView>().first { it.text.toString().startsWith("6°") }
        val high = views.filterIsInstance<TextView>().first { it.text.toString().startsWith("10°") }
        assertTrue("forecast low sits right of high in Hebrew (${x(low)} vs ${x(high)})", x(low) > x(high))
    }

    @Test
    fun englishKeepsTemperatureDateAndHeaderLeftToRight() {
        val views = all(show(card()))
        val therm = views.filterIsInstance<MdiIconView>().first { it.icon == "mdi:thermometer" }
        val cal = views.filterIsInstance<MdiIconView>().first { it.icon == "mdi:calendar" }
        val tempNum = views.filterIsInstance<TextView>().first { it.text.toString() == "12" }
        val tempUnit = views.filterIsInstance<TextView>().first { it.text.toString() == "°C" }
        val calRow = (cal.parent as View).parent as ViewGroup
        val dateText = all(calRow).filterIsInstance<TextView>().single()

        assertTrue("thermometer sits left of temperature in English (${x(therm)} vs ${x(tempNum)})", x(therm) < x(tempNum))
        assertTrue("temperature keeps '12' left of '°C' in English (${x(tempNum)} vs ${x(tempUnit)})", x(tempNum) < x(tempUnit))
        assertTrue("calendar icon sits left of date in English (${x(cal)} vs ${x(dateText)})", x(cal) < x(dateText))
        val headerIcon = views.filterIsInstance<MeteoconView>().first()
        val timeView = views.filterIsInstance<TextView>().first { it.text.toString().contains(":") }
        assertTrue("header weather icon sits left of clock in English (${x(headerIcon)} vs ${x(timeView)})", x(headerIcon) < x(timeView))
        val low = views.filterIsInstance<TextView>().first { it.text.toString().startsWith("6°") }
        val high = views.filterIsInstance<TextView>().first { it.text.toString().startsWith("10°") }
        assertTrue("forecast low sits left of high in English (${x(low)} vs ${x(high)})", x(low) < x(high))
    }

    @Test
    fun hebrewOverflowingStripAnchorsRightAndPreservesOffset() {
        hebrew()
        var pushHours: ((org.json.JSONArray) -> Unit)? = null
        val store = EntityStore().apply {
            putLocal(
                EntityState(
                    "weather.forecast_home", "partlycloudy",
                    mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 3, "friendly_name" to "Home"),
                ),
            )
        }
        fun makeHours(count: Int, tempOffset: Double = 0.0) = org.json.JSONArray().apply {
            val start = java.time.Instant.parse("2026-11-12T16:00:00Z")
            for (h in 0 until count) {
                put(
                    JSONObject()
                        .put("datetime", start.plusSeconds(h * 3600L).toString())
                        .put("condition", "rainy")
                        .put("temperature", 11.0 + tempOffset + h * 0.5)
                        .put("precipitation_probability", 10 + h * 5),
                )
            }
        }
        val days = org.json.JSONArray()
            .put(JSONObject().put("datetime", "2026-11-12T12:00:00+00:00").put("condition", "partlycloudy").put("temperature", 14.0).put("templow", 8.0))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            subscribeWs = { req, onEvent, _ ->
                if (req.optString("forecast_type") == "hourly") {
                    pushHours = { onEvent(JSONObject().put("forecast", it)) }
                    onEvent(JSONObject().put("forecast", makeHours(12)))
                } else {
                    onEvent(JSONObject().put("forecast", days))
                }; ({})
            },
            now = { 1794499680000L },
        )
        val raw = JSONObject("""{"type":"custom:clock-weather-card","entity":"weather.forecast_home","forecast_rows":1,"time_format":24,"sections":{"header":{"animated_icons":false},"forecast_strip":{"count":10}}}""")
        val view = show(ClockWeatherCardView(ctx, CardConfig("custom:clock-weather-card", raw)), widthPx = 300) as ViewGroup
        val views = all(view)
        val scroll = views.filterIsInstance<HorizontalScrollView>().single()
        val row = scroll.getChildAt(0) as ViewGroup
        val first = row.getChildAt(0)
        assertEquals("first strip item drops right padding in Hebrew", 0, first.paddingRight)
        assertEquals("first strip item keeps 11 px left padding at 1.5x (47 CSS px total)", 11, first.paddingLeft)
        assertEquals("middle strip item keeps 54 CSS px (81 px at 1.5x) pitch", 81, row.getChildAt(1).width)
        val water = all(first).filterIsInstance<MdiIconView>().first { it.icon == "mdi:water" }
        val pct = (water.parent as ViewGroup).let { p -> all(p).filterIsInstance<TextView>().single() }
        assertTrue("strip attribute icon sits right of percentage in Hebrew (${x(water)} vs ${x(pct)})", x(water) > x(pct))

        val max0 = row.width - scroll.width
        assertTrue("strip overflows at 300 px (row=${row.width}, scroll=${scroll.width})", max0 > 0)
        assertEquals("RTL strip opens scrolled to the right edge", max0, scroll.scrollX)

        // User scrolls 60 px away from the right edge; widening past that offset and narrowing back must keep it.
        val rightOffset = 60
        scroll.scrollTo(max0 - rightOffset, 0)
        val host = view.parent as FrameLayout
        fun relayout(w: Int) {
            view.layoutParams = FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT)
            host.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            host.layout(0, 0, w, host.measuredHeight)
        }
        relayout(300 + rightOffset + 120)
        val maxWide = (row.width - scroll.width).coerceAtLeast(0)
        assertTrue("widening shrinks maxScroll by more than rightOffset (max0=$max0, maxWide=$maxWide)", max0 - maxWide > rightOffset)
        assertEquals("widening clamps scroll offset from right edge", (maxWide - rightOffset).coerceIn(0, maxWide), scroll.scrollX)

        relayout(300)
        val maxNarrow = (row.width - scroll.width).coerceAtLeast(0)
        assertEquals("narrowing restores preserved offset from right edge", maxNarrow - rightOffset, scroll.scrollX)

        val beforeRefill = row.getChildAt(0)
        pushHours!!.invoke(makeHours(12, tempOffset = 5.0))
        repeat(3) { ShadowLooper.idleMainLooper() }
        assertTrue("refill actually replaces strip items", row.getChildAt(0) !== beforeRefill)
        val max2 = (row.width - scroll.width).coerceAtLeast(0)
        assertEquals("refill keeps scroll offset from right edge", (max2 - rightOffset).coerceIn(0, max2), scroll.scrollX)

        // Start a fling, advance time so OverScroller moves past beforeNarrowX, then narrow the viewport;
        // the next fling frame must not jump back to the pre-resize X.
        scroll.fling(-1000)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(50))
        scroll.computeScroll()
        val beforeNarrowX = scroll.scrollX
        assertTrue("fling actually moved scrollX left (beforeNarrowX=$beforeNarrowX, start=${max2 - rightOffset})", beforeNarrowX < max2 - rightOffset)
        val offsetBeforeNarrow = (max2 - beforeNarrowX).coerceAtLeast(0)
        relayout(240)
        val maxAfterNarrow = (row.width - scroll.width).coerceAtLeast(0)
        val correctedX = (maxAfterNarrow - offsetBeforeNarrow).coerceIn(0, maxAfterNarrow)
        assertTrue("narrowing increases maxScroll (max2=$max2, maxAfterNarrow=$maxAfterNarrow)", maxAfterNarrow > max2)
        assertEquals("narrowing corrects scrollX from right edge", correctedX, scroll.scrollX)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(50))
        scroll.computeScroll()
        assertEquals("active fling does not jump back after resize correction", correctedX, scroll.scrollX)

        // Widening while at the right edge lets HorizontalScrollView.onLayout clamp scrollX onto the new target
        // while OverScroller is still running; the fling must still be aborted unconditionally.
        val scroller = android.widget.HorizontalScrollView::class.java.getDeclaredField("mScroller")
            .apply { isAccessible = true }.get(scroll) as android.widget.OverScroller
        scroll.scrollTo(maxAfterNarrow, 0)
        ShadowLooper.idleMainLooper()
        scroll.fling(-1000)
        assertFalse("fling is running before widen clamp", scroller.isFinished)
        relayout(340)
        val maxAfterWiden = (row.width - scroll.width).coerceAtLeast(0)
        assertTrue("widening decreases maxScroll (maxAfterNarrow=$maxAfterNarrow, maxAfterWiden=$maxAfterWiden)", maxAfterWiden < maxAfterNarrow)
        assertEquals("widening clamps scrollX to the new right edge", maxAfterWiden, scroll.scrollX)
        assertTrue("widen clamp aborts OverScroller unconditionally", scroller.isFinished)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(50))
        scroll.computeScroll()
        assertEquals("active fling does not jump off right edge after widen clamp", maxAfterWiden, scroll.scrollX)

        // Resize while a right-edge stretch is active: fling(0) can be absorbed on Android 12+, whereas smoothScrollBy aborts.
        scroll.fling(-1000)
        assertFalse("fling is running before edge-stretch resize", scroller.isFinished)
        var edgeAbsorbed = false
        val edgeRightField = android.widget.HorizontalScrollView::class.java.getDeclaredField("mEdgeGlowRight")
            .apply { isAccessible = true }
        val prevEdgeRight = edgeRightField.get(scroll)
        val edgeRight = object : android.widget.EdgeEffect(scroll.context) {
            override fun isFinished(): Boolean = false
            override fun getDistance(): Float = 0.5f
            override fun onAbsorb(velocity: Int) { edgeAbsorbed = true }
        }
        edgeRightField.set(scroll, edgeRight)
        val maxAfterStretch: Int
        try {
            assertFalse("right edge stretch is active", edgeRight.isFinished)
            relayout(380)
            maxAfterStretch = (row.width - scroll.width).coerceAtLeast(0)
            assertTrue("widening with stretch decreases maxScroll ($maxAfterStretch < $maxAfterWiden)", maxAfterStretch < maxAfterWiden)
            assertFalse("resize with active edge stretch does not absorb into EdgeEffect", edgeAbsorbed)
            assertTrue("resize with active edge stretch aborts OverScroller", scroller.isFinished)
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(50))
            scroll.computeScroll()
            assertEquals("active fling with edge stretch stops after resize", maxAfterStretch, scroll.scrollX)
        } finally {
            edgeRightField.set(scroll, prevEdgeRight)
        }

        // A relayout with unchanged geometry (e.g. an image load calling requestLayout) must leave a user fling running.
        scroll.scrollTo(maxAfterStretch, 0)
        ShadowLooper.idleMainLooper()
        scroll.fling(-1000)
        assertFalse("fling is running before unchanged relayout", scroller.isFinished)
        scroll.requestLayout()
        relayout(380)
        assertFalse("unchanged relayout leaves active fling running", scroller.isFinished)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(50))
        scroll.computeScroll()
        assertTrue("fling continues moving after unchanged relayout", scroll.scrollX < maxAfterStretch)
    }

    @Test
    fun hebrewListBarFlipsDirection() {
        fun sampleRow2Alpha(rtl: Boolean): Pair<Int, Int> {
            if (rtl) hebrew() else english()
            val view = show(card(), widthPx = 516) as ViewGroup
            val grid = all(view).filterIsInstance<ListGrid>().single()
            val low = all(grid).filterIsInstance<TextView>().first { it.text.toString().startsWith("6°") }
            val high = all(grid).filterIsInstance<TextView>().first { it.text.toString().startsWith("10°") }
            val barLeft = if (rtl) high.right + 12 else low.right + 12
            val barRight = if (rtl) low.left - 12 else high.left - 12
            val barMid = (barLeft + barRight) / 2
            val bmp = android.graphics.Bitmap.createBitmap(grid.width, grid.height, android.graphics.Bitmap.Config.ARGB_8888)
            grid.draw(android.graphics.Canvas(bmp))
            val y = grid.height * 3 / 4
            val leftFill = (barLeft until barMid).count { px -> android.graphics.Color.alpha(bmp.getPixel(px, y)) > 128 }
            val rightFill = (barMid until barRight).count { px -> android.graphics.Color.alpha(bmp.getPixel(px, y)) > 128 }
            return leftFill to rightFill
        }
        val (enL, enR) = sampleRow2Alpha(rtl = false)
        val (heL, heR) = sampleRow2Alpha(rtl = true)
        assertTrue("row 2 bar (low half) sits left in English (L=$enL vs R=$enR)", enL > enR)
        assertTrue("row 2 bar (low half) flips right in Hebrew (R=$heR vs L=$heL)", heR > heL)
    }

    @Test
    fun hebrewClockCutsFromLeftAtNarrowWidth() {
        hebrew()
        val tenOhEightUtc = java.time.Instant.parse("2026-11-12T10:08:00Z").toEpochMilli()
        val narrow = show(card(nowMs = tenOhEightUtc, timeZone = "UTC"), widthPx = 225) as ViewGroup
        val narrowTime = all(narrow).filterIsInstance<TextView>().first { it.text.toString().contains(":") }
        val narrowLayout = narrowTime.layout
        assertEquals(
            "narrow Hebrew clock paragraph follows RTL page direction",
            android.text.Layout.DIR_RIGHT_TO_LEFT,
            narrowLayout.getParagraphDirection(0),
        )
        val narrowTexts = org.json.JSONArray().also { out ->
            dev.glassworks.engine.vitro.device.VitroDump.appendTextsAndDescribed(narrow, 0, 1.5f, out, org.json.JSONArray())
        }.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        val narrowRun = narrowTexts.firstOrNull { it.getString("visible").contains(":") }
            ?: throw AssertionError("no ':' run in narrow dump: layout='${narrowLayout.text}' w=${narrowTime.width} texts=${narrowTexts.map { "${it.getString("text")}->${it.getString("visible")}" }}")
        val narrowVis = narrowRun.getString("visible")
        assertTrue("narrow Hebrew clock cuts from the left keeping ':08' with '…' (got '$narrowVis', layout='${narrowLayout.text}')", narrowVis.contains("08") && narrowVis.contains("…"))
        val details = (narrowTime.parent as View).parent as View
        val box = narrowRun.getJSONObject("box")
        val runRight = box.getInt("x") + box.getInt("w")
        val detailsRight = x(details) + details.width
        assertTrue(
            "cut RTL time sits flush with details' right edge (runRight=$runRight detailsRight=$detailsRight)",
            kotlin.math.abs(runRight - detailsRight) <= 1,
        )
    }

    @Test
    fun hebrewClockKeepsFullOrderAtWideWidth() {
        hebrew()
        val tenOhEightUtc = java.time.Instant.parse("2026-11-12T10:08:00Z").toEpochMilli()
        val wide = show(card(nowMs = tenOhEightUtc, timeZone = "UTC"), widthPx = 486) as ViewGroup
        wide.draw(android.graphics.Canvas(android.graphics.Bitmap.createBitmap(wide.width, wide.height, android.graphics.Bitmap.Config.ARGB_8888)))
        val wideTime = all(wide).filterIsInstance<TextView>().first { it.text.toString().contains(":") }
        assertEquals("wide Hebrew clock stays '10:08' in LTR digit order", 0, wideTime.layout.getEllipsisCount(0))
        val wideTexts = org.json.JSONArray().also { out ->
            dev.glassworks.engine.vitro.device.VitroDump.appendTextsAndDescribed(wide, 0, 1.5f, out, org.json.JSONArray())
        }.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        val wideVisible = (wideTexts.firstOrNull { it.getString("visible").contains(":") }
            ?: run {
                val chain = generateSequence<View>(wideTime) { it.parent as? View }.takeWhile { it !== wide.parent }
                    .joinToString(" -> ") { "${it.javaClass.simpleName}(${it.width}x${it.height},clipO=${it.clipToOutline},cb=${it.clipBounds},l=${it.left},t=${it.top})" }
                throw AssertionError("no ':' run in wide dump: layout='${wideTime.layout.text}' clip=${dev.glassworks.engine.vitro.device.SlotClip.visibleRect(wideTime, wide)} chain=[$chain] texts=${wideTexts.map { "${it.getString("text")}->${it.getString("visible")}" }}")
            })
            .getString("visible")
        assertEquals("10:08", wideVisible)
    }

    @Test
    fun dailyStripAccumulatesExactItemPitchAtNarrowWidth() {
        english()
        val store = EntityStore().apply {
            putLocal(
                EntityState(
                    "weather.forecast_home", "partlycloudy",
                    mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 3, "friendly_name" to "Home"),
                ),
            )
        }
        val days = org.json.JSONArray()
            .put(JSONObject().put("datetime", "2026-11-12T12:00:00+00:00").put("condition", "partlycloudy").put("temperature", 14.7).put("templow", 9.1))
            .put(JSONObject().put("datetime", "2026-11-13T12:00:00+00:00").put("condition", "rainy").put("temperature", 12.5).put("templow", 8.7))
            .put(JSONObject().put("datetime", "2026-11-14T12:00:00+00:00").put("condition", "cloudy").put("temperature", 11.2).put("templow", 6.4))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            subscribeWs = { _, onEvent, _ -> onEvent(JSONObject().put("forecast", days)); ({}) },
            now = { 1794499680000L },
        )
        val raw = JSONObject("""{"type":"custom:clock-weather-card","entity":"weather.forecast_home","weather_icon_type":"monochrome","round_temperatures":false,"sections":{"header":{"hide":true},"forecast_strip":{"forecast_type":"daily"}}}""")
        val view = show(ClockWeatherCardView(ctx, CardConfig("custom:clock-weather-card", raw)), widthPx = 225) as ViewGroup
        val scroll = all(view).filterIsInstance<HorizontalScrollView>().single()
        val row = scroll.getChildAt(0) as ViewGroup
        val t0 = all(row.getChildAt(0)).filterIsInstance<TextView>().first { it.text.toString() == "14.7°C" }
        val t1 = all(row.getChildAt(1)).filterIsInstance<TextView>().first { it.text.toString() == "12.5°C" }
        val t2 = all(row.getChildAt(2)).filterIsInstance<TextView>().first { it.text.toString() == "11.2°C" }
        val pitch2 = x(t2) - x(t0)
        // Fixed expectation from HA's w150/clock-weather-card-monochrome-daily-strip ref (193.70 - 25.00 = 168.70 px).
        assertTrue("daily strip 3rd item pitch=$pitch2 should be within 1 px of HA's 169 px (not drifting right)", kotlin.math.abs(pitch2 - 169) <= 1)
        val texts = org.json.JSONArray().also { out ->
            dev.glassworks.engine.vitro.device.VitroDump.appendTextsAndDescribed(view, 0, 1.5f, out, org.json.JSONArray())
        }.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        val t2Run = texts.firstOrNull { it.getString("text") == "11.2°C" }
        assertEquals(
            "w150 daily strip shows clipped '1' of '11.2°C' as GeckoView does (t0x=${x(t0)} t1x=${x(t1)} t2x=${x(t2)} scrollW=${scroll.width})",
            "1",
            t2Run?.getString("visible"),
        )
    }
}

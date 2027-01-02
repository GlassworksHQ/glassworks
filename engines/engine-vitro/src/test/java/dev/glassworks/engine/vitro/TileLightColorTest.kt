/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.TileLightColor
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaGridLayout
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class TileLightColorTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = mutableListOf<String>()

    /** The calls' answers, oldest first. */
    private val answers = ArrayList<(Boolean) -> Unit>()
    private var version = "2027.1.0"
    private val id = "light.desk"

    @After fun forget() {
        HaDisplay.reset()
        HaLocale.set(FrontendLocale(), notify = false)
    }

    private fun tile(
        controls: Any? = null, state: String = "on", mode: String = "hs",
        hs: List<Number>? = listOf(330, 63.5), supported: String = "rgbw", gridColumns: Int? = null,
        inline: Boolean = false, pair: Int = 0, template: Boolean = false, dark: Boolean = true,
    ): ViewGroup {
        store.putLocal(EntityState(id, state, mapOf(
            "supported_color_modes" to listOf(supported), "color_mode" to mode, "hs_color" to hs,
        )))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), dark), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, haConfig = { JSONObject().put("version", version) },
            callService = { _, _, _, _ -> },
            callServiceThen = { d, s, data, _, done -> calls += "$d.$s " + data!!.getString("entity_id") + " " + data.getJSONArray("hs_color"); answers += done },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val config = JSONObject("""{"type":"tile","entity":"$id","features":[{"type":"light-color"}]}""")
        config.getJSONArray("features").getJSONObject(0).put("controls", controls)
        if (template) config.put("type", TileCardView.MUSHROOM_TEMPLATE).put("primary", "Desk")
        if (pair != 0) {
            val features = config.getJSONArray("features")
            val color = features.getJSONObject(0)
            val toggle = JSONObject().put("type", "toggle")
            features.put(0, JSONObject().put("type", "light-brightness"))
            features.put(if (pair == 1) color else toggle).put(if (pair == 1) toggle else color)
        }
        if (inline || pair != 0) config.put("features_position", "inline")
        if (gridColumns != null) {
            ctx.cardLayout = "grid"
            config.put("grid_options", JSONObject().put("columns", gridColumns))
        }
        val tile = TileCardView(ctx, CardConfig(config.getString("type"), config))
        return requireNotNull(tile.findViewWithTag<ViewGroup>("tile-feature:light-color")).apply { size() }
    }

    private fun ViewGroup.size(w: Int = 360) {
        measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(42, View.MeasureSpec.EXACTLY))
        layout(0, 0, w, 42)
    }

    private fun View.send(action: Int, x: Int) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, x.toFloat(), 20f, 0)
        dispatchTouchEvent(event)
        event.recycle()
    }

    private fun View.tap(x: Int) {
        send(MotionEvent.ACTION_DOWN, x)
        send(MotionEvent.ACTION_UP, x)
    }

    private fun View.value(): Int = AccessibilityNodeInfo.obtain().also { onInitializeAccessibilityNodeInfo(it) }.rangeInfo.current.toInt()

    @Test fun onlyMissingOrJsonNullControlsUseTheHueDefault() {
        assertEquals(1, tile(JSONObject.NULL).childCount)
        assertEquals("Hue", tile(JSONObject.NULL).getChildAt(0).contentDescription)
        // HA compares the non-null value with "hue" and "saturation" separately.
        assertEquals(2, tile("").childCount)
    }

    @Test fun defaultHueTapOffsetsTheCentreAndAPanMovesTheTrackInTheOppositeDirection() {
        val row = tile()
        assertEquals(1, row.childCount)
        val hue = row.getChildAt(0)
        assertEquals("Hue", hue.contentDescription)
        assertEquals(330, hue.value())
        hue.tap(240)
        assertEquals(listOf("light.turn_on light.desk [30,63.5]"), calls)
        hue.send(MotionEvent.ACTION_DOWN, 100)
        hue.send(MotionEvent.ACTION_MOVE, 180)
        assertEquals(310, hue.value())
        assertEquals(1, calls.size)
        hue.send(MotionEvent.ACTION_UP, 190)
        assertEquals("light.turn_on light.desk [300,63.5]", calls.last())
    }

    @Test fun hueOnlyKeepsNonzeroSaturationInAColorMode() {
        tile("hue", "off", "color_temp").getChildAt(0).tap(180)
        tile("hue", hs = listOf(5, 0)).getChildAt(0).tap(180)
        tile("hue", hs = null).getChildAt(0).tap(120)
        tile("hue", mode = "xy", hs = listOf(5.6, 50)).getChildAt(0).tap(180)
        assertEquals(listOf("[330,100]", "[5,100]", "[300,100]", "[6,50]").map { "light.turn_on light.desk $it" }, calls)
    }

    /** Home Assistant's [hs] for the light, as it reports a change. */
    private fun report(hs: List<Number>) = store.applyCompressedEvent(JSONObject("""{"c": {"$id": {"+": {"a": {"hs_color": [${hs[0]}, ${hs[1]}]}}}}}"""))

    /**
     * A hue, a saturation and a hue again, one right after the other; [between] runs before the last, with the two sent so far.
     * Home Assistant answers a call when told to ([answers]).
     */
    private fun quickEdits(saturated: Double = 63.5, between: (first: List<Double>, second: List<Double>) -> Unit): List<List<Double>> {
        val row = tile("")
        val (hue, saturation) = row.getChildAt(0) to row.getChildAt(1)
        store.applyCompressedEvent(JSONObject("""{"a": {"$id": {"s": "on", "a": {"supported_color_modes": ["hs"], "color_mode": "hs", "hs_color": [330, $saturated]}}}}"""))
        fun sent() = calls.map { it.substringAfter('[').substringBefore(']').split(',').map(String::toDouble) }
        hue.tap(200)
        saturation.performClick()
        row.size()
        saturation.tap(60)
        between(sent()[0], sent()[1])
        idle()
        hue.performClick()
        row.size()
        hue.tap(240)
        assertEquals(3, calls.size)
        return sent()
    }

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun answer(ok: Boolean = true) { answers.removeAt(0)(ok); idle() }

    /** #2263: the hue and the saturation picked last count for the next edit, whatever Home Assistant has reported by then. */
    @Test fun quickEditsKeepTheOtherValueBeforeHomeAssistantAnswers() {
        val (first, second, third) = quickEdits { _, _ -> }
        assertEquals("the saturation it had", 63.5, first[1], 0.0)
        assertEquals("the hue just picked", first[0], second[0], 0.0)
        assertEquals("the saturation just picked", second[1], third[1], 0.0)
    }

    @Test fun decemberShowsTheReportedPair() {
        version = "2026.12.4"
        olderEcho(showsPending = false)
    }

    @Test fun refusingTheSecondWriteRestoresTheReportedColor() = olderEcho(accepted = false)

    @Test @Config(qualifiers = "160dpi") fun pendingColorAt160dpi() = olderEcho()
    @Test @Config(qualifiers = "213dpi") fun pendingColorAt213dpi() = olderEcho()
    @Test @Config(qualifiers = "240dpi") fun pendingColorAt240dpi() = olderEcho()
    @Test @Config(qualifiers = "320dpi") fun pendingColorAt320dpi() = olderEcho()
    @Test @Config(qualifiers = "420dpi") fun pendingColorAt420dpi() = olderEcho()

    private fun olderEcho(showsPending: Boolean = true, accepted: Boolean = true) {
        val row = tile("") as TileLightColor
        val saturation = row.getChildAt(1)
        store.applyCompressedEvent(JSONObject("""{"a":{"$id":{"s":"on","a":{"supported_color_modes":["hs"],"color_mode":"hs","hs_color":[330,64]}}}}"""))
        row.getChildAt(0).tap(200)
        saturation.performClick()
        row.size()
        saturation.tap(60)
        val chosen = saturation.value()
        assertTrue(chosen != 64)
        answer()
        val first = calls.first().substringAfter('[').substringBefore(',').toDouble()
        report(listOf(first, 64))
        idle()
        row.bind(store[id])
        assertEquals(if (showsPending) chosen else 64, saturation.value())
        answer(accepted)
        if (accepted) idle(VitroCardContext.OPTIMISTIC_SETTLE_MS)
        assertEquals(64, saturation.value())
    }

    @Test fun aReportOfTheFirstEditDoesntBringItsSaturationBack() {
        val (_, second, third) = quickEdits { first, _ -> report(first) }
        assertEquals("the saturation just picked", second[1], third[1], 0.0)
        forget()
        calls.clear()
        answers.clear()
        val (_, again, last) = quickEdits { first, _ -> answer(); answer(); report(first) }
        assertEquals("nor does a slow light's, after both answers", again[1], last[1], 0.0)
    }

    /** Someone else's color, another panel's or an automation's, after ours went out: that's what is edited now. */
    @Test fun aColorFromSomewhereElseCounts() {
        val (_, _, third) = quickEdits { _, second -> answer(); answer(); report(second); idle(); report(listOf(120, 80)) }
        assertEquals("after ours was reported", 80.0, third[1], 0.0)
        calls.clear()
        answers.clear()
        val (_, _, last) = quickEdits { _, _ -> answer(); answer(); report(listOf(120, 80)) }
        assertEquals("instead of ours", 80.0, last[1], 0.0)
        calls.clear()
        answers.clear()
        val (_, _, early) = quickEdits { _, _ -> report(listOf(120, 80)) }
        assertEquals("before an answer too: it's what the tile shows", 80.0, early[1], 0.0)
    }

    /** A color picked in More Info: the tile shows it at once, and Home Assistant hasn't reported it yet. */
    @Test fun aColorPickedElsewhereOnThePanelCountsToo() {
        val (_, _, third) = quickEdits { _, _ ->
            store.putLocal(store[id]!!.copy(attributes = store[id]!!.attributes + ("hs_color" to listOf(120, 80))))
        }
        assertEquals(80.0, third[1], 0.0)
    }

    /** A light in xy: Home Assistant 2026.12.2 reports [25, 1] back as [40, 1.176] (color_hs_to_xy, color_xy_to_hs). */
    @Test fun aPaleColorComesBackWithAnotherHue() {
        val (first, second, third) = quickEdits(saturated = 1.0) { first, _ -> report(listOf(40, 1.176)).also { assertEquals(listOf(25.0, 1.0), first) } }
        assertEquals("the first edit's report is still its own", second[1], third[1], 0.0)
        assertEquals(25.0, first[0], 0.0)
        calls.clear()
        answers.clear()
        val (_, _, last) = quickEdits(saturated = 1.0) { _, _ -> report(listOf(200, 10)) }
        assertEquals("a pale color that's really another one", 10.0, last[1], 0.0)
    }

    @Test fun oneThatIsRefusedOrNeverReportedIsForgotten() {
        val (_, _, third) = quickEdits { _, _ -> answer(); answer(ok = false) }
        assertEquals("refused", 63.5, third[1], 0.0)
        calls.clear()
        answers.clear()
        val (_, _, last) = quickEdits { _, _ -> answer(); answer(); idle(VitroCardContext.OPTIMISTIC_SETTLE_MS) }
        assertEquals("taken, and never reported", 63.5, last[1], 0.0)
    }

    @Test fun saturationIsAbsoluteAndMirrorsInRtlEvenWhenOff() {
        tile("saturation", hs = listOf(25.5, 10)).getChildAt(0).tap(90)
        val flags = activity.applicationInfo.flags
        try {
            activity.applicationInfo.flags = flags or ApplicationInfo.FLAG_SUPPORTS_RTL
            val row = tile("saturation", "off", hs = null)
            row.layoutDirection = View.LAYOUT_DIRECTION_RTL
            row.size()
            val sat = row.getChildAt(0)
            assertEquals("Saturation", sat.contentDescription)
            assertEquals(View.LAYOUT_DIRECTION_RTL, sat.layoutDirection)
            sat.tap(90)
        } finally {
            activity.applicationInfo.flags = flags
        }
        assertEquals(listOf("light.turn_on light.desk [25.5,25]", "light.turn_on light.desk [0,75]"), calls)
    }

    @Test fun switchingTheSquarePreviewExpandsOnlyThatControlAndSendsNothing() {
        val row = tile("hue_saturation")
        row.size(414)
        assertEquals(2, row.childCount)
        assertEquals(360, row.getChildAt(0).width)
        assertEquals(372, row.getChildAt(1).left)
        assertTrue(row.getChildAt(1).performClick())
        row.size(414)
        assertEquals(42, row.getChildAt(0).width)
        assertEquals(54, row.getChildAt(1).left)
        assertTrue(calls.isEmpty())
        row.getChildAt(1).tap(180)
        assertEquals("light.turn_on light.desk [330,50]", calls.single())
        assertTrue(row.getChildAt(0).performClick())
        row.size(144)
        // A 90 px axis still has the three-height minimum track (126 px).
        row.getChildAt(0).tap(45 + 42)
        assertEquals("light.turn_on light.desk [90,50]", calls.last())
    }

    @Test fun unsupportedUnavailableAndCancelledEditsSendNothing() {
        assertEquals(View.GONE, tile(supported = "color_temp").visibility)
        val disabled = tile("hue_saturation", "unavailable")
        for (i in 0..1) {
            assertTrue(!disabled.getChildAt(i).isEnabled)
            disabled.getChildAt(i).tap(20)
        }
        val hue = tile().getChildAt(0)
        hue.send(MotionEvent.ACTION_DOWN, 60)
        hue.send(MotionEvent.ACTION_MOVE, 150)
        hue.send(MotionEvent.ACTION_CANCEL, 150)
        assertEquals(330, hue.value())
        assertTrue(calls.isEmpty())
    }

    @Test fun hueTrackUsesTheEffectiveGridSpanIncludingTheHorizontalTilesSixColumnMinimum() {
        tile(gridColumns = 3).getChildAt(0).tap(270)
        tile(gridColumns = 12).getChildAt(0).tap(270)
        assertEquals(listOf("light.turn_on light.desk [15,63.5]", "light.turn_on light.desk [60,63.5]"), calls)
    }

    // GeckoView, 1.5x, tile-color-{hue,hue-saturation,saturation}-on, both themes (#2239).
    // Read the white edges across the middle of the actual feature, in card coordinates.
    private fun ViewGroup.layOutTile(css: Float, width: Int, origin: Float = 0f): TileCardView {
        val card = generateSequence<View>(this) { it.parent as? View }.filterIsInstance<TileCardView>().single()
        card.layoutParams = HaGridLayout.LayoutParams(span = 12).apply {
            exactWidthCss = css
            originFraction = origin
        }
        card.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY))
        card.layout(0, 0, width, 300)
        return card
    }

    private fun View.leftIn(card: TileCardView) =
        android.graphics.Rect().also { card.offsetDescendantRectToMyCoords(this, it) }.left

    private fun View.columns(card: TileCardView, range: IntRange, matches: (Int) -> Boolean): List<Int> {
        val offset = leftIn(card)
        val pixels = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        draw(Canvas(pixels))
        return range.filter { it - offset in 0 until width && matches(pixels.getPixel(it - offset, height / 2)) }
            .also { pixels.recycle() }
    }

    private fun View.white(card: TileCardView, center: Int) = columns(card, center - 30..center + 30) {
        minOf(Color.red(it), Color.green(it), Color.blue(it)) > 228
    }

    private fun markerColumns(controls: String): List<List<Int>> =
        listOf(150f to 225, 324f to 486, 497.8f to 747, 672f to 1008).map { (css, width) ->
            val feature = tile(controls, gridColumns = 12, hs = listOf(30, 70))
            val card = feature.layOutTile(css, width)
            val axis = feature.getChildAt(0)
            val center = if (controls == "saturation") (axis.width * 0.7f).toInt() else axis.width / 2
            axis.white(card, axis.leftIn(card) + center)
        }

    private fun window(l: Int, r: Int) = listOf(l, l + 1, l + 2, r - 3, r - 2, r - 1)

    @Test @Config(sdk = [29, 34], qualifiers = "hdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun pairedHueUsesTheGridShareBeforeRoundingAndExcludesTheDivider() {
        // 746.7 px, inset 17.5, gap 48. The first column gets 331.85 px and the next loses a 1 px border.
        fun columns(pair: Int, center: Int): List<Int> {
            val feature = tile(gridColumns = 12, pair = pair)
            val card = feature.layOutTile(497.8f, 747)
            return feature.getChildAt(0).white(card, center)
        }
        assertEquals(window(171, 196), columns(1, 183))
        assertEquals(window(551, 576), columns(2, 564))
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        assertEquals(window(551, 576), columns(1, 563))
        assertEquals(window(170, 196), columns(2, 183))
    }

    @Test @Config(sdk = [29, 34], qualifiers = "hdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun pairedSaturationPaintsBothOuterCursorEdgesThroughTheWholeTile() {
        // At 497.8 CSS px Android starts the second slot at 399. HA starts it at 398.35.
        val edges = mutableListOf<Int>()
        for (rtl in listOf(false, true)) {
            HaLocale.set(FrontendLocale(language = if (rtl) "he" else "en"), notify = false)
            for (pair in 1..2) for (value in listOf(0, 100)) {
                val feature = tile("saturation", gridColumns = 12, hs = listOf(0, value), pair = pair)
                val card = feature.layOutTile(497.8f, 747)
                val bounds = android.graphics.Rect()
                card.offsetDescendantRectToMyCoords(feature, bounds)
                val pixels = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)
                card.draw(Canvas(pixels))
                val y = bounds.top + feature.height / 2
                val atLeft = (value == 0) != rtl
                val end = bounds.left + feature.width
                val xs = if (atLeft) bounds.left - 2..bounds.left + 4 else end + 1 downTo end - 5
                edges += xs.firstOrNull { pixels.getPixel(it, y) == Color.WHITE } ?: -1
                pixels.recycle()
            }
        }
        assertEquals(listOf(18, 348, 398, 728, 728, 397, 347, 18), edges)
    }

    @Test @Config(sdk = [29, 34], qualifiers = "hdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun spectrumStraddlesTheSelectedRedAtTheExactWindowCenter() {
        val feature = tile(gridColumns = 12, hs = listOf(0, 100))
        val card = feature.layOutTile(324f, 486)
        val hue = feature.getChildAt(0)
        // Center 243 lies between the samples at 242.5 and 243.5. Red has equal slopes either side.
        val left = hue.trackColor(242 - hue.leftIn(card))
        val right = hue.trackColor(243 - hue.leftIn(card))
        assertEquals(255, Color.red(left))
        assertEquals(255, Color.red(right))
        assertEquals(Color.blue(left), Color.green(right))
        assertTrue(Color.blue(left) in 1..2)
    }

    @Test @Config(qualifiers = "420dpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun squarePreviewTakesTheFullFractionalHeightBeforeTheWindowSnaps() {
        val feature = tile("hue_saturation", gridColumns = 12)
        val card = feature.layOutTile(324f, 851)
        // The 42 CSS px square takes 110.25 px. The window center is 354.375, half-width 22.05.
        assertEquals(709, feature.getChildAt(1).leftIn(card))
        val white = feature.getChildAt(0).white(card, 354)
        assertEquals(332, white.first())
        assertEquals(375, white.last())
    }

    @Test @Config(qualifiers = "hdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun mushroomTemplateUsesTheSameFractionalTrackAsATile() {
        val template = tile("hue_saturation", gridColumns = 12, template = true)
        assertEquals(window(320, 345), template.getChildAt(0).white(template.layOutTile(497.8f, 747), 333))
    }

    @Test @Config(qualifiers = "hdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun secondTileInAHorizontalStackKeepsItsHalfPixelOrigin() {
        // 150 CSS px less an 8 px gap leaves two 71 px tiles. The second starts at 118.5 device px.
        val second = tile()
        val card = second.layOutTile(71f, 106, -0.5f)
        assertEquals(window(40, 65), second.getChildAt(0).white(card, 53))
    }

    @Test @Config(qualifiers = "hdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun saturationBarReachesBothEndsAndMirrorsOnAHebrewPage() {
        fun bar(value: Int): List<Int> {
            val feature = tile("saturation", gridColumns = 12, hs = listOf(0, value))
            val card = feature.layOutTile(324f, 486)
            return feature.getChildAt(0).columns(card, 18..468) { Color.red(it) < 200 }
        }
        assertEquals((22..27).toList(), bar(0))
        assertEquals((458..463).toList(), bar(100))
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        assertEquals((153..158).toList(), bar(70))
    }

    @Test @Config(sdk = [29, 34], qualifiers = "hdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun hueWindowSnapsEachEdgeFromTheExactTrackCenter() {
        assertEquals(listOf(window(100, 125), window(230, 256), window(361, 386), window(491, 517)), markerColumns("hue"))
    }

    @Test @Config(sdk = [29, 34], qualifiers = "hdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun hueBesideThePreviewUsesTheExactRemainingTrack() {
        assertEquals(listOf(window(59, 85), window(190, 215), window(320, 345), window(451, 476)), markerColumns("hue_saturation"))
    }

    @Test @Config(sdk = [29, 34], qualifiers = "hdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun saturationCursorAndItsCenterBarSnapIndependently() {
        fun cursor(l: Int, bar: Int, r: Int) = (l until bar).toList() + (bar + 6 until r).toList()
        assertEquals(listOf(cursor(139, 144, 155), cursor(322, 327, 338), cursor(505, 510, 520), cursor(688, 692, 703)),
            markerColumns("saturation"))
    }

    @Test @Config(sdk = [29, 34], qualifiers = "hdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun hebrewPreviewReservesTheLeftSideBeforeSnappingTheWindow() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        assertEquals(listOf(window(140, 166), window(271, 296), window(401, 426), window(532, 557)),
            markerColumns("hue_saturation"))
    }

    @Test @Config(sdk = [29, 34], qualifiers = "hdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun hueWindowCastsItsShadowOutsideTheSelectedColor() {
        for (dark in listOf(true, false)) {
            val feature = tile("hue", gridColumns = 12, hs = listOf(30, 70), dark = dark)
            feature.layOutTile(497.8f, 747)
            val hue = feature.getChildAt(0)
            // Orange has red at full intensity. The dark edge belongs outside the white frame only.
            val pixels = Bitmap.createBitmap(hue.width, hue.height, Bitmap.Config.ARGB_8888)
            hue.draw(Canvas(pixels))
            val edge = (hue.width / 2 - 15..hue.width / 2).first { Color.blue(pixels.getPixel(it, hue.height / 2)) > 228 }
            assertTrue(Color.red(pixels.getPixel(edge - 1, hue.height / 2)) < 245)
            assertEquals(255, Color.red(pixels.getPixel(edge + 3, hue.height / 2)))
            pixels.recycle()
        }
    }

    @Test @Config(qualifiers = "hdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun memberHueStartsAtTheGridTrackAndItsWindowIsCenteredBetweenTheSnappedEnds() {
        val feature = tile(gridColumns = 12, inline = true, hs = listOf(210, 100))
        val card = generateSequence<View>(feature) { it.parent as? View }.filterIsInstance<TileCardView>().single()
        // The 532 CSS px member spans x=411..1209 in the 1.5x dialog. The fractional border gives
        // its container another half pixel on each side. HA draws the hue track from 834 to 1192.
        card.measure(View.MeasureSpec.makeMeasureSpec(798, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(84, View.MeasureSpec.EXACTLY))
        card.layout(0, 0, 798, 84)
        val hue = feature.getChildAt(0)
        val bounds = android.graphics.Rect(0, 0, hue.width, hue.height)
        card.offsetDescendantRectToMyCoords(hue, bounds)
        assertEquals(1192 - 411, bounds.right)
        assertEquals(834 - 411, bounds.left)
        assertEquals(358, hue.width)
        assertEquals(54, hue.height)
        // Two 2 CSS px white borders straddle the center of a 36 / 2.5 CSS px window.
        val pixels = Bitmap.createBitmap(hue.width, hue.height, Bitmap.Config.ARGB_8888)
        hue.draw(Canvas(pixels))
        val white = (hue.width / 2 - 14..hue.width / 2 + 14).filter {
            Color.red(pixels.getPixel(it, hue.height / 2)) > 228
        }
        assertEquals(listOf(168, 169, 170, 187, 188, 189), white)
    }

    @Test fun inlineMemberUsesTwoFeatureColumnsOnAFullWidthTile() {
        val hue = tile(gridColumns = 12, inline = true).getChildAt(0)
        hue.tap(270)
        // ha-tile-container.ts sets --feature-columns: 2 on the inline slot, so 90 px is 45 degrees.
        assertEquals("light.turn_on light.desk [15,63.5]", calls.single())
    }

    private fun View.trackColor(x: Int): Int {
        val pixels = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        draw(Canvas(pixels))
        return pixels.getPixel(x, height / 2).also { pixels.recycle() }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun missingHueEndsAtHalfLightnessAndDrawsNoCursor() {
        val sat = tile("saturation", hs = null).getChildAt(0)
        // HA's hsl(0 0% 50%), just inside the inset shadow.
        val c = sat.trackColor(sat.width - 8)
        assertTrue("expected the neutral gradient, got " + Color.red(c), Color.red(c) in 129..132)
        assertEquals(Color.red(c), Color.blue(c))
        assertEquals(Color.red(c), Color.green(c))
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun panningHueUpdatesTheSaturationPreviewUntilCancelled() {
        val row = tile("hue_saturation", hs = listOf(0, 100))
        row.size(414)
        val hue = row.getChildAt(0)
        val sat = row.getChildAt(1)
        val red = sat.trackColor(32)
        assertTrue(Color.red(red) > 240 && Color.green(red) < 80)
        hue.send(MotionEvent.ACTION_DOWN, 180)
        hue.send(MotionEvent.ACTION_MOVE, 60)
        val green = sat.trackColor(32)
        assertTrue(Color.green(green) > 240 && Color.red(green) < 80)
        hue.send(MotionEvent.ACTION_CANCEL, 60)
        assertEquals(red, sat.trackColor(32))
        assertTrue(calls.isEmpty())
    }

    @Test fun saturationAcceptsVerticalKeysAndCommitsOnRelease() {
        val sat = tile("saturation", hs = listOf(30, 50)).getChildAt(0)
        for (key in listOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN)) {
            val before = calls.size
            assertTrue(sat.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key)))
            assertEquals(before, calls.size)
            assertTrue(sat.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key)))
        }
        assertEquals(listOf("light.turn_on light.desk [30,51]", "light.turn_on light.desk [30,50]"), calls)
    }

    @Test fun hueLeavesVerticalDpadKeysForFocusNavigation() {
        val hue = tile(hs = listOf(0, 100)).getChildAt(0)
        for (key in listOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN)) {
            assertFalse(hue.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key)))
            assertFalse(hue.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key)))
        }
        assertEquals(0, hue.value())
        assertTrue(calls.isEmpty())
        val left = KeyEvent.KEYCODE_DPAD_LEFT
        assertTrue(hue.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, left)))
        assertTrue(hue.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, left)))
        assertEquals("light.turn_on light.desk [359,100]", calls.single())
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    // HA 2026.12's hui-light-color-card-feature has no `:dir(rtl)` rule on its saturation gradient: right to left,
    // the track stays white on the left while the value runs from the right (#3104).
    fun saturationTrackStaysToRightOnDecemberWhileTheTouchRunsFromTheRightAfterAnRtlChange() {
        version = "2026.12.4"
        val flags = activity.applicationInfo.flags
        try {
            activity.applicationInfo.flags = flags or ApplicationInfo.FLAG_SUPPORTS_RTL
            val row = tile("saturation", hs = listOf(0, 50))
            val sat = row.getChildAt(0)
            val white = sat.trackColor(8)
            val red = sat.trackColor(sat.width - 9)
            assertTrue(Color.green(white) > 240 && Color.green(red) < 15)
            row.layoutDirection = View.LAYOUT_DIRECTION_RTL
            row.size()
            assertEquals(white, sat.trackColor(8))
            assertEquals(red, sat.trackColor(sat.width - 9))
            sat.tap(0)
            sat.tap(sat.width)
            assertEquals(listOf("light.turn_on light.desk [0,100]", "light.turn_on light.desk [0,0]"), calls)
        } finally {
            activity.applicationInfo.flags = flags
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    // HA 2027.1's hui-light-color-card-feature flips both the saturation slider and its collapsed preview `to left` in RTL.
    fun saturationTrackAndPreviewFlipToLeftInRtlFromJanuary() {
        version = "2027.1.0"
        val flags = activity.applicationInfo.flags
        try {
            activity.applicationInfo.flags = flags or ApplicationInfo.FLAG_SUPPORTS_RTL
            val row = tile("saturation", hs = listOf(0, 50))
            val sat = row.getChildAt(0)
            assertTrue(Color.green(sat.trackColor(8)) > 240 && Color.green(sat.trackColor(sat.width - 9)) < 15)
            row.layoutDirection = View.LAYOUT_DIRECTION_RTL
            row.size()
            assertTrue("100% end on left is red in RTL", Color.green(sat.trackColor(8)) < 15)
            assertTrue("0% end on right is white in RTL", Color.green(sat.trackColor(sat.width - 9)) > 240)
            sat.tap(0)
            sat.tap(sat.width)
            assertEquals(listOf("light.turn_on light.desk [0,100]", "light.turn_on light.desk [0,0]"), calls)
        } finally {
            activity.applicationInfo.flags = flags
        }
        // Collapsed saturation preview also flips `to left` on a Hebrew (RTL) page.
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        val both = tile("hue_saturation", hs = listOf(0, 50))
        both.size(414)
        val preview = both.getChildAt(1)
        assertTrue("collapsed preview left is red in RTL", Color.green(preview.trackColor(6)) < 80)
        assertTrue("collapsed preview right is white in RTL", Color.green(preview.trackColor(preview.width - 7)) > 200)
    }

    @Test fun alternatingAxesUseThePendingColorUntilTheLightReports() {
        val row = tile("hue_saturation")
        row.size(414)
        val hue = row.getChildAt(0)
        val sat = row.getChildAt(1)
        hue.tap(240)
        sat.performClick()
        row.size(414)
        sat.tap(90)
        hue.performClick()
        row.size(414)
        hue.tap(180)
        assertEquals(listOf("[30,63.5]", "[30,25]", "[30,25]").map { "light.turn_on light.desk $it" }, calls)
        store.putLocal(store[id]!!.copy(attributes = store[id]!!.attributes + ("hs_color" to listOf(75, 40))))
        sat.performClick()
        row.size(414)
        sat.tap(180)
        assertEquals("light.turn_on light.desk [75,50]", calls.last())
    }

    @Test fun hueKeysWrapAndCommitOnRelease() {
        val hue = tile(hs = listOf(359, 100)).getChildAt(0)
        val right = KeyEvent.KEYCODE_DPAD_RIGHT
        assertTrue(hue.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, right)))
        assertTrue(calls.isEmpty())
        assertEquals(0, hue.value())
        assertTrue(hue.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, right)))
        assertEquals("light.turn_on light.desk [0,100]", calls.single())
    }
}

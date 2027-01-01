/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.BubbleCardView
import dev.glassworks.engine.vitro.cards.BubbleLook
import dev.glassworks.engine.vitro.cards.BubbleSubLayout
import dev.glassworks.engine.vitro.cards.BubbleTextLine
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardScope
import dev.glassworks.engine.vitro.ui.ExactTextClip
import dev.glassworks.engine.vitro.ui.HoldsStill
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * Bubble Card's name marquee where GeckoView puts it, at the device parity run's density (1.5x). Bubble's
 * `.scrolling-container` (`width: 100%; border-inline: 1px solid transparent; margin-inline: -1px`) has its border drawn
 * at one whole device px, so its content box, which clips the name and where the text starts, sits half a device px
 * left of the name's box. Measured on the emulator (2026-12-02, m-bubble-state-light-off at w150): the name's box is 60 to
 * 134 CSS px of the card, the scroll port 59.67 to 133.67, and the "d" of "Kitchen Pendant" has its middle 74.016 CSS px
 * from the text's start (133.683), just out. Android places the glyphs (#3079): its "d" sits 0.06 device px left of
 * Gecko's, which a flip at 1x doesn't show.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class BubbleMarqueeTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun context(store: EntityStore) = VitroCardContext(
        context = activity,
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

    @Test @Config(qualifiers = "mdpi") fun shortRowsAtMdpi() = shortRows()
    @Test @Config(qualifiers = "tvdpi") fun shortRowsAtTvdpi() = shortRows()
    @Test @Config(qualifiers = "hdpi") fun shortRowsAtHdpi() = shortRows()
    @Test @Config(qualifiers = "xhdpi") fun shortRowsAtXhdpi() = shortRows()
    @Test @Config(qualifiers = "420dpi") fun shortRowsAt420dpi() = shortRows()

    private fun shortRows() {
        val ctx = context(EntityStore())
        val json = """{"type":"custom:bubble-card","card_type":"button","card_layout":"large-2-rows","entity":"light.desk",
            "sub_button":[{"name":"Fan","show_name":true,"icon":"mdi:fan"},{"name":"Pump","show_name":true,"icon":"mdi:pump"},
                {"name":"21.4 °C","show_name":true,"icon":"mdi:thermometer"}]}"""
        val card = BubbleCardView(ctx, LovelaceParser.parseCard(JSONObject(json)))
        ShadowLooper.idleMainLooper()
        fun exact(px: Float) = View.MeasureSpec.makeMeasureSpec(kotlin.math.round(px).toInt(), View.MeasureSpec.EXACTLY)
        card.measure(exact(324 * ctx.dp), exact(56 * ctx.dp))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        val labels = card.subLayer!!.views.values.map { sub ->
            val line = (0 until sub.childCount).map { sub.getChildAt(it) }.filterIsInstance<BubbleTextLine>().single()
            line.holdStillAt(500L)
            assertNull(line.line, line.midScrollPieces())
            // The same label close to the half-CSS-pixel threshold on either side, even if both
            // boxes round to the same number of device pixels.
            fun shrink(by: Float) {
                val width = sub.naturalWidth() - by
                sub.exact(BubbleSubLayout.Box(0.87f, 0f, width, 20f))
                sub.measure(exact(width * ctx.dp), exact(20 * ctx.dp))
                sub.layout(0, 0, sub.measuredWidth, sub.measuredHeight)
            }
            val original = line.line
            line.setLine("$original · off")
            assertNull("no scrolling against the previous label's box", line.midScrollPieces())
            shrink(0f)
            assertNull("a wider label still fits after layout", line.midScrollPieces())
            line.setLine(original)
            shrink(0.45f)
            assertNull(line.line, line.midScrollPieces())
            shrink(0.55f)
            assertTrue(line.line, line.midScrollPieces() != null)
            line.line
        }
        assertEquals(listOf("Fan", "Pump", "21.4 °C"), labels)
    }

    /** m-bubble-state-light-off's card at [cssWidth] CSS px, laid out, and its name line: large, as Bubble lays it out in a sections view. */
    private fun nameAt(cssWidth: Int, name: String = "Kitchen Pendant", lookOnly: Boolean = false): Pair<BubbleCardView, BubbleTextLine> {
        val store = EntityStore().apply { putLocal(EntityState("light.k", "off", mapOf("friendly_name" to name))) }
        val json = """{"type": "custom:bubble-card", "card_type": "button", "button_type": "state", "entity": "light.k", "card_layout": "large"}"""
        val base = context(store)
        val ctx = if (lookOnly) VitroCardContext(base.session, base.scope.copy(beside = CardScope.Beside(null, null))) else base
        val card = BubbleCardView(ctx, LovelaceParser.parseCard(JSONObject(json)))
        ShadowLooper.idleMainLooper()
        val dp = activity.resources.displayMetrics.density
        card.measure(View.MeasureSpec.makeMeasureSpec((cssWidth * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec((56 * dp).toInt(), View.MeasureSpec.EXACTLY))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        fun walk(v: View): BubbleTextLine? {
            if (v is BubbleTextLine && v.wholeText.toString() == name) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))?.let { return it }
            return null
        }
        return card to walk(card)!!
    }

    private fun View.leftIn(root: View): Int {
        var x = 0
        var v: View = this
        while (v !== root) { x += v.left; v = v.parent as View }
        return x
    }

    @Test
    fun geckoDrawsAOnePxBorderAtWholeDevicePxRoundedDown() {
        // NS_ROUND_BORDER_TO_PIXELS: floor to whole device px, at least one. The margin stays 1 CSS px.
        assertEquals(0f, ExactTextClip.hairlineShift(1f), 0f)
        assertEquals(0.5f, ExactTextClip.hairlineShift(1.5f), 0f)
        assertEquals(0f, ExactTextClip.hairlineShift(2f), 0f)
        assertEquals(0.625f, ExactTextClip.hairlineShift(2.625f), 1e-6f)
        assertEquals(0f, ExactTextClip.hairlineShift(3f), 0f)
        // Under 1x the border is still a whole device px, wider than the CSS px the margin takes back.
        assertEquals(-0.25f, ExactTextClip.hairlineShift(0.75f), 0f)
    }

    @Test
    fun aScrollingNameStartsAndEndsWhereGeckosScrollPortDoes() {
        val (card, line) = nameAt(150)
        // The name's box, as HA's: 60 to 134 CSS px of the card (90 to 201 device px).
        assertEquals(90, line.leftIn(card))
        assertEquals(111, line.width)
        // Its text from half a device px further left, cut half a device px short of the box's right edge.
        assertEquals(-0.5f, line.textShiftPx, 0f)
        assertEquals(110.5f, line.clipRightPx!!, 0f)
        // Each char where the marquee draws it: Android's own layout, from the port's start.
        val l = line.layout
        assertEquals(-0.5f, line.drawnX(0)!!, 0f)
        for (i in 0..11) assertEquals("char $i", l.getPrimaryHorizontal(i) - 0.5f, line.drawnX(i)!!, 0.01f)
    }

    @Test
    fun aRightToLeftNameReadsFromTheRight() {
        val name = "\u05DE\u05E0\u05D5\u05E8\u05D4 \u05DE\u05E2\u05DC \u05D4\u05E9\u05D5\u05DC\u05D7\u05DF \u05D1\u05DE\u05D8\u05D1\u05D7"
        val (_, line) = nameAt(150, name)
        val n = name.length
        // Drawn from -0.5: its last char at the port's start, each char left of the one before it, edge to edge.
        assertEquals(-0.5f, line.drawnSpan(n - 1)!!.first, 0.01f)
        assertEquals(-0.5f, line.drawnX(n)!!, 0.01f)
        for (i in 0 until n - 1) assertEquals("char $i", line.drawnSpan(i + 1)!!.second, line.drawnSpan(i)!!.first, 0.01f)
        assertEquals("starts at its right edge", line.drawnSpan(0)!!.second, line.drawnX(0)!!, 0f)
    }

    @Test
    fun aMixedNameKeepsEachRunsOrder() {
        val latin = "Kitchen "
        val hebrew = "\u05DE\u05E0\u05D5\u05E8\u05D4 \u05DE\u05E2\u05DC \u05D4\u05E9\u05D5\u05DC\u05D7\u05DF"
        val name = latin + hebrew
        val (_, line) = nameAt(150, name)
        fun span(i: Int) = line.drawnSpan(i)!!
        // A Latin first char sets the line left to right: the Latin run from the port's start, edge to edge.
        assertEquals(-0.5f, span(0).first, 0.01f)
        for (i in 0 until latin.length - 1) assertEquals("latin $i", span(i).second, span(i + 1).first, 0.01f)
        // The Hebrew run right after it, read right to left: its last char next to the space, its first at the end.
        val last = name.length - 1
        assertEquals(span(latin.length - 1).second, span(last).first, 0.01f)
        for (i in latin.length until last) assertEquals("hebrew $i", span(i + 1).second, span(i).first, 0.01f)
        assertEquals(line.drawnX(name.length)!!, span(latin.length).second, 0.01f)
    }

    /**
     * bubble-card-climate-heating at 150 px: 74.12 CSS px of text in a box of 74, within the half px Bubble allows (`SCROLL_TOLERANCE`).
     * Android measures it a px wider, which had it scroll.
     */
    @Test
    fun aLineWithinHalfAPxOfItsBoxStandsStill() {
        val store = EntityStore().apply { putLocal(EntityState("climate.hall", "heat", mapOf("friendly_name" to "Hall", "current_temperature" to 19.5, "hvac_action" to "heating"))) }
        val card = BubbleCardView(context(store), LovelaceParser.parseCard(JSONObject("""{"type": "custom:bubble-card", "card_type": "button", "button_type": "state", "entity": "climate.hall", "card_layout": "large"}""")))
        ShadowLooper.idleMainLooper()
        val line = dev.glassworks.engine.vitro.parity.ParityViews.all(card).filterIsInstance<BubbleTextLine>().first { "19.5" in it.wholeText }
        line.setLine("Heat • 19.5 °C")
        // The narrowest box that holds it by Bubble's rule, and the widest that doesn't.
        val exact = line.naturalWidth()
        val fits = kotlin.math.ceil(exact - 0.75f).toInt()
        assertTrue("Android's own width is past it: ${line.paint.measureText(line.text.toString())}, $exact in $fits", line.paint.measureText(line.text.toString()) > fits + 0.75f)
        fun scrolls(width: Int): Boolean {
            line.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(27, View.MeasureSpec.EXACTLY))
            line.layout(0, 0, width, 27)
            return line.clipRightPx != null
        }
        assertFalse(scrolls(fits))
        assertTrue(scrolls(fits - 1))
    }

    @Test
    fun aNameThatFitsIsDrawnAsItsBoxSays() {
        val (_, line) = nameAt(498)
        assertEquals(0f, line.textShiftPx, 0f)
        assertNull(line.clipRightPx)
        assertNull(line.drawnX(0))
    }

    @Test
    fun theScrollMaskFadesEvenWhenItsCssStopsMeetOrCross() {
        val metrics = activity.resources.displayMetrics
        val original = metrics.density
        try {
            for (density in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
                metrics.density = density
                for (name in listOf("Hall lamp over the table", "מנורה מעל השולחן")) {
                    val line = BubbleTextLine(context(EntityStore()), 13f, 600, scrolling = true)
                    line.setLine(name)
                    line.holdStill()
                    for (css in listOf(4, 12, 17, 18, 19, 60)) checkMask(line, css, density)
                }
            }
        } finally {
            metrics.density = original
        }
    }

    private fun checkMask(line: BubbleTextLine, css: Int, density: Float) {
        // Bubble 3.4.3 base-card/styles.css measures its gradient over the border box.
        val span = Math.round(css * density)
        val width = span - 2 * density.toInt()
        val height = Math.round(18 * density)
        line.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        line.layout(0, 0, width, height)
        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        // Solid ink reveals the mask at every column, independent of glyph shapes and font hinting.
        var painted = false
        line.draw(object : Canvas(image) {
            override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
                if (painted) return
                painted = true
                if (paint.shader != null) {
                    drawRect(0f, 0f, width.toFloat(), height.toFloat(), Paint(paint).apply { alpha = 255 })
                } else {
                    drawColor(-1)
                }
            }
        })
        for (x in 0 until width - 1) {
            val at = (x + 0.5f) / density + 1f
            val end = span / density - 1f
            val alpha = when {
                at < 9f -> (at - 1f) / 8f
                at <= end - 8f -> 1f
                else -> (end - at) / minOf(8f, end - 9f)
            }
            assertEquals("width $css at $density, x=$x", alpha * 255f, (image.getPixel(x, height / 2) ushr 24).toFloat(), 2f)
        }
    }

    @Test fun theSecondLetterDoesNotJumpWhenSpacedTextStartsScrolling() {
        val look = BubbleLook.TextLook(20f, 400, 1f, -1, 0.6f, null)
        val line = BubbleTextLine(context(EntityStore()), look, scrolling = true, lineHeight = 28f, spills = false)
        line.setLine("HHHHHH")
        line.holdStill()
        fun secondLetter(width: Int): Int {
            val height = (28 * dp).toInt()
            line.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            line.layout(0, 0, width, height)
            val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            line.draw(Canvas(image))
            return ((21 * dp).toInt() until width).first { x ->
                (0 until height).any { y -> image.getPixel(x, y) ushr 24 > 96 }
            }
        }
        val standing = secondLetter(350)
        val scrolling = secondLetter(150)
        assertEquals(standing.toDouble(), scrolling.toDouble(), 1.0)
    }

    @Test
    fun theMarqueeHeldStillDrawsTheSameFrameAsTimePasses() {
        val (_, line) = nameAt(150)
        fun frame(): Bitmap = Bitmap.createBitmap(line.width, line.height, Bitmap.Config.ARGB_8888).also { line.draw(Canvas(it)) }
        (line as HoldsStill).holdStill()
        val a = frame()
        ShadowLooper.idleMainLooper(3, TimeUnit.SECONDS)
        android.os.SystemClock.sleep(50)
        val b = frame()
        assertTrue("held, the marquee doesn't move", a.sameAs(b))
        // And it isn't blank: the text is drawn from the port's start.
        assertFalse("the name is drawn", a.sameAs(Bitmap.createBitmap(line.width, line.height, Bitmap.Config.ARGB_8888)))
    }

    // ---- How fast it goes: Bubble's `flush`, `writeText` and `formatDuration` (text-scrolling.js, v3.4.3)

    private val dp get() = activity.resources.displayMetrics.density

    /** The separator with its margins, px. */
    private fun BubbleTextLine.separator() = overflowWidth() / 2 + 0.5f - naturalWidth()

    private fun BubbleTextLine.drawn(): Float {
        draw(Canvas(Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)))
        return drawnX(0)!! + 0.5f
    }

    private fun BubbleTextLine.widen(px: Int) {
        measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        layout(left, top, left + px, bottom)
    }

    /** Where Bubble has the text [ms] into an animation whose loop was timed by [timedBy] px of content. */
    private fun BubbleTextLine.bubble(ms: Long, timedBy: Float): Float {
        val duration = java.math.BigDecimal(maxOf(1.0, timedBy / dp / 16.0)).setScale(2, java.math.RoundingMode.HALF_UP).toDouble() * 1000
        return (-(ms % duration) / duration * (paint.measureText(text.toString()) + separator())).toFloat()
    }

    private fun pass(ms: Long) = android.os.SystemClock.sleep(ms)

    @Test
    fun theFirstLoopIsTimedByTheTextAlone() {
        val (_, line) = nameAt(150)
        assertEquals(0f, line.drawn(), 0f)
        pass(2000)
        assertEquals(line.bubble(2000, line.naturalWidth()), line.drawn(), 0.05f)
        assertTrue("faster than 16 CSS px a second", line.drawn() < -2 * 16 * dp * 1.05f)
        // Laid out and drawn again as it is, it stays that way.
        line.widen(line.width)
        assertEquals(line.bubble(2000, line.naturalWidth()), line.drawn(), 0.05f)
    }

    @Test
    fun aNewTextIsTimedWithItsSeparatorOnTheSameClock() {
        val (_, line) = nameAt(150)
        line.drawn()
        pass(9000)
        line.setLine("Kitchen Pendant over the island")
        assertEquals(line.bubble(9000, line.naturalWidth() + line.separator()), line.drawn(), 0.05f)
        pass(1000)
        assertEquals(line.bubble(10000, line.naturalWidth() + line.separator()), line.drawn(), 0.05f)
    }

    @Test
    fun aNewWidthIsTimedWithTheSeparatorAndJumpsAsBubbleDoes() {
        val (_, line) = nameAt(150)
        line.drawn()
        pass(4000)
        val before = line.drawn()
        line.widen(line.width - 6)
        assertEquals(line.bubble(4000, line.naturalWidth() + line.separator()), line.drawn(), 0.05f)
        assertTrue("back a little: the clock runs on in a longer loop", line.drawn() > before + 1f)
    }

    @Test
    fun aTextChangedBeforeItsFirstFrameIsStillTheFirstLoop() {
        val (_, line) = nameAt(150)
        line.setLine("Kitchen Pendant over the island")
        line.drawn()
        pass(3000)
        assertEquals(line.bubble(3000, line.naturalWidth()), line.drawn(), 0.05f)
    }

    @Test
    fun aScrollingLineStopsOnceItsTextAndSeparatorFit() {
        val (_, line) = nameAt(150)
        val between = (line.naturalWidth() + line.separator() / 2).toInt()
        line.drawn()
        line.widen(between)
        assertTrue("the text alone would fit, with the separator it doesn't", line.clipRightPx != null)
        line.widen((line.naturalWidth() + line.separator()).toInt() + 1)
        assertNull(line.clipRightPx)
        line.widen(between)
        assertNull("standing still, it goes by its text alone", line.clipRightPx)
        // Too narrow again, it starts over, with a first loop.
        line.widen(100)
        assertEquals(0f, line.drawn(), 0f)
        pass(2000)
        assertEquals(line.bubble(2000, line.naturalWidth()), line.drawn(), 0.05f)
    }

    @Test
    fun aHiddenLineStartsOverWhenItsBack() {
        val (_, line) = nameAt(150)
        line.drawn()
        line.widen(line.width - 6)
        pass(2000)
        line.drawn()
        line.shown = false
        line.shown = true
        assertEquals(0f, line.drawn(), 0f)
        pass(2000)
        assertEquals(line.bubble(2000, line.naturalWidth()), line.drawn(), 0.05f)
    }

    @Test
    fun aShortTextTakesAtLeastASecond() {
        val (_, line) = nameAt(150, "Hi")
        line.widen(6)
        line.drawn()
        pass(500)
        assertEquals(-(line.paint.measureText("Hi") + line.separator()) / 2, line.drawn(), 0.05f)
    }

    @Test
    fun heldPartwayItReportsWhereItDraws() {
        val (_, line) = nameAt(150)
        (line as HoldsStill).holdStillAt(12900)
        val x = line.drawn()
        assertEquals(line.bubble(12900, line.naturalWidth()), x, 0.05f)
        assertEquals(x - 0.5f, line.midScrollPieces()!!.first().originX, 0.001f)
    }

    /** A canvas that records each text it is asked to draw, and each run drawn on its own. */
    private class RecordingCanvas(bitmap: Bitmap) : Canvas(bitmap) {
        val texts = mutableListOf<String>()
        var runs = 0
        override fun drawTextRun(text: CharSequence, start: Int, end: Int, contextStart: Int, contextEnd: Int, x: Float, y: Float, isRtl: Boolean, paint: Paint) {
            runs++
            super.drawTextRun(text, start, end, contextStart, contextEnd, x, y, isRtl, paint)
        }

        override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
            texts += text
            super.drawText(text, x, y, paint)
        }
    }

    @Test
    fun theMarqueeDrawsEachCopyOfTheNameWhole() {
        val names = listOf(
            "Kitchen Pendant",
            "Kitchen \uD83C\uDF73 Pendant lamp over the island",
            "Cafe\u0301 Pende\u0301nt lamp over the island",
            "\u0645\u0635\u0628\u0627\u062D \u0627\u0644\u0645\u0637\u0628\u062E \u0627\u0644\u0631\u0626\u064A\u0633\u064A",
            "\u041A\u0443\u0445\u043D\u044F \u043B\u0430\u043C\u043F\u0430 \u0432\u0435\u0440\u0445\u043D\u044F\u044F",
        )
        for (name in names) {
            val (_, line) = nameAt(150, name)
            (line as HoldsStill).holdStill()
            val canvas = RecordingCanvas(Bitmap.createBitmap(line.width, line.height, Bitmap.Config.ARGB_8888))
            line.draw(canvas)
            assertEquals(name, 0, canvas.runs)
            assertEquals(name, 2, canvas.texts.count { it == name })
        }
    }

    @Test
    fun scrollingMarqueeRespectsPausedAndAnimatorScale() {
        val prevScale = dev.glassworks.engine.vitro.cards.AnimatorScale.reader
        try {
            dev.glassworks.engine.vitro.cards.AnimatorScale.reader = { 1f }
            val (card, line) = nameAt(150)
            val root = android.widget.FrameLayout(activity).apply {
                addView(card, android.widget.FrameLayout.LayoutParams(card.width, card.height))
            }
            activity.setContentView(root)
            showWindow(root)
            root.measure(View.MeasureSpec.makeMeasureSpec(card.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(card.height, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, card.width, card.height)

            line.drawn()
            assertTrue("runs when attached and visible", line.running)

            hideWindow(root)
            assertFalse("stops without another draw when the window hides", line.running)
            assertFalse(line.watchingScroll)
            showWindow(root)
            line.drawn()
            assertTrue(line.running)

            card.setViewHidden(true)
            line.drawn()
            assertFalse("stops while card is paused", line.running)

            card.setViewHidden(false)
            line.drawn()
            assertTrue("resumes when card is unpaused", line.running)

            // "Remove animations" can change while the dashboard stays on screen.
            fun scale(value: Float) {
                dev.glassworks.engine.vitro.cards.AnimatorScale.reader = { value }
                activity.contentResolver.notifyChange(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), null)
                ShadowLooper.idleMainLooper()
            }
            scale(0f)
            line.drawn()
            assertFalse("stops when animations are disabled", line.running)
            assertFalse(line.watchingScroll)

            scale(1f)
            line.drawn()
            assertTrue("runs again when animations are enabled", line.running)

            // Visible marquee keeps running even past Attention.AWAY_MS (matches Bubble Card in HA).
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(dev.glassworks.engine.vitro.ui.Attention.AWAY_MS + 1_000))
            line.drawn()
            assertTrue("stays running while visible even without recent touch", line.running)

            // Host pause persists across resume() (e.g. media/sub-button lines without a custom paused callback).
            line.setHostPaused(true)
            line.resume()
            line.drawn()
            assertFalse("host pause stays active until explicitly unpaused", line.running)
            assertFalse("host-paused marquee keeps scroll listener detached", line.watchingScroll)
            line.setHostPaused(false)
            line.drawn()
            assertTrue("resumes when host pause clears", line.running)

            root.removeView(card)
            assertFalse("stops on detach", line.running)
        } finally {
            dev.glassworks.engine.vitro.cards.AnimatorScale.reader = prevScale
        }
    }

    @Test
    fun visibleScreensaverLabelScrollsEvenWithoutTouchControls() {
        val (card, line) = nameAt(150, "Kitchen Pendant over the island", lookOnly = true)
        activity.setContentView(card)
        showWindow(card)
        line.drawn()
        assertTrue(line.running)
    }

    @Test
    fun monochromeMarqueeAvoidsSaveLayerWhileEmojiKeepsIt() {
        class LayerSpyCanvas(bitmap: Bitmap) : Canvas(bitmap) {
            var layers = 0
            override fun saveLayer(left: Float, top: Float, right: Float, bottom: Float, paint: Paint?): Int {
                layers++
                return super.saveLayer(left, top, right, bottom, paint)
            }
        }
        val (_, plain) = nameAt(150, "Kitchen Pendant over the island")
        (plain as HoldsStill).holdStill()
        val plainSpy = LayerSpyCanvas(Bitmap.createBitmap(plain.width, plain.height, Bitmap.Config.ARGB_8888))
        plain.draw(plainSpy)
        assertEquals("monochrome marquee fades via shader without saveLayer", 0, plainSpy.layers)
        assertNull("does not leak shader onto TextView paint", plain.paint.shader)

        val (_, emoji) = nameAt(150, "Kitchen \uD83C\uDF73 Pendant lamp over the island")
        (emoji as HoldsStill).holdStill()
        val emojiSpy = LayerSpyCanvas(Bitmap.createBitmap(emoji.width, emoji.height, Bitmap.Config.ARGB_8888))
        emoji.draw(emojiSpy)
        assertEquals("emoji marquee falls back to saveLayer to fade color glyphs", 1, emojiSpy.layers)

        for (bmpEmoji in listOf(
            "Kitchen \u231A Pendant lamp over the island",
            "Kitchen \u23F0 Pendant lamp over the island",
            "Kitchen \u2B50 Pendant lamp over the island",
            "Kitchen \u2B55 Pendant lamp over the island",
        )) {
            val (_, line) = nameAt(150, bmpEmoji)
            (line as HoldsStill).holdStill()
            val spy = LayerSpyCanvas(Bitmap.createBitmap(line.width, line.height, Bitmap.Config.ARGB_8888))
            line.draw(spy)
            assertEquals("BMP default-color emoji falls back to saveLayer: $bmpEmoji", 1, spy.layers)
        }
    }

    @Test
    fun nonOverflowingAndCoveredMarqueesDetachScrollListeners() {
        val prevScale = dev.glassworks.engine.vitro.cards.AnimatorScale.reader
        try {
            dev.glassworks.engine.vitro.cards.AnimatorScale.reader = { 1f }

            val (shortCard, shortLine) = nameAt(300, "Desk")
            val (longCard, longLine) = nameAt(150, "Kitchen Pendant over the island")
            val root = android.widget.LinearLayout(activity).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                addView(shortCard, android.widget.LinearLayout.LayoutParams(shortCard.width, shortCard.height))
                addView(longCard, android.widget.LinearLayout.LayoutParams(longCard.width, longCard.height))
            }
            activity.setContentView(root)
            showWindow(root)
            root.measure(View.MeasureSpec.makeMeasureSpec(450, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 450, 300)

            shortLine.draw(Canvas(Bitmap.createBitmap(shortLine.width, shortLine.height, Bitmap.Config.ARGB_8888)))
            assertFalse("short non-overflowing line registers no scroll listener", shortLine.watchingScroll)

            longLine.drawn()
            assertTrue("overflowing marquee registers scroll listener while visible", longLine.watchingScroll)

            longCard.setViewHidden(true)
            assertFalse("hidden marquee detaches scroll listener", longLine.watchingScroll)

            longCard.setViewHidden(false)
            assertTrue("shown marquee re-attaches scroll listener", longLine.watchingScroll)

            root.removeAllViews()
            assertFalse("detached marquee cleans up scroll listener", longLine.watchingScroll)
        } finally {
            dev.glassworks.engine.vitro.cards.AnimatorScale.reader = prevScale
        }
    }

    @Test
    fun offScreenMarqueeRefreshesVisibilityOnAttachAndStopsRequestingFrames() {
        val prevScale = dev.glassworks.engine.vitro.cards.AnimatorScale.reader
        try {
            dev.glassworks.engine.vitro.cards.AnimatorScale.reader = { 1f }
            val (card, line) = nameAt(150, "Kitchen Pendant over the island")
            val content = android.widget.LinearLayout(activity).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                addView(View(activity), android.widget.LinearLayout.LayoutParams(card.width, 600))
                addView(card, android.widget.LinearLayout.LayoutParams(card.width, card.height))
            }
            val scroller = android.widget.ScrollView(activity).apply {
                addView(content, android.widget.FrameLayout.LayoutParams(card.width, android.widget.FrameLayout.LayoutParams.WRAP_CONTENT))
            }
            activity.setContentView(scroller)
            showWindow(scroller)
            scroller.measure(
                View.MeasureSpec.makeMeasureSpec(card.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
            )
            scroller.layout(0, 0, card.width, 200)

            // Draw the marquee while it sits below the ScrollView viewport (e.g. inside ViewportCull's buffer band).
            line.drawn()
            assertFalse("off-screen marquee stops requesting frames when watcher attaches during draw", line.running)
        } finally {
            dev.glassworks.engine.vitro.cards.AnimatorScale.reader = prevScale
        }
    }

    @Test
    fun bubbleBackgroundAndMdiIconAvoidOverlappingSaveLayer() {
        val store = EntityStore().apply { putLocal(EntityState("light.k", "on", mapOf("friendly_name" to "Lamp"))) }
        val card = BubbleCardView(context(store), LovelaceParser.parseCard(JSONObject("""{"type": "custom:bubble-card", "card_type": "button", "button_type": "switch", "entity": "light.k"}""")))
        ShadowLooper.idleMainLooper()
        assertFalse("Bubble background layer does not trigger alpha saveLayer at rest", card.buttonTarget!!.hasOverlappingRendering())
        card.buttonTarget!!.isPressed = true
        assertTrue("Pressed Bubble background layer keeps overlapping group alpha for ripple", card.buttonTarget!!.hasOverlappingRendering())
        val icon = dev.glassworks.engine.vitro.parity.ParityViews.all(card).filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().first()
        assertFalse("Filled MDI path icon does not trigger alpha saveLayer", icon.hasOverlappingRendering())
    }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.BubbleCardView
import dev.glassworks.engine.vitro.cards.BubbleTextLine
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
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
 * from the text's start (133.683), just out: HA's page reads "Kitchen Pen", and Vitro read "Kitchen Pend".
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

    /** m-bubble-state-light-off's card at [cssWidth] CSS px, laid out, and its name line: large, as Bubble lays it out in a sections view. */
    private fun nameAt(cssWidth: Int, name: String = "Kitchen Pendant"): Pair<BubbleCardView, BubbleTextLine> {
        val store = EntityStore().apply { putLocal(EntityState("light.k", "off", mapOf("friendly_name" to name))) }
        val json = """{"type": "custom:bubble-card", "card_type": "button", "button_type": "state", "entity": "light.k", "card_layout": "large"}"""
        val card = BubbleCardView(context(store), LovelaceParser.parseCard(JSONObject(json)))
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
        // The glyphs where Gecko places them: Gecko's advances put the "d" (chars 11 to 12) with its middle 111.025
        // device px from the text's start, as HA's page measured it (111.024); Android's own layout put it at 110.963,
        // inside the edge at 111.0. Drawn from -0.5, its middle is past the port's edge at 110.5, the "n" before it inside.
        fun mid(i: Int) = (line.drawnX(i)!! + line.drawnX(i + 1)!!) / 2f
        assertEquals(-0.5f, line.drawnX(0)!!, 0f)
        assertEquals(111.025f - 0.5f, mid(11), 0.01f)
        assertTrue("the d is cut: ${mid(11)}", mid(11) > line.clipRightPx!!)
        assertTrue("the n shows: ${mid(10)}", mid(10) < line.clipRightPx!!)
        // Android's own advances would have kept it.
        val l = line.layout
        assertTrue((l.getPrimaryHorizontal(11) + l.getPrimaryHorizontal(12)) / 2f + line.textShiftPx < line.clipRightPx!!)
    }

    @Test
    fun aNameThatFitsIsDrawnAsItsBoxSays() {
        val (_, line) = nameAt(498)
        assertEquals(0f, line.textShiftPx, 0f)
        assertNull(line.clipRightPx)
        assertNull(line.drawnX(0))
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

    /** A canvas that records the text it is asked to draw, each call as (start, end, x). */
    private class RecordingCanvas(bitmap: Bitmap) : Canvas(bitmap) {
        val runs = mutableListOf<Triple<Int, Int, Float>>()
        var wholeCalls = 0
        override fun drawTextRun(text: CharSequence, start: Int, end: Int, contextStart: Int, contextEnd: Int, x: Float, y: Float, isRtl: Boolean, paint: Paint) {
            runs += Triple(start, end, x)
            super.drawTextRun(text, start, end, contextStart, contextEnd, x, y, isRtl, paint)
        }

        override fun drawText(text: String, start: Int, end: Int, x: Float, y: Float, paint: Paint) {
            wholeCalls++
            super.drawText(text, start, end, x, y, paint)
        }
    }

    private fun marqueeBitmap(line: BubbleTextLine, name: String): Pair<Bitmap, RecordingCanvas> {
        val bmp = Bitmap.createBitmap(600, 60, Bitmap.Config.ARGB_8888)
        val canvas = RecordingCanvas(bmp)
        val p = Paint(line.paint).apply { color = Color.WHITE }
        line.drawGecko(canvas, name, 10f, 40f, p)
        return bmp to canvas
    }

    private fun wholeBitmap(line: BubbleTextLine, name: String): Bitmap {
        val bmp = Bitmap.createBitmap(600, 60, Bitmap.Config.ARGB_8888)
        val p = Paint(line.paint).apply { color = Color.WHITE }
        Canvas(bmp).drawText(name, 0, name.length, 10f, 40f, p)
        return bmp
    }

    @Test
    fun aLatinNameIsDrawnInFewRunsEachAtGeckosPlace() {
        val (_, line) = nameAt(150)
        val name = "Kitchen Pendant"
        val (bmp, canvas) = marqueeBitmap(line, name)
        assertEquals("no whole-string fallback", 0, canvas.wholeCalls)
        assertTrue("fewer calls than chars: ${canvas.runs}", canvas.runs.size in 1 until name.length / 2)
        // The runs tile the text, and each starts where Gecko's advances put its first char (drawnX is from -0.5 of the port).
        var next = 0
        for ((start, end, x) in canvas.runs) {
            assertEquals(next, start)
            assertEquals(line.drawnX(start)!! + 0.5f + 10f, x, 1e-3f)
            next = end
        }
        assertEquals(name.length, next)
        assertFalse(bmp.sameAs(Bitmap.createBitmap(600, 60, Bitmap.Config.ARGB_8888)))
    }

    @Test
    fun anEmojiNameDrawsAsOneTextNotASurrogateAtATime() {
        val name = "Kitchen \uD83C\uDF73 Pendant lamp over the island"
        val (_, line) = nameAt(150, name)
        val (bmp, canvas) = marqueeBitmap(line, name)
        assertTrue(canvas.runs.isEmpty())
        assertEquals(1, canvas.wholeCalls)
        assertTrue(bmp.sameAs(wholeBitmap(line, name)))
    }

    @Test
    fun aDecomposedAccentStaysOnItsLetter() {
        val name = "Cafe\u0301 Pende\u0301nt lamp over the island"
        val (_, line) = nameAt(150, name)
        val (bmp, canvas) = marqueeBitmap(line, name)
        assertTrue(canvas.runs.isEmpty())
        assertEquals(1, canvas.wholeCalls)
        assertTrue(bmp.sameAs(wholeBitmap(line, name)))
    }

    @Test
    fun anArabicNameKeepsItsJoining() {
        val name = "\u0645\u0635\u0628\u0627\u062D \u0627\u0644\u0645\u0637\u0628\u062E \u0627\u0644\u0631\u0626\u064A\u0633\u064A"
        val (_, line) = nameAt(150, name)
        val (bmp, canvas) = marqueeBitmap(line, name)
        assertTrue(canvas.runs.isEmpty())
        assertEquals(1, canvas.wholeCalls)
        assertTrue(bmp.sameAs(wholeBitmap(line, name)))
    }

    @Test
    fun otherLatinGreekAndCyrillicNamesStillDrawInRuns() {
        for (name in listOf("Wohnzimmer Stehlampe", "\u041A\u0443\u0445\u043D\u044F \u043B\u0430\u043C\u043F\u0430 \u0432\u0435\u0440\u0445\u043D\u044F\u044F", "\u039A\u03BF\u03C5\u03B6\u03AF\u03BD\u03B1 \u03C6\u03C9\u03C4\u03B9\u03C3\u03BC\u03CC\u03C2")) {
            val (_, line) = nameAt(150, name)
            val (_, canvas) = marqueeBitmap(line, name)
            assertEquals(name, 0, canvas.wholeCalls)
            assertEquals(name, name.length, canvas.runs.last().second)
            assertTrue(name, canvas.runs.size < name.length)
        }
    }
}

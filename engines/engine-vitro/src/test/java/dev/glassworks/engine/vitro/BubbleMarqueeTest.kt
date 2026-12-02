/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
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
}

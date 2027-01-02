/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.HaRipple
import dev.glassworks.engine.vitro.cards.applyCardRipple
import dev.glassworks.engine.vitro.cards.buttonCardPress
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** A pressed card shows a wave in its own color at 12 %, as Home Assistant's `ha-ripple` does (#3872). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29, 34], qualifiers = "w900dp-h900dp-mdpi")
class PressColorTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    @Test @Config(sdk = [26, 34])
    fun detachingAViewFinishesItsRippleWithoutCreatingOne() {
        val view = View(activity)
        activity.setContentView(view)
        val wrapper = HaRipple(0f, false)
        view.foreground = wrapper
        view.jumpDrawablesToCurrentState()
        assertNull(wrapper.drawable)

        val wave = object : ColorDrawable() {
            var finished = false
            override fun jumpToCurrentState() { finished = true }
        }
        wrapper.drawable = wave
        activity.setContentView(View(activity))
        assertTrue("the detached foreground must stop its animation", wave.finished)
    }

    private fun light(state: String, vararg rgb: Int) = store.putLocal(EntityState("light.a", state,
        if (rgb.isEmpty()) mapOf("friendly_name" to "Lamp") else mapOf("friendly_name" to "Lamp", "rgb_color" to rgb.toList())))

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

    /** The view of [card] that takes the press, on a page of its own. */
    private fun pressed(card: String): View? {
        val vv = VitroView(activity, store, Color.BLACK).apply { holdFirstBuildForStatesMs = 0; useTestSession(accessToken = { FakeHaServer.TOKEN }) }
        activity.setContentView(FrameLayout(activity).apply { addView(vv, FrameLayout.LayoutParams(900, 900)) })
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"cards": [$card]}]}""")), null)
        settle()
        return all(vv).firstOrNull { it.isShown && it.foreground is HaRipple }
    }

    /** What the wave paints with, once a finger lands: its color and its alpha in whole percents. */
    private fun wave(v: View): Pair<Int, Int> {
        val ripple = v.foreground as HaRipple
        assertNull("nothing is asked before the press", ripple.lastColor)
        v.isPressed = true
        val c = ripple.lastColor!!
        v.isPressed = false
        return (c and 0xFFFFFF) to Math.round(Color.alpha(c) * 100f / 255f)
    }

    private fun waveOf(card: String) = wave(pressed(card)!!)

    @Test fun eachCardHasItsOwnColor() {
        light("on")
        val red = 0xF44336
        assertEquals("tile", red to 12, waveOf("""{"type": "tile", "entity": "light.a", "color": "red"}"""))
        assertEquals("button", red to 12, waveOf("""{"type": "button", "entity": "light.a", "color": "red"}"""))
        assertEquals("button-card", 0x112233 to 12, waveOf("""{"type": "custom:button-card", "entity": "light.a", "color": "#112233"}"""))
        assertEquals("its own ripple", 0x445566 to 50, waveOf("""{"type": "custom:button-card", "entity": "light.a", "color": "#112233",
            "styles": {"card": [{"--button-card-ripple-color": "#445566"}, {"--button-card-ripple-pressed-opacity": 0.5}]}}"""))
        assertEquals("heading button", red to 12, waveOf("""{"type": "heading", "heading": "Hall", "badges": [{"type": "button", "text": "Go", "color": "red", "tap_action": {"action": "toggle"}}]}"""))
    }

    @Test fun aCardThatDoesNothingShowsNone() {
        light("on")
        assertNull(pressed("""{"type": "tile", "entity": "light.a", "tap_action": {"action": "none"}, "icon_tap_action": {"action": "none"}}"""))
        assertNull(pressed("""{"type": "markdown", "content": "Hi"}"""))
    }

    /** The color is the card's at that press, and a state that comes in between makes nothing. */
    @Test fun aPressTakesTheColorOfThatMoment() {
        light("off")
        val tile = pressed("""{"type": "tile", "entity": "light.a", "color": "red"}""")!!
        val off = wave(tile)
        light("on"); settle()
        val ripple = tile.foreground as HaRipple
        assertEquals("not before the next press", off.first, ripple.lastColor!! and 0xFFFFFF)
        tile.isPressed = true
        assertEquals(0xF44336, ripple.lastColor!! and 0xFFFFFF)
    }

    @Test fun aDrawnWaveHasTheColor() {
        val v = View(activity).apply { isClickable = true; applyCardRipple(this, 0f, true) { 0x80FF0000.toInt() } }
        activity.setContentView(v, ViewGroup.LayoutParams(200, 100)); settle()
        v.drawableHotspotChanged(100f, 50f)
        v.isPressed = true
        settle()
        val bmp = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }
        v.draw(Canvas(bmp))
        val c = bmp.getPixel(100, 50)
        assertEquals("red alone", 0, Color.green(c) + Color.blue(c))
    }

    @Test fun aFilledButtonCardFallsBackToThePageColor() {
        val hex = { c: String, _: Map<String, String> -> Color.parseColor(c) }
        assertEquals(0x1F777777, buttonCardPress(emptyMap(), 0xFF777777.toInt(), hex))
        assertEquals(0x1F00FF00, buttonCardPress(mapOf("button-card-ripple-pressed-color" to "#00FF00"), 0xFF777777.toInt(), hex))
    }
}

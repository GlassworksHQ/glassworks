/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.HaRowSlider
import dev.glassworks.engine.vitro.cards.HaSwitchView
import dev.glassworks.engine.vitro.compat.VitroSupport
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import kotlin.math.abs

/** The sizes, shadows and colors a theme gives the switches and sliders in rows, at the places Home Assistant 2026.12's page has them (#3878). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThemeSwitchesTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    private fun context(vars: Map<String, String>) = testContext(
        activity, theme = ThemeResolver.resolve(ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("T", JSONObject(vars))).put("default_theme", "T")), true, "T"),
    )

    /** [v] in the middle of a page with [ROOM] px free on every side. */
    private fun drawn(v: View, w: Int = 0, h: Int = 0): Bitmap {
        fun spec(n: Int) = View.MeasureSpec.makeMeasureSpec(n, if (n > 0) View.MeasureSpec.EXACTLY else View.MeasureSpec.UNSPECIFIED)
        v.measure(spec(w), spec(h))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        return Bitmap.createBitmap(v.width + 2 * ROOM, v.height + 2 * ROOM, Bitmap.Config.ARGB_8888).also { b ->
            v.draw(Canvas(b).apply { translate(ROOM.toFloat(), ROOM.toFloat()) })
        }
    }

    /** The box that [b]'s pixels of [color], softened edges included, fill from the view's top left. */
    private fun box(b: Bitmap, color: Int): Rect {
        val r = Rect(Int.MAX_VALUE, Int.MAX_VALUE, Int.MIN_VALUE, Int.MIN_VALUE)
        for (y in 0 until b.height) for (x in 0 until b.width) if (near(b.getPixel(x, y), color)) r.set(minOf(r.left, x), minOf(r.top, y), maxOf(r.right, x + 1), maxOf(r.bottom, y + 1))
        return r.apply { offset(-ROOM, -ROOM) }
    }

    private fun near(a: Int, b: Int) = Color.alpha(a) > 180 && listOf(16, 8, 0).all { abs((a shr it and 0xFF) - (b shr it and 0xFF)) < 90 }

    private val plain = mapOf(
        "ha-switch-thumb-background-color" to "#00ff00", "ha-switch-thumb-border-color" to "#00ff00",
        "ha-switch-checked-thumb-background-color" to "#00ff00", "ha-switch-checked-thumb-border-color" to "#00ff00",
    )

    private fun switch(on: Boolean, vars: Map<String, String>, header: Boolean = false): Pair<HaSwitchView, Bitmap> {
        val sw = HaSwitchView(context(plain + vars), header = header).apply { setOn(on) }
        ShadowLooper.idleMainLooper()
        return sw to drawn(sw)
    }

    private fun sizes(size: String, width: String, thumb: String) =
        mapOf("ha-entity-toggle-switch-size" to size, "ha-entity-toggle-switch-width" to width, "ha-entity-toggle-switch-thumb-size" to thumb)

    @Test
    fun aRowsSwitchHasTheThemesSize() {
        fun check(vars: Map<String, String>, on: Boolean, w: Int, h: Int, thumb: Rect) {
            val (sw, b) = switch(on, vars + ("ha-switch-thumb-box-shadow" to "none"))
            assertEquals("$vars", w to h, sw.width to sw.height)
            assertEquals("$vars, on: $on", thumb, box(b, Color.GREEN))
        }
        check(emptyMap(), true, 38, 20, Rect(21, 3, 35, 17))
        check(sizes("32px", "52px", "24px"), true, 52, 32, Rect(24, 4, 48, 28))
        check(sizes("32px", "52px", "24px"), false, 52, 32, Rect(4, 4, 28, 28))
        check(sizes("28px", "38px", "14px"), true, 38, 28, Rect(17, 7, 31, 21))
        // A thumb larger than its track runs out of it, and the switch is as tall as the thumb.
        check(sizes("20px", "38px", "24px"), true, 38, 24, Rect(16, 0, 40, 24))
        check(sizes("20px", "38px", "24px"), false, 38, 24, Rect(-2, 0, 22, 24))
        check(sizes("banana", "10", "30vw"), true, 38, 20, Rect(21, 3, 35, 17))
    }

    /** visionOS sets `--wa-border-width-s: 0px`: no line round its switches (#4227). */
    @Test
    fun aRowsSwitchHasTheThemesBorderWidth() {
        val red = mapOf("ha-switch-border-color" to "#ff0000", "ha-switch-background-color" to "#0000ff", "ha-switch-thumb-border-color" to "#ff0000")
        fun edge(vararg vars: Pair<String, String>) = switch(false, red + vars).second.let { b -> listOf(0, 1, 2).map { Integer.toHexString(b.getPixel(ROOM + 19, ROOM + it)) } }
        assertEquals("Home Assistant's 1 px", listOf("ffff0000", "ff0000ff", "ff0000ff"), edge())
        assertEquals(listOf("ff0000ff", "ff0000ff", "ff0000ff"), edge("wa-border-width-s" to "0px"))
        assertEquals("the closer name first", listOf("ffff0000", "ffff0000", "ff0000ff"), edge("wa-border-width-s" to "0px", "wa-form-control-border-width" to "2px"))
        val none = switch(false, red + ("wa-border-width-s" to "0px")).second
        assertEquals("nor one round the thumb", 0, (0 until none.width).sumOf { x -> (0 until none.height).count { near(none.getPixel(x, it), Color.RED) } })
    }

    @Test
    fun nothingRoundASwitchCutsWhatRunsOutOfIt() {
        fun inARow(vars: Map<String, String>): Bitmap {
            val sw = HaSwitchView(context(plain + vars))
            val row = FrameLayout(activity).apply { addView(sw, FrameLayout.LayoutParams(-2, -2).apply { leftMargin = ROOM; topMargin = ROOM }) }
            activity.setContentView(row)
            ShadowLooper.idleMainLooper()
            row.measure(View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(80, View.MeasureSpec.EXACTLY))
            row.layout(0, 0, 100, 80)
            return Bitmap.createBitmap(100, 80, Bitmap.Config.ARGB_8888).also { row.draw(Canvas(it)) }
        }
        val thumb = inARow(sizes("20px", "38px", "24px") + ("ha-switch-thumb-box-shadow" to "none"))
        assertEquals("a thumb larger than its track", Rect(-2, 0, 22, 24), box(thumb, Color.GREEN))
        val glow = inARow(mapOf("ha-switch-thumb-box-shadow" to "0 0 10px 3px red"))
        assertTrue("a glow", Color.red(glow.getPixel(ROOM - 2, ROOM + 10)) > 100)
    }

    @Test
    fun theCardHeadersSwitchIsHomeAssistantsSize() {
        val (sw, _) = switch(true, sizes("32px", "52px", "24px"), header = true)
        assertEquals(38 to 20, sw.width to sw.height)
    }

    @Test
    fun theThumbCastsTheThemesShadow() {
        val track = mapOf("ha-switch-background-color" to "#000000", "ha-switch-border-color" to "#000000")
        fun at(shadow: String, x: Int, y: Int) = switch(false, track + ("ha-switch-thumb-box-shadow" to shadow)).second.getPixel(x + ROOM, y + ROOM)
        // Off, the thumb is 14 px round (10, 10).
        assertEquals("none", Color.BLACK, at("none", 10, 18))
        assertEquals("a color with no blur, 4 px wider than the thumb", Color.RED, at("0 0 0 4px red", 20, 10))
        assertEquals("moved 8 px right", Color.RED, at("8px 0 red", 22, 10))
        assertEquals("the first one is on top", Color.RED, at("0 0 0 4px red, 0 0 0 5px blue", 20, 10))
        val glow = at("0 0 10px 3px red", 10, -2)
        assertTrue("it shows outside the track too: ${Integer.toHexString(glow)}", Color.alpha(glow) in 40..215 && Color.red(glow) > 200 && Color.green(glow) == 0)
        assertEquals("a rem is HA's 14 px: right under the thumb", Color.RED, at("0 1rem red", 10, 18))
        for (css in listOf("0 1em red", "0 1vw red")) assertEquals("what Vitro can't read is Home Assistant's own: $css", at("var(--ha-box-shadow-s)", 10, 18), at(css, 10, 18))
    }

    @Test
    fun aSliderHasTheThemesTrackAndColor() {
        fun slider(vars: Map<String, String>): Bitmap {
            val s = HaRowSlider(context(mapOf("primary-color" to "#0000ff", "ha-slider-thumb-color" to "#00ff00") + vars)) {}
            s.bind(EntityState("input_number.x", "50", mapOf("min" to 0, "max" to 100)), "x")
            return drawn(s, 216, 32)
        }
        // The track runs from 8 to 208; the thumb is 16 px round (108, 16).
        assertEquals(Rect(8, 14, 100, 18), box(slider(emptyMap()), Color.BLUE).apply { right = 100 })
        val b = slider(mapOf("ha-slider-track-size" to "24px", "ha-slider-indicator-color" to "red"))
        val filled = box(b, Color.RED)
        assertEquals("24 px, in the middle", 4 to 28, filled.top to filled.bottom)
        assertEquals("nothing in the primary color", Int.MAX_VALUE - ROOM, box(b, Color.BLUE).left)
        assertEquals("the thumb stays", Rect(100, 8, 116, 24), box(b, Color.GREEN))
    }

    @Test
    fun theCheckersKnowThem() {
        val names = listOf("ha-switch-thumb-box-shadow", "ha-slider-indicator-color", "ha-slider-track-size") + sizes("", "", "").keys
        for (name in names) {
            assertTrue(name, name in VitroSupport.CARD_VARIABLES)
            assertEquals(name, setOf("entities"), VitroSupport.CARD_VARIABLE_READERS.entries.first { name.startsWith(it.key) }.value)
        }
    }

    private companion object {
        const val ROOM = 20
    }
}

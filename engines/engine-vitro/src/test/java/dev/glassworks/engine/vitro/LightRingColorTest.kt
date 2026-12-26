/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.BrightnessDialView
import dev.glassworks.engine.vitro.cards.LightCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.cos
import kotlin.math.sin

/** A light's ring is drawn in `--slider-track-color` (hui-light-card.ts), the same in 20260930.5, 20261028.8 and 20261125.6. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LightRingColorTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun ring(vararg vars: Pair<String, String>, dark: Boolean = true): String {
        val theme = ThemeResolver.resolve(ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("T", JSONObject(vars.toMap()))).put("default_theme", "T")), dark, "T")
        val ctx = testContext(activity, theme = theme)
        ctx.store.putLocal(EntityState("light.desk", "on", mapOf("supported_color_modes" to listOf("brightness"), "brightness" to 128)))
        val card = LightCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "light", "entity": "light.desk"}""")))
        return Integer.toHexString(all(card).filterIsInstance<BrightnessDialView>().single().trackColor)
    }

    @Test
    fun withoutAThemeItIsHomeAssistantsScrollbarGray() {
        assertEquals("ff6e6e6e", ring())
        assertEquals("ffc2c2c2", ring(dark = false))
    }

    @Test
    fun aThemesOwnTrackColorCountsFirst() {
        assertEquals("59ffaa78", ring("slider-track-color" to "rgba(255, 170, 120, 0.35)", "scrollbar-thumb-color" to "#2e7d32"))
        assertEquals("ff2e7d32", ring("scrollbar-thumb-color" to "#2e7d32"))
        assertEquals("through another variable", "ff2e7d32", ring("slider-track-color" to "var(--mine)", "mine" to "#2e7d32"))
        assertEquals("a text's color says nothing here", "ff6e6e6e", ring("disabled-text-color" to "#3f51b5"))
    }

    /**
     * At 100 % GeckoView leaves out the dot at the arc's end in a small card, a dash of no length. Vitro draws it on
     * purpose (docs/vitro-differences.md), so the parity case is at 98 % and this keeps the dot at 100.
     */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theDotAtTheArcsEndIsThereAtFullBrightnessToo() {
        // 118 px, as in a card 150 px wide.
        val side = 118
        for (brightness in listOf(0.98f, 1f)) {
            val dial = BrightnessDialView(activity, activeColor = Color.YELLOW, trackColor = Color.GRAY, offIconColor = Color.BLACK, handleRingColor = Color.RED)
            dial.minSide = side
            dial.maxSide = side
            dial.update(isOn = true, frac = brightness, iconName = "mdi:lightbulb")
            dial.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            dial.layout(0, 0, side, side)
            val picture = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).also { dial.draw(Canvas(it)) }
            // The arc starts at 135 degrees and is 270 long, on a circle of 145 / 320 of the dial.
            val angle = Math.toRadians(135.0 + 270 * brightness)
            val x = side / 2 + side * 145 / 320.0 * cos(angle)
            val y = side / 2 + side * 145 / 320.0 * sin(angle)
            assertEquals("the dot at $brightness", Color.WHITE, picture.getPixel(x.toInt(), y.toInt()))
            picture.recycle()
        }
    }
}

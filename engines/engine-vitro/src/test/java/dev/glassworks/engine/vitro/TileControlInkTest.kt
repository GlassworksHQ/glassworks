/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ControlNumberButtons
import dev.glassworks.engine.vitro.cards.HaControlSelect
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import dev.glassworks.engine.vitro.ui.releaseBuildListeners
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Colors as a stack answers and withdraws its variables, including controls inside the cards (#4539). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TileControlInkTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val view = VitroView(activity, store, Color.BLACK)
    private var answer: ((String) -> Unit)? = null
    private val session = view.useTestSession(subscribeTemplate = { _, send -> answer = send; { answer = null } })
    private val ctx = testContext(activity, store, session = session)

    private inline fun <reified T> View.all() = ParityViews.all(this).filterIsInstance<T>().toList()
    private fun View.icon(name: String) = all<MdiIconView>().single { it.icon == "mdi:$name" }
    private fun View.fill() = (background as GradientDrawable).color!!.defaultColor

    /** The same built controls before, during and after an answer. */
    private fun probe(state: EntityState, features: String, type: String = "tile", check: (View, () -> Unit) -> Unit) {
        store.putLocal(state)
        val stack = JSONObject("""{"type":"vertical-stack","card_mod":{"style":":host { {{ shade }} }"},
            "cards":[{"type":"$type","entity":"${state.entityId}","features":[$features]}]}""")
        val root = view.buildCard(LovelaceParser.parseCard(stack), ctx, false)
        try {
            var styled = false
            check(root) {
                styled = !styled
                val css = if (!styled) "" else """
                    --primary-text-color: red; --disabled-text-color: blue; --disabled-color: lime;
                    --state-climate-heat-color: magenta; --state-unavailable-color: cyan;
                    --state-light-off-color: rgba(255,0,255,0.5); --state-switch-on-color: rgba(0,0,255,0.5);
                """
                checkNotNull(answer).invoke(":host { $css }")
                shadowOf(Looper.getMainLooper()).idle()
            }
        } finally {
            releaseBuildListeners(root)
        }
    }

    @Test fun coverButtonsFollowBothTextColorsAndRestoreTheirFill() = probe(
        EntityState("cover.shade", "closed", mapOf("supported_features" to 51, "current_tilt_position" to 0)),
        """{"type":"cover-open-close"},{"type":"cover-tilt"}""",
    ) { root, change ->
        val buttons = listOf("arrow-up", "arrow-down", "arrow-top-right", "arrow-bottom-left").map { root.icon(it) }
        fun colors() = buttons.map { it.tintColor to (it.parent as View).fill() }
        val before = colors()
        change()
        assertEquals(listOf(Color.RED, Color.BLUE, Color.RED, Color.BLUE).map { it to 0x3300ff00 }, colors())
        change()
        assertEquals(before, colors())
    }

    @Test fun temperatureAndModesKeepTheSelectedIconWhite() = probe(
        EntityState("climate.room", "heat", mapOf("temperature" to 21, "min_temp" to 16, "max_temp" to 25,
            "hvac_modes" to listOf("heat", "cool"), "supported_features" to 1)),
        """{"type":"target-temperature"},{"type":"climate-hvac-modes"}""",
    ) { root, change ->
        val buttons = root.all<ControlNumberButtons>().first()
        val modes = root.all<HaControlSelect>().single()
        fun colors() = listOf(buttons.fill(), buttons.icon("plus").tintColor, buttons.icon("minus").tintColor,
            buttons.all<TextView>().single().currentTextColor, modes.fill(), modes.icon("fire").tintColor,
            (modes.icon("fire").parent.parent as View).fill(), modes.icon("snowflake").tintColor)
        val before = colors()
        change()
        assertEquals(listOf(0x3300ff00, Color.RED, Color.RED, 0xffcc3300.toInt(),
            0x3300ff00, Color.WHITE, Color.MAGENTA, Color.RED), colors())
        change()
        assertEquals(before, colors())
    }

    @Test fun theSameModeRowFollowsItsThermostat() = probe(
        EntityState("climate.room", "heat", mapOf("temperature" to 21, "current_temperature" to 20,
            "hvac_modes" to listOf("heat", "cool"), "supported_features" to 1)),
        """{"type":"climate-hvac-modes"}""", "thermostat",
    ) { root, change ->
        val modes = root.all<HaControlSelect>().single()
        val before = modes.fill()
        change()
        assertEquals(0x3300ff00, modes.fill())
        change()
        assertEquals(before, modes.fill())
    }

    @Test fun unavailableModesAndMenuUseDisabledColor() = probe(
        EntityState("climate.room", "unavailable", mapOf("hvac_modes" to listOf("heat", "cool"))),
        """{"type":"climate-hvac-modes"},{"type":"climate-hvac-modes","style":"dropdown"}""",
    ) { root, change ->
        val select = root.all<HaControlSelect>().single()
        val arrow = root.icon("menu-down")
        fun colors() = listOf(select.fill(), select.icon("fire").tintColor, arrow.tintColor)
        val before = colors()
        change()
        assertEquals(listOf(0x3300ff00, Color.GREEN, Color.GREEN), colors())
        change()
        assertEquals(before, colors())
    }

    @Test fun anOffLightUsesTheTileColorWithItsOwnAlpha() = probe(
        EntityState("light.lamp", "off", mapOf("supported_color_modes" to listOf("brightness"))),
        """{"type":"light-brightness"}""",
    ) { root, change ->
        val slider = root.all<HaHorizontalSliderView>().single()
        slider.layout(0, 0, 220, 40)
        fun pixel(): Int {
            val image = Bitmap.createBitmap(220, 40, Bitmap.Config.ARGB_8888)
            slider.draw(Canvas(image))
            return image.getPixel(110, 20)
        }
        val before = pixel()
        change()
        assertEquals(0x19ff00ff, pixel())
        change()
        assertEquals(before, pixel())
    }

    @Test fun anUnavailableLightUsesTheStateColor() = probe(
        EntityState("light.lamp", "unavailable", mapOf("supported_color_modes" to listOf("brightness"))),
        """{"type":"light-brightness"}""",
    ) { root, change ->
        val slider = root.all<HaHorizontalSliderView>().single()
        val before = slider.inactiveColor
        change()
        assertEquals(Color.CYAN, slider.inactiveColor)
        change()
        assertEquals(before, slider.inactiveColor)
    }

    @Test fun toggleKeepsWhiteGlyphAndScalesTheTintAlpha() = probe(
        EntityState("switch.pump", "on", emptyMap()), """{"type":"toggle"}""",
    ) { root, change ->
        val glyph = ParityViews.all(root).single { it.tag == "tile-feature:toggle" }.icon("power")
        val knob = glyph.parent as View
        val track = knob.parent as View
        val before = track.fill()
        change()
        assertEquals(Color.WHITE, glyph.tintColor)
        assertTrue(Color.alpha(knob.fill()) in 127..128)
        assertEquals(0x190000ff, track.fill())
        change()
        assertEquals(before, track.fill())
    }
}

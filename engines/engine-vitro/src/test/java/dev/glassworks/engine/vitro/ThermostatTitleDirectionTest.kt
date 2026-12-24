/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.HumidifierCardView
import dev.glassworks.engine.vitro.cards.ThermostatCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The thermostat's and the humidifier's title takes the page's direction, not its first letter's (`p.title` inherits
 * `direction: rtl`, #3027): on a Hebrew page an English name too long for its line keeps its end and is cut at its start,
 * against the line's right, as HA's page has it at 150 px ("…hermostat").
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 34], application = Application::class, qualifiers = "w960dp-h900dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThermostatTitleDirectionTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    @After
    fun english() = HaLocale.set(FrontendLocale(), notify = false)

    /** What a name shows in a card [css] px wide: its text as drawn, "…" where it's cut, and its left and right in the title's box. */
    private class Title(val drawn: String, val left: Float, val right: Float, val room: Int)

    private fun title(name: String, language: String, css: Int = 150, humidifier: Boolean = false): Title {
        HaLocale.set(FrontendLocale(language = language), notify = false)
        val id = if (humidifier) "humidifier.x" else "climate.x"
        val store = EntityStore().apply { putLocal(EntityState(id, if (humidifier) "on" else "heat", mapOf("friendly_name" to name, "humidity" to 45, "temperature" to 21, "current_temperature" to 20, "hvac_modes" to listOf("off", "heat"), "supported_features" to 1))) }
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val config = LovelaceParser.parseCard(JSONObject().put("type", if (humidifier) "humidifier" else "thermostat").put("entity", id))
        val card = if (humidifier) HumidifierCardView(ctx, config) else ThermostatCardView(ctx, config)
        activity.setContentView(FrameLayout(activity).apply { addView(card, FrameLayout.LayoutParams(css * 3 / 2, 600)) })
        repeat(2) { shadowOf(Looper.getMainLooper()).idle() }
        fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        val view = all(card).filterIsInstance<GeckoCutText>().single { it.text.toString() == name }
        val drawn = view.layout.text.filterNot { it == '\u200E' || it == '\u200F' || it == '\uFEFF' }.toString()
        val x = (view.totalPaddingLeft - view.scrollX).toFloat()
        return Title(drawn, x + view.layout.getLineLeft(0), x + view.layout.getLineRight(0), view.width)
    }

    @Test
    fun anEnglishNameOnAHebrewPageIsCutAtItsStart() {
        for (humidifier in listOf(false, true)) {
            val name = if (humidifier) "Bedroom Humidifier" else "Hallway Thermostat"
            val t = title(name, "he", humidifier = humidifier)
            // The line reads "hermostat…" from the right, so its "…" is at the left, before the letters: as HA's page reads.
            assertEquals(if (humidifier) "Humidifier…" else "hermostat…", t.drawn.trim())
            assertEquals("against the line's right", t.room.toFloat(), t.right, 1f)
        }
    }

    @Test
    fun aCutNameKeepsNoSpaceThatDoesntFit() {
        // 133 px for the title: "Humidifier", a space and the "…" need 133.6 with "f" and "i" apart, as GeckoView draws them.
        // Joined, they're under 133, and the space stayed before the "…" (#3586).
        assertEquals("cut at its start on a Hebrew page", "Humidifier…", title("Bedroom Humidifier", "he", humidifier = true).drawn)
        assertEquals("cut at its end on an English one", "Humidifier…", title("Humidifier Bedroom", "en", humidifier = true).drawn)
        assertEquals("a space that fits stays", "Hall …", title("Hall Thermostat of the upper floor", "en", css = 107).drawn)
    }

    @Test
    fun aNameThatFitsIsCenteredAsBefore() {
        for (language in listOf("he", "en")) for (name in listOf("Hall", "מסדרון")) {
            val t = title(name, language)
            assertEquals(name, t.drawn)
            assertEquals("$name in $language", t.room - t.right, t.left, 1.5f)
        }
        val wide = title("Hallway Thermostat", "he", css = 324)
        assertEquals("Hallway Thermostat", wide.drawn)
        assertEquals(wide.room - wide.right, wide.left, 1.5f)
    }

    @Test
    fun aNameInThePagesDirectionIsCutAtItsEndAsBefore() {
        val english = title("Hallway Thermostat", "en")
        assertTrue(english.drawn, english.drawn.endsWith("…") && english.drawn.startsWith("Hallway"))
        assertEquals(0f, english.left, 1f)
        val hebrew = title("תרמוסטט המסדרון הראשי", "he")
        assertTrue(hebrew.drawn, hebrew.drawn.endsWith("…") && hebrew.drawn.startsWith("תרמוסטט"))
        assertEquals(hebrew.room.toFloat(), hebrew.right, 1f)
        // A Hebrew name on an English page: at the line's left, its "…" at the right (#2828).
        assertEquals(0f, title("תרמוסטט המסדרון הראשי", "en").left, 1f)
    }
}

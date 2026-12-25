/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ButtonCardView
import dev.glassworks.engine.vitro.cards.CardBuild
import dev.glassworks.engine.vitro.cards.CardHost
import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.MushroomClimateCardView
import dev.glassworks.engine.vitro.cards.MushroomNumberCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactOrigin
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper.idleMainLooper

/**
 * card-mod's `ha-card { font-size }` on Mushroom cards (#3310) and `rem`/`em`/`%` resolution against HA's 14 px root
 * (#3311): Mushroom's `mushroom-state-info` sets its own primary (14 px) and secondary (12 px) sizes, while
 * `mushroom-input-number`'s `.value` inherits `ha-card`'s font size.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MushroomCardModFontSizeTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val ctx get() = testContext(activity, store, testTheme())

    private fun host() = object : CardHost {
        override fun stateForBuild(card: CardConfig) = card.entity?.let { store[it] }
        override fun adoptIsland(key: String): WebIslandCardView.Island? = null
        override fun island(b: CardBuild): View = error("an island")
        override fun verticalStack(b: CardBuild): View = error("a stack")
        override fun horizontalStack(b: CardBuild): View = error("a stack")
        override fun grid(b: CardBuild): View = error("a grid")
        override fun conditional(b: CardBuild): View = error("a conditional card")
    }

    private fun buildCard(json: String): CardSurface {
        val cfg = LovelaceParser.parseCard(JSONObject(json))
        val build = requireNotNull(CardSpecs[cfg.type]?.build)
        val view = CardBuild(ctx, cfg, activity, false, null, { View(activity) }, host()).build() as CardSurface
        activity.setContentView(view)
        view.applyCardMod(cfg)
        idleMainLooper()
        view.measure(MeasureSpec.makeMeasureSpec(300, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, 300, view.measuredHeight)
        return view
    }

    private fun texts(v: View): List<TextView> {
        val out = ArrayList<TextView>()
        fun walk(n: View) {
            if (n is TextView) out += n
            if (n is ViewGroup) for (i in 0 until n.childCount) walk(n.getChildAt(i))
        }
        walk(v)
        return out
    }

    @Test
    fun mushroomTilePathIgnoresHaCardFontSizeOnNameAndState() {
        store.putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk", "brightness" to 128)))
        store.putLocal(EntityState("fan.office", "on", mapOf("friendly_name" to "Office Fan", "percentage" to 50)))
        store.putLocal(EntityState("cover.blind", "open", mapOf("friendly_name" to "Blind", "current_position" to 70)))
        store.putLocal(EntityState("sensor.temp", "21.5", mapOf("friendly_name" to "Temp", "unit_of_measurement" to "°C")))
        idleMainLooper()

        val cards = listOf(
            "custom:mushroom-entity-card" to "sensor.temp",
            "custom:mushroom-light-card" to "light.desk",
            "custom:mushroom-fan-card" to "fan.office",
            "custom:mushroom-cover-card" to "cover.blind",
        )
        for ((type, entity) in cards) {
            val plain = buildCard("""{"type":"$type","entity":"$entity"}""") as TileCardView
            for (css in listOf("20px", "2rem", "1.5em", "150%")) {
                val modded = buildCard("""{"type":"$type","entity":"$entity","card_mod":{"style":"ha-card { font-size: $css; }"}}""") as TileCardView
                assertEquals("$type ($css) title textSize", plain.titleView.textSize, modded.titleView.textSize, 0.001f)
                assertEquals("$type ($css) state textSize", plain.stateView.textSize, modded.stateView.textSize, 0.001f)
                assertEquals("$type ($css) title line height", plain.titleView.layoutParams.height, modded.titleView.layoutParams.height)
                assertEquals("$type ($css) state line height", plain.stateView.layoutParams.height, modded.stateView.layoutParams.height)
            }
        }
    }

    @Test
    fun mushroomShellCardsIgnoreHaCardFontSizeOnNameAndState() {
        store.putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk", "supported_color_modes" to listOf("brightness"), "brightness" to 128)))
        store.putLocal(EntityState("lock.front", "locked", mapOf("friendly_name" to "Front Door")))
        idleMainLooper()

        for ((jsonBase, title) in listOf(
            """{"type":"custom:mushroom-light-card","entity":"light.desk","show_brightness_control":true""" to "Desk",
            """{"type":"custom:mushroom-lock-card","entity":"lock.front"""" to "Front Door",
        )) {
            val plain = buildCard("$jsonBase}")
            val plainName = texts(plain).first { it.text.toString() == title }
            val plainState = texts(plain).first { it !== plainName && it.text.isNotEmpty() }

            val modded = buildCard("""$jsonBase,"card_mod":{"style":"ha-card { font-size: 20px; }"}}""")
            val modName = texts(modded).first { it.text.toString() == title }
            val modState = texts(modded).first { it !== modName && it.text.isNotEmpty() }

            assertEquals("$title primary textSize", plainName.textSize, modName.textSize, 0.001f)
            assertEquals("$title secondary textSize", plainState.textSize, modState.textSize, 0.001f)
        }
    }

    @Test
    fun mushroomInputNumberValueInheritsHaCardFontSizeAndResets() {
        store.putLocal(EntityState("climate.living", "heat", mapOf(
            "friendly_name" to "Living Room",
            "temperature" to 21.0,
            "current_temperature" to 19.5,
            "hvac_modes" to listOf("off", "heat", "heat_cool"),
        )))
        store.putLocal(EntityState("number.level", "42", mapOf(
            "friendly_name" to "Level",
            "min" to 0,
            "max" to 100,
            "step" to 1,
        )))
        idleMainLooper()

        val climate = buildCard("""{"type":"custom:mushroom-climate-card","entity":"climate.living","show_temperature_control":true,"card_mod":{"style":"ha-card { font-size: 150%; }"}}""") as MushroomClimateCardView
        val climateName = texts(climate).first { it.text.toString() == "Living Room" }
        val climateVal = texts(climate).first { "21" in it.text.toString() && it !== climateName }
        assertEquals("climate primary stays 14 px", 14f, climateName.textSize, 0.001f)
        assertEquals("climate input-number value inherits 150% of 14 px", 21f, climateVal.textSize, 0.001f)

        // Dropping font-size from a templated card_mod restores the 14 px default.
        climate.applyStyleCss("ha-card { color: red; }")
        assertEquals("climate input-number value restores 14 px", 14f, climateVal.textSize, 0.001f)

        // Range mode (heat_cool) scales both low and high values too.
        store.putLocal(EntityState("climate.living", "heat_cool", mapOf(
            "friendly_name" to "Living Room",
            "supported_features" to 2,
            "target_temp_low" to 18.0,
            "target_temp_high" to 24.0,
            "current_temperature" to 20.0,
            "hvac_modes" to listOf("off", "heat", "heat_cool"),
        )))
        idleMainLooper()
        climate.applyStyleCss("ha-card { font-size: 1.5em; }")
        val lowVal = texts(climate).first { "18" in it.text.toString() }
        val highVal = texts(climate).first { "24" in it.text.toString() }
        assertEquals("range low inherits 1.5em of 14 px", 21f, lowVal.textSize, 0.001f)
        assertEquals("range high inherits 1.5em of 14 px", 21f, highVal.textSize, 0.001f)

        // mushroom-number-card buttons mode: primary stays 14 px, value inherits 150% (21 px) and resets to 14 px bold.
        val plainNumber = buildCard("""{"type":"custom:mushroom-number-card","entity":"number.level","display_mode":"buttons"}""") as MushroomNumberCardView
        val plainNumName = texts(plainNumber).first { it.text.toString() == "Level" }
        val plainNumVal = texts(plainNumber).last { it.text.toString() == "42" && it !== plainNumName }
        assertEquals("number buttons default value is 14 px", 14f, plainNumVal.textSize, 0.001f)

        val number = buildCard("""{"type":"custom:mushroom-number-card","entity":"number.level","display_mode":"buttons","card_mod":{"style":"ha-card { font-size: 150%; }"}}""") as MushroomNumberCardView
        val numName = texts(number).first { it.text.toString() == "Level" }
        val numVal = texts(number).first { it.text.toString() == "42" && it !== numName && it.textSize > 14f }
        assertEquals("number primary stays 14 px", 14f, numName.textSize, 0.001f)
        assertEquals("number buttons value inherits 150% of 14 px", 21f, numVal.textSize, 0.001f)
        number.applyStyleCss("ha-card { color: red; }")
        assertEquals("number buttons value restores 14 px", 14f, numVal.textSize, 0.001f)
    }

    @Test
    fun cardModFontSizeResolvesRemEmAndPercentAgainstHas14PxRoot() {
        assertEquals(14f, ThemeResolver.parseCardMod("ha-card { font-size: 1rem; }").fontSizeSp)
        assertEquals(21f, ThemeResolver.parseCardMod("ha-card { font-size: 1.5em; }").fontSizeSp)
        assertEquals(21f, ThemeResolver.parseCardMod("ha-card { font-size: 150%; }").fontSizeSp)
        assertEquals(20f, ThemeResolver.parseCardMod("ha-card { font-size: 20px; }").fontSizeSp)
        assertEquals(20f, ThemeResolver.parseCardMod("ha-card { font-size: var(--ha-font-size-xl); }", mapOf("ha-font-size-xl" to "calc(20px * 1)")).fontSizeSp)
        assertEquals(21f, ThemeResolver.parseCardMod("ha-card { font-size: calc(14px * 1.5); }").fontSizeSp)
        assertNull(ThemeResolver.parseCardMod("ha-card { font-size: larger; }").fontSizeSp)
        assertNull(ThemeResolver.parseCardMod("ha-card { font-size: 0px; }").fontSizeSp)
        assertNull(ThemeResolver.parseCardMod("ha-card { font-size: -10px; }").fontSizeSp)
        assertNull(ThemeResolver.parseCardMod("ha-card { font-size: 20; }").fontSizeSp)

        // ExactOrigin.strutPx uses the same 14 px rules.
        assertEquals(14f, ExactOrigin.strutPx("1rem"))
        assertEquals(21f, ExactOrigin.strutPx("1.5em"))
        assertEquals(21f, ExactOrigin.strutPx("150%"))
        assertEquals(20f, ExactOrigin.strutPx("20px"))
        assertNull(ExactOrigin.strutPx("larger"))

        // em padding and margin on ha-card use the resolved font-size (14 px / 21 px, not 16 px / dropped %).
        val remMod = ThemeResolver.parseCardMod("ha-card { font-size: 1rem; padding: 1em; margin: 1em; }")
        assertEquals(14f, remMod.paddingDp)
        assertEquals(14f, remMod.marginInsets?.top)

        val pctMod = ThemeResolver.parseCardMod("ha-card { font-size: 150%; padding: 1em; margin: 1em; }")
        assertEquals(21f, pctMod.paddingDp)
        assertEquals(21f, pctMod.marginInsets?.top)

        // Non-Mushroom cards (tile, entities, button) apply em padding from the 14 px-based font-size.
        store.putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")))
        idleMainLooper()
        val style = """"card_mod":{"style":"ha-card { font-size: 150%; padding: 1em; border: none; }"}"""
        val tile = buildCard("""{"type":"tile","entity":"light.desk",$style}""") as TileCardView
        val entities = buildCard("""{"type":"entities","entities":["light.desk"],$style}""") as EntitiesCardView
        val button = buildCard("""{"type":"button","entity":"light.desk",$style}""") as ButtonCardView
        assertEquals("tile em padding from 150%", 21, tile.paddingTop)
        assertEquals("entities em padding from 150%", 21, entities.paddingTop)
        assertEquals("button em padding from 150%", 21, button.paddingTop)
    }
}

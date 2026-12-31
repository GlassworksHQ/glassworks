/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CardBuild
import dev.glassworks.engine.vitro.cards.CardHost
import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper

/** `custom:mushroom-light-card`'s appearance options (Mushroom 5.3.0, `utils/appearance.ts`), with its controls and without. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
// Real fonts: the card places its lines by the letters' own heights.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MushroomLightCardTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private var themed: ResolvedTheme? = null
    private val ctx get() = testContext(activity, store, themed ?: testTheme())

    private fun put(state: String, vararg attributes: Pair<String, Any?>) {
        store.putLocal(EntityState("light.desk", state, mapOf("friendly_name" to "Desk", "supported_color_modes" to listOf("hs"), "brightness" to 128) + attributes))
        idleMainLooper()
    }

    /** The card its spec builds, laid out 300 px wide at its own height. */
    private fun build(options: String): View {
        val card = LovelaceParser.parseCard(JSONObject("""{"type":"custom:mushroom-light-card","entity":"light.desk"$options}"""))
        val host = object : CardHost {
            override fun stateForBuild(card: CardConfig) = card.entity?.let { store[it] }
            override fun adoptIsland(key: String): WebIslandCardView.Island? = null
            override fun island(b: CardBuild): View = error("an island")
            override fun verticalStack(b: CardBuild): View = error("a stack")
            override fun horizontalStack(b: CardBuild): View = error("a stack")
            override fun grid(b: CardBuild): View = error("a grid")
            override fun conditional(b: CardBuild): View = error("a conditional card")
        }
        val build = requireNotNull(CardSpecs[card.type]?.build)
        val view = CardBuild(ctx, card, activity, false, null, { View(activity) }, host).build()
        idleMainLooper()
        view.measure(MeasureSpec.makeMeasureSpec(300, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    private fun View.all(): List<View> = listOf(this) + ((this as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { g.getChildAt(it).all() } } ?: emptyList())
    private fun View.shown(): List<View> = all().filter { v -> v.width > 0 && generateSequence(v) { it.parent as? View }.takeWhile { it !== this }.all { it.visibility == View.VISIBLE } }
    private fun View.texts() = shown().filterIsInstance<TextView>().map { it.text.toString() }.filter { it.isNotEmpty() }
    private fun View.icon() = shown().filterIsInstance<MdiIconView>().singleOrNull()
    private fun View.slider() = shown().filterIsInstance<HaHorizontalSliderView>().singleOrNull()
    private fun View.topIn(root: View): Int = generateSequence(this) { it.parent as? View }.takeWhile { it !== root }.sumOf { it.top }

    @Test fun theNameAndTheIconHideWithControlsAndWithout() {
        put("on")
        for (controls in listOf("", ""","show_brightness_control":true""")) for (layout in listOf("default", "horizontal", "vertical")) {
            val l = ""","layout":"$layout"$controls"""
            fun check(options: String, texts: List<String>, icon: Boolean) {
                val card = build(l + options)
                assertEquals("$l$options", texts, card.texts())
                assertEquals("$l$options icon", icon, card.icon() != null)
                assertEquals("$l$options slider", controls.isNotEmpty(), card.slider() != null)
            }
            check("", listOf("Desk", "50%"), icon = true)
            check(""","hide_name":true""", listOf("50%"), icon = true)
            check(""","hide_icon":true""", listOf("Desk", "50%"), icon = false)
            check(""","hide_name":true,"hide_icon":true""", listOf("50%"), icon = false)
            check(""","hide_name":true,"hide_state":true""", emptyList(), icon = true)
        }
    }

    @Test fun anIconAloneSitsInTheMiddle() {
        put("on")
        for (layout in listOf("default", "vertical")) {
            val card = build(""","layout":"$layout","hide_name":true,"hide_state":true""")
            val icon = requireNotNull(card.icon())
            val left = generateSequence<View>(icon) { it.parent as? View }.takeWhile { it !== card }.sumOf { it.left }
            assertEquals(layout, card.width / 2f, left + icon.width / 2f, 1f)
        }
    }

    @Test fun aCardThatHidesItsNameStillHasOneForTalkBack() {
        put("on")
        fun spoken(options: String) = build(options).createAccessibilityNodeInfo().contentDescription?.toString()
        assertEquals("Desk, 50%", spoken(""","hide_name":true"""))
        assertEquals("Desk", spoken(""","hide_name":true,"hide_state":true"""))
        // Its slider alone: no button (nothing there acts but the slider), and still its name.
        val alone = build(""","name":"Reading Lamp","hide_name":true,"hide_state":true,"hide_icon":true,"show_brightness_control":true""")
        assertEquals("Reading Lamp", alone.contentDescription?.toString())
        assertEquals(false, alone.isClickable)
        // One that shows its name is read from its texts, once.
        for (options in listOf(""","hide_icon":true""", ""","hide_state":true,"hide_icon":true""", ""","show_brightness_control":true""")) assertEquals(options, null, spoken(options))
        val card = build(""","hide_name":true,"hide_state":true""")
        store.putLocal(EntityState("light.desk", "off", mapOf("friendly_name" to "Island")))
        idleMainLooper()
        assertEquals("renamed in Home Assistant", "Island", card.createAccessibilityNodeInfo().contentDescription?.toString())
    }

    @Test fun aVerticalCardStacksItsIconItsInfoAndItsSlider() {
        put("on")
        val card = build(""","layout":"vertical","show_brightness_control":true""")
        val name = card.shown().filterIsInstance<TextView>().first { it.text.toString() == "Desk" }
        val (icon, slider) = requireNotNull(card.icon()) to requireNotNull(card.slider())
        assertTrue(icon.topIn(card) + icon.height <= name.topIn(card))
        assertTrue(name.topIn(card) + name.height < slider.topIn(card))
        assertTrue("under the whole info, not beside it", slider.width > card.width * 3 / 4)
    }

    /** The icon's disc, Mushroom's `.shape`. */
    private fun View.disc() = generateSequence(requireNotNull(icon()) as View) { it.parent as? View }.firstNotNullOf { it.background as? GradientDrawable }.color!!.defaultColor

    @Test fun theDiscIsAQuarterOfTheLightsOwnColorAndAFifthOfMushrooms() {
        for (options in listOf("", ""","show_brightness_control":true""")) {
            put("on", "rgb_color" to listOf(255, 129, 40))
            assertEquals(options, 0.25f, Color.alpha(build(""","use_light_color":true$options""").disc()) / 255f, 0.005f)
            assertEquals(options, 51, Color.alpha(build(options).disc()))
            // renderIcon asks only for an `rgb_color`: without one the shape keeps `--rgb-state-light` at 0.2.
            put("on", "color_temp_kelvin" to 2700)
            assertEquals(options, 51, Color.alpha(build(""","use_light_color":true$options""").disc()))
        }
    }

    @Test fun aThemesOwnLightColorReachesTheCard() {
        put("on")
        themed = testTheme(catalog = ThemeCatalog(themes = mapOf("Lights" to ThemeCatalog.ThemeDefinition(base = mapOf("mush-rgb-state-light" to "10, 20, 30")))), name = "Lights")
        for (options in listOf("", ""","show_brightness_control":true""", ""","layout":"vertical"""")) {
            assertEquals(options, Color.rgb(10, 20, 30), requireNotNull(build(options).icon()).tintColor)
        }
    }

    @Test fun aMissingLightShowsItsIdEvenWithItsNameHidden() {
        store.markSnapshot(emptySet())
        for (options in listOf(""","hide_name":true""", ""","hide_name":true,"layout":"vertical"""")) {
            assertEquals(options, listOf("light.desk", "Entity not found"), build(options).texts())
        }
        assertEquals("no info box at all", emptyList<String>(), build(""","hide_name":true,"hide_state":true""").texts())
        // It comes back without its name.
        val card = build(""","hide_name":true""")
        put("on")
        assertEquals(listOf("50%"), card.texts())
    }

    @Test fun useLightColorKeepsMushroomsContrast() {
        for (options in listOf("", ""","show_brightness_control":true""", ""","layout":"vertical"""")) {
            fun color(attribute: Pair<String, Any?>): Int {
                put("on", attribute)
                return requireNotNull(build(""","use_light_color":true$options""").icon()).tintColor
            }
            assertEquals(options, Color.rgb(255, 129, 40), color("rgb_color" to listOf(255, 129, 40)))
            // improveColorContrast: a pale color at saturation 0.4, a nearly white one at a value of 225.
            assertEquals(options, Color.rgb(255, 153, 153), color("rgb_color" to listOf(255, 204, 204)))
            assertEquals(options, Color.rgb(225, 221, 215), color("rgb_color" to listOf(255, 250, 244)))
            // No `rgb_color`: Mushroom's orange, whatever else the light reports.
            assertEquals(options, Color.rgb(255, 152, 0), color("color_temp_kelvin" to 2700))
        }
    }
}

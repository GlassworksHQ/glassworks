/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/**
 * A card with a border thicker than usual, in a slot of one 56 px row at 1.5x (#4125). `ha-tile-container` and mushroom-card's
 * host start 4.5 px in: the border's 6 less the 1.5 their margin takes back.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w480dp-h800dp-hdpi")
class ThickBorderTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore().apply { putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp"))) }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun shown(type: String, css: String, also: String = "", card: (String) -> String): CardSurface {
        val own = if (type == "shortcut") """"label": "Lamp", "icon": "mdi:lamp", "tap_action": {"action": "navigate", "navigation_path": "/a"}""" else """"entity": "light.a""""
        val vv = VitroView(activity, store, Color.BLACK).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(accessToken = { FakeHaServer.TOKEN })
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"type": "sections", "sections": [{"type": "grid", "cards": [
                ${card("""{"type": "$type", $own, "card_mod": {"style": "ha-card { border: $css solid orange; $also }"}}""")}]}]}]}""")), null)
        }
        activity.setContentView(FrameLayout(activity).apply { addView(vv, FrameLayout.LayoutParams(720, 900)) })
        repeat(3) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200)) }
        return all(vv).filterIsInstance<CardSurface>().single { it.isShown }
    }

    /** The name's left edge and its middle in the card, px, with a border of [css]. */
    private fun name(type: String, css: String, also: String = ""): Pair<Int, Int> {
        val card = shown(type, css, also) { it }
        assertEquals("$type: one row", 84, card.height)
        val text = all(card).filterIsInstance<TextView>().single { it.isShown && it.text.toString() == "Lamp" }
        fun at(from: (View) -> Int) = generateSequence(text as View) { it.parent as? View }.takeWhile { it !== card }.sumOf(from)
        return at { it.left } to at { it.top } + text.height / 2
    }

    @Test fun theContentStartsInsideIt() {
        for ((type, down) in listOf("tile" to 5, "shortcut" to 5, "custom:mushroom-light-card" to 0)) {
            val (left, middle) = name(type, "1px")
            assertEquals("$type: 5 px in, and mushroom-card centers what it can't fit", left + 5 to middle + down, name(type, "4px"))
            // Home Assistant's own width for it: the margin takes all of the border back.
            assertEquals("$type: with the variable", left to middle, name(type, "4px", "--ha-card-border-width: 4px;"))
        }
    }

    /** The other way: a border thinner than the variable (7.5 px here) has the content run 6.5 px out past it. */
    @Test fun aThinnerOneThanTheVariableLetsItRunOut() {
        for (type in listOf("tile", "shortcut", "custom:mushroom-light-card")) {
            val left = name(type, "1px").first
            assertEquals(type, left - 6, name(type, "1px", "--ha-card-border-width: 5px;").first)
        }
    }

    /** A template card's feature beside its info ends where the border does: 6 px and the 1.5 the margin takes back, and what the right side has more. */
    @Test fun anInlineFeatureEndsInsideTheBorder() {
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp", "supported_color_modes" to listOf("brightness"), "color_mode" to "brightness", "brightness" to 128)))
        fun end(css: String, features: String): Int {
            val card = shown("custom:mushroom-template-card", "4px", css) {
                it.replaceFirst("{", """{"primary": "Lamp", "icon": "mdi:lamp", "features_position": "inline", "features": [$features], """)
            }
            val slider = all(card).filterIsInstance<HaHorizontalSliderView>().first { it.isShown }
            return card.width - generateSequence(slider as View) { it.parent as? View }.takeWhile { it !== card }.sumOf { it.left } - slider.width
        }
        val one = """{"type": "light-brightness"}"""
        for (features in listOf(one, "$one, $one")) {
            assertEquals("the right side 9 device px wider, with ${features.count { it == '{' }}", end("", features) + 9, end("border-right-width: 10px;", features))
        }
    }

    /** As high as its content, a card takes the border's room on both sides: 84 and 9, where an ordinary border gives 83. */
    @Test fun inAStackTheCardGrowsWithIt() {
        for (type in listOf("tile", "shortcut", "custom:mushroom-light-card")) {
            fun height(css: String) = shown(type, css) { """{"type": "vertical-stack", "cards": [$it]}""" }.height
            assertEquals(type, listOf(83, 93), listOf(height("1px"), height("4px")))
        }
    }
}

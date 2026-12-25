/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AlertWash
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.ToggleGroupCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/**
 * A card_mod border on one side of Home Assistant's tile and the cards built like it (#4013). `ha-tile-container`'s
 * `.container { margin: calc(-1 * var(--ha-card-border-width, 1px)) }` takes 1 px back on every side: the content moves by what
 * a side is wider than that.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w480dp-h800dp-mdpi")
class TileSideBorderTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    /** A dashboard left in an open activity goes on ticking in the tests after this one. */
    @After fun close() {
        activity.setContentView(View(activity))
        activity.finish()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private val store = EntityStore().apply {
        putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp", "supported_color_modes" to listOf("brightness"), "color_mode" to "brightness", "brightness" to 128)))
        putLocal(EntityState("lock.a", "unlocked", mapOf("friendly_name" to "Lamp")))
    }
    private val cards = mapOf(
        "tile" to """"type": "tile", "entity": "light.a"""",
        "shortcut" to """"type": "shortcut", "label": "Lamp", "icon": "mdi:lamp"""",
        "alert" to """"type": "alert", "entity": "lock.a"""",
        "toggle-group" to """"type": "toggle-group", "title": "Lamp", "entities": ["light.a"]""",
    )

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** The one card, as high as its content: in a stack. */
    private fun shown(body: String, css: String): CardSurface {
        val card = JSONObject("{$body}").put("card_mod", JSONObject().put("style", "ha-card { $css }"))
        val vv = VitroView(activity, store, Color.BLACK).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(accessToken = { FakeHaServer.TOKEN })
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"type": "sections", "sections": [{"type": "grid", "cards": [{"type": "vertical-stack", "cards": [$card]}]}]}]}""")), null)
        }
        activity.setContentView(FrameLayout(activity).apply { addView(vv, FrameLayout.LayoutParams(480, 600)) })
        repeat(3) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200)) }
        return all(vv).filterIsInstance<CardSurface>().single { it.isShown }
    }

    private fun CardSurface.boxOf(v: View) = Rect(0, 0, v.width, v.height).also { offsetDescendantRectToMyCoords(v, it) }
    private fun name(card: CardSurface): Rect = card.boxOf(all(card).filterIsInstance<TextView>().single { it.isShown && it.text.toString() == "Lamp" })

    @Test fun theContentMovesInByWhatASideIsWider() {
        // The toggle group's own `border: none` beats card_mod's, but for an `!important`. Its other sides stay without a
        // border: 1 px more to move.
        for ((type, body) in cards) {
            val group = type == "toggle-group"
            val own = if (group) 0 else 1
            val solid = if (group) "solid red !important" else "solid red"
            val plain = shown(body, "")
            val at = name(plain)
            val left = shown(body, "border-left: 4px $solid;")
            assertEquals("$type: the text starts later", at.left + 4 - own, name(left).left)
            assertEquals("$type: and ends where it did", at.right, name(left).right)
            assertEquals("$type: on the same line", at.top, name(left).top)
            assertEquals("$type: the card's height stays", plain.height, left.height)
            assertEquals("$type: that side alone is drawn", listOf(4, own, own, own), left.drawnBorderSides.toList())
            val right = shown(body, "border-right: 4px $solid;")
            assertEquals("$type: a right side leaves the start", at.left, name(right).left)
            assertEquals("$type: and takes its px at the end", at.right - 4 + own, name(right).right)
            val bottom = shown(body, "border-bottom: 5px $solid;")
            assertEquals("$type: one below makes the card higher", plain.height + 5 - own, bottom.height)
            assertEquals("$type: under the same text", at, name(bottom))
        }
    }

    @Test fun aFeatureEndsInsideTheSides() {
        fun slider(css: String, more: String = ""): Rect =
            shown("""${cards.getValue("tile")}, "features": [{"type": "light-brightness"}]$more""", css).let { c -> c.boxOf(all(c).first { it is HaHorizontalSliderView }) }
        val under = slider("")
        assertEquals(listOf(under.left + 6, under.right), slider("border-left: 7px solid red;").let { listOf(it.left, it.right) })
        assertEquals(listOf(under.left, under.right - 6), slider("border-right: 7px solid red;").let { listOf(it.left, it.right) })
        // Beside the info it takes half of what's inside the border.
        val inline = """, "features_position": "inline""""
        val beside = slider("", inline)
        assertEquals(listOf(beside.left + 3, beside.right), slider("border-left: 7px solid red;", inline).let { listOf(it.left, it.right) })
        assertEquals(listOf(beside.left - 3, beside.right - 6), slider("border-right: 7px solid red;", inline).let { listOf(it.left, it.right) })
    }

    /** `ha-card::before { inset: 0 }` is inside the border, whatever each side's width. */
    @Test fun anAlertsWashStaysInsideTheBorder() {
        fun wash(css: String) = shown(cards.getValue("alert"), css).let { c -> c.width to c.height to c.boxOf(all(c).single { it is AlertWash }) }
        val (size, box) = wash("border-left: 6px solid red; border-bottom: 3px solid red;")
        assertEquals(Rect(6, 1, size.first - 1, size.second - 3), box)
        val (all, inner) = wash("border: 4px solid red;")
        assertEquals(Rect(4, 4, all.first - 4, all.second - 4), inner)
    }

    /** Its own `background: none; border: none` comes after card_mod's rules, as Home Assistant's page shows. */
    @Test fun aToggleGroupGetsNoSurfaceFromCardMod() {
        val at = name(shown(cards.getValue("toggle-group"), "")).left
        for (css in listOf("border-radius: 4px;", "background: red;", "border: 2px solid red;", "border-left: 4px solid red;")) {
            val plain = shown(cards.getValue("toggle-group"), css)
            assertNull(css, plain.background)
            assertEquals(css, at, name(plain).left)
        }
        val card = shown(cards.getValue("toggle-group"), "border-left: 4px solid red !important;") as ToggleGroupCardView
        assertEquals("no fill beside the stripe", Color.TRANSPARENT, card.surfaceFill())
        card.applyStyleCss("ha-card { background: none; border: none; box-shadow: none; }")
        card.requestLayout()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("a template that drops the stripe gives its px back", at, name(card).left)
    }

    /** At 1.5x a container 1.5 px out on each side starts 1 px out and ends 2 px out, so the toggle group is 81 px high (84 - 3), as in GeckoView. */
    @Test @Config(qualifiers = "w480dp-h800dp-hdpi")
    fun aToggleGroupRunsOutByGeckoViewsPx() {
        assertEquals(81, shown(cards.getValue("toggle-group"), "").height)
    }
}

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
import dev.glassworks.engine.vitro.cards.ButtonCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroView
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
import java.time.Duration

/**
 * A wide button's icon stops at `max-height: 80%` of its card's content where that height is definite in CSS (#4353): in HA's
 * stacks, in a section or a panel view, but not in masonry. Measured in GeckoView, beside HA's page.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w1080dp-h1600dp-hdpi")
class ButtonInStackTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val button = """{"type": "button", "entity": "light.desk", "icon": "mdi:circle-outline", "show_state": true}"""

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())

    /** The icon's side in [view]'s one button, as shares of the card's inner width and of its content's height. */
    private fun shares(view: String): Pair<Float, Float> {
        val vv = VitroView(activity, EntityStore().apply { putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk"))) }, Color.BLACK)
            .apply { holdFirstBuildForStatesMs = 0; useTestSession() }
        activity.setContentView(FrameLayout(activity).apply { addView(vv, FrameLayout.LayoutParams(1620, 2400)) })
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [$view]}""")), null)
        repeat(4) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200)) }
        val card = all(vv).filterIsInstance<ButtonCardView>().single { it.isShown }
        val icon = all(card).filterIsInstance<MdiIconView>().single()
        assertTrue("${card.width} px: wide enough for the limit", card.width > 700)
        val border = 2 * 1.5f
        return icon.height / (card.width - border) to icon.height / (card.height - border - 0.08f * card.width)
    }

    private fun stack(type: String, vararg cards: String) = """{"type": "$type-stack", "cards": [${cards.joinToString()}]}"""
    private fun section(card: String) = """{"type": "sections", "max_columns": 1, "sections": [{"type": "grid", "cards": [${card.dropLast(1)}, "grid_options": {"columns": "full"}}]}]}"""

    @Test fun inAStackInASectionTheIconStopsAtFourFifthsOfItsHeight() {
        val conditional = """{"type": "conditional", "conditions": [{"condition": "state", "entity": "light.desk", "state": "on"}], "card": $button}"""
        for (card in listOf(
            stack("vertical", button), stack("horizontal", button), stack("vertical", stack("vertical", button)),
            stack("vertical", stack("horizontal", button)), stack("horizontal", stack("vertical", button)), stack("vertical", conditional),
        )) assertEquals(card, 0.8f, shares(section(card)).second, 0.004f)
    }

    @Test fun inAPanelViewToo() =
        assertEquals(0.8f, shares("""{"type": "panel", "cards": [${stack("vertical", button)}]}""").second, 0.004f)

    @Test fun inMasonryItsHeightIsItsOwn() =
        assertEquals(0.4f, shares("""{"cards": [${stack("vertical", button)}]}""").first, 0.004f)
}

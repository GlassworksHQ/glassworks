/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.applyStackBox
import dev.glassworks.engine.vitro.ui.cardModAround
import dev.glassworks.engine.vitro.ui.marginFrame
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The room a card's or a stack's card_mod leaves round what's in it, as the browser's boxes do. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class CardModBoxTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private fun ctx() = testContext(activity, store)

    /** The card_mod a stack with [css] in its `:host` gets, as a dashboard's page builds it. */
    private fun mod(css: String) = JSONObject().put("type", "vertical-stack").put("card_mod", JSONObject().put("style", ":host { $css }"))
        .let { raw -> cardModAround(CardConfig("vertical-stack", raw), ctx().theme, ctx().theme.vars, inModCard = false) }

    /** Left, top, right and bottom of a stack's own box with [css] in its `:host`, CSS px. */
    private fun stack(css: String): List<Int> {
        val v = View(activity)
        applyStackBox(v, mod(css), ctx())
        return listOf(v.paddingLeft, v.paddingTop, v.paddingRight, v.paddingBottom)
    }

    @Test
    fun aStacksBorderWithAMissingVariableTakesNoRoom() {
        // The declaration is unset where it's computed: no style, so no border and no width.
        assertEquals(listOf(0, 0, 0, 0), stack("border: 1px solid var(--not-there);"))
        assertEquals(listOf(6, 4, 6, 4), stack("background: rgba(30,30,30,.85); border: 1px solid var(--not-there); border-radius: 22px; padding: 4px 6px;"))
        assertEquals("one that's there", listOf(3, 3, 3, 3), stack("border: 3px solid red;"))
        assertEquals("a fallback", listOf(3, 3, 3, 3), stack("border: 3px solid var(--not-there, red);"))
        assertEquals("a side of its own", listOf(6, 0, 0, 0), stack("border-left: 6px solid red;"))
        assertEquals("a stack has no border of the theme's", listOf(4, 4, 4, 0), stack("border: 4px solid red; border-bottom: none;"))
    }

    @Test
    fun aStacksFrameInAGridCountsTheBordersItHas() {
        val card = CardConfig("vertical-stack", JSONObject("""{"type": "vertical-stack", "cards": []}"""))
        fun chrome(css: String): Int {
            val inner = View(activity).apply { minimumHeight = 50 }
            val frame = marginFrame(activity, card, inner, mod("margin: 1px; $css"), testContext(activity, store, cardLayout = "grid"))
            frame.addView(inner)
            frame.measure(View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY))
            return inner.measuredHeight - frame.measuredHeight
        }
        assertEquals(0, chrome("border: 1px solid var(--not-there);"))
        assertEquals(6, chrome("border: 3px solid red;"))
        assertEquals(5, chrome("border-top: 5px solid red;"))
    }

    private fun entities(more: String): EntitiesCardView {
        listOf("sensor.a", "sensor.b").forEach { store.putLocal(EntityState(it, "5", mapOf("friendly_name" to it))) }
        val config = CardConfig("entities", JSONObject("""{"type": "entities", "entities": ["sensor.a", "sensor.b"]$more}"""))
        val v = EntitiesCardView(ctx(), config).apply { applyCardMod(config) }
        activity.setContentView(v, ViewGroup.LayoutParams(400, ViewGroup.LayoutParams.WRAP_CONTENT))
        repeat(2) { shadowOf(Looper.getMainLooper()).idle() }
        return v
    }

    /** `#states` keeps its 16 px: they're inside `ha-card`, whose padding the card_mod sets. */
    @Test
    fun anEntitiesCardKeepsItsRowsOwnPadding() {
        val pad = """, "card_mod": {"style": "ha-card { padding: 4px 8px !important; }"}"""
        for (title in listOf("", ", \"title\": \"Rooms\"")) {
            val plain = entities(title).height
            assertEquals("4 px above and below$title", plain + 8, entities(title + pad).height)
        }
    }
}

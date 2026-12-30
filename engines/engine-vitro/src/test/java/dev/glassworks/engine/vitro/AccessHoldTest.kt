/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.beginInitialRead
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** A card can be held back by its grid and wait for its data at once. Whatever ends first, TalkBack and the keyboard get it back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AccessHoldTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val page = VitroView(activity, store, 0)
    private val hidden = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS

    /** A card that isn't drawn yet, in a grid, as [mode]. */
    private fun card(mode: Int): Pair<HaGridLayout, CardSurface> {
        page.useTestSession(testSession(store = store, haConfig = { JSONObject().put("version", "2027.1.0") }))
        page.holdFirstBuildForStatesMs = 1_000
        activity.setContentView(page)
        page.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"cards":[{"type":"tile","entity":"light.room"}]}]}""")), null)
        ShadowLooper.idleMainLooper()
        fun find(v: View): TileCardView? = v as? TileCardView
            ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        val made = requireNotNull(find(page))
        val card = TileCardView(made.surfaceContext, made.config).apply {
            importantForAccessibility = mode
            isFocusable = true
        }
        return HaGridLayout(activity, 1, 0, 0, stretch = false).also { it.addView(card, HaGridLayout.LayoutParams(1)) } to card
    }

    private fun bothAtOnce(heldFirst: Boolean, heldLast: Boolean) {
        for (mode in listOf(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, View.IMPORTANT_FOR_ACCESSIBILITY_YES, hidden)) {
            val (grid, card) = card(mode)
            val focus = card.descendantFocusability
            if (heldFirst) grid.holdBack(card, true)
            val done = card.beginInitialRead((card as TileCardView).config)
            assertNotNull(card.loadingSlot)
            if (!heldFirst) grid.holdBack(card, true)
            assertEquals(hidden, card.importantForAccessibility)
            if (heldLast) card.loadingSlot!!.release() else grid.holdBack(card, false)
            assertEquals("one of them still hides it", hidden, card.importantForAccessibility)
            if (heldLast) grid.holdBack(card, false) else card.loadingSlot!!.release()
            assertNull(card.loadingSlot)
            assertEquals("back as it was", mode, card.importantForAccessibility)
            assertEquals(focus, card.descendantFocusability)
            assertEquals(true, card.isFocusable)
            done()
            assertEquals(mode, card.importantForAccessibility)
        }
    }

    @Test fun heldFirstAndLetGoFirst() = bothAtOnce(heldFirst = true, heldLast = false)
    @Test fun heldFirstAndLetGoLast() = bothAtOnce(heldFirst = true, heldLast = true)
    @Test fun waitingFirstAndHeldLast() = bothAtOnce(heldFirst = false, heldLast = true)
    @Test fun waitingFirstAndLast() = bothAtOnce(heldFirst = false, heldLast = false)

    @Test fun aCardThatChoosesAnotherMeanwhileKeepsItsOwn() {
        val (grid, card) = card(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO)
        grid.holdBack(card, true)
        card.beginInitialRead((card as TileCardView).config)
        card.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        card.loadingSlot!!.release()
        grid.holdBack(card, false)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, card.importantForAccessibility)
    }
}

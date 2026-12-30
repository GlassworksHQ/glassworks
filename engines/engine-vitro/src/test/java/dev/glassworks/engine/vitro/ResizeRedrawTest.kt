/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A card that got another size is drawn once for it, not again in the next frame (#4784). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1280dp-h500dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ResizeRedrawTest {
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())

    @Test
    fun aResizedCardAsksForNoSecondFrame() {
        val store = EntityStore().apply { putLocal(EntityState("light.lounge", "on", mapOf("friendly_name" to "Lounge"))) }
        val tile = JSONObject().put("type", "tile").put("entity", "light.lounge")
        val section = JSONObject().put("type", "grid").put("cards", JSONArray().put(tile))
        val view = JSONObject().put("title", "Home").put("type", "sections").put("max_columns", 1).put("sections", JSONArray().put(section))
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val owner = VitroView(controller.get(), store, 0xFF000000.toInt()).apply { useTestSession(testSession(store = store)) }
            controller.get().setContentView(owner)
            owner.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(view))), null)
            owner.rootView.invalidate()
            repeat(3) { hardwareFrame(owner) }
            val card = all(owner).filterIsInstance<TileCardView>().single()
            fun asks() = all(card).filter { it.isInvalidated() }.map { it.javaClass.simpleName }
            assertEquals("at rest", emptyList<String>(), asks())

            val before = card.width
            val spec = MeasureSpec.makeMeasureSpec(before - 60, MeasureSpec.EXACTLY)
            card.measure(spec, MeasureSpec.makeMeasureSpec(card.height, MeasureSpec.EXACTLY))
            card.layout(card.left, card.top, card.left + before - 60, card.bottom)
            assertNotEquals(before, card.width)
            hardwareFrame(owner, idle = false)
            assertEquals("after the frame that drew it at its new size", emptyList<String>(), asks())
        }
    }
}

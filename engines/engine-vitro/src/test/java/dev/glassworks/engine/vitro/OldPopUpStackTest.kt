/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.LovelaceResourceList
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Bubble Card's older pop-up format: the pop-up is a card in a stack, and the stack's other cards are its content, which
 * Bubble takes off the page until the pop-up opens (3.4.3's `prepareStructure`, cards/pop-up/create.js). Vitro drew the
 * stack itself and gave the pop-up alone to an island, so the content sat open on the dashboard.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h600dp-mdpi")
class OldPopUpStackTest {
    /** What a view of [cards] shows with Bubble's script loaded: its texts, and why it went to HA's frontend. */
    private fun shown(cards: String): Pair<List<String>, List<String>> {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore().apply { putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen ceiling"))) }
        val vv = VitroView(activity, store, Color.BLACK)
        vv.holdFirstBuildForStatesMs = 0
        val web = ArrayList<String>()
        vv.onWebView = { _, decision -> web += decision.reason }
        vv.useTestSession(haBase = FakeHaServer.BASE, accessToken = { FakeHaServer.TOKEN })
        vv.resourcesList = LovelaceResourceList(listOf(LovelaceResource("/hacsfiles/Bubble-Card/bubble-card.js", "module")), bubbleModules = false)
        activity.setContentView(vv)
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"path": "a", "cards": [$cards]}]}""")), "a")
        repeat(10) { shadowOf(Looper.getMainLooper()).idle() }
        fun texts(v: View): List<String> = when {
            v.visibility != View.VISIBLE -> emptyList()
            v is TextView -> listOf(v.text.toString())
            v is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
            else -> emptyList()
        }
        return texts(vv) to web
    }

    @Test
    fun theContentOfAnOldPopUpIsNeverOpenOnTheDashboard() {
        val (texts, web) = shown(
            """{"type": "tile", "entity": "light.kitchen", "name": "On the dashboard"},
               {"type": "vertical-stack", "cards": [
                 {"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#kitchen", "name": "Kitchen"},
                 {"type": "tile", "entity": "light.kitchen", "name": "In the pop-up"}]}""",
        )
        assertEquals("the pop-up's content shows on the dashboard: $texts, handed over: $web", false, "In the pop-up" in texts)
        assertEquals(1, web.size)
    }

    /** The newer format holds its content itself, and an old pop-up alone in its stack has none: neither gives up the view. */
    @Test
    fun onlyAnOldPopUpWithContentSendsItsViewToTheFrontend() {
        fun reason(cards: String) = LovelaceParser.parseDashboard(JSONObject("""{"views": [{"cards": [$cards]}]}""")).views.single().webFallback?.reason
        val old = """{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#kitchen"}"""
        val new = """{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#kitchen", "cards": []}"""
        val tile = """{"type": "tile", "entity": "light.kitchen"}"""
        for (stack in listOf("vertical-stack", "grid", "custom:stack-in-card", "custom:vertical-stack-in-card")) {
            assertEquals(stack, true, reason("""{"type": "$stack", "cards": [$old, $tile]}""")?.startsWith("an older Bubble Card pop-up"))
            assertEquals(stack, null, reason("""{"type": "$stack", "cards": [$new, $tile]}"""))
        }
        assertEquals("nested", true, reason("""{"type": "horizontal-stack", "cards": [{"type": "vertical-stack", "cards": [$tile, $old]}]}""") != null)
        assertEquals(null, reason("""{"type": "vertical-stack", "cards": [$old]}"""))
        assertEquals(null, reason(new))
    }
}

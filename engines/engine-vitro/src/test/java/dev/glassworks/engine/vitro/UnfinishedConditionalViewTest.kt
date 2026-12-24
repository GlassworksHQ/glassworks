/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.HaErrorCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** The error card of a conditional card or row with an unfinished condition, on a page: it's there, and what's beside it stands where it does in HA (#4121). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h1600dp-mdpi")
class UnfinishedConditionalViewTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun show(view: String): VitroView {
        for (n in listOf("a", "b")) store.putLocal(EntityState("light.$n", "on", mapOf("friendly_name" to n.uppercase())))
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.holdFirstBuildForStatesMs = 0
        vv.useTestSession(fetchHistory = { _, _, done -> done(emptyMap()) }, haUser = { JSONObject().put("id", "u1").put("is_admin", true) })
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [$view]}""")), null)
        activity.setContentView(vv)
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        return vv
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private inline fun <reified T : View> onPage(vv: VitroView): List<T> = all(vv).filterIsInstance<T>().filter { it.isShown && it.width > 0 && it.height > 0 }

    /** Its left and top on the page. */
    private fun at(v: View): Pair<Int, Int> = IntArray(2).also(v::getLocationInWindow).let { it[0] to it[1] }

    /** A condition with no state to compare with, on a card that's there or, by its own `visibility`, isn't. */
    private fun unfinished(visible: Boolean = true) = """{"type": "conditional", "conditions": [{"condition": "state", "entity": "light.a"}],
        "card": {"type": "tile", "entity": "light.a"}, "visibility": [{"condition": "state", "entity": "light.b", "state": "${if (visible) "on" else "off"}"}]}"""

    private val tile = """{"type": "tile", "entity": "light.b"}"""

    /** [readsVisibility]: false in a layout-card, which makes its cards without HA's hui-card and so never reads one's `visibility`. */
    private fun check(what: String, beside: Boolean, readsVisibility: Boolean = true, view: (String) -> String) {
        val page = show(view(unfinished()))
        val error = onPage<HaErrorCardView>(page).singleOrNull()
        assertTrue("$what: the error card is there", error != null)
        val (left, top) = at(error!!)
        val (tileLeft, tileTop) = at(onPage<TileCardView>(page).single())
        if (beside) assertTrue("$what: the tile is beside it, at $tileLeft,$tileTop next to $left,$top", tileLeft >= left + error.width && tileTop == top)
        else assertTrue("$what: the tile is under it, at $tileLeft,$tileTop below $left,$top", tileLeft == left && tileTop >= top + error.height)

        val hidden = show(view(unfinished(visible = false)))
        if (!readsVisibility) return assertEquals("$what: still there", left to top, at(onPage<HaErrorCardView>(hidden).single()))
        assertEquals("$what: hidden by its own visibility", emptyList<View>(), onPage<HaErrorCardView>(hidden))
        assertEquals("$what: the tile takes its place", left to top, at(onPage<TileCardView>(hidden).single()))
    }

    @Test fun itsErrorCardIsOnThePage() {
        // Two cards one high each: HA fills a column up to five before it starts the next.
        check("masonry", beside = false) { """{"cards": [$it, $tile]}""" }
        check("sections", beside = true) { """{"type": "sections", "sections": [{"type": "grid", "cards": [$it, $tile]}]}""" }
        check("a stack", beside = false) { """{"cards": [{"type": "vertical-stack", "cards": [$it, $tile]}]}""" }
        check("layout-card", beside = true, readsVisibility = false) { """{"cards": [{"type": "custom:layout-card", "layout_type": "horizontal", "layout": {"width": 200, "max_cols": 2}, "cards": [$it, $tile]}]}""" }
    }

    @Test fun itsErrorRowIsInTheCard() {
        val vv = show("""{"cards": [{"type": "entities", "entities": [{"type": "conditional", "conditions": [{"condition": "state", "entity": "light.a"}], "row": {"entity": "light.a"}}, {"entity": "light.b"}]}]}""")
        assertEquals(1, onPage<HaErrorCardView>(vv).size)
    }
}

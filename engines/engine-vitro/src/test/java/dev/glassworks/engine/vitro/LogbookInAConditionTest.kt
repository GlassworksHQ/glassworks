/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.cards.LogbookCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.junit.Rule

/**
 * A logbook in a `conditional` in a sections view keeps `ha-logbook`'s 385 px, as no `layout` reaches it (#3762), also where
 * the card's own conditions put it in a holder (#3785). Right in the grid it takes the cell's height.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h1600dp-mdpi")
class LogbookInAConditionTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** The height of what's in [card]'s content box, 7 rows of a sections grid tall: its spinner's, while it loads. */
    private fun listHeight(card: String): Int {
        val store = EntityStore().apply { putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A"))) }
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.holdFirstBuildForStatesMs = 0
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN }, callWs = { _, done -> done(false, null, null) })
        val view = """{"type": "sections", "sections": [{"type": "grid", "cards": [$card]}]}"""
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [$view]}""")), null)
        activity.setContentView(vv)
        ShadowLooper.idleMainLooper(1_000, TimeUnit.MILLISECONDS)
        val logbook = all(vv).filterIsInstance<LogbookCardView>().single()
        assertTrue("it shows", logbook.isShown)
        assertEquals("the setup: 7 rows of 56 px and 6 gaps of 8", 440, logbook.height)
        return (all(logbook).filterIsInstance<HaSpinner>().single().parent as View).height
    }

    private val rows = """, "grid_options": {"columns": 12, "rows": 7}"""
    private val met = """[{"condition": "state", "entity": "light.a", "state": "on"}]"""
    private fun logbook(extra: String = "") = """{"type": "logbook", "title": "Lounge", "entities": ["light.a"]$extra}"""
    private fun conditional(card: String, extra: String = "") = """{"type": "conditional", "conditions": $met, "card": $card$extra}"""

    @Test fun itsListKeepsItsHeight() {
        assertTrue("right in the grid", listHeight(logbook(rows)) < 380)
        assertEquals("in a condition", 385, listHeight(conditional(logbook(), rows)))
        assertEquals("with conditions of its own", 385, listHeight(conditional(logbook(""", "visibility": $met"""), rows)))
        assertEquals("in a condition in a condition", 385, listHeight(conditional(conditional(logbook()), rows)))
        assertEquals("with a margin", 385, listHeight(conditional(logbook(""", "visibility": $met, "card_mod": {"style": "ha-card { margin: 0px }"}"""), rows)))
    }
}

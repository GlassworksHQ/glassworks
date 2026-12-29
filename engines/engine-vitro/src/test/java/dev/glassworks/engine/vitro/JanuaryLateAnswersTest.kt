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
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.energy.EnergyCollection
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** What Home Assistant 2027.1 says after a view is drawn: its version, and the Energy settings. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h800dp-mdpi")
class JanuaryLateAnswersTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val main = shadowOf(Looper.getMainLooper())
    private val item = """{"type":"markdown","content":"One","card_size":1}"""
    private val graph = """{"type":"history-graph","title":"Past","entities":["sensor.one","sensor.two"]}"""
    private val filter = """{"type":"entity-filter","show_empty":true,"entities":["sensor.a","sensor.b","sensor.c","sensor.d","sensor.e"],
        "conditions":[{"condition":"numeric_state","below":1}]}"""

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private inner class Drawn(type: String?, cards: String, var version: String?) {
        val store = EntityStore().apply { for (id in "abcde") putLocal(EntityState("sensor.$id", " ", emptyMap())) }
        val view = VitroView(activity, store, Color.BLACK).apply {
            useTestSession(haConfig = { config() })
            holdFirstBuildForStatesMs = 0
        }

        fun config() = JSONObject().put("version", version)

        init {
            activity.setContentView(view)
            val config = JSONObject("""{"views":[{"cards":[$cards]}]}""")
            type?.let { config.getJSONArray("views").getJSONObject(0).put("type", it) }
            view.setDashboard(LovelaceParser.parseDashboard(config), null)
        }

        fun cards(): List<CardSurface> {
            main.idle()
            view.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 960, 800)
            return all(view).filterIsInstance<CardSurface>()
        }

        /** Each card with the column it's in. */
        fun columns() = cards().map { card -> card.cardType to generateSequence(card as View) { it.parent as? View }.takeWhile { it !== view }.sumOf { it.left } }

        fun says(next: String) {
            version = next
            view.applyThemeConfig(config())
        }
    }

    @Test fun aViewDrawnBeforeTheVersionEndsUpLikeOneDrawnAfterIt() {
        for (type in listOf(null, "sidebar")) for (cards in listOf("$graph,$item,$item,$item,$item", "$filter,$item,$item,$item")) {
            val unknown = Drawn(type, cards, null).columns()
            for (version in listOf("2026.10.0", "2026.11.0", "2026.12.0", "2027.1.0")) {
                val late = Drawn(type, cards, null)
                assertEquals(unknown, late.columns())
                late.says(version)
                val right = Drawn(type, cards, version).columns()
                assertEquals("$type $version", right, late.columns())
                if (type == null && version < "2027") assertNotEquals("the version moves a card", unknown, right)
            }
        }
    }

    /** Not only the columns: a card that reads the version as it's made is made again, once. */
    @Test fun theViewIsBuiltAgainOnlyWhenTheVersionChangesWhatIsDrawn() {
        val page = Drawn(null, item, null)
        val first = page.cards().single()
        page.says("2026.12.0")
        val second = page.cards().single()
        assertNotSame(first, second)
        for (same in listOf("2026.12.0", "2026.12.4")) {
            page.says(same)
            assertSame(same, second, page.cards().single())
        }
        // Home Assistant was updated while the panel ran.
        page.says("2027.1.0")
        val third = page.cards().single()
        assertNotSame(second, third)
        page.says("2027.1.2")
        assertSame(third, page.cards().single())
    }

    private val prefs = ArrayDeque<(JSONObject?) -> Unit>()
    private fun energySession(store: EntityStore = EntityStore()) = testSession(store,
        haConfig = { JSONObject().put("version", "2027.1.0") },
        callWs = { msg, done ->
            if (msg.optString("type") == "energy/get_prefs") {
                prefs += { answer -> if (answer != null) done(true, answer, null) else done(false, null, JSONObject().put("code", "not_found")) }
            } else done(false, null, JSONObject().put("code", "unknown_command"))
        })

    private fun answer(settings: JSONObject?) {
        main.idle()
        prefs.removeFirst()(settings)
        main.idle()
    }

    @Test fun theEnergySettingsStayKnownAfterTheLastCardThatReadThemIsGone() {
        val session = energySession()
        val collection = session.energyCollection("energy_one")
        val off = collection.subscribe {}
        answer(januaryWithHeat())
        assertNotNull(session.energyResources)
        off()
        main.idleFor(Duration.ofMillis(EnergyCollection.UNSUB_GRACE_MS + 1_000))
        assertNull(collection.prefs)
        assertNotNull("a table opened now still needs Home Assistant", session.energyResources)
        // Another card reads them again: what it's told counts from then on.
        session.energyCollection("energy_two").subscribe {}
        answer(januaryEnergy())
        assertNull(session.energyResources)
        session.energyCollection("energy_three").subscribe {}
        answer(januaryWithHeat())
        assertNotNull(session.energyResources)
        session.updateEnergyPrefs(dev.glassworks.engine.vitro.energy.EnergyPrefs.parse(januaryEnergy())) {}
        assertNull("the panel's own read", session.energyResources)
        session.energyCollection("energy_four").subscribe {}
        answer(januaryWithHeat())
        session.energyCollection("energy_five").subscribe {}
        answer(null)
        assertNull("no Energy set up", session.energyResources)
    }

    @Test fun aViewBesideThePageNeitherTakesNorEndsThePagesEnergyCheck() {
        for (closed in listOf(false, true)) {
            prefs.clear()
            val store = EntityStore()
            val session = energySession(store)
            var left = 0
            val page = VitroView(activity, store, Color.BLACK).apply {
                this.session = session
                holdFirstBuildForStatesMs = 0
                onWebView = { _, _ -> left++ }
            }
            activity.setContentView(page)
            page.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"cards":[{"type":"energy-sources-table"}]}]}""")), null)
            main.idle()
            assertEquals(0, left)
            val beside = VitroView(activity, store, Color.TRANSPARENT)
            beside.session = session
            if (closed) beside.session = null
            if (prefs.isEmpty()) session.energyCollection("energy_dashboard").subscribe {}
            answer(januaryWithHeat())
            assertEquals("closed $closed", 1, left)
            page.session = null
        }
    }
}

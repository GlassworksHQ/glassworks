/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.TimestampText
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34], application = Application::class, qualifiers = "w480dp-h800dp-mdpi")
class EntityContentLayoutTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private var now = 1_800_000_000_000L
    private val room = EntityState("sensor.room", "warm", mapOf("friendly_name" to "Hall Lamp Level"))
    private val names = """[{"type":"name","name":"device"},{"type":"name","name":"entity"}]"""

    @After fun reset() {
        activity.setContentView(View(activity))
        HaDisplay.reset()
    }

    private fun context(version: String) = testContext(activity, store, session = testSession(store, now = { now },
        haConfig = { JSONObject().put("version", version) }))

    private fun <T : View> mount(card: T, width: Int = 230): T {
        activity.setContentView(FrameLayout(activity).apply { addView(card, width, -2) })
        ShadowLooper.idleMainLooper()
        card.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(650, View.MeasureSpec.AT_MOST))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        return card
    }

    private fun tile(options: String, version: String = "2027.1.0", id: String = room.entityId) =
        mount(TileCardView(context(version), LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"$id",$options}"""))))

    private fun row(options: String, version: String = "2027.1.0"): List<String> {
        val config = JSONObject("""{"type":"entities","entities":[{"entity":"sensor.room",$options}]}""")
        val card = mount(EntitiesCardView(context(version), LovelaceParser.parseCard(config)))
        return ParityViews.all(card).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()
    }

    @Test fun newLinesWinOnlyOnJanuaryAndStaySingleLineAtNarrowWidths() {
        store.putLocal(room)
        val options = """"name":"Old","hide_state":true,"primary":"A very long name that cannot fit in one line","secondary":"New""""
        for (month in 10..12) {
            val old = tile(options, "2026.$month.0")
            assertEquals("Old", old.titleView.text.toString())
            assertEquals(View.GONE, old.stateView.visibility)
        }
        val card = tile(options)
        assertEquals(1, card.titleView.maxLines)
        assertTrue(card.titleView.text.startsWith("A very long"))
        assertEquals("New", card.stateView.text.toString())
        assertEquals(View.VISIBLE, card.stateView.visibility)
        val hidden = tile(""""name":"Old","primary":false,"secondary":[]""")
        assertEquals(View.GONE, hidden.titleView.visibility)
        assertEquals(View.GONE, hidden.stateView.visibility)
        assertTrue("New" in row(""""secondary_info":"state","secondary":"New""""))
        assertFalse("New" in row(""""secondary_info":"state","secondary":"New"""", "2026.12.0"))
    }

    /** Before the version is known a tile is drawn for the newest release, as every other gate is. */
    @Test fun lateConfigRebuildsTilesEvenWhenTheJanuaryThemeAlreadyArrived() {
        store.putLocal(room)
        for (previous in listOf(null, "2026.12.3")) for (next in listOf("2026.12.4", "2027.1.0")) {
            var config = JSONObject().put("version", previous)
            val page = VitroView(activity, store, 0).apply {
                useTestSession(haConfig = { config })
                holdFirstBuildForStatesMs = 0
                setThemes(ThemeCatalog(haVersion = previous))
            }
            activity.setContentView(page)
            page.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"cards":[
                {"type":"tile","entity":"sensor.room","name":"Old","primary":"New"}
            ]}]}""")), null)
            fun current(): TileCardView {
                ShadowLooper.idleMainLooper()
                page.measure(View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
                page.layout(0, 0, 480, 800)
                return ParityViews.all(page).filterIsInstance<TileCardView>().single()
            }
            assertEquals(if (previous == null) "New" else "Old", current().titleView.text.toString())
            page.setThemes(ThemeCatalog(haVersion = next))
            val old = current()
            config = JSONObject().put("version", next)
            page.applyThemeConfig(config)
            val updated = current()
            val january = next == "2027.1.0"
            assertEquals(if (january) "New" else "Old", updated.titleView.text.toString())
            assertEquals("$previous then $next", (previous == null) != january, old !== updated)
            page.applyThemeConfig(JSONObject(config.toString()))
            assertTrue(updated === current())
        }
    }

    @Test fun namesComeFromTheRegistryAfterRenameAndReconnect() {
        fun registry(display: String, entity: String, linked: Boolean = true) {
            HaDisplay.applyDevices(JSONArray().put(JSONObject().put("id", "lamp").put("name", "Hall").put("name_by_user", display)))
            val entry = JSONObject().put("ei", room.entityId).put("di", "lamp").put("en", entity)
            if (linked) entry.put("np", "device")
            HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray().put(entry)))
            store.renotifyAll()
            ShadowLooper.idleMainLooper()
        }
        store.putLocal(room)
        registry("Hall", "Level")
        val ctx = context("2027.1.0")
        fun card(extra: String = "") = TileCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"sensor.room"$extra}""")))
        val linked = card()
        val parts = card(""","primary":$names""")
        val literal = card(""","primary":"Explicit"""")
        val row = EntitiesCardView(ctx, LovelaceParser.parseCard(JSONObject(
            """{"type":"entities","entities":[{"entity":"sensor.room","name":"Reading","secondary":$names}]}""")))
        val group = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            for (view in listOf(linked, parts, literal, row)) addView(view, -1, -2)
        }
        mount(group, 380)
        fun checkName(expected: String, default: String = expected) {
            assertEquals(default, linked.titleView.text.toString())
            assertEquals(expected, parts.titleView.text.toString())
            assertEquals("Explicit", literal.titleView.text.toString())
            val texts = ParityViews.all(row).filterIsInstance<TextView>().map { it.text.toString() }.toList()
            assertTrue(texts.toString(), expected in texts && "Reading" in texts)
        }
        checkName("Hall Level")
        // Core sends the stripped entity part in en. The friendly name can still have either prefix.
        for (original in listOf("Hall Lamp Level", "Hall Level", "hALL lAMP Level")) {
            store.putLocal(room.copy(attributes = mapOf("friendly_name" to original)))
            registry("Hall Lamp", "Level")
            checkName("Hall Lamp Level")
        }
        registry("Hall Lamp", "Window", linked = false)
        checkName("Hall Lamp Window", default = "Window")
        activity.setContentView(View(activity))
        (group.parent as? android.view.ViewGroup)?.removeView(group)
        HaDisplay.reset()
        registry("Hall Lamp", "Brightness")
        mount(group, 380)
        checkName("Hall Lamp Brightness")
    }

    @Test fun bothLinesStopWhenHiddenCachedRemovedOrDetached() {
        val timer = EntityState("timer.tea", "active", mapOf("remaining" to "0:01:00", "finishes_at" to "2027-01-15T08:01:00Z"))
        store.putLocal(timer)
        val card = tile(""""primary":[{"type":"state","state":"remaining_time"}]""", id = timer.entityId)
        fun checkLines(text: String, ticking: Boolean) {
            for (view in listOf(card.titleView, card.stateView)) {
                assertEquals(text, view.text.toString())
                assertEquals(ticking, TimestampText.isTicking(view))
            }
        }
        fun second() {
            now += 1000
            ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        }
        checkLines("1:00", true)
        second()
        checkLines("59", true)
        card.visibility = View.GONE
        second()
        checkLines("59", false)
        card.visibility = View.VISIBLE
        checkLines("58", true)
        card.setViewHidden(true)
        second()
        checkLines("58", false)
        card.setViewHidden(false)
        checkLines("57", true)
        activity.setContentView(View(activity))
        second()
        checkLines("57", false)
        mount(card.apply { (parent as? android.view.ViewGroup)?.removeView(this) })
        checkLines("56", true)
        store.putLocal(timer.copy(state = "idle"))
        ShadowLooper.idleMainLooper()
        assertFalse(TimestampText.isTicking(card.titleView))
        assertFalse(TimestampText.isTicking(card.stateView))
        assertNull(card.failure)
    }
}

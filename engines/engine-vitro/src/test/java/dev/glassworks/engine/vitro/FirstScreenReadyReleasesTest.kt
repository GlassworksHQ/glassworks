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
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * The loading cover goes on every release, whatever Home Assistant does or doesn't answer. From 2027.1 a card can wait for its
 * state in place ([dev.glassworks.engine.vitro.ui.LoadingSlots]); before it, the whole view waits up to a second.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w390dp-h720dp-mdpi")
class FirstScreenReadyReleasesTest(private val release: String) {
    @get:Rule val mainThread = MainThreadChecks()
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val queue = ArrayDeque<Runnable>()
    private val store = EntityStore()
    private val ready = ArrayList<String>()
    private lateinit var page: VitroView
    private var limit: (() -> Unit)? = null

    @Before fun setUp() = HaDisplay.reset()

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun tile(id: String) = JSONObject().put("type", "tile").put("entity", id)
    private fun tiles(count: Int) = (0 until count).map { tile("sensor.t_$it") }
    private fun chunk() { queue.removeFirst().run(); idle() }
    private fun finish() {
        while (queue.isNotEmpty()) chunk()
        idle(2_000) // the wait for the first states is over
        while (queue.isNotEmpty()) chunk()
    }

    private fun answer(ids: Collection<String>, missing: Set<String> = emptySet()) {
        val states = JSONObject()
        for (id in ids - missing) states.put(id, JSONObject().put("s", "21").put("a", JSONObject()))
        store.applyCompressedEvent(JSONObject().put("a", states), ids.toSet())
        store.markSnapshot(ids.toSet())
        idle()
    }

    private fun open(cards: List<JSONObject>) {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        var now = 0L
        page = VitroView(activity, store, Color.BLACK)
        page.useTestSession(testSession(store = store, haConfig = { JSONObject().put("version", release) }))
        page.holdFirstBuildForStatesMs = 1_000
        page.scheduler.sliceClock = { now += 25L; now }
        page.scheduler.postSlice = { task, _ -> queue.addLast(task); ({ queue.remove(task) }) }
        activity.setContentView(page)
        val cover = FirstScreenReady(
            view = page, post = { it() }, later = { ms, run -> assertEquals(15_000L, ms); limit = run; ({ limit = null }) },
            active = { true }, hasClient = { true }, onReady = { ready += it },
        )
        page.onFirstScreenDrawn = { cover.onFirstScreenDrawn(it) }
        page.onMetrics = { cover.onViewBuilt(it.viewIndex) }
        val view = JSONObject().put("cards", JSONArray(cards))
        page.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(view))), null)
        cover.whenReady("vitro")
        idle()
    }

    @Test fun cardsBelowTheFirstScreenWhoseStatesCameBeforeThem() {
        open(tiles(60))
        if (queue.isNotEmpty()) chunk()
        answer((0 until 60).map { "sensor.t_$it" })
        if (page.viewCache[0] == null) idle(2_000)
        if (queue.isNotEmpty() && ready.isEmpty()) chunk() // told as the next chunk starts
        assertEquals(listOf("vitro"), ready)
        assertTrue("the rest still comes", page.buildInProgress)
        finish()
        assertFalse(page.buildInProgress)
        assertEquals("once", listOf("vitro"), ready)
        assertEquals("nothing is left to lift it again", null, limit)
    }

    /** Slow states: the built view shows what it has, as one that's open already does. */
    @Test fun statesThatDontCome() {
        open(tiles(3))
        finish()
        assertEquals(listOf("vitro"), ready)
        answer(listOf("sensor.t_0", "sensor.t_1", "sensor.t_2"))
        assertEquals("once", listOf("vitro"), ready)
    }

    @Test fun aLongViewWhoseStatesDontCome() {
        open(tiles(60))
        finish()
        assertEquals(listOf("vitro"), ready)
    }

    @Test fun anEntityHomeAssistantDoesntHave() {
        open(tiles(60))
        if (queue.isNotEmpty()) chunk()
        answer((0 until 60).map { "sensor.t_$it" }, missing = setOf("sensor.t_0", "sensor.t_50"))
        finish()
        assertEquals(listOf("vitro"), ready)
    }

    /** A tile without an entity is an error. One Home Assistant's frontend has to draw never says its state is in. */
    @Test fun anErrorTileAndAWebCard() {
        val web = tile("sensor.t_1").put("color", JSONObject())
        assertTrue(NativeOptions.cardReasons("tile", web).isNotEmpty())
        open(listOf(tile("sensor.t_0"), JSONObject().put("type", "tile"), web) + tiles(40).drop(2))
        if (queue.isNotEmpty()) chunk()
        answer((0 until 40).map { "sensor.t_$it" })
        if (page.viewCache[0] == null) idle(2_000)
        if (queue.isNotEmpty() && ready.isEmpty()) chunk() // told as the next chunk starts
        assertEquals("neither holds it back", listOf("vitro"), ready)
        assertTrue("the rest still comes", page.buildInProgress)
        finish()
        assertEquals("once", listOf("vitro"), ready)
    }

    /** A card that fails while it waits lets go of its slot without an answer. */
    @Test fun aCardThatFailsWhileItWaits() {
        open(tiles(2))
        finish()
        ready.clear()
        fun find(v: View): TileCardView? = v as? TileCardView
            ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        val card = requireNotNull(find(page))
        if (release.startsWith("2027")) {
            requireNotNull(card.loadingSlot) { "it waits in place" }.release()
            assertEquals("it lets go", null, card.loadingSlot)
        } else {
            assertEquals("none waits in place", null, card.loadingSlot)
        }
        answer(listOf("sensor.t_1"))
        FirstScreenReady(
            view = page, post = { it() }, later = { _, _ -> {} }, active = { true }, hasClient = { true }, onReady = { ready += it },
        ).whenReady("view")
        assertEquals(listOf("view"), ready)
    }

    /** Even a build that never ends: the host hears it, and with it that this start got going. */
    @Test fun aBuildThatNeverEnds() {
        open(tiles(60))
        if (queue.isNotEmpty()) chunk()
        if (queue.isEmpty()) idle(2_000)
        assertTrue(page.buildInProgress)
        assertEquals(emptyList<String>(), ready)
        requireNotNull(limit)()
        assertEquals(listOf("vitro"), ready)
        answer((0 until 60).map { "sensor.t_$it" })
        finish()
        assertEquals("once", listOf("vitro"), ready)
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun releases(): List<Array<Any>> = listOf(arrayOf("2026.12.0"), arrayOf("2027.1.0"))
    }
}

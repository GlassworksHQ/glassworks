/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AutoNameDetail
import dev.glassworks.engine.vitro.cards.GraphWork
import dev.glassworks.engine.vitro.cards.HaAlert
import dev.glassworks.engine.vitro.cards.HaLogbook
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.cards.LogbookCardView
import dev.glassworks.engine.vitro.cards.logbookStateFilter
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroCardContext
import java.time.Duration
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A logbook card's target of devices, areas, floors and labels, its `state_filter` and its `name_detail` (#3340). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w800dp-h800dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LogbookTargetCardTest {
    private class Sub(val ids: List<String>, val message: () -> JSONObject, val event: (JSONObject) -> Unit) { var closed = false }

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val now = 1_794_499_680_000L
    private val subs = ArrayList<Sub>()
    private val calls = ArrayList<String>()
    private var splits: JSONObject? = null
    private var lost = false
    private val store = EntityStore()
    private val open get() = subs.filter { !it.closed }

    @Before @After fun forget() = HaDisplay.reset()

    private fun entity(id: String, area: String? = null, device: String? = null, name: String = id.substringAfter('.')) =
        JSONObject().put("ei", id).put("en", name).put("ai", area).put("di", device)

    private fun registry(entities: List<JSONObject>) = HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray(entities)))

    private fun home() {
        registry(listOf(entity("light.a", "kitchen"), entity("light.b", "kitchen"), entity("light.c", "hall"), entity("switch.d", device = "plug")))
        HaDisplay.applyDevices(JSONArray("""[{"id": "plug", "name": "Plug", "area_id": "hall"}]"""))
        HaDisplay.applyAreas(JSONArray("""[{"area_id": "kitchen", "name": "Kitchen"}, {"area_id": "hall", "name": "Hall"}]"""))
        for (id in listOf("light.a", "light.b", "light.c", "switch.d")) store.putLocal(EntityState(id, "on", emptyMap()))
    }

    private fun shown(options: String): LogbookCardView {
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = testTheme(), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            callWs = { msg, done -> calls += msg.getString("type"); if (lost) done(false, null, JSONObject().put("code", "disconnected")) else done(splits != null, splits, null) },
            subscribeWsFresh = { msg, event, _ ->
                val ids = msg().getJSONArray("entity_ids")
                val sub = Sub((0 until ids.length()).map(ids::getString), msg) { event(it, false) }
                subs += sub
                val close: () -> Unit = { sub.closed = true }
                close
            },
            now = { now },
        )
        val c = LogbookCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "logbook", $options}""")))
        activity.setContentView(c, ViewGroup.LayoutParams(600, 600))
        settle()
        return c
    }

    private fun settle() {
        for (i in 0 until 400) {
            shadowOf(Looper.getMainLooper()).idle()
            if (GraphWork.pending.get() == 0) break
            Thread.sleep(5)
        }
        repeat(4) { shadowOf(Looper.getMainLooper()).idle() }
    }

    /** Past the wait for more changes. */
    private fun later() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        settle()
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.map { it.text.toString() }
    private fun row(id: String, state: String, ago: Int) = JSONObject().put("entity_id", id).put("state", state).put("when", now / 1000.0 - ago)
    private fun send(vararg rows: JSONObject) {
        open.single().event(JSONObject().put("events", JSONArray(rows.toList())))
        settle()
    }

    @Test fun anAreaIsAskedForAsItsEntities() {
        home()
        shown(""""target": {"area_id": "kitchen"}""")
        assertEquals(setOf("light.a", "light.b"), open.single().ids.toSet())
        assertTrue("no device to look for: $calls", calls.none { "composite" in it })
    }

    @Test fun itLoadsUntilTheRegistriesAreIn() {
        val c = shown(""""target": {"area_id": "kitchen"}""")
        assertEquals(0, subs.size)
        assertEquals(1, all(c).filterIsInstance<HaSpinner>().size)
        home()
        store.renotifyAll()
        later()
        assertEquals(setOf("light.a", "light.b"), open.single().ids.toSet())
    }

    @Test fun aTargetOfNothingAsksForNothing() {
        home()
        val c = shown(""""target": {"label_id": "gone"}""")
        // Without entity ids Home Assistant would send the whole home's.
        assertEquals(0, subs.size)
        assertTrue(HaText.ui("ui.components.logbook.entries_not_found") in texts(c))
    }

    @Test fun aStreamSentAgainAsksForItsOwnEntitiesNeverForTheHomes() {
        home()
        shown(""""target": {"area_id": "kitchen"}""")
        val first = open.single()
        // The kitchen's lights move out, and the connection comes back before the card has closed the old stream.
        registry(listOf(entity("light.a", "hall"), entity("light.b", "hall")))
        store.renotifyAll()
        later()
        assertTrue(first.closed)
        assertEquals("nothing asked for", 1, subs.size)
        val again = first.message().getJSONArray("entity_ids")
        assertEquals(setOf("light.a", "light.b"), (0 until again.length()).map(again::getString).toSet())
        assertTrue(runCatching { LogbookCardView.streamRequest(emptyList(), 24, now) }.isFailure)
    }

    @Test fun howMuchOfANameThereIsIsWorkedOutOnceUntilARegistryChanges() {
        home()
        val auto = AutoNameDetail()
        val ids = listOf("light.a", "light.c")
        repeat(50) { assertEquals(HaLogbook.NameDetail.AREA, auto.of(ids)) }
        assertEquals(1, auto.reads)
        // Only an area changes, and then only a device's: the same entities, named another way.
        registry(listOf(entity("light.a", "hall"), entity("light.c", "hall"), entity("switch.d", device = "plug")))
        assertEquals(HaLogbook.NameDetail.DEVICE, auto.of(ids))
        val withPlug = listOf("light.c", "switch.d")
        assertEquals(HaLogbook.NameDetail.DEVICE, auto.of(withPlug))
        HaDisplay.applyDevices(JSONArray("""[{"id": "plug", "name": "Plug", "area_id": "kitchen"}]"""))
        assertEquals(HaLogbook.NameDetail.AREA, auto.of(withPlug))
        assertEquals(4, auto.reads)
    }

    @Test fun aSplitDeviceAskedForDuringAnOutageIsAskedForAgain() {
        home()
        lost = true
        val c = shown(""""target": {"device_id": "old"}""")
        assertEquals(0, subs.size)
        assertFalse("not said to be gone", all(c).filterIsInstance<HaAlert>().single().isShown)
        lost = false
        splits = JSONObject("""{"old": {"split_ids": ["plug"]}}""")
        // The connection is back, and its registries with it.
        home()
        store.renotifyAll()
        later()
        assertEquals(listOf("switch.d"), open.single().ids)
        assertFalse(all(c).filterIsInstance<HaAlert>().single().isShown)
    }

    @Test fun noDeviceIsSaidToBeGoneWithoutTheListOfThem() {
        registry(listOf(entity("light.a", "kitchen")))
        HaDisplay.applyAreas(JSONArray("""[{"area_id": "kitchen", "name": "Kitchen"}]"""))
        splits = JSONObject()
        // Home Assistant refused the device list: the rest is drawn all the same.
        store.renotifyAll()
        val c = shown(""""target": {"area_id": "kitchen", "device_id": "plug"}""")
        assertEquals(listOf("light.a"), open.single().ids)
        assertFalse(all(c).filterIsInstance<HaAlert>().single().isShown)
        home()
        store.renotifyAll()
        later()
        assertEquals(setOf("light.a", "light.b", "switch.d"), open.single().ids.toSet())
    }

    @Test fun anEmptyDeviceIdNamesNone() {
        home()
        splits = JSONObject()
        val c = shown(""""target": {"area_id": "kitchen", "device_id": ""}""")
        assertEquals(setOf("light.a", "light.b"), open.single().ids.toSet())
        assertFalse(all(c).filterIsInstance<HaAlert>().single().isShown)
        assertTrue("nothing to look for: $calls", calls.none { "composite" in it })
    }

    @Test fun aBurstOfRegistryChangesIsReadOnceAndTheSameEntitiesKeepTheirStream() {
        home()
        shown(""""target": {"area_id": "kitchen"}""")
        val first = open.single()
        // The same entities, in another order and one with another name: nothing to ask again.
        registry(listOf(entity("light.b", "kitchen"), entity("light.a", "kitchen", name = "New"), entity("light.c", "hall")))
        store.renotifyAll()
        later()
        assertFalse(first.closed)
        assertEquals(1, subs.size)
        // An integration adds one device after another: twenty changes, one new stream.
        val added = ArrayList<JSONObject>()
        repeat(20) {
            added += entity("light.new$it", "kitchen")
            registry(listOf(entity("light.a", "kitchen"), entity("light.b", "kitchen")) + added)
            store.renotifyAll()
            settle()
        }
        later()
        assertTrue(first.closed)
        assertEquals("one stream for the burst", 2, subs.size)
        assertEquals(22, open.single().ids.size)
    }

    @Test fun aMovedDeviceIsFollowed() {
        home()
        shown(""""target": {"area_id": "hall"}""")
        assertEquals(setOf("light.c", "switch.d"), open.single().ids.toSet())
        HaDisplay.applyDevices(JSONArray("""[{"id": "plug", "name": "Plug", "area_id": "kitchen"}]"""))
        store.renotifyAll()
        later()
        assertEquals(listOf("light.c"), open.single().ids)
    }

    @Test fun aHiddenCardFollowsNothing() {
        home()
        val before = store.listenerCount(EntityStore.DISPLAY_KEY)
        val c = shown(""""target": {"area_id": "kitchen"}""")
        c.visibility = View.GONE
        org.robolectric.shadows.ShadowLooper.idleMainLooper(dev.glassworks.engine.vitro.ui.CardGate.KEEP_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        settle()
        assertEquals(before, store.listenerCount(EntityStore.DISPLAY_KEY))
        assertEquals(0, open.size)
        c.visibility = View.VISIBLE
        settle()
        assertEquals(1, open.size)
    }

    @Test fun aDeviceThatIsGoneIsSaidSoOverTheRest() {
        home()
        splits = JSONObject()
        val c = shown(""""target": {"device_id": ["plug", "gone"]}""")
        assertEquals("asked once", 1, calls.count { it == "config/device_registry/list_composite_splits" })
        assertEquals(listOf("switch.d"), open.single().ids)
        assertTrue(all(c).filterIsInstance<HaAlert>().single().isShown)
    }

    @Test fun aSplitDeviceShowsItsPartsWithoutAWarning() {
        home()
        splits = JSONObject("""{"old": {"split_ids": ["plug"]}}""")
        val c = shown(""""target": {"device_id": "old"}""")
        assertEquals(listOf("switch.d"), open.single().ids)
        assertFalse(all(c).filterIsInstance<HaAlert>().single().isShown)
    }

    @Test fun aDeviceSplitLaterIsAskedForAgain() {
        fun asked() = calls.count { it == "config/device_registry/list_composite_splits" }
        fun devices(vararg ids: String) {
            HaDisplay.applyDevices(JSONArray(ids.map { JSONObject().put("id", it).put("name", it) }))
            store.renotifyAll()
            later()
        }
        home()
        splits = JSONObject()
        val c = shown(""""target": {"device_id": ["plug", "gone"]}""")
        fun warned() = all(c).filterIsInstance<HaAlert>().single().isShown
        assertEquals(1, asked())
        // Home Assistant splits the plug in two.
        registry(listOf(entity("switch.d", device = "part1"), entity("light.a", device = "part2")))
        splits = JSONObject("""{"plug": {"split_ids": ["part1", "part2"]}}""")
        devices("part1", "part2")
        assertEquals(2, asked())
        assertEquals(setOf("switch.d", "light.a"), open.single().ids.toSet())
        assertTrue("the other one is still gone", warned())
        devices("part1", "part2", "another")
        assertEquals("nothing new is missing", 2, asked())
        devices("part1", "part2", "gone")
        assertFalse(warned())
        devices("part1", "part2")
        assertEquals("missing again", 3, asked())
        assertTrue(warned())
    }

    @Test fun theCardsEntitiesComeBeforeItsTarget() {
        home()
        shown(""""entities": ["light.c"], "target": {"area_id": "kitchen"}""")
        assertEquals(listOf("light.c"), open.single().ids)
    }

    @Test fun aStateFilterShowsOnlyItsStates() {
        home()
        val c = shown(""""entities": ["light.a"], "state_filter": "off"""")
        send(row("light.a", "on", 60), row("light.a", "off", 30), row("light.a", "on", 10))
        val said = texts(c)
        assertTrue(said.toString(), "Off" in said && "On" !in said)
    }

    @Test fun aStateFilterOfNoStateShowsNothing() {
        fun filter(v: String) = logbookStateFilter(JSONObject("""{"state_filter": $v}"""))
        assertEquals(setOf("on"), filter("[\"on\", 1]"))
        for (none in listOf("[1]", "1", "false")) assertEquals(none, emptySet<String>(), filter(none))
        for (all in listOf("[]", "null")) assertEquals(all, null, filter(all))
        assertEquals(null, logbookStateFilter(JSONObject()))
    }

    @Test fun nameDetailSaysHowMuchOfANameThereIs() {
        home()
        fun said(options: String): List<String> {
            val c = shown(options)
            open.last().event(JSONObject().put("events", JSONArray(listOf(row("light.a", "on", 60)))))
            settle()
            return texts(c)
        }
        val two = """"entities": ["light.a", "light.c"]"""
        assertTrue(said(two).let { "a" in it && "Kitchen" in it })
        assertTrue(said("$two, \"name_detail\": \"entity\"").let { "a" in it && "Kitchen" !in it })
        assertTrue(said("$two, \"name_detail\": \"none\"").let { "a" !in it })
        assertTrue("one entity, named all the same", said(""""entities": ["light.a"], "name_detail": "area"""").let { "a" in it && "Kitchen" in it })
    }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Verifies shared WebSocket subscriptions (`frontend/subscribe_user_data`, `frontend/subscribe_system_data`,
 * `persistent_notification/subscribe`): one wire command per key, immediate cached replay for late subscribers,
 * partial unsubscribe keeps the feed alive for remaining subscribers, final unsubscribe ends it on the wire,
 * and reconnect re-subscribes once for all held subscribers.
 */
class SharedSubscriptionsTest {
    private lateinit var server: FakeHaServer
    private lateinit var store: EntityStore
    private lateinit var connectedVersions: CopyOnWriteArrayList<String>
    private lateinit var defaultPanels: CopyOnWriteArrayList<String>
    private var client: HaDashboardClient? = null

    @Before
    fun setUp() {
        server = FakeHaServer()
        store = EntityStore()
        connectedVersions = CopyOnWriteArrayList()
        defaultPanels = CopyOnWriteArrayList()
    }

    @After
    fun tearDown() {
        client?.close()
    }

    private fun connected(): HaDashboardClient {
        val c = HaDashboardClient(
            haBase = "http://192.0.2.10:8123",
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = store,
            connect = server::connect,
            listener = object : HaDashboardClient.Listener {
                override fun onConnected(haVersion: String) { connectedVersions += haVersion }
                override fun onDefaultPanel(path: String, settled: Boolean, gone: Boolean) { defaultPanels += path }
            },
        )
        client = c
        c.start("lovelace")
        awaitCondition("connected and core subscribed") {
            connectedVersions.isNotEmpty() &&
                server.commands("frontend/subscribe_system_data").any { it.optString("key") == "core" } &&
                server.commands("frontend/subscribe_user_data").any { it.optString("key") == "core" }
        }
        return c
    }

    @Test
    fun coreUserAndSystemDataShareWithDefaultPanelAndReplayLateSubscriber() {
        server.userData["core"] = JSONObject().put("default_panel", "lovelace-living")
        server.systemData["core"] = JSONObject().put("default_panel", "home")
        val c = connected()
        awaitCondition("default panel delivered") { defaultPanels.isNotEmpty() }

        val userEvents = LinkedBlockingQueue<JSONObject>()
        val sysEvents = LinkedBlockingQueue<JSONObject>()
        val stopUser = c.subscribeWs(
            JSONObject().put("type", "frontend/subscribe_user_data").put("key", "core"),
            { userEvents.put(it) },
            {},
        )
        val stopSys = c.subscribeWs(
            JSONObject().put("type", "frontend/subscribe_system_data").put("key", "core"),
            { sysEvents.put(it) },
            {},
        )

        val replayedUser = userEvents.poll(5, TimeUnit.SECONDS)
        val replayedSys = sysEvents.poll(5, TimeUnit.SECONDS)
        assertNotNull("late user_data:core subscriber gets current value", replayedUser)
        assertNotNull("late system_data:core subscriber gets current value", replayedSys)
        assertEquals("lovelace-living", replayedUser!!.optJSONObject("value")?.optString("default_panel"))
        assertEquals("home", replayedSys!!.optJSONObject("value")?.optString("default_panel"))

        assertEquals(
            "core user_data sent only once",
            1,
            server.commands("frontend/subscribe_user_data").count { it.optString("key") == "core" },
        )
        assertEquals(
            "core system_data sent only once",
            1,
            server.commands("frontend/subscribe_system_data").count { it.optString("key") == "core" },
        )

        // Unsubscribing the late subscriber must not unsubscribe DefaultPanel's shared feed on the wire.
        val userSubId = server.commands("frontend/subscribe_user_data").single { it.optString("key") == "core" }.getInt("id")
        val sysSubId = server.commands("frontend/subscribe_system_data").single { it.optString("key") == "core" }.getInt("id")
        stopUser()
        stopSys()
        Thread.sleep(150)
        assertTrue(
            "core user_data stayed subscribed for DefaultPanel",
            server.commands("unsubscribe_events").none { it.optInt("subscription") == userSubId },
        )
        assertTrue(
            "core system_data stayed subscribed for DefaultPanel",
            server.commands("unsubscribe_events").none { it.optInt("subscription") == sysSubId },
        )
        // Live update still reaches DefaultPanel.
        val before = defaultPanels.size
        server.pushEvent(userSubId, JSONObject().put("value", JSONObject().put("default_panel", "wall-test")))
        awaitCondition("DefaultPanel hears live update") { defaultPanels.size > before }
    }

    @Test
    fun sidebarUserDataDeduplicatesReplaysAndUnsubscribesOnlyAfterLastLeaves() {
        server.userData["sidebar"] = JSONObject().put("panelOrder", org.json.JSONArray().put("home"))
        val c = connected()
        val firstEvents = LinkedBlockingQueue<JSONObject>()
        val stopFirst = c.subscribeWs(
            JSONObject().put("type", "frontend/subscribe_user_data").put("key", "sidebar"),
            { firstEvents.put(it) },
            {},
        )
        assertNotNull(firstEvents.poll(5, TimeUnit.SECONDS))
        assertEquals(1, c.heldCount())

        val secondEvents = LinkedBlockingQueue<JSONObject>()
        val stopSecond = c.subscribeWs(
            JSONObject().put("type", "frontend/subscribe_user_data").put("key", "sidebar"),
            { secondEvents.put(it) },
            {},
        )
        val replayed = secondEvents.poll(5, TimeUnit.SECONDS)
        assertNotNull("late subscriber gets current sidebar value", replayed)
        assertEquals("home", replayed!!.optJSONObject("value")?.optJSONArray("panelOrder")?.optString(0))
        assertEquals(2, c.heldCount())
        assertEquals(
            "sidebar user_data sent once on wire",
            1,
            server.commands("frontend/subscribe_user_data").count { it.optString("key") == "sidebar" },
        )

        val subId = server.commands("frontend/subscribe_user_data").single { it.optString("key") == "sidebar" }.getInt("id")
        stopFirst()
        assertEquals(1, c.heldCount())
        Thread.sleep(100)
        assertTrue(
            "first unsubscribe keeps wire subscription open",
            server.commands("unsubscribe_events").none { it.optInt("subscription") == subId },
        )

        server.pushEvent(subId, JSONObject().put("value", JSONObject().put("panelOrder", org.json.JSONArray().put("energy"))))
        val live = secondEvents.poll(5, TimeUnit.SECONDS)
        assertNotNull("remaining subscriber keeps receiving events", live)
        assertEquals("energy", live!!.optJSONObject("value")?.optJSONArray("panelOrder")?.optString(0))

        stopSecond()
        assertEquals(0, c.heldCount())
        awaitCondition("last unsubscribe ends wire subscription") {
            server.commands("unsubscribe_events").any { it.optInt("subscription") == subId }
        }
    }

    @Test
    fun persistentNotificationsShareWireFoldDeltasForLateSubscriberAndResubscribeOnceOnReconnect() {
        val c = connected()
        val aEvents = LinkedBlockingQueue<Pair<JSONObject, Boolean>>()
        val stopA = c.subscribeWsFresh(
            { JSONObject().put("type", "persistent_notification/subscribe") },
            { ev, first -> aEvents.put(ev to first) },
            {},
        )
        awaitCondition("notifications subscribed") {
            server.commands("persistent_notification/subscribe").size == 1
        }
        val subId = server.commands("persistent_notification/subscribe").single().getInt("id")

        // Server pushes initial snapshot, then an added notification, then removes one.
        server.pushEvent(subId, JSONObject("""{"type":"current","notifications":{"n1":{"title":"One"},"n2":{"title":"Two"}}}"""))
        val aInit = aEvents.poll(5, TimeUnit.SECONDS)!!
        assertTrue(aInit.second)
        server.pushEvent(subId, JSONObject("""{"type":"added","notifications":{"n3":{"title":"Three"}}}"""))
        val aAdded = aEvents.poll(5, TimeUnit.SECONDS)!!
        assertFalse(aAdded.second)
        server.pushEvent(subId, JSONObject("""{"type":"removed","notifications":{"n1":{}}}"""))
        assertNotNull(aEvents.poll(5, TimeUnit.SECONDS))

        // Late subscriber B joins: no second wire command, receives synthesized "current" with {n2, n3}.
        val bEvents = LinkedBlockingQueue<Pair<JSONObject, Boolean>>()
        val stopB = c.subscribeWsFresh(
            { JSONObject().put("type", "persistent_notification/subscribe") },
            { ev, first -> bEvents.put(ev to first) },
            {},
        )
        val bInit = bEvents.poll(5, TimeUnit.SECONDS)
        assertNotNull("late subscriber gets folded current snapshot", bInit)
        assertTrue("late replay is marked first=true", bInit!!.second)
        assertEquals("current", bInit.first.optString("type"))
        val keys = bInit.first.optJSONObject("notifications")!!.keys().asSequence().toSet()
        assertEquals(setOf("n2", "n3"), keys)
        assertEquals("still only one wire subscription", 1, server.commands("persistent_notification/subscribe").size)

        // Drop connection and reconnect: re-subscribes ONCE on the new connection, both A and B get first=true.
        server.dropConnection()
        awaitCondition("re-subscribed once on second connection") {
            server.sockets.size >= 2 &&
                server.sockets.last().received.count { it.optString("type") == "persistent_notification/subscribe" } == 1
        }
        val subId2 = server.sockets.last().received.single { it.optString("type") == "persistent_notification/subscribe" }.getInt("id")
        server.pushEvent(subId2, JSONObject("""{"type":"current","notifications":{"n4":{"title":"Four"}}}"""))
        val aRe = aEvents.poll(5, TimeUnit.SECONDS)!!
        val bRe = bEvents.poll(5, TimeUnit.SECONDS)!!
        assertTrue("A gets first=true after reconnect", aRe.second)
        assertTrue("B gets first=true after reconnect", bRe.second)
        assertEquals(setOf("n4"), bRe.first.optJSONObject("notifications")!!.keys().asSequence().toSet())

        // Unsubscribe A: B still gets live events; unsubscribe B: wire unsubscribes.
        stopA()
        Thread.sleep(100)
        assertTrue(server.sockets.last().received.none { it.optString("type") == "unsubscribe_events" && it.optInt("subscription") == subId2 })
        server.pushEvent(subId2, JSONObject("""{"type":"added","notifications":{"n5":{"title":"Five"}}}"""))
        val bLive = bEvents.poll(5, TimeUnit.SECONDS)!!
        assertFalse(bLive.second)
        assertTrue(bLive.first.optJSONObject("notifications")!!.has("n5"))

        stopB()
        awaitCondition("wire unsubscribed after last subscriber leaves") {
            server.sockets.last().received.any { it.optString("type") == "unsubscribe_events" && it.optInt("subscription") == subId2 }
        }
    }

    /** What changes while a late subscriber is handed the list comes after it, whichever thread is faster. */
    @Test
    fun whatComesDuringTheReplayComesAfterIt() {
        val c = connected()
        val message = { JSONObject().put("type", "persistent_notification/subscribe") }
        fun notice(type: String, id: String) =
            JSONObject().put("type", type).put("notifications", JSONObject().put(id, JSONObject().put("title", id)))
        val early = CopyOnWriteArrayList<String>()
        c.subscribeWsFresh(message, { e, _ -> early += e.getString("type") }, {})
        awaitCondition("subscribed") { server.commands("persistent_notification/subscribe").isNotEmpty() }
        val id = server.commands("persistent_notification/subscribe").single().getInt("id")
        server.pushEvent(id, notice("current", "door"))
        awaitCondition("the list") { early.toList() == listOf("current") }

        val late = CopyOnWriteArrayList<String>()
        c.subscribeWsFresh(message, { e, first ->
            if (first) {
                server.pushEvent(id, notice("added", "battery"))
                awaitCondition("the other one has it") { "added" in early }
            }
            late += "${e.getString("type")} ${e.getJSONObject("notifications").keys().asSequence().joinToString()} first=$first"
        }, {})
        assertEquals(listOf("current door first=true", "added battery first=false"), late.toList())

        server.pushEvent(id, notice("removed", "door"))
        awaitCondition("and on as usual") { late.size == 3 }
        assertEquals("removed door first=false", late.last())
    }

    /** Refused while Home Assistant starts, or only just after: it's asked once more, for everyone who waits, and that answer counts. */
    private fun refusedFromTheStart(late: Boolean) {
        val feed = "persistent_notification/subscribe"
        fun state(value: String) { server.haConfig = JSONObject(server.haConfig.toString()).put("state", value) }
        fun settled(c: HaDashboardClient) = repeat(2) {
            val answered = java.util.concurrent.CountDownLatch(1)
            c.callWs(JSONObject().put("type", "get_config")) { _, _, _ -> answered.countDown() }
            answered.await(10, java.util.concurrent.TimeUnit.SECONDS)
        }
        state("NOT_RUNNING")
        val c = connected()
        val before = server.commands(feed).size
        server.notLoaded = setOf(feed)
        // Unanswered until both wait for it: one that joins after the refusal asks for itself ([whoeverJoinsAfterARefusalAsksForAll]).
        server.holdTypes += feed
        val errors = CopyOnWriteArrayList<String?>()
        repeat(2) { c.subscribeWsFresh({ JSONObject().put("type", feed) }, { _, _ -> }, { errors += it?.optString("code") }) }
        if (!late) server.release(feed)
        settled(c)
        assertEquals(0, errors.size)
        assertEquals(before + 1, server.commands(feed).size)
        state("RUNNING")
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        settled(c)
        if (late) server.release(feed)
        awaitCondition("both hear the running one's answer") { errors.size == 2 }
        settled(c)
        assertEquals(before + 2, server.commands(feed).size)
        server.notLoaded = emptySet()
        c.close()
    }

    @Test fun aRefusalWhileHomeAssistantStartsIsAskedOnceMore() = refusedFromTheStart(late = false)
    @Test fun aRefusalFromTheStartThatComesOnceItRunsIsAskedOnceMore() = refusedFromTheStart(late = true)

    /** Refused while Home Assistant starts, then loaded: a card that joins asks at once, and the one that waits has the answer too. */
    @Test
    fun whoeverJoinsAfterARefusalAsksForAll() {
        val feed = "persistent_notification/subscribe"
        server.haConfig = JSONObject(server.haConfig.toString()).put("state", "NOT_RUNNING")
        server.notLoaded = setOf(feed)
        val c = connected()
        val before = server.commands(feed).size
        val heard = CopyOnWriteArrayList<String>()
        val errors = CopyOnWriteArrayList<String?>()
        fun join(name: String) = c.subscribeWsFresh({ JSONObject().put("type", feed) }, { _, _ -> heard += name }, { errors += it?.optString("code") })
        // Three: the second one's answer can arrive before a question asked after the first one's has left.
        fun settled() = repeat(3) {
            val answered = java.util.concurrent.CountDownLatch(1)
            c.callWs(JSONObject().put("type", "get_config")) { _, _, _ -> answered.countDown() }
            assertTrue(answered.await(10, TimeUnit.SECONDS))
        }
        join("first")
        settled()
        server.notLoaded = emptySet()
        join("second")
        settled()
        assertEquals(before + 2, server.commands(feed).size)
        server.pushEvent(server.commands(feed).last().getInt("id"), JSONObject("{\"type\":\"current\",\"notifications\":{}}"))
        awaitCondition("both have it") { heard.toSet() == setOf("first", "second") }
        server.haConfig = JSONObject(server.haConfig.toString()).put("state", "RUNNING")
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        settled()
        assertEquals("nothing waits anymore", before + 2, server.commands(feed).size)
        assertEquals(0, errors.size)
    }
}

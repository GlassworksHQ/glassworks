/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import dev.glassworks.engine.vitro.ui.LateScriptCard
import dev.glassworks.engine.vitro.ui.LateScripts
import dev.glassworks.web.HttpRequest
import dev.glassworks.web.HttpResponse
import dev.glassworks.web.HttpServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** When a script file that didn't load is asked for again, and who hears that it's there ([LateScripts], #5450). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LateScriptsTest {
    @get:Rule val mainThread = MainThreadChecks()

    private lateinit var activity: Activity
    private val asked = CopyOnWriteArrayList<String>()
    private val served = ConcurrentHashMap.newKeySet<String>()
    private val watchers = CopyOnWriteArrayList<(JSONObject) -> Unit>()
    private var config = JSONObject().put("state", "RUNNING")
    private var epoch = 1L
    private val late by lazy {
        LateScripts(
            testSession(
                haConfig = { config }, haConnectionEpoch = { epoch },
                watchConfig = { w -> watchers += w; { watchers -= w } },
            ),
        ).also { it.there = { file -> asked += file; file in served } }
    }

    private inner class Card(private val page: Boolean = true) : LateScriptCard {
        val got = ArrayList<String>()
        override val view = View(activity)
        override fun addScript(file: String): Boolean { if (page) got += file; return page }
    }

    @Before fun setUp() { activity = Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** [ms] go by, and every try that falls due in them is answered. */
    private fun pass(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        settle()
    }

    private fun settle() {
        idle()
        awaitCondition("the tries under way are answered", tick = { idle() }) { !underWay() }
    }

    private fun underWay() = (LateScripts::class.java.getDeclaredField("asking").apply { isAccessible = true }.get(late) as Set<*>).isNotEmpty()

    private fun heard(state: String) {
        config = JSONObject().put("state", state)
        watchers.forEach { it(config) }
        settle()
    }

    @Test fun oneRequestForAllTheCardsThatMissAFile() {
        val cards = List(5) { Card() }
        cards.forEach { late.wait(it, setOf(MUSHROOM), again = false) }
        pass(2_000)
        assertEquals("one request, not one per card", listOf(MUSHROOM), asked)
        assertTrue(cards.all { it.got.isEmpty() })

        served += MUSHROOM
        pass(8_000)
        assertEquals(listOf(MUSHROOM, MUSHROOM), asked)
        assertTrue("each card's page adds it once", cards.all { it.got == listOf(MUSHROOM) })
        pass(600_000)
        assertEquals("nothing waits any more", 2, asked.size)
        assertTrue(watchers.isEmpty())
    }

    @Test fun aFileThatNeverComesIsAskedForThreeTimesThenOnlyWhenADashboardOpensOrHomeAssistantStarts() {
        late.wait(Card(), setOf(GONE), again = false)
        pass(1_999)
        assertEquals(0, asked.size)
        pass(1); assertEquals("after 2 s", 1, asked.size)
        pass(8_000); assertEquals("10 s", 2, asked.size)
        pass(50_000); assertEquals("60 s", 3, asked.size)
        pass(24 * 3_600_000L); assertEquals("and no more", 3, asked.size)

        late.shown(); late.shown(); settle()
        pass(3_600_000); assertEquals("once per opening, however many cards it shows", 4, asked.size)

        heard("RUNNING")
        assertEquals("a config that changes nothing about the start", 4, asked.size)
        heard("STARTING")
        assertEquals(4, asked.size)
        heard("RUNNING")
        assertEquals("Home Assistant has started: at once", 5, asked.size)
        pass(2_000); pass(8_000); pass(50_000); pass(3_600_000)
        assertEquals("then 2, 10 and 60 s after it", 8, asked.size)

        // A restart nobody saw the middle of: a new connection, running already.
        epoch++
        heard("RUNNING")
        assertEquals(9, asked.size)
    }

    /** Somebody opens the dashboard while the next try is still most of a minute away. */
    @Test fun anOpeningDoesNotWaitForTheNextTry() {
        val card = Card()
        late.wait(card, setOf(MUSHROOM), again = false)
        pass(2_000); pass(8_000); pass(5_000)
        assertEquals(2, asked.size)
        late.shown(); late.shown(); settle()
        assertEquals("one now", 3, asked.size)
        pass(49_999); assertEquals(3, asked.size)
        pass(1); assertEquals("the round's last one still comes", 4, asked.size)
        pass(3_600_000); assertEquals(4, asked.size)

        served += MUSHROOM
        late.shown(); settle()
        assertEquals(listOf(MUSHROOM), card.got)
    }

    @Test fun aNewCardForAFileWhoseTriesAreOverGetsOneTry() {
        late.wait(Card(), setOf(GONE), again = false)
        pass(2_000); pass(8_000); pass(50_000)
        assertEquals(3, asked.size)
        late.wait(Card(), setOf(GONE), again = false)
        pass(3_600_000)
        assertEquals(4, asked.size)
    }

    @Test fun onlyTheFileThatIsThereGoesBackAndOnlyToTheCardsThatMissIt() {
        val both = Card(); val one = Card(); val other = Card()
        late.wait(both, setOf(MUSHROOM, GONE), again = false)
        late.wait(one, setOf(MUSHROOM), again = false)
        late.wait(other, setOf(GONE), again = false)
        served += MUSHROOM
        pass(2_000)
        assertEquals(listOf(MUSHROOM), both.got)
        assertEquals(listOf(MUSHROOM), one.got)
        assertEquals(emptyList<String>(), other.got)
        pass(8_000)
        assertEquals("only the missing one is asked for again", listOf(MUSHROOM, GONE, GONE), asked.sorted())
    }

    /** The file is there, yet the page can't load it (a file it imports is missing): the tries end all the same. */
    @Test fun aFileThatIsThereAndNeverLoadsEndsWithTheRound() {
        served += MUSHROOM
        val card = Card()
        late.wait(card, setOf(MUSHROOM), again = false)
        repeat(50) {
            val before = card.got.size
            pass(60_000)
            if (card.got.size > before) late.wait(card, setOf(MUSHROOM), again = true)
        }
        assertEquals(3, asked.size)
        assertEquals(3, card.got.size)
        late.shown(); settle()
        assertEquals(4, card.got.size)
    }

    @Test fun aCardThatLeftIsNotWaitedForNorTold() {
        val left = Card(); val stays = Card()
        late.wait(left, setOf(MUSHROOM), again = false)
        late.wait(stays, setOf(MUSHROOM), again = false)
        late.leave(left)
        served += MUSHROOM
        pass(2_000)
        assertEquals(emptyList<String>(), left.got)
        assertEquals(listOf(MUSHROOM), stays.got)

        // The last one leaves: no request, no timer, nobody listening, also with a request under way.
        served.clear(); asked.clear()
        late.wait(stays, setOf(GONE), again = false)
        late.leave(stays)
        pass(3_600_000)
        heard("STARTING"); heard("RUNNING"); late.shown(); settle()
        assertEquals(emptyList<String>(), asked)
        assertTrue(watchers.isEmpty())
        val gone = Card()
        late.there = { file -> asked += file; true }
        late.wait(gone, setOf(MUSHROOM), again = false)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_000))
        late.leave(gone)
        settle()
        assertEquals("an answer after it left", emptyList<String>(), gone.got)
    }

    /** A page that lost another file since says all of them: no extra request, and the round goes on where it was. */
    @Test fun aSecondMissingFileJoinsTheRound() {
        val card = Card()
        late.wait(card, setOf(GONE), again = false)
        pass(1_000)
        late.wait(card, setOf(GONE, MUSHROOM), again = false)
        pass(1_000)
        assertEquals(listOf(MUSHROOM, GONE), asked.sorted())
        pass(8_000); pass(50_000); pass(3_600_000)
        assertEquals(6, asked.size)
    }

    @Test fun aCardWithoutAPageOrADashboardIsKeptForTheNextOpening() {
        val card = Card(page = false)
        late.wait(card, setOf(MUSHROOM), again = false)
        served += MUSHROOM
        pass(2_000); pass(8_000); pass(50_000); pass(3_600_000)
        assertEquals("bounded, like any other", 3, asked.size)
        late.shown(); settle()
        assertEquals(4, asked.size)
    }

    /** What counts as there: a script Home Assistant serves, not an error, a sign-in page or a proxy's own page. */
    @Test fun aFileIsThereWhenItsAddressAnswersWithAScript() {
        val seen = CopyOnWriteArrayList<String>()
        fun answer(req: HttpRequest): HttpResponse {
            seen += "${req.method} ${req.target} ${req.headers["authorization"]}"
            return when (req.path) {
                "/hacsfiles/ok.js" -> HttpResponse(200, mapOf("Content-Type" to "text/javascript"), "1".toByteArray())
                "/hacsfiles/proxy.js" -> HttpResponse(200, mapOf("Content-Type" to "text/html; charset=utf-8"), "starting".toByteArray())
                "/hacsfiles/moved.js" -> HttpResponse(302, mapOf("Location" to "/hacsfiles/ok.js"), ByteArray(0))
                "/hacsfiles/bad.js" -> HttpResponse.text(502, "no")
                else -> HttpResponse.text(404, "404: Not Found")
            }
        }
        val ha = HttpServer(0, ::answer, bindAddress = InetAddress.getByName("127.0.0.1"), workers = 2).also { it.start() }
        try {
            val there = LateScripts(testSession(haBase = "http://127.0.0.1:${ha.localPort}/", accessToken = { "made-up-token" })).there
            val on = "http://127.0.0.1:${ha.localPort}"
            assertTrue(there("/hacsfiles/ok.js?hacstag=1"))
            assertEquals(listOf("GET /hacsfiles/ok.js?hacstag=1 Bearer made-up-token"), seen)
            assertTrue(there("/hacsfiles/moved.js"))
            assertTrue(there("$on/hacsfiles/ok.js"))
            for (file in listOf("/hacsfiles/proxy.js", "/hacsfiles/bad.js", "/hacsfiles/none.js")) assertFalse(file, there(file))
        } finally {
            ha.stop()
        }
    }

    private companion object {
        const val MUSHROOM = "/hacsfiles/lovelace-mushroom/mushroom.js?hacstag=1"
        const val GONE = "/local/gone.js"
    }
}

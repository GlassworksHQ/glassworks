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
    private var cards = 0
    private val any by lazy { Card() }
    private val late by lazy {
        LateScripts(
            testSession(
                haConfig = { config }, haConnectionEpoch = { epoch },
                watchConfig = { w -> watchers += w; { watchers -= w } },
            ),
        ).also { it.there = { file -> asked += file; file in served } }
    }

    private inner class Card(private val page: Boolean = true, override val key: String = "card ${cards++}", override val viewIndex: Int = 0) : LateScriptCard {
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

    private fun underWay() = (LateScripts::class.java.getDeclaredField("asking").apply { isAccessible = true }.get(late) as Map<*, *>).isNotEmpty()

    private fun heard(state: String) {
        config = JSONObject().put("state", state)
        watchers.forEach { it(config) }
        settle()
    }

    @Test fun oneRequestForAllTheCardsThatMissAFile() {
        val cards = List(5) { Card() }
        cards.forEach { late.wait(it, setOf(MUSHROOM), again = emptySet()) }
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
        late.wait(Card(), setOf(GONE), again = emptySet())
        pass(1_999)
        assertEquals(0, asked.size)
        pass(1); assertEquals("after 2 s", 1, asked.size)
        pass(8_000); assertEquals("10 s", 2, asked.size)
        pass(50_000); assertEquals("60 s", 3, asked.size)
        pass(24 * 3_600_000L); assertEquals("and no more", 3, asked.size)

        late.shown(any); late.shown(any); settle()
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
        late.wait(card, setOf(MUSHROOM), again = emptySet())
        pass(2_000); pass(8_000); pass(5_000)
        assertEquals(2, asked.size)
        late.shown(any); late.shown(any); settle()
        assertEquals("one now", 3, asked.size)
        pass(49_999); assertEquals(3, asked.size)
        pass(1); assertEquals("the round's last one still comes", 4, asked.size)
        pass(3_600_000); assertEquals(4, asked.size)

        served += MUSHROOM
        late.shown(any); settle()
        assertEquals(listOf(MUSHROOM), card.got)
    }

    /** A new connection, and one card is quicker to say what it misses than Home Assistant is to say that it runs. */
    @Test fun aNewConnectionStartsTheTriesOfEveryCardsFilesOver() {
        val one = Card(); val other = Card()
        late.wait(one, setOf(GONE), again = emptySet())
        late.wait(other, setOf(MUSHROOM), again = emptySet())
        pass(2_000); pass(8_000); pass(50_000); pass(3_600_000)
        fun tries() = listOf(GONE, MUSHROOM).map { f -> asked.count { it == f } }
        assertEquals(listOf(3, 3), tries())
        epoch++
        late.wait(one, setOf(GONE), again = setOf(GONE))
        pass(2_000); pass(8_000); pass(50_000); pass(3_600_000)
        assertEquals(listOf(6, 6), tries())
    }

    @Test fun aNewCardForAFileWhoseTriesAreOverGetsOneTry() {
        late.wait(Card(), setOf(GONE), again = emptySet())
        pass(2_000); pass(8_000); pass(50_000)
        assertEquals(3, asked.size)
        late.wait(Card(), setOf(GONE), again = emptySet())
        pass(3_600_000)
        assertEquals(4, asked.size)
    }

    @Test fun onlyTheFileThatIsThereGoesBackAndOnlyToTheCardsThatMissIt() {
        val both = Card(); val one = Card(); val other = Card()
        late.wait(both, setOf(MUSHROOM, GONE), again = emptySet())
        late.wait(one, setOf(MUSHROOM), again = emptySet())
        late.wait(other, setOf(GONE), again = emptySet())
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
        late.wait(card, setOf(MUSHROOM), again = emptySet())
        repeat(50) {
            val before = card.got.size
            pass(60_000)
            if (card.got.size > before) late.wait(card, setOf(MUSHROOM), again = setOf(MUSHROOM))
        }
        assertEquals(3, asked.size)
        assertEquals(3, card.got.size)
        late.shown(any); settle()
        assertEquals(4, card.got.size)
    }

    @Test fun aCardThatLeftIsNotWaitedForNorTold() {
        val left = Card(); val stays = Card()
        late.wait(left, setOf(MUSHROOM), again = emptySet())
        late.wait(stays, setOf(MUSHROOM), again = emptySet())
        late.leave(left)
        served += MUSHROOM
        pass(2_000)
        assertEquals(emptyList<String>(), left.got)
        assertEquals(listOf(MUSHROOM), stays.got)

        // The last one leaves: no request, no timer, nobody listening, also with a request under way.
        served.clear(); asked.clear()
        late.wait(stays, setOf(GONE), again = emptySet())
        late.leave(stays)
        pass(3_600_000)
        heard("STARTING"); heard("RUNNING"); late.shown(any); settle()
        assertEquals(emptyList<String>(), asked)
        assertTrue(watchers.isEmpty())
        val gone = Card()
        val answer = java.util.concurrent.CountDownLatch(1)
        late.there = { file -> asked += file; answer.await(10, java.util.concurrent.TimeUnit.SECONDS) }
        late.wait(gone, setOf("/local/other.js"), again = emptySet())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_000))
        awaitCondition("the request is under way", tick = { idle() }) { asked.isNotEmpty() }
        late.leave(gone)
        answer.countDown() // and only now the answer
        settle()
        assertEquals("an answer after it left", emptyList<String>(), gone.got)
    }

    /** Each file has its own tries: a second one a page misses has all of them, and gives the first no more. */
    @Test fun aSecondMissingFileHasItsOwnTries() {
        val card = Card()
        late.wait(card, setOf(GONE), again = emptySet())
        pass(1_000)
        late.wait(card, setOf(GONE, MUSHROOM), again = emptySet())
        pass(1_000)
        assertEquals(listOf(GONE), asked)
        pass(1_000)
        assertEquals(listOf(GONE, MUSHROOM), asked)
        pass(8_000); pass(50_000); pass(3_600_000)
        assertEquals(listOf(3, 3), listOf(GONE, MUSHROOM).map { f -> asked.count { it == f } })
    }

    /** One file is there and never loads, another never comes: the page says both each time, for as long as it lives. */
    @Test fun aFileThatNeverLoadsBesideOneThatNeverComesEndsToo() {
        served += MUSHROOM
        val card = Card()
        late.wait(card, setOf(MUSHROOM, GONE), again = emptySet())
        repeat(400) {
            val before = card.got.size
            pass(2_000)
            if (card.got.size > before) late.wait(card, setOf(GONE, MUSHROOM), again = setOf(MUSHROOM))
        }
        assertEquals(listOf(3, 3), listOf(GONE, MUSHROOM).map { f -> asked.count { it == f } })
        // And with a card that's built again for it each time, saying nothing of what the one before it had.
        val built = Card(key = card.key)
        late.renew(card); late.leave(card)
        late.wait(built, setOf(MUSHROOM, GONE), again = emptySet())
        pass(3_600_000)
        assertEquals("no more", 6, asked.size)
    }

    /** What a page says can't start tries: not even one that takes it back and says it again for as long as it lives. */
    @Test fun aPageThatChangesItsMindGetsNoMoreTries() {
        val card = Card()
        repeat(400) {
            late.wait(card, setOf(GONE), again = emptySet())
            pass(2_000)
            late.wait(card, emptySet(), again = emptySet())
        }
        assertEquals(3, asked.size)
    }

    /** The same card on two views: what one of them had is none of the other's. */
    @Test fun aTwinOnAnotherViewHasItsOwnFirstTry() {
        served += MUSHROOM
        val one = Card(key = "twin")
        late.wait(one, setOf(MUSHROOM), again = emptySet())
        repeat(4) { val had = one.got.size; pass(60_000); if (one.got.size > had) late.wait(one, setOf(MUSHROOM), again = setOf(MUSHROOM)) }
        assertEquals(3, asked.size)
        late.renew(one); late.leave(one)
        late.wait(Card(key = "twin"), setOf(MUSHROOM), again = emptySet())
        pass(3_600_000)
        assertEquals("built again on its own view, it's the same card", 3, asked.size)
        val twin = Card(key = "twin", viewIndex = 1)
        late.wait(twin, setOf(MUSHROOM), again = emptySet())
        pass(3_600_000)
        assertEquals(4, asked.size)
        assertEquals(listOf(MUSHROOM), twin.got)
    }

    /** One request at a time, and none of them on the threads the pictures load on. */
    @Test fun aHostThatDoesNotAnswerHoldsUpNothingElse() {
        val hold = java.util.concurrent.CountDownLatch(1)
        val threads = CopyOnWriteArrayList<String>()
        late.there = { threads += Thread.currentThread().name; hold.await(); false }
        try {
            late.wait(Card(), (1..5).map { "/local/$it.js" }.toSet(), again = emptySet())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_000))
            awaitCondition("the first one is asked for", tick = { idle() }) { threads.isNotEmpty() }
            val pictures = java.util.concurrent.CountDownLatch(8)
            repeat(8) { dev.glassworks.engine.vitro.ui.ImagePool.executor.execute { pictures.countDown() } }
            assertTrue("pictures go on", pictures.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals("one at a time", 1, threads.size)
        } finally { hold.countDown() }
        settle()
        assertEquals(setOf("vitro-late-scripts"), threads.toSet())
        assertEquals(5, threads.size)
    }

    /** A host that doesn't answer takes 13 s a file: what waits in line behind it goes with the last card that misses it. */
    @Test fun whatNobodyMissesAnyMoreIsNotAskedFor() {
        val hold = java.util.concurrent.CountDownLatch(1)
        late.there = { file -> asked += file; hold.await(10, java.util.concurrent.TimeUnit.SECONDS); false }
        val leaves = Card(); val stays = Card()
        try {
            late.wait(leaves, (1..5).map { "/local/$it.js" }.toSet(), again = emptySet())
            late.wait(stays, setOf("/local/4.js"), again = emptySet())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_000))
            awaitCondition("the first one is asked for", tick = { idle() }) { asked.isNotEmpty() }
            late.leave(leaves)
        } finally { hold.countDown() }
        settle()
        assertEquals(listOf("/local/1.js", "/local/4.js"), asked)
        // It's back: the files that weren't asked for still have all their tries.
        late.leave(stays)
        late.wait(leaves, setOf("/local/2.js"), again = emptySet())
        pass(2_000); pass(8_000); pass(50_000); pass(3_600_000)
        assertEquals(3, asked.count { it == "/local/2.js" })
    }

    @Test fun aCardWithoutAPageOrADashboardIsKeptForTheNextOpening() {
        val card = Card(page = false)
        late.wait(card, setOf(MUSHROOM), again = emptySet())
        served += MUSHROOM
        pass(2_000); pass(8_000); pass(50_000); pass(3_600_000)
        assertEquals("bounded, like any other", 3, asked.size)
        late.shown(any); settle()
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

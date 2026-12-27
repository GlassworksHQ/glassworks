/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import dev.glassworks.PanelExtensions.Offer
import dev.glassworks.pane.PaneChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** One Continue answers for the panes and for the shards of our own that are asked about with them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PanesQuestionTest {
    private val photos = Offer("photos", "Photos", "p", listOf("network"), "Glassworks")
    private val intercom = Offer("intercom", "Intercom", "i", listOf("network"), "Glassworks")
    private val theirs = Offer("tides", "Tides", "When the water comes.", listOf("network"), "Harbour Labs")

    private val on = hashMapOf("Voice" to true, "Music" to false)
    private var musicFails: String? = null
    private fun pane(title: String) = SetupPane(PaneChoice(title, "", on = { on.getValue(title) }, apply = { v -> musicFails.takeIf { title == "Music" && v } ?: run { on[title] = v; null } }, icon = ""), emptyList())
    private val panes = PanesStep(listOf(pane("Voice"), pane("Music")), start = { r, _ -> r.run() })

    private val installs = ArrayList<Pair<String, (String?) -> Unit>>()
    private var answered = false
    private var waits: (() -> Unit)? = null
    private lateinit var shards: ShardsInSetup
    private lateinit var q: PanesQuestion
    private val outcomes = ArrayList<PanesQuestion.Outcome>()

    private fun with(vararg offers: Offer) {
        shards = ShardsInSetup({ offers.toList() }, { id, done -> installs += id to done }, post = { it() }, answered = { answered }, markAnswered = { answered = true })
        q = PanesQuestion(panes, shards, post = { it() }, later = { ms, run -> assertEquals(ShardsStep.WAIT_MS, ms); waits = run }, background = { it() })
    }

    private fun go(voice: Boolean = true, music: Boolean = false) = q.answer(booleanArrayOf(voice, music), 1_000) { outcomes += it }
    private fun ownStep() = ShardsStep(shards, { answered }, { answered = true })

    @Test fun onlyOursAreAskedAboutHere() {
        with(photos, intercom, theirs)
        assertEquals(listOf(photos, intercom), q.extras)
        go()
        assertNull(outcomes.single().problem)
        assertEquals("theirs still has its own step", listOf(theirs), shards.left)
        assertFalse(answered)
        assertFalse(ownStep().done())
    }

    @Test fun withOnlyOursNoSecondQuestionComes() {
        with(photos, intercom)
        assertFalse("asked by its own step where the panes aren't asked about", ownStep().done())
        go()
        assertTrue(answered)
        assertTrue(ownStep().done())
        assertEquals("nothing was picked", 0, installs.size)
        assertEquals("their tiles stay for whoever comes back", listOf(photos, intercom), q.extras)
    }

    @Test fun oneContinueTurnsOnThePaneAndAddsTheShard() {
        with(photos, intercom)
        q.pick(photos, true, preview = false)
        go(music = true)
        assertEquals(true, on["Music"])
        assertEquals(listOf("photos"), installs.map { it.first })
        assertEquals("it waits for the download", 0, outcomes.size)
        installs[0].second(null)
        assertNull(outcomes.single().problem)
        assertTrue(shards.needsRestart)
        waits!!()
        assertEquals("once", 1, outcomes.size)
    }

    @Test fun aSlowDownloadDoesntHoldItUp() {
        with(photos)
        q.pick(photos, true, preview = false)
        go()
        waits!!()
        assertNull(outcomes.single().problem)
        assertTrue(answered)
        installs[0].second("the network is gone")
        assertEquals("the dashboard tells that one", 1, shards.failures.size)
    }

    @Test fun aDownloadThatFailsIsSaidHereAndOnlyHere() {
        with(photos)
        q.pick(photos, true, preview = false)
        go()
        installs[0].second("the network is gone")
        assertTrue(outcomes.single().problem!!, "the network is gone" in outcomes.single().problem!!)
        assertEquals(emptyList<Int>(), outcomes.single().failed)
        assertEquals(0, shards.failures.size)
        assertFalse("and it's off again", q.picked(photos, preview = false))
        go()
        assertNull("the next Continue goes on", outcomes.last().problem)
    }

    @Test fun aPaneThatDoesntStartIsNamedAndNothingCountsAsAnswered() {
        with(photos)
        musicFails = "no sound"
        go(music = true)
        assertEquals(listOf(1), outcomes.single().failed)
        assertFalse(panes.chosen)
        assertFalse(answered)
        go(music = false)
        assertNull("on without it", outcomes.last().problem)
        assertTrue(answered)
    }

    /** Kiln has asked about them on its own screen, or the panel was set up before. */
    @Test fun onceAnsweredElsewhereTheyArentAskedAboutHere() {
        answered = true
        with(photos)
        assertEquals(emptyList<Offer>(), q.extras)
        go()
        assertNull(outcomes.single().problem)
    }

    @Test fun aPreviewPicksNothingForReal() {
        with(photos)
        q.pick(photos, true, preview = true)
        assertTrue(q.picked(photos, preview = true))
        assertFalse(q.picked(photos, preview = false))
    }

    @Test fun withoutShardsItsThePanesAlone() {
        q = PanesQuestion(panes, null, post = { it() }, later = { _, _ -> error("nothing to wait for") }, background = { it() })
        go()
        assertNull(outcomes.single().problem)
        assertEquals(emptyList<Offer>(), q.extras)
    }
}

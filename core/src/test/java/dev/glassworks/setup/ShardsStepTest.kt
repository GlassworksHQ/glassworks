/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import dev.glassworks.PanelExtensions.Offer
import dev.glassworks.pane.SetupCard
import dev.glassworks.pane.SetupHost
import dev.glassworks.pane.SetupScreen
import dev.glassworks.ui.ChoiceTile
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Setup's shards (#1878): all off to start with, added one after the other, and never in the way. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShardsStepTest {
    private val offers = listOf(Offer("photos", "Photos", "p", listOf("network")), Offer("intercom", "Intercom", "i", listOf("network", "microphone", "speaker")))

    private class Card : SetupCard {
        var status: String? = null; var content: View? = null
        var enabled = true; var primary: (() -> Unit)? = null
        override fun title(text: String) = Unit
        override fun body(text: String?) = Unit
        override fun status(text: String?, tone: SetupCard.Tone) { status = text }
        override fun qr(url: String?) = Unit
        override fun content(view: View?) { content = view }
        override fun primary(text: String, enabled: Boolean, onClick: () -> Unit) { this.enabled = enabled; primary = onClick }
        override fun secondary(text: String?, onClick: () -> Unit) = Unit
        override fun tightButtons() = Unit
        fun tiles() = (content as ViewGroup).let { g -> (0 until g.childCount).map { g.getChildAt(it) as ChoiceTile } }
    }

    /** What the app has on disk about it. */
    private var kept: String? = null

    private inner class Rig(offered: List<Offer> = offers, preview: Boolean = false, over: ShardsInSetup? = null) {
        val installs = ArrayList<Pair<String, (String?) -> Unit>>()
        val shards = over ?: ShardsInSetup({ offered }, { id, done -> installs += id to done }, { kept }, { kept = it }, post = { it() })
        var answered = false
        var next = 0
        val step = ShardsStep(shards, { answered }, { answered = true })
        val card = Card()
        private val asPreview = preview
        private val screen: SetupScreen = step.screen(RuntimeEnvironment.getApplication(), object : SetupHost {
            override val preview: Boolean = asPreview
            override fun redraw() = draw()
            override fun next() { next++ }
        })
        private fun draw() { screen.bind(card, entered = false) }
        fun enter() = screen.bind(card, entered = true)
        init { enter() }
        fun pick(i: Int) = card.tiles()[i].performClick()
        fun go() = card.primary!!()
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test fun allOffToStartWithAndContinueAddsNothing() {
        val r = Rig()
        assertEquals(listOf(false, false), r.card.tiles().map { it.on })
        assertFalse(r.step.done())
        r.go()
        assertTrue(r.step.done())
        assertEquals(1, r.next)
        assertTrue(r.installs.isEmpty())
        assertFalse(r.shards.needsRestart)
    }

    @Test fun nothingToOfferIsNoStep() = assertTrue(Rig(emptyList()).step.done())

    @Test fun anotherContinueWaitsForTheDownloadAndItsAnswer() {
        val r = Rig()
        r.pick(0)
        r.go()
        r.go()
        r.enter()
        assertFalse(r.card.enabled)
        r.go()
        assertEquals(0, r.next)
        assertFalse(r.answered)
        r.installs.single().second("No network.")
        assertEquals("Photos didn't download: No network. Try again, or add it later in Settings.", r.card.status)
        assertTrue(r.card.enabled)
        r.go()
        assertEquals(1, r.next)
    }

    @Test fun thePickedOnesAreAddedOneAfterTheOtherThenItGoesOn() {
        val r = Rig()
        r.pick(0); r.pick(1)
        r.go()
        assertEquals(listOf("photos"), r.installs.map { it.first })
        assertFalse("one Continue", r.card.enabled)
        r.pick(0)
        assertTrue("locked while it adds", r.card.tiles()[0].on)
        r.installs[0].second(null)
        assertEquals(listOf("photos", "intercom"), r.installs.map { it.first })
        assertEquals(0, r.next)
        r.installs[1].second(null)
        assertEquals(1, r.next)
        assertTrue(r.answered && r.shards.needsRestart)
        assertEquals(2, r.shards.added)
    }

    /** No network, no room, a bad download: said in one line, the other one is still added, and Continue goes on. */
    @Test fun aFailureIsSaidOnceAndGoesOn() {
        val r = Rig()
        r.pick(0); r.pick(1)
        r.go()
        r.installs[0].second("There isn't enough free space on the panel.")
        r.installs[1].second(null)
        assertEquals(0, r.next)
        assertEquals("Photos didn't download: There isn't enough free space on the panel. Try again, or add it later in Settings.", r.card.status)
        assertEquals("its tile goes", listOf(false, true), r.card.tiles().map { it.on })
        r.go()
        assertEquals(1, r.next)
        assertEquals("nothing is tried twice", 2, r.installs.size)
        assertTrue(r.shards.needsRestart)
        assertTrue("said already", r.shards.failures.isEmpty())
    }

    /** Picked again after it failed, it's tried again. */
    @Test fun aFailedOneCanBeTriedAgain() {
        val r = Rig()
        r.pick(0)
        r.go()
        r.installs[0].second("no network")
        r.pick(0)
        assertNull("said, and over", r.card.status)
        r.go()
        assertEquals(listOf("photos", "photos"), r.installs.map { it.first })
        assertEquals(0, r.next)
        r.installs[1].second(null)
        assertEquals(1, r.next)
        assertEquals(1, r.shards.added)
        assertTrue(r.shards.needsRestart && r.shards.failures.isEmpty())
    }

    /** Each says its own reason. */
    @Test fun twoFailuresSayTwoReasons() {
        val r = Rig()
        r.pick(0); r.pick(1)
        r.go()
        r.installs[0].second("no network")
        r.installs[1].second("no room")
        assertEquals("Photos didn't download: no network Try again, or add it later in Settings.\nIntercom didn't download: no room Try again, or add it later in Settings.", r.card.status)
        r.pick(0); r.pick(1)
        r.go()
        r.installs[2].second("no network")
        r.installs[3].second("no network")
        assertEquals("one reason, said once", "Photos, Intercom didn't download: no network Try again, or add it later in Settings.", r.card.status)
    }

    /** What it uses is there to read before it's picked, in the words Settings has for it. */
    @Test fun aTileSaysWhatItsShardUses() {
        val lines = Rig().card.tiles().map { it.line.text.toString() }
        assertTrue(lines[0], lines[0].endsWith("Uses: Network"))
        assertTrue(lines[1], lines[1].endsWith("Uses: Network, Microphone, Speaker"))
        val r = Rig()
        assertEquals("Add", r.card.tiles()[0].word.text.toString())
        r.pick(0)
        assertEquals("not added yet", "Picked", r.card.tiles()[0].word.text.toString())
    }

    @Test fun oneFromSomebodyElseSaysWhoMadeIt() {
        val r = Rig(listOf(Offer("tides", "Tides", "When the water comes.", listOf("network"), "Harbour Labs"), Offer("photos", "Photos", "p", listOf("network"), "Glassworks")))
        val (theirs, ours) = r.card.tiles().map { it.line.text.toString() }
        assertTrue(theirs, "Made by Harbour Labs" in theirs)
        assertFalse(ours, "Made by" in ours)
    }

    /** A slow download goes on behind the next steps. If it fails there, the dashboard says so. */
    @Test fun aSlowDownloadDoesntHoldSetupUp() {
        val r = Rig()
        r.pick(1)
        r.go()
        pass(ShardsStep.WAIT_MS + 100)
        assertEquals(1, r.next)
        assertTrue(r.answered && r.shards.busy)
        r.installs[0].second("no luck")
        assertEquals("not twice", 1, r.next)
        assertFalse(r.shards.needsRestart)
        val says = ShardsNote.of(r.shards)!!
        assertEquals("Intercom isn't here yet", says.title)
        assertEquals("no luck\nAdd it in Settings when you like.", says.body)
        assertFalse(says.restart)
        r.shards.told(says.those)
        assertNull("once", ShardsNote.of(r.shards))
        assertNull(kept)
    }

    /** One that lands once setup is over runs from the app's next start, and says so. */
    @Test fun oneThatComesLateSaysItNeedsARestart() {
        val r = Rig()
        r.pick(0)
        r.go()
        pass(ShardsStep.WAIT_MS + 100)
        assertNull("nothing while it downloads", ShardsNote.of(r.shards))
        r.installs[0].second(null)
        val says = ShardsNote.of(r.shards)!!
        assertEquals("Photos is ready", says.title)
        assertTrue(says.restart)
        // The app restarts: it runs now, and there's nothing to say.
        val next = Rig(offered = offers.drop(1))
        next.shards.start()
        assertNull(ShardsNote.of(next.shards))
        assertNull(kept)
        assertTrue(next.installs.isEmpty())
    }

    /** The app restarted before a failure was told. */
    @Test fun aFailureOutlivesTheRestart() {
        val r = Rig()
        r.pick(0)
        r.go()
        pass(ShardsStep.WAIT_MS + 100)
        r.installs[0].second("no network")
        val next = Rig()
        next.shards.start()
        assertEquals("Photos isn't here yet", ShardsNote.of(next.shards)!!.title)
        assertTrue("not tried by itself", next.installs.isEmpty())
    }

    /** The app restarted in the middle of a download: it starts again, once, and what comes of that is told. */
    @Test fun aDownloadThatARestartCutOffStartsAgainOnce() {
        val r = Rig()
        r.pick(0); r.pick(1)
        r.go()
        r.installs[0].second(null) // Photos is in, Intercom still comes
        val second = Rig(offered = offers.drop(1))
        second.shards.start()
        assertEquals(listOf("intercom"), second.installs.map { it.first })
        assertTrue(second.shards.busy)
        assertNull(ShardsNote.of(second.shards))
        // Cut off again: said, not tried for ever.
        val third = Rig(offered = offers.drop(1))
        third.shards.start()
        assertTrue(third.installs.isEmpty())
        assertEquals("The app restarted before the download was done.\nAdd it in Settings when you like.", ShardsNote.of(third.shards)!!.body)
        // Not cut off: it's ready.
        kept = null
        second.installs[0].second(null)
        assertEquals("Intercom is ready", ShardsNote.of(second.shards)!!.title)
    }

    /** Whoever comes back to the step reads there what failed meanwhile, and the dashboard doesn't say it again. */
    @Test fun backOnTheStepALateFailureIsSaidThere() {
        val r = Rig()
        r.pick(0)
        r.go()
        pass(ShardsStep.WAIT_MS + 100)
        r.installs[0].second("no network")
        val back = Rig(over = r.shards)
        assertEquals("Photos didn't download: no network Try again, or add it later in Settings.", back.card.status)
        assertNull(ShardsNote.of(r.shards))
    }

    /** What a preview picks stays the preview's. */
    @Test fun aPreviewsPicksAreNotSetups() {
        val p = Rig(preview = true)
        p.pick(0)
        assertTrue(p.card.tiles()[0].on)
        p.go()
        val real = Rig(over = p.shards)
        assertEquals(listOf(false, false), real.card.tiles().map { it.on })
        real.go()
        assertTrue(p.installs.isEmpty())
        p.shards.forgetPreview()
        assertEquals(listOf(false, false), Rig(preview = true, over = p.shards).card.tiles().map { it.on })
    }

    @Test fun aPreviewAddsAndAnswersNothing() {
        val r = Rig(preview = true)
        r.pick(0)
        r.go()
        assertTrue(r.installs.isEmpty())
        assertFalse(r.answered)
        assertEquals(1, r.next)
    }

}

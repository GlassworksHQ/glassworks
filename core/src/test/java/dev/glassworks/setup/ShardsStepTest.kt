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
    private val offers = listOf(Offer("photos", "Photos", "p", listOf("network")), Offer("intercom", "Intercom", "i", listOf("network")))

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

    private inner class Rig(offered: List<Offer> = offers, preview: Boolean = false) {
        val installs = ArrayList<Pair<String, (String?) -> Unit>>()
        val shards = ShardsInSetup({ offered }, { id, done -> installs += id to done }, post = { it() })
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
        init { screen.bind(card, entered = true) }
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
        assertEquals("Photos: There isn't enough free space on the panel.", r.card.status)
        assertEquals("its tile goes", listOf(false, true), r.card.tiles().map { it.on })
        r.go()
        assertEquals(1, r.next)
        assertEquals("nothing is tried twice", 2, r.installs.size)
        assertTrue(r.shards.needsRestart)
        assertTrue("said already", r.shards.failedLate.isEmpty())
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
        assertTrue(r.shards.needsRestart && r.shards.failedLate.isEmpty())
    }

    /** A slow download goes on behind the next steps. If it fails there, the end says so. */
    @Test fun aSlowDownloadDoesntHoldSetupUp() {
        val r = Rig()
        r.pick(1)
        r.go()
        pass(ShardsStep.WAIT_MS + 100)
        assertEquals(1, r.next)
        assertTrue(r.answered && r.shards.busy)
        r.installs[0].second("no luck")
        assertEquals("not twice", 1, r.next)
        assertEquals(mapOf("Intercom" to "no luck"), r.shards.failedLate)
        assertFalse(r.shards.needsRestart)
    }

    @Test fun aPreviewAddsAndAnswersNothing() {
        val r = Rig(preview = true)
        r.pick(0)
        r.go()
        assertTrue(r.installs.isEmpty())
        assertFalse(r.answered)
        assertEquals(1, r.next)
    }

    @Test fun kilnAnswersItToo() {
        val r = Rig()
        assertNull(r.step.ops.getValue("answer").run(org.json.JSONObject()))
        assertTrue(r.step.done())
    }
}

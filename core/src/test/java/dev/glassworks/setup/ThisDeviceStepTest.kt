/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.view.View
import dev.glassworks.pane.SetupCard
import dev.glassworks.pane.SetupHost
import dev.glassworks.update.SilentUpdates
import dev.glassworks.update.SilentUpdatesStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ThisDeviceStepTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private class Card : SetupCard {
        var title = ""; var qr: String? = null; var content: View? = null
        var primaryText = ""; var primary: (() -> Unit)? = null
        var secondaryText: String? = null; var secondary: (() -> Unit)? = null
        override fun title(text: String) { title = text }
        override fun body(text: String?) {}
        override fun status(text: String?, tone: SetupCard.Tone) {}
        override fun qr(url: String?) { qr = url }
        override fun content(view: View?) { content = view }
        override fun primary(text: String, enabled: Boolean, onClick: () -> Unit) { primaryText = text; primary = onClick }
        override fun secondary(text: String?, onClick: () -> Unit) { secondaryText = text; secondary = onClick }
        var more = emptyList<Pair<String, String>>()
        override fun more(title: String, items: List<Pair<String, String>>) { more = items }
        override fun tightButtons() {}
    }

    private class Rig(var grants: ThisDeviceStep.Grants?, val opens: Boolean = true) {
        var answered = false
        var next = 0
        var home = 0
        var admin = 0
        var redraws = 0
        val step = ThisDeviceStep({ grants }, { answered }, { answered = true }, { home++; opens }, { admin++; opens })
        val host = object : SetupHost {
            override val preview = false
            override fun redraw() { this@Rig.redraws++ }
            override fun next() { this@Rig.next++ }
        }
        val screen by lazy { step.screen(RuntimeEnvironment.getApplication(), host) }
    }

    private fun bound(r: Rig) = Card().also { r.screen.bind(it, entered = true) }

    private fun row(card: Card, i: Int) = (card.content as android.view.ViewGroup).getChildAt(i)

    private fun details(card: Card): List<String> = (card.content as android.view.ViewGroup).let { rows ->
        (0 until rows.childCount).map { i ->
            fun texts(v: View): List<String> = if (v.visibility != View.VISIBLE) emptyList() else if (v is android.widget.TextView) listOf(v.text.toString())
                else if (v is android.view.ViewGroup) (0 until v.childCount).flatMap { texts(v.getChildAt(it)) } else emptyList()
            texts(rows.getChildAt(i)).joinToString(" | ")
        }
    }

    @Test fun itShowsOnlyWhenSomethingAKilnInstallGrantsIsMissing() {
        assertTrue("after a Kiln install", Rig(ThisDeviceStep.Grants(home = true, admin = true)).step.done())
        assertTrue("not read yet", Rig(null).step.done())
        assertFalse(Rig(ThisDeviceStep.Grants(home = false, admin = true)).step.done())
        assertFalse(Rig(ThisDeviceStep.Grants(home = true, admin = false)).step.done())
    }

    @Test fun eachRowAsksForItsOwnAndContinueAnswersTheStep() {
        val r = Rig(ThisDeviceStep.Grants(home = false, admin = false))
        var card = bound(r)
        assertNull("no QR code: everything here is a tap on the tablet", card.qr)
        assertTrue(details(card).toString(), details(card)[0].endsWith("Turn on") && details(card)[1].endsWith("Turn on"))
        row(card, 1).performClick()
        assertEquals(0 to 1, r.home to r.admin)
        row(card, 0).performClick()
        assertEquals(1 to 1, r.home to r.admin)
        r.grants = ThisDeviceStep.Grants(home = true, admin = true)
        assertFalse("drawn, so it stays until answered", r.step.done())
        card = bound(r)
        assertTrue(details(card).toString(), details(card)[0].endsWith("On") && details(card)[1].endsWith("On"))
        row(card, 0).performClick()
        assertEquals("allowed already: nothing to ask", 1, r.home)
        assertEquals("Continue", card.primaryText)
        card.primary!!()
        assertTrue(r.step.done())
        assertEquals(1, r.next)
    }

    /** Silent updates is a row here where one switch of Android's allows them, and no step of its own after that. */
    @Test fun silentUpdatesIsARowWhereOneSwitchAllowsThem() {
        var answer: SilentUpdates = SilentUpdates.UnknownAppsOff
        var answered = false
        var updates = false
        val silent = SilentUpdatesStep({ answer }, { updates }, { updates = true })
        val step = ThisDeviceStep({ ThisDeviceStep.Grants(home = false, admin = false) }, { answered }, { answered = true }, { true }, { true }, silent)
        val card = Card()
        val screen = step.screen(RuntimeEnvironment.getApplication(), Rig(null).host)
        screen.bind(card, entered = true)
        assertEquals(3, details(card).count { it.isNotEmpty() })
        assertTrue(details(card)[2], details(card)[2].startsWith("Stay up to date") && details(card)[2].endsWith("Turn on"))
        card.primary!!()
        assertTrue("both are answered", answered && silent.done())
        // One that needs Kiln keeps its own step, with its code.
        answer = SilentUpdates.OldAndroid("9")
        updates = false
        screen.bind(card, entered = true)
        assertEquals(2, details(card).count { it.isNotEmpty() })
        card.primary!!()
        assertFalse(silent.done())
    }

    @Test fun theScreenRowSaysWhatTheDialogIsForAndHowToUndoIt() {
        val card = bound(Rig(ThisDeviceStep.Grants(home = true, admin = false)))
        assertTrue(details(card)[1], "Turns the screen off when nobody's using it." in details(card)[1])
        // Android's own name for it, and the way back, are under More.
        val more = card.more.single { it.first == ThisDeviceStep.SCREEN }.second
        assertTrue(more, "device admin" in more && "uninstall" in more)
        assertTrue(ThisDeviceStep.ADMIN_EXPLANATION.contains("turns the screen off") && ThisDeviceStep.ADMIN_EXPLANATION.contains("uninstall"))
    }

    @Test fun aDoneStepOpenedAgainStaysDone() {
        val r = Rig(ThisDeviceStep.Grants(home = true, admin = true))
        bound(r)
        assertTrue(r.step.done())
    }

    @Test fun continueAnswersItWithNothingAllowed() {
        val r = Rig(ThisDeviceStep.Grants(home = false, admin = false))
        bound(r).primary!!()
        assertTrue(r.answered)
        assertEquals(1, r.next)
    }

    @Test fun whenAndroidHasNothingToOpenTheRowSaysWhereToGoByHand() {
        val r = Rig(ThisDeviceStep.Grants(home = false, admin = false), opens = false)
        row(bound(r), 0).performClick()
        assertTrue(ThisDeviceStep.NO_HOME in details(bound(r))[0])
    }

    @Test fun aRowReadsTheGrantsAgainOnItsTap() {
        val r = Rig(ThisDeviceStep.Grants(home = true, admin = false))
        val card = bound(r)
        r.grants = ThisDeviceStep.Grants(home = true, admin = true) // allowed since this draw
        val before = r.redraws
        row(card, 1).performClick()
        assertEquals("no device admin dialog", 0, r.admin)
        assertEquals("redrawn instead", before + 1, r.redraws)
    }

}

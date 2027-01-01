/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.timers

import dev.glassworks.TimerBoard
import dev.glassworks.i18n.Language
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * The Timers pane in German (its draft de.json), and back: the words follow the HA profile's language at once, and
 * a key de.json leaves out ("1 h 30 min") is English's.
 */
class TimersLanguageTest {
    private val now = 50_000L
    private fun running(name: String, left: Int, active: Boolean = true) = TimerBoard.Shown(name, name, now + left * 1000L, active, left, 600)

    @Before fun setUp() {
        Language.android = { Locale.US }
        Language.reset()
    }

    @After fun tearDown() {
        Language.android = { Locale.getDefault() }
        Language.reset()
    }

    @Test
    fun germanThenEnglishAgain() {
        Language.setProfile("de")
        assertEquals("Timer · 4", TimerTexts.boardTitle(4))
        assertEquals("2 Timer abgelaufen", TimerTexts.done(listOf(TimerBoard.Done("Eier", 420, now), TimerBoard.Done("Nudeln", 600, now)), emptyList(), now).label)
        assertEquals("Timer für 7 Minuten", TimerTexts.done(listOf(TimerBoard.Done("Eier", 420, now)), emptyList(), now).sub)
        assertEquals("Timer für 1 h 15 min", TimerTexts.done(listOf(TimerBoard.Done("Brot", 4500, now)), emptyList(), now).sub)
        assertEquals("Timer für 7 Minuten und 1 h 15 min", TimerTexts.done(listOf(TimerBoard.Done("Eier", 420, now), TimerBoard.Done("Brot", 4500, now)), emptyList(), now).sub)
        assertEquals("Eier, Nudeln und Reis", TimerTexts.join(listOf("Eier", "Nudeln", "Reis")))
        assertEquals("Nudeln · pausiert", TimerTexts.tag(running("Nudeln", 30, active = false)))
        // Not in de.json: English's.
        assertEquals("1 h 30 min", TimerTexts.short(5400))
        assertEquals("Timer", running("", 30).label)

        Language.setProfile(null)
        assertEquals("Timers · 4", TimerTexts.boardTitle(4))
    }

    @Test
    fun anUnsupportedProfileUsesAndroidEnglish() {
        Language.setProfile("qaa") // Reserved for private use, so adding a translation cannot change this test.
        assertEquals("Timers · 4", TimerTexts.boardTitle(4))
        assertEquals("Paused", TimerTexts.boardTime(running("Pasta", 30, active = false), now))
    }
}

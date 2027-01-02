/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.device

import android.app.Application
import dev.glassworks.KioskPrefs
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Home Assistant's Screen mode and Idle timeout, in every order and at every pace a scene or a person sends them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SleepFromHomeTest {
    private val prefs = KioskPrefs(RuntimeEnvironment.getApplication())
    private var now = 1_000_000L
    private val sent = SleepFromHome(prefs) { now }

    private fun panel(mode: String, sec: Int) { now += 60_000; prefs.screenMode = mode; prefs.idleOffSec = sec }
    private fun has() = prefs.screenMode to prefs.idleOffSec

    /** The two of a scene, [apart] ms from each other. */
    private fun scene(mode: String, sec: Int, timeFirst: Boolean, apart: Long = 5) {
        now += 60_000
        if (timeFirst) sent.time(sec) else sent.mode(mode)
        now += apart
        if (timeFirst) sent.mode(mode) else sent.time(sec)
    }

    @Test fun aSceneMeansTheSameInEitherOrder() {
        for (timeFirst in listOf(true, false)) for (from in listOf("presence", "dim", "always")) for (times in 1..2) {
            fun check(mode: String, sec: Int, then: Int) {
                panel(from, 120)
                repeat(times) { scene(mode, sec, timeFirst) }
                assertEquals("$from, $mode with $sec, time first $timeFirst, $times times", mode to then, has())
            }
            check("always", 0, then = 120) // what a panel that stays on says, and the time it had stays
            check("always", 300, then = 300) // as 1.2.0 said it
            check("presence", 0, then = 0) // never, on purpose
            check("dim", 0, then = 0)
            check("presence", 30, then = 30)
            check("dim", 30, then = 30)
        }
    }

    /** Two scenes one right after the other, as an automation's: the second one counts, whole. */
    @Test fun theSecondOfTwoScenesCountsWhole() {
        for (first in listOf(true, false)) for (second in listOf(true, false)) {
            panel("presence", 120)
            scene("always", 0, first)
            now -= 60_000 - 20
            scene("presence", 0, second)
            assertEquals("$first $second", "presence" to 0, has())
            panel("presence", 120)
            scene("presence", 0, first)
            now -= 60_000 - 20
            scene("always", 0, second)
            sent.mode("presence")
            assertEquals("$first $second: it was never, before", "presence" to 0, has())
        }
    }

    @Test fun aZeroOfItsOwnIsNeverAndKeptWhileItSaysNothing() {
        panel("presence", 120)
        sent.time(0)
        assertEquals("presence" to 0, has())
        now += 60_000
        sent.mode("always")
        now += 60_000
        sent.mode("presence")
        assertEquals("somebody's choice, long before the mode", "presence" to 0, has())

        panel("always", 120)
        sent.time(0)
        now += 1_000
        sent.mode("presence")
        assertEquals("an automation repeats it, and a second later somebody picks another mode", "presence" to 120, has())
    }

    /** A busy panel or network: the 0 came first, and "always" seconds later. */
    @Test fun aSlowSceneThatKeepsTheScreenOnKeepsTheTimeToo() {
        for (again in listOf(false, true)) {
            panel("dim", 120)
            sent.time(0)
            if (again) sent.time(0)
            now += 3_000
            sent.mode("always")
            sent.mode("dim")
            assertEquals("dim" to 120, has())
        }
        panel("presence", 120)
        sent.time(0)
        prefs.idleOffSec = 300 // on the panel, meanwhile
        sent.mode("always")
        assertEquals("always" to 300, has())
    }

    /** The Panel night mode blueprint sends times alone, whichever version it's from. */
    @Test fun nightModeGoesOnAsItDid() {
        panel("always", 120)
        sent.time(20)
        assertEquals("presence" to 20, has())
        now += 36_000_000
        sent.time(0)
        assertEquals("on all day", "presence" to 0, has())
        now += 36_000_000
        sent.time(20)
        assertEquals("presence" to 20, has())
        panel("dim", 0)
        sent.time(20)
        assertEquals("dim" to 20, has())
    }
}

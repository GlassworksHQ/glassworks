/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.os.SystemClock

/**
 * Waits until a code dialog stands where it stays without a keyboard. A keyboard that was on its way when it was told to
 * stay down still comes up, lifts the dialog and goes again, and a picture taken meanwhile is cropped at a place the
 * dialog has left (`dialog-code-text-dark`, run 51621657062).
 */
object KeyboardDown {
    const val BUDGET_MS = 5_000L
    private const val POLL_MS = 100L

    /**
     * Whether `dumpsys input_method` says that a keyboard shows. The dialog's window can't: it is moved clear of the
     * keyboard, which then takes no room from it.
     */
    fun shown(dumpsys: String): Boolean = Regex("""\bmInputShown=true\b""").containsMatchIn(dumpsys)

    /**
     * [keyboardUp]: whether one shows now. [hold] tells it to stay down, again each time it shows. [place]: the dialog's on
     * the screen, null while there is none. True once no keyboard shows and the place is the same twice in a row.
     */
    fun <T : Any> await(
        keyboardUp: () -> Boolean, hold: () -> Unit, place: () -> T?,
        now: () -> Long = SystemClock::elapsedRealtime, sleep: (Long) -> Unit = SystemClock::sleep,
    ): Boolean {
        val until = now() + BUDGET_MS
        hold()
        var before: T? = null
        while (now() < until) {
            sleep(POLL_MS)
            if (keyboardUp()) { hold(); before = null; continue }
            val here = place()
            if (here != null && here == before) return true
            before = here
        }
        return false
    }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.device

import android.os.SystemClock
import dev.glassworks.KioskPrefs

/**
 * Home Assistant's *Screen mode* and *Idle timeout*. A scene has both and sends them at once, in any order, and means the two
 * together: what comes right after the other is read with it. With "always", a 0 is only what the panel says then, so the time
 * it had stays for later, and a time above 0, as a scene from 1.2.0 has it, is that time and no way out of "always".
 */
internal class SleepFromHome(private val prefs: KioskPrefs, private val now: () -> Long = SystemClock::elapsedRealtime) {
    /** A 0 that came [at], with no mode right before it; [before] is the time the panel had until then. */
    private class Zero(val at: Long, val before: Int)

    private var zero: Zero? = null

    /** When a mode came, until the time that goes with it does. */
    private var modeAt: Long? = null

    private fun recent(at: Long, within: Long) = now() - at < within

    @Synchronized
    fun mode(mode: String) {
        val z = zero
        zero = null
        modeAt = if (z == null) now() else null
        when {
            z == null -> Unit
            // Its 0 came first and wasn't meant for the mode before.
            mode == ALWAYS -> if (prefs.idleOffSec <= 0 && recent(z.at, LATE_MS)) prefs.idleOffSec = z.before
            recent(z.at, TOGETHER_MS) -> prefs.idleOffSec = 0
        }
        prefs.screenMode = mode
    }

    @Synchronized
    fun time(sec: Int) {
        val withMode = modeAt?.let { recent(it, TOGETHER_MS) } == true
        modeAt = null
        val before = zero?.takeIf { recent(it.at, LATE_MS) }?.before ?: prefs.idleOffSec
        zero = if (sec <= 0 && !withMode) Zero(now(), before) else null
        val always = prefs.screenMode == ALWAYS
        if (sec > 0 || !always) prefs.idleOffSec = sec
        if (sec > 0 && always && !withMode) prefs.screenMode = "presence"
    }

    private companion object {
        const val ALWAYS = "always"

        /** The two halves of a scene come within milliseconds. Nobody picks one and then the other as fast by hand. */
        const val TOGETHER_MS = 1_000L

        /** For a 0 that "always" follows, which means the same either way: a busy panel or network can keep the two apart. */
        const val LATE_MS = 5_000L
    }
}

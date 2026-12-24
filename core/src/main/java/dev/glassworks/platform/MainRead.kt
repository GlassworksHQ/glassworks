/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.platform

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Reads something that belongs to [main]'s thread for a page made on another thread, without letting the page hang: it
 * waits at most [waitMs]. While a read that ran out of time still hasn't run, the thread is busy, and later reads don't
 * wait or pile up behind it.
 */
class MainRead(private val main: Handler, private val waitMs: Long = 1_000) {
    @Volatile private var late: CountDownLatch? = null

    /** Runs [read] on the thread; false when it hasn't run in time (it still may). At once on the thread itself. */
    fun run(read: () -> Unit): Boolean {
        if (Looper.myLooper() == main.looper) { read(); return true }
        if (late.let { it != null && it.count > 0 }) return false
        val ran = CountDownLatch(1)
        if (!main.post { try { read() } finally { ran.countDown() } }) return false
        if (ran.await(waitMs, TimeUnit.MILLISECONDS)) return true
        late = ran
        return false
    }
}

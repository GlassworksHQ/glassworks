/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.os.SystemClock
import android.util.Log
import dev.glassworks.platform.Platform

/** Cold start on a panel, including the one at the end of setup. Only fixed labels go to logcat. */
internal object OpeningTime {
    private val start = Platform.processStartElapsedMs() ?: SystemClock.elapsedRealtime()

    fun mark(step: String) {
        val ms = SystemClock.elapsedRealtime() - start
        if (ms <= 60_000) Log.i("Glassworks.Open", "$step +${ms}ms")
    }
}

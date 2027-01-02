/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log

/**
 * The app's one restart that is asked for and hasn't happened yet. It belongs to the process, so it outlives the activity it
 * was asked of: the one that's there when nothing holds it back carries it out ([carriedOutBy]), and without one the next does,
 * as it opens. However often it's asked for, it happens once. Main thread.
 *
 * It waits for what it would cut off ([holds]), all of it together [LIMIT_MS] at most.
 */
internal class PendingRestart(private val holds: (soon: Boolean) -> Wait?) {
    /** What a restart waits for. */
    enum class Wait { WIFI, BACKUP, UPDATE }

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val again = Runnable { look() }
    private var carryOut: (() -> Unit)? = null
    private var askedAt: Long? = null
    private var carriedOutAt: Long? = null
    private var soon = false
    private var said: Wait? = null

    /** Set-up's "Use as an app instead": the next start is Pocket's set-up. With the restart, so an activity made again still knows. */
    var startsOver = false
        private set

    /** Hears once that a restart has to wait for an update, which can take minutes. The activity says so on the screen. */
    var onUpdateFirst: (() -> Unit)? = null

    /**
     * The app is to restart. [soon]: somebody waits for it (a factory reset, the end of set-up, the switch to Pocket, Restart
     * app), so only what's being written right now holds it back, not a download. [next]: not in this call, for an activity
     * that isn't in front yet.
     */
    fun ask(soon: Boolean = false, startsOver: Boolean = false, next: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (carriedOutAt?.let { now - it < UNDER_WAY_MS } == true) return // this process is on its way out
        if (askedAt == null) askedAt = now
        this.soon = this.soon || soon
        this.startsOver = this.startsOver || startsOver
        if (next) main.post(again) else look()
    }

    /** Whether a restart asked for now would wait first, for the answer to who asked. Any thread. */
    fun waits(soon: Boolean): Boolean = holds(soon) != null

    /** This activity carries restarts out from now on. True when one is waiting, and comes once this activity is up. */
    fun carriedOutBy(carryOut: () -> Unit): Boolean {
        this.carryOut = carryOut
        if (askedAt == null) return false
        main.post(again)
        return true
    }

    /** That activity is gone. Another may have taken its place already. */
    fun leave(carryOut: () -> Unit) {
        if (this.carryOut === carryOut) { this.carryOut = null; onUpdateFirst = null }
    }

    private fun look() {
        main.removeCallbacks(again)
        val since = askedAt ?: return
        val now = SystemClock.elapsedRealtime()
        val wait = if (now - since < LIMIT_MS) holds(soon) else null
        if (wait != null) {
            main.postDelayed(again, LOOK_MS)
            if (wait == said) return
            said = wait
            when (wait) {
                Wait.WIFI -> Log.i(TAG, "restart deferred: Wi-Fi setup in progress")
                Wait.BACKUP -> Log.i(TAG, "restart deferred: a backup is being restored")
                Wait.UPDATE -> {
                    Log.i(TAG, "restart deferred: an update is under way")
                    onUpdateFirst?.invoke()
                }
            }
            return
        }
        val carryOut = carryOut ?: return // the next activity's
        askedAt = null
        soon = false
        said = null
        carriedOutAt = now
        carryOut()
    }

    companion object {
        /** The longest a restart waits, whatever for: an install gets as long ([dev.glassworks.update.UpdateModel.INSTALL_TIMEOUT_MS]). */
        const val LIMIT_MS = 10 * 60_000L
        private const val LOOK_MS = 1_000L
        /** A restart carried out ends the process well within this. Asked again after it, the process is still there: then it's a new one. */
        private const val UNDER_WAY_MS = 15_000L
        private const val TAG = "Glassworks"
    }
}

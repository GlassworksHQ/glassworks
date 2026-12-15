/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.pane.VoiceMicrophone
import dev.glassworks.shard.Claim
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Per panel. A session owns its claim by identity, even across a restart of the same shard. Listeners hear each change
 * of holder (a claim taken or let go), outside the lock, so every running shard can say another holds it
 * ([dev.glassworks.shard.ShardEvent.ClaimHeld]).
 *
 * Each change carries a [Holding.version] taken under the lock, and [holding] reads the same pair, so a listener that
 * hears two changes out of order, or reads the snapshot after a newer change, keeps the newest by version. A listener
 * that throws is logged and skipped: the claim has already changed hands, and the other listeners still hear it.
 */
class ShardMicrophone(private val voice: VoiceMicrophone?) {
    private var owner: Handle? = null
    private var version = 0L
    private val listeners = CopyOnWriteArrayList<(Holding) -> Unit>()

    /** Who holds the microphone ([holder], null for nobody) as of [version], which only grows. */
    data class Holding(val holder: Any?, val version: Long)

    /** Who holds it now, with the version of the last change. */
    val holding: Holding get() = synchronized(this) { Holding(owner, version) }

    fun addListener(listener: (Holding) -> Unit) { listeners += listener }

    fun removeListener(listener: (Holding) -> Unit) { listeners -= listener }

    /** Under the lock: the next version, for the change just made. */
    private fun next(): Holding = Holding(owner, ++version)

    @Suppress("TooGenericExceptionCaught") // a listener's failure must not undo a change already made to the claim
    private fun changed(holding: Holding) = listeners.forEach {
        try {
            it(holding)
        } catch (e: RuntimeException) {
            EspHomeLog.w("a microphone listener failed", e)
        }
    }

    internal inner class Handle(private val declared: Boolean) : Claim {
        private var stopped = false
        override val isHeld: Boolean get() = synchronized(this@ShardMicrophone) { owner === this }

        override fun take(): Boolean {
            val holding = synchronized(this@ShardMicrophone) {
                if (stopped || !declared) return false
                if (owner != null) return owner === this
                if (voice?.yieldMicrophone() != true) return false
                owner = this
                next()
            }
            changed(holding)
            return true
        }

        override fun release() {
            val holding = synchronized(this@ShardMicrophone) {
                if (owner !== this) return
                owner = null
                voice?.resumeMicrophone()
                next()
            }
            changed(holding)
        }

        fun stop() {
            synchronized(this@ShardMicrophone) { stopped = true }
            release()
        }
    }
}

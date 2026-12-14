/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import dev.glassworks.pane.VoiceMicrophone
import dev.glassworks.shard.Claim
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Per panel. A session owns its claim by identity, even across a restart of the same shard. Listeners hear each change
 * of holder (a claim taken or let go), outside the lock, so every running shard can say another holds it
 * ([dev.glassworks.shard.ShardEvent.ClaimHeld]).
 */
class ShardMicrophone(private val voice: VoiceMicrophone?) {
    private var owner: Handle? = null
    private val listeners = CopyOnWriteArrayList<(Any?) -> Unit>()

    /** The claim that holds the microphone now, or null. */
    val holder: Any? get() = synchronized(this) { owner }

    fun addListener(listener: (Any?) -> Unit) { listeners += listener }

    fun removeListener(listener: (Any?) -> Unit) { listeners -= listener }

    private fun changed(holder: Any?) = listeners.forEach { it(holder) }

    internal inner class Handle(private val declared: Boolean) : Claim {
        private var stopped = false
        override val isHeld: Boolean get() = synchronized(this@ShardMicrophone) { owner === this }

        override fun take(): Boolean {
            synchronized(this@ShardMicrophone) {
                if (stopped || !declared) return false
                if (owner != null) return owner === this
                if (voice?.yieldMicrophone() != true) return false
                owner = this
            }
            changed(this)
            return true
        }

        override fun release() {
            synchronized(this@ShardMicrophone) {
                if (owner !== this) return
                owner = null
                voice?.resumeMicrophone()
            }
            changed(null)
        }

        fun stop() {
            synchronized(this@ShardMicrophone) { stopped = true }
            release()
        }
    }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import dev.glassworks.pane.VoiceMicrophone
import dev.glassworks.shard.Claim

/** Per panel. A session owns its claim by identity, even across a restart of the same shard. */
class ShardMicrophone(private val voice: VoiceMicrophone?) {
    private var owner: Handle? = null

    internal inner class Handle(private val declared: Boolean) : Claim {
        private var stopped = false
        override val isHeld: Boolean get() = synchronized(this@ShardMicrophone) { owner === this }

        override fun take(): Boolean = synchronized(this@ShardMicrophone) {
            if (stopped || !declared) return false
            if (owner != null) return owner === this
            if (voice?.yieldMicrophone() == false) return false
            owner = this
            true
        }

        override fun release() = synchronized(this@ShardMicrophone) {
            if (owner === this) {
                owner = null
                voice?.resumeMicrophone()
            }
        }

        fun stop() = synchronized(this@ShardMicrophone) {
            stopped = true
            release()
        }
    }
}

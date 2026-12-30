/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.device

import dev.glassworks.assist.AudioOutput

/**
 * Three callers share one lazily opened player. Only the one that started the current sound
 * may stop it. A timer or wake chime also yields while a notification is playing.
 */
class PanelChimes(private val host: DeviceHost) {
    val timer: AudioOutput = Output()
    val wake: AudioOutput = Output()
    val notification: AudioOutput = Output()

    private val player by lazy { host.chimes() }
    private var current: Output? = null
    private var generation = 0

    private inner class Output : AudioOutput {
        override fun begin(rate: Int, width: Int, channels: Int) = synchronized(this@PanelChimes) {
            if (current === notification && this !== notification) return@synchronized
            player.begin(rate, width, channels)
            generation++
            current = this
        }

        override fun heard(onHeard: () -> Unit) = synchronized(this@PanelChimes) {
            if (current === this) player.heard(onHeard)
        }

        override fun write(pcm: ByteArray) = synchronized(this@PanelChimes) {
            if (current === this) player.write(pcm)
        }

        override fun end(onDone: () -> Unit) = synchronized(this@PanelChimes) {
            if (current !== this) return@synchronized
            val started = generation
            player.end {
                synchronized(this@PanelChimes) { if (started == generation) current = null }
                onDone()
            }
        }

        override fun cancel() = synchronized(this@PanelChimes) {
            if (current !== this) return@synchronized
            current = null
            host.silenceChimes()
        }
    }
}

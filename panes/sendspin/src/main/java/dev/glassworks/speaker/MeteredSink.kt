/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.speaker

import dev.glassworks.audio.Loudness
import dev.glassworks.syncedaudio.AudioSink

/** An output that tells [loudness] what it plays, for the audio halo's breathing; otherwise it's [inner]. */
internal class MeteredSink(private val inner: AudioSink, private val loudness: Loudness) : AudioSink by inner {
    private var channels = 2

    override fun open(sampleRate: Int, channels: Int) {
        this.channels = channels.coerceAtLeast(1)
        inner.open(sampleRate, channels)
    }

    override fun write(buf: ShortArray, frames: Int): Int {
        val written = inner.write(buf, frames)
        if (written > 0) loudness.feed(buf, written * channels)
        return written
    }
}

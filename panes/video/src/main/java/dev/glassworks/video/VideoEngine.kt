/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

import android.view.SurfaceView

/**
 * The player under the pane: Media3 on the panel ([ExoVideoEngine]), a fake in tests. Every call, and every
 * [Listener] call, is on the main thread.
 */
interface VideoEngine {
    /**
     * What the player reports. [hasVideo] is null until the stream's tracks are known. [durationMs] is -1 while
     * unknown or live.
     */
    data class Snapshot(
        val playWhenReady: Boolean = false,
        val ready: Boolean = false,
        val buffering: Boolean = false,
        val ended: Boolean = false,
        val durationMs: Long = -1,
        val live: Boolean = false,
        val seekable: Boolean = false,
        val hasVideo: Boolean? = null,
        val width: Int = 0,
        val height: Int = 0,
    )

    interface Listener {
        fun changed(s: Snapshot)
        /** Playback failed: [message] in plain words, [detail] the player's code for the error screen's small print. */
        fun failed(message: String, detail: String)
    }

    var listener: Listener?

    /** Opens [url] at [startMs] and plays it when it's ready. */
    fun load(url: String, startMs: Long)
    fun play()
    fun pause()
    fun seekTo(ms: Long)
    fun setSpeed(speed: Float)
    /** The pane's own level under the master volume ([dev.glassworks.pane.PanelEvent.VolumeGain]). */
    fun setGain(gain: Float)
    /** Stops and lets go of the stream and its decoders. A [load] starts again. */
    fun stop()
    fun positionMs(): Long
    fun bufferedMs(): Long
    /** Where the picture goes, or null when no player shows (the activity went away). */
    fun attach(view: SurfaceView?)
}

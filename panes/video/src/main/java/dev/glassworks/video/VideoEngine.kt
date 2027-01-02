/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

import android.view.View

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
        /** The quiet play whose picture is visible on the current output, if any. */
        val pictureGeneration: Int? = null,
    )

    interface Listener {
        fun changed(s: Snapshot)
        /** Playback failed: [message] in plain words, [detail] the player's code for the error screen's small print. */
        fun failed(message: String, detail: String)
        fun failed(problem: VideoProblem, detail: String) = failed(problem.english, detail)
    }

    var listener: Listener?

    /**
     * Opens [url] at [startMs] (0: the media's default, the live edge for a stream) with [headers], and plays it when
     * ready. [initialGain] applies before playback starts, including when replacing another item.
     * [mimeType] is a sender's word for the stream (FCast), or null to go by the link.
     */
    fun load(url: String, startMs: Long, headers: Map<String, String> = emptyMap(), mimeType: String? = null, initialGain: Float = 1f)
    fun play()
    fun pause()
    fun seekTo(ms: Long)
    /** A live stream goes to what is on now. Nothing for any other. */
    fun toLive()
    fun setSpeed(speed: Float)
    /** The panel's master level, where the device's own volume is fixed ([dev.glassworks.pane.PanelEvent.VolumeGain]). */
    fun setMasterGain(gain: Float)
    /** The sender's level for this stream (an FCast or DLNA sender's volume). */
    fun setStreamGain(gain: Float)
    /** Quieter while voice, an announcement or a sound holds the speaker. */
    fun setDucked(ducked: Boolean)
    /** Stops and lets go of the stream and its decoders. A [load] starts again. */
    fun stop()
    fun positionMs(): Long
    fun bufferedMs(): Long
    /** The overlay's SurfaceView or [VideoTexture], or null when the activity went away. */
    fun attach(view: View?)
}

/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

import java.nio.ByteBuffer

/**
 * The panel's camera, as a claim ([ShardContext.camera]): take it, [analyze] its frames, and release it. The panel
 * implements it.
 *
 * Only a shard whose manifest's `uses` lists `camera` can take it, only on a panel that has a camera, while Android
 * allows the panel to use it and the camera pane's privacy switch is off ([isAvailable]). One shard holds it at a
 * time. The panel's own uses of the camera (presence, Home Assistant's stills and stream) never lose it: they share
 * the same frames, which is why the rate a shard gets may drop while the panel streams to Home Assistant.
 *
 * Take it off the UI thread: [take] opens the camera and waits for its first frame, up to ten seconds on a camera slow
 * to start. On false (unavailable, another shard holds it, or no frame came), nothing is queued. If the privacy switch
 * goes on while you hold it, frames stop at once and [ShardEvent.ClaimHeld] (held true) tells you, as when another app
 * takes the camera; the indicator goes off. You keep the claim: when privacy goes off, frames come back without another
 * [take], and `ClaimHeld` (held false) says so. While a shard analyzes frames, the panel
 * counts them as frames leaving it: its privacy indicator shows, as for a stream. Nothing is recorded to disk by the
 * panel. Release it as soon as you're done, and always in [Shard.stop].
 */
public interface ShardCamera : Claim {
    /** Whether [take] can succeed now: the shard declares the camera, the panel has one and may use it. Any thread. */
    public val isAvailable: Boolean

    /**
     * Frames to [analyzer], at most [maxFps] a second, while the shard holds the camera; null stops them. Replaces the
     * analyzer and rate set before. Frames are YUV_420_888 at a size the panel chooses, upright after
     * [CameraFrame.rotationDegrees], and come on a thread of the panel's own, one at a time: while [analyzer] works on
     * one, newer ones replace each other and only the newest waits. Once you release the camera no new frame reaches
     * [analyzer], and [release] returns after one it was working on finishes, waiting up to a second (not when called
     * from [analyzer] itself). Any thread.
     */
    public fun analyze(maxFps: Float, analyzer: CameraAnalyzer?)
}

/** Gets the camera's frames ([ShardCamera.analyze]). */
public fun interface CameraAnalyzer {
    /** One frame, valid only until this returns: copy what you keep. Called on the panel's camera thread for shards. */
    public fun analyze(frame: CameraFrame)
}

/** A YUV_420_888 frame from the panel's camera, valid only during [CameraAnalyzer.analyze]. */
public interface CameraFrame {
    /** Its width in pixels. */
    public val width: Int

    /** Its height in pixels. */
    public val height: Int

    /** How far to turn it clockwise to show it upright on the panel: 0, 90, 180 or 270. */
    public val rotationDegrees: Int

    /** When the camera took it, on `SystemClock.elapsedRealtimeNanos`'s clock. */
    public val timestampNanos: Long

    /** Its planes: Y, then U, then V. */
    public val planes: List<CameraPlane>
}

/** One plane of a [CameraFrame]. */
public interface CameraPlane {
    /** The plane's bytes, read-only, from position 0. */
    public val buffer: ByteBuffer

    /** Bytes from one row's start to the next's. */
    public val rowStride: Int

    /** Bytes from one pixel to the next in a row: 1 for Y, 1 or 2 for U and V. */
    public val pixelStride: Int
}

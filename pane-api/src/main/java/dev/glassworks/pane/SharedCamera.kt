/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pane

import java.nio.ByteBuffer

/**
 * The panel's camera for what isn't the camera pane: installed shards (#2493). The camera pane's wiring provides it
 * ([current]) on a frame with a camera, over the same camera the pane uses: one opener, shared frames. Nothing opens
 * until something asks.
 */
interface SharedCamera {
    /** Whether the camera may be used now: Android allows it and the camera pane's privacy switch is off. Any thread. */
    val usable: Boolean

    /**
     * Frames to [sink], at about [fps] a second, until closed. Any thread; [sink] hears on the camera's thread. While the
     * camera may not be used ([usable] false, the privacy switch on), [sink] gets no frame: it hears [Sink.lost], and
     * [Sink.started] once frames come again.
     */
    fun open(fps: Float, sink: Sink): AutoCloseable

    /** How long a camera opening fresh may take to send its first frame: some take more than five seconds (#674). */
    val firstFrameMs: Long get() = DEFAULT_FIRST_FRAME_MS

    /** Frames leave the panel while this is open: the privacy indicator shows, as for a stream. Any thread. */
    fun leaving(): AutoCloseable

    /** Hears the camera's frames, on its thread: return quickly. */
    interface Sink {
        /** One frame, valid only during the call. */
        fun frame(frame: Frame)

        /** The camera's session started: frames follow. */
        fun started() {}

        /** The camera stopped sending frames (another app took it, it failed): [started] says when they're back. */
        fun lost() {}
    }

    /** A YUV_420_888 frame, its planes read-only from position 0, valid only during [Sink.frame]. */
    interface Frame {
        val width: Int
        val height: Int
        val rotationDegrees: Int
        val timestampNanos: Long
        val y: ByteBuffer
        val yRowStride: Int
        val u: ByteBuffer
        val v: ByteBuffer
        val uvRowStride: Int
        val uvPixelStride: Int
    }

    companion object {
        /** [firstFrameMs] for a camera that says nothing else. */
        const val DEFAULT_FIRST_FRAME_MS = 2_000L

        /** The panel's camera, once the camera pane's wiring made it; null on a frame without one. */
        @Volatile var current: SharedCamera? = null
    }
}

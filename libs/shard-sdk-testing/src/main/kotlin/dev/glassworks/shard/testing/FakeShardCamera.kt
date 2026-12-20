/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.testing

import dev.glassworks.shard.CameraAnalyzer
import dev.glassworks.shard.CameraFrame
import dev.glassworks.shard.CameraPlane
import dev.glassworks.shard.ShardCamera
import java.nio.ByteBuffer

/**
 * A [ShardCamera] that's free unless a test says it isn't, and gives the shard the frames a test [push]es. Safe from
 * any thread.
 */
public class FakeShardCamera : ShardCamera {
    /** While false, [take] refuses and [isAvailable] says so, as on a panel without a camera. */
    @Volatile public var available: Boolean = true

    /** How many times the shard took it. */
    @Volatile public var takes: Int = 0
        private set

    /** Whether the shard holds it. */
    @Volatile override var isHeld: Boolean = false
        private set

    /** The analyzer the shard set ([analyze]), or null. */
    @Volatile public var analyzer: CameraAnalyzer? = null
        private set

    /** The rate the shard asked for with its analyzer. */
    @Volatile public var maxFps: Float = 0f
        private set

    /** Whether [take] can succeed: [available]. */
    override val isAvailable: Boolean get() = available

    /** Takes it when [available]. */
    override fun take(): Boolean = synchronized(this) {
        if (isHeld) return true
        if (!available) return false
        takes++
        isHeld = true
        true
    }

    /** Lets it go, and its analyzer with it. */
    override fun release() {
        synchronized(this) {
            isHeld = false
            analyzer = null
        }
    }

    /** Records [analyzer] and [maxFps]. */
    override fun analyze(maxFps: Float, analyzer: CameraAnalyzer?) {
        synchronized(this) {
            this.maxFps = maxFps
            this.analyzer = analyzer
        }
    }

    /**
     * Gives [frame] to the shard's analyzer, as the panel does, when it holds the camera and has one. Returns whether
     * it did.
     */
    public fun push(frame: CameraFrame): Boolean {
        val a = synchronized(this) { analyzer.takeIf { isHeld } } ?: return false
        a.analyze(frame)
        return true
    }
}

/**
 * A [CameraFrame] a test makes: [gray] for a plain one.
 *
 * @property width Its width in pixels.
 * @property height Its height in pixels.
 * @property planes Its planes: Y, then U, then V.
 * @property rotationDegrees How far to turn it clockwise to show it upright on the panel: 0, 90, 180 or 270.
 * @property timestampNanos When the camera took it, on `SystemClock.elapsedRealtimeNanos`'s clock.
 */
public class FakeCameraFrame(
    override val width: Int,
    override val height: Int,
    override val planes: List<CameraPlane>,
    override val rotationDegrees: Int = 0,
    override val timestampNanos: Long = 0L,
) : CameraFrame {
    /** Makes frames: [gray]. */
    public companion object {
        /** A [width] x [height] frame of one [luma], with neutral color, its planes packed. */
        public fun gray(width: Int, height: Int, luma: Byte = 0x80.toByte()): FakeCameraFrame {
            val chroma = ((width + 1) / 2) * ((height + 1) / 2)
            return FakeCameraFrame(
                width, height,
                listOf(
                    FakeCameraPlane(ByteBuffer.wrap(ByteArray(width * height) { luma }), width, 1),
                    FakeCameraPlane(ByteBuffer.wrap(ByteArray(chroma) { 0x80.toByte() }), (width + 1) / 2, 1),
                    FakeCameraPlane(ByteBuffer.wrap(ByteArray(chroma) { 0x80.toByte() }), (width + 1) / 2, 1),
                ),
            )
        }
    }
}

/**
 * A [CameraPlane] a test makes, over a read-only view of `buffer`.
 *
 * @property rowStride Bytes from one row's start to the next's.
 * @property pixelStride Bytes from one pixel to the next in a row.
 */
public class FakeCameraPlane(
    buffer: ByteBuffer,
    override val rowStride: Int,
    override val pixelStride: Int,
) : CameraPlane {
    private val bytes = buffer.asReadOnlyBuffer()

    /** The bytes, read-only, from position 0. */
    override val buffer: ByteBuffer get() = bytes.duplicate().apply { position(0) }
}

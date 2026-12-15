/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.pane.SharedCamera
import dev.glassworks.shard.CameraAnalyzer
import dev.glassworks.shard.CameraFrame
import dev.glassworks.shard.CameraPlane
import dev.glassworks.shard.ShardCamera
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The camera for the panel's shards (#2493), per panel: one shard holds it at a time, over the camera the pane uses
 * ([SharedCamera], [camera]), so the pane's uses share its frames and never lose it to a shard. Listeners hear each
 * change of holder as [ShardMicrophone]'s do, with a version that only grows, for
 * [dev.glassworks.shard.ShardEvent.ClaimHeld].
 *
 * A holder's frames are copied on the camera's thread into one of two buffers and handed to its analyzer on a thread of
 * the claim's own, newest only: a slow analyzer never holds up presence or the stills.
 */
class ShardCameraClaim(private val camera: () -> SharedCamera?) {
    private var owner: Handle? = null
    private var version = 0L
    private val listeners = CopyOnWriteArrayList<(Holding) -> Unit>()

    /** Who holds the camera ([holder], null for nobody) as of [version], which only grows. */
    data class Holding(val holder: Any?, val version: Long)

    /** Who holds it now, with the version of the last change. */
    val holding: Holding get() = synchronized(this) { Holding(owner, version) }

    fun addListener(listener: (Holding) -> Unit) { listeners += listener }

    fun removeListener(listener: (Holding) -> Unit) { listeners -= listener }

    private fun next(): Holding = Holding(owner, ++version)

    @Suppress("TooGenericExceptionCaught") // a listener's failure must not undo a change already made to the claim
    private fun changed(holding: Holding) = listeners.forEach {
        try {
            it(holding)
        } catch (e: RuntimeException) {
            EspHomeLog.w("a camera listener failed", e)
        }
    }

    /**
     * One shard's claim. [declared]: its manifest lists `camera`. [guard] runs the shard's analyzer as the shard's own
     * code, so what it throws stops the shard. [selfLost]: its frames stopped (true) or came back (false) while it holds
     * the camera.
     */
    internal inner class Handle(
        private val id: String,
        private val declared: Boolean,
        private val guard: (() -> Unit) -> Unit = { it() },
        private val selfLost: (Boolean) -> Unit = {},
    ) : ShardCamera {
        private var stopped = false
        private var shared: SharedCamera? = null
        private var sink: AutoCloseable? = null
        private var leaving: AutoCloseable? = null
        private var fps = TAKE_FPS
        @Volatile private var analyzer: CameraAnalyzer? = null
        private val worker = FrameWorker()

        override val isHeld: Boolean get() = synchronized(this@ShardCameraClaim) { owner === this }

        override val isAvailable: Boolean get() = declared && !synchronized(this@ShardCameraClaim) { stopped } && camera()?.usable == true

        override fun take(): Boolean {
            val first = CountDownLatch(1)
            val holding = synchronized(this@ShardCameraClaim) {
                if (owner === this) return true
                if (stopped || !declared || owner != null) return false
                val cam = camera()?.takeIf { it.usable } ?: return false
                owner = this
                shared = cam
                fps = TAKE_FPS
                sink = cam.open(fps, Sink(first))
                next()
            }
            changed(holding)
            // Frames flowing, or no claim: a camera another app holds, or that won't start, isn't the shard's.
            if (!first.await(FIRST_FRAME_MS, TimeUnit.MILLISECONDS)) {
                EspHomeLog.i("Shard $id: the camera sent no frame in ${FIRST_FRAME_MS} ms; claim refused")
                release()
                return false
            }
            EspHomeLog.i("Shard $id: took the camera")
            return true
        }

        override fun analyze(maxFps: Float, analyzer: CameraAnalyzer?) {
            synchronized(this@ShardCameraClaim) {
                val cam = shared
                if (owner !== this || cam == null) return
                this.analyzer = analyzer
                if (analyzer == null) {
                    leaving?.close()
                    leaving = null
                    return
                }
                val want = maxFps.coerceIn(MIN_FPS, MAX_FPS)
                if (want != fps) {
                    // The new rate's sink first: the camera stays open across the change.
                    val old = sink
                    fps = want
                    sink = cam.open(fps, Sink(null))
                    old?.close()
                }
                // A shard's frames may leave the panel: the privacy indicator shows, as for a stream.
                if (leaving == null) leaving = cam.leaving()
            }
        }

        override fun release() {
            val holding = synchronized(this@ShardCameraClaim) {
                if (owner !== this) return
                owner = null
                analyzer = null
                sink?.close()
                sink = null
                leaving?.close()
                leaving = null
                shared = null
                worker.stop()
                next()
            }
            EspHomeLog.i("Shard $id: let go of the camera")
            changed(holding)
        }

        /** The shard stopped: it can't take the camera again, and lets go of it. */
        fun stop() {
            synchronized(this@ShardCameraClaim) { stopped = true }
            release()
        }

        /** The camera's frames for this claim, on the camera's thread. [first] counts down at the first one. */
        private inner class Sink(private val first: CountDownLatch?) : SharedCamera.Sink {
            @Volatile private var lost = false

            override fun frame(frame: SharedCamera.Frame) {
                first?.countDown()
                if (analyzer != null) worker.offer(frame)
            }

            override fun started() {
                if (lost) { lost = false; selfLost(false) }
            }

            override fun lost() {
                if (!lost) { lost = true; selfLost(true) }
            }
        }

        /** Hands the analyzer the newest frame, on a thread of its own, one at a time. */
        private inner class FrameWorker {
            private val lock = Object()
            private var pending: Buffered? = null
            private var spare: Buffered? = null
            private var thread: Thread? = null

            /** On the camera's thread: copies [frame] and keeps it as the newest, over any not yet analyzed. */
            fun offer(frame: SharedCamera.Frame) {
                val b = synchronized(lock) { spare.also { spare = null } } ?: Buffered()
                b.copy(frame)
                synchronized(lock) {
                    pending?.let { spare = it }
                    pending = b
                    if (thread == null) {
                        thread = Thread(::loop, "gw-shard-camera-$id").apply { isDaemon = true; start() }
                    }
                    lock.notifyAll()
                }
            }

            fun stop() {
                synchronized(lock) {
                    thread?.interrupt()
                    thread = null
                    pending = null
                    lock.notifyAll()
                }
            }

            private fun loop() {
                val me = Thread.currentThread()
                while (true) {
                    val b = synchronized(lock) {
                        while (pending == null && thread === me) {
                            try { lock.wait() } catch (e: InterruptedException) { return }
                        }
                        if (thread !== me) return
                        pending.also { pending = null }
                    } ?: continue
                    analyzer?.let { a -> guard { a.analyze(b.view) } }
                    synchronized(lock) { if (spare == null) spare = b }
                }
            }
        }
    }

    /** A frame copied out of the camera's buffers, which only live for its callback. */
    private class Buffered : CameraFrame {
        private var y = ByteArray(0)
        private var u = ByteArray(0)
        private var v = ByteArray(0)
        private var yLength = 0
        private var uLength = 0
        private var vLength = 0
        private var yStride = 0
        private var uvStride = 0
        private var uvPixel = 1
        override var width = 0; private set
        override var height = 0; private set
        override var rotationDegrees = 0; private set
        override var timestampNanos = 0L; private set

        fun copy(f: SharedCamera.Frame) {
            width = f.width; height = f.height; rotationDegrees = f.rotationDegrees; timestampNanos = f.timestampNanos
            yStride = f.yRowStride; uvStride = f.uvRowStride; uvPixel = f.uvPixelStride
            yLength = read(f.y) { if (y.size < it) y = ByteArray(it); y }
            uLength = read(f.u) { if (u.size < it) u = ByteArray(it); u }
            vLength = read(f.v) { if (v.size < it) v = ByteArray(it); v }
        }

        private inline fun read(from: ByteBuffer, into: (Int) -> ByteArray): Int {
            val src = from.duplicate().apply { position(0) }
            val n = src.remaining()
            src.get(into(n), 0, n)
            return n
        }

        private class Plane(private val bytes: ByteArray, private val length: Int, override val rowStride: Int, override val pixelStride: Int) : CameraPlane {
            override val buffer: ByteBuffer get() = ByteBuffer.wrap(bytes, 0, length).slice().asReadOnlyBuffer()
        }

        val view: CameraFrame get() = this

        override val planes: List<CameraPlane>
            get() = listOf(Plane(y, yLength, yStride, 1), Plane(u, uLength, uvStride, uvPixel), Plane(v, vLength, uvStride, uvPixel))
    }

    companion object {
        /** How long [Handle.take] waits for the camera's first frame: the microphone's bound. */
        const val FIRST_FRAME_MS = 2_000L
        /** The rate the camera runs for a claim with no analyzer yet. */
        const val TAKE_FPS = 2f
        const val MIN_FPS = 0.1f
        const val MAX_FPS = 15f
    }
}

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
     * One shard's claim. [declared]: its manifest lists `camera`. [allowed]: the owner agreed to that. [guard] runs the shard's analyzer as the shard's own
     * code, so what it throws stops the shard. [selfLost]: its frames stopped (true) or came back (false) while it holds
     * the camera.
     */
    inner class Handle(
        private val id: String,
        private val declared: Boolean,
        private val allowed: () -> Boolean = { true },
        private val guard: (() -> Unit) -> Unit = { it() },
        private val selfLost: (Boolean) -> Unit = {},
    ) : ShardCamera {
        private var stopped = false
        private var shared: SharedCamera? = null
        private var sink: AutoCloseable? = null
        private var currentSink: Sink? = null
        private var statusVersion = 0L
        private var deliveredStatusVersion = 0L
        private val statusLock = Any()
        private var leaving: AutoCloseable? = null
        private var fps = TAKE_FPS
        /** Grows with each take and release: a take's wait and cleanup act only on the take they belong to. */
        private var generation = 0L
        /** The camera stopped sending frames while this holds it (privacy went on, another app took it). */
        private var framesLost = false
        @Volatile private var analyzer: CameraAnalyzer? = null
        private val worker = FrameWorker()

        override val isHeld: Boolean get() = synchronized(this@ShardCameraClaim) { owner === this }

        override val isAvailable: Boolean get() = declared && !synchronized(this@ShardCameraClaim) { stopped } && camera()?.usable == true

        @Suppress("TooGenericExceptionCaught") // whatever the camera's open throws, the claim mustn't stay taken
        override fun take(): Boolean {
            if (!allowed()) { release(); return false }
            val first = CountDownLatch(1)
            val mine: Long
            val waitMs: Long
            val holding = synchronized(this@ShardCameraClaim) {
                if (owner === this) return true
                if (stopped || !declared || owner != null) return false
                val cam = camera()?.takeIf { it.usable } ?: return false
                val s = Sink(first)
                val opened = try {
                    cam.open(TAKE_FPS, s)
                } catch (e: RuntimeException) {
                    // Nothing was taken, so nobody hears of it.
                    EspHomeLog.w("Shard $id: the camera didn't open", e)
                    return false
                }
                owner = this
                shared = cam
                fps = TAKE_FPS
                sink = opened
                currentSink = s
                framesLost = false
                mine = ++generation
                waitMs = cam.firstFrameMs
                next()
            }
            changed(holding)
            // Frames flowing, or no claim: a camera another app holds, or that won't start, isn't the shard's.
            val came = try {
                first.await(waitMs, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                releaseTake(mine)
                Thread.currentThread().interrupt()
                return false
            }
            if (!came) {
                EspHomeLog.i("Shard $id: the camera sent no frame in $waitMs ms; claim refused")
                releaseTake(mine)
                return false
            }
            // Let go of and maybe taken again while it waited, or the yes is gone: only this take's own claim counts.
            if (synchronized(this@ShardCameraClaim) { owner !== this || generation != mine || currentSink == null }) return false
            EspHomeLog.i("Shard $id: took the camera")
            return true
        }

        /** Lets go of the claim only if it is still take [mine]'s: a later take's is not this one's to end. */
        private fun releaseTake(mine: Long) {
            if (synchronized(this@ShardCameraClaim) { owner === this && generation == mine }) release(mine)
        }

        override fun analyze(maxFps: Float, analyzer: CameraAnalyzer?) {
            if (!allowed()) return release()
            synchronized(this@ShardCameraClaim) {
                val cam = shared
                if (owner !== this || cam == null) return
                val prevAnalyzer = this.analyzer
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
                    val prevSink = currentSink
                    val prevFps = fps
                    val s = Sink(null)
                    fps = want
                    currentSink = s
                    var opened: AutoCloseable? = null
                    try {
                        opened = cam.open(fps, s)
                    } finally {
                        if (opened == null) {
                            fps = prevFps
                            currentSink = prevSink
                            this.analyzer = prevAnalyzer
                        }
                    }
                    sink = opened
                    old?.close()
                }
                // A shard's frames may leave the panel: the privacy indicator shows, as for a stream, while frames come.
                if (leaving == null && !framesLost) leaving = cam.leaving()
            }
        }

        override fun release() = release(null)

        private fun release(onlyTake: Long?) {
            val holding = synchronized(this@ShardCameraClaim) {
                if (owner !== this) return
                if (onlyTake != null && generation != onlyTake) return
                generation++
                owner = null
                analyzer = null
                sink?.close()
                sink = null
                currentSink = null
                leaving?.close()
                leaving = null
                shared = null
                worker.clear()
                next()
            }
            EspHomeLog.i("Shard $id: let go of the camera")
            changed(holding)
            // So what the shard tears down after its release isn't still in use by its analyzer.
            worker.awaitIdle(RELEASE_WAIT_MS)
        }

        /**
         * The owner took the yes back while this holds the camera: not one more frame, whatever the shard does. It hears that
         * its pictures stopped. The camera closes on another thread, as this is its own.
         */
        private fun withdrawn(from: Sink) {
            val mine = synchronized(this@ShardCameraClaim) {
                if (currentSink !== from) return
                currentSink = null
                analyzer = null
                leaving?.close()
                leaving = null
                worker.clear()
                generation
            }
            Thread({ releaseTake(mine); selfLost(true) }, "shard-camera-off").apply { isDaemon = true }.start()
        }

        /** The shard stopped: it can't take the camera again, and lets go of it. Its analyzer's thread ends. */
        fun stop() {
            synchronized(this@ShardCameraClaim) { stopped = true }
            release()
            worker.end()
            worker.awaitIdle(RELEASE_WAIT_MS)
        }

        /**
         * The camera's frames for this claim, on the camera's thread. [first] counts down at the first one. While frames
         * are lost nothing leaves the panel, so the indicator a shard's analyzer keeps on goes off, and comes back with
         * them.
         */
        private inner class Sink(private val first: CountDownLatch?) : SharedCamera.Sink {
            override fun frame(frame: SharedCamera.Frame) {
                var recoveredSeq: Long? = null
                try {
                    if (!allowed()) return withdrawn(this)
                    // Only the current sink delivers: a frame finishing on the take's sink or a previous rate's sink
                    // after analyze() swapped sinks must not reach the analyzer (#3249).
                    val deliver = synchronized(this@ShardCameraClaim) {
                        if (currentSink !== this) return
                        // CameraHub starts a replacement sink with on=true and sends it no started() when the gate is
                        // unchanged; it sends frames only to a sink that's on, on the same thread as started() and lost(),
                        // so a frame on the current sink proves they flow again (#3250 review).
                        if (framesLost) recoveredSeq = markFramesChangedLocked(lost = false)
                        analyzer != null
                    }
                    if (deliver) worker.offer(frame, this)
                } finally {
                    first?.countDown()
                    // Outside the claim's lock, in seq order with the hub's own started() and lost() (#3250 review).
                    recoveredSeq?.let { deliverStatus(it, lost = false) }
                }
            }

            override fun started() = framesChanged(this, lost = false)

            override fun lost() = framesChanged(this, lost = true)
        }

        private fun markFramesChangedLocked(lost: Boolean): Long {
            if (lost) {
                framesLost = true
                leaving?.close()
                leaving = null
                // The indicator is off now: a frame waiting for the analyzer never reaches it (#3250 review).
                worker.clear()
            } else {
                // The indicator first: if it can't come back, frames stay lost and the next one tries again.
                if (analyzer != null && leaving == null) leaving = shared?.leaving()
                framesLost = false
            }
            return ++statusVersion
        }

        /** Tests: waits up to [waitMs] until no frame is waiting for the analyzer and none is being analyzed. */
        internal fun awaitAnalyzed(waitMs: Long) = worker.awaitDrained(waitMs)

        private fun deliverStatus(seq: Long, lost: Boolean) {
            // Serialized on statusLock (never held inside ShardCameraClaim) so replaced-sink callbacks can't reorder.
            synchronized(statusLock) {
                if (seq <= deliveredStatusVersion) return
                deliveredStatusVersion = seq
                selfLost(lost)
            }
        }

        private fun framesChanged(from: Sink, lost: Boolean) {
            val seq = synchronized(this@ShardCameraClaim) {
                if (owner !== this || currentSink !== from || framesLost == lost) return
                markFramesChangedLocked(lost)
            }
            deliverStatus(seq, lost)
        }

        /**
         * Hands the analyzer the newest frame, one at a time, on one thread for the claim's life: analyses never overlap,
         * across a release and a take again included. A frame waiting at a release is dropped, so no analysis starts
         * after it; one already under way finishes.
         */
        private inner class FrameWorker {
            private val lock = Object()
            private var pending: Buffered? = null
            private var pendingSink: Sink? = null
            private var spare: Buffered? = null
            private var thread: Thread? = null
            private var busy = false
            private var ended = false

            /** On the camera's thread: copies [frame] and keeps it as the newest, over any not yet analyzed. */
            fun offer(frame: SharedCamera.Frame, from: Sink) {
                val b = synchronized(lock) { if (ended) return; spare.also { spare = null } } ?: Buffered()
                b.copy(frame)
                synchronized(this@ShardCameraClaim) {
                    if (currentSink !== from || analyzer == null) {
                        synchronized(lock) { if (spare == null) spare = b }
                        return
                    }
                    synchronized(lock) {
                        if (ended) return
                        pending?.let { spare = it }
                        pending = b
                        pendingSink = from
                        if (thread == null) {
                            thread = Thread(::loop, "gw-shard-camera-$id").apply { isDaemon = true; start() }
                        }
                        lock.notifyAll()
                    }
                }
            }

            /** Drops the frame waiting, if any. */
            fun clear() = synchronized(lock) {
                pending = null
                pendingSink = null
                lock.notifyAll()
            }

            /** Ends the thread once any analysis under way is done. */
            fun end() = synchronized(lock) {
                ended = true
                pending = null
                pendingSink = null
                lock.notifyAll()
            }

            /** Waits up to [waitMs] until no frame waits and none is analyzed (tests). */
            fun awaitDrained(waitMs: Long) = synchronized(lock) {
                val until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMs)
                while (busy || pending != null) {
                    val left = TimeUnit.NANOSECONDS.toMillis(until - System.nanoTime())
                    if (left <= 0) return@synchronized
                    try { lock.wait(left) } catch (e: InterruptedException) { Thread.currentThread().interrupt(); return@synchronized }
                }
            }

            /** Waits up to [waitMs] for an analysis under way, unless called from the analyzer itself. */
            fun awaitIdle(waitMs: Long) {
                synchronized(lock) {
                    if (Thread.currentThread() === thread) return
                    val until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMs)
                    while (busy) {
                        val left = TimeUnit.NANOSECONDS.toMillis(until - System.nanoTime())
                        if (left <= 0) { EspHomeLog.w("Shard $id: its camera analyzer still runs after ${waitMs} ms"); return }
                        try { lock.wait(left) } catch (e: InterruptedException) { Thread.currentThread().interrupt(); return }
                    }
                }
            }

            private fun loop() {
                while (true) {
                    val b: Buffered?
                    val s: Sink?
                    synchronized(lock) {
                        while (pending == null && !ended) {
                            try { lock.wait() } catch (e: InterruptedException) { return }
                        }
                        if (ended) return
                        busy = true
                        b = pending
                        s = pendingSink
                        pending = null
                        pendingSink = null
                    }
                    try {
                        // Still the current sink's, with frames not lost: a frame taken just before lost() isn't analyzed
                        // with the indicator off (#3250 review).
                        val a = synchronized(this@ShardCameraClaim) {
                            if (b != null && currentSink === s && !framesLost) analyzer else null
                        }
                        if (a != null && b != null) guard { a.analyze(b.view) }
                    } finally {
                        synchronized(lock) {
                            busy = false
                            if (b != null && spare == null) spare = b
                            lock.notifyAll()
                        }
                    }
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
        /** How long a release waits for an analysis under way. */
        const val RELEASE_WAIT_MS = 1_000L
        /** The rate the camera runs for a claim with no analyzer yet. */
        const val TAKE_FPS = 2f
        const val MIN_FPS = 0.1f
        const val MAX_FPS = 15f
    }
}

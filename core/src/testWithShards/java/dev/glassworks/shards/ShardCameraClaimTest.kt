/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import dev.glassworks.pane.SharedCamera
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The camera claim for shards (#2493): who may take it, one holder at a time, frames newest-only, the indicator. */
class ShardCameraClaimTest {
    /** A camera whose frames the test sends: each open sink, and what's leaving the panel. */
    private class Camera(
        @Volatile var on: Boolean = true,
        val autoFirstFrame: Boolean = true,
        override val firstFrameMs: Long = 2_000L,
    ) : SharedCamera {
        val sinks = CopyOnWriteArrayList<Pair<Float, SharedCamera.Sink>>()
        @Volatile var leavingOpen = 0
        @Volatile var failOpen = false
        override val usable: Boolean get() = on
        override fun open(fps: Float, sink: SharedCamera.Sink): AutoCloseable {
            if (failOpen) throw IllegalStateException("the hub is gone")
            val entry = fps to sink
            sinks += entry
            // A camera opening fresh sends a first frame, which a claim's take waits for. A sink opened beside another (a new
            // rate) gets only what the test sends.
            if (autoFirstFrame && sinks.size == 1) Thread { sink.frame(frame(1)) }.start()
            return AutoCloseable { sinks -= entry }
        }
        override fun leaving(): AutoCloseable {
            leavingOpen++
            return AutoCloseable { leavingOpen-- }
        }
        fun send(f: SharedCamera.Frame) = sinks.forEach { it.second.frame(f) }
    }

    private class Frame(override val width: Int) : SharedCamera.Frame {
        override val height = 2
        override val rotationDegrees = 90
        override val timestampNanos = width.toLong()
        override val y: ByteBuffer = ByteBuffer.wrap(ByteArray(width * 2) { width.toByte() }).asReadOnlyBuffer()
        override val yRowStride = width
        override val u: ByteBuffer = ByteBuffer.wrap(ByteArray(width / 2)).asReadOnlyBuffer()
        override val v: ByteBuffer = ByteBuffer.wrap(ByteArray(width / 2)).asReadOnlyBuffer()
        override val uvRowStride = width / 2
        override val uvPixelStride = 1
    }

    private companion object { fun frame(width: Int): SharedCamera.Frame = Frame(width) }

    @Test fun onlyADeclaringShardOnAPanelWithAUsableCameraTakesIt() {
        val camera = Camera()
        val claim = ShardCameraClaim { camera }
        assertFalse(claim.Handle("a", declared = false).take())
        assertFalse(claim.Handle("a", declared = false).isAvailable)
        assertFalse("no camera on this frame", ShardCameraClaim { null }.Handle("a", declared = true).take())
        camera.on = false
        assertFalse("privacy on, or no Android permission", claim.Handle("a", declared = true).isAvailable)
        assertFalse(claim.Handle("a", declared = true).take())
        assertTrue(camera.sinks.isEmpty())
    }

    /** One built into the app that wants more since an update: it has the camera once the owner said yes, without a new start. */
    @Test fun aDeclaringShardTakesItOnlyOnceTheOwnerAgreed() {
        val camera = Camera()
        var yes = false
        val a = ShardCameraClaim { camera }.Handle("a", declared = true, allowed = { yes })
        assertTrue("its settings don't say that the panel has none", a.isAvailable)
        assertFalse(a.take())
        assertTrue("nothing opened", camera.sinks.isEmpty())
        yes = true
        assertTrue(a.take())
        a.release()
    }

    /** The yes is taken back while the shard holds the camera, and the shard does nothing about it. */
    @Test fun noFrameReachesAShardWhoseYesIsGone() {
        val camera = Camera()
        var yes = true
        val claim = ShardCameraClaim { camera }
        val lost = CopyOnWriteArrayList<Boolean>()
        val a = claim.Handle("a", declared = true, allowed = { yes }, selfLost = { lost += it })
        var frames = 0
        assertTrue(a.take())
        a.analyze(ShardCameraClaim.TAKE_FPS) { frames++ }
        camera.send(frame(2))
        a.awaitAnalyzed(2_000)
        assertEquals(1, frames)
        assertEquals(1, camera.leavingOpen)
        yes = false
        repeat(3) { camera.send(frame(3)) }
        val until = System.nanoTime() + 5_000_000_000L
        while ((claim.holding.holder != null || lost.isEmpty()) && System.nanoTime() < until) Thread.sleep(5)
        a.awaitAnalyzed(2_000)
        assertEquals("not one more", 1, frames)
        assertEquals("nobody holds it", null, claim.holding.holder)
        assertTrue("and it's closed", camera.sinks.isEmpty())
        assertEquals("the indicator is off", 0, camera.leavingOpen)
        assertEquals("the shard hears of it once", listOf(true), lost.toList())
        assertFalse(a.take())
        yes = true
        assertTrue("with a new yes it can again", a.take())
        yes = false
        assertFalse("asking again without one lets go", a.take())
        assertEquals(null, claim.holding.holder)
    }

    @Test fun oneShardHoldsItAtATimeAndOthersHearEachChange() {
        val camera = Camera()
        val claim = ShardCameraClaim { camera }
        val heard = CopyOnWriteArrayList<Any?>()
        claim.addListener { heard += it.holder }
        val a = claim.Handle("a", declared = true)
        val b = claim.Handle("b", declared = true)
        assertTrue(a.take())
        assertTrue("taking it again is a no-op", a.take())
        assertFalse(b.take())
        a.release()
        assertTrue(b.take())
        b.release()
        assertEquals(listOf<Any?>(a, null, b, null), heard.toList())
        assertTrue("closed with the claims", camera.sinks.isEmpty())
    }

    @Test fun aCameraThatSendsNoFrameIsNoClaim() {
        val camera = Camera(autoFirstFrame = false)
        val claim = ShardCameraClaim { camera }
        val a = claim.Handle("a", declared = true)
        assertFalse(a.take())
        assertFalse(a.isHeld)
        assertTrue(camera.sinks.isEmpty())
    }

    @Test fun framesReachTheAnalyzerCopiedAndTheIndicatorShowsOnlyWhileOneAnalyzes() {
        val camera = Camera()
        val claim = ShardCameraClaim { camera }
        val a = claim.Handle("a", declared = true)
        assertTrue(a.take())
        assertEquals("no analyzer yet: nothing leaves the panel", 0, camera.leavingOpen)
        val got = CopyOnWriteArrayList<String>()
        val done = CountDownLatch(1)
        a.analyze(5f) { f ->
            val y = f.planes[0].buffer
            got += "${f.width}x${f.height} r${f.rotationDegrees} y${y.get(0)} ${f.planes.size} planes"
            done.countDown()
        }
        assertEquals(1, camera.leavingOpen)
        assertEquals("the new rate's sink replaced the first", listOf(5f), camera.sinks.map { it.first })
        camera.send(frame(6))
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("6x2 r90 y6 3 planes"), got.toList())
        a.analyze(5f, null)
        assertEquals(0, camera.leavingOpen)
        a.analyze(5f) {}
        a.release()
        assertEquals(0, camera.leavingOpen)
    }

    @Test fun framesAndStateFromAReplacedSinkAreIgnored() {
        val camera = Camera()
        val claim = ShardCameraClaim { camera }
        val lost = CopyOnWriteArrayList<Boolean>()
        val a = claim.Handle("a", declared = true, selfLost = { lost += it })
        assertTrue(a.take())
        val oldSink = camera.sinks.single().second
        val widths = CopyOnWriteArrayList<Int>()
        val workerThread = java.util.concurrent.atomic.AtomicReference<Thread>()
        val started6 = CountDownLatch(1)
        val release6 = CountDownLatch(1)
        val done6 = CountDownLatch(1)
        val done8 = CountDownLatch(1)
        a.analyze(5f) { f ->
            widths += f.width
            when (f.width) {
                6 -> {
                    workerThread.set(Thread.currentThread())
                    started6.countDown()
                    release6.await(5, TimeUnit.SECONDS)
                    done6.countDown()
                }
                8 -> done8.countDown()
            }
        }
        assertEquals(1, camera.leavingOpen)
        // Hold the worker on the first accepted frame so a stale frame cannot be overwritten before it runs (#3249).
        camera.send(frame(6))
        assertTrue(started6.await(5, TimeUnit.SECONDS))
        oldSink.frame(frame(1))
        oldSink.lost()
        assertEquals(1, camera.leavingOpen)
        assertEquals(emptyList<Boolean>(), lost.toList())
        release6.countDown()
        assertTrue(done6.await(5, TimeUnit.SECONDS))
        waitForWorkerIdle(workerThread.get()!!)
        assertEquals("stale frame(1) must not run before frame(8) arrives", listOf(6), widths.toList())
        camera.send(frame(8))
        assertTrue(done8.await(5, TimeUnit.SECONDS))
        assertEquals(listOf(6, 8), widths.toList())
        oldSink.started()
        assertEquals(emptyList<Boolean>(), lost.toList())
        a.release()
    }

    @Test fun aFrameQueuedBeforeRateChangeDoesNotReachNewAnalyzer() {
        val camera = Camera()
        val claim = ShardCameraClaim { camera }
        val a = claim.Handle("a", declared = true)
        assertTrue(a.take())
        val widths = CopyOnWriteArrayList<Int>()
        val workerThread = java.util.concurrent.atomic.AtomicReference<Thread>()
        val started6 = CountDownLatch(1)
        val release6 = CountDownLatch(1)
        val done6 = CountDownLatch(1)
        val done8 = CountDownLatch(1)
        val analyzer = dev.glassworks.shard.CameraAnalyzer { f ->
            widths += f.width
            when (f.width) {
                6 -> {
                    workerThread.set(Thread.currentThread())
                    started6.countDown()
                    release6.await(5, TimeUnit.SECONDS)
                    done6.countDown()
                }
                8 -> done8.countDown()
            }
        }
        a.analyze(ShardCameraClaim.TAKE_FPS, analyzer)
        camera.send(frame(6))
        assertTrue(started6.await(5, TimeUnit.SECONDS))
        // Queue frame(7) on the live 2 fps sink while frame(6) blocks the worker, then swap to 5 fps.
        camera.send(frame(7))
        a.analyze(5f, analyzer)
        release6.countDown()
        assertTrue(done6.await(5, TimeUnit.SECONDS))
        waitForWorkerIdle(workerThread.get()!!)
        assertEquals("queued frame from replaced sink must be dropped", listOf(6), widths.toList())
        camera.send(frame(8))
        assertTrue(done8.await(5, TimeUnit.SECONDS))
        assertEquals(listOf(6, 8), widths.toList())
        a.release()
    }

    @Test fun aFailedRateChangeKeepsThePreviousSinkRateAndAnalyzer() {
        val camera = Camera()
        val claim = ShardCameraClaim { camera }
        val a = claim.Handle("a", declared = true)
        assertTrue(a.take())
        val before = CopyOnWriteArrayList<Int>()
        val after = CopyOnWriteArrayList<Int>()
        val done = CountDownLatch(1)
        a.analyze(ShardCameraClaim.TAKE_FPS) { f ->
            before += f.width
            done.countDown()
        }
        assertEquals(1, camera.leavingOpen)
        camera.failOpen = true
        assertTrue(runCatching { a.analyze(5f) { f -> after += f.width } }.isFailure)
        camera.failOpen = false
        assertEquals("previous sink stays open", listOf(ShardCameraClaim.TAKE_FPS), camera.sinks.map { it.first })
        assertEquals("the indicator stays on for the analyzer that still runs", 1, camera.leavingOpen)
        camera.send(frame(4))
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals("the previous analyzer keeps its frames (#3250 review)", listOf(4), before.toList())
        assertEquals(emptyList<Int>(), after.toList())
        a.analyze(5f) {}
        assertEquals("rolled-back fps lets a follow-up analyze(5f) reopen at 5 fps", listOf(5f), camera.sinks.map { it.first })
        a.release()
    }

    @Test fun aFailedInitialAnalyzeLeavesNoAnalyzerAndIndicatorOff() {
        val camera = Camera()
        val claim = ShardCameraClaim { camera }
        val a = claim.Handle("a", declared = true)
        assertTrue(a.take())
        val widths = CopyOnWriteArrayList<Int>()
        camera.failOpen = true
        assertTrue(runCatching { a.analyze(5f) { f -> widths += f.width } }.isFailure)
        camera.failOpen = false
        assertEquals("indicator stays off", 0, camera.leavingOpen)
        assertEquals("take sink stays open", listOf(ShardCameraClaim.TAKE_FPS), camera.sinks.map { it.first })
        camera.send(frame(4))
        a.awaitAnalyzed(5_000)
        assertEquals("frames on take sink must not reach a failed initial analyzer", emptyList<Int>(), widths.toList())
        assertEquals(0, camera.leavingOpen)
        a.release()
    }

    @Test fun aFrameWaitingForTheAnalyzerIsDroppedWhenFramesAreLost() {
        // Privacy goes on while the analyzer is busy with one frame and the next waits behind it: the indicator goes off,
        // and the waiting frame never reaches the shard (#3250 review).
        val camera = Camera()
        val claim = ShardCameraClaim { camera }
        val a = claim.Handle("a", declared = true)
        assertTrue(a.take())
        val sink = camera.sinks.single().second
        val analyzed = CopyOnWriteArrayList<Int>()
        val busy = CountDownLatch(1)
        val go = CountDownLatch(1)
        a.analyze(ShardCameraClaim.TAKE_FPS) { f ->
            analyzed += f.width
            if (f.width == 2) {
                busy.countDown()
                go.await(5, TimeUnit.SECONDS)
            }
        }
        camera.send(frame(2))
        assertTrue(busy.await(5, TimeUnit.SECONDS))
        camera.send(frame(3))
        sink.lost()
        assertEquals(0, camera.leavingOpen)
        go.countDown()
        a.awaitAnalyzed(5_000)
        assertEquals("only the frame analyzed before the camera was lost", listOf(2), analyzed.toList())
        a.release()
    }

    @Test fun framesOnReplacementSinkWithoutStartedRestoreIndicatorAndRecovery() {
        val camera = Camera()
        val claim = ShardCameraClaim { camera }
        val lost = CopyOnWriteArrayList<Boolean>()
        val a = claim.Handle("a", declared = true, selfLost = { lost += it })
        assertTrue(a.take())
        val oldSink = camera.sinks.single().second
        val done = CountDownLatch(1)
        val leavingWhenAnalyzed = java.util.concurrent.atomic.AtomicInteger(-1)
        a.analyze(ShardCameraClaim.TAKE_FPS) {
            leavingWhenAnalyzed.set(camera.leavingOpen)
            done.countDown()
        }
        assertEquals(1, camera.leavingOpen)
        oldSink.lost()
        assertEquals(0, camera.leavingOpen)
        assertEquals(listOf(true), lost.toList())
        // Swap to a new sink; CameraHub starts it with on=true and emits no started() if the gate is unchanged.
        a.analyze(5f) {
            leavingWhenAnalyzed.set(camera.leavingOpen)
            done.countDown()
        }
        oldSink.started()
        assertEquals("stale started() from replaced sink stays ignored", listOf(true), lost.toList())
        oldSink.frame(frame(6))
        assertEquals("a frame finishing on the replaced sink recovers nothing", listOf(true), lost.toList())
        assertEquals(0, camera.leavingOpen)
        camera.send(frame(6))
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals("indicator is back on before the frame is analyzed", 1, leavingWhenAnalyzed.get())
        assertEquals(1, camera.leavingOpen)
        assertEquals("recovery reported when frames flow on replacement sink", listOf(true, false), lost.toList())
        a.release()
    }

    @Test fun aSlowAnalyzerGetsTheNewestFrameNotEveryOne() {
        val camera = Camera()
        val claim = ShardCameraClaim { camera }
        val a = claim.Handle("a", declared = true)
        assertTrue(a.take())
        val firstStarted = CountDownLatch(1)
        val gate = CountDownLatch(1)
        val widths = CopyOnWriteArrayList<Int>()
        val workerThread = java.util.concurrent.atomic.AtomicReference<Thread>()
        val two = CountDownLatch(2)
        a.analyze(10f) { f ->
            widths += f.width
            if (widths.size == 1) {
                workerThread.set(Thread.currentThread())
                firstStarted.countDown()
                gate.await(5, TimeUnit.SECONDS)
            }
            two.countDown()
        }
        camera.send(frame(2))
        assertTrue(firstStarted.await(5, TimeUnit.SECONDS))
        camera.send(frame(4))
        camera.send(frame(6))
        camera.send(frame(8))
        gate.countDown()
        assertTrue(two.await(5, TimeUnit.SECONDS))
        waitForWorkerIdle(workerThread.get()!!)
        assertEquals("the first, then only the newest that waited", listOf(2, 8), widths.toList())
        a.release()
    }

    @Test fun whatTheAnalyzerThrowsGoesToTheShardsGuardAndTheHolderHearsFramesStopAndComeBack() {
        val camera = Camera()
        val claim = ShardCameraClaim { camera }
        val guarded = CountDownLatch(1)
        val lost = CopyOnWriteArrayList<Boolean>()
        val a = claim.Handle("a", declared = true, guard = { block -> runCatching(block); guarded.countDown() }, selfLost = { lost += it })
        assertTrue(a.take())
        a.analyze(5f) { throw IllegalStateException("a shard's bug") }
        camera.send(frame(4))
        assertTrue(guarded.await(5, TimeUnit.SECONDS))
        camera.sinks.forEach { it.second.lost() }
        camera.sinks.forEach { it.second.started() }
        assertEquals(listOf(true, false), lost.toList())
        a.release()
    }

    /** Privacy going on (or another app taking the camera) stops the frames: nothing leaves, so the indicator goes off. */
    @Test fun theIndicatorIsOffWhileTheHoldersFramesAreLostAndBackWhenTheyReturn() {
        val camera = Camera()
        val claim = ShardCameraClaim { camera }
        val lost = CopyOnWriteArrayList<Boolean>()
        val a = claim.Handle("a", declared = true, selfLost = { lost += it })
        assertTrue(a.take())
        a.analyze(5f) {}
        assertEquals(1, camera.leavingOpen)
        camera.sinks.forEach { it.second.lost() }
        assertEquals("no frames, nothing leaving", 0, camera.leavingOpen)
        assertEquals(listOf(true), lost.toList())
        camera.sinks.forEach { it.second.started() }
        assertEquals("frames again, for an analyzer still set", 1, camera.leavingOpen)
        assertEquals(listOf(true, false), lost.toList())
        a.analyze(5f, null)
        camera.sinks.forEach { it.second.lost() }
        camera.sinks.forEach { it.second.started() }
        assertEquals("no analyzer: nothing leaves on the way back", 0, camera.leavingOpen)
        a.release()
        assertEquals(0, camera.leavingOpen)
    }

    @Test fun anOpenThatFailsLeavesTheCameraFreeAndTellsNoOne() {
        val camera = Camera()
        val claim = ShardCameraClaim { camera }
        val heard = CopyOnWriteArrayList<Any?>()
        claim.addListener { heard += it.holder }
        val a = claim.Handle("a", declared = true)
        camera.failOpen = true
        assertFalse(runCatching { a.take() }.getOrDefault(false))
        assertFalse(a.isHeld)
        assertEquals("nobody heard of a claim that never was", emptyList<Any?>(), heard.toList())
        camera.failOpen = false
        assertTrue("free for the next take", claim.Handle("b", declared = true).take())
    }

    @Test fun aTakeInterruptedWhileWaitingForTheFirstFrameLetsGoOfIt() {
        val camera = Camera(autoFirstFrame = false, firstFrameMs = 10_000L)
        val claim = ShardCameraClaim { camera }
        val a = claim.Handle("a", declared = true)
        var result: Result<Boolean>? = null
        var stillInterrupted = false
        val t = Thread {
            result = runCatching { a.take() }
            stillInterrupted = Thread.currentThread().isInterrupted
        }
        t.start()
        waitFor { camera.sinks.size == 1 }
        t.interrupt()
        t.join(5_000)
        assertEquals(false, result?.getOrNull())
        assertTrue("the interrupt is kept for the caller", stillInterrupted)
        assertFalse(a.isHeld)
        assertTrue("its sink is closed", camera.sinks.isEmpty())
        assertEquals(null, claim.holding.holder)
    }

    @Test fun aTimedOutTakeDoesNotLetGoOfANewerTake() {
        val camera = Camera(autoFirstFrame = false, firstFrameMs = 600L)
        val claim = ShardCameraClaim { camera }
        val a = claim.Handle("a", declared = true)
        var old: Boolean? = null
        val t = Thread { old = a.take() }
        t.start()
        waitFor { camera.sinks.size == 1 }
        a.release()
        var newer: Boolean? = null
        val u = Thread { newer = a.take() }
        u.start()
        waitFor { camera.sinks.size == 1 }
        camera.send(frame(4))
        u.join(5_000)
        t.join(5_000)
        assertEquals(true, newer)
        assertEquals(false, old)
        assertTrue("the newer take still holds it", a.isHeld)
        a.release()
    }

    @Test fun aSlowCameraGetsAsLongAsItSaysForItsFirstFrame() {
        val camera = Camera(autoFirstFrame = false, firstFrameMs = 6_000L)
        val claim = ShardCameraClaim { camera }
        val a = claim.Handle("a", declared = true)
        var took: Boolean? = null
        val t = Thread { took = a.take() }
        t.start()
        waitFor { camera.sinks.size == 1 }
        Thread.sleep(2_500) // past the old two seconds
        camera.send(frame(4))
        t.join(5_000)
        assertEquals(true, took)
        a.release()
    }

    @Test fun analysesNeverOverlapAcrossAReleaseAndATakeAndStopWaitsForTheOneUnderWay() {
        val camera = Camera()
        val claim = ShardCameraClaim { camera }
        val a = claim.Handle("a", declared = true)
        val inside = java.util.concurrent.atomic.AtomicInteger()
        val most = java.util.concurrent.atomic.AtomicInteger()
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val hold = java.util.concurrent.atomic.AtomicBoolean(true)
        val analyzer = dev.glassworks.shard.CameraAnalyzer {
            most.accumulateAndGet(inside.incrementAndGet(), ::maxOf)
            calls.incrementAndGet()
            // Deaf to interrupts, as a shard's code may be.
            val until = System.currentTimeMillis() + 5_000
            while (hold.get() && System.currentTimeMillis() < until) Thread.onSpinWait()
            inside.decrementAndGet()
        }
        assertTrue(a.take())
        a.analyze(10f, analyzer)
        camera.send(frame(2))
        waitFor { inside.get() == 1 }
        a.release()
        assertTrue(a.take())
        a.analyze(10f, analyzer)
        camera.send(frame(4))
        Thread.sleep(300)
        assertEquals("no second analysis while the first runs", 1, most.get())
        Thread { Thread.sleep(300); hold.set(false) }.start()
        a.stop()
        assertEquals("stop returned once the analysis under way was done", 0, inside.get())
        val after = calls.get()
        Thread.sleep(300)
        assertEquals("nothing after stop", after, calls.get())
        assertEquals(1, most.get())
    }

    private fun waitForWorkerIdle(worker: Thread) {
        waitFor { worker.state == Thread.State.WAITING }
    }

    private fun waitFor(condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!condition()) {
            check(System.currentTimeMillis() < until) { "timed out" }
            Thread.sleep(10)
        }
    }

    @Test fun aStoppedShardCantTakeItAgain() {
        val claim = ShardCameraClaim { Camera() }
        val a = claim.Handle("a", declared = true)
        assertTrue(a.take())
        a.stop()
        assertFalse(a.isHeld)
        assertFalse(a.take())
    }
}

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
    private class Camera(@Volatile var on: Boolean = true, val autoFirstFrame: Boolean = true) : SharedCamera {
        val sinks = CopyOnWriteArrayList<Pair<Float, SharedCamera.Sink>>()
        @Volatile var leavingOpen = 0
        override val usable: Boolean get() = on
        override fun open(fps: Float, sink: SharedCamera.Sink): AutoCloseable {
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

    @Test fun aSlowAnalyzerGetsTheNewestFrameNotEveryOne() {
        val camera = Camera()
        val claim = ShardCameraClaim { camera }
        val a = claim.Handle("a", declared = true)
        assertTrue(a.take())
        val gate = CountDownLatch(1)
        val widths = CopyOnWriteArrayList<Int>()
        val two = CountDownLatch(2)
        a.analyze(10f) { f ->
            widths += f.width
            if (widths.size == 1) gate.await(5, TimeUnit.SECONDS)
            two.countDown()
        }
        camera.send(frame(2))
        Thread.sleep(200) // the analyzer is busy with the first
        camera.send(frame(4))
        camera.send(frame(6))
        camera.send(frame(8))
        gate.countDown()
        assertTrue(two.await(5, TimeUnit.SECONDS))
        Thread.sleep(200)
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

    @Test fun aStoppedShardCantTakeItAgain() {
        val claim = ShardCameraClaim { Camera() }
        val a = claim.Handle("a", declared = true)
        assertTrue(a.take())
        a.stop()
        assertFalse(a.isHeld)
        assertFalse(a.take())
    }
}

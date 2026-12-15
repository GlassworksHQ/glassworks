/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.camera

import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.glassworks.pane.SharedCamera
import dev.glassworks.shards.ShardCameraClaim
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A shard's camera claim (#2493) on a real camera: the hub the camera pane uses, behind [SharedCamera] as the wiring
 * puts it, with a shard's claim taking it and analyzing frames. Run by hand on a device or an emulator with a camera:
 * `adb shell am instrument -w dev.glassworks.panes.camera.test/androidx.test.runner.AndroidJUnitRunner`. It skips on
 * one without.
 */
@RunWith(AndroidJUnit4::class)
class SharedCameraOnDeviceTest {
    @Test fun aShardTakesTheDevicesCameraAndAnalyzesItsFramesThroughTheHub() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assumeTrue("no camera here", context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY))
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)

        val hub = CameraHub(context, log = { Log.i(TAG, it) })
        val leaving = java.util.concurrent.atomic.AtomicInteger()
        val privacy = java.util.concurrent.atomic.AtomicBoolean()
        // As the camera pane's wiring makes it: the privacy switch gates the shard's sink, and the hub's first-frame grace.
        val shared = object : SharedCamera {
            override val usable get() = !privacy.get()
            override fun open(fps: Float, sink: SharedCamera.Sink) = hub.openYuv(fps, sink) { !privacy.get() }
            override val firstFrameMs = CameraHub.FIRST_FRAME_MS
            override fun leaving(): AutoCloseable { leaving.incrementAndGet(); return AutoCloseable { leaving.decrementAndGet() } }
        }
        val claim = ShardCameraClaim { shared }
        val lost = CopyOnWriteArrayList<Boolean>()
        val shard = claim.Handle("probe", declared = true, selfLost = { lost += it })
        try {
            assertTrue("the claim: frames within the hub's first-frame grace", shard.take())
            val seen = CopyOnWriteArrayList<String>()
            val times = CopyOnWriteArrayList<Long>()
            val five = CountDownLatch(5)
            shard.analyze(5f) { frame ->
                val y = frame.planes[0].buffer
                // Every row of Y is there: at least (height - 1) strides plus a row.
                val wanted = frame.planes[0].rowStride * (frame.height - 1) + frame.width
                seen += "${frame.width}x${frame.height} r${frame.rotationDegrees} ${frame.planes.size} planes y${y.remaining() >= wanted}"
                times += System.nanoTime()
                five.countDown()
            }
            assertEquals("the indicator: frames may leave while a shard analyzes", 1, leaving.get())
            assertTrue("five frames in ten seconds", five.await(10, TimeUnit.SECONDS))
            val spanMs = (times.last() - times.first()) / 1_000_000.0
            val fps = (times.size - 1) * 1000.0 / spanMs
            Log.i(TAG, "frames: ${seen.first()}; ${times.size} in ${spanMs.toInt()} ms, ${"%.1f".format(fps)} fps")
            assertTrue(seen.toString(), seen.all { it.endsWith("3 planes ytrue") })
            assertTrue("at most about the 5 fps asked for: $fps", fps < 7.5)

            // Privacy on while the shard analyzes: frames stop at once, the indicator goes off, the shard hears it.
            privacy.set(true)
            val offAt = System.nanoTime()
            awaitTrue("frames lost after privacy went on") { lost == listOf(true) }
            assertEquals("privacy on: nothing leaving", 0, leaving.get())
            Thread.sleep(300) // a frame the analyzer had already been handed may finish
            val frozen = times.size
            Thread.sleep(1_500)
            assertEquals("no frame while privacy is on", frozen, times.size)
            Log.i(TAG, "privacy on: frames stopped in ${(System.nanoTime() - offAt) / 1_000_000} ms")

            // Privacy off (the wiring idles the hub): frames come back to the same claim, no take() again.
            privacy.set(false)
            hub.idle()
            val back = CountDownLatch(3)
            shard.analyze(5f) { back.countDown() }
            assertTrue("frames back after privacy went off", back.await(CameraHub.FIRST_FRAME_MS + 5_000, TimeUnit.MILLISECONDS))
            assertEquals(listOf(true, false), lost.toList())
            assertEquals("privacy off: frames may leave again", 1, leaving.get())
            assertTrue("still the shard's claim", shard.isHeld)
        } finally {
            shard.release()
            hub.release()
        }
        assertEquals("let go: nothing leaving", 0, leaving.get())
    }

    private fun awaitTrue(what: String, condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!condition()) {
            assertTrue(what, System.currentTimeMillis() < until)
            Thread.sleep(20)
        }
    }

    private companion object {
        const val TAG = "SharedCameraOnDevice"
    }
}

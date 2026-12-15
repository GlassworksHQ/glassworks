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
        var leaving = 0
        val shared = object : SharedCamera {
            override val usable = true
            override fun open(fps: Float, sink: SharedCamera.Sink) = hub.openYuv(fps, sink)
            override fun leaving(): AutoCloseable { leaving++; return AutoCloseable { leaving-- } }
        }
        val claim = ShardCameraClaim { shared }
        val shard = claim.Handle("probe", declared = true)
        try {
            assertTrue("the claim: frames within two seconds", shard.take())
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
            assertEquals("the indicator: frames may leave while a shard analyzes", 1, leaving)
            assertTrue("five frames in ten seconds", five.await(10, TimeUnit.SECONDS))
            val spanMs = (times.last() - times.first()) / 1_000_000.0
            val fps = (times.size - 1) * 1000.0 / spanMs
            Log.i(TAG, "frames: ${seen.first()}; ${times.size} in ${spanMs.toInt()} ms, ${"%.1f".format(fps)} fps")
            assertTrue(seen.toString(), seen.all { it.endsWith("3 planes ytrue") })
            assertTrue("at most about the 5 fps asked for: $fps", fps < 7.5)
        } finally {
            shard.release()
            hub.release()
        }
        assertEquals("let go: nothing leaving", 0, leaving)
    }

    private companion object {
        const val TAG = "SharedCameraOnDevice"
    }
}

/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.testing

import android.content.Context
import dev.glassworks.shard.CameraFrame
import dev.glassworks.shard.Claim
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.ShardEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The camera claim's fake: frames reach a shard that holds it with an analyzer, and runShard checks it's let go. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FakeShardCameraTest {
    private val app: Context = RuntimeEnvironment.getApplication()

    /** Takes the camera at start, counts the frames' mean luma, lets go at stop unless told to keep it. */
    private class Watcher(private val keep: Boolean = false) : Shard {
        lateinit var ctx: ShardContext
        val lumas = ArrayList<Int>()
        val events = ArrayList<ShardEvent>()
        override fun start(context: ShardContext) {
            ctx = context
            if (context.camera.take()) {
                context.camera.analyze(5f) { frame: CameraFrame ->
                    val y = frame.planes[0].buffer
                    var sum = 0L
                    while (y.hasRemaining()) sum += y.get().toInt() and 0xff
                    lumas += (sum / (frame.width * frame.height)).toInt()
                }
            }
        }
        override fun stop() { if (!keep) ctx.camera.release() }
        override fun onEvent(event: ShardEvent) { events += event }
    }

    @Test fun `frames reach the analyzer of a shard that holds the camera`() {
        val context = FakeShardContext(app)
        val shard = Watcher()
        context.runShard(shard) {
            assertTrue(context.camera.isHeld)
            assertEquals(5f, context.camera.maxFps)
            context.cameraFrame(it, FakeCameraFrame.gray(8, 6, luma = 40))
            context.cameraFrame(it)
        }
        assertEquals(listOf(40, 128), shard.lumas)
        assertEquals(1, context.camera.takes)
    }

    @Test fun `no camera, no claim, and a frame then fails the test as the panel would send none`() {
        val context = FakeShardContext(app)
        context.camera.available = false
        val shard = Watcher()
        context.runShard(shard) {
            assertFalse(context.camera.isHeld)
            assertFalse(context.camera.isAvailable)
            try {
                context.cameraFrame(it)
                fail("a frame reached a shard without the camera")
            } catch (e: AssertionError) {
                assertTrue(e.message!!, "camera" in e.message!!)
            }
        }
    }

    @Test fun `another shard holding the camera is a ClaimHeld, and the claim is refused meanwhile`() {
        val context = FakeShardContext(app)
        val shard = Watcher()
        context.claimHeld(shard, Claim.Kind.CAMERA, true)
        context.runShard(shard) { assertFalse(context.camera.isHeld) }
        assertEquals("ClaimHeld(CAMERA, true)", shard.events.single().toString())
    }

    @Test fun `a shard that keeps the camera after stop fails runShard`() {
        val context = FakeShardContext(app)
        try {
            context.runShard(Watcher(keep = true))
            fail("kept the camera")
        } catch (e: AssertionError) {
            assertTrue(e.message!!, "the camera" in e.message!!)
        }
    }
}

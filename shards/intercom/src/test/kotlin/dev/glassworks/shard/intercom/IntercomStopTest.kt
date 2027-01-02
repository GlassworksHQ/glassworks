/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.os.Looper
import dev.glassworks.shard.testing.FakeShardContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The shard stops in the middle of a call while baresip doesn't answer any more: nothing of it stays on the screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IntercomStopTest {
    private val context = FakeShardContext(RuntimeEnvironment.getApplication(), "intercom")
    private val hangs = CountDownLatch(1)
    private val sip = object : Sip {
        override var listener: (SipEvent) -> Unit = {}
        override fun start(config: String) = 0
        override fun stop() {}
        override fun account(aor: String?, password: String?) = 0
        override fun dial(uri: String, camera: Boolean) = 0
        override fun answer(id: String, camera: Boolean) = 0
        override fun decline(id: String) = 0.also { hangs.await(20, TimeUnit.SECONDS) }
        override fun hangUp(id: String) = 0
        override fun mute(id: String, muted: Boolean) = 0
        override fun addresses(ips: List<String>) = 0
        override fun sync() {}
        override fun playbackGain(gain: Float) {}
        override fun register() = 0
    }
    private val nowhere = object : NetworkWatch {
        override fun start(changed: (List<String>) -> Unit, validated: () -> Unit) {}
        override fun stop() {}
    }
    private val nobody = object : NetworkPanels {
        override fun start(me: PeerRecord, changed: (List<PeerRecord>) -> Unit) {}
        override fun stop() {}
    }
    private val silent = object : Ringer {
        override fun start() {}
        override fun stop() {}
    }
    private val main = shadowOf(Looper.getMainLooper())

    @Test fun `its card goes at once, and no other comes`() {
        val shard = IntercomShard({ sip }, { nowhere }, { _, _ -> silent }, makeIdentity = { TestIdentity() }, makeNetworkPanels = { nobody })
        shard.start(context)
        val until = System.nanoTime() + 10_000_000_000L
        while (context.overlays.current == null && System.nanoTime() < until) {
            sip.listener(SipEvent.Incoming("door", "sip:door@192.0.2.10", "Front door"))
            Thread.sleep(50)
            main.idle()
        }
        assertNotNull("the call's card", context.overlays.current)
        shard.stop()
        assertNull("its thread still hangs", context.overlays.current)
        val shown = context.overlays.shown.size
        main.idleFor(Duration.ofMinutes(2))
        assertEquals(shown, context.overlays.shown.size)
        assertTrue("nothing waits", main.nextScheduledTaskTime.isZero)
        hangs.countDown()
    }
}

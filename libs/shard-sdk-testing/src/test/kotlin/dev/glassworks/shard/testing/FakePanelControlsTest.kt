/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.testing

import android.content.Context
import dev.glassworks.shard.KeyPress
import dev.glassworks.shard.PanelEventKind
import dev.glassworks.shard.PlaybackState
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.ShardEvent
import dev.glassworks.shard.TouchGesture
import dev.glassworks.shard.VoiceState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The panel's own events reach only a shard that listens for them, and its controls record what it asked. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FakePanelControlsTest {
    private val app: Context = RuntimeEnvironment.getApplication()

    private class Listening(private val kinds: Set<PanelEventKind>) : Shard {
        val events = ArrayList<ShardEvent>()
        lateinit var ctx: ShardContext
        override fun start(context: ShardContext) {
            ctx = context
            context.panel.listen(kinds)
        }
        override fun stop() {}
        override fun onEvent(event: ShardEvent) { events += event }
    }

    @Test fun `each new event reaches a shard that listens for its kind`() {
        val context = FakeShardContext(app)
        val shard = Listening(PanelEventKind.entries.toSet())
        context.runShard(shard) {
            context.screenChanged(it, false)
            context.presenceChanged(it, true)
            context.voiceChanged(it, VoiceState.LISTENING)
            context.keyPressed(it, "button_1", KeyPress.LONG)
            context.viewChanged(it, "/lovelace/kitchen")
            context.nowPlaying(it, PlaybackState.PLAYING, "Song", "Band", null)
            context.gestureMade(it, TouchGesture.FingerHold(2))
        }
        assertEquals(
            listOf(
                "ScreenChanged(false)", "PresenceChanged(true)", "VoiceChanged(LISTENING)", "KeyPressed(button_1, LONG)",
                "ViewChanged(/lovelace/kitchen)", "NowPlaying(PLAYING, Song, Band, null)",
                "GestureMade(FingerHold(2))",
            ),
            shard.events.map { it.toString() },
        )
    }

    @Test fun `an event of a kind the shard doesn't listen for fails the test, as the panel would never send it`() {
        val context = FakeShardContext(app)
        val shard = Listening(setOf(PanelEventKind.VIEW))
        context.runShard(shard) {
            context.viewChanged(it, "/lovelace/0")
            try {
                context.screenChanged(it, true)
                fail("sent an event the shard doesn't listen for")
            } catch (e: AssertionError) {
                assertTrue(e.message!!, "SCREEN" in e.message!!)
            }
        }
        assertEquals(1, shard.events.size)
    }

    @Test fun `controls record what the shard asked, and refuse while not allowed`() {
        val context = FakeShardContext(app)
        val panel = context.panel
        assertTrue(panel.wakeScreen())
        assertTrue(panel.keepsScreenOn)
        panel.letScreenSleep()
        assertFalse(panel.keepsScreenOn)
        assertTrue(panel.showView("/lovelace/hall"))
        assertTrue(panel.startVoiceTurn())
        panel.allowed = false
        assertFalse(panel.wakeScreen())
        assertFalse(panel.showView("/lovelace/kitchen"))
        assertFalse(panel.startVoiceTurn())
        assertEquals(1, panel.wakes)
        assertEquals(listOf("/lovelace/hall"), panel.views)
        assertEquals(1, panel.voiceTurns)
        panel.listen(setOf(PanelEventKind.KEYS))
        panel.listen(emptySet())
        assertEquals("the last listen replaces the kinds", emptySet<PanelEventKind>(), panel.listening)
    }
}

/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.testing

import android.content.Context
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.EventEntity
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** README.md's example, line for line (the build's readmeSnippets check), against a doorbell like the SDK README's. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReadmeExampleTest {
    private val app: Context = RuntimeEnvironment.getApplication()

    private class DoorbellShard : Shard {
        private lateinit var shard: ShardContext
        private lateinit var ring: EventEntity
        override fun start(context: ShardContext) {
            shard = context
            ring = EventEntity(context.objectId("ring"), "Ring", eventTypes = listOf("pressed"))
        }
        override fun stop() = shard.speaker.release()
        override fun entities(): List<ApiEntity> = listOf(ring)
        fun pressed() {
            shard.sendEvent(ring, "pressed")
            if (shard.prefs.getBoolean("chime", true) && shard.speaker.take()) shard.speaker.release()
        }
    }

    @Test fun `the README's example`() {
        val context = FakeShardContext(app, id = "doorbell")
        val shard = DoorbellShard()
        context.runShard(shard) {
            context.settingChanged(shard, "chime", false)
            shard.pressed()
            assertEquals(listOf("shard_doorbell_ring" to "pressed"), context.sentEvents)
            assertFalse(context.speaker.isHeld)
        }
        assertEquals("the chime was off, so it never took the speaker", 0, context.speaker.takes)
    }
}

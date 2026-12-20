/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.EventEntity

/**
 * The README's example, compiled (never run: it needs a panel). If the API changes, this stops compiling. Keep it in
 * sync with README.md (the readmeSnippets task checks).
 */
@Suppress("unused")
class DoorbellShard : Shard {
    private lateinit var shard: ShardContext
    private lateinit var ring: EventEntity

    override fun start(context: ShardContext) {
        shard = context
        ring = EventEntity(context.objectId("ring"), context.words("doorbell.ring"), eventTypes = listOf("pressed"))
        context.settings.show(
            listOf(
                Setting.Switch(
                    key = "chime", title = context.words("doorbell.chime"), detail = "",
                    default = true, entity = SettingEntity.DISABLED_BY_DEFAULT,
                ),
            ),
        )
    }

    override fun stop() {
        shard.speaker.release()
    }

    override fun entities(): List<ApiEntity> = listOf(ring)

    fun pressed() {
        shard.sendEvent(ring, "pressed")
        if (shard.prefs.getBoolean("chime", true) && shard.speaker.take()) {
            // Play the chime, then let go of the speaker.
            shard.speaker.release()
        }
    }
}

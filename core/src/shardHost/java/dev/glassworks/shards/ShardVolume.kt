/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import dev.glassworks.audio.MasterVolume
import dev.glassworks.shard.PanelVolume

/**
 * The panel's master volume as a shard sees it ([dev.glassworks.shard.ShardContext.volume], #940): the level, 0 while
 * muted, and the set and step Home Assistant's speaker entity uses, so a shard's call buttons move the Sound page and
 * Manage too. Turning it up unmutes first, as the volume keys do: a person pressing + on a call wants to hear it.
 */
class ShardVolume(private val volume: MasterVolume) : PanelVolume {
    override val level: Float get() = if (volume.muted) 0f else volume.level

    override fun set(level: Float) {
        volume.set(level)
        if (level > 0f && volume.muted) volume.mute(false)
    }

    override fun stepUp() {
        if (volume.muted) volume.mute(false) else volume.step(true)
    }

    override fun stepDown() = volume.step(false)
}

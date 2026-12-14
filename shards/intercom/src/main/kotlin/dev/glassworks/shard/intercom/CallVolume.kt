/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import dev.glassworks.shard.PanelVolume

/**
 * The call's volume (#940): the panel's master volume, which Android's call stream doesn't follow. The master level
 * becomes the call's playback gain ([Sip.playbackGain], level squared so each step sounds like one; 0 is silence),
 * and the card's − and + move the master itself ([PanelVolume.step]), so the Sound page, Manage and Home Assistant's
 * speaker entity move with them. Any thread.
 */
class CallVolume(
    private val panel: PanelVolume,
    /** Applies a playback gain, 0 to 1. */
    private val apply: (Float) -> Unit,
    /** The level changed: the card shows it. */
    private val shown: (Float) -> Unit = {},
) {
    /** The master level, 0 to 1, as last heard. */
    @Volatile var level: Float = panel.level.coerceIn(0f, 1f)
        private set

    /** Applies the level as it is now: at the start, before any call. */
    fun start() = apply(gain(level))

    /** The panel's volume changed ([dev.glassworks.shard.ShardEvent.VolumeGain.level]), mid-call too. */
    fun changed(level: Float) {
        this.level = level.coerceIn(0f, 1f)
        apply(gain(this.level))
        shown(this.level)
    }

    /** The card's − or +: one step of the panel's volume, for everyone. */
    fun step(up: Boolean) = if (up) panel.stepUp() else panel.stepDown()

    /** The level as the card reads it out, 0 to 100. */
    val percent: Int get() = Math.round(level * 100)

    companion object {
        /** A level's playback gain: squared, so the steps sound even; 0 stays 0. */
        fun gain(level: Float): Float = level.coerceIn(0f, 1f).let { it * it }
    }
}

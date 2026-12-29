/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.testing

import dev.glassworks.shard.PanelControls
import dev.glassworks.shard.PanelEventKind
import dev.glassworks.shard.PanelLight
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A [PanelControls] that records what the shard asked for. Every control says yes until a test sets [allowed] to false,
 * as a panel does when the shard asks too often or something is in front. Safe from any thread.
 */
public class FakePanelControls : PanelControls {
    /** The light sensor's latest snapshot, or null for a panel without one. */
    @Volatile override var roomLight: PanelLight? = null

    /** While false, every control refuses, as the panel does when it says no. */
    @Volatile public var allowed: Boolean = true

    /** The kinds the shard listens for now ([listen]). */
    @Volatile public var listening: Set<PanelEventKind> = emptySet()
        private set

    /** How many times the panel woke the screen for the shard. */
    @Volatile public var wakes: Int = 0
        private set

    /** Whether the shard keeps the screen on now: from a [wakeScreen] until its [letScreenSleep]. */
    @Volatile public var keepsScreenOn: Boolean = false
        private set

    /** The views the panel showed for the shard ([showView]), in order. */
    public val views: MutableList<String> = CopyOnWriteArrayList()

    /** How many voice turns the panel started for the shard. */
    @Volatile public var voiceTurns: Int = 0
        private set

    /** Records the kinds ([listening]). */
    override fun listen(kinds: Set<PanelEventKind>) {
        listening = kinds.toSet()
    }

    /** Counts the wake ([wakes]) and keeps the screen on, when [allowed]. */
    override fun wakeScreen(): Boolean = synchronized(this) {
        if (!allowed) return false
        wakes++
        keepsScreenOn = true
        true
    }

    /** Stops keeping the screen on ([keepsScreenOn]). */
    override fun letScreenSleep() {
        keepsScreenOn = false
    }

    /** Records [path] ([views]), when [allowed]. */
    override fun showView(path: String): Boolean {
        if (!allowed) return false
        views += path
        return true
    }

    /** Counts the turn ([voiceTurns]), when [allowed]. */
    override fun startVoiceTurn(): Boolean = synchronized(this) {
        if (!allowed) return false
        voiceTurns++
        true
    }
}

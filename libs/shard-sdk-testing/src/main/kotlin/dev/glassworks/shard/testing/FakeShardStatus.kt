/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.testing

import dev.glassworks.shard.ShardStatus

/**
 * A [ShardStatus] that keeps every line the shard showed, as the panel would show it: one line, cut to
 * [ShardStatus.MAX_LENGTH] characters with "…". It shows each change at once; the panel shows at most one a second.
 */
public class FakeShardStatus : ShardStatus {
    /**
     * One line as shown.
     *
     * @property text The line, one line of at most [ShardStatus.MAX_LENGTH] characters.
     * @property state How it reads.
     */
    public class Line(public val text: String, public val state: ShardStatus.State) {
        /** `state: text`, for assertions. */
        override fun toString(): String = "$state: $text"
    }

    /** Every change, in order: a line, or null where the shard cleared it. Safe to read from any thread. */
    public val history: MutableList<Line?> = java.util.concurrent.CopyOnWriteArrayList()

    /** The line showing now, or null. */
    public val current: Line? get() = history.lastOrNull()

    /** Shows [text] in [state], as the panel shows it. */
    override fun show(text: String, state: ShardStatus.State) {
        val one = text.replace(Regex("\\s+"), " ").trim()
        history += Line(if (one.length <= ShardStatus.MAX_LENGTH) one else one.take(ShardStatus.MAX_LENGTH - 1).trimEnd() + "…", state)
    }

    /** Clears the line. */
    override fun clear() {
        history += null
    }
}

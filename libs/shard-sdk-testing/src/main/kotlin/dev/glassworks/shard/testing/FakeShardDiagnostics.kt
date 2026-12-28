/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.testing

import dev.glassworks.shard.ShardDiagnostics
import java.util.concurrent.CopyOnWriteArrayList

/**
 * In-memory [dev.glassworks.shard.ShardDiagnostics] for tests: keeps the latest snapshot and every published snapshot
 * in order.
 */
public class FakeShardDiagnostics : ShardDiagnostics {
    private val lock = Any()

    /** The current snapshot, or null when cleared or never published. */
    @Volatile public var current: ShardDiagnostics.Snapshot? = null
        private set

    /** Every snapshot passed to [publish], in order. */
    public val history: MutableList<ShardDiagnostics.Snapshot> = CopyOnWriteArrayList()

    /** How many times [clear] was called. */
    @Volatile public var clearCount: Int = 0
        private set

    /** Records [snapshot] as [current] and appends it to [history]. */
    override fun publish(snapshot: ShardDiagnostics.Snapshot) {
        synchronized(lock) {
            current = snapshot
            history += snapshot
        }
    }

    /** Clears [current] and increments [clearCount]. */
    override fun clear() {
        synchronized(lock) {
            current = null
            clearCount++
        }
    }
}

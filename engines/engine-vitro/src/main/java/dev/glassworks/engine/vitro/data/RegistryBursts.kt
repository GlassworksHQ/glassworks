/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.data.HaDashboardClient.Companion.REGISTRY_DEBOUNCE_MS

/**
 * The longest a registry's refetch waits for a burst of its update events that never pauses ([REGISTRY_DEBOUNCE_MS]
 * after each one): a constant stream is still read this often.
 */
internal const val REGISTRY_DEBOUNCE_MAX_MS = 2_000L

/**
 * [HaBootstrapMetadata]'s registry refetch debounce: a registry changed, and [read] reads it again once its burst of
 * events is over, for the connection the burst is for.
 */
internal class RegistryBursts(
    private val transport: HaWsTransport,
    /** Reads [HassRegistries.Kind] again on connection `gen`, if anyone still wants it there. */
    private val read: (kind: HassRegistries.Kind, gen: Int) -> Unit,
    /** Notified immediately when any registry change event arrives, before debounce. */
    private val onEvent: () -> Unit = {},
) {
    /**
     * A burst of one registry's update events on one connection ([refetch]): [events] counts them, so only the
     * timer of the last one reads the registry. Guarded by [burstLock].
     */
    private class RegistryBurst { var events = 0 }

    /**
     * The bursts waiting to be read, by registry and the connection they're for: one still waiting for a connection that
     * dropped doesn't swallow the next connection's. Guarded by [burstLock].
     */
    private val registryBursts = HashMap<Pair<HassRegistries.Kind, Int>, RegistryBurst>()

    // A burst blocks reuse from its first event. Once it ends, only a reply to the new read can confirm the list.
    private val revisions = LongArray(HassRegistries.Kind.values().size)

    fun revision(kind: HassRegistries.Kind): Long = burstLock.locked { revisions[kind.ordinal] }

    fun settled(gen: Int, confirmed: LongArray): Boolean = burstLock.locked {
        registryBursts.keys.none { it.second == gen } && revisions.contentEquals(confirmed)
    }

    /** True while any registry update burst is waiting out its debounce on connection [gen]. */
    fun hasPending(gen: Int): Boolean = burstLock.locked { registryBursts.keys.any { it.second == gen } }

    /** Guards [registryBursts]: a leaf, taken alone or inside `registryLock`, with nothing taken or called inside it. */
    private val burstLock = OrderedLock(OrderedLock.LEAF, "burstLock", leaf = true)

    /**
     * A registry changed: read it again once its burst of events is over (an integration reload sends dozens), a
     * trailing debounce: each event waits [REGISTRY_DEBOUNCE_MS] again, and the read comes [REGISTRY_DEBOUNCE_MS] after
     * the last one. A stream that never pauses is still read every [REGISTRY_DEBOUNCE_MAX_MS] from its first event.
     * The transport's timer can't cancel, so each event's timer checks whether it's still the last ([settleRegistry]).
     */
    fun refetch(kind: HassRegistries.Kind, gen: Int) {
        onEvent()
        val due = kind to gen
        val (burst, event) = burstLock.locked {
            val b = registryBursts.getOrPut(due) { RegistryBurst() }
            b to ++b.events
        }
        val scheduled = transport.schedule(REGISTRY_DEBOUNCE_MS) { settleRegistry(due, burst) { it.events == event } } &&
            // The burst's first event also sets its cap.
            (event > 1 || transport.schedule(REGISTRY_DEBOUNCE_MAX_MS) { settleRegistry(due, burst) { true } })
        // Not scheduled: the client is closed, and nothing will read it.
        if (!scheduled) burstLock.locked { if (registryBursts[due] === burst) dropBurst(due) }
    }

    /** [burst] is over when [over] says so and it's still the one waiting: its registry is read once, for it. */
    private fun settleRegistry(due: Pair<HassRegistries.Kind, Int>, burst: RegistryBurst, over: (RegistryBurst) -> Boolean) {
        burstLock.locked {
            if (registryBursts[due] !== burst || !over(burst)) return
            if (due.second == transport.generation) revisions[due.first.ordinal]++
            dropBurst(due)
        }
        val (kind, gen) = due
        read(kind, gen)
    }

    /** Under [burstLock]. */
    private fun dropBurst(due: Pair<HassRegistries.Kind, Int>) {
        registryBursts.remove(due)
    }
}

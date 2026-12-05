/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import java.util.concurrent.CopyOnWriteArrayList
import kotlin.contracts.ExperimentalContracts
import kotlin.contracts.InvocationKind
import kotlin.contracts.contract

/**
 * A monitor with its place in the data layer's lock order, which [HaBootstrapMetadata]'s KDoc has whole (and
 * [HaWsTransport]'s, for the transport's own): taken with [locked], a `synchronized` that [LockOrder] can check.
 *
 * A thread takes locks in strictly increasing [rank], and nothing inside a [leaf]. Two locks of the same rank never
 * nest. Taking a lock the thread already holds is a re-entry, which Java's monitors allow, and orders nothing.
 */
internal class OrderedLock(val rank: Int, val name: String, val leaf: Boolean = false) {
    /** `Object.wait` on this monitor, which the caller holds ([locked]). */
    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    fun await(ms: Long) = (this as java.lang.Object).wait(ms)

    /** `Object.notifyAll` on this monitor, which the caller holds ([locked]). */
    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    fun wakeAll() = (this as java.lang.Object).notifyAll()

    override fun toString() = "$name (rank $rank${if (leaf) ", a leaf" else ""})"

    companion object {
        /**
         * The client's locks: `pathLock`, `accessLock` (a leaf), `registryLock`, `storeWriteLock` ([HaBootstrapMetadata]),
         * `entitySubLock` ([HaEntitySync]) and a held subscription's monitor ([HaDashboardClient]). None is taken inside
         * another; each is taken before [QUEUE].
         */
        const val CLIENT = 1

        /** The transport's `queueLock`: after the client's, and nothing inside it. */
        const val QUEUE = 2

        /**
         * The leaves under them: the transport's `sendLock`, `backoffLock` and `timerLock`, a subscription's state
         * monitor, and what the client's locks write to ([EntityStore], [HaDisplay], [HaLocale]).
         */
        const val LEAF = 3
    }
}

/**
 * `synchronized(lock)`, checked by [LockOrder] when it is on: one field read when it's off, as in the app. Runs [block]
 * exactly once, as `synchronized` does, so a `val` may be set inside it.
 */
@OptIn(ExperimentalContracts::class)
internal inline fun <T> OrderedLock.locked(block: () -> T): T {
    contract { callsInPlace(block, InvocationKind.EXACTLY_ONCE) }
    if (!LockOrder.checking) return synchronized(this, block)
    LockOrder.enter(this)
    try {
        return synchronized(this, block)
    } finally {
        LockOrder.exit(this)
    }
}

/**
 * Checks [OrderedLock]s as they are taken, per thread, when [checking] is on (tests: HaDashboardClientTest,
 * HaDashboardClientLockTest, DashboardSubscriptionTest). A lock taken out of order throws on that thread, before it
 * waits for the lock (so a would-be deadlock fails rather than hangs), and is kept in [violations], which a test reads
 * after: the socket's threads catch what their callbacks throw.
 */
internal object LockOrder {
    /** Whether [locked] checks. Set by tests before the threads they check start; off in the app. */
    @JvmField var checking = false

    /** Every out-of-order acquisition and lock held into a callback seen since [reset]. */
    val violations = CopyOnWriteArrayList<String>()

    private val held = ThreadLocal.withInitial { ArrayList<OrderedLock>() }

    fun reset() = violations.clear()

    fun enter(lock: OrderedLock) {
        val stack = held.get()
        if (stack.none { it === lock }) {
            val blocking = stack.firstOrNull { it.leaf || it.rank >= lock.rank }
            if (blocking != null) {
                fail("$lock taken while holding $blocking (held: ${stack.distinct().joinToString(" → ") { it.name }})")
            }
        }
        stack += lock
    }

    fun exit(lock: OrderedLock) {
        val stack = held.get()
        val i = stack.indexOfLast { it === lock }
        if (i >= 0) stack.removeAt(i)
    }

    /** Fails when this thread holds any of [locks] as a callback ([where]) is about to run. Checked only when [checking]. */
    fun assertNotHeld(where: String, locks: List<OrderedLock>) {
        if (!checking) return
        val stack = held.get()
        val inside = locks.filter { l -> stack.any { it === l } }
        if (inside.isNotEmpty()) fail("$where runs a callback while holding ${inside.joinToString { it.name }}")
    }

    private fun fail(message: String) {
        val full = "$message, on ${Thread.currentThread().name}"
        violations += full
        throw IllegalStateException("Lock order: $full")
    }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * The display requests still out on the current connection ([count], the client's `displayPending`), each counted and
 * settled for the connection it was sent on. A request's answer can run on another thread than the one that ends its
 * connection (a failed send answers on the writer thread), so a callback that found its connection current could
 * decrement after the end of the connection had reset the count, leaving it at -1 (and, landing after the next
 * connection's reset, one short for that connection's reads, whose last answer then never re-rendered the cards). Here
 * the generation check and the change are one step under [lock], and [reset] takes the same lock: a request of an ended
 * connection changes nothing, since the generation is bumped before the reset. The same holds for [requested], the
 * domains and platforms marked asked: a stale batch that marked them on the next connection's set would leave that
 * connection never asking for them.
 */
internal class DisplayCount(val count: AtomicInteger, private val generation: () -> Int) {
    /** A leaf: nothing is taken inside it, so any of the client's locks may be held around it. */
    private val lock = OrderedLock(OrderedLock.LEAF, "displayLock", leaf = true)

    /**
     * Domains (`d:`) and platforms (`p:`) whose display data was asked for on this connection. A set over a
     * ConcurrentHashMap through Collections: the map's own key-set view is API 24, the Mirror runs 23.
     */
    val requested: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    /** Of [keys], those not asked for yet on connection [gen], marked asked now: none once that connection has ended. */
    fun reserve(gen: Int, keys: List<String>): List<String> =
        lock.locked { if (gen == generation()) keys.filter { requested.add(it) } else emptyList() }

    /** Takes back [key]'s mark ([reserve]) on connection [gen]: the next request may ask for it again. */
    fun release(gen: Int, key: String) = lock.locked { if (gen == generation()) requested.remove(key) }

    /** Counts one display request of connection [gen]: false, counting nothing, once that connection has ended. */
    fun count(gen: Int): Boolean = lock.locked { if (gen == generation()) { count.incrementAndGet(); true } else false }

    /** Whether the request of connection [gen] being answered is the last one out: its settle re-renders everything. */
    fun isLast(gen: Int): Boolean = lock.locked { gen == generation() && count.get() == 1 }

    /** One display request of connection [gen] settled: true when it was the last one out. Nothing once [gen] has ended. */
    fun settle(gen: Int): Boolean = lock.locked { gen == generation() && count.decrementAndGet() == 0 }

    /** A connection ended, or a new one starts: nothing is out, and nothing is asked for yet. */
    fun reset() = lock.locked {
        count.set(0)
        requested.clear()
    }
}

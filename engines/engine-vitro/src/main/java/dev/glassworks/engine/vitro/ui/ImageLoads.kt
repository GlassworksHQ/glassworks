/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import java.util.concurrent.ConcurrentHashMap

/**
 * The picture loads [VitroCardContext.pendingImageLoads] counts, each by its source and start while it's counted: what a
 * test that gave up waiting for them was waiting for (#2199). [start] and [end] count a load in and out with it.
 *
 * On the load's path, only a put and a remove: the name is made only by [describe]. Each load is its own entry, so
 * the same URL loading twice at once is two.
 */
internal object ImageLoads {
    /** One counted load: [kind] and [source] as its caller had them, read only by [describe]. */
    class Load internal constructor(internal val kind: String, internal val source: String) {
        internal val startedNanos = System.nanoTime()
        internal val startedMillis = System.currentTimeMillis()
    }

    private val loads: MutableSet<Load> = ConcurrentHashMap.newKeySet()

    /** Counts a load in, as [kind] ("image", "svg", …) from [source] (its URL or `data:` URI); [end] counts it out. */
    fun start(kind: String, source: String): Load {
        val load = Load(kind, source)
        loads.add(load)
        VitroCardContext.pendingImageLoads.incrementAndGet()
        return load
    }

    /** Counts [load] out: its picture has reached its caller, or never will. */
    fun end(load: Load) {
        loads.remove(load)
        VitroCardContext.pendingImageLoads.decrementAndGet()
    }

    /** How many loads are counted in by name now. */
    val size: Int get() = loads.size

    /**
     * Each load counted in now: its kind, its source as [name] gives it, when it started and how long ago, oldest
     * first. A count with no load behind it (a test counting one in itself) is said as a number.
     */
    fun describe(): String {
        val now = System.nanoTime()
        val named = loads.sortedBy { it.startedNanos }.map { load ->
            "${load.kind} ${name(load.source)} started at ${clock(load.startedMillis)}, ${(now - load.startedNanos) / 1_000_000} ms ago"
        }
        val unnamed = VitroCardContext.pendingImageLoads.get() - named.size
        val parts = if (named.isEmpty()) listOf("none named") else named
        return parts.joinToString(" | ") + if (unnamed > 0) "; $unnamed counted without a name" else ""
    }

    /**
     * [source] as a log can show it: a URL without its user, query or fragment (HA's `token` and `authSig` ride in the
     * query), a `data:` URI as its media type and length only.
     */
    internal fun name(source: String): String {
        val s = source.trim()
        if (s.regionMatches(0, "data:", 0, 5, ignoreCase = true)) {
            val type = s.substring(5).substringBefore(',').substringBefore(';').trim().take(64)
            return "data:${type.ifEmpty { "?" }}, ${s.length} chars"
        }
        val bare = s.substringBefore('#').substringBefore('?')
        return USER_INFO.replace(bare, "$1")
    }

    /** A URL's `user:password@` before its host. */
    private val USER_INFO = Regex("^([A-Za-z][A-Za-z0-9+.-]*://)[^/@]*@")

    private fun clock(millis: Long): String =
        java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date(millis))
}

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

    internal var onStartForTests: (() -> Unit)? = null

    /** Counts a load in, as [kind] ("image", "svg", …) from [source] (its URL or `data:` URI); [end] counts it out. */
    fun start(kind: String, source: String): Load {
        onStartForTests?.invoke()
        val load = Load(kind, source)
        loads.add(load)
        VitroCardContext.pendingImageLoads.incrementAndGet()
        return load
    }

    /** Counts [load] out: its picture has reached its caller, or never will. A second end of the same load counts nothing. */
    fun end(load: Load) {
        if (loads.remove(load)) VitroCardContext.pendingImageLoads.decrementAndGet()
    }

    /** How many loads are counted in by name now. */
    val size: Int get() = loads.size

    /**
     * How many loads counted in now started at or after [nanos] ([System.nanoTime]): a test's own loads by identity, so
     * one an earlier test left in flight can't stand in for them when it lands (#2199). Test harness only.
     */
    fun startedSince(nanos: Long): Int = loads.count { it.startedNanos >= nanos }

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
     * query) and with [PATH_TOKEN]'s segment as `<token>`, a `data:` URI as its media type and length only (`?` for a
     * type with no comma after it, which could be its payload).
     */
    internal fun name(source: String): String {
        val s = source.trim()
        if (s.regionMatches(0, "data:", 0, 5, ignoreCase = true)) {
            val comma = s.indexOf(',')
            val type = if (comma < 0) "" else s.substring(5, comma).substringBefore(';').trim().take(64)
            return "data:${type.ifEmpty { "?" }}, ${s.length} chars"
        }
        val bare = USER_INFO.replace(s.substringBefore('#').substringBefore('?'), "$1")
        return PATH_TOKEN.replace(bare, "$1<token>")
    }

    /** A URL's `user:password@` before its host. */
    private val USER_INFO = Regex("^([A-Za-z][A-Za-z0-9+.-]*://)[^/@]*@")

    /**
     * HA's routes with a credential in the path rather than the query (frontend 20261125.1): an add-on's ingress
     * session (`/api/hassio_ingress/<token>/…`) and a webhook's id (`/api/webhook/<id>`). Its camera, image, media
     * player and brand proxies carry their `token`, and `/api/image/serve` its `authSig`, in the query.
     */
    private val PATH_TOKEN = Regex("(/api/(?:hassio_ingress|webhook)/)[^/]+")

    private fun clock(millis: Long): String =
        java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date(millis))
}

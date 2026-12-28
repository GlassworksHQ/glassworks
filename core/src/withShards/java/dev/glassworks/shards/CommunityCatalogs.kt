/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.content.SharedPreferences
import dev.glassworks.esphome.EspHomeLog
import org.json.JSONArray
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Custom community shard catalogs alongside the default hosted index (#941): static HTTPS JSON documents in the
 * format-1 `{format, shards}` schema ([ShardIndex]).
 *
 * Custom catalogs can only list community shards (`allowOfficial = false`) and never official shards, entries using
 * Glassworks' own signing keys, or entries reusing reserved official shard IDs. Parsed entries are memoized in memory
 * so Manage never re-parses JSON twice per page view, and all logs strip query strings so access tokens don't leak.
 */
class CommunityCatalogs(
    private val links: ShardLinks,
    openPrefs: () -> SharedPreferences,
    private val background: (() -> Unit) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    private val reservedOfficialIds: () -> Set<String> = { OfficialCatalog.shipped.entries.mapTo(HashSet()) { it.id } },
    private val officialKey: (String) -> Boolean = { fp -> OfficialShards.keys.any { it.fingerprint == fp } },
) {
    /** One configured custom catalog URL and its cached state. */
    class Source(
        val id: String,
        val url: String,
        val count: Int,
        val failed: Boolean,
    )

    /** One community shard ready to display on Manage, with the custom catalog URL it came from (null = default). */
    class Listed(
        val entry: ShardIndex.Community,
        val catalogUrl: String?,
    )

    /** Outcome of adding a custom catalog URL. */
    sealed interface AddResult {
        data object Added : AddResult
        class Refused(val kind: Kind) : AddResult
        enum class Kind { HTTPS, DUPLICATE, LIMIT, BUSY, FETCH, INVALID }
    }

    private val prefs by lazy(openPrefs)
    private val running = AtomicBoolean(false)
    private val pendingForce = AtomicBoolean(false)
    private val adding = AtomicBoolean(false)
    private val generation = AtomicLong(0L)
    private val lock = Any()
    private val parsedCache = ConcurrentHashMap<String, List<ShardIndex.Community>>()

    /** Configured custom catalog URLs in insertion order. */
    fun urls(): List<String> = synchronized(lock) {
        val raw = prefs.getString(KEY_URLS, null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { u -> ShardLinks.checked(u) != null } }
    }

    /** Status summary for each configured custom catalog (uses memoized entries without re-parsing). */
    fun sources(): List<Source> = urls().map { url ->
        val k = keyFor(url)
        Source(
            id = k,
            url = url,
            count = cachedEntries(url).size,
            failed = prefs.getBoolean("$k.$FAILED", false),
        )
    }

    /**
     * Validates, fetches, parses, and saves a new custom HTTPS catalog URL. Guarded one-at-a-time so concurrent
     * submissions cannot tie up Manage's worker threads.
     */
    @Suppress("TooGenericExceptionCaught")
    fun add(rawUrl: String): AddResult {
        val url = ShardLinks.checked(rawUrl) ?: return AddResult.Refused(AddResult.Kind.HTTPS)
        if (url.equals(HostedCatalog.DEFAULT_URL, ignoreCase = true)) return AddResult.Refused(AddResult.Kind.DUPLICATE)
        synchronized(lock) {
            val current = urls()
            if (current.any { it.equals(url, ignoreCase = true) }) return AddResult.Refused(AddResult.Kind.DUPLICATE)
            if (current.size >= MAX_SOURCES) return AddResult.Refused(AddResult.Kind.LIMIT)
        }
        if (!adding.compareAndSet(false, true)) return AddResult.Refused(AddResult.Kind.BUSY)
        val gen = generation.get()
        try {
            val fetched = try {
                links.fetch(url, null, null).use { f ->
                    val body = f.body ?: throw IOException("empty response")
                    val bytes = HostedCatalog.readBounded(body, MAX_CUSTOM_BYTES)
                        ?: throw IOException("catalog exceeds $MAX_CUSTOM_BYTES bytes")
                    Triple(bytes.toString(Charsets.UTF_8), f.etag, f.lastModified)
                }
            } catch (e: IOException) {
                EspHomeLog.w("Custom shard catalog ${hostOf(url)} fetch failed: ${e.javaClass.simpleName}")
                return AddResult.Refused(AddResult.Kind.FETCH)
            } catch (e: RuntimeException) {
                EspHomeLog.w("Custom shard catalog ${hostOf(url)} fetch failed: ${e.javaClass.simpleName}")
                return AddResult.Refused(AddResult.Kind.FETCH)
            }
            val parsed = try {
                ShardIndex.parse(
                    fetched.first,
                    allowOfficial = false,
                    allowCommunity = true,
                    reservedOfficialIds = reservedOfficialIds(),
                    officialKey = officialKey,
                ).community
            } catch (e: ShardIndex.Refused) {
                EspHomeLog.w("Custom shard catalog ${hostOf(url)} refused: ${e.message}")
                return AddResult.Refused(AddResult.Kind.INVALID)
            }
            synchronized(lock) {
                if (generation.get() != gen) return AddResult.Refused(AddResult.Kind.FETCH)
                val current = urls()
                if (current.any { it.equals(url, ignoreCase = true) }) return AddResult.Refused(AddResult.Kind.DUPLICATE)
                if (current.size >= MAX_SOURCES) return AddResult.Refused(AddResult.Kind.LIMIT)
                val next = JSONArray(current + url).toString()
                val k = keyFor(url)
                val ts = now()
                val e = prefs.edit()
                    .putString(KEY_URLS, next)
                    .putString("$k.$JSON", fetched.first)
                    .putLong("$k.$CHECKED", ts)
                    .putBoolean("$k.$FAILED", false)
                fetched.second?.let { e.putString("$k.$ETAG", it) } ?: e.remove("$k.$ETAG")
                fetched.third?.let { e.putString("$k.$MODIFIED", it) } ?: e.remove("$k.$MODIFIED")
                e.apply()
                parsedCache[k] = parsed
            }
            return AddResult.Added
        } finally {
            adding.set(false)
        }
    }

    /** Removes a custom catalog by URL (case-insensitive) or opaque [Source.id], returning the host if removed. */
    fun removeByIdOrUrl(idOrUrl: String): String? = synchronized(lock) {
        val current = urls()
        val match = current.firstOrNull { keyFor(it) == idOrUrl || it.equals(idOrUrl, ignoreCase = true) } ?: return null
        generation.incrementAndGet()
        val remaining = current.filterNot { it.equals(match, ignoreCase = true) }
        val k = keyFor(match)
        parsedCache.remove(k)
        prefs.edit()
            .putString(KEY_URLS, JSONArray(remaining).toString())
            .remove("$k.$JSON")
            .remove("$k.$ETAG")
            .remove("$k.$MODIFIED")
            .remove("$k.$CHECKED")
            .remove("$k.$FAILED")
            .apply()
        hostOf(match)
    }

    /** Removes a custom catalog URL and its cached data (matching case-insensitively, as [add] does). */
    fun remove(url: String): Boolean = removeByIdOrUrl(url) != null

    /** Clears all custom catalogs and in-memory cache (for factory reset). */
    fun clear(): Boolean = synchronized(lock) {
        generation.incrementAndGet()
        parsedCache.clear()
        prefs.edit().clear().commit()
    }

    /** Refreshes all configured custom catalogs in the background, respecting intervals unless [force]. */
    @Suppress("TooGenericExceptionCaught")
    fun refresh(force: Boolean = false) {
        val due = dueUrls(force)
        if (due.isEmpty()) return
        if (!running.compareAndSet(false, true)) {
            if (force) pendingForce.set(true)
            return
        }
        try {
            background {
                try {
                    var passForce = force
                    do {
                        pendingForce.set(false)
                        val gen = generation.get()
                        for (url in dueUrls(passForce)) {
                            if (generation.get() != gen) break
                            refreshOne(url, gen)
                        }
                        passForce = true
                    } while (pendingForce.compareAndSet(true, false))
                } finally {
                    running.set(false)
                    if (pendingForce.compareAndSet(true, false)) refresh(force = true)
                }
            }
        } catch (t: Throwable) {
            running.set(false)
            pendingForce.set(false)
            EspHomeLog.w("Custom shard catalogs refresh didn't start: $t")
        }
    }

    private fun dueUrls(force: Boolean): List<String> = urls().filter { url ->
        if (force) return@filter true
        val k = keyFor(url)
        val last = prefs.getLong("$k.$CHECKED", 0L)
        val wait = if (prefs.getBoolean("$k.$FAILED", false)) RETRY_MS else INTERVAL_MS
        val elapsed = now() - last
        last <= 0L || elapsed < 0L || elapsed >= wait
    }

    /**
     * Merges [defaultCommunity] (from `glassworks.dev`) with all cached custom catalog entries, dropping any entry
     * whose ID collides with [reservedOfficialIds] or [extraOfficialIds], deduplicating by shard id (default catalog
     * takes precedence; avoids `Map.putIfAbsent` for API 23 compatibility), and sorting by name.
     */
    fun entries(
        defaultCommunity: List<ShardIndex.Community>,
        extraOfficialIds: Set<String> = emptySet(),
    ): List<Listed> {
        val reserved = reservedOfficialIds() + extraOfficialIds
        val byId = LinkedHashMap<String, Listed>()
        for (c in defaultCommunity) {
            if (c.id !in reserved && c.id !in byId) {
                byId[c.id] = Listed(c, catalogUrl = null)
            }
        }
        for (url in urls()) {
            for (c in cachedEntries(url)) {
                if (c.id !in reserved && c.id !in byId) {
                    byId[c.id] = Listed(c, catalogUrl = url)
                }
            }
        }
        return byId.values.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.entry.name })
    }

    @Suppress("TooGenericExceptionCaught")
    private fun refreshOne(url: String, gen: Long) {
        val k = keyFor(url)
        val etag = prefs.getString("$k.$ETAG", null)
        val modified = prefs.getString("$k.$MODIFIED", null)
        var succeeded = false
        try {
            links.fetch(url, etag, modified).use { f ->
                val body = f.body
                if (body == null) {
                    succeeded = true
                    synchronized(lock) {
                        if (generation.get() == gen && isConfigured(url)) {
                            prefs.edit().putLong("$k.$CHECKED", now()).putBoolean("$k.$FAILED", false).apply()
                        }
                    }
                    return
                }
                val bytes = HostedCatalog.readBounded(body, MAX_CUSTOM_BYTES)
                    ?: throw IOException("catalog exceeds $MAX_CUSTOM_BYTES bytes")
                val text = bytes.toString(Charsets.UTF_8)
                val parsed = ShardIndex.parse(
                    text,
                    allowOfficial = false,
                    allowCommunity = true,
                    reservedOfficialIds = reservedOfficialIds(),
                    officialKey = officialKey,
                ).community
                succeeded = true
                synchronized(lock) {
                    if (generation.get() != gen || !isConfigured(url)) return
                    val e = prefs.edit()
                        .putString("$k.$JSON", text)
                        .putLong("$k.$CHECKED", now())
                        .putBoolean("$k.$FAILED", false)
                    f.etag?.let { e.putString("$k.$ETAG", it) } ?: e.remove("$k.$ETAG")
                    f.lastModified?.let { e.putString("$k.$MODIFIED", it) } ?: e.remove("$k.$MODIFIED")
                    e.apply()
                    parsedCache[k] = parsed
                }
            }
        } catch (e: ShardIndex.Refused) {
            EspHomeLog.w("Custom shard catalog ${hostOf(url)} refused: ${e.message}")
        } catch (e: IOException) {
            EspHomeLog.w("Custom shard catalog ${hostOf(url)} refresh failed: ${e.javaClass.simpleName}")
        } catch (e: RuntimeException) {
            EspHomeLog.w("Custom shard catalog ${hostOf(url)} refresh failed: ${e.javaClass.simpleName}")
        } finally {
            if (!succeeded) {
                synchronized(lock) {
                    if (generation.get() == gen && isConfigured(url)) {
                        prefs.edit().putLong("$k.$CHECKED", now()).putBoolean("$k.$FAILED", true).apply()
                    }
                }
            }
        }
    }

    private fun isConfigured(url: String): Boolean = urls().any { it.equals(url, ignoreCase = true) }

    private fun cachedEntries(url: String): List<ShardIndex.Community> {
        val k = keyFor(url)
        parsedCache[k]?.let { return it }
        val text = prefs.getString("$k.$JSON", null) ?: return emptyList()
        val parsed = try {
            ShardIndex.parse(
                text,
                allowOfficial = false,
                allowCommunity = true,
                reservedOfficialIds = reservedOfficialIds(),
                officialKey = officialKey,
            ).community
        } catch (e: ShardIndex.Refused) {
            EspHomeLog.w("Cached custom shard catalog ${hostOf(url)} left out: ${e.message}")
            emptyList()
        }
        synchronized(lock) {
            if (isConfigured(url)) parsedCache[k] = parsed
        }
        return parsed
    }

    companion object {
        const val PREFS = "glassworks_shard_catalogs"
        const val MAX_SOURCES = 5
        const val MAX_CUSTOM_BYTES = 128 * 1024
        const val INTERVAL_MS = HostedCatalog.INTERVAL_MS
        const val RETRY_MS = HostedCatalog.RETRY_MS

        private const val KEY_URLS = "urls"
        private const val JSON = "json"
        private const val ETAG = "etag"
        private const val MODIFIED = "modified"
        private const val CHECKED = "checked"
        private const val FAILED = "failed"

        internal fun keyFor(url: String): String =
            MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
                .take(12).joinToString("") { "%02x".format(it) }

        /** Strips query strings and fragments so tokens in private catalog URLs are never logged or leaked. */
        fun redactUrl(url: String): String = runCatching {
            val u = URI(url)
            val port = if (u.port > 0) ":${u.port}" else ""
            val path = u.rawPath.orEmpty()
            "${u.scheme}://${u.host}$port$path"
        }.getOrElse { url.substringBefore('?').substringBefore('#') }

        /** Hostname only, for non-administrator views and compact badges. */
        fun hostOf(url: String): String = runCatching { URI(url).host }.getOrNull() ?: redactUrl(url)
    }
}

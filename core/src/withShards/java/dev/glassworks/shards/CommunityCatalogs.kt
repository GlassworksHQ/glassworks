/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.content.SharedPreferences
import dev.glassworks.esphome.EspHomeLog
import org.json.JSONArray
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Custom community shard catalogs alongside the default hosted index (#941): static HTTPS JSON documents in the
 * format-1 `{format, shards}` schema ([ShardIndex]).
 *
 * Custom catalogs can only list community shards (`allowOfficial = false`) and never official shards or entries using
 * Glassworks' own signing keys. Every catalog is cached locally in [SharedPreferences] with conditional GETs so Manage
 * stays local-first and works offline.
 */
class CommunityCatalogs(
    private val links: ShardLinks,
    openPrefs: () -> SharedPreferences,
    private val background: (() -> Unit) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    private val officialKey: (String) -> Boolean = { fp -> OfficialShards.keys.any { it.fingerprint == fp } },
) {
    /** One configured custom catalog URL and its cached state. */
    class Source(
        val url: String,
        val count: Int,
        val updatedAt: Long,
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
        enum class Kind { HTTPS, DUPLICATE, LIMIT, FETCH, INVALID }
    }

    private val prefs by lazy(openPrefs)
    private val running = AtomicBoolean(false)
    private val lock = Any()

    /** Configured custom catalog URLs in insertion order. */
    fun urls(): List<String> = synchronized(lock) {
        val raw = prefs.getString(KEY_URLS, null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { u -> ShardLinks.checked(u) != null } }
    }

    /** Status summary for each configured custom catalog. */
    fun sources(): List<Source> = urls().map { url ->
        val k = keyFor(url)
        val count = parseCached(url).size
        Source(
            url = url,
            count = count,
            updatedAt = prefs.getLong("$k.$UPDATED", 0L),
            failed = prefs.getBoolean("$k.$FAILED", false),
        )
    }

    /**
     * Validates, fetches, parses, and saves a new custom HTTPS catalog URL. Runs synchronously so Manage can report
     * network or format errors immediately before saving.
     */
    fun add(rawUrl: String): AddResult {
        val url = ShardLinks.checked(rawUrl) ?: return AddResult.Refused(AddResult.Kind.HTTPS)
        if (url.equals(HostedCatalog.DEFAULT_URL, ignoreCase = true)) return AddResult.Refused(AddResult.Kind.DUPLICATE)
        synchronized(lock) {
            val current = urls()
            if (current.any { it.equals(url, ignoreCase = true) }) return AddResult.Refused(AddResult.Kind.DUPLICATE)
            if (current.size >= MAX_SOURCES) return AddResult.Refused(AddResult.Kind.LIMIT)
        }
        val fetched = try {
            links.fetch(url, null, null).use { f ->
                val body = f.body ?: throw IOException("empty response")
                val bytes = HostedCatalog.readBounded(body, HostedCatalog.MAX_INDEX_BYTES)
                    ?: throw IOException("catalog exceeds ${HostedCatalog.MAX_INDEX_BYTES} bytes")
                Triple(bytes.toString(Charsets.UTF_8), f.etag, f.lastModified)
            }
        } catch (e: IOException) {
            EspHomeLog.w("Custom shard catalog $url fetch failed: ${e.message}")
            return AddResult.Refused(AddResult.Kind.FETCH)
        }
        try {
            ShardIndex.parse(fetched.first, allowOfficial = false, allowCommunity = true, officialKey = officialKey)
        } catch (e: ShardIndex.Refused) {
            EspHomeLog.w("Custom shard catalog $url refused: ${e.message}")
            return AddResult.Refused(AddResult.Kind.INVALID)
        }
        synchronized(lock) {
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
                .putLong("$k.$UPDATED", ts)
                .putBoolean("$k.$FAILED", false)
            fetched.second?.let { e.putString("$k.$ETAG", it) } ?: e.remove("$k.$ETAG")
            fetched.third?.let { e.putString("$k.$MODIFIED", it) } ?: e.remove("$k.$MODIFIED")
            e.apply()
        }
        return AddResult.Added
    }

    /** Removes a custom catalog URL and its cached data. */
    fun remove(url: String): Boolean = synchronized(lock) {
        val current = urls()
        val remaining = current.filterNot { it == url }
        if (remaining.size == current.size) return false
        val k = keyFor(url)
        prefs.edit()
            .putString(KEY_URLS, JSONArray(remaining).toString())
            .remove("$k.$JSON")
            .remove("$k.$ETAG")
            .remove("$k.$MODIFIED")
            .remove("$k.$CHECKED")
            .remove("$k.$UPDATED")
            .remove("$k.$FAILED")
            .apply()
        true
    }

    /** Refreshes all configured custom catalogs in the background, respecting [INTERVAL_MS] unless [force]. */
    @Suppress("TooGenericExceptionCaught")
    fun refresh(force: Boolean = false) {
        val due = urls().filter { url ->
            force || now() - prefs.getLong("${keyFor(url)}.$CHECKED", 0L) >= INTERVAL_MS
        }
        if (due.isEmpty() || !running.compareAndSet(false, true)) return
        try {
            background {
                try {
                    for (url in due) refreshOne(url)
                } finally {
                    running.set(false)
                }
            }
        } catch (e: RuntimeException) {
            running.set(false)
            EspHomeLog.w("Custom shard catalogs refresh didn't start: $e")
        }
    }

    /**
     * Merges [defaultCommunity] (from `glassworks.dev`) with all cached custom catalog entries, deduplicating by shard
     * id (default catalog takes precedence) and sorting by name.
     */
    fun entries(defaultCommunity: List<ShardIndex.Community>): List<Listed> {
        val byId = LinkedHashMap<String, Listed>()
        for (c in defaultCommunity) {
            byId.putIfAbsent(c.id, Listed(c, catalogUrl = null))
        }
        for (url in urls()) {
            for (c in parseCached(url)) {
                byId.putIfAbsent(c.id, Listed(c, catalogUrl = url))
            }
        }
        return byId.values.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.entry.name })
    }

    @Suppress("TooGenericExceptionCaught")
    private fun refreshOne(url: String) {
        val k = keyFor(url)
        prefs.edit().putLong("$k.$CHECKED", now()).apply()
        val etag = prefs.getString("$k.$ETAG", null)
        val modified = prefs.getString("$k.$MODIFIED", null)
        try {
            links.fetch(url, etag, modified).use { f ->
                val body = f.body
                if (body == null) {
                    prefs.edit().putBoolean("$k.$FAILED", false).apply()
                    return
                }
                val bytes = HostedCatalog.readBounded(body, HostedCatalog.MAX_INDEX_BYTES)
                    ?: throw IOException("catalog exceeds ${HostedCatalog.MAX_INDEX_BYTES} bytes")
                val text = bytes.toString(Charsets.UTF_8)
                ShardIndex.parse(text, allowOfficial = false, allowCommunity = true, officialKey = officialKey)
                val e = prefs.edit()
                    .putString("$k.$JSON", text)
                    .putLong("$k.$UPDATED", now())
                    .putBoolean("$k.$FAILED", false)
                f.etag?.let { e.putString("$k.$ETAG", it) } ?: e.remove("$k.$ETAG")
                f.lastModified?.let { e.putString("$k.$MODIFIED", it) } ?: e.remove("$k.$MODIFIED")
                e.apply()
            }
        } catch (e: ShardIndex.Refused) {
            EspHomeLog.w("Custom shard catalog $url refused: ${e.message}")
            prefs.edit().putBoolean("$k.$FAILED", true).apply()
        } catch (e: IOException) {
            EspHomeLog.w("Custom shard catalog $url refresh failed: ${e.message}")
            prefs.edit().putBoolean("$k.$FAILED", true).apply()
        } catch (e: RuntimeException) {
            EspHomeLog.w("Custom shard catalog $url refresh failed: $e")
            prefs.edit().putBoolean("$k.$FAILED", true).apply()
        }
    }

    private fun parseCached(url: String): List<ShardIndex.Community> {
        val text = prefs.getString("${keyFor(url)}.$JSON", null) ?: return emptyList()
        return try {
            ShardIndex.parse(text, allowOfficial = false, allowCommunity = true, officialKey = officialKey).community
        } catch (e: ShardIndex.Refused) {
            EspHomeLog.w("Cached custom shard catalog $url left out: ${e.message}")
            emptyList()
        }
    }

    companion object {
        const val PREFS = "glassworks_shard_catalogs"
        const val MAX_SOURCES = 5
        const val INTERVAL_MS = HostedCatalog.INTERVAL_MS

        private const val KEY_URLS = "urls"
        private const val JSON = "json"
        private const val ETAG = "etag"
        private const val MODIFIED = "modified"
        private const val CHECKED = "checked"
        private const val UPDATED = "updated"
        private const val FAILED = "failed"

        internal fun keyFor(url: String): String =
            MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
                .take(12).joinToString("") { "%02x".format(it) }
    }
}

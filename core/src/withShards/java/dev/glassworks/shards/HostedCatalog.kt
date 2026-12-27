/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.content.SharedPreferences
import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.settings.ShardCatalogRows
import dev.glassworks.shard.format.ShardManifest
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Fetches and caches the hosted shard catalog (`https://www.glassworks.dev/shards/index.json`, #941) so panels can
 * discover new official shards, newer official releases, and their card artwork without waiting for an app update,
 * while staying local-first and offline-safe.
 *
 * - **Local-first & zero boot cost:** never touches prefs or the network at boot. Refreshes lazily on [refresh],
 *   at most once per [INTERVAL_MS] unless forced, using `ETag` / `If-Modified-Since` conditional GETs.
 * - **Fail-closed:** a response is parsed and verified with [ShardIndex.parse] before replacing the cached JSON.
 *   Offline or invalid responses leave the last good cache intact, and [official] always falls back to
 *   [OfficialCatalog.shipped] and never downgrades below it.
 * - **Trust stays in the signature:** [CatalogInstaller] still verifies every official `.gwp` against the hardcoded
 *   [OfficialShards.keys] hybrid Ed25519 + SLH-DSA signature, SHA-256, size, id, version, and uses.
 */
class HostedCatalog(
    private val links: ShardLinks,
    openPrefs: () -> SharedPreferences,
    private val artDir: File,
    private val background: (() -> Unit) -> Unit,
    private val url: String = DEFAULT_URL,
    private val now: () -> Long = System::currentTimeMillis,
    private val officialKey: (String) -> Boolean = { fp -> OfficialShards.keys.any { it.fingerprint == fp } },
    private val packageUrl: (String, String, String) -> Boolean = { id, version, u -> u == OfficialCatalog.url(id, version) },
    private val artworkUrl: (String, String) -> Boolean = { id, u -> u == artworkUrl(id) },
    private val bundledArtwork: (String) -> InputStream? = ShardCatalogRows::bundledArtwork,
) {
    private val prefs by lazy(openPrefs)
    private val running = AtomicBoolean(false)
    @Volatile private var memo: ShardIndex? = null

    /** Triggers a background refresh if [INTERVAL_MS] has elapsed since the last attempt (or always when [force]). */
    @Suppress("TooGenericExceptionCaught")
    fun refresh(force: Boolean = false) {
        if (!force && now() - prefs.getLong(KEY_CHECKED, 0L) < INTERVAL_MS) return
        if (!running.compareAndSet(false, true)) return
        try {
            background {
                try {
                    fetchNow()
                } finally {
                    running.set(false)
                }
            }
        } catch (e: RuntimeException) {
            running.set(false)
            EspHomeLog.w("The hosted shard catalog refresh didn't start: $e")
        }
    }

    /** The last validated hosted index, or an empty index when none is cached yet. */
    fun cached(): ShardIndex {
        memo?.let { return it }
        val text = prefs.getString(KEY_JSON, null) ?: return EMPTY
        val parsed = try {
            ShardIndex.parse(text, officialKey = officialKey, packageUrl = packageUrl, artworkUrl = artworkUrl)
        } catch (e: ShardIndex.Refused) {
            EspHomeLog.w("Cached hosted shard catalog left out: ${e.message}")
            EMPTY
        }
        memo = parsed
        return parsed
    }

    /**
     * [shipped] merged with the cached hosted official shards:
     * - keeps every shipped shard (never loses entries offline and never downgrades below [shipped]);
     * - upgrades a shipped entry when the hosted index has a newer version or a released `.gwp` for a preview entry;
     * - appends newly published official shards that arrived after this app build.
     */
    fun official(shipped: OfficialCatalog): OfficialCatalog {
        val hosted = cached().official.associateBy { it.entry.id }
        if (hosted.isEmpty()) return shipped
        val merged = ArrayList<OfficialCatalog.Entry>(shipped.entries.size + hosted.size)
        val seen = HashSet<String>()
        for (s in shipped.entries) {
            seen += s.id
            val h = hosted[s.id]?.entry
            merged += if (h != null && isBetter(h, s)) h else s
        }
        for (o in cached().official) {
            if (seen.add(o.entry.id)) merged += o.entry
        }
        return OfficialCatalog(merged)
    }

    /** Community shards from the cached hosted index. */
    fun community(): List<ShardIndex.Community> = cached().community

    /** Card artwork for shard [id]: bundled classpath asset first, then validated cached WebP from the hosted catalog. */
    fun artwork(id: String): InputStream? {
        bundledArtwork(id)?.let { return it }
        if (!ID.matches(id)) return null
        val file = File(artDir, "$id.webp")
        return if (file.isFile) runCatching { FileInputStream(file) }.getOrNull() else null
    }

    /** When the catalog was last successfully updated (ms since epoch), or 0 if never fetched. */
    fun updatedAt(): Long = prefs.getLong(KEY_UPDATED, 0L)

    @Suppress("TooGenericExceptionCaught")
    private fun fetchNow() {
        prefs.edit().putLong(KEY_CHECKED, now()).apply()
        val etag = prefs.getString(KEY_ETAG, null)
        val modified = prefs.getString(KEY_MODIFIED, null)
        try {
            val index = links.fetch(url, etag, modified).use { f ->
                val body = f.body
                if (body == null) {
                    cached()
                } else {
                    val bytes = readBounded(body, MAX_INDEX_BYTES)
                        ?: throw IOException("hosted shard catalog exceeds $MAX_INDEX_BYTES bytes")
                    val text = bytes.toString(Charsets.UTF_8)
                    val parsed = ShardIndex.parse(text, officialKey = officialKey, packageUrl = packageUrl, artworkUrl = artworkUrl)
                    val e = prefs.edit().putString(KEY_JSON, text).putLong(KEY_UPDATED, now())
                    f.etag?.let { e.putString(KEY_ETAG, it) } ?: e.remove(KEY_ETAG)
                    f.lastModified?.let { e.putString(KEY_MODIFIED, it) } ?: e.remove(KEY_MODIFIED)
                    e.apply()
                    memo = parsed
                    parsed
                }
            }
            for (o in index.official) fetchArtwork(o)
        } catch (e: ShardIndex.Refused) {
            EspHomeLog.w("Hosted shard catalog refused: ${e.message}")
        } catch (e: IOException) {
            EspHomeLog.w("Hosted shard catalog fetch failed: ${e.message}")
        } catch (e: RuntimeException) {
            EspHomeLog.w("Hosted shard catalog fetch failed: $e")
        }
    }

    /** Downloads and caches a non-bundled official shard's WebP card artwork, validating its size and header. */
    @Suppress("TooGenericExceptionCaught")
    private fun fetchArtwork(o: ShardIndex.Official) {
        val art = o.artworkUrl ?: return
        val id = o.entry.id
        if (bundledArtwork(id)?.use { true } == true) return
        val marker = "${o.entry.version}|$art"
        val target = File(artDir, "$id.webp")
        if (target.isFile && prefs.getString("$ART_PREFIX$id", null) == marker) return
        try {
            val bytes = links.fetch(art, null, null).use { f ->
                val body = f.body ?: return
                readBounded(body, MAX_ARTWORK_BYTES)
            } ?: run {
                EspHomeLog.w("Shard $id artwork exceeds $MAX_ARTWORK_BYTES bytes")
                return
            }
            if (!isWebp(bytes)) {
                EspHomeLog.w("Shard $id artwork isn't a valid WebP")
                return
            }
            if (!artDir.isDirectory && !artDir.mkdirs()) return
            val part = File(artDir, "$id.webp.part")
            part.writeBytes(bytes)
            if (target.exists()) target.delete()
            if (part.renameTo(target)) {
                prefs.edit().putString("$ART_PREFIX$id", marker).apply()
            } else {
                part.delete()
            }
        } catch (e: IOException) {
            EspHomeLog.w("Shard $id artwork fetch failed: ${e.message}")
        } catch (e: RuntimeException) {
            EspHomeLog.w("Shard $id artwork fetch failed: $e")
        }
    }

    companion object {
        const val DEFAULT_URL = "https://www.glassworks.dev/shards/index.json"
        const val PREFS = "glassworks_shard_catalog"
        const val ART_DIR = "shard-catalog-art"
        const val INTERVAL_MS = 60 * 60 * 1000L
        const val MAX_INDEX_BYTES = 512 * 1024
        const val MAX_ARTWORK_BYTES = 256 * 1024

        private const val KEY_JSON = "json"
        private const val KEY_ETAG = "etag"
        private const val KEY_MODIFIED = "modified"
        private const val KEY_CHECKED = "checked"
        private const val KEY_UPDATED = "updated"
        private const val ART_PREFIX = "art."

        private val EMPTY = ShardIndex(emptyList(), emptyList())
        private val ID = Regex("^[a-z][a-z0-9]{1,31}$")

        fun artworkUrl(id: String): String = "https://www.glassworks.dev/shards/" + id + "/art.webp"

        internal fun isBetter(hosted: OfficialCatalog.Entry, shipped: OfficialCatalog.Entry): Boolean {
            val cmp = ShardManifest.compareVersions(hosted.version, shipped.version)
            if (cmp > 0) return true
            if (cmp == 0 && shipped.gwp == null && hosted.gwp != null) return true
            return false
        }

        internal fun readBounded(stream: InputStream, maxBytes: Int): ByteArray? {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = stream.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) return null
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }

        internal fun isWebp(bytes: ByteArray): Boolean =
            bytes.size >= 12 &&
                bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
                bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
                bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
    }
}

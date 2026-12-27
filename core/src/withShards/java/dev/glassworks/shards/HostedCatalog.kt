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
import java.util.concurrent.atomic.AtomicLong

/**
 * Fetches and caches the hosted shard catalog (`https://www.glassworks.dev/shards/index.json`, #941) so panels can
 * discover new official shards, newer official releases, and their card artwork without waiting for an app update,
 * while staying local-first and offline-safe.
 *
 * - **Local-first & lazy:** never touches prefs or the network at boot. Refreshes lazily on [refresh], at most once
 *   per [INTERVAL_MS] on success (or [RETRY_MS] after a failure) unless forced, using `ETag` / `If-Modified-Since`
 *   conditional GETs.
 * - **Fail-closed:** a response is parsed and verified with [ShardIndex.parse] before replacing the cached JSON.
 *   Offline or invalid responses leave the last good cache intact, and [official] always falls back to
 *   [OfficialCatalog.shipped], never downgrading below it or hiding a runnable shipped release behind an unreleased or
 *   incompatible hosted entry.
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
    private val reservedOfficialIds: () -> Set<String> = { OfficialCatalog.shipped.entries.mapTo(HashSet()) { it.id } },
    private val officialKey: (String) -> Boolean = { fp -> OfficialShards.keys.any { it.fingerprint == fp } },
    private val packageUrl: (String, String, String) -> Boolean = { id, version, u -> u == OfficialCatalog.url(id, version) },
    private val artworkUrl: (String, String) -> Boolean = { id, u -> u == artworkUrl(id) },
    private val bundledArtwork: (String) -> InputStream? = ShardCatalogRows::bundledArtwork,
) {
    private val prefs by lazy(openPrefs)
    private val running = AtomicBoolean(false)
    private val pendingForce = AtomicBoolean(false)
    private val generation = AtomicLong(0L)
    private val memoLock = Any()
    @Volatile private var memo: ShardIndex? = null

    /** Triggers a background refresh if due (or always when [force]). Queues one rerun if forced while busy. */
    @Suppress("TooGenericExceptionCaught")
    fun refresh(force: Boolean = false) {
        if (!force) {
            val last = prefs.getLong(KEY_CHECKED, 0L)
            val failed = prefs.getBoolean(KEY_FAILED, false)
            val wait = if (failed) RETRY_MS else INTERVAL_MS
            val elapsed = now() - last
            if (last > 0L && elapsed in 0 until wait) return
        }
        if (!running.compareAndSet(false, true)) {
            if (force) pendingForce.set(true)
            return
        }
        try {
            background {
                try {
                    do {
                        pendingForce.set(false)
                        fetchNow()
                    } while (pendingForce.compareAndSet(true, false))
                } finally {
                    running.set(false)
                    // If a forced refresh arrived right between the loop check and clearing running, run it.
                    if (pendingForce.compareAndSet(true, false)) refresh(force = true)
                }
            }
        } catch (t: Throwable) {
            running.set(false)
            pendingForce.set(false)
            EspHomeLog.w("The hosted shard catalog refresh didn't start: $t")
        }
    }

    /** The last validated hosted index, or an empty index when none is cached yet. */
    fun cached(): ShardIndex {
        memo?.let { return it }
        val gen = generation.get()
        val text = prefs.getString(KEY_JSON, null) ?: return EMPTY
        val parsed = try {
            ShardIndex.parse(
                text,
                reservedOfficialIds = reservedOfficialIds(),
                officialKey = officialKey,
                packageUrl = packageUrl,
                artworkUrl = artworkUrl,
            )
        } catch (e: ShardIndex.Refused) {
            EspHomeLog.w("Cached hosted shard catalog left out: ${e.message}")
            EMPTY
        }
        synchronized(memoLock) {
            if (generation.get() == gen && memo == null) memo = parsed
            return memo ?: parsed
        }
    }

    /**
     * [shipped] merged with the cached hosted official shards:
     * - keeps every shipped shard (never loses entries offline and never downgrades below [shipped]);
     * - upgrades a shipped entry only when the hosted entry is newer (with a `.gwp` unless shipped was also a preview)
     *   or releases a shipped preview, AND does not replace a runnable shipped release with one this panel can't run;
     * - appends newly published official shards that arrived after this app build.
     */
    fun official(
        shipped: OfficialCatalog,
        canRun: (OfficialCatalog.Entry) -> Boolean = { true },
    ): OfficialCatalog {
        val current = cached()
        if (current.official.isEmpty()) return shipped
        val hosted = current.official.associateBy { it.entry.id }
        val merged = ArrayList<OfficialCatalog.Entry>(shipped.entries.size + hosted.size)
        val seen = HashSet<String>()
        for (s in shipped.entries) {
            seen += s.id
            val h = hosted[s.id]?.entry
            val takeHosted = h != null && isBetter(h, s) && (canRun(h) || !canRun(s))
            merged += if (takeHosted) h else s
        }
        for (o in current.official) {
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

    /** Clears in-memory cache, persisted index, and cached artwork (for factory reset). */
    fun clear(): Boolean {
        synchronized(memoLock) {
            generation.incrementAndGet()
            memo = null
        }
        val cleared = prefs.edit().clear().commit()
        val artGone = !artDir.exists() || artDir.deleteRecursively()
        return cleared && artGone
    }

    @Suppress("TooGenericExceptionCaught")
    private fun fetchNow() {
        val gen = generation.get()
        val etag = prefs.getString(KEY_ETAG, null)
        val modified = prefs.getString(KEY_MODIFIED, null)
        var succeeded = false
        try {
            val index = links.fetch(url, etag, modified).use { f ->
                val body = f.body
                if (body == null) {
                    succeeded = true
                    cached()
                } else {
                    val bytes = readBounded(body, MAX_INDEX_BYTES)
                        ?: throw IOException("hosted shard catalog exceeds $MAX_INDEX_BYTES bytes")
                    val text = bytes.toString(Charsets.UTF_8)
                    val parsed = ShardIndex.parse(
                        text,
                        reservedOfficialIds = reservedOfficialIds(),
                        officialKey = officialKey,
                        packageUrl = packageUrl,
                        artworkUrl = artworkUrl,
                    )
                    succeeded = true
                    synchronized(memoLock) {
                        if (generation.get() != gen) return
                        val e = prefs.edit()
                            .putString(KEY_JSON, text)
                            .putLong(KEY_CHECKED, now())
                            .putBoolean(KEY_FAILED, false)
                        f.etag?.let { e.putString(KEY_ETAG, it) } ?: e.remove(KEY_ETAG)
                        f.lastModified?.let { e.putString(KEY_MODIFIED, it) } ?: e.remove(KEY_MODIFIED)
                        e.apply()
                        memo = parsed
                    }
                    parsed
                }
            }
            if (succeeded && generation.get() == gen) {
                prefs.edit().putLong(KEY_CHECKED, now()).putBoolean(KEY_FAILED, false).apply()
                for (o in index.official) {
                    if (generation.get() != gen) return
                    fetchArtwork(o, gen)
                }
            }
        } catch (e: ShardIndex.Refused) {
            EspHomeLog.w("Hosted shard catalog refused: ${e.message}")
        } catch (e: IOException) {
            EspHomeLog.w("Hosted shard catalog fetch failed: ${e.message}")
        } catch (e: RuntimeException) {
            EspHomeLog.w("Hosted shard catalog fetch failed: $e")
        } finally {
            if (!succeeded && generation.get() == gen) {
                prefs.edit().putLong(KEY_CHECKED, now()).putBoolean(KEY_FAILED, true).apply()
            }
        }
    }

    /** Downloads and caches a non-bundled official shard's WebP card artwork, validating size, header, and dimensions. */
    @Suppress("TooGenericExceptionCaught")
    private fun fetchArtwork(o: ShardIndex.Official, gen: Long) {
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
            if (!isValidWebp(bytes)) {
                EspHomeLog.w("Shard $id artwork isn't a valid bounded WebP")
                return
            }
            if (generation.get() != gen) return
            if (!artDir.isDirectory && !artDir.mkdirs()) return
            val part = File(artDir, "$id.webp.part")
            part.writeBytes(bytes)
            if (generation.get() != gen) {
                part.delete()
                return
            }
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
        const val RETRY_MS = 5 * 60 * 1000L
        const val MAX_INDEX_BYTES = 512 * 1024
        const val MAX_ARTWORK_BYTES = 256 * 1024
        const val MAX_ARTWORK_WIDTH = 960
        const val MAX_ARTWORK_HEIGHT = 512

        private const val KEY_JSON = "json"
        private const val KEY_ETAG = "etag"
        private const val KEY_MODIFIED = "modified"
        private const val KEY_CHECKED = "checked"
        private const val KEY_FAILED = "failed"
        private const val ART_PREFIX = "art."

        private val EMPTY = ShardIndex(emptyList(), emptyList())
        private val ID = Regex("^[a-z][a-z0-9]{1,31}$")

        fun artworkUrl(id: String): String = "https://www.glassworks.dev/shards/" + id + "/art.webp"

        internal fun isBetter(hosted: OfficialCatalog.Entry, shipped: OfficialCatalog.Entry): Boolean {
            val cmp = ShardManifest.compareVersions(hosted.version, shipped.version)
            if (cmp > 0) return hosted.gwp != null || shipped.gwp == null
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

        /** Verifies RIFF/WEBP framing AND that encoded image dimensions fit within [MAX_ARTWORK_WIDTH]×[MAX_ARTWORK_HEIGHT]. */
        internal fun isValidWebp(bytes: ByteArray): Boolean {
            val dims = webpDimensions(bytes) ?: return false
            return dims.first in 1..MAX_ARTWORK_WIDTH && dims.second in 1..MAX_ARTWORK_HEIGHT
        }

        /** Parses (width, height) from VP8 (lossy), VP8L (lossless), or VP8X (extended) WebP chunk headers. */
        internal fun webpDimensions(bytes: ByteArray): Pair<Int, Int>? {
            if (bytes.size < 30) return null
            fun eq(off: Int, tag: String) =
                bytes[off] == tag[0].code.toByte() && bytes[off + 1] == tag[1].code.toByte() &&
                    bytes[off + 2] == tag[2].code.toByte() && bytes[off + 3] == tag[3].code.toByte()
            if (!eq(0, "RIFF") || !eq(8, "WEBP")) return null
            fun u8(i: Int) = bytes[i].toInt() and 0xFF
            fun u16le(i: Int) = u8(i) or (u8(i + 1) shl 8)
            fun u24le(i: Int) = u8(i) or (u8(i + 1) shl 8) or (u8(i + 2) shl 16)
            return when {
                // VP8 lossy: 3-byte frame tag, 3-byte start code 0x9D 0x01 0x2A at offset 23..25, then 16-bit w/h
                eq(12, "VP8 ") -> {
                    if (u8(23) != 0x9D || u8(24) != 0x01 || u8(25) != 0x2A) return null
                    (u16le(26) and 0x3FFF) to (u16le(28) and 0x3FFF)
                }
                // VP8L lossless: signature byte 0x2F at offset 20, then 14-bit (w-1) and 14-bit (h-1)
                eq(12, "VP8L") -> {
                    if (u8(20) != 0x2F) return null
                    val b0 = u8(21); val b1 = u8(22); val b2 = u8(23); val b3 = u8(24)
                    val w = (b0 or ((b1 and 0x3F) shl 8)) + 1
                    val h = ((b1 shr 6) or (b2 shl 2) or ((b3 and 0x0F) shl 10)) + 1
                    w to h
                }
                // VP8X extended: 4-byte flags at 20..23, 24-bit (w-1) at 24..26, 24-bit (h-1) at 27..29
                eq(12, "VP8X") -> (u24le(24) + 1) to (u24le(27) + 1)
                else -> null
            }
        }
    }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.compat

import android.util.Log
import dev.glassworks.web.HaPageData
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * What custom cards drawn in islands answered to `getCardSize()`, by their config. HA's masonry view weighs each card
 * by it (`computeCardSize`: the card's own answer, 1 when it has none or takes over 500 ms), and so decides which
 * column a card goes in and how many columns stay. [dev.glassworks.engine.vitro.model.HaCardSize] reads it.
 *
 * HA asks every card before it places any. Vitro can't: an island answers only once its web engine and the card's
 * script have loaded, seconds after the native cards could draw, and a masonry view places its cards in order, so
 * every card after an island depends on its answer. Waiting for it would hold back the first draw of the native cards.
 * So the answers are kept on disk too, for the Home Assistant the panel shows ([useStore]): from the second start on,
 * the view is placed once with the sizes its islands gave last time, and an island that answers the same changes
 * nothing. A card weighs 1 only until its island first says (tablet Vitro run 3: twelve island cards of size 2 filled
 * 4 columns in HA, 3 in Vitro), and a card that answers differently than last time is placed again, as before. A card
 * a view was placed without (its stored size not read yet) stays unknown until its island answers, so that answer
 * places the view again.
 *
 * On disk: one file in the [HaPageData.CARD_SIZES_CACHE] folder of the app's cache folder (the factory reset deletes
 * it), holding at most [MAX_STORED] sizes, the oldest going first. The Home Assistant it's for and each card's config
 * are written as unsalted SHA-256 digests, not as text: that keeps them out of the file in plain form, but it doesn't
 * hide them from someone who can guess them (an address, an entity ID), so the file is no secret store. It sits in
 * the app's private cache folder, as the panel's settings do.
 */
object IslandCardSizes {
    private const val TAG = "Glassworks.Vitro"
    private const val MAX_STORED = 512

    /**
     * This session's answers, by config, and the stored sizes a layout has read: what views were placed with. Keyed by
     * the whole config, which a dashboard edit changes, so at most [MAX_STORED], the least recently used going first.
     */
    private val sizes = BoundedMap<Double>(MAX_STORED)

    /**
     * Custom cards a layout read as unknown (no answer, nothing stored yet), by config: a stored size that lands later
     * isn't used for them, so the view they're in is placed again when their island answers. At most [MAX_STORED].
     */
    private val unknown = BoundedMap<Boolean>(MAX_STORED)

    /** What islands of this Home Assistant answered before, by [digest] of the config, oldest first. Guarded by itself. */
    private val stored = LinkedHashMap<String, Double>()
    @Volatile private var storedCount = 0

    /**
     * The file and the Home Assistant ([digest] of its origin) answers are kept for; null keeps nothing. Changed only
     * under the `stored` lock, with [generation], so a write that checks the generation there sees the store it names.
     */
    @Volatile private var store: Pair<File, String>? = null

    /** Moves on with each [useStore] and [clear], under the `stored` lock: a load or a write for an older one does nothing. */
    private val generation = AtomicInteger()
    private val writePending = AtomicBoolean(false)
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "vitro-card-sizes").apply { isDaemon = true } }

    /**
     * What the card with config [raw] answered, this session or an earlier one. Null when no island has said, and for a
     * custom card a layout already read as unknown this session, until its island answers: a stored size that lands
     * after that layout isn't what its view was placed with.
     */
    fun size(raw: JSONObject): Double? {
        // Only a custom card goes to an island: a built-in one is never stored, and costs no digest.
        if (!isCustom(raw)) return if (sizes.isEmpty()) null else sizes[raw.toString()]
        val key = raw.toString()
        sizes[key]?.let { return it }
        if (unknown.contains(key)) return null
        val known = if (storedCount == 0) null else synchronized(stored) { stored[digest(key)] }
        if (known == null) {
            unknown.put(key, true)
            return null
        }
        return sizes.putIfAbsent(key, known) ?: known
    }

    /**
     * Records [size] for the card with config [raw]. True when it differs from what views were placed with: a size a
     * layout read ([size]), or none.
     */
    fun record(raw: JSONObject, size: Double): Boolean {
        val key = raw.toString()
        unknown.remove(key)
        val changed = sizes.put(key, size) != size
        if (store != null && isCustom(raw)) {
            val d = digest(key)
            val storeChanged = synchronized(stored) {
                if (store == null) return@synchronized false
                val old = stored.remove(d)
                stored[d] = size // last answered goes last: the oldest go first past MAX_STORED
                while (stored.size > MAX_STORED) stored.remove(stored.keys.first())
                storedCount = stored.size
                old != size
            }
            if (storeChanged) scheduleWrite()
        }
        return changed
    }

    /**
     * What islands' cards answered to `getGridOptions()` this session, by config (as JSON text): the options a sections
     * grid sizes a card by (hui-card's `getElementGridOptions`), which Vitro can't port for every custom card. Kept in
     * memory only: a card's first build of a session sizes its slot by Vitro's ports
     * ([dev.glassworks.engine.vitro.ui.HaGridSize]), and its island's answer resizes the slot in place. At most
     * [MAX_STORED], the least recently used going first.
     */
    private val gridAnswers = BoundedMap<String>(MAX_STORED)

    /** What the card with config [raw] answered to `getGridOptions()` in its island this session, or null. */
    fun gridOptions(raw: JSONObject): JSONObject? {
        if (gridAnswers.isEmpty() || !isCustom(raw)) return null
        return gridAnswers[raw.toString()]?.let { runCatching { JSONObject(it) }.getOrNull() }
    }

    /** Records [options] as the card with config [raw]'s `getGridOptions()`. True when it differs from the last one. */
    fun recordGrid(raw: JSONObject, options: JSONObject): Boolean {
        if (!isCustom(raw)) return false
        return gridAnswers.put(raw.toString(), options.toString()) != options.toString()
    }

    private fun isCustom(raw: JSONObject) = raw.optString("type").startsWith("custom:")

    /**
     * A map by card config of at most [max] entries, the least recently read or written going first, for any thread.
     * (A `ConcurrentHashMap` grows for good, and its `newKeySet` needs API 24 where the engine runs from 23.)
     */
    private class BoundedMap<V : Any>(private val max: Int) {
        private val map = object : LinkedHashMap<String, V>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, V>?): Boolean = size > max
        }

        @Synchronized operator fun get(key: String): V? = map[key]

        /** The value [key] had before, or null. */
        @Synchronized fun put(key: String, value: V): V? = map.put(key, value)

        /** The value [key] already has (left as it is), or null when [value] went in. */
        @Synchronized fun putIfAbsent(key: String, value: V): V? = map[key] ?: run { map[key] = value; null }

        @Synchronized fun remove(key: String): V? = map.remove(key)

        @Synchronized fun contains(key: String): Boolean = map[key] != null

        @Synchronized fun isEmpty(): Boolean = map.isEmpty()

        @Synchronized fun size(): Int = map.size

        @Synchronized fun clear() = map.clear()
    }

    /**
     * Keeps answers for the Home Assistant at [origin] in [cacheDir] (null: on disk for none), and reads what it kept
     * for it before, in the background. Called as the panel connects to a Home Assistant; another one's file starts
     * over, and nothing this session's islands said of the last one counts for it: in Pocket another home may be next, at the
     * same address. An answer this session already has for this one wins over the kept one.
     */
    fun useStore(cacheDir: File?, origin: String?) {
        val target = if (cacheDir == null || origin.isNullOrEmpty()) null
        else File(File(cacheDir, HaPageData.CARD_SIZES_CACHE), "sizes.json") to digest(origin)
        val gen = synchronized(stored) {
            if (target == store) return
            if (store != null) forgetAnswers()
            stored.clear()
            storedCount = 0
            store = target
            generation.incrementAndGet()
        }
        if (target == null) return
        io.execute {
            val read = readStore(target.first, target.second) ?: return@execute
            synchronized(stored) {
                if (generation.get() != gen) return@execute
                // Read back oldest first; what this session answered meanwhile is newer.
                val newer = LinkedHashMap(stored)
                stored.clear()
                stored.putAll(read)
                for ((k, v) in newer) { stored.remove(k); stored[k] = v }
                while (stored.size > MAX_STORED) stored.remove(stored.keys.first())
                storedCount = stored.size
            }
        }
    }

    /** Forgets every size (another Home Assistant, tests), in memory only: the next [useStore] reads its own. */
    fun clear() {
        synchronized(stored) {
            stored.clear()
            storedCount = 0
            store = null
            generation.incrementAndGet()
        }
        forgetAnswers()
    }

    private fun forgetAnswers() {
        sizes.clear()
        unknown.clear()
        gridAnswers.clear()
    }

    /** Waits for the reads and writes queued so far (tests). */
    internal fun awaitIo() {
        io.submit {}.get(5, TimeUnit.SECONDS)
    }

    private fun scheduleWrite() {
        if (!writePending.compareAndSet(false, true)) return
        val gen = generation.get()
        io.execute {
            writePending.set(false)
            // The check and the copy under the lock useStore and clear move the store under: what's written is that
            // store's. Queued for an older store (another Home Assistant since, or a clear), the new one's file may not
            // be read yet and writing now would replace it: queued again, the write runs after that read.
            val (target, snapshot) = synchronized(stored) {
                if (generation.get() != gen) {
                    if (store != null) scheduleWrite()
                    return@execute
                }
                val t = store ?: return@execute
                t to LinkedHashMap(stored)
            }
            writeStore(target.first, target.second, snapshot)
        }
    }

    private fun readStore(file: File, origin: String): Map<String, Double>? = try {
        if (!file.isFile) null else {
            val json = JSONObject(file.readText())
            if (json.optString("origin") != origin) null else {
                val list = json.optJSONArray("sizes") ?: return null
                val out = LinkedHashMap<String, Double>()
                for (i in 0 until list.length()) {
                    val e = list.optJSONArray(i) ?: continue
                    val d = e.optString(0)
                    val v = e.optDouble(1, Double.NaN)
                    if (d.length == DIGEST_CHARS && v.isFinite() && v >= 0) out[d] = v
                }
                out
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "Island card sizes: ignoring an unreadable store (${e.javaClass.simpleName})")
        null
    }

    private fun writeStore(file: File, origin: String, entries: Map<String, Double>) {
        try {
            val list = org.json.JSONArray()
            for ((d, v) in entries) list.put(org.json.JSONArray().put(d).put(v))
            val tmp = File(file.parentFile, "${file.name}.tmp")
            file.parentFile?.mkdirs()
            tmp.writeText(JSONObject().put("origin", origin).put("sizes", list).toString())
            // Android's rename replaces the file; a JVM on Windows refuses to rename over one (only the first write
            // landed there, #1717). Files.move's REPLACE_EXISTING is API 26: the old file goes first, then the rename.
            if (!tmp.renameTo(file) && !(file.delete() && tmp.renameTo(file))) {
                tmp.delete()
                Log.w(TAG, "Island card sizes: couldn't keep them")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Island card sizes: couldn't keep them (${e.javaClass.simpleName})")
        }
    }

    private const val DIGEST_CHARS = 32

    /** The first 16 bytes of the SHA-256 of [s], in hex: a config or an origin, never kept as itself. */
    private fun digest(s: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
        val out = StringBuilder(DIGEST_CHARS)
        for (i in 0 until DIGEST_CHARS / 2) {
            val b = bytes[i].toInt() and 0xFF
            out.append(HEX[b ushr 4]).append(HEX[b and 0xF])
        }
        return out.toString()
    }

    private val HEX = "0123456789abcdef".toCharArray()
}

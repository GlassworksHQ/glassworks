/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.web

import android.content.Context
import android.content.SharedPreferences
import dev.glassworks.auth.OAuth
import org.json.JSONObject

/**
 * The panel's copy of what Home Assistant's web UI keeps in `localStorage` on this panel, for cards that run outside
 * Home Assistant's origin (Vitro's web islands, #881). Cards keep UI state there (a snoozed row, a collapsed section,
 * the selected tab); HA's frontend shows a card with what that panel's browser holds for Home Assistant's origin, so an
 * island starts from the same.
 *
 * The helper extension reads it on Home Assistant's own page ([clean] what it sends) and the app keeps the latest copy
 * for the Home Assistant the panel uses, one origin at a time. What could sign in is never kept: a key that names a
 * token, a password, a secret or auth (HA's own `hassTokens` among them). Values past [MAX_VALUE] and keys past
 * [MAX_KEYS] or [MAX_TOTAL] are left out.
 */
class HaPageStorage(private val prefs: SharedPreferences, private val space: String = "") {
    /** Where the copy is: each home of Glassworks Pocket has one of its own ([HaPageData.space]). */
    private val key = keyOf(space)

    /**
     * Keeps [json] (the page's `localStorage` as one object of strings, read at [at]) as [url]'s origin's copy, replacing
     * the one before, also one for another origin. False when [url] has no origin or [json] isn't an object.
     *
     * An item that isn't what the last report had was changed since, at [at] as far as anyone can tell ([changedAt]). The
     * first report says nothing of when its items came to be, and a value written again unchanged can't be seen.
     *
     * The page never learns of an item [change]d on the panel, so its reports go on with the older value. The panel's
     * stays until the page has another one than it had then.
     */
    fun put(url: String, json: String, at: Long = System.currentTimeMillis()): Boolean = synchronized(LOCK) {
        val origin = OAuth.origin(url) ?: return false
        val items = clean(json) ?: return false
        val before = record(origin)
        val had = before?.optJSONObject("items")
        val then = before?.optJSONObject("times")
        val reported = before?.optBoolean("reported") == true
        val times = JSONObject()
        val ours = JSONObject()
        val mine = before?.optJSONObject("ours")
        for (key in mine?.keys()?.asSequence()?.toList().orEmpty()) {
            val kept = had?.opt(key) ?: continue
            val page = items.opt(key)
            // What the page had at our change: absent until a report says so, null for no such item.
            val older = mine?.optJSONObject(key) ?: continue
            if (page == kept || older.has("page") && (page ?: JSONObject.NULL) != older.opt("page")) continue
            ours.put(key, JSONObject().put("page", page ?: JSONObject.NULL))
            items.put(key, kept)
        }
        for (key in items.keys()) {
            if (had?.opt(key) == items.opt(key)) then?.opt(key)?.let { times.put(key, it) }
            else if (reported) times.put(key, at)
        }
        keep(origin, items, times, ours, reported = true)
        true
    }

    /** One item of [url]'s origin's copy is [value] now, changed on the panel. The rest is as the last report had it. */
    internal fun change(url: String, key: String, value: String, at: Long = System.currentTimeMillis()): Boolean = synchronized(LOCK) {
        val origin = OAuth.origin(url) ?: return false
        val before = record(origin)
        // Copies: the ones read are given out ([items]).
        val items = JSONObject(before?.optJSONObject("items")?.toString() ?: "{}").put(key, value)
        val times = JSONObject(before?.optJSONObject("times")?.toString() ?: "{}").put(key, at)
        val reported = before?.optBoolean("reported") == true
        val ours = JSONObject(before?.optJSONObject("ours")?.toString() ?: "{}")
        if (!ours.has(key)) ours.put(key, JSONObject().apply { if (reported) put("page", before?.optJSONObject("items")?.opt(key) ?: JSONObject.NULL) })
        keep(origin, clean(items.toString()) ?: return false, times, ours, reported)
        true
    }

    private fun keep(origin: String, items: JSONObject, times: JSONObject, ours: JSONObject, reported: Boolean) {
        // The origin and its items in one record: a read never pairs one origin with another's items.
        val text = JSONObject().put("origin", origin).put("items", items).put("times", times).put("ours", ours).put("reported", reported).toString()
        if (prefs.getString(key, null) != text) prefs.edit().putString(key, text).apply()
    }

    /**
     * Removes the copy (the factory reset, [HaPageData]), after any write already sent with [putLater], and keeps no
     * copy again until the process ends ([closed]): the page still open behind the reset can't bring it back before
     * the restart. False when it couldn't be written. Off the main thread: it waits for the writes before it.
     */
    fun clear(): Boolean {
        closed = true
        read = null
        return runCatching { writes.submit<Boolean> { prefs.edit().clear().commit() }.get(5, java.util.concurrent.TimeUnit.SECONDS) }
            .getOrDefault(false)
    }

    /**
     * The copy for [url]'s origin, or null when the panel has none for it (it never ran HA's web UI there). To read only: the
     * same object is given out until the page's storage changes.
     */
    fun items(url: String?): JSONObject? = record(url?.let(OAuth::origin) ?: return null)?.optJSONObject("items")

    /** When [url]'s origin's item [key] became what it is (ms since the epoch), or null when nobody saw that ([put]). */
    fun changedAt(url: String, key: String): Long? =
        record(OAuth.origin(url) ?: return null)?.optJSONObject("times")?.optLong(key)?.takeIf { it > 0 }

    private fun record(origin: String): JSONObject? {
        val text = prefs.getString(key, null) ?: return null
        val copy = read?.takeIf { it.first == text }?.second
            ?: runCatching { JSONObject(text) }.getOrNull()?.also { read = text to it } ?: return null
        return copy.takeIf { it.optString("origin") == origin }
    }

    /** Runs [changed] on the main thread whenever another copy is kept, until the returned handle is called. */
    fun watch(changed: () -> Unit): () -> Unit {
        // The preferences hold their listeners weakly: the handle keeps it.
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, k -> if (k == key) changed() }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        return { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    /**
     * Hands [save] what an earlier version kept here for [url]'s origin's item [key], once: a choice made on Vitro's energy
     * cards, which has preferences of its own now (EnergyChoices). It's removed here only once [save] says it's on disk there
     * (or is no use), so a crash in between loses nothing. Nothing of ours is kept in here.
     */
    fun moveKept(url: String, key: String, save: (String) -> Boolean) {
        if (space.isNotEmpty()) return // an earlier version's, which had one place
        val name = "$KEY_KEPT${OAuth.origin(url) ?: return}/$key"
        if (save(prefs.getString(name, null) ?: return)) prefs.edit().remove(name).apply()
    }

    companion object {
        private const val PREFS = "ha_page_storage"
        private const val KEY_COPY = "copy"
        private const val KEY_KEPT = "kept:"

        /** Each copy is made from the one before. */
        private val LOCK = Any()

        /** The copy last read, by its text: a card asks for it on every energy update, and it can be [MAX_TOTAL] long. */
        @Volatile
        private var read: Pair<String, JSONObject>? = null

        /** One writer for every report, so copies are kept in the order the page sent them. */
        private val writes = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "ha-page-storage").apply { isDaemon = true }
        }

        /** The longest value kept, in chars. */
        internal const val MAX_VALUE = 16 * 1024

        /** The most keys kept. */
        internal const val MAX_KEYS = 256

        /** What all keys and values kept may add up to, in chars. */
        internal const val MAX_TOTAL = 128 * 1024

        /** A key that may hold a credential: never kept. */
        private val SECRET = Regex("token|passw|secret|auth|credential|session|cookie", RegexOption.IGNORE_CASE)

        private fun keyOf(space: String) = if (space.isEmpty()) KEY_COPY else "$KEY_COPY:$space"

        /** The open home's ([HaPageData.space]). */
        fun of(context: Context): HaPageStorage = of(context, WebContexts.current(context, HaPageData.space))

        private fun of(context: Context, space: String) =
            HaPageStorage(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE), space)

        /** Removes the copy kept under [space], after any write already sent with [putLater]. */
        internal fun forget(context: Context, space: String) {
            writes.execute { runCatching { of(context, space).run { prefs.edit().remove(key).apply() } } }
        }

        /**
         * [put] off the caller's thread (a copy is parsed and cleaned, up to a few hundred KiB), on one writer for the
         * whole app: a later report is never overtaken by an earlier one.
         */
        fun putLater(
            context: Context, url: String, json: String, at: Long = System.currentTimeMillis(), source: String? = null,
        ) = later(context, source) { it.put(url, json, minOf(at, System.currentTimeMillis())) }

        /** [change] on the same writer, after every report sent before it. [source] as in [putLater]: the page's own web context. */
        fun changeLater(context: Context, url: String, key: String, value: String, source: String? = null) {
            val at = System.currentTimeMillis()
            later(context, source) { it.change(url, key, value, at) }
        }

        private fun later(context: Context, source: String? = null, write: (HaPageStorage) -> Unit) {
            if (closed) return
            val app = context.applicationContext
            val space = HaPageData.space
            // A port can outlive sign-out by one main-thread turn. Never retag its report as the new account's.
            val id = source ?: WebContexts.current(app, space)
            // A report queued before a reset's [clear] runs before it; one that comes after it is dropped here.
            writes.execute {
                if (!closed && id == WebContexts.current(app, space)) runCatching { write(of(app, id)) }
            }
        }

        /**
         * True from a factory reset's [clear] until the process ends: the app keeps no copy of HA's storage then, so the
         * reset leaves none behind. The reset restarts the process, and the next one starts open.
         */
        @Volatile
        var closed = false

        /** True for a key that is never kept ([SECRET]). */
        fun secret(key: String): Boolean = SECRET.containsMatchIn(key)

        /**
         * [json]'s string values without the keys never kept, in key order, within [MAX_KEYS], [MAX_VALUE] and
         * [MAX_TOTAL]; null when [json] isn't a JSON object.
         */
        fun clean(json: String): JSONObject? {
            val raw = runCatching { JSONObject(json) }.getOrNull() ?: return null
            val out = JSONObject()
            var total = 0
            for (key in raw.keys().asSequence().sorted()) {
                if (out.length() >= MAX_KEYS) break
                val value = raw.opt(key) as? String ?: continue
                if (key.isEmpty() || key.length > 256 || secret(key) || value.length > MAX_VALUE) continue
                if (total + key.length + value.length > MAX_TOTAL) continue
                total += key.length + value.length
                out.put(key, value)
            }
            return out
        }
    }
}

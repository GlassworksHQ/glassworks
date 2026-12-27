/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Bounded, persistent idempotency journal for Manage API write requests (#4812).
 *
 * Allows a local client to safely retry a write across network disconnects and app restarts using an
 * `Idempotency-Key` header or `request_id` field. Stores only a SHA-256 [fingerprint] of the request payload and the
 * redacted JSON response — never raw tokens or credentials. Thread-safe.
 */
class ApiIdempotency(
    private val file: File?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ttlMs: Long = TTL_MS,
    private val maxEntries: Int = MAX_ENTRIES,
) {
    sealed class Result {
        /** Exact replay of an earlier completed write by the same caller. */
        class Hit(val status: Int, val body: JSONObject) : Result()

        /** Same caller reused the same `request_id` with a different target or value. */
        data object Conflict : Result()

        /** No prior record for this `(owner, requestId)`. */
        data object Miss : Result()
    }

    private data class Entry(
        val key: String,
        val fingerprint: String,
        val status: Int,
        val body: String,
        val atMs: Long,
    )

    private val entries = LinkedHashMap<String, Entry>()

    init { load() }

    @Synchronized
    fun lookup(owner: String, requestId: String, fingerprint: String): Result {
        prune()
        val k = compositeKey(owner, requestId)
        val existing = entries[k] ?: return Result.Miss
        if (existing.fingerprint != fingerprint) return Result.Conflict
        val json = runCatching { JSONObject(existing.body) }.getOrNull() ?: return Result.Miss
        return Result.Hit(existing.status, json)
    }

    @Synchronized
    fun record(owner: String, requestId: String, fingerprint: String, status: Int, body: JSONObject) {
        prune()
        val k = compositeKey(owner, requestId)
        entries.remove(k)
        entries[k] = Entry(k, fingerprint, status, body.toString(), clock())
        while (entries.size > maxEntries) entries.remove(entries.keys.first())
        save()
    }

    @Synchronized
    fun clear() {
        entries.clear()
        val f = file ?: return
        runCatching { if (f.exists()) f.delete() }
    }

    private fun prune() {
        val now = clock()
        if (entries.values.removeAll { now - it.atMs >= ttlMs }) save()
    }

    private fun load() {
        val f = file ?: return
        if (!f.exists()) return
        try {
            val arr = JSONArray(f.readText())
            val now = clock()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val e = Entry(
                    key = o.getString("k"),
                    fingerprint = o.getString("fp"),
                    status = o.getInt("st"),
                    body = o.getString("b"),
                    atMs = o.getLong("at"),
                )
                if (now - e.atMs < ttlMs) entries[e.key] = e
            }
        } catch (_: Exception) {
            entries.clear()
        }
    }

    private fun save() {
        val f = file ?: return
        val arr = JSONArray()
        for (e in entries.values) {
            arr.put(JSONObject().put("k", e.key).put("fp", e.fingerprint).put("st", e.status).put("b", e.body).put("at", e.atMs))
        }
        runCatching {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(f)) {
                f.delete()
                tmp.renameTo(f)
            }
        }
    }

    companion object {
        const val TTL_MS = 3600_000L
        const val MAX_ENTRIES = 64
        const val MAX_ID_LENGTH = 128

        fun validId(raw: String?): String? {
            val id = raw?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_ID_LENGTH } ?: return null
            return id.takeIf { it.all { c -> c.code in 0x21..0x7e } }
        }

        fun fingerprint(vararg parts: String): String = SessionStore.hash(parts.joinToString("\u0000"))

        private fun compositeKey(owner: String, requestId: String): String =
            SessionStore.hash("$owner\u0000$requestId")
    }
}

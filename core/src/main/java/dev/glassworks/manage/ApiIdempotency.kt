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
        val altFingerprint: String?,
        val status: Int,
        val body: String,
        val atMs: Long,
    )

    private val entries = LinkedHashMap<String, Entry>()
    /** Fixed-size lock stripes prevent unbounded lock-map growth across lifetime request IDs. */
    private val stripes = Array(16) { Any() }

    init { load() }

    /**
     * Runs [action] serialized per `(owner, requestId)` so concurrent retries with the same key cannot double-apply.
     * Writes a durable in-flight reservation before mutating so unwritable storage fails cleanly before any change.
     * Pending (`202`) outcomes retain their reservation so retries do not cancel or duplicate an in-flight write;
     * error (`>= 400`) outcomes release the reservation. Stored response bodies are redacted via [Redact.text].
     */
    fun <T> execute(
        owner: String,
        requestId: String,
        fingerprint: String,
        altFingerprint: String? = null,
        onHit: (Int, JSONObject) -> T,
        onConflict: () -> T,
        onPersistenceFailed: () -> T,
        action: () -> Triple<Int, JSONObject, Boolean>,
        onResult: (Int, JSONObject) -> T,
    ): T {
        val k = compositeKey(owner, requestId)
        val lock = stripes[(k.hashCode() and 0x7fffffff) % stripes.size]
        return synchronized(lock) {
            when (val seen = lookup(owner, requestId, fingerprint, altFingerprint)) {
                is Result.Hit -> onHit(seen.status, seen.body)
                Result.Conflict -> onConflict()
                Result.Miss -> {
                    if (!reserve(owner, requestId, fingerprint, altFingerprint)) return@synchronized onPersistenceFailed()
                    val (status, body, persist) = action()
                    if (persist) {
                        val safe = redactJson(body)
                        if (!record(owner, requestId, fingerprint, status, safe, altFingerprint)) return@synchronized onPersistenceFailed()
                        onResult(status, safe)
                    } else if (status == 202) {
                        // Keep the durable reservation while the async write is still in progress.
                        onResult(status, body)
                    } else {
                        unreserve(owner, requestId)
                        onResult(status, body)
                    }
                }
            }
        }
    }

    @Synchronized
    private fun reserve(owner: String, requestId: String, fingerprint: String, altFingerprint: String?): Boolean {
        prune()
        val k = compositeKey(owner, requestId)
        val snapshot = LinkedHashMap(entries)
        entries[k] = Entry(
            k, fingerprint, altFingerprint?.takeIf { it != fingerprint },
            202, JSONObject().put("pending", true).put("status", "pending").toString(), clock(),
        )
        while (entries.size > maxEntries) entries.remove(entries.keys.first())
        if (!save()) {
            entries.clear()
            entries.putAll(snapshot)
            return false
        }
        return true
    }

    @Synchronized
    private fun unreserve(owner: String, requestId: String) {
        if (entries.remove(compositeKey(owner, requestId)) != null) save()
    }

    @Synchronized
    fun lookup(owner: String, requestId: String, fingerprint: String, altFingerprint: String? = null): Result {
        prune()
        val k = compositeKey(owner, requestId)
        val existing = entries[k] ?: return Result.Miss
        val matches = existing.fingerprint == fingerprint ||
            (existing.altFingerprint != null && existing.altFingerprint == fingerprint) ||
            (altFingerprint != null && (existing.fingerprint == altFingerprint || existing.altFingerprint == altFingerprint))
        if (!matches) return Result.Conflict
        val json = runCatching { JSONObject(existing.body) }.getOrNull() ?: return Result.Miss
        return Result.Hit(existing.status, json)
    }

    @Synchronized
    fun record(
        owner: String,
        requestId: String,
        fingerprint: String,
        status: Int,
        body: JSONObject,
        altFingerprint: String? = null,
    ): Boolean {
        prune()
        val k = compositeKey(owner, requestId)
        val snapshot = LinkedHashMap(entries)
        entries.remove(k)
        entries[k] = Entry(
            k, fingerprint, altFingerprint?.takeIf { it != fingerprint },
            status, redactJson(body).toString(), clock(),
        )
        while (entries.size > maxEntries) entries.remove(entries.keys.first())
        if (!save()) {
            entries.clear()
            entries.putAll(snapshot)
            return false
        }
        return true
    }

    private fun redactJson(body: JSONObject): JSONObject {
        val copy = JSONObject(body.toString())
        for (key in listOf("value", "shown", "problem")) {
            if (copy.has(key) && copy.opt(key) is String) {
                copy.put(key, Redact.text(copy.getString(key), keepAdbKeys = false))
            }
        }
        return copy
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
                    altFingerprint = o.optString("afp").ifEmpty { null },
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

    private fun save(): Boolean {
        val f = file ?: return true
        val arr = JSONArray()
        for (e in entries.values) {
            val row = JSONObject().put("k", e.key).put("fp", e.fingerprint).put("st", e.status).put("b", e.body).put("at", e.atMs)
            if (e.altFingerprint != null) row.put("afp", e.altFingerprint)
            arr.put(row)
        }
        return runCatching {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(f)) {
                f.delete()
                tmp.renameTo(f)
            } else {
                true
            }
        }.getOrDefault(false)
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

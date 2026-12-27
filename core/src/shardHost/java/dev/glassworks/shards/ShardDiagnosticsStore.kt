/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import dev.glassworks.manage.Redact
import dev.glassworks.shard.ShardDiagnostics
import dev.glassworks.shard.ShardStatus
import java.util.Collections

/**
 * Core host implementation of [ShardDiagnostics] for one running shard ([ShardPane]): bounds and redacts every field
 * through [Redact.text] so a shard can contribute structured diagnostics without exposing secrets or unbounded data.
 * Cleared automatically when the shard stops. Thread-safe.
 */
class ShardDiagnosticsStore(
    private val clock: () -> Long = System::currentTimeMillis,
) : ShardDiagnostics {
    /** Sanitized, redacted diagnostic snapshot held in memory. */
    data class Stored(
        val schemaVersion: Int,
        val state: ShardStatus.State,
        val summary: String,
        val fields: Map<String, String>,
        val updatedAtMs: Long,
        val truncated: Boolean,
    )

    @Volatile private var stopped = false
    @Volatile var current: Stored? = null
        private set

    @Synchronized
    override fun publish(snapshot: ShardDiagnostics.Snapshot) {
        if (stopped) return
        val redactedSummary = Redact.text(snapshot.summary, keepAdbKeys = false)
        val normalizedSummary = redactedSummary.replace(WHITESPACE, " ").trim()
        val summary = clean(redactedSummary, ShardDiagnostics.MAX_SUMMARY_LENGTH)
        val out = LinkedHashMap<String, String>()
        var truncated = summary.length < normalizedSummary.length
        for ((rawKey, rawVal) in snapshot.fields.entries.sortedBy { it.key }) {
            val key = rawKey.trim()
            if (!KEY.matches(key) || key.length > ShardDiagnostics.MAX_KEY_LENGTH) {
                truncated = true
                continue
            }
            if (out.size >= ShardDiagnostics.MAX_FIELDS) {
                truncated = true
                break
            }
            val redacted = if (Redact.isSensitiveKey(key)) "<removed>" else Redact.text(rawVal, keepAdbKeys = false)
            val cleaned = clean(redacted, ShardDiagnostics.MAX_VALUE_LENGTH)
            if (cleaned.length < redacted.replace(WHITESPACE, " ").trim().length) truncated = true
            out[key] = cleaned
        }
        current = Stored(
            schemaVersion = snapshot.schemaVersion.coerceAtLeast(1),
            state = snapshot.state,
            summary = summary,
            fields = Collections.unmodifiableMap(out),
            updatedAtMs = clock(),
            truncated = truncated,
        )
    }

    @Synchronized
    override fun clear() {
        current = null
    }

    /** The shard stopped: drop its diagnostics and refuse later publishes. */
    @Synchronized
    fun stop() {
        stopped = true
        current = null
    }

    companion object {
        private val KEY = Regex("^[a-z][a-z0-9_.-]{0,63}$")
        private val WHITESPACE = Regex("\\s+")

        private fun clean(text: String, max: Int): String {
            val one = text.replace(WHITESPACE, " ").trim()
            return if (one.length <= max) one else one.take(max - 1).trimEnd() + "…"
        }
    }
}

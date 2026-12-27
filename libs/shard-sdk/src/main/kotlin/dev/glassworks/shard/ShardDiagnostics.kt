/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

import java.util.Collections

/**
 * Structured, redacted diagnostics a running shard contributes to the panel's diagnostics and Manage API
 * ([ShardContext.diagnostics]). The panel and shard-sdk-testing implement it; later SDKs may add members, abstract
 * ones included.
 *
 * Keep snapshots small, machine-readable, and free of secrets or private content: never include passwords, tokens,
 * audio, images, raw SDP, or caller/user credentials. The panel also redacts and bounds every field before exposing
 * it, and clears the snapshot when the shard stops. Since `apiVersion` 2.
 */
public interface ShardDiagnostics {
    /**
     * A shard's current diagnostic snapshot.
     *
     * @property schemaVersion The shard's own schema version for [fields], 1 or greater.
     * @property state Whether the shard is healthy ([ShardStatus.State.OK]), busy ([ShardStatus.State.WORKING]), or
     *   has a problem worth inspecting ([ShardStatus.State.PROBLEM]).
     * @property summary A short machine-readable status code or summary (for example `"registered"` or
     *   `"video_no_packets"`), at most [MAX_SUMMARY_LENGTH] characters.
     * @property fields Flat key-value diagnostic fields (at most [MAX_FIELDS] entries). Keys use lowercase letters,
     *   digits, underscores, dots, or hyphens; values are short scalar strings.
     */
    public class Snapshot(
        public val schemaVersion: Int,
        public val state: ShardStatus.State,
        public val summary: String,
        fields: Map<String, String>,
    ) {
        /** Creates a snapshot with no extra [fields]. */
        public constructor(schemaVersion: Int, state: ShardStatus.State, summary: String) :
            this(schemaVersion, state, summary, emptyMap())

        /** Immutable copy of the diagnostic fields. */
        public val fields: Map<String, String> = Collections.unmodifiableMap(LinkedHashMap(fields))

        init {
            require(schemaVersion >= 1) { "schemaVersion must be 1 or more: $schemaVersion" }
        }

        /** Whether [other] holds the same schema version, state, summary, and fields. */
        override fun equals(other: Any?): Boolean =
            this === other || (other is Snapshot && schemaVersion == other.schemaVersion && state == other.state &&
                summary == other.summary && fields == other.fields)

        /** Hash code consistent with [equals]. */
        override fun hashCode(): Int {
            var r = schemaVersion
            r = 31 * r + state.hashCode()
            r = 31 * r + summary.hashCode()
            r = 31 * r + fields.hashCode()
            return r
        }

        /** Short summary without field values, safe for logs. */
        override fun toString(): String =
            "Snapshot(schemaVersion=$schemaVersion, state=$state, summary=$summary, fields=${fields.keys})"
    }

    /** Replaces the shard's current diagnostic snapshot. Safe from any thread. */
    public fun publish(snapshot: Snapshot)

    /** Clears the shard's diagnostic snapshot. Safe from any thread. */
    public fun clear()

    /** Limits enforced by the panel host. */
    public companion object {
        /** Maximum length of [Snapshot.summary], in characters. */
        public const val MAX_SUMMARY_LENGTH: Int = 80

        /** Maximum number of entries in [Snapshot.fields]. */
        public const val MAX_FIELDS: Int = 32

        /** Maximum length of each key in [Snapshot.fields], in characters. */
        public const val MAX_KEY_LENGTH: Int = 64

        /** Maximum length of each value in [Snapshot.fields], in characters. */
        public const val MAX_VALUE_LENGTH: Int = 160
    }
}

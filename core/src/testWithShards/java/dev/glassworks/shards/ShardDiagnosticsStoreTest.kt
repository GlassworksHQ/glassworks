/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import dev.glassworks.shard.ShardDiagnostics
import dev.glassworks.shard.ShardStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Core host bounds and redacts every structured shard diagnostic snapshot (#4812). */
class ShardDiagnosticsStoreTest {
    @Test fun `redacts secrets and bounds summary, keys and values`() {
        var now = 1_763_000_000_000L
        val store = ShardDiagnosticsStore(clock = { now })
        val many = LinkedHashMap<String, String>()
        many["sip_registration"] = "registered"
        many["leaked_secret"] = "password=super-secret-value"
        val syntheticJwt = listOf("eyJhbGciOiJIUzI1NiJ9", "eyJzdWIiOiJ4In0", "c2lnbmF0dXJl").joinToString(".")
        many["leaked_token"] = "Bearer $syntheticJwt"
        many["leaked_client"] = "gwc_0123456789abcdef0123456789abcdef"
        many["BAD KEY!"] = "dropped"
        many["a_long_value"] = "x".repeat(300)
        many["password"] = "fictional-short-password"
        for (i in 1..40) many["z_%02d".format(java.util.Locale.ROOT, i)] = "v$i"

        store.publish(
            ShardDiagnostics.Snapshot(
                schemaVersion = 1,
                state = ShardStatus.State.PROBLEM,
                summary = "video_no_packets\nwith\tline breaks " + "a".repeat(120),
                fields = many,
            ),
        )
        val snap = store.current
        assertNotNull(snap)
        snap!!
        assertEquals(1, snap.schemaVersion)
        assertEquals(ShardStatus.State.PROBLEM, snap.state)
        assertEquals(now, snap.updatedAtMs)
        assertTrue(snap.truncated)
        assertTrue(snap.summary.length <= ShardDiagnostics.MAX_SUMMARY_LENGTH)
        assertFalse('\n' in snap.summary)
        assertEquals(ShardDiagnostics.MAX_FIELDS, snap.fields.size)
        assertFalse("invalid key rejected", "BAD KEY!" in snap.fields)
        assertTrue(snap.fields.values.none { "super-secret-value" in it })
        assertTrue(snap.fields.values.none { "eyJhbGciOiJIUzI1NiJ9" in it })
        assertTrue(snap.fields.values.none { "gwc_0123456789abcdef" in it })
        assertEquals("<removed>", snap.fields["password"])
        assertTrue(snap.fields["a_long_value"]!!.length <= ShardDiagnostics.MAX_VALUE_LENGTH)

        // Summary-only truncation sets truncated=true even with zero fields, and SDK-allowed keys like "1" and "_stage" are kept.
        store.publish(
            ShardDiagnostics.Snapshot(
                schemaVersion = 1,
                state = ShardStatus.State.OK,
                summary = "s".repeat(ShardDiagnostics.MAX_SUMMARY_LENGTH + 5),
                fields = mapOf("1" to "a", "_stage" to "b"),
            ),
        )
        assertTrue(store.current!!.truncated)
        assertEquals("a", store.current!!.fields["1"])
        assertEquals("b", store.current!!.fields["_stage"])
    }

    @Test fun `stop clears diagnostics and ignores later publishes`() {
        val store = ShardDiagnosticsStore(clock = { 1234L })
        store.publish(ShardDiagnostics.Snapshot(1, ShardStatus.State.OK, "registered", mapOf("call_state" to "idle")))
        assertNotNull(store.current)
        store.stop()
        assertNull(store.current)
        store.publish(ShardDiagnostics.Snapshot(1, ShardStatus.State.OK, "late"))
        assertNull(store.current)
    }
}

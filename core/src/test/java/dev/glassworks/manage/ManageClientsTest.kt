/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Unit tests for [ClientStore], [PendingEnrollments], [ApiIdempotency], and [Redact] client-token scrubbing (#4812). */
class ManageClientsTest {
    @Test fun clientStorePersistsOnlyTokenHashesAndSurvivesRestart() {
        val dir = Files.createTempDirectory("gw-clients").toFile()
        val file = File(dir, "clients.json")
        var now = 1_763_000_000_000L
        val store1 = ClientStore(file, clock = { now })
        val (rawToken, created) = store1.create(
            name = "Diagnostic CLI",
            scopes = setOf(ManageScope.DIAGNOSTICS, ManageScope.SETTINGS),
            approvedBy = "Alex",
            haBase = "http://192.0.2.10:8123/",
            ttlMs = 3600_000L,
            service = "manage-api",
        )
        assertTrue(rawToken.startsWith(ClientStore.TOKEN_PREFIX))
        val disk = file.readText()
        assertFalse("raw token must never be written to disk", rawToken in disk)
        assertTrue("token hash is stored", created.key in disk)

        // Reload from disk (simulated app restart).
        val store2 = ClientStore(file, clock = { now })
        val ok = store2.lookup(rawToken, "http://192.0.2.10:8123", requiredService = "manage-api")
        assertTrue(ok is ClientStore.Lookup.Ok)
        assertEquals(created.id, (ok as ClientStore.Lookup.Ok).client.id)

        // Service mismatch is rejected.
        val wrongService = store2.lookup(rawToken, "http://192.0.2.10:8123", requiredService = "mcp")
        assertTrue(wrongService is ClientStore.Lookup.ServiceMismatch)

        // Redact scrubs gwc_ tokens everywhere, including base64url tokens ending in '-'.
        assertEquals("token <token> here", Redact.text("token $rawToken here"))
        assertEquals("token <token> here", Redact.text("token gwc_abcdef0123456789_- here"))
        assertEquals("renewed with <token>", Redact.text("renewed with gwr_abcdef0123456789_-"))

        // Expiry and HA address change error codes stay stable across repeated lookups.
        now += ClientStore.DEFAULT_TTL_MS + 1
        assertTrue(store2.lookup(rawToken, "http://192.0.2.10:8123") is ClientStore.Lookup.Expired)
        assertTrue("second lookup still reports Expired", store2.lookup(rawToken, "http://192.0.2.10:8123") is ClientStore.Lookup.Expired)

        val (haToken, _) = store2.create("HA Client", setOf(ManageScope.DIAGNOSTICS), "Admin", "http://192.0.2.10:8123")
        assertTrue(store2.lookup(haToken, "http://192.0.2.99:8123") is ClientStore.Lookup.AddressChanged)
        assertTrue("second lookup still reports AddressChanged", store2.lookup(haToken, "http://192.0.2.99:8123") is ClientStore.Lookup.AddressChanged)
    }

    @Test fun pendingEnrollmentsProtectsApprovedEntriesAndRevokesExpiredOrphans() {
        var now = 1_763_000_000_000L
        val store = ClientStore(file = null, clock = { now })
        val pending = PendingEnrollments(clock = { now }, maxPending = 2, ttlMs = 60_000L, pickupMs = 30_000L)

        val (req1, poll1) = pending.start("Client 1", setOf(ManageScope.DIAGNOSTICS), ClientStore.DEFAULT_TTL_MS, "manage-api", "192.0.2.50")!!
        val approved = pending.approve(req1.id, store, "Admin", "http://192.0.2.10:8123")!!

        val (req2, _) = pending.start("Client 2", setOf(ManageScope.DIAGNOSTICS), ClientStore.DEFAULT_TTL_MS, "manage-api", "192.0.2.51")!!
        // Third request evicts PENDING req2, never APPROVED req1.
        val (req3, _) = pending.start("Client 3", setOf(ManageScope.DIAGNOSTICS), ClientStore.DEFAULT_TTL_MS, "manage-api", "192.0.2.52")!!
        assertEquals(listOf(req3.id), pending.pending().map { it.id })
        assertTrue("req2 evicted", pending.poll(req2.id, "ignored") is PendingEnrollments.PollResult.Expired)

        // When all slots are APPROVED, new starts return null rather than discarding approved tokens.
        val approved3 = pending.approve(req3.id, store, "Admin", "http://192.0.2.10:8123")!!
        assertNull(pending.start("Flood", setOf(ManageScope.DIAGNOSTICS), ClientStore.DEFAULT_TTL_MS, "manage-api", "192.0.2.53"))
        assertEquals(2, store.list("http://192.0.2.10:8123").size)

        // Approved req1 pickup expires -> orphan client is revoked automatically from ClientStore.
        now += 31_000L
        assertTrue(pending.poll(req1.id, poll1) is PendingEnrollments.PollResult.Expired)
        assertTrue("expired approved req1 revoked from store", store.list("http://192.0.2.10:8123").none { it.id == approved.id })
        // Prune on next pending() also cleans up expired approved req3.
        assertTrue(pending.pending().isEmpty())
        assertTrue("expired approved req3 revoked from store", store.list("http://192.0.2.10:8123").none { it.id == approved3.id })
    }

    @Test fun idempotencyJournalPersistsAcrossRestartAndDetectsConflicts() {
        val dir = Files.createTempDirectory("gw-idem").toFile()
        val file = File(dir, "idem.json")
        var now = 1_763_000_000_000L
        val j1 = ApiIdempotency(file, clock = { now })
        val fp1 = ApiIdempotency.fingerprint("POST", ManageApi.SETTINGS, "screen", "idle", "60")
        val fp2 = ApiIdempotency.fingerprint("POST", ManageApi.SETTINGS, "screen", "idle", "30")
        j1.record("client:abc", "req-1", fp1, 200, JSONObject().put("ok", true).put("value", "60"))

        val j2 = ApiIdempotency(file, clock = { now })
        val hit = j2.lookup("client:abc", "req-1", fp1)
        assertTrue(hit is ApiIdempotency.Result.Hit)
        assertEquals(200, (hit as ApiIdempotency.Result.Hit).status)
        assertEquals("60", hit.body.getString("value"))
        assertTrue(j2.lookup("client:abc", "req-1", fp2) is ApiIdempotency.Result.Conflict)
        assertTrue("isolated per caller", j2.lookup("client:other", "req-1", fp1) is ApiIdempotency.Result.Miss)

        // Expires cleanly after TTL.
        now += ApiIdempotency.TTL_MS + 1
        assertTrue(j2.lookup("client:abc", "req-1", fp1) is ApiIdempotency.Result.Miss)
    }

    @Test fun loopbackAddressCheckAcceptsOnlyNumericLoopbackLiterals() {
        assertTrue(ManageApi.isLoopbackAddress("127.0.0.1"))
        assertTrue(ManageApi.isLoopbackAddress("127.0.1.1"))
        assertTrue(ManageApi.isLoopbackAddress("::1"))
        assertTrue(ManageApi.isLoopbackAddress("[::1]"))
        assertTrue(ManageApi.isLoopbackAddress("0:0:0:0:0:0:0:1"))
        assertFalse(ManageApi.isLoopbackAddress(null))
        assertFalse(ManageApi.isLoopbackAddress(""))
        assertFalse(ManageApi.isLoopbackAddress("localhost"))
        assertFalse(ManageApi.isLoopbackAddress("abc:def"))
        assertFalse(ManageApi.isLoopbackAddress("192.0.2.77"))
        assertFalse(ManageApi.isLoopbackAddress("198.51.100.5"))
        assertFalse(ManageApi.isLoopbackAddress("fd00::1"))
    }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

        // Redact scrubs gwc_ tokens everywhere.
        assertEquals("token <token> here", Redact.text("token $rawToken here"))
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
}

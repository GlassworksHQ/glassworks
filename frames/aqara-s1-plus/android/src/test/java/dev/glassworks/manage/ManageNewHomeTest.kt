/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The panel gets another Home Assistant: what Manage has of the one before ends there, and none of it counts for the new one. */
class ManageNewHomeTest {
    private val f = ManageFixture()
    private val before = f.haBase!!
    private val next = "http://192.0.2.66:8123"
    private fun signedIn() = f.Browser().also { it.signInWithHa(true) }
    private fun ManageFixture.Browser.reboots() = post("/action/reboot", mapOf("csrf" to csrf()))

    @Test fun everyKeptSignInEndsWhereItIsFrom() {
        signedIn(); signedIn()
        val ids = f.sessions.list(before).map { it.id }
        assertTrue(ids.size == 2 && ids.all(f.server::keepsHaSignIn))
        f.haBase = next
        f.server.homeChanged(endAt = before)
        assertEquals(listOf(before, before), f.revokedAt)
        assertFalse(ids.any(f.server::keepsHaSignIn))
        f.server.sweep()
        f.haBase = before
        f.server.sweep()
        assertEquals("once each, and nothing is left over", 2, f.revoked.size)
    }

    /** One Home Assistant wouldn't end earlier waits for the next try: it goes with the others. */
    @Test fun oneThatStillWaitsToBeEndedGoesToo() {
        val b = signedIn()
        f.revokeWorks = false
        b.post("/manage/signout", mapOf("csrf" to b.csrf()))
        f.revokeWorks = true
        f.revokedAt.clear()
        f.haBase = next
        f.server.homeChanged(endAt = before)
        assertEquals(listOf(before), f.revokedAt)
        f.server.sweep()
        assertEquals(1, f.revokedAt.size)
    }

    /** One in its last minutes that another took the place of is still there for All panels: both go. */
    @Test fun theOneInItsLastMinutesGoesWithTheOneThatTookItsPlace() {
        val b = signedIn()
        f.monoMs += ManageServer.KEEP_MS - 60_000
        assertEquals(200, b.post(ManageServer.HA_KEEP, mapOf("csrf" to b.csrf(), "refresh" to "TAB-REFRESH")).status)
        assertTrue(f.revoked.isEmpty())
        f.haBase = next
        f.server.homeChanged(endAt = before)
        assertEquals(setOf("REFRESH", "TAB-REFRESH"), f.revoked.toSet())
        assertEquals(listOf(before, before), f.revokedAt)
        f.server.sweep()
        assertEquals(2, f.revoked.size)
    }

    /** Its last yes outlives an app restart for five minutes, and not the change to another Home Assistant before that. */
    @Test fun aYesWrittenDownForARestartGoesToo() {
        val b = signedIn()
        assertEquals(200, b.reboots().status)
        f.haBase = next
        f.server.homeChanged(endAt = before)
        val after = ManageFixture(haBase = before, dir = f.dir)
        after.now = f.now; after.monoMs = f.monoMs + 10_000
        after.Browser().also { it.cookies.putAll(b.cookies) }.post("/action/reboot", mapOf("csrf" to "x"))
        assertTrue(after.ran.isEmpty())
        assertTrue(after.sessions.list(before).isEmpty())
    }

    /** Nobody heard it there: another device may have that address now, so no token goes to it, nor to the new one. */
    @Test fun withoutKnowingWhatIsThereNoTokenGoesAnywhere() {
        signedIn()
        val id = f.sessions.list(before).single().id
        f.haBase = next
        f.server.homeChanged(endAt = null)
        assertTrue(f.revokedAt.isEmpty())
        assertFalse(f.server.keepsHaSignIn(id))
        f.server.sweep()
        assertTrue(f.revokedAt.isEmpty())
        assertTrue("the Log says where to remove it", f.events.any { "until removed there" in it })
    }

    @Test fun aYesFromTheOneBeforeIsNoneFromTheNewOne() {
        val b = signedIn()
        assertEquals(200, b.reboots().status)
        val asked = f.userChecks.size
        f.haBase = next
        f.server.homeChanged(endAt = before)
        val n = f.ran.size
        b.post("/action/reboot", mapOf("csrf" to "x"))
        assertEquals("the browser is signed out", n, f.ran.size)
        assertFalse("on disk too", File(f.dir, "sessions.json").let { it.exists() && before in it.readText() })
        // The same person, an administrator there and not here.
        f.user = HaUser("Alex", isAdmin = false)
        val again = f.Browser().also { it.cookies.putAll(b.cookies) }
        again.signInWithHa(true)
        assertTrue("asked anew, and of the new one", f.userChecks.size > asked && f.userChecks.last() == next)
        again.post("/action/reboot", mapOf("csrf" to "x"))
        assertEquals(n, f.ran.size)
    }

    @Test fun aBrowserAlreadySignedInForTheNewOneStays() {
        signedIn()
        f.haBase = next
        val here = signedIn()
        f.revokedAt.clear()
        f.server.homeChanged(endAt = before)
        assertFalse(next in f.revokedAt)
        assertEquals(200, here.reboots().status)
    }

    /** The place ended, and the panel's address is the same: another Home Assistant is there now. */
    @Test fun whatTheEarlierOneLetInGoesAtTheSameAddressToo() {
        val b = signedIn()
        f.server.homeChanged(endAt = null, sameAddress = true)
        val n = f.ran.size
        b.post("/action/reboot", mapOf("csrf" to "x"))
        assertTrue("its browser is signed out", f.sessions.list(before).isEmpty())
        assertEquals(n, f.ran.size)
    }

    /** Nobody knows who is there, so the earlier one's sign-in is dropped, now and later. */
    @Test fun noTokenGoesToTheOneThatIsThereNow() {
        val b = signedIn()
        f.server.homeChanged(endAt = null, sameAddress = true)
        runCatching { b.post("/manage/signout", mapOf("csrf" to b.csrf())) }
        f.server.sweep()
        assertTrue("went to " + f.revokedAt, f.revokedAt.isEmpty())
    }

    /** An app let in by the earlier one's administrator, and a token it said yes to a moment ago. */
    @Test fun appsAndTokensGoAtTheSameAddressToo() {
        val (raw, _) = f.clients.create("Made-up app", setOf(ManageScope.DIAGNOSTICS), "Alex", before)
        f.server.homeChanged(endAt = null, sameAddress = true)
        assertTrue(f.clients.list(before).isEmpty())
        assertFalse(f.clients.lookup(raw, before) is ClientStore.Lookup.Ok)
    }

    /** 1.3.0-beta.2 kept a remembered browser's sign-in on disk, where nobody but that browser opens it. */
    @Test fun oneThatIsOnlyStoredIsInTheLogToo() {
        signedIn()
        val file = File(f.dir, "sessions.json")
        file.writeText(org.json.JSONArray(file.readText()).also { it.getJSONObject(0).put("sealed", "00112233") }.toString())
        val after = ManageFixture(haBase = next, dir = f.dir)
        after.server.homeChanged(endAt = before)
        assertTrue(after.sessions.list(next).isEmpty())
        assertTrue(after.revoked.isEmpty())
        assertEquals(1, after.events.count { "until removed there" in it })
    }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #466 panel run (2026-11-18): "I'm already authenticated at the panel level." A Manage sign-in with Home Assistant
 * keeps the administrator's HA sign-in for that session, so All panels needs no second one. Sign-out, the session's
 * end and a new HA address end it in HA; a code sign-in has none; no token is ever logged.
 */
class ManageKeptSignInTest {
    private val f = ManageFixture()

    private fun signedIn() = f.Browser().also { it.signInWithHa() }
    private fun sessionId() = f.sessions.list(f.haBase).last().id
    private fun access(b: ManageFixture.Browser, csrf: String? = b.csrf(), origin: String = "http://${b.host}") =
        b.post(ManageServer.HA_ACCESS, csrf?.let { mapOf("csrf" to it) } ?: emptyMap(), mapOf("origin" to origin))

    @Test fun anAdministratorsSignInIsKeptAndAllPanelsGetsAFreshAccessToken() {
        val b = signedIn()
        assertTrue(f.revoked.isEmpty())
        assertTrue(f.server.keepsHaSignIn(sessionId()))
        assertTrue(b.get(ManagePages.PANELS).text().contains("data-ha-signin=\"1\""))
        val r = access(b)
        assertEquals(200, r.status)
        val j = JSONObject(r.text())
        assertEquals("ACCESS-RENEWED", j.getString("access_token"))
        assertEquals(1800, j.getInt("expires_in"))
        assertEquals("no-store", r.headers["Cache-Control"])
        assertEquals(listOf("REFRESH"), f.refreshed)
    }

    @Test fun onlyThisPanelsOwnSignedInPageGetsIt() {
        val b = signedIn()
        assertEquals("without the form token", 403, access(b, csrf = null).status)
        assertEquals("from another site", 403, access(b, origin = "http://evil.example").status)
        val signedOut = f.Browser().post(ManageServer.HA_ACCESS, emptyMap())
        assertEquals("signed out: an answer All panels can read, not a redirect", 401, signedOut.status)
        assertTrue(signedOut.text().contains(ManageServer.MANAGE_ENDED))
        assertEquals(401, f.Browser().post(ManageServer.HA_FORGET, emptyMap()).status)
        assertTrue(f.refreshed.isEmpty())
    }

    @Test fun aCodeSignInKeepsNothingSoAllPanelsAsksForContinue() {
        val b = f.Browser()
        b.cookies[ManageServer.SESSION] = f.sessions.create(null, SignedInWith.PANEL_CODE, "Safari on Mac", false, f.haBase).first
        assertTrue(b.get(ManagePages.PANELS).text().contains("data-ha-signin=\"\""))
        assertEquals(404, access(b).status)
    }

    @Test fun signingOutEndsItInHomeAssistant() {
        val b = signedIn()
        val id = sessionId()
        b.post("/manage/signout", mapOf("csrf" to b.csrf()))
        assertEquals(listOf("REFRESH"), f.revoked)
        assertFalse(f.server.keepsHaSignIn(id))
    }

    @Test fun signingTheBrowserOutFromSecurityEndsItToo() {
        val b = signedIn()
        val id = sessionId()
        val csrf = b.csrf()
        val other = signedIn()
        other.post("/security/signout", mapOf("csrf" to other.csrf(), "id" to id))
        assertEquals(listOf("REFRESH"), f.revoked)
        assertEquals("that browser is signed out: no token for it", 401, access(b, csrf = csrf).status)
    }

    @Test fun allPanelsSignOutEndsItAndLeavesTheManageSession() {
        val b = signedIn()
        assertEquals(200, b.post(ManageServer.HA_FORGET, mapOf("csrf" to b.csrf())).status)
        assertEquals(listOf("REFRESH"), f.revoked)
        assertEquals(200, b.get("/").status)
        assertEquals(404, access(b).status)
    }

    @Test fun aRevokeHomeAssistantDidntTakeIsReportedAndTriedAgain() {
        val b = signedIn()
        val csrf = b.csrf()
        f.revokeWorks = false
        val r = b.post(ManageServer.HA_FORGET, mapOf("csrf" to csrf))
        assertEquals(502, r.status)
        assertTrue(r.text().contains("didn't confirm"))
        assertEquals("no longer usable", 404, access(b, csrf = csrf).status)
        f.revokeWorks = true
        assertEquals("Try again ends it", 200, b.post(ManageServer.HA_FORGET, mapOf("csrf" to csrf)).status)
        assertEquals(listOf("REFRESH", "REFRESH", "REFRESH"), f.revoked)
        f.revoked.clear()
        f.server.sweep()
        assertTrue("nothing left to end", f.revoked.isEmpty())
    }

    @Test fun tryAgainWhileTheSweepIsStillEndingItIsntReportedDone() {
        val b = signedIn()
        val csrf = b.csrf()
        f.revokeWorks = false
        assertEquals(502, b.post(ManageServer.HA_FORGET, mapOf("csrf" to csrf)).status)
        // The sweep tries again, and Home Assistant is slow to answer (and won't take it this time either).
        val started = java.util.concurrent.CountDownLatch(1)
        val gate = java.util.concurrent.CountDownLatch(1)
        f.revokeStarted = started
        f.revokeGate = gate
        val sweeping = Thread { f.server.sweep() }.apply { start() }
        try {
            assertTrue("the sweep began its revoke", started.await(10, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals("not done while the sweep may still fail", 502, b.post(ManageServer.HA_FORGET, mapOf("csrf" to csrf)).status)
            assertEquals("that Try again sent nothing of its own", 3, f.revoked.size)
        } finally {
            gate.countDown()
            sweeping.join(10_000)
        }
        assertFalse("the sweep finished", sweeping.isAlive)
        assertFalse(f.revokeGateTimedOut)
        f.revokeGate = null
        f.revokeStarted = null
        f.revokeWorks = true
        assertEquals("tried again once the sweep is done", 200, b.post(ManageServer.HA_FORGET, mapOf("csrf" to csrf)).status)
    }

    @Test fun anAddressThatChangesWhileHomeAssistantRenewsItGetsNoToken() {
        val b = signedIn()
        val id = sessionId()
        f.duringRefresh = { f.haBase = "http://192.0.2.11:8123" }
        val r = access(b)
        assertEquals(404, r.status)
        assertTrue("the page reloads for the new address, not a sign-in at the old", JSONObject(r.text()).optBoolean("reload"))
        assertFalse(r.text().contains("ACCESS-RENEWED"))
        assertTrue("never sent to the old address", f.revoked.isEmpty())
        assertTrue(f.events.any { it.contains("address changed") })
        assertFalse(f.server.keepsHaSignIn(id))
    }

    @Test fun anAddressThatChangesWhileARenewalFailsSaysReloadToo() {
        val b = signedIn()
        f.refreshAnswer = HaGateway.Tokens.Failed("invalid_grant", refused = true)
        f.duringRefresh = { f.haBase = "http://192.0.2.11:8123" }
        val r = access(b)
        assertEquals(404, r.status)
        assertTrue(JSONObject(r.text()).optBoolean("reload"))
    }

    @Test fun stoppingThePageEndsWhatItStillKeepsAndRetriesNothingAfter() {
        f.Browser().signInWithHa(remember = false)
        val other = signedIn()
        f.revokeWorks = false
        assertEquals(502, other.post(ManageServer.HA_FORGET, mapOf("csrf" to other.csrf())).status)
        f.revoked.clear()
        f.revokeWorks = true
        f.server.stop()
        assertEquals("the kept one and the unconfirmed one, once each", listOf("REFRESH", "REFRESH"), f.revoked)
        f.revoked.clear()
        f.server.sweep()
        assertTrue("nothing left after the stop", f.revoked.isEmpty())
    }

    @Test fun aGrantNoSessionTookIsRevokedWhereItCameFromAndNotRetriedThereAfter() {
        val b = f.Browser()
        b.get("/")
        val start = b.post("/manage/ha", mapOf("next" to "/"))
        val state = dev.glassworks.web.HttpServer.parseQuery(start.headers["Location"]!!.substringAfter('?'))["state"]!!
        f.haBase = "http://192.0.2.11:8123"
        f.revokeWorks = false
        assertEquals("the address changed during the sign-in", 409,
            b.get("/manage/callback?code=CODE&state=$state", mapOf("sec-fetch-site" to "cross-site")).status)
        assertEquals(2, f.revoked.size)
        f.revokeWorks = true
        f.server.sweep()
        assertEquals("the address it came from is no longer the panel's: dropped, not sent there again", 2, f.revoked.size)
        assertTrue(f.events.any { it.contains("address changed") })
    }

    @Test fun signingOutDoesntWaitForHomeAssistant() {
        val b = signedIn()
        val id = sessionId()
        val later = ArrayList<() -> Unit>()
        f.deferred = later
        assertEquals(303, b.post("/manage/signout", mapOf("csrf" to b.csrf())).status)
        assertTrue("the browser is signed out before HA answers", f.revoked.isEmpty())
        assertFalse("and the sign-in is no longer usable", f.server.keepsHaSignIn(id))
        f.deferred = null
        later.forEach { it() }
        assertEquals(listOf("REFRESH"), f.revoked)
    }

    @Test fun aSessionThatEndsWhileHomeAssistantRenewsItGetsNoToken() {
        val b = signedIn()
        val id = sessionId()
        f.duringRefresh = { f.sessions.revoke(id) }
        val r = access(b)
        assertEquals("the Manage session ended: Sign in again", 401, r.status)
        assertTrue(r.text().contains(ManageServer.MANAGE_ENDED))
        assertFalse(r.text().contains("ACCESS-RENEWED"))
    }

    @Test fun allPanelsSignOutWhileHomeAssistantRenewsItGetsNoToken() {
        val b = signedIn()
        val csrf = b.csrf()
        f.duringRefresh = { f.duringRefresh = null; b.post(ManageServer.HA_FORGET, mapOf("csrf" to csrf)) }
        val r = access(b, csrf = csrf)
        assertEquals("the Manage session is fine, the HA sign-in is over", 404, r.status)
        assertFalse(r.text().contains("ACCESS-RENEWED"))
    }

    @Test fun renewalsLeaveWorkersForTheRestOfThePage() {
        val browsers = List(3) { signedIn() }
        val csrfs = browsers.map { it.csrf() }
        val held = java.util.concurrent.CountDownLatch(1)
        val inside = java.util.concurrent.CountDownLatch(ManageServer.MAX_HA_CALLS)
        val gateTimedOut = java.util.concurrent.atomic.AtomicBoolean(false)
        f.duringRefresh = { inside.countDown(); if (!held.await(10, java.util.concurrent.TimeUnit.SECONDS)) gateTimedOut.set(true) }
        val answers = java.util.concurrent.ConcurrentHashMap<Int, Int>()
        val slow = (0 until ManageServer.MAX_HA_CALLS).map { i -> Thread { answers[i] = access(browsers[i], csrf = csrfs[i]).status }.apply { start() } }
        try {
            assertTrue("two renewals wait on Home Assistant", inside.await(10, java.util.concurrent.TimeUnit.SECONDS))
            val third = access(browsers[2], csrf = csrfs[2])
            assertEquals("busy, try again: not another worker stuck on HA", 503, third.status)
            assertEquals("All panels' Sign out shares the slots", 503, browsers[2].post(ManageServer.HA_FORGET, mapOf("csrf" to csrfs[2])).status)
            val check = f.Browser().get(ManageApi.SETTINGS, mapOf("authorization" to "Bearer OTHER-PANELS-TOKEN"))
            assertEquals("and so does another panel's token check", 503, check.status)
            assertTrue(f.server.keepsHaSignIn(f.sessions.list(f.haBase).first { it.csrf == csrfs[2] }.id))
        } finally {
            held.countDown()
            slow.forEach { it.join(10_000) }
        }
        assertTrue("both renewals finished", slow.none { it.isAlive })
        assertFalse("they were held until released", gateTimedOut.get())
        assertEquals("both admitted renewals got their token", mapOf(0 to 200, 1 to 200), answers.toMap())
        f.duringRefresh = null
        assertEquals(200, access(browsers[2], csrf = csrfs[2]).status)
    }

    @Test fun aRevokeThatFailsInASweepWaitsForTheNextOne() {
        f.Browser().signInWithHa(remember = false)
        f.now += 13L * 3600 * 1000
        f.revokeWorks = false
        f.server.sweep()
        assertEquals("two tries, then queued for a later pass, not two more at once", 2, f.revoked.size)
        f.server.sweep()
        assertEquals(4, f.revoked.size)
    }

    @Test fun aSessionThatEndsWhileARenewalFailsGetsSignInNotTryAgain() {
        val b = signedIn()
        val id = sessionId()
        f.refreshAnswer = HaGateway.Tokens.Failed("unreachable", unreachable = true)
        f.duringRefresh = { f.sessions.revoke(id) }
        val r = access(b)
        assertEquals(401, r.status)
        assertTrue(r.text().contains(ManageServer.MANAGE_ENDED))
    }

    @Test fun aSweepEndsNewlyEndedSessionsFirstAndRetriesAFewAtATime() {
        f.revokeWorks = false
        repeat(ManageServer.RETRIES_PER_SWEEP + 2) {
            val b = signedIn()
            assertEquals(502, b.post(ManageServer.HA_FORGET, mapOf("csrf" to b.csrf())).status)
        }
        f.Browser().signInWithHa(remember = false)
        val ended = sessionId()
        f.now += 13L * 3600 * 1000
        f.revoked.clear()
        f.server.sweep()
        assertFalse("the newly ended one was tried", f.server.keepsHaSignIn(ended))
        assertEquals("it, then a few queued ones, two tries each", 2 * (1 + ManageServer.RETRIES_PER_SWEEP), f.revoked.size)
    }

    @Test fun theSweepReadsTheSessionsWithoutEndingANewAddresssOnes() {
        signedIn()
        val (_, other) = f.sessions.create("Alex", SignedInWith.HOME_ASSISTANT, "Safari on Mac", true, "http://192.0.2.11:8123")
        // The sweep read the old address; a session for the new one was made meanwhile. The sweep mustn't end it.
        f.server.sweep()
        assertTrue(other.id in f.sessions.liveIds())
    }

    @Test fun aRevokeThatFailsAfterTheStopGoesToTheLastCleanup() {
        val b = signedIn()
        val csrf = b.csrf()
        f.revokeWorks = false
        assertEquals(502, b.post(ManageServer.HA_FORGET, mapOf("csrf" to csrf)).status)
        val started = java.util.concurrent.CountDownLatch(1)
        val gate = java.util.concurrent.CountDownLatch(1)
        f.revokeStarted = started
        f.revokeGate = gate
        val sweeping = Thread { f.server.sweep() }.apply { start() }
        try {
            assertTrue(started.await(10, java.util.concurrent.TimeUnit.SECONDS))
            f.server.stop()
            assertEquals("nothing left to drain yet: the sweep holds it", 3, f.revoked.size)
            f.revokeGate = null
        } finally {
            gate.countDown()
            sweeping.join(10_000)
        }
        assertFalse(sweeping.isAlive)
        // HA still doesn't take it: the sweep's two tries, then the last cleanup's two, rather than nothing after the stop.
        assertEquals(6, f.revoked.size)
    }

    @Test fun allPanelsSignOutAfterAMoveSaysTheSignInWasLeftNotEnded() {
        // How many times one forget reads the address, the grant's own check last: measured on another browser.
        val dry = signedIn()
        val dryCsrf = dry.csrf()
        var reads = 0
        f.haBaseFn = { reads++; "http://192.0.2.10:8123" }
        assertEquals(200, dry.post(ManageServer.HA_FORGET, mapOf("csrf" to dryCsrf)).status)
        val before = reads
        f.revoked.clear()
        // The address moves after the request is let in, just before the grant is checked.
        val b = signedIn()
        val csrf = b.csrf()
        reads = 0
        f.haBaseFn = { if (++reads < before) "http://192.0.2.10:8123" else "http://192.0.2.11:8123" }
        val r = b.post(ManageServer.HA_FORGET, mapOf("csrf" to csrf))
        f.haBaseFn = null
        assertEquals(200, r.status)
        assertTrue("not revoked: the address moved", JSONObject(r.text()).optBoolean("left"))
        assertTrue("nothing sent to the old address", f.revoked.isEmpty())
        // The first answer lost, the page tries again: still left, not done.
        f.haBaseFn = { "http://192.0.2.10:8123" }
        val again = b.post(ManageServer.HA_FORGET, mapOf("csrf" to csrf))
        f.haBaseFn = null
        assertTrue("Try again still says it was left", JSONObject(again.text()).optBoolean("left"))
    }

    @Test fun theSecondTryDoesntGoToAnAddressThatMovedDuringTheFirst() {
        val b = signedIn()
        f.revokeWorks = false
        f.duringRevoke = { f.duringRevoke = null; f.haBase = "http://192.0.2.11:8123" }
        b.post("/manage/signout", mapOf("csrf" to b.csrf()))
        assertEquals("one try at the old address, not two", 1, f.revoked.size)
        assertTrue(f.events.any { it.contains("address changed") })
    }

    @Test fun aRefusedSignInIsAnsweredBeforeItsTokenIsRevoked() {
        f.user = HaUser("Sam", isAdmin = false)
        val later = ArrayList<() -> Unit>()
        f.deferred = later
        val r = f.Browser().signInWithHa()
        assertEquals(403, r.status)
        assertTrue("the refusal didn't wait for Home Assistant", f.revoked.isEmpty())
        f.deferred = null
        later.forEach { it() }
        assertEquals(listOf("REFRESH"), f.revoked)
    }

    @Test fun aGrantEndedWhileARenewalFailsGetsNoTryAgain() {
        val b = signedIn()
        val csrf = b.csrf()
        f.refreshAnswer = HaGateway.Tokens.Failed("unreachable", unreachable = true)
        f.duringRefresh = { f.duringRefresh = null; b.post(ManageServer.HA_FORGET, mapOf("csrf" to csrf)) }
        assertEquals("the sign-in is over: Continue, not Try again", 404, access(b, csrf = csrf).status)
    }

    @Test fun aRevokeHaDoesntTakeAsThePageStopsIsInTheLog() {
        f.Browser().signInWithHa(remember = false)
        f.revokeWorks = false
        f.server.stop()
        assertEquals(2, f.revoked.size)
        assertTrue(f.events.any { it.contains("as the page stopped") })
    }

    @Test fun aSignInThatFinishesAfterTheStopIsEndedToo() {
        val b = f.Browser()
        b.get("/")
        val start = b.post("/manage/ha", mapOf("next" to "/"))
        val state = dev.glassworks.web.HttpServer.parseQuery(start.headers["Location"]!!.substringAfter('?'))["state"]!!
        f.server.stop()
        b.get("/manage/callback?code=CODE&state=$state", mapOf("sec-fetch-site" to "cross-site"))
        assertEquals(listOf("REFRESH"), f.revoked)
        assertFalse(f.server.keepsHaSignIn(sessionId()))
    }

    @Test fun theSweepTriesAgainAnEndHomeAssistantDidntTake() {
        val b = signedIn()
        f.revokeWorks = false
        b.post("/manage/signout", mapOf("csrf" to b.csrf()))
        assertEquals(2, f.revoked.size)
        f.revokeWorks = true
        f.server.sweep()
        assertEquals(3, f.revoked.size)
        f.server.sweep()
        assertEquals("done once taken", 3, f.revoked.size)
    }

    @Test fun aNewHomeAssistantAddressDropsItWithoutSendingItToTheOldOne() {
        signedIn()
        val id = sessionId()
        f.haBase = "http://192.0.2.11:8123"
        f.server.sweep()
        assertTrue("the old address may be someone else now", f.revoked.isEmpty())
        assertTrue(f.events.any { it.contains("address changed") && !it.contains("REFRESH") })
        assertFalse(f.server.keepsHaSignIn(id))
        assertEquals("marked as left while the session lives", 1, f.server.leftMarks())
        f.now += 31L * 24 * 3600 * 1000
        f.server.sweep()
        assertEquals("the mark goes with the session", 0, f.server.leftMarks())
    }

    @Test fun aSignInHomeAssistantNoLongerTakesIsDroppedButAnOutageIsNot() {
        val b = signedIn()
        f.refreshAnswer = HaGateway.Tokens.Failed("unreachable", unreachable = true)
        assertEquals(503, access(b).status)
        assertTrue(f.server.keepsHaSignIn(sessionId()))
        f.refreshAnswer = HaGateway.Tokens.Failed("server_error")
        assertEquals("a 5xx from HA or a proxy is an outage too", 503, access(b).status)
        assertTrue(f.server.keepsHaSignIn(sessionId()))
        f.refreshAnswer = HaGateway.Tokens.Failed("invalid_grant", refused = true)
        assertEquals(404, access(b).status)
        assertFalse(f.server.keepsHaSignIn(sessionId()))
    }

    @Test fun aSessionThatRunsOutHasItsSignInEndedByTheSweepWithNoRequest() {
        f.Browser().signInWithHa(remember = false)
        val id = sessionId()
        f.now += 13L * 3600 * 1000 // past a session that isn't remembered (12 h)
        assertTrue("nothing ends it before the sweep", f.revoked.isEmpty())
        f.server.sweep()
        assertEquals(listOf("REFRESH"), f.revoked)
        assertFalse(f.server.keepsHaSignIn(id))
    }

    @Test fun noTokenInTheLogTheDiagnosticsOrAWarning() {
        val b = signedIn()
        access(b)
        // A revoke HA doesn't take, so there is a warning to look at.
        f.revokeWorks = false
        b.post(ManageServer.HA_FORGET, mapOf("csrf" to b.csrf()))
        assertTrue("a warning was written", f.warnings.isNotEmpty())
        f.revokeWorks = true
        for (e in f.events) f.log.append(LogEntry(f.now, LogEntry.Level.INFO, "Manage", e))
        val download = signedIn().get("/log/diagnostics.txt")
        assertEquals(200, download.status)
        assertTrue(download.headers["Content-Disposition"].orEmpty().startsWith("attachment"))
        val diagnostics = download.text()
        for (secret in listOf("REFRESH", "ACCESS-RENEWED", "ACCESS")) {
            assertTrue(secret, f.events.none { secret in it })
            assertFalse(secret, secret in diagnostics)
            assertTrue(secret, f.warnings.none { secret in it })
        }
    }

    // ------------------------------------------------------------------ across an app restart

    /** [f]'s files under a new server, as after an app restart, with [b]'s cookies in a browser there. */
    private fun restarted(b: ManageFixture.Browser): Pair<ManageFixture, ManageFixture.Browser> {
        val next = ManageFixture(dir = f.dir)
        return next to next.Browser().also { it.cookies.putAll(b.cookies) }
    }

    private val reboot = "/action/reboot"

    @Test fun aRememberedAdministratorIsStillConfirmedAfterTheAppRestarts() {
        val before = signedIn()
        f.server.stop()
        assertTrue("the stop leaves it for the next start", f.revoked.isEmpty())
        val (g, b) = restarted(before)
        assertEquals("asks Home Assistant, then its own question", 200, b.post(reboot, mapOf("csrf" to b.csrf())).status)
        assertEquals(listOf("REFRESH"), g.refreshed)
        assertTrue("All panels needs no Continue either", b.get(ManagePages.PANELS).text().contains("data-ha-signin=\"1\""))
    }

    @Test fun someoneWhoStoppedBeingAnAdministratorIsRefusedAfterARestartToo() {
        val (g, b) = restarted(signedIn())
        g.user = HaUser("Alex", isAdmin = false)
        assertEquals(403, b.post(reboot, mapOf("csrf" to b.csrf())).status)
        assertTrue(g.ran.isEmpty())
    }

    @Test fun theFileAloneDoesntHoldTheSignIn() {
        val b = signedIn()
        val file = java.io.File(f.dir, "sessions.json").readText()
        assertFalse(file.contains("REFRESH"))
        val s = f.sessions.list(f.haBase).single()
        assertEquals("its own cookie opens it", "REFRESH", f.sessions.unseal(b.cookies[ManageServer.SESSION]!!)!!.refreshToken)
        assertFalse(s.toString().contains(s.sealed!!))
    }

    @Test fun aBrowserThatIsntRememberedLeavesNothingBehind() {
        f.Browser().signInWithHa(remember = false)
        assertEquals(null, f.sessions.list(f.haBase).single().sealed)
        f.server.stop()
        assertEquals(listOf("REFRESH"), f.revoked)
    }

    @Test fun aSignOutStillBeingAnsweredAsTheAppStopsEndsItInHomeAssistant() {
        val b = signedIn()
        val csrf = b.csrf()
        f.server.stop()
        assertTrue(f.revoked.isEmpty())
        b.post("/manage/signout", mapOf("csrf" to csrf))
        assertEquals(listOf("REFRESH"), f.revoked)
    }

    @Test fun oneThatCouldntBeSavedEndsWithTheApp() {
        val blocked = java.io.File(f.dir, "sessions.json.tmp").apply { assertTrue(mkdirs()) }
        signedIn()
        f.server.stop()
        assertEquals("no restart would find it", listOf("REFRESH"), f.revoked)
        assertTrue(blocked.isDirectory)
    }

    @Test fun oneThatCouldBeSavedLaterStaysForTheRestart() {
        val blocked = java.io.File(f.dir, "sessions.json.tmp").apply { assertTrue(mkdirs()) }
        val before = signedIn()
        assertTrue(blocked.delete())
        f.server.stop()
        assertTrue(f.revoked.isEmpty())
        val (_, b) = restarted(before)
        assertEquals(200, b.post(reboot, mapOf("csrf" to b.csrf())).status)
    }

    @Test fun oneSavedBeforeStaysWhenALaterWriteFails() {
        val first = signedIn()
        val blocked = java.io.File(f.dir, "sessions.json.tmp").apply { assertTrue(mkdirs()) }
        f.now += 2 * 3600_000L
        assertEquals("its last use can't be saved", 200, first.get("/").status)
        signedIn()
        f.server.stop()
        assertEquals("only the second browser's, which no restart would find", listOf("REFRESH"), f.revoked)
        assertTrue(blocked.delete())
        val (_, b) = restarted(first)
        assertEquals(200, b.post(reboot, mapOf("csrf" to b.csrf())).status)
    }

    @Test fun aSignInEndedInHomeAssistantDoesntComeBackAfterARestart() {
        val b = signedIn()
        assertEquals(200, b.post(ManageServer.HA_FORGET, mapOf("csrf" to b.csrf())).status)
        assertFalse("nor with the next request", b.get(ManagePages.PANELS).text().contains("data-ha-signin=\"1\""))
        val (g, after) = restarted(b)
        assertEquals(403, after.post(reboot, mapOf("csrf" to after.csrf())).status)
        assertTrue(g.refreshed.isEmpty())
    }

    @Test fun oneHomeAssistantRefusesDoesntComeBackEither() {
        val b = signedIn()
        f.refreshAnswer = HaGateway.Tokens.Failed("invalid_grant", refused = true)
        assertEquals(404, access(b).status)
        assertEquals(null, f.sessions.list(f.haBase).single().sealed)
        assertFalse(f.server.keepsHaSignIn(sessionId()))
    }

    @Test fun oneRefusedWhenAnActionAsksIsDroppedToo() {
        val (g, b) = restarted(signedIn())
        g.refreshAnswer = HaGateway.Tokens.Failed("invalid_grant", refused = true)
        assertEquals(403, b.post(reboot, mapOf("csrf" to b.csrf())).status)
        assertEquals(null, g.sessions.list(g.haBase).single().sealed)
        assertTrue("All panels asks for Continue", b.get(ManagePages.PANELS).text().contains("data-ha-signin=\"\""))
        b.post(reboot, mapOf("csrf" to b.csrf()))
        assertEquals("not asked with again", listOf("REFRESH"), g.refreshed)
    }

    @Test fun signingInFromAllPanelsIsKeptAcrossARestartToo() {
        val b = signedIn()
        b.post(ManageServer.HA_FORGET, mapOf("csrf" to b.csrf()))
        assertEquals(200, b.post(ManageServer.HA_KEEP, mapOf("csrf" to b.csrf(), "refresh" to "REFRESH-2")).status)
        val (g, after) = restarted(b)
        assertEquals(200, after.post(reboot, mapOf("csrf" to after.csrf())).status)
        assertEquals(listOf("REFRESH-2"), g.refreshed)
    }

    @Test fun continuingWithHomeAssistantTakesTheOldSessionsPlace() {
        val b = f.Browser().also { it.cookies[ManageServer.SESSION] = f.sessions.create("Alex", SignedInWith.HOME_ASSISTANT, "Safari on Mac", true, f.haBase).first }
        val asked = b.post(reboot, mapOf("csrf" to b.csrf()))
        assertEquals(403, asked.status)
        assertTrue(asked.text().contains("needs to confirm it's you") && asked.text().contains("action=\"/manage/ha\""))
        assertTrue("signed in all the while", b.get("/").text().contains("name=\"csrf\""))
        b.signInWithHa()
        assertEquals("one session, not two", 1, f.sessions.list(f.haBase).size)
        assertEquals(200, b.post(reboot, mapOf("csrf" to b.csrf())).status)
    }
}

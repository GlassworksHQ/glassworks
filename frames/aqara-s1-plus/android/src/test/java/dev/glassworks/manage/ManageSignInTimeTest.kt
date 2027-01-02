/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * How long the panel has an administrator's Home Assistant sign-in: in memory, for [ManageServer.KEEP_MS], and never on
 * disk. What 1.3.0-beta.2 left there goes when its browser comes back. Home Assistant's last yes outlives an app restart
 * for the rest of its five minutes, and All panels brings back the sign-in it was using.
 */
class ManageSignInTimeTest {
    private val f = ManageFixture()
    private val file = File(f.dir, "sessions.json")
    private val reboot = "/action/reboot"
    private val hour = 3600_000L

    private fun signedIn(remember: Boolean = true) = f.Browser().also { it.signInWithHa(remember) }
    private fun ManageFixture.sessionId() = sessions.list(haBase).first().id
    private fun ManageFixture.Browser.reboots() = post(reboot, mapOf("csrf" to csrf()))
    private fun ManageFixture.Browser.access() = post(ManageServer.HA_ACCESS, mapOf("csrf" to csrf()))
    private fun ManageFixture.Browser.keep(vararg form: Pair<String, String>) = post(ManageServer.HA_KEEP, mapOf("csrf" to csrf(), *form))
    private fun dev.glassworks.web.HttpResponse.json() = JSONObject(text())
    private fun dev.glassworks.web.HttpResponse.asksToContinue() = status == 403 && text().contains("needs to confirm it's you")

    /** [f]'s files under a new server, as after an app restart [afterMs] later, with [b]'s cookies in a browser there. */
    private fun restarted(b: ManageFixture.Browser, afterMs: Long = 10_000): Pair<ManageFixture, ManageFixture.Browser> {
        val next = ManageFixture(dir = f.dir)
        next.monoMs = f.monoMs + afterMs
        next.now = f.now + afterMs
        return next to next.Browser().also { it.cookies.putAll(b.cookies) }
    }

    // ------------------------------------------------------------------ twelve hours, in memory

    @Test fun itsKeptForTwelveHoursAndThenEndedInHomeAssistant() {
        assertEquals(12 * hour, ManageServer.KEEP_MS)
        val b = signedIn()
        f.monoMs += 12 * hour - 1
        f.server.sweep()
        assertEquals("still there", 200, b.reboots().status)
        assertTrue(f.revoked.isEmpty())
        f.monoMs += 1
        f.server.sweep()
        assertEquals(listOf("REFRESH"), f.revoked)
        assertFalse(f.server.keepsHaSignIn(f.sessionId()))
        assertTrue("signed in to Manage all the while", b.get("/").text().contains("name=\"csrf\""))
        assertTrue(b.reboots().asksToContinue())
    }

    @Test fun pastItsTimeItsNotUsedEvenBeforeTheSweep() {
        val b = signedIn()
        f.monoMs += 12 * hour
        assertTrue(b.reboots().asksToContinue())
        assertTrue("nothing asked with it", f.refreshed.isEmpty())
    }

    @Test fun aYesNeverOutlivesTheSignInItCameFrom() {
        val b = signedIn()
        f.monoMs += 12 * hour - 60_000
        assertEquals(200, b.reboots().status)
        f.monoMs += 60_000
        assertTrue(b.reboots().asksToContinue())
        val (g, after) = restarted(b, afterMs = 0)
        assertTrue("nor through a restart", after.reboots().asksToContinue())
        assertTrue(g.ran.isEmpty())
    }

    @Test fun allPanelsGetsATokenThatLastsNoLongerThanTheSignIn() {
        val b = signedIn()
        f.monoMs += 12 * hour - 20 * 60_000
        assertEquals("twenty minutes, not the thirty Home Assistant gives", 1200, b.access().json().getInt("expires_in"))
        f.monoMs += 10 * 60_000
        assertEquals("too little left to start anything with", 404, b.access().status)
        assertEquals(listOf("REFRESH"), f.revoked)
    }

    @Test fun aTabsOwnAndAHandoffsLastNoLongerEither() {
        val tab = f.Browser().also { it.cookies[ManageServer.SESSION] = f.sessions.create(null, SignedInWith.PANEL_CODE, "Safari on Mac", true, f.haBase).first }
        assertEquals(200, tab.keep("refresh" to "TAB-REFRESH").status)
        val other = f.Browser()
        other.post(ManageServer.HANDOFF, mapOf("token" to "ACCESS", "next" to "/"), mapOf("origin" to "http://192.0.2.41:8099"))
        f.monoMs += 12 * hour
        f.server.sweep()
        assertEquals(listOf("TAB-REFRESH"), f.revoked)
        assertEquals(listOf("LONG-LIVED"), f.endedLongLived)
    }

    @Test fun nothingOfHomeAssistantsIsWrittenDown() {
        val b = signedIn()
        b.reboots()
        b.access()
        b.post(ManageServer.HA_FORGET, mapOf("csrf" to b.csrf()))
        b.keep("refresh" to "TAB-REFRESH")
        val all = f.dir.walkTopDown().filter { it.isFile }.associate { it.name to it.readText() }
        assertTrue(all.containsKey("sessions.json"))
        for ((name, text) in all) for (secret in listOf("REFRESH", "ACCESS", "sealed")) assertFalse("$secret in $name", secret in text)
    }

    @Test fun aStopEndsEveryOneInHomeAssistant() {
        signedIn()
        f.server.stop()
        assertEquals("a remembered browser's too: nothing would bring it back", listOf("REFRESH"), f.revoked)
    }

    @Test fun aRestartEndsThemOnItsOwnThread() {
        signedIn()
        f.deferred = ArrayList()
        assertTrue(f.server.keepsAnySignIn())
        f.server.stopNow()
        assertEquals("done by the time the app goes", listOf("REFRESH"), f.revoked)
        assertFalse(f.server.keepsAnySignIn())
    }

    // ------------------------------------------------------------------ what 1.3.0-beta.2 left on disk

    /** A sign-in as 1.3.0-beta.2 sealed it for [cookie] and [id] (its KeptSeal), in the sessions file. */
    private fun beta2(b: ManageFixture.Browser, id: String = f.sessionId(), ageMs: Long = hour) {
        val cookie = b.cookies[ManageServer.SESSION]!!
        val iv = ByteArray(12) { it.toByte() }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        val key = MessageDigest.getInstance("SHA-256").digest("glassworks.manage.kept-sign-in.v1:$cookie".toByteArray())
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        c.updateAAD(id.toByteArray())
        val plain = JSONObject().put("ha", "http://192.0.2.10:8123").put("client", "http://192.0.2.40:8099/").put("refresh", "BETA-REFRESH").toString()
        val sealed = (iv + c.doFinal(plain.toByteArray())).joinToString("") { "%02x".format(it) }
        val all = JSONArray(file.readText())
        for (i in 0 until all.length()) all.getJSONObject(i).let { if (it.getString("id") == id) it.put("sealed", sealed).put("created", f.now - ageMs) }
        file.writeText(all.toString())
    }

    private fun remembered() = f.Browser().also { it.cookies[ManageServer.SESSION] = f.sessions.create("Alex", SignedInWith.HOME_ASSISTANT, "Safari on Mac", true, f.haBase).first }

    @Test fun beta2sCopyServesForTheRestOfItsTimeOnceItsBrowserIsBack() {
        val before = remembered()
        beta2(before, ageMs = hour)
        val (g, b) = restarted(before, afterMs = 0)
        assertTrue("there until its browser comes", "sealed" in file.readText())
        b.get("/")
        assertFalse("then gone from the disk", "sealed" in file.readText())
        assertEquals("no login", 200, b.reboots().status)
        assertEquals(listOf("BETA-REFRESH"), g.refreshed)
        g.monoMs += 11 * hour
        g.server.sweep()
        assertEquals("twelve hours from when it was made", listOf("BETA-REFRESH"), g.revoked)
    }

    @Test fun anOlderOneIsEndedInHomeAssistantInstead() {
        val before = remembered()
        beta2(before, ageMs = 12 * hour)
        val (g, b) = restarted(before, afterMs = 0)
        assertTrue("still signed in to Manage", b.get("/").text().contains("name=\"csrf\""))
        assertFalse("sealed" in file.readText())
        assertEquals(listOf("BETA-REFRESH"), g.revoked)
        assertTrue(b.reboots().asksToContinue())
        assertTrue(g.refreshed.isEmpty())
    }

    @Test fun oneHomeAssistantDidntEndIsTriedAgain() {
        val before = remembered()
        beta2(before, ageMs = 20 * hour)
        val (g, b) = restarted(before, afterMs = 0)
        g.revokeWorks = false
        b.get("/")
        val tries = g.revoked.size
        g.revokeWorks = true
        g.server.sweep()
        assertEquals(tries + 1, g.revoked.size)
    }

    @Test fun oneWhoseBrowserStaysAwayGoesWithItsSession() {
        val away = remembered()
        beta2(away)
        val (g, _) = restarted(away, afterMs = 0)
        g.Browser(remote = "192.0.2.79").signInWithHa()
        assertTrue("kept through other browsers' sign-ins", "sealed" in file.readText())
        g.now += 30 * 24 * hour
        g.server.sweep()
        assertFalse("sealed" in file.readText())
    }

    @Test fun oneThatRanOutWhileThePanelWasOffIsGoneAtTheStart() {
        val away = remembered()
        beta2(away)
        ManageFixture(dir = f.dir) // not run out yet: it stays
        assertTrue("sealed" in file.readText())
        SessionStore(file, clock = { f.now + 31 * 24 * hour })
        assertFalse("sealed" in file.readText())
    }

    @Test fun oneThatDoesntOpenIsDeletedToo() {
        val before = remembered()
        beta2(before)
        file.writeText(file.readText().replace(Regex("\"sealed\":\"[0-9a-f]{4}"), "\"sealed\":\"ffff"))
        val (g, b) = restarted(before, afterMs = 0)
        b.get("/")
        assertFalse("sealed" in file.readText())
        assertTrue(b.reboots().asksToContinue())
        assertTrue(g.revoked.isEmpty())
    }

    @Test fun anotherBrowserNeverOpensIt() {
        val before = remembered()
        beta2(before)
        val (g, _) = restarted(before, afterMs = 0)
        val other = g.Browser().also { it.cookies[ManageServer.SESSION] = "x".repeat(43) }
        other.get("/")
        assertTrue("sealed" in file.readText())
        assertTrue(g.refreshed.isEmpty() && g.revoked.isEmpty())
    }

    // ------------------------------------------------------------------ Home Assistant's last yes, over an app restart

    @Test fun theLastYesHoldsOverARestartForTheRestOfItsFiveMinutes() {
        val before = signedIn()
        assertEquals(200, before.reboots().status)
        f.monoMs += 60_000
        val (g, b) = restarted(before)
        assertEquals("asks its own question, not Home Assistant", 200, b.reboots().status)
        assertTrue(g.refreshed.isEmpty() && g.userChecks.isEmpty())
        g.monoMs = ManageServer.CONFIRM_MS - 1
        assertEquals(200, b.reboots().status)
        g.monoMs = ManageServer.CONFIRM_MS
        assertTrue("five minutes from the yes, not from the restart", b.reboots().asksToContinue())
    }

    @Test fun aSecondRestartGivesItNoMoreTime() {
        val before = signedIn()
        before.reboots()
        val (g, b) = restarted(before, afterMs = 120_000)
        assertEquals(200, b.reboots().status)
        val last = ManageFixture(dir = g.dir).also { it.monoMs = ManageServer.CONFIRM_MS; it.now = g.now }
        val c = last.Browser().also { it.cookies.putAll(b.cookies) }
        assertTrue(c.reboots().asksToContinue())
    }

    @Test fun noYesSurvivesThePanelsOwnRestart() {
        val before = signedIn()
        before.reboots()
        for (start in listOf(8, null)) {
            val (g, b) = restarted(before, afterMs = 0)
            g.boot = start
            assertTrue("start $start", b.reboots().asksToContinue())
        }
        // The clock began anew: a yes from "later" is no yes.
        f.monoMs = 100_000
        before.reboots()
        val (g, b) = restarted(before)
        g.monoMs = 50_000
        assertTrue(b.reboots().asksToContinue())
    }

    @Test fun aPanelThatCantTellItsStartsWritesNoYes() {
        f.boot = null
        signedIn().reboots()
        assertFalse("\"yes\"" in file.readText())
    }

    @Test fun noYesSurvivesANo() {
        val before = signedIn()
        before.reboots()
        // A fresh question inside the five minutes, and Home Assistant no longer has the sign-in.
        f.refreshAnswer = HaGateway.Tokens.Failed("invalid_grant", refused = true)
        assertTrue(before.post("/security/clients/create", token(before)).asksToContinue())
        assertTrue("not here", before.reboots().asksToContinue())
        assertTrue("nor after a restart", restarted(before).second.reboots().asksToContinue())
    }

    @Test fun aSignOutOfAllPanelsForgetsTheYesToo() {
        val before = signedIn()
        before.reboots()
        before.post(ManageServer.HA_FORGET, mapOf("csrf" to before.csrf()))
        assertTrue(before.reboots().asksToContinue())
        assertTrue(restarted(before).second.reboots().asksToContinue())
    }

    private fun token(b: ManageFixture.Browser) =
        mapOf("csrf" to b.csrf(), "service" to "manage-api", "name" to "Script", "scope.diagnostics" to "1")

    @Test fun tokensAndClientsAlwaysAskHomeAssistantAfresh() {
        val before = signedIn()
        before.reboots()
        val (g, b) = restarted(before)
        assertEquals("the yes is there", 200, b.reboots().status)
        assertTrue(b.post("/security/clients/create", token(b)).asksToContinue())
        assertTrue(b.post("/security/clients/approve", mapOf("csrf" to b.csrf(), "id" to "any")).asksToContinue())
        assertTrue(g.clients.list(g.haBase).isEmpty())
    }

    // ------------------------------------------------------------------ no administrator any more

    @Test fun someoneWhoIsNoAdministratorAnyMoreIsSignedOut() {
        val b = signedIn()
        val other = f.Browser(remote = "192.0.2.79").also { it.signInWithHa() }
        f.user = HaUser("Alex", isAdmin = false)
        val r = b.reboots()
        assertEquals(403, r.status)
        assertTrue(r.text().contains("administrator") && r.text().contains("action=\"/manage/ha\""))
        assertNull("its cookie too", b.cookies[ManageServer.SESSION])
        assertEquals("this browser's session only", 1, f.sessions.list(f.haBase).size)
        assertEquals("and its sign-in, in Home Assistant", listOf("REFRESH"), f.revoked)
        assertTrue(f.ran.isEmpty())
        assertTrue(other.get("/").text().contains("name=\"csrf\""))
        assertFalse("gone after a restart too", restarted(b).first.sessions.list(f.haBase).size > 1)
    }

    @Test fun anOutageSignsNobodyOut() {
        val b = signedIn()
        f.refreshAnswer = HaGateway.Tokens.Failed("no answer", unreachable = true)
        assertEquals(403, b.reboots().status)
        assertEquals(1, f.sessions.list(f.haBase).size)
        assertTrue(f.revoked.isEmpty())
    }

    // ------------------------------------------------------------------ All panels, over the restart of its own panel

    private val bearer = mapOf("authorization" to "Bearer ACCESS-RENEWED", "origin" to "http://192.0.2.40:8099")

    @Test fun theSignInAllPanelsIsUsingSurvivesTheRestartAndComesBack() {
        val before = signedIn()
        val got = before.access().json()
        f.monoMs += 90_000
        assertEquals("All panels at work", 200, before.get(ManageFleet.HEALTH, bearer).status)
        f.monoMs += 90_000
        f.server.stopNow()
        assertTrue("its token still works for the panels it's busy with", f.revoked.isEmpty())

        val (g, b) = restarted(before)
        assertEquals("the panel takes it as before", 200, b.get(ManageFleet.HEALTH, bearer).status)
        val holds = b.keep("holds" to "1").json()
        assertFalse(holds.getBoolean("kept"))
        assertFalse("another start", holds.getString("run") == got.getString("run"))
        assertEquals(200, b.keep("access" to "ACCESS-RENEWED", "left" to "1500").status)
        assertTrue(b.keep("holds" to "1").json().getBoolean("kept"))
        assertEquals("other tabs get it", "ACCESS-RENEWED", b.access().json().getString("access_token"))
        g.monoMs += ManageServer.CONFIRM_MS
        assertEquals("and actions ask with it", 200, b.reboots().status)
        assertTrue("there's nothing to renew it with", g.refreshed.isEmpty())
        g.monoMs += 1500_000 - 2 * 60_000 - ManageServer.CONFIRM_MS
        g.server.sweep()
        assertEquals("ended while Home Assistant still takes it", listOf("ACCESS-RENEWED"), g.endedLongLived)
    }

    @Test fun oneAllPanelsIsntUsingIsEndedBeforeTheRestart() {
        val b = signedIn()
        b.access()
        f.monoMs += ManageServer.IN_USE_MS
        f.server.stopNow()
        assertEquals(listOf("REFRESH"), f.revoked)
    }

    @Test fun whatAllPanelsBringsBackIsCheckedLikeAnyOther() {
        val b = signedIn()
        b.post(ManageServer.HA_FORGET, mapOf("csrf" to b.csrf()))
        assertEquals("without the form token", 403, b.post(ManageServer.HA_KEEP, mapOf("access" to "A", "left" to "900")).status)
        assertEquals("from another site", 403, b.post(ManageServer.HA_KEEP, mapOf("csrf" to b.csrf(), "access" to "A", "left" to "900"), mapOf("origin" to "http://evil.example")).status)
        f.refusedTokens += "REFUSED"
        assertEquals("one Home Assistant doesn't take", 403, b.keep("access" to "REFUSED", "left" to "900").status)
        f.user = HaUser("Sam", isAdmin = false)
        assertEquals("administrators only", 403, b.keep("access" to "A", "left" to "900").status)
        f.user = HaUser("Sam", isAdmin = true)
        assertEquals("and this browser's own person", 403, b.keep("access" to "A", "left" to "900").status)
        assertFalse(f.server.keepsHaSignIn(f.sessionId()))
        f.user = HaUser("Alex", isAdmin = true)
        assertEquals(200, b.keep("access" to "A", "left" to "999999999").status)
        f.monoMs += 30 * 60_000
        f.server.sweep()
        assertEquals("never longer than an access token lasts", listOf("A"), f.endedLongLived)
        for (secret in listOf("\"A\"", "REFUSED")) assertTrue(f.events.none { secret in it })
    }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Sensitive actions on the Manage page (#33): for a Home Assistant administrator they re-verify admin status with Home
 * Assistant (and ask their confirmation dialog where set) with no on-panel code; for an offline panel-code session they
 * still require the code the panel shows then, after any confirmation dialog.
 */
class ManageCodeActionsTest {
    private val runs = ArrayList<String>()
    private val allow = SettingsItem.Action("Allow setup over the network", { "" }, "Allow", needsCode = true) { d -> runs += "allow"; d(null) }
    private val reset = SettingsItem.Action("Reset the panel", { "" }, "Reset",
        confirm = SettingsItem.Confirm("Reset the panel?", "This clears every setting. It keeps Wi-Fi.", "Reset the panel"), needsCode = true) { d -> runs += "reset"; d(null) }
    private val plain = SettingsItem.Action("Check the radio", { "" }, "Check") { d -> runs += "plain"; d(null) }
    private val creds = SettingsItem.SignIn("Stream sign-in", { false }, { "" }) { _, d -> runs += "signin"; d(null) }
    private val section = SettingsSection(ManagePages.SECURITY, "Security", listOf(allow, reset, plain, creds))

    private val f = ManageFixture().also { f -> f.statusFn = { f.status.copy(sections = f.status.sections + section) } }
    private val b = f.Browser().also { it.signInWithHa() }
    private val csrf = b.csrf()

    private fun withCode(): ManageFixture.Browser = f.Browser(remote = "192.0.2.78").also { c ->
        c.get("/")
        c.post("/manage/code", mapOf("next" to "/"))
        c.post("/manage/code", mapOf("next" to "/", "code" to f.shown.last()!!.code))
        f.now += 31_000
    }

    private fun key(item: SettingsItem) = SettingsChange.changeable(section).first { it.second === item }.first
    private fun form(item: SettingsItem, extra: Map<String, String> = emptyMap(), token: String = csrf) =
        mapOf("csrf" to token, "section" to section.id, "key" to key(item), "value" to SettingsItem.Action.RUN) + extra
    private fun wrong(code: String) = ((code.toInt() + 1) % 1_000_000).toString().padStart(6, '0')

    @Test fun anAdministratorRunsNeedsCodeActionsWithoutAPanelCode() {
        val ok = b.post("/settings", form(allow))
        assertEquals(303, ok.status)
        assertEquals("/security", ok.headers["Location"])
        assertEquals(listOf("allow"), runs)
        assertTrue("no panel code shown for HA admin", f.shown.isEmpty())

        val question = b.post("/settings", form(reset))
        assertEquals(200, question.status)
        assertTrue("the question on the Security page", question.text().contains("Reset the panel?") && question.text().contains("It keeps Wi-Fi."))
        assertTrue("over the signed-in browsers", question.text().contains("Signed-in browsers"))
        assertTrue("no code shown", f.shown.isEmpty())
        assertEquals(listOf("allow"), runs)

        val done = b.post("/settings", form(reset, mapOf("answer" to question.answer()!!)))
        assertEquals(303, done.status)
        assertEquals(listOf("allow", "reset"), runs)
        assertTrue("still no code shown", f.shown.isEmpty())
    }

    @Test fun aStaleOrDemotedHaSessionIsRefusedForSensitiveActions() {
        // A session with no Home Assistant sign-in left to ask with: Continue is right there, no sign-out first.
        val old = f.Browser().also { it.cookies[ManageServer.SESSION] = f.sessions.create("Alex", SignedInWith.HOME_ASSISTANT, "Safari on Mac", true, f.haBase).first }
        val stale = old.post("/settings", form(allow, token = old.csrf()))
        assertEquals(403, stale.status)
        assertTrue(stale.text().contains("needs to confirm it's you") && stale.text().contains("action=\"/manage/ha\""))
        assertTrue("and back to this page after", stale.text().contains("name=\"next\" value=\"/${section.id}\""))
        val staleCreds = old.post("/settings", mapOf("csrf" to old.csrf(), "section" to section.id, "key" to key(creds), "user" to "u", "password" to "p"))
        assertEquals(403, staleCreds.status)
        assertEquals(emptyList<String>(), runs)

        // Demoted admin once the 5-minute confirmation expires.
        assertEquals(303, b.post("/settings", form(allow)).status)
        f.user = HaUser("Alex", isAdmin = false)
        f.monoMs += ManageServer.CONFIRM_MS + 1
        val demoted = b.post("/settings", form(reset))
        assertEquals(403, demoted.status)
        assertTrue(demoted.text().contains("isn&#39;t a Home Assistant administrator") || demoted.text().contains("isn't a Home Assistant administrator"))
        assertEquals(listOf("allow"), runs)
    }

    @Test fun anHaOutageRefusesSensitiveActionsWithoutEndingRemoteControl() {
        f.remoteAllowed = true
        assertEquals(200, b.post(ManageRemote.START, mapOf("csrf" to csrf)).status)
        assertEquals("Alex", f.banner)
        f.refreshAnswer = HaGateway.Tokens.Failed("no answer", unreachable = true)
        // Step in 10 s increments so remote control stays alive past CONFIRM_MS and enters its outage bridge.
        repeat((ManageServer.CONFIRM_MS / 10_000).toInt() + 1) {
            f.monoMs += 10_000
            assertEquals(200, b.post(ManageRemote.PICTURE, mapOf("csrf" to csrf, "live" to "1")).status)
        }
        // A sensitive action does NOT reuse remote control's outage extension, and does NOT end control.
        val r = b.post("/settings", form(allow))
        assertEquals(403, r.status)
        assertTrue(r.text().contains("couldn&#39;t check with Home Assistant") || r.text().contains("couldn't check with Home Assistant"))
        assertEquals("remote control stays active", "Alex", f.banner)
        assertEquals(emptyList<String>(), runs)
    }

    @Test fun anOfflineCodeSessionStillNeedsTheCodeThePanelShows() {
        val c = withCode()
        val cCsrf = c.csrf()
        val asked = c.post("/settings", form(allow, token = cCsrf))
        assertEquals(200, asked.status)
        assertTrue("the code dialog", asked.text().contains("Enter the code shown on the panel"))
        assertTrue("it says what for", asked.text().contains("Allow setup over the network requires someone at the panel."))
        val shown = f.shown.last()!!
        assertEquals("the panel names the action", "Allow setup over the network", shown.label)
        assertEquals("nothing ran yet", emptyList<String>(), runs)

        val answer = asked.answer()!!
        val bad = c.post("/settings", form(allow, mapOf("answer" to answer, "code" to wrong(shown.code)), token = cCsrf))
        assertEquals(401, bad.status)
        assertTrue(bad.text().contains("That's not the code. 4 tries left."))
        assertEquals(emptyList<String>(), runs)

        val ok = c.post("/settings", form(allow, mapOf("answer" to bad.answer()!!, "code" to shown.code), token = cCsrf))
        assertEquals(303, ok.status)
        assertEquals("/security", ok.headers["Location"])
        assertEquals(listOf("allow"), runs)
        assertNull("the panel hides the code once used", f.shown.last())
    }

    @Test fun theRightCodeWithoutTheDialogsAnswerRunsNothing() {
        val c = withCode()
        val cCsrf = c.csrf()
        c.post("/settings", form(allow, token = cCsrf))
        val code = f.shown.last()!!.code
        assertEquals("no answer: the dialog again", 200, c.post("/settings", form(allow, mapOf("code" to code), token = cCsrf)).status)
        assertEquals("a made-up answer: the dialog again", 200, c.post("/settings", form(allow, mapOf("answer" to "forged", "code" to code), token = cCsrf)).status)
        assertEquals(emptyList<String>(), runs)
    }

    @Test fun aCodeForAnotherActionOrForSigningInDoesntRunThisOne() {
        val c = withCode()
        val cCsrf = c.csrf()
        val forAllow = c.post("/settings", form(allow, token = cCsrf)).answer()!!
        f.now += 31_000
        c.post("/settings", form(reset, mapOf("answer" to c.post("/settings", form(reset, token = cCsrf)).answer()!!), token = cCsrf))
        val resetCode = f.shown.last()!!.code
        val refused = c.post("/settings", form(allow, mapOf("answer" to forAllow, "code" to resetCode), token = cCsrf))
        assertEquals("the reset's code isn't Allow's", 401, refused.status)

        f.now += 31_000
        f.Browser(remote = "192.0.2.79").post("/manage/code", mapOf("next" to "/"))
        val signInCode = f.shown.last()!!.code
        assertEquals("a sign-in code isn't Allow's", 401, c.post("/settings", form(allow, mapOf("answer" to refused.answer()!!, "code" to signInCode), token = cCsrf)).status)
        assertEquals(emptyList<String>(), runs)
    }

    @Test fun theResetAsksItsQuestionFirstThenTheCodeForACodeSession() {
        val c = withCode()
        val cCsrf = c.csrf()
        val shownBefore = f.shown.size
        val question = c.post("/settings", form(reset, token = cCsrf))
        assertEquals(200, question.status)
        assertTrue("the question on the Security page", question.text().contains("Reset the panel?") && question.text().contains("It keeps Wi-Fi."))
        assertTrue("over the signed-in browsers", question.text().contains("Signed-in browsers"))
        assertEquals("no code yet", shownBefore, f.shown.size)

        val asked = c.post("/settings", form(reset, mapOf("answer" to question.answer()!!), token = cCsrf))
        assertTrue("then the code", asked.text().contains("Enter the code shown on the panel"))
        assertTrue("its button is the reset's, with a rose dot", asked.text().contains("""class="pill primary danger" type="submit">Reset the panel<"""))
        assertTrue("the page behind it can't be reached", asked.text().contains("<div class=\"dim\" inert>"))
        assertEquals(emptyList<String>(), runs)

        assertEquals(303, c.post("/settings", form(reset, mapOf("answer" to asked.answer()!!, "code" to f.shown.last()!!.code), token = cCsrf)).status)
        assertEquals(listOf("reset"), runs)
    }

    @Test fun whenThePanelCantShowACodeNothingRunsForACodeSession() {
        val c = withCode()
        val cCsrf = c.csrf()
        f.code.canDisplay = { false }
        val r = c.post("/settings", form(allow, token = cCsrf))
        assertEquals(503, r.status)
        assertTrue(r.text().contains("The panel can't show a code right now. Allow setup over the network needs it."))
        assertEquals(emptyList<String>(), runs)
        assertTrue(f.events.any { it.contains("refused, the panel can't show a code") })
    }

    @Test fun anActionWithoutTheFlagRunsAsBefore() {
        assertEquals(303, b.post("/settings", form(plain)).status)
        assertEquals(listOf("plain"), runs)
        assertTrue("no code", f.shown.isEmpty())
    }

    @Test fun theSecurityPageDrawsTheSectionsRowsAfterTheBrowsers() {
        val page = b.get("/security").text()
        val browsers = page.indexOf("Signed-in browsers")
        assertTrue(browsers > 0)
        for (t in listOf("Allow setup over the network", "Reset the panel")) assertTrue(t, page.indexOf(t) > browsers)
        val links = { p: String -> Regex("""href="/security"""").findAll(p).count() }
        val without = f.statusFn
        f.statusFn = null
        assertEquals("the nav lists Security as before, not again under Panel", links(b.get("/security").text()), links(page))
        f.statusFn = without
    }

    @Test fun signOutAllEndsEveryBrowser() {
        val other = f.Browser(remote = "192.0.2.78").also { it.signInWithHa() }
        assertEquals(2, f.sessions.list(f.haBase).size)
        assertTrue(f.server.signOutAll())
        assertTrue(f.sessions.list(f.haBase).isEmpty())
        for (x in listOf(b, other)) assertFalse("signed out", x.get("/security").text().contains("Signed-in browsers"))
    }
}

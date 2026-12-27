/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.app.Application
import android.content.Context
import dev.glassworks.KioskPrefs
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.settings.CoreSettings
import dev.glassworks.settings.MenuFixture
import dev.glassworks.settings.PinLock
import dev.glassworks.web.HttpResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The settings PIN on the Manage page: after the panel's code, and changed on the Security page. Made-up PINs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ManagePinTest {
    private val app = RuntimeEnvironment.getApplication()
    private var uptime = 1_000_000L
    private val log = ArrayList<String>()
    private val lock = PinLock(app.getSharedPreferences("kiosk", Context.MODE_PRIVATE), home = { f.haBase }, log = { log += it }, elapsed = { uptime })
    private val f: ManageFixture by lazy { ManageFixture(pin = lock) }

    init {
        f.statusFn = { f.status.copy(sections = f.status.sections + security()) }
    }

    private fun security(): SettingsSection = CoreSettings(KioskPrefs(app), "1.2", { "" }, null, SettingsItem.Link("", ""), hardware = MenuFixture.S1_HARDWARE, pin = lock)
        .sections().values.single { it.id == CoreSettings.SECURITY }

    private val HttpResponse.asksPin get() = text().contains("name=\"pin\"")
    private fun ManageFixture.Browser.signedIn() = get("/about").text().contains("/manage/signout")

    /** Asks for the panel's code and types it. */
    private fun ManageFixture.Browser.code(next: String = "/about", remember: Boolean = false): HttpResponse {
        val form = mapOf("next" to next) + if (remember) mapOf("remember" to "1") else emptyMap()
        f.now += 31_000 // another browser's code may be up
        post("/manage/code", form)
        return post("/manage/code", form + ("code" to f.shown.last()!!.code))
    }

    private fun ManageFixture.Browser.pin(pin: String) = post("/manage/code", mapOf("next" to "/about", "pin" to pin))
    private fun ManageFixture.Browser.change(form: Map<String, String>) =
        post("/settings", mapOf("csrf" to csrf(), "section" to CoreSettings.SECURITY, "key" to "Settings PIN") + form)

    private fun codeBrowser() = f.Browser().also { it.code(); if (lock.isSet) it.pin("2580"); assertTrue(it.signedIn()) }
    private fun admin() = f.Browser().also { it.signInWithHa() }

    // ------------------------------------------------------------------ signing in with the code

    @Test fun withoutAPinTheCodeIsEnough() {
        val b = f.Browser()
        assertEquals("/about", b.code().headers["Location"])
        assertTrue(b.signedIn())
    }

    @Test fun theCodeThenThePinSignIn() {
        lock.set("2580")
        val b = f.Browser()
        val r = b.code(remember = true)
        assertEquals("/manage/code?next=%2Fabout&remember=1", r.headers["Location"])
        assertNull("no session yet", b.cookies[ManageServer.SESSION])
        assertFalse(b.signedIn())
        val page = b.get(r.headers["Location"]!!)
        assertTrue(page.asksPin)
        assertFalse(page.text().contains("name=\"code\""))
        val wrong = b.pin("1111")
        assertEquals(401, wrong.status)
        assertTrue(wrong.text().contains("Wrong PIN. 4 tries left."))
        assertFalse(b.signedIn())
        val ok = b.post("/manage/code", mapOf("next" to "/about", "remember" to "1", "pin" to "2580"))
        assertEquals("/about", ok.headers["Location"])
        assertTrue("remembered", ok.headers["Set-Cookie"]!!.contains("Max-Age=${30L * 24 * 3600}"))
        assertTrue(b.signedIn())
        assertTrue(f.events.toString(), f.events.any { it.startsWith("A browser signed in with the panel's code and the PIN") })
    }

    @Test fun noStepCanBeSkippedOrReplayed() {
        lock.set("2580")
        val b = f.Browser()
        b.get("/")
        assertFalse("the PIN without the code", b.pin("2580").status == 303)
        b.post("/manage/code", mapOf("next" to "/"))
        val code = f.shown.last()!!.code
        assertFalse("nor with a code shown but not typed", b.pin("2580").status == 303)
        assertEquals("nor both at once, skipping the code's check", 401, b.post("/manage/code", mapOf("code" to "x", "pin" to "2580")).status)
        assertFalse(b.signedIn())

        b.post("/manage/code", mapOf("next" to "/", "code" to code))
        val other = f.Browser()
        assertEquals("another browser can't take the step", 401, other.pin("2580").status)
        assertFalse(other.signedIn())
        assertEquals("the code typed again", 401, b.post("/manage/code", mapOf("next" to "/", "code" to code)).status)
        assertFalse(b.signedIn())

        val pre = b.cookies[ManageServer.PRE]!!
        assertEquals(303, b.pin("2580").status)
        val replay = f.Browser().also { it.cookies[ManageServer.PRE] = pre }
        assertEquals("the step is used up", 401, replay.pin("2580").status)
        assertFalse(replay.signedIn())
    }

    @Test fun theStepRunsOutAndANewCodeStartsOver() {
        lock.set("2580")
        val b = f.Browser()
        b.code()
        f.monoMs += 5 * 60_000L
        assertEquals(401, b.pin("2580").status)
        b.code()
        f.now += 31_000
        b.post("/manage/code", mapOf("next" to "/")) // shows another code
        assertEquals("the earlier code no longer counts", 401, b.pin("2580").status)
        assertFalse(b.signedIn())
    }

    @Test fun aPinSetBetweenTheStepsIsAskedFor() {
        val b = f.Browser()
        b.post("/manage/code", mapOf("next" to "/"))
        lock.set("2580")
        b.post("/manage/code", mapOf("next" to "/", "code" to f.shown.last()!!.code))
        assertFalse(b.signedIn())
        lock.set("1470", "Alex")
        assertEquals(401, b.pin("2580").status)
        lock.clear("Alex")
        assertEquals("nothing left to ask", 303, b.pin("").status)
        assertTrue(b.signedIn())
    }

    @Test fun theWaitIsOneForThePanelAndThePage() {
        lock.set("2580")
        val b = f.Browser()
        b.code()
        repeat(2) { lock.check("1111") } // at the panel
        assertTrue(b.pin("1111").text().contains("Wrong PIN. 2 tries left."))
        b.pin("1111")
        val fifth = b.pin("1111")
        assertEquals(429, fifth.status)
        assertTrue(fifth.text().contains("Too many wrong PINs. Try again in 30 seconds."))
        assertTrue("the panel waits too", lock.waitMs() > 0)
        assertEquals("the right one waits as well", 429, b.pin("2580").status)
        assertTrue("and the page says so", b.get("/manage/code").text().contains("Try again in 30 seconds."))
        uptime += 30_000
        assertEquals(303, b.pin("2580").status)
        assertTrue(b.signedIn())
    }

    @Test fun homeAssistantIsNeverAskedForIt() {
        lock.set("2580")
        val b = f.Browser()
        assertFalse(b.signInWithHa(next = "/about").asksPin)
        assertTrue(b.signedIn())
    }

    // ------------------------------------------------------------------ browsers already signed in

    @Test fun settingThePinEndsTheCodesSessionsButNotHomeAssistants() {
        val code = codeBrowser()
        val remembered = f.Browser().also { it.code(remember = true) }
        val ha = admin()
        lock.set("2580")
        assertTrue("one row left", f.sessions.list(f.haBase).all { it.with == SignedInWith.HOME_ASSISTANT })
        assertFalse(code.signedIn())
        assertFalse(remembered.signedIn())
        assertTrue(ha.signedIn())
        val restarted = SessionStore(java.io.File(f.dir, "sessions.json"), clock = { f.now }, pin = { lock.id })
        assertNull("not after a restart either", restarted.lookup(remembered.cookies[ManageServer.SESSION], f.haBase))
        lock.clear("Alex")
        assertFalse("nor when the PIN goes again", code.signedIn())
    }

    /** Remembered, then the PIN was set while the page's file wasn't read: it ends when it is. */
    @Test fun aRememberedSessionFromBeforeThePinEndsAtTheNextStart() {
        val b = f.Browser().also { it.code(remember = true) }
        val cookie = b.cookies[ManageServer.SESSION]
        lock.set("2580")
        val restarted = SessionStore(java.io.File(f.dir, "sessions.json"), clock = { f.now }, pin = { lock.id })
        assertTrue(restarted.liveIds().isEmpty())
        assertNull(restarted.lookup(cookie, f.haBase))
    }

    @Test fun aSessionThatGaveThePinOutlivesARestart() {
        lock.set("2580")
        val b = f.Browser().also { it.code(remember = true) }
        b.post("/manage/code", mapOf("next" to "/", "remember" to "1", "pin" to "2580"))
        val restarted = SessionStore(java.io.File(f.dir, "sessions.json"), clock = { f.now }, pin = { lock.id })
        assertNotNull(restarted.lookup(b.cookies[ManageServer.SESSION], f.haBase))
    }

    // ------------------------------------------------------------------ the Security page

    @Test fun theBrowserThatSetsItStaysSignedIn() {
        val b = codeBrowser()
        val other = codeBrowser()
        val dialog = b.get("/security?edit=Settings+PIN").text()
        assertFalse("none to give yet", dialog.contains("name=\"current\""))
        assertEquals("/security", b.change(mapOf("password" to "2580", "again" to "2580")).headers["Location"])
        assertEquals(PinLock.Check.Ok, lock.check("2580"))
        assertTrue(b.signedIn())
        assertFalse(other.signedIn())
        assertEquals("The settings PIN was set by Code sign-in", log.single())
    }

    @Test fun aCodeBrowserNeedsTheCurrentPin() {
        lock.set("2580")
        val b = codeBrowser()
        assertTrue(b.get("/security?edit=Settings+PIN").text().contains("name=\"current\""))
        val new = mapOf("password" to "1470", "again" to "1470")
        for (r in listOf(b.change(new), b.change(new + ("current" to "1111")), b.change(mapOf("clear" to "1")))) {
            assertEquals(422, r.status)
            assertTrue(r.text().contains("Wrong PIN."))
            assertFalse("not sent back", r.text().contains("1470"))
        }
        assertEquals("a slip in the new one costs no try", 422, b.change(mapOf("password" to "1470", "again" to "1471", "current" to "1111")).status)
        assertEquals(PinLock.Check.Wrong(1), lock.check("0000"))
        assertEquals("/security", b.change(new + ("current" to "2580")).headers["Location"])
        assertTrue(b.signedIn())
        assertEquals(PinLock.Check.Ok, lock.check("1470"))
        assertEquals("/security", b.change(mapOf("clear" to "1", "current" to "1470")).headers["Location"])
        assertFalse(lock.isSet)
        assertTrue(b.signedIn())
    }

    @Test fun anAdministratorNeedsNoCurrentPinAlsoDuringAWait() {
        lock.set("2580")
        val b = admin()
        repeat(5) { lock.check("1111") }
        val dialog = b.get("/security?edit=Settings+PIN").text()
        assertFalse(dialog.contains("name=\"current\""))
        assertTrue(dialog.contains("you don&#39;t need the current PIN") || dialog.contains("you don't need the current PIN"))
        assertEquals("/security", b.change(mapOf("password" to "1470", "again" to "1470")).headers["Location"])
        assertEquals(PinLock.Check.Ok, lock.check("1470"))
        assertEquals("/security", b.change(mapOf("clear" to "1")).headers["Location"])
        assertFalse(lock.isSet)
        assertEquals("The settings PIN was changed by Alex", log[log.size - 2])
        assertEquals("The settings PIN was turned off by Alex", log.last())
    }

    @Test fun aStaleOrDemotedHaSessionCantChangeOrClearThePin() {
        lock.set("2580")
        val stale = f.Browser().also { it.cookies[ManageServer.SESSION] = f.sessions.create("Alex", SignedInWith.HOME_ASSISTANT, "Safari on Mac", true, f.haBase).first }
        assertEquals(403, stale.change(mapOf("clear" to "1")).status)
        assertTrue(lock.isSet)
        val b = admin()
        f.user = HaUser("Alex", isAdmin = false)
        assertEquals(403, b.change(mapOf("clear" to "1")).status)
        assertTrue(lock.isSet)
    }

    @Test fun fleetSetupActionsRespectThePinTrustedHome() {
        lock.set("2580")
        val headers = mapOf("authorization" to "Bearer ACCESS", "origin" to "http://192.0.2.41:8099")
        assertEquals(200, f.Browser().post(ManageFleet.ACTION, mapOf("action" to ManageFleet.OPEN_SETUP), headers).status)
        assertEquals(200, f.Browser().post(ManageFleet.ACTION, mapOf("action" to ManageFleet.CLOSE_SETUP), headers).status)
        assertEquals(listOf("open-setup", "close-setup"), f.ran)
        // If HA's address moved away from the PIN's trusted home, the API refuses open-setup/close-setup.
        f.haBase = "http://192.0.2.66:8123"
        assertTrue(f.Browser().post(ManageFleet.ACTION, mapOf("action" to ManageFleet.OPEN_SETUP), headers).status >= 400)
        assertEquals(2, f.ran.size)
    }

    /** Someone pointed the panel at a Home Assistant of their own (the setup page, or one that announces itself): it opens nothing. */
    @Test fun anotherHomeAssistantGetsNobodyAroundThePin() {
        val before = admin()
        lock.set("2580")
        val home = f.haBase
        f.haBase = "http://192.0.2.66:8123"
        val page = f.Browser().get("/").text()
        assertFalse("no Home Assistant sign-in is offered", page.contains("Continue with Home Assistant"))
        assertTrue("and it says why", page.contains("the one this panel&#39;s PIN was set with") || page.contains("the one this panel's PIN was set with"))
        assertFalse(f.Browser().also { runCatching { it.signInWithHa() } }.signedIn())
        assertFalse(before.signedIn())
        val api = mapOf("authorization" to "Bearer ACCESS", "origin" to "http://192.0.2.41:8099")
        assertTrue(f.Browser().get(ManageApi.SETTINGS, api).status >= 400)
        assertTrue("nothing was asked of it", f.userChecks.none { "192.0.2.66" in it })
        assertTrue("the PIN is still the owner's", lock.isSet && lock.check("2580") == PinLock.Check.Ok)
        val code = f.Browser().also { it.code(); assertTrue(it.get("/manage/code?next=%2Fabout").text().contains("can&#39;t change it until") || it.get("/manage/code?next=%2Fabout").text().contains("can't change it until")); it.pin("2580") }
        assertTrue("the code and the PIN still sign in", code.signedIn())
        f.haBase = home
        assertTrue(admin().signedIn())
    }

    @Test fun aBadPinSaysWhy() {
        val b = admin()
        assertTrue(b.change(mapOf("password" to "12", "again" to "12")).text().contains("Use 4 to 8 digits."))
        assertTrue(b.change(mapOf("password" to "2580", "again" to "2581")).text().contains("The two PINs didn"))
        assertTrue(b.change(emptyMap()).text().contains("Use 4 to 8 digits."))
        assertFalse(lock.isSet)
    }

    /** Only the PIN's own dialog changes it: not a form without this page's token, nor the API other panels use. */
    @Test fun nothingElseChangesIt() {
        lock.set("2580")
        val b = admin()
        b.post("/settings", mapOf("section" to CoreSettings.SECURITY, "key" to "Settings PIN", "clear" to "1"))
        assertTrue(lock.isSet)
        val api = b.post("/manage/api/settings", mapOf("section" to CoreSettings.SECURITY, "key" to "Settings PIN", "value" to "1470", "clear" to "1"),
            mapOf("authorization" to "Bearer ACCESS"))
        assertEquals(422, api.status)
        assertEquals(PinLock.Check.Ok, lock.check("2580"))
    }

    @Test fun thePinIsInNoListPageOrLogLine() {
        val b = admin()
        b.change(mapOf("password" to "86427531", "again" to "86427531"))
        val code = f.Browser().also { it.code(); it.pin("97531864"); it.pin("86427531") }
        assertTrue(code.signedIn())
        val status = f.host.status()
        val api = ManageApi.settings(status).toString()
        val backup = SettingsBackup.of(status, 0).write()
        assertFalse("the API doesn't list it", api.contains("Settings PIN"))
        assertFalse("nor a backup", backup.contains("Settings PIN"))
        val pages = listOf("/security", "/security?edit=Settings+PIN", "/log", "/log/diagnostics.txt", "/backup", "/panels").map { b.get(it).text() }
        for (text in listOf(api, backup, log.toString(), f.events.toString()) + pages) for (pin in listOf("86427531", "97531864")) assertFalse(text.contains(pin))
        assertTrue(b.get("/security").text().contains("Settings PIN"))
    }

    /** The pages as the server answers them, to render at desktop and phone width: `-Ps1MockupDir=<dir>`. */
    @Test fun mockups() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", System.getProperty("s1.mockupDir") != null)
        val out = java.io.File(System.getProperty("s1.mockupDir")!!, "manage").apply { mkdirs() }
        fun save(name: String, r: HttpResponse) = java.io.File(out, "pin-$name.html").writeBytes(r.body)
        val ha = admin()
        save("security-off", ha.get("/security"))
        save("security-set", ha.get("/security?edit=Settings+PIN"))
        lock.set("2580")
        save("security-on", ha.get("/security"))
        save("change-admin", ha.get("/security?edit=Settings+PIN"))
        val b = f.Browser()
        b.code()
        save("sign-in", b.get("/manage/code"))
        save("sign-in-wrong", b.pin("1111"))
        b.pin("2580")
        save("change-code", b.get("/security?edit=Settings+PIN"))
        repeat(5) { lock.check("1111") }
        val waits = f.Browser()
        waits.code()
        save("sign-in-wait", waits.get("/manage/code"))
    }
}

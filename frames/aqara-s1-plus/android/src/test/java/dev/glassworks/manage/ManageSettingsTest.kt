/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.PaneState
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.ui.Mockup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #242: the Manage page changes the panel's settings through their own saves, with the panel's checks and #178's guards. */
class ManageSettingsTest {
    private var address = "http://homeassistant.local:8123"
    private var range = 1.2f
    private var idle = 120
    private var radioOn = true
    private var hide = true
    private val f = ManageFixture()

    init {
        val screen = SettingsSection("screen", "Screen", listOf(
            SettingsItem.Text("Home Assistant", "Found automatically", SettingsItem.TextKind.ADDRESS, { address }, restartsApp = true) { v, d -> address = v; d(null) },
            SettingsItem.Switch("Full screen", "Hide Home Assistant's header and sidebar", { hide }) { v, d -> hide = v; d(null) },
            SettingsItem.Slider("Presence range", { range }, 0f, 2.5f, 0.1f, { "Up to $it m" }) { v, d -> range = v; d(null) },
            SettingsItem.Duration("Turn off when idle", { idle }, listOf(30, 60, 120, 0), { "After $it s" }) { v, d -> idle = v; d(null) },
        ))
        val radio = SettingsSection("radio", "Radio", listOf(SettingsItem.Note { "The radio's page" }), heading = "Zigbee / Thread radio",
            master = SettingsItem.Switch("Zigbee / Thread radio", "", { radioOn },
                confirm = { on -> if (on) null else SettingsItem.Confirm("Turn the radio off?", "Zigbee devices stop.", "Turn off") }) { v, d -> radioOn = v; d(null) })
        f.statusFn = {
            f.status.copy(
                panes = listOf(paneRow("radio", radio)),
                sections = listOf(screen, radio),
            )
        }
    }

    private fun signedIn() = f.Browser().also { it.signInWithHa() }

    private fun form(b: ManageFixture.Browser, section: String, key: String, vararg more: Pair<String, String>) =
        mapOf("csrf" to b.csrf(), "section" to section, "key" to key) + more

    @Test fun aChangeGoesThroughTheItemsOwnSaveOnTheMainThread() {
        val b = signedIn()
        val r = b.post("/settings", form(b, "screen", "Turn off when idle", "value" to "60"))
        assertEquals(303, r.status)
        assertEquals("/screen", r.headers["Location"])
        assertEquals(60, idle)
        assertEquals(1, f.onMainCalls)
        assertTrue(f.events.any { it == "Alex changed Screen › Turn off when idle" })
        assertTrue("the page shows the new value", b.get("/screen").text().contains("After 60 s"))
    }

    @Test fun whatThePanelWouldntTakeTheBrowserCantSend() {
        val b = signedIn()
        val r = b.post("/settings", form(b, "screen", "Presence range", "value" to "9"))
        assertEquals(422, r.status)
        assertTrue(r.text().contains("Pick from 0 to 2.5."))
        assertEquals(1.2f, range)
        val d = b.post("/settings", form(b, "screen", "Turn off when idle", "value" to "45"))
        assertEquals(422, d.status)
        assertTrue("the choices' dialog stays open with why", d.text().contains("class=\"dlg\"") && d.text().contains(SettingsChange.PICK))
        assertEquals(120, idle)
    }

    @Test fun formsFromElsewhereOrWithoutTheTokenChangeNothing() {
        val b = signedIn()
        assertEquals(403, b.post("/settings", mapOf("section" to "screen", "key" to "Turn off when idle", "value" to "60")).status)
        assertEquals(403, b.post("/settings", form(b, "screen", "Turn off when idle", "value" to "60"), mapOf("origin" to "http://evil.example")).status)
        assertEquals(303, f.Browser().post("/settings", mapOf("section" to "screen", "key" to "Turn off when idle", "value" to "60")).status)
        assertEquals(120, idle)
        assertEquals(0, f.onMainCalls)
    }

    /** Maintainer, 2026-11-15: Manage has the panel's features; the sign-in is the only extra layer. */
    @Test fun aCodeSignInTurnsPanesOnAndOffAndIsAskedFirstAsOnThePanel() {
        val b = f.Browser()
        b.post("/manage/code", mapOf("next" to "/"))
        b.post("/manage/code", mapOf("next" to "/", "code" to f.shown.last()!!.code))
        val page = b.get("/radio").text()
        assertTrue("the switch, not locked", page.contains("role=\"switch\" aria-checked=\"true\" aria-label=\"Zigbee / Thread radio\"><i></i>"))
        val ask = b.post("/settings", form(b, "radio", "on", "value" to "off"))
        assertEquals(200, ask.status)
        assertTrue(ask.text().contains("Turn the radio off?"))
        assertTrue("asked, not done", radioOn)
        assertEquals(303, b.post("/settings", form(b, "radio", "on", "value" to "off", "answer" to ask.answer()!!)).status)
        assertFalse(radioOn)
        assertEquals(303, b.post("/settings", form(b, "screen", "Full screen", "value" to "off")).status)
        assertFalse(hide)
    }

    @Test fun aSwitchThatAsksOnThePanelAsksHereFirst() {
        val b = signedIn()
        val ask = b.post("/settings", form(b, "radio", "on", "value" to "off"))
        assertEquals(200, ask.status)
        assertTrue(ask.text().contains("Turn the radio off?") && ask.text().contains("Zigbee devices stop.") && ask.text().contains(">Turn off</button>"))
        assertTrue("asked, not done", radioOn)
        assertEquals(303, b.post("/settings", form(b, "radio", "on", "value" to "off", "answer" to ask.answer()!!)).status)
        assertFalse(radioOn)
        assertTrue("on doesn't ask", b.post("/settings", form(b, "radio", "on", "value" to "on")).status == 303 && radioOn)
    }

    /**
     * #269 verifier: the question is more than a page. A form that says `confirmed=1` without the dialog's
     * one-shot answer gets the question; an answer works once, for its own change and session only.
     */
    @Test fun onlyTheDialogsOwnAnswerConfirmsAndOnlyOnce() {
        val b = signedIn()
        val direct = b.post("/settings", form(b, "radio", "on", "value" to "off", "confirmed" to "1"))
        assertEquals("confirmed=1 alone is no answer", 200, direct.status)
        assertTrue(direct.text().contains("Turn the radio off?"))
        assertTrue(radioOn)
        assertEquals("a made-up answer asks again", 200, b.post("/settings", form(b, "radio", "on", "value" to "off", "answer" to "made-up")).status)
        assertTrue(radioOn)
        val other = signedIn()
        val theirs = other.post("/settings", form(other, "radio", "on", "value" to "off")).answer()!!
        assertEquals("another session's answer asks again", 200, b.post("/settings", form(b, "radio", "on", "value" to "off", "answer" to theirs)).status)
        assertTrue(radioOn)
        val mine = b.post("/settings", form(b, "radio", "on", "value" to "off")).answer()!!
        assertEquals(303, b.post("/settings", form(b, "radio", "on", "value" to "off", "answer" to mine)).status)
        assertFalse(radioOn)
        radioOn = true
        val replay = b.post("/settings", form(b, "radio", "on", "value" to "off", "answer" to mine))
        assertEquals("a replayed answer asks again", 200, replay.status)
        assertTrue("and changes nothing", radioOn)
    }

    @Test fun aChangeThatNeedsARestartOffersOne() {
        val b = signedIn()
        val r = b.post("/settings", form(b, "screen", "Home Assistant", "value" to "http://192.0.2.10:8123"))
        assertEquals("/screen?done=restart", r.headers["Location"])
        assertEquals("http://192.0.2.10:8123", address)
        val page = b.get("/screen?done=restart").text()
        assertTrue(page.contains(SettingsChange.RESTART_TEXT))
        assertTrue(page.contains("action=\"/action/restart\""))
    }

    /** A shard's port: typed, where a slider had 64,512 places. One with fewer steps stays a slider. */
    @Test fun aNumberWithTooManyStepsIsTyped() {
        var port = 8100f
        val page = SettingsSection("mcp", "MCP Server", listOf(
            SettingsItem.Slider("Port", { port }, 1024f, 65535f, 1f, { it.toInt().toString() }) { v, d -> port = v; d(null) },
            SettingsItem.Slider("Level", { 40f }, 0f, 100f, 1f, { "$it" }) { _, d -> d(null) }))
        f.statusFn = { f.status.copy(sections = listOf(page)) }
        val b = signedIn()
        val html = b.get("/mcp").text().also { Mockup.page("port", it) }
        assertTrue("type=\"number\" inputmode=\"numeric\" required name=\"value\" min=\"1024\" max=\"65535\" step=\"1\" value=\"8100\"" in html)
        assertEquals(1, html.split("type=\"range\"").size - 1)
        assertEquals(303, b.post("/settings", form(b, "mcp", "Port", "value" to "8101")).status)
        assertEquals(8101f, port)
        val r = b.post("/settings", form(b, "mcp", "Port", "value" to "80"))
        assertEquals(422, r.status)
        assertTrue("Pick from 1024 to 65535." in r.text())
        assertEquals(8101f, port)
    }

    @Test fun aFailedTextKeepsWhatWasTypedAndThePageBehindIsInert() {
        val zoom = SettingsSection("dashboard", "Dashboard", listOf(
            SettingsItem.Text("Zoom", "Auto", SettingsItem.TextKind.DECIMAL, { "1.5" }) { _, d -> d(null) }))
        f.statusFn = { f.status.copy(sections = listOf(zoom)) }
        val b = signedIn()
        val r = b.post("/settings", form(b, "dashboard", "Zoom", "value" to "1.2.5"))
        assertEquals(422, r.status)
        val page = r.text().also { Mockup.page("edit-problem", it) }
        assertTrue("what was typed, not the stored value", page.contains("name=\"value\" value=\"1.2.5\""))
        assertTrue(page.contains("role=\"dialog\" aria-modal=\"true\" aria-labelledby=\"dlg-t\""))
        assertTrue(page.contains("<aside class=\"side\" inert>") && page.contains("<main class=\"main\" id=\"main\" tabindex=\"-1\" inert>"))
        assertFalse("no dialog, nothing inert", b.get("/dashboard").text().contains(" inert>"))
    }

    /**
     * #252: the camera stream's sign-in. The password is write-only (maintainer, 2026-11-15): no page, no
     * route and no Log line has it after it is saved, and the old `/settings/reveal` is gone (404).
     */
    @Test fun aSignInsPasswordIsWriteOnlyAndNeverLogged() {
        val secret = "made-up-secret-7"
        var stored: Pair<String, String>? = "viewer" to secret
        val camera = SettingsSection("camera", "Camera", listOf(SettingsItem.Group("ONVIF stream", listOf(
            SettingsItem.SignIn("Sign-in", { stored != null }, { stored?.first }) { v, d ->
                stored = v?.let { (u, p) -> u to (p ?: stored!!.second) }; d(null)
            }))))
        f.statusFn = { f.status.copy(sections = listOf(camera)) }
        val key = "ONVIF stream/Sign-in"
        val b = signedIn()
        val pages = ArrayList<String>()
        fun post(path: String, vararg p: Pair<String, String>) = b.post(path, form(b, "camera", key, *p))
        pages += b.get("/camera").text()
        val dialog = b.get("/camera?edit=ONVIF+stream%2FSign-in").text().also { pages += it }
        assertTrue("an empty field for a new one", dialog.contains("type=\"password\" name=\"password\" value=\"\" placeholder=\"New password\""))
        // Under the field, where it wraps: in it, a phone cut it off.
        assertTrue("how to keep the one that's set", dialog.contains("aria-describedby=\"dlg-k\"></div><p class=\"wpl\" id=\"dlg-k\">Leave the password empty to keep the current one.</p>"))
        assertFalse("no Show", dialog.contains(">Show</button>") || dialog.contains("/settings/reveal"))
        for (r in listOf(post("/settings/reveal"), b.get("/settings/reveal"), b.get("/settings/reveal?section=camera&key=ONVIF+stream%2FSign-in"))) {
            assertEquals("the reveal route is gone", 404, r.status)
            pages += r.text()
        }

        pages += post("/settings", "user" to "view:er", "password" to "").also { assertEquals(422, it.status) }.text()
        assertEquals(303, post("/settings", "user" to "viewer2", "password" to "").status)
        assertEquals("an empty field keeps the password", "viewer2" to secret, stored)
        assertEquals(303, post("/settings", "user" to "viewer2", "password" to "made-up-new-8").status)
        assertEquals("viewer2" to "made-up-new-8", stored)
        pages += b.get("/camera").text()
        pages += b.get("/camera?edit=ONVIF+stream%2FSign-in").text()
        assertEquals(303, post("/settings", "clear" to "1").status)
        assertNull("Clear removes it", stored)
        assertFalse("none to keep", b.get("/camera?edit=ONVIF+stream%2FSign-in").text().contains("dlg-k\">"))
        for (p in pages) assertFalse("never on a page", p.contains(secret) || p.contains("made-up-new-8"))
        assertFalse("never in the Log", f.events.any { it.contains(secret) || it.contains("made-up-new-8") })
        assertTrue(f.events.contains("Alex set Camera › ONVIF stream › Sign-in") && f.events.contains("Alex cleared Camera › ONVIF stream › Sign-in"))
    }

    /** Enter submits a form's first submit button: in a sign-in's dialog that is Save, never Clear. */
    @Test fun enterInASignInsDialogSaves() {
        val camera = SettingsSection("camera", "Camera", listOf(SettingsItem.SignIn("Sign-in", { true }, { "viewer" }) { _, d -> d(null) }))
        f.statusFn = { f.status.copy(sections = listOf(camera)) }
        fun firstSubmit(page: String) = Regex("""<button[^>]*type="submit"[^>]*>""").find(page.substringAfter("<form class=\"dlg\""))!!.value
        val b = signedIn()
        val button = firstSubmit(b.get("/camera?edit=Sign-in").text())
        assertTrue(button, button.startsWith("<button class=\"dflt\" type=\"submit\""))
        assertFalse("no formaction or clear on the default", button.contains("formaction") || button.contains("name="))
        val code = f.Browser()
        code.post("/manage/code", mapOf("next" to "/"))
        code.post("/manage/code", mapOf("next" to "/", "code" to f.shown.last()!!.code))
        assertTrue(firstSubmit(code.get("/camera?edit=Sign-in").text()).startsWith("<button class=\"dflt\""))
    }

    @Test fun anItemThePageNoLongerHasChangesNothing() {
        val b = signedIn()
        assertEquals("/screen?done=gone", b.post("/settings", form(b, "screen", "Brightness", "value" to "on")).headers["Location"])
        assertEquals("/", b.post("/settings", form(b, "nope", "x", "value" to "on")).headers["Location"])
    }

    @Test fun aChangeThatTakesLongerSaysItIsStillApplying() {
        val slow = ManageFixture(saveWaitMs = 50)
        val held = SettingsSection("screen", "Screen", listOf(SettingsItem.Switch("Brightness", "", { false }) { _, _ -> }))
        slow.statusFn = { slow.status.copy(sections = listOf(held)) }
        val b = slow.Browser().also { it.signInWithHa() }
        val r = b.post("/settings", mapOf("csrf" to b.csrf(), "section" to "screen", "key" to "Brightness", "value" to "on"))
        assertEquals("/screen?done=pending", r.headers["Location"])
    }

    @Test fun editsOpenAsTheirSheetAndEscapeWhatTheyShow() {
        address = "http://\"homeassistant\".local:8123/<x>"
        val b = signedIn()
        val page = b.get("/screen?edit=Home+Assistant").text()
        assertTrue(page.contains("class=\"dlg\""))
        assertTrue(page.contains("value=\"http://&quot;homeassistant&quot;.local:8123/&lt;x&gt;\""))
        assertFalse(page.contains("<x>"))
        val sheet = b.get("/screen?edit=Turn+off+when+idle").text().also { Mockup.page("edit", it) }
        val list = sheet.substringAfter("class=\"dlg\"")
        assertEquals("the one it has is marked, and the keyboard starts there", listOf("120"), Regex("type=\"radio\" name=\"value\" value=\"([^\"]*)\" required checked autofocus>").findAll(list).map { it.groupValues[1] }.toList())
        assertEquals("every choice, one under the other", listOf("30", "60", "120", "0"), Regex("type=\"radio\" name=\"value\" value=\"([^\"]*)\"").findAll(list).map { it.groupValues[1] }.toList())
        assertTrue("a mark changes nothing until Save", list.contains("<button class=\"pill primary\" type=\"submit\">Save</button>"))
        assertTrue("nothing to type, so it stands low on a phone", sheet.contains("class=\"scrim low\""))
        assertFalse("a field stays clear of the phone's keyboard", page.contains("scrim low"))
        assertFalse("a switch has no sheet", b.get("/screen?edit=Full+screen").text().contains("class=\"dlg\""))
    }

    /** The page has no scripts, so a change loads it again: it opens where the slider is, and the next Tab is there. */
    @Test fun aSliderComesBackToItsPlace() {
        val b = signedIn()
        assertTrue(b.get("/screen").text().contains("<form class=\"row sl\" id=\"i-presence-range\""))
        assertEquals("/screen#i-presence-range", b.post("/settings", form(b, "screen", "Presence range", "value" to "1.5")).headers["Location"])
        assertEquals(1.5f, range, 0f)
    }

    @Test fun theFootEscapesAQuoteInTheName() {
        f.user = HaUser("Alex \"Al\" <b>", isAdmin = true)
        val page = signedIn().get("/").text()
        assertTrue(page.contains("title=\"Alex &quot;Al&quot; &lt;b&gt;\""))
        assertFalse(page.contains("<b>\""))
    }

    /** #253 verifier: the nav's Panel group is every core section in the model, not a fixed list. */
    @Test fun theNavListsTheModelsCoreSections() {
        val frame = SettingsSection("frame", "Frame", listOf(SettingsItem.Note { "The panel this app runs on." }))
        val radio = SettingsSection("radio", "Radio", listOf(SettingsItem.Note { "r" }))
        f.statusFn = { f.status.copy(panes = listOf(paneRow("radio", radio)), sections = listOf(frame, radio, SettingsSection("about", "About", listOf(SettingsItem.Note { "a" })))) }
        val nav = signedIn().get("/").text().substringAfter("<aside class=\"side\">").substringBefore("</aside>")
        val panel = nav.substringAfter("<p class=\"nh\">Panel</p>").substringBefore("<p class=\"nh\">")
        assertTrue("a core section the model has", panel.contains("href=\"/frame\""))
        assertFalse("a pane's section sits under Panes", panel.contains("href=\"/radio\""))
        assertFalse("About has its own page under System", panel.contains("href=\"/about\""))
    }

    @Test fun everyPaneHasItsDotAfterItsNameAndOffPanesFold() {
        // Maintainer 2026-11-15: the nav looks as the panel's sidebar does, a status dot at each pane's row end.
        f.statusFn = {
            f.status.copy(panes = listOf(
                PaneRow("assist", "Voice", PaneState(PaneState.Kind.RUNNING, "Wake word"), null),
                PaneRow("sendspin", "Music", PaneState(PaneState.Kind.OFF, "Turned off"), null),
                PaneRow("radio", "Radio", PaneState(PaneState.Kind.PROBLEM, "Failed"), null),
            ))
        }
        val page = signedIn().get("/").text()
        val nav = page.substringAfter("<aside class=\"side\">").substringBefore("</aside>")
        assertTrue(nav.contains("<span class=\"nt\">Voice</span><i class=\"dot ok\" role=\"img\" aria-label=\"status Running\"></i></a>"))
        assertTrue(nav.contains("<span class=\"nt\">Radio</span><i class=\"dot bad\" role=\"img\" aria-label=\"status Problem\"></i></a>"))
        val fold = nav.substringAfter("<details class=\"off\">")
        assertTrue(fold.startsWith("<summary>Off · 1</summary>"))
        assertTrue(fold.contains("<span class=\"nt\">Music</span><i class=\"dot off\" role=\"img\" aria-label=\"status Off\"></i></a>"))
    }

    private fun esc(s: String) = dev.glassworks.web.PageShell.esc(s)
}

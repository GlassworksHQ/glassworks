/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.PaneState
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Overview in Uplight (#4449): the lamp says how the panel is, and what to fix comes first. */
class ManageOverviewPageTest {
    private val f = ManageFixture()
    private val b by lazy { f.Browser().apply { signInWithHa() } }
    private fun page() = b.get("/").text().substringAfter("<main")
    private fun count(html: String, what: String) = html.split(what).size - 1
    private val down = Tile("Home Assistant", "Not connected", "homeassistant.local", Tile.Tone.PROBLEM, trouble = "Reconnecting to Home Assistant")

    private fun pane(id: String, state: PaneState) { f.status = f.status.copy(panes = f.status.panes.map { if (it.id == id) it.copy(state = state) else it }) }

    @Test fun allFineTheLampIsHighAndNoButtonIsWhite() {
        val html = page()
        assertTrue(html, html.contains("<h1>Everything's working</h1>"))
        assertTrue(html.contains("""<div class="lamp" style="--h:1">"""))
        assertEquals("one lamp a page", 1, count(html, "class=\"lamp"))
        assertFalse(html.contains("pill primary"))
        assertFalse(html.contains("class=\"alert\""))
        assertFalse("no scripts", html.contains("<script"))
    }

    @Test fun aProblemSinksTheLampAndItsFixIsTheOneWhiteButton() {
        pane("radio", PaneState(PaneState.Kind.PROBLEM, "ZHA disconnected"))
        val html = page()
        assertTrue(html, html.contains("<h1>Radio needs a look</h1>"))
        assertTrue(html.contains("""style="--h:.3""""))
        assertTrue(html.contains("<b>Radio</b><small>ZHA disconnected</small>"))
        assertEquals(1, count(html, "pill primary"))
        assertTrue(html.contains("""<a class="pill primary" href="/radio">Open settings</a>"""))
        assertTrue("before the lamp", html.indexOf("class=\"alert\"") < html.indexOf("class=\"wall\""))
        assertFalse("not all's well as well", html.substringBefore("class=\"wall\"").contains("dot ok"))
    }

    @Test fun whileThePanelIsOnItTheHeadlineSaysSo() {
        f.status = f.status.copy(tiles = listOf(down) + f.status.tiles.drop(1))
        val html = page()
        assertTrue(html, html.contains("<h1>Reconnecting to Home Assistant</h1>"))
        assertTrue(html.contains("<b>Home Assistant · Not connected</b><small>homeassistant.local</small>"))
        assertFalse("nothing to open, so no white button", html.contains("pill primary"))
    }

    @Test fun severalProblemsAreCountedAndEachIsShown() {
        f.status = f.status.copy(tiles = listOf(down) + f.status.tiles.drop(1))
        pane("radio", PaneState(PaneState.Kind.PROBLEM, "ZHA disconnected"))
        val html = page()
        assertTrue(html, html.contains("<h1>2 need a look</h1>"))
        assertEquals(2, count(html, "class=\"alert\""))
        // Home Assistant comes first and has nothing to open: the white button is the radio's.
        assertEquals(1, count(html, "pill primary"))
        assertTrue(html.contains("""<a class="pill primary" href="/radio">"""))
    }

    @Test fun theFirstProblemWithAPageHasTheWhiteButtonAndNoOther() {
        pane("radio", PaneState(PaneState.Kind.PROBLEM, "ZHA disconnected"))
        pane("assist", PaneState(PaneState.Kind.PROBLEM, "No microphone"))
        val both = page()
        assertEquals(1, count(both, "pill primary"))
        assertTrue(both.contains("""<a class="pill primary" href="/assist">""") && both.contains("""<a class="pill" href="/radio">"""))
    }

    @Test fun problemsWithNothingToOpenHaveNoWhiteButton() {
        f.status = f.status.copy(tiles = listOf(down, Tile("Wi-Fi", "Not connected", "", Tile.Tone.PROBLEM)) + f.status.tiles.drop(2))
        val html = page()
        assertEquals(2, count(html, "class=\"alert\""))
        assertEquals(0, count(html, "pill primary"))
    }

    @Test fun aSwitchThatAsksFirstAsksFromHereToo() {
        val saved = ArrayList<Boolean>()
        val radio = SettingsItem.Switch("Radio", "", { saved.lastOrNull() ?: true }, confirm = { on -> if (on) null else SettingsItem.Confirm("Turn the radio off?", "Zigbee devices stop responding.", "Turn off") }) { v, done -> saved += v; done(null) }
        f.status = f.status.copy(sections = f.status.sections.map { if (it.id == "radio") SettingsSection("radio", "Radio", it.items, master = radio) else it })
        val form = mapOf("csrf" to b.csrf(), "section" to "radio", "key" to dev.glassworks.pane.SettingsChange.MASTER, "value" to "off")
        val asked = b.post("/settings", form + ("from" to "overview"))
        assertEquals(200, asked.status)
        assertTrue(asked.text().contains("Turn the radio off?"))
        assertTrue("nothing changed yet", saved.isEmpty())
        val dialog = asked.text().substringAfter("role=\"dialog\"")
        assertTrue("the question remembers where it was asked", dialog.contains("""<input type="hidden" name="from" value="overview">"""))
        assertTrue("and so does Cancel", dialog.contains("""href="/#panes""""))
        val done = b.post("/settings", form + mapOf("answer" to asked.answer()!!, "from" to "overview"))
        assertEquals(listOf(false), saved)
        assertEquals("/#panes", done.headers["Location"])
        val own = b.post("/settings", form + ("from" to "//example.com")).text().substringAfter("role=\"dialog\"")
        assertFalse("only the one page", own.contains("name=\"from\"") || own.contains("example.com"))
    }

    @Test fun aPaneCarriesItsSwitchWhichComesBackHere() {
        var on = true
        val switch = SettingsItem.Switch("Voice", "Listens for its wake word", { on }) { v, done -> on = v; done(null) }
        f.status = f.status.copy(
            panes = f.status.panes.map { if (it.id == "assist") it.copy(sectionId = "assist") else it },
            sections = f.status.sections + SettingsSection("assist", "Voice", emptyList(), master = switch))
        val html = page()
        val voice = html.substringAfter("""<div class="pn on">""").substringBefore("""<div class="pn """)
        assertTrue(voice, voice.contains("""<a href="/assist">Voice</a>""") && voice.contains("""role="switch" aria-checked="true" aria-label="Voice""""))
        val r = b.post("/settings", mapOf("csrf" to b.csrf(), "section" to "assist", "key" to dev.glassworks.pane.SettingsChange.MASTER, "value" to "off", "from" to "overview"))
        assertEquals("/#panes", r.headers["Location"])
        assertFalse(on)
        val own = b.post("/settings", mapOf("csrf" to b.csrf(), "section" to "assist", "key" to dev.glassworks.pane.SettingsChange.MASTER, "value" to "on", "from" to "//example.com"))
        assertEquals("any other page is the pane's own", "/assist", own.headers["Location"])
    }

    @Test fun aPaneThatCantRunHasNoSwitchAndSaysWhatItNeeds() {
        f.status = f.status.copy(
            panes = f.status.panes.map { if (it.id == "wall-base") it.copy(sectionId = "wall-base") else it },
            sections = f.status.sections + SettingsSection("wall-base", "Wall base", emptyList(), master = SettingsItem.Switch("Wall base", "", { true }) { _, d -> d(null) }, unavailable = { "Needs the wall base attached" }))
        val base = page().substringAfter("""<div class="pn no">""").substringBefore("</small>")
        assertTrue(base, base.endsWith("Needs the wall base attached"))
        assertFalse(base.contains("role=\"switch\""))
        val html = page()
        assertTrue("on, but not working: no claim that everything does", html.contains("<h1>Running</h1>"))
        assertFalse("and nothing to fix", html.contains("class=\"alert\""))
    }

    /** Bluetooth off, say: the pane's status says it can't run, and its page has what turns it on. */
    @Test fun aPaneThatIsOnButStoppedNeedsALook() {
        // Said in the middle of a sentence elsewhere, so it starts small there.
        val off = PaneState(PaneState.Kind.CANT_RUN, "bluetooth is off")
        var on = true
        fun show() {
            f.status = f.status.copy(panes = listOf(PaneRow("bluetooth-proxy", "Bluetooth proxy", if (on) off else PaneState(PaneState.Kind.OFF, "Turned off"), "bluetooth-proxy")),
                sections = listOf(SettingsSection("bluetooth-proxy", "Bluetooth proxy", emptyList(), master = SettingsItem.Switch("Bluetooth proxy", "", { on }) { _, d -> d(null) }, status = { off })))
        }
        show()
        val html = page()
        assertTrue(html, html.contains("<h1>Bluetooth proxy needs a look</h1>") && html.contains("<small>Bluetooth is off</small>"))
        assertTrue(html.contains("""<a class="pill primary" href="/bluetooth-proxy">"""))
        assertTrue("its card keeps its switch", html.substringAfter("class=\"pts\"").contains("role=\"switch\" aria-checked=\"true\""))
        on = false
        show()
        assertTrue("turned off, it's nobody's problem", page().contains("<h1>Everything's working</h1>"))
    }

    /** The radio turned on is still off until a role is picked: its page, at the picker, not back here. */
    @Test fun aSwitchThatLeavesSomethingToChooseGoesThere() {
        var choosing = false
        fun radio() = SettingsItem.Switch("Radio", "", { choosing }, see = if (choosing) "Role" else null) { v, done -> choosing = v; done(null) }
        f.statusFn = { f.status.copy(sections = f.status.sections.map { if (it.id == "radio") SettingsSection("radio", "Radio", it.items, master = radio()) else it }) }
        fun send(value: String) = b.post("/settings", mapOf("csrf" to b.csrf(), "section" to "radio", "key" to dev.glassworks.pane.SettingsChange.MASTER, "value" to value, "from" to "overview")).headers["Location"]
        assertEquals("/radio#i-role", send("on"))
        assertEquals("nothing left to choose", "/#panes", send("off"))
    }

    @Test fun aPanesOwnWordIsKept() {
        assertTrue(page().contains("Playing · Sendspin · Music Assistant"))
    }

    @Test fun anUpdateIsNamedOnlyWhenThereIsOne() {
        f.update = PanelUpdate(null, installing = false)
        assertFalse(page().contains("is ready"))
        f.update = PanelUpdate("1.3.1", installing = false)
        assertTrue(page().contains("Glassworks 1.3.1 is ready"))
    }

    /** The offer stays while it installs: then it's no longer "ready". */
    @Test fun anUpdateBeingInstalledSaysSo() {
        for (version in listOf("1.3.1", null)) {
            f.update = PanelUpdate(version, installing = true)
            val html = page()
            assertFalse(html.contains("is ready"))
            assertTrue(html, html.contains("""<b><i class="dot work"></i>Installing an update</b>"""))
        }
    }

    private fun notice(done: String) = b.get("/?done=$done").text().substringAfter("<div class=\"notice\"").substringBefore("</div>")

    @Test fun whatWentWrongDoesntLookLikeASuccess() {
        for (bad in listOf("failed", "nocode")) assertTrue(notice(bad), notice(bad).startsWith(" role=\"alert\"><i class=\"dot bad\"></i>"))
        assertTrue(notice("update"), notice("update").startsWith(" role=\"status\"><i class=\"dot work\"></i>"))
        assertFalse("nothing to come back to", notice("update").contains("<a "))
        // Nothing was saved either: the setting went away meanwhile.
        assertTrue(b.get("/screen?done=gone").text().contains("<div class=\"notice\" role=\"alert\"><i class=\"dot bad\"></i>"))
    }

    /** The page can't tell when the panel is back, and the same address says it again: a link leads to the page without it. */
    @Test fun afterARestartTheresAWayToThePageWithoutTheNotice() {
        for (going in listOf("reboot", "restart")) {
            assertTrue(notice(going), notice(going).startsWith(" role=\"status\"><i class=\"dot work\"></i>"))
            assertTrue(notice(going), notice(going).endsWith(" <a href=\"/\">Reload the Overview</a></span>"))
        }
        assertFalse(notice("reboot").contains("come back"))
        assertFalse("the plain page has none", page().contains("class=\"notice\""))
    }

    @Test fun theDrawingHasThePanelsShape() {
        f.status = f.status.copy(aspect = 1f)
        assertTrue(page().contains("""style="--w:210;--ht:210""""))
    }
}

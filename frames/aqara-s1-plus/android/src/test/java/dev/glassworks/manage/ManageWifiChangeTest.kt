/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.net.WifiChange
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.settings.CoreSettings
import dev.glassworks.settings.WifiSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Changing the panel's Wi-Fi from the Manage page (#660): for HA admins Change opens the sheet without a panel code
 * after live admin verification; for offline code sessions Change also shows the panel's code and requires it. The
 * password goes to the join alone, never back into a page or the Log; and the page then says the panel is switching.
 * Illustrative network names only.
 */
class ManageWifiChangeTest {
    private val home = WifiChange.Network("Brightside Home", 3)

    private class Radio(var on: WifiChange.Network?) : WifiChange.Radio {
        var block: WifiChange.Block? = null
        val joins = ArrayList<Pair<String, String>>()
        override fun block() = block
        override fun current() = on
        override fun on() = true
        override fun inRange(name: String) = true
        override fun boot(): String? = null
        override fun useSaved(to: WifiChange.Network, done: (WifiChange.Joined) -> Unit) {}
        override fun before(name: String) = WifiChange.Before()
        override fun settle(p: WifiChange.Pending, stays: Boolean) = true
        var near = listOf("Garden Shed", "Attic")
        override fun nearby() = near
        override fun join(name: String, password: String, done: (WifiChange.Joined) -> Unit) { joins += name to password }
        override fun cancel() {}
        val saved = arrayListOf("Attic", "Old Shed")
        var forgot = WifiChange.Forgot.DONE
        override fun saved(): List<String> = saved.toList()
        override fun forget(name: String): WifiChange.Forgot { if (forgot == WifiChange.Forgot.DONE) saved -= name; return forgot }
        override fun goBack(p: WifiChange.Pending, done: (Boolean) -> Unit) { on = p.previous; done(true) }
        override fun reaches(done: (Boolean) -> Unit) = done(true)
        override fun armHotspot() {}
    }

    private val radio = Radio(home)
    private val timers = ArrayList<Pair<Long, () -> Unit>>()

    /** The start delay's timer: the change's own deadline stays pending. */
    private fun startDelay() = timers.filter { it.first < 60_000 }.forEach { timers.remove(it); it.second() }
    private val change = WifiChange(radio, object : WifiChange.Store {
        override fun load(): WifiChange.Pending? = null
        override fun choice(): WifiChange.Choice? = null
        override fun choose(c: WifiChange.Choice?) = true
        override fun save(p: WifiChange.Pending?) = true
    }, clock = { 0L }, schedule = { ms, run -> val t = ms to run; timers += t; { timers.remove(t) } })

    private fun section() = SettingsSection(CoreSettings.NETWORK, CoreSettings.NETWORK_TITLE, WifiSettings.items(change) { true })

    private val f = ManageFixture().also { f -> f.statusFn = { f.status.copy(sections = f.status.sections + section()) } }
    private val b = f.Browser().also { it.signInWithHa() }
    private val csrf = b.csrf()

    private fun withCode(): ManageFixture.Browser = f.Browser(remote = "192.0.2.78").also { c ->
        c.get("/")
        c.post("/manage/code", mapOf("next" to "/"))
        c.post("/manage/code", mapOf("next" to "/", "code" to f.shown.last()!!.code))
        f.now += 31_000
    }

    private fun form(extra: Map<String, String> = emptyMap(), token: String = csrf) = mapOf("csrf" to token, "section" to CoreSettings.NETWORK, "key" to KEY) + extra
    private fun wrong(code: String) = ((code.toInt() + 1) % 1_000_000).toString().padStart(6, '0')

    /** Change on the row: the sheet over the page. */
    private fun opened(browser: ManageFixture.Browser = b, token: String = csrf) = browser.post("/settings", form(token = token))

    @Test fun theRowShowsTheNetworkAndChange() {
        val page = b.get("/network").text()
        assertTrue(page.contains("Brightside Home"))
        assertTrue("the row's button", page.contains(""">Change</button>"""))
        assertTrue("on the panel's nav", page.contains("""href="/network""""))
    }

    @Test fun changeForAnHaAdminShowsTheSheetWithNearbyNetworksAndNoCode() {
        val r = opened()
        assertEquals(200, r.status)
        val t = r.text()
        assertTrue("the sheet", t.contains(WifiSettings.HINT))
        assertTrue("networks nearby", t.contains("""<option value="Garden Shed">Garden Shed</option>"""))
        assertFalse("no code boxes for HA admin", t.contains("""name="code""""))
        assertTrue("no code shown on the panel", f.shown.isEmpty())
        assertTrue("nothing joined yet", radio.joins.isEmpty())
    }

    @Test fun changeForACodeSessionShowsTheCodeAndTheSheetWithNearbyNetworks() {
        val c = withCode()
        val r = opened(c, c.csrf())
        assertEquals(200, r.status)
        val t = r.text()
        assertTrue("the sheet", t.contains(WifiSettings.HINT))
        assertTrue("networks nearby", t.contains("""<option value="Garden Shed">Garden Shed</option>"""))
        assertTrue("the code boxes", t.contains("""name="code""""))
        assertEquals("the panel names what the code is for", "Change the panel's Wi-Fi", f.shown.last()!!.label)
        assertTrue("nothing joined yet", radio.joins.isEmpty())
    }

    @Test fun theSheetSaysThePasswordIsSentUnencrypted() {
        val t = opened().text()
        assertTrue(t.contains("This page isn't encrypted, so someone on your network could read the password"))
        assertTrue("and how to avoid it", t.contains("change Wi-Fi on the panel instead"))
    }

    @Test fun anHaAdminStartsTheChangeWithoutAPanelCodeAndThePageSaysThePanelIsSwitching() {
        val asked = opened()
        val r = b.post("/settings", form(mapOf("answer" to asked.answer()!!, "pick" to "Garden Shed", "password" to "correct horse")))
        assertEquals(303, r.status)
        assertEquals("/network?done=wifi", r.headers["Location"])
        assertTrue("under way", change.state is WifiChange.State.Joining)
        startDelay()
        assertEquals(listOf("Garden Shed" to "correct horse"), radio.joins)
        val page = b.get("/network?done=wifi").text()
        assertTrue("the notice", page.contains("this page may stop answering"))
        assertTrue("and how to find the panel at a new address", page.contains("Visit on its device page in Home Assistant"))
        assertTrue("the row says where it goes and the way back", page.contains("Joining Garden Shed. If it doesn&#39;t work, the panel goes back to Brightside Home") ||
            page.contains("Joining Garden Shed. If it doesn't work, the panel goes back to Brightside Home"))
        assertFalse("no Change while it runs", page.contains(""">Change</button>"""))
        assertTrue(f.events.any { it.contains("started a Wi-Fi change") })
        assertTrue("no name or password in the Log", f.events.none { "Garden" in it || "correct horse" in it || "Brightside" in it })
        assertTrue("no panel code shown", f.shown.isEmpty())
    }

    @Test fun aStaleHaSessionCantOpenOrChangeWifi() {
        val stale = f.Browser().also { it.cookies[ManageServer.SESSION] = f.sessions.create("Alex", SignedInWith.HOME_ASSISTANT, "Safari on Mac", true, f.haBase).first }
        val r = opened(stale, stale.csrf())
        assertEquals(403, r.status)
        assertTrue(r.text().contains("needs to confirm it's you"))
        assertTrue(radio.joins.isEmpty())
    }

    @Test fun theRightCodeStartsTheChangeForACodeSession() {
        val c = withCode()
        val cCsrf = c.csrf()
        val asked = opened(c, cCsrf)
        val code = f.shown.last()!!.code
        val r = c.post("/settings", form(mapOf("answer" to asked.answer()!!, "pick" to "Garden Shed", "password" to "correct horse", "code" to code), cCsrf))
        assertEquals(303, r.status)
        assertEquals("/network?done=wifi", r.headers["Location"])
        startDelay()
        assertEquals(listOf("Garden Shed" to "correct horse"), radio.joins)
        assertNull("the code is used up", f.shown.last())
    }

    @Test fun aTypedNameWinsOverThePick() {
        val asked = opened()
        b.post("/settings", form(mapOf("answer" to asked.answer()!!, "pick" to "Garden Shed", "network" to "Hidden Lab", "password" to "")))
        startDelay()
        assertEquals(listOf("Hidden Lab" to ""), radio.joins)
    }

    @Test fun aWrongCodeStartsNothingAndNeverSendsThePasswordBack() {
        val c = withCode()
        val cCsrf = c.csrf()
        val asked = opened(c, cCsrf)
        val code = f.shown.last()!!.code
        val r = c.post("/settings", form(mapOf("answer" to asked.answer()!!, "network" to "Garden Shed", "password" to "correct horse", "code" to wrong(code)), cCsrf))
        assertEquals(401, r.status)
        assertTrue(r.text().contains("That's not the code. 4 tries left.") || r.text().contains("That&#39;s not the code. 4 tries left."))
        assertTrue("the name stays", r.text().contains("""value="Garden Shed""""))
        assertFalse("the password never comes back", r.text().contains("correct horse"))
        assertTrue(change.state is WifiChange.State.Idle)
        assertTrue(radio.joins.isEmpty())
    }

    @Test fun theChangeWithoutTheSheetsAnswerStartsNothing() {
        opened()
        for (answer in listOf(null, "forged")) {
            val r = b.post("/settings", form(mapOfNotNull("answer" to answer, "network" to "Garden Shed", "password" to "correct horse")))
            assertEquals("the sheet again", 200, r.status)
        }
        assertTrue(change.state is WifiChange.State.Idle)
        assertTrue(radio.joins.isEmpty())
    }

    @Test fun aBadNameIsRefusedBeforeTheCodeIsUsed() {
        val c = withCode()
        val cCsrf = c.csrf()
        val asked = opened(c, cCsrf)
        val code = f.shown.last()!!.code
        val r = c.post("/settings", form(mapOf("answer" to asked.answer()!!, "network" to "x".repeat(33), "password" to "", "code" to code), cCsrf))
        assertEquals(422, r.status)
        assertTrue(r.text().contains("at most 32 characters"))
        assertEquals("the code is still up", code, f.shown.last()!!.code)
    }

    /** With nothing nearby the form has no list, so a blank name must not read as opening the sheet again. */
    @Test fun aBlankNameIsPointedOutAndKeepsTheCode() {
        radio.near = emptyList()
        val c = withCode()
        val cCsrf = c.csrf()
        val asked = opened(c, cCsrf)
        val code = f.shown.last()!!.code
        val before = f.shown.filterNotNull().size
        f.now += 40_000 // past the 30 s between codes: a new one could show
        val r = c.post("/settings", form(mapOf("answer" to asked.answer()!!, "network" to " ", "password" to "x", "code" to code), cCsrf))
        assertEquals(422, r.status)
        assertTrue(r.text().contains("Pick a network, or type its name."))
        assertEquals("the code is still up", code, f.shown.last()!!.code)
        assertEquals(before, f.shown.filterNotNull().size)
    }

    @Test fun whenThePanelCantShowACodeNothingStartsForACodeSession() {
        val c = withCode()
        val cCsrf = c.csrf()
        f.code.canDisplay = { false }
        val r = opened(c, cCsrf)
        assertEquals(503, r.status)
        assertTrue(r.text().contains("Changing Wi-Fi needs it."))
        assertTrue(radio.joins.isEmpty())
    }

    @Test fun aRefusalAfterTheCodeSaysWhyAndShowsANewCode() {
        radio.on = null
        val c = withCode()
        val cCsrf = c.csrf()
        val asked = opened(c, cCsrf)
        val r = c.post("/settings", form(mapOf("answer" to asked.answer()!!, "network" to "Garden Shed", "password" to "x", "code" to f.shown.last()!!.code), cCsrf))
        assertEquals(422, r.status)
        assertTrue(r.text().contains("isn&#39;t on Wi-Fi now") || r.text().contains("isn't on Wi-Fi now"))
        assertTrue("a new code for the next try", f.shown.last() != null)
    }

    @Test fun aDeviceThatCantSwitchSaysWhyAndOffersNothing() {
        radio.block = WifiChange.Block.SUGGESTIONS_ONLY
        val page = b.get("/network").text()
        assertTrue(page.contains("Change it in Android"))
        assertFalse(page.contains(""">Change</button>"""))
        assertTrue("nothing to change", SettingsChange.changeable(section()).isEmpty())
    }

    @Test fun aPanelThatMissesAPermissionSaysWhichAndHowToAllowIt() {
        for ((block, needs) in listOf(WifiChange.Block.NO_OVERLAY to "draw over other apps", WifiChange.Block.NO_LOCATION to "location access")) {
            radio.block = block
            val page = b.get("/network").text()
            assertTrue(needs, page.contains(needs) && page.contains("Finish setting up"))
            assertFalse(page.contains(""">Change</button>"""))
            assertTrue("nothing to change", SettingsChange.changeable(section()).isEmpty())
        }
    }

    @Test fun anotherPanelsPageCantChangeIt() {
        val listed = ManageApi.settings(f.statusFn!!()).toString()
        assertFalse("not in the settings API's list, so not in Copy settings", "Wi-Fi" in listed || "Brightside" in listed || "\"network\"" in listed)
        val headers = mapOf("origin" to "http://192.0.2.41:8099", "authorization" to "Bearer ACCESS")
        val r = f.Browser(remote = "192.0.2.77").post(ManageApi.SETTINGS, mapOf("section" to CoreSettings.NETWORK, "key" to KEY, "value" to "Garden Shed"), headers)
        assertEquals("refused, whatever it sends", 422, r.status)
        assertTrue(r.text().contains("own Manage page"))
        assertTrue(change.state is WifiChange.State.Idle && radio.joins.isEmpty())
    }

    /** The key of [name]'s Forget, as its row posts it. */
    private fun forgetKey(name: String) = SettingsChange.keyed(section()).first { SettingsChange.titleOf(it.item) == name }.key

    private fun forget(key: String, extra: Map<String, String> = emptyMap(), browser: ManageFixture.Browser = b, token: String = csrf) =
        browser.post("/settings", form(mapOf("key" to key, "value" to "run") + extra, token))

    @Test fun forgetForAnHaAdminAsksWithoutAPanelCodeAndNamesNoNetworkInTheLog() {
        val page = b.get("/network").text()
        assertTrue(page.contains("Other saved networks") && page.contains("Old Shed") && page.contains(""">Forget</button>"""))
        val key = forgetKey("Old Shed")
        assertFalse("the key goes into the Log", "Old Shed" in key)
        val asked = forget(key)
        assertTrue(asked.text().contains("Forget Old Shed?") && asked.text().contains("The panel stays on Brightside Home."))
        assertTrue("no panel code", f.shown.isEmpty())
        val r = forget(key, mapOf("answer" to asked.answer()!!))
        assertEquals(303, r.status)
        assertEquals(listOf("Attic"), radio.saved)
        assertFalse(b.get("/network").text().contains("Old Shed"))
        assertTrue(f.events.any { "ran Network › saved-networks › " in it })
        assertTrue("no name in the Log", f.events.none { "Shed" in it || "Attic" in it || "Brightside" in it })
        assertTrue("still no panel code", f.shown.isEmpty())
    }

    @Test fun forgetForACodeSessionAsksThenTakesThePanelsCode() {
        val c = withCode()
        val cCsrf = c.csrf()
        val key = forgetKey("Old Shed")
        val shownBefore = f.shown.size
        val asked = forget(key, browser = c, token = cCsrf)
        assertTrue(asked.text().contains("Forget Old Shed?"))
        assertEquals("no code before the question is answered", shownBefore, f.shown.size)
        val coded = forget(key, mapOf("answer" to asked.answer()!!), browser = c, token = cCsrf)
        assertTrue(coded.text().contains("Forgetting a saved network requires someone at the panel."))
        assertEquals("Forget a saved Wi-Fi network", f.shown.last()!!.label)
        val code = f.shown.last()!!.code
        val missed = forget(key, mapOf("answer" to coded.answer()!!, "code" to wrong(code)), browser = c, token = cCsrf)
        assertEquals(401, missed.status)
        assertEquals(listOf("Attic", "Old Shed"), radio.saved)
        val r = forget(key, mapOf("answer" to missed.answer()!!, "code" to code), browser = c, token = cCsrf)
        assertEquals(303, r.status)
        assertEquals(listOf("Attic"), radio.saved)
    }

    @Test fun theLastOtherNetworkSaysNothingIsLeftToGoBackTo() {
        val left = "no network left to go back to"
        assertFalse(left in forget(forgetKey("Attic")).text())
        radio.saved -= "Old Shed"
        assertTrue(left in forget(forgetKey("Attic")).text())
    }

    @Test fun forgetNeverRunsWithoutTheCodeForACodeSession() {
        val c = withCode()
        val cCsrf = c.csrf()
        val key = forgetKey("Attic")
        forget(key, mapOf("answer" to forget(key, browser = c, token = cCsrf).answer()!!), browser = c, token = cCsrf)
        for (extra in listOf(mapOf("code" to f.shown.last()!!.code), mapOf("answer" to "forged", "code" to f.shown.last()!!.code), emptyMap())) {
            forget(key, extra, browser = c, token = cCsrf)
        }
        assertEquals(listOf("Attic", "Old Shed"), radio.saved)
    }

    /** A page made before the list changed: its key still means the same network, or none. */
    @Test fun aRowsKeyStaysItsNetworksOwn() {
        val attic = forgetKey("Attic")
        val shed = forgetKey("Old Shed")
        radio.saved -= "Attic"
        assertEquals(shed, forgetKey("Old Shed"))
        assertEquals("/network?done=gone", forget(attic).headers["Location"])
    }

    @Test fun aNetworkAndroidKeepsSaysWhy() {
        radio.forgot = WifiChange.Forgot.REFUSED
        val key = forgetKey("Attic")
        val asked = forget(key)
        val r = forget(key, mapOf("answer" to asked.answer()!!))
        assertEquals(422, r.status)
        assertTrue(r.text().contains("this one was saved outside Glassworks"))
        assertTrue(f.events.none { "Attic" in it })
    }

    @Test fun anotherPanelCantListOrForgetNetworks() {
        assertFalse("Attic" in ManageApi.settings(f.statusFn!!()).toString())
        val headers = mapOf("origin" to "http://192.0.2.41:8099", "authorization" to "Bearer ACCESS")
        val r = f.Browser(remote = "192.0.2.77").post(ManageApi.SETTINGS, mapOf("section" to CoreSettings.NETWORK, "key" to forgetKey("Attic"), "value" to "run"), headers)
        assertEquals(422, r.status)
        assertEquals(2, radio.saved.size)
    }

    private companion object { const val KEY = "Wi-Fi" }

    private fun mapOfNotNull(vararg p: Pair<String, String?>): Map<String, String> = p.mapNotNull { (k, v) -> v?.let { k to it } }.toMap()

    /** The kept sign-in ran out while the sheet was open: Continue, and the sheet is there again with the network's name, never the password. */
    @Test fun theSheetComesBackAfterContinueWithoutThePassword() {
        val sheet = opened()
        f.monoMs += ManageServer.KEEP_MS
        val asked = b.post("/settings", form(mapOf("network" to "Attic Annex", "password" to "correct-horse", "answer" to sheet.answer()!!)))
        assertEquals(403, asked.status)
        assertFalse(asked.text().contains("correct-horse"))
        b.signInWithHa(next = "/network")
        val again = b.get("/network").text()
        assertTrue(again.contains(WifiSettings.HINT) && again.contains("""name="network" value="Attic Annex""""))
        assertFalse(again.contains("correct-horse"))
        assertTrue("nothing joined by itself", radio.joins.isEmpty())
        assertTrue("its name isn't in the Log", f.events.none { "Attic Annex" in it })
    }
}

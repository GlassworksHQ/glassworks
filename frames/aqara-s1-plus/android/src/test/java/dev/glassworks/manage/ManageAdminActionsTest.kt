/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An action only a Home Assistant administrator may run on the Manage page ([SettingsItem.Action.needsHomeAssistant]),
 * such as removing a shard (#940): a browser signed in with the panel's code alone sees it without its button, and a
 * post for it is refused before anything asks or runs.
 */
class ManageAdminActionsTest {
    private val runs = ArrayList<String>()
    private val remove = SettingsItem.Action("Remove this shard", { "Deletes it with its files and settings." }, "Remove",
        confirm = SettingsItem.Confirm("Remove Hello?", "Its files are deleted.", "Remove"), needsCode = true, needsHomeAssistant = true) { d -> runs += "remove"; d(null) }
    private val section = SettingsSection("shards", "Shards", listOf(remove))

    private val f = ManageFixture().also { f -> f.statusFn = { f.status.copy(sections = f.status.sections + section) } }
    private val key = SettingsChange.changeable(section).first { it.second === remove }.first

    private fun withCode(): ManageFixture.Browser = f.Browser(remote = "192.0.2.78").also { b ->
        b.get("/")
        b.post("/manage/code", mapOf("next" to "/"))
        b.post("/manage/code", mapOf("next" to "/", "code" to f.shown.last()!!.code))
    }

    private fun form(b: ManageFixture.Browser, extra: Map<String, String> = emptyMap()) =
        mapOf("csrf" to b.csrf(), "section" to section.id, "key" to key, "value" to SettingsItem.Action.RUN) + extra

    @Test fun aCodeSessionSeesTheRowWithoutItsButtonAndIsRefused() {
        val b = withCode()
        val page = b.get("/shards").text()
        assertTrue(page.contains("Remove this shard"))
        assertTrue("it says who can", page.contains("Only a Home Assistant administrator can do this."))
        assertFalse("no button", page.contains("""value="${SettingsItem.Action.RUN}">Remove<"""))
        val shownBefore = f.shown.size

        val r = b.post("/settings", form(b))
        assertEquals(403, r.status)
        assertTrue(r.text().contains("Only a Home Assistant administrator can do this."))
        assertEquals("no question, no code shown", shownBefore, f.shown.size)
        assertEquals(emptyList<String>(), runs)
        assertTrue(f.events.any { it.contains("refused, that needs a Home Assistant sign-in") })
    }

    @Test fun anAdministratorConfirmsWithoutAPanelCodeAndStaleSessionIsRefused() {
        val b = f.Browser().also { it.signInWithHa() }
        assertTrue(b.get("/shards").text().contains("""value="${SettingsItem.Action.RUN}">Remove<"""))
        val question = b.post("/settings", form(b))
        assertTrue(question.text().contains("Remove Hello?"))
        assertTrue("no panel code", f.shown.isEmpty())
        assertEquals(emptyList<String>(), runs)
        assertEquals(303, b.post("/settings", form(b, mapOf("answer" to question.answer()!!))).status)
        assertEquals(listOf("remove"), runs)
        assertTrue("still no panel code", f.shown.isEmpty())

        val stale = f.Browser().also { it.cookies[ManageServer.SESSION] = f.sessions.create("Alex", SignedInWith.HOME_ASSISTANT, "Safari on Mac", true, f.haBase).first }
        assertEquals(403, stale.post("/settings", form(stale)).status)
        assertEquals(listOf("remove"), runs)
    }
}

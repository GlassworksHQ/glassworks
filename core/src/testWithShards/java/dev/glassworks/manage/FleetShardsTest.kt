/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.pane.keyed
import dev.glassworks.settings.ShardCatalogRows
import dev.glassworks.web.HttpRequest
import dev.glassworks.web.HttpServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Official shards from All panels ([ManageFleet]): what a panel offers, that, and nothing else on its Shards page. */
class FleetShardsTest {
    private val ran = ArrayList<String>()
    private val log = ArrayList<String>()
    private var answer: String? = null
    private var working = false

    private fun action(title: String, key: String?) = SettingsItem.Action(title, { "" }, "Install", SettingsItem.Confirm("$title?", "It runs as Glassworks does.", "Install"),
        needsHomeAssistant = true) { done -> ran += title; done(answer) }.let { if (key == null) it else it.keyed(key) }

    private fun card(id: String, state: SettingsItem) = ShardCatalogRows.Card(id, id, SettingsItem.Note { "What $id does." }, SettingsItem.Info({ "Uses" }, { "Network" }), state) { working }

    private var cards = listOf(
        card("photos", action("Install Photos 1.1.0", "install")),
        card("intercom", action("Update Intercom to 1.2.0", "update")),
        card("other", SettingsItem.Info({ "Installed" }, { "1.0.0" })),
    )

    private val host = object : ManageHost {
        override val name = "Glassworks Panel"
        override val actions = object : PanelActions {
            override fun reloadDashboard(): String? = null
            override fun restartApp(): String? = null
            override val canReboot = false
            override fun reboot(): String? = null
            override fun checkForUpdates(): String? = null
        }
        override fun diagnostics() = ""
        override fun status() = PanelStatus(name, "Android", "1.2", 0L, null, emptyList(), emptyList(),
            // Under the official ones, an installed shard's own rows: Remove among them.
            listOf(SettingsSection(SHARDS_PAGE, "Shards", ShardCatalogRows(SettingsItem.Note { "" }, cards, listOf(action("Remove Photos", null))))), emptyList())
    }

    private val fleet = ManageFleet(host, { log += it }, apply = { item, raw -> var r: String? = PENDING; SettingsChange.change(item, raw) { r = it }; r }, pending = PENDING)

    private fun install(id: String, offer: String, uses: String = "Uses · Network"): ManageFleet.Answer {
        val body = "id=${HttpServer.enc(id)}&offer=${HttpServer.enc(offer)}&uses=${HttpServer.enc(uses)}".toByteArray()
        return fleet.handle(HttpRequest("POST", ManageFleet.SHARDS, emptyMap(), mapOf("content-type" to "application/x-www-form-urlencoded"), body), "Alex")
    }

    private fun health(): List<JSONObject> = fleet.handle(HttpRequest("GET", ManageFleet.HEALTH, emptyMap(), emptyMap()), "Alex").json!!.getJSONArray("shards")
        .let { a -> (0 until a.length()).map(a::getJSONObject) }

    @Test fun eachPanelSaysWhatItCanDoWithEachShard() {
        assertEquals(listOf("install", "update", ""), health().map { it.getString("can") })
        assertEquals("Install Photos 1.1.0", health()[0].getString("offer"))
        assertEquals("It runs as Glassworks does.", health()[0].getString("ask"))
        assertEquals("Installed · 1.0.0", health()[2].getString("status"))
        assertFalse(health()[0].getBoolean("working"))
        working = true
        assertTrue(health()[0].getBoolean("working"))
    }

    @Test fun whatThePersonSawIsWhatInstalls() {
        assertEquals(200, install("photos", "Install Photos 1.1.0").status)
        assertEquals(200, install("intercom", "Update Intercom to 1.2.0").status)
        assertEquals(listOf("Install Photos 1.1.0", "Update Intercom to 1.2.0"), ran)
        assertEquals("Alex: Install Photos 1.1.0", log.first())
        cards = listOf(card("photos", action("Install Photos 1.2.0", "install")))
        assertEquals("another version by now", 409, install("photos", "Install Photos 1.1.0").status)
        assertEquals(2, ran.size)
    }

    /** The same version, with more in what it uses than the person was shown. */
    @Test fun aShardThatUsesSomethingElseByNowIsAskedAboutAgain() {
        assertEquals(409, install("photos", "Install Photos 1.1.0", uses = "Uses · Microphone").status)
        assertEquals(409, install("photos", "Install Photos 1.1.0", uses = "").status)
        assertTrue(ran.isEmpty())
    }

    /** Not a way to anything else on that page: an upload, a link, Remove, or a shard no catalog lists. */
    @Test fun nothingButACatalogOfferRuns() {
        for ((id, offer) in listOf("other" to "Installed", "nothing" to "Install Photos 1.1.0", "Remove Photos" to "Remove Photos", "" to "", "photos" to "")) {
            assertEquals("$id/$offer", 409, install(id, offer).status)
        }
        cards = listOf(card("photos", action("Remove Photos", null)))
        assertEquals("a button that is no offer", 409, install("photos", "Remove Photos").status)
        assertTrue(ran.isEmpty())
    }

    @Test fun aPanelStillAtItSaysSoAndOneThatFailsSaysWhy() {
        answer = PENDING
        assertEquals(202, install("photos", "Install Photos 1.1.0").status)
        answer = "No space left."
        val r = install("photos", "Install Photos 1.1.0")
        assertEquals(409, r.status)
        assertEquals("No space left.", r.json!!.getString("problem"))
    }

    private companion object { const val PENDING = "pending" }
}

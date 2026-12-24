/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.MmpCall
import dev.glassworks.engine.vitro.cards.MmpConfig
import dev.glassworks.engine.vitro.cards.MmpPlayer
import dev.glassworks.engine.vitro.data.EntityState
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What each shortcut, speaker switch, group button and text sends, and a volume for the group, against mini-media-player 1.16.12's own code: the
 * fixture's `expected` is written by `tools/vitro-parity/test/mini-media-oracle.mjs`, which runs it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MmpCommandsOracleTest {
    private val cases = javaClass.getResource("/dev/glassworks/engine/vitro/mini-media/commands.json")!!.readText()
        .let { JSONObject(it).getJSONArray("cases") }.let { a -> (0 until a.length()).map(a::getJSONObject) }

    private fun plain(v: Any?): Any? = when (v) {
        is JSONObject -> v.keys().asSequence().associateWith { plain(v.get(it)) }
        is JSONArray -> (0 until v.length()).map { plain(v.get(it)) }
        is Number -> v.toDouble()
        else -> if (v == JSONObject.NULL) null else v
    }

    @Test
    fun everyTapSendsWhatTheCardSends() {
        val wrong = ArrayList<String>()
        var calls = 0
        for (case in cases) {
            val c = MmpConfig(case.getJSONObject("config"))
            val states = case.getJSONObject("states")
            fun player(id: String?) = states.optJSONObject(id.orEmpty())?.let { s ->
                @Suppress("UNCHECKED_CAST")
                MmpPlayer(EntityState(id!!, s.getString("state"), plain(s.getJSONObject("attributes")) as Map<String, Any?>), c)
            }
            val card = player(c.entity)!!
            val group = c.groupOf(player(c.groupManager) ?: card)
            fun tap(what: JSONObject): MmpCall? = when {
                what.has("shortcut") -> (if (what.getString("of") == "list") c.shortcuts!!.list!! else c.shortcuts!!.buttons)[what.getInt("shortcut")].call(card.id)
                what.has("switch") -> group.toggle(what.getString("switch"))
                what.has("say") -> c.tts!!.call(what.getString("say"), card.id, card.group)
                else -> when (what.getString("button")) {
                    "Leave" -> group.leave()
                    "Ungroup" -> group.ungroup()
                    else -> group.groupAll(c.speakers.map { it.first })
                }
            }
            fun slide(what: JSONObject) = (if (what.has("mute")) card.toggleMute() else card.setVolume(what.getDouble("volume"))).map { MmpCall("media_player", it.service, it.data) }
            val done = case.getJSONArray("do").let { d -> (0 until d.length()).map(d::getJSONObject) }
                .flatMap { if (it.has("volume") || it.has("mute")) slide(it) else listOfNotNull(tap(it)) }
            val sent = done.map { listOf(it.domain, it.service, plain(it.data)) }
            val expected = case.getJSONObject("expected")
            if (sent != plain(expected.getJSONArray("calls"))) wrong += "${case.getString("name")}: $sent"
            calls += sent.size
            val rows = expected.optJSONArray("rows") ?: continue
            val listed = c.speakers.map { (id, _) -> mapOf("id" to id, "on" to group.has(id), "disabled" to !group.canToggle(id), "master" to (id == group.master)) }
            if (listed != plain(rows)) wrong += "${case.getString("name")}: $listed"
        }
        assertEquals(emptyList<String>(), wrong)
        assertEquals(248, calls)
    }
}

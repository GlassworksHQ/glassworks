/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.panels.search.Fuse
import dev.glassworks.engine.vitro.panels.search.FuseIndex
import dev.glassworks.engine.vitro.panels.search.FuseKey
import dev.glassworks.engine.vitro.panels.search.MultiTermSearch
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Vitro's port of HA's picker search (`fuseMultiTerm.ts` on Fuse.js 7.5.0) against what HA's own code returns on the
 * real Fuse.js: `fuse/multi-term.json`, whose `expected` tools/vitro-parity/fuse-oracle.mjs writes. Each group searches
 * as `ha-target-picker`'s `_filterGroup` does: sorted (entities, labels) or not (devices, areas and floors).
 */
class FuseSearchTest {
    private val fixture = JSONObject(javaClass.getResourceAsStream("/dev/glassworks/engine/vitro/fuse/multi-term.json")!!.readBytes().toString(Charsets.UTF_8))

    private fun plain(v: Any?): Any? = when (v) {
        is JSONObject -> v.keys().asSequence().associateWith { plain(v.opt(it)) }
        is JSONArray -> (0 until v.length()).map { plain(v.opt(it)) }
        JSONObject.NULL -> null
        else -> v
    }

    private fun keys(group: String): List<FuseKey> {
        val a = fixture.getJSONObject("keys").getJSONArray(group)
        return (0 until a.length()).map { a.getJSONObject(it).let { k -> FuseKey(k.getString("name"), k.getDouble("weight")) } }
    }

    @Suppress("UNCHECKED_CAST")
    @Test
    fun everyGroupFindsWhatHasSearchFinds() {
        assertEquals("the oracle ran the Fuse.js HA pins", "7.5.0", fixture.getString("fuse"))
        val groups = fixture.getJSONObject("groups")
        val queries = fixture.getJSONArray("queries").let { a -> (0 until a.length()).map { a.getString(it) } }
        val mismatches = ArrayList<String>()
        var checked = 0
        for (group in groups.keys()) {
            val g = groups.getJSONObject(group)
            val items = plain(g.getJSONArray("items")) as List<Map<String, Any?>>
            val keys = keys(group)
            val index = FuseIndex(keys, items)
            val expected = fixture.getJSONObject("expected").getJSONObject(group)
            for (q in queries) {
                val found = if (g.getBoolean("sorted")) MultiTermSearch.sorted(index, q) { items[it]["id"] as String }
                    else MultiTermSearch.unsorted(index, q, keys)
                val ids = found.map { items[it]["id"] }
                val want = expected.getJSONArray(q).let { a -> (0 until a.length()).map { a.getString(it) } }
                checked++
                if (ids != want) mismatches += "$group \"$q\": HA $want, Vitro $ids"
            }
        }
        assertTrue("every query of every group checked", checked > 100)
        assertEquals(mismatches.joinToString("\n"), 0, mismatches.size)
    }

    @Test
    fun diacriticsGoAsFuseStripsThem() {
        val ascii = (0..127).map { it.toChar() }.joinToString("")
        assertEquals(ascii, Fuse.stripDiacritics(ascii))
        assertEquals("Room 52 Cafe 東京 💡", Fuse.stripDiacritics("Room 52 Cafe\u0301 東京 💡"))
        assertEquals("cafe", Fuse.stripDiacritics("café"))
        assertEquals("strasse", Fuse.stripDiacritics("straße"))
        assertEquals("lodz", Fuse.stripDiacritics("łódź"))
    }
}

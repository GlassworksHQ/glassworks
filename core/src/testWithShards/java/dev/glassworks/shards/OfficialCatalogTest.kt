/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The official shard catalog the app is built with (#2483), and what a catalog must be for a panel to read it. */
class OfficialCatalogTest {
    private val key = "2b37 faca 3f59 de7d 2f8f f2d7 f2c8 568f"

    private fun entry(id: String = "chime", version: String = "0.2.0", gwp: Any? = JSONObject.NULL) = JSONObject()
        .put("id", id).put("name", "Chime").put("description", "Rings.").put("version", version)
        .put("publisher", "Glassworks").put("apiVersion", 1).put("minSdk", 26)
        .put("abis", listOf("arm64-v8a")).put("uses", listOf("network", "speaker")).put("requires", listOf("speaker"))
        .put("key", key).put("license", "MIT").put("source", "https://github.com/GlassworksHQ/glassworks/tree/main/shards/$id")
        .put("gwp", gwp)

    private fun catalog(vararg entries: JSONObject) = JSONObject().put("format", 1).put("shards", entries.toList()).toString()

    private fun refused(text: String, why: String) {
        try {
            OfficialCatalog.parse(text)
            fail("took a catalog that $why")
        } catch (e: OfficialCatalog.Refused) {
            assertTrue("${e.message} should say $why", e.message!!.contains(why))
        }
    }

    @Test fun `the app carries the repo's catalog, each shard signed with Glassworks' key`() {
        val shipped = OfficialCatalog.shipped
        assertEquals(listOf("photos", "intercom", "nowplaying", "gestures", "mcp"), shipped.entries.map { it.id })
        val intercom = shipped.entry("intercom")!!
        assertEquals(listOf("microphone", "speaker"), intercom.requires)
        assertEquals("shards/intercom/v${intercom.version}", intercom.tag)
        val mcp = shipped.entry("mcp")!!
        assertEquals(2, mcp.apiVersion)
        assertEquals(listOf("network"), mcp.uses)
        assertEquals("shards/mcp/v${mcp.version}", mcp.tag)
        assertTrue(mcp.gwp != null)
        for (e in shipped.entries) {
            assertTrue(e.id, OfficialShards.keys.any { it.fingerprint == e.key })
            val bytes = dev.glassworks.settings.ShardCatalogRows.Card(
                e.id, e.name, dev.glassworks.pane.SettingsItem.Note { e.description },
                dev.glassworks.pane.SettingsItem.Info({ "Uses" }, { "" }),
                dev.glassworks.pane.SettingsItem.Info({ "" }, { "" }),
            ).artwork()?.use { it.readBytes() }
            assertTrue("${e.id} has no card artwork", bytes != null && bytes.isNotEmpty())
        }
    }

    @Test fun `a released entry's package is its URL on its own release, its SHA-256 and size`() {
        val sha = "ab".repeat(32)
        val url = "https://github.com/GlassworksHQ/glassworks/releases/download/shards/chime/v0.2.0/chime-0.2.0.gwp"
        val e = OfficialCatalog.parse(catalog(entry(gwp = JSONObject().put("url", url).put("sha256", sha).put("size", 1234)))).entry("chime")!!
        assertEquals(url, e.gwp!!.url)
        assertArrayEquals(ByteArray(32) { 0xab.toByte() }, e.gwp!!.sha256)
        assertEquals(1234L, e.gwp!!.size)
        assertNull(OfficialCatalog.parse(catalog(entry())).entry("chime")!!.gwp)
    }

    @Test fun `a package anywhere but its release, or without a proper digest, is refused`() {
        val good = "https://github.com/GlassworksHQ/glassworks/releases/download/shards/chime/v0.2.0/chime-0.2.0.gwp"
        for ((gwp, why) in listOf(
            JSONObject().put("url", good.replace("v0.2.0/", "v0.1.0/")).put("sha256", "ab".repeat(32)).put("size", 1) to "gwp.url",
            JSONObject().put("url", "https://example.com/chime-0.2.0.gwp").put("sha256", "ab".repeat(32)).put("size", 1) to "gwp.url",
            JSONObject().put("url", good).put("sha256", "AB".repeat(32)).put("size", 1) to "gwp.sha256",
            JSONObject().put("url", good).put("sha256", "ab".repeat(32)).put("size", 0) to "gwp.size",
            JSONObject().put("url", good).put("sha256", "ab".repeat(32)) to "gwp must be",
        )) refused(catalog(entry(gwp = gwp)), why)
    }

    @Test fun `another format, an unknown or missing field, or an id twice is refused`() {
        refused(JSONObject().put("format", 2).put("shards", listOf(entry())).toString(), "format 2")
        refused(catalog(entry().put("rating", 5)), "unknown field")
        refused(catalog(entry().put("minApp", "1.2.0")), "unknown field")
        assertEquals("chime", OfficialCatalog.parse(catalog(entry().put("minApp", "1.2.0")), allowRetired = true).entry("chime")!!.id)
        refused(catalog(entry().apply { remove("requires") }), "no requires")
        refused(catalog(entry(), entry()), "listed twice")
        refused(JSONObject().put("format", 1).put("shards", listOf(entry())).put("catalogs", listOf<String>()).toString(), "{format, shards}")
    }

    @Test fun `bad values are refused`() {
        refused(catalog(entry(id = "Chime")), "id must be")
        refused(catalog(entry(version = "1.2")), "version must be")
        refused(catalog(entry().put("uses", listOf("network", "bluetooth"))), "uses may only name")
        refused(catalog(entry().put("requires", listOf("camera"))), "requires names hardware it doesn't use")
        refused(catalog(entry().put("minSdk", 0)), "minSdk must be")
    }

    @Test fun `a missing or malformed app catalog fails closed, offering nothing`() {
        for (text in listOf(null, "", "{", "[]", JSONObject().put("format", 1).put("shards", listOf(JSONObject().put("id", "chime"))).toString(),
            JSONObject().put("format", true).put("shards", listOf(entry())).toString(), catalog(entry(), entry()))) {
            assertTrue("offered something from $text", OfficialCatalog.load(text).entries.isEmpty())
        }
        assertEquals(listOf("chime"), OfficialCatalog.load(catalog(entry())).entries.map { it.id })
    }

    @Test fun `a format that isn't the number 1 is refused`() {
        refused(JSONObject().put("format", true).put("shards", listOf(entry())).toString(), "format true")
        // org.json writes a Double 1.0 as 1, so the text says 1.0 itself.
        refused(catalog(entry()).replaceFirst("\"format\":1", "\"format\":1.0"), "format 1.0")
        refused(JSONObject().put("format", "1").put("shards", listOf(entry())).toString(), "format 1")
    }

    @Test fun `an entry signed with a key that isn't Glassworks' is refused`() {
        refused(catalog(entry().put("key", "0000 0000 0000 0000 0000 0000 0000 0000")), "isn't one of Glassworks' own")
    }
}

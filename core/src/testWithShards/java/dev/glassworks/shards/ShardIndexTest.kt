/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The hosted shard index parser (#941): strict separation, forward compatibility, and fail-closed parsing. */
class ShardIndexTest {
    private val officialKey = OfficialShards.keys.first().fingerprint
    private val otherKey = "1111 2222 3333 4444 5555 6666 7777 8888"

    private fun officialEntry(
        id: String = "chime",
        version: String = "1.0.0",
        key: String = officialKey,
        gwpUrl: String? = OfficialCatalog.url(id, version),
        artwork: String? = HostedCatalog.artworkUrl(id),
        uses: List<String> = listOf("network", "speaker"),
    ): JSONObject = JSONObject()
        .put("id", id)
        .put("name", "Chime")
        .put("description", "Rings when someone arrives.")
        .put("version", version)
        .put("publisher", "Glassworks")
        .put("apiVersion", 2)
        .put("minSdk", 26)
        .put("abis", JSONArray())
        .put("uses", JSONArray(uses))
        .put("requires", JSONArray(listOf("speaker").filter { it in uses }))
        .put("key", key)
        .put("license", "MIT")
        .put("source", "https://github.com/GlassworksHQ/glassworks/tree/main/shards/$id")
        .put("official", true)
        .put(
            "gwp",
            if (gwpUrl == null) JSONObject.NULL
            else JSONObject().put("url", gwpUrl).put("sha256", "ab".repeat(32)).put("size", 4096),
        )
        .apply { if (artwork != null) put("artwork", artwork) }

    private fun communityEntry(
        id: String = "doorbell",
        version: String = "1.2.0",
        key: String = otherKey,
        link: String? = "https://www.glassworks.dev/shards/$id.gwp",
    ): JSONObject = JSONObject()
        .put("id", id)
        .put("name", "Doorbell")
        .put("description", "Shows the front door camera.")
        .put("category", "doorbell")
        .put("version", version)
        .put("publisher", "Ada")
        .put("apiVersion", 2)
        .put("minSdk", 26)
        .put("abis", JSONArray())
        .put("uses", JSONArray(listOf("network", "speaker")))
        .put("requires", JSONArray(listOf("speaker")))
        .put("key", key)
        .put("license", "MIT")
        .put("source", "https://github.com/ada/doorbell-shard")
        .put("official", false)
        .put(
            "gwp",
            JSONObject()
                .put("url", "https://github.com/ada/doorbell-shard/releases/download/v$version/$id-$version.gwp")
                .put("sha256", "cd".repeat(32))
                .put("size", 8192),
        )
        .apply { if (link != null) put("link", link) }

    private fun indexJson(entries: List<JSONObject>): String =
        JSONObject().put("format", 1).put("shards", JSONArray(entries)).toString()

    private fun indexJson(vararg entries: JSONObject): String = indexJson(entries.toList())

    private fun refused(text: String, why: String) {
        try {
            ShardIndex.parse(text)
            fail("accepted index that $why")
        } catch (e: ShardIndex.Refused) {
            assertTrue("${e.message} should mention $why", e.message!!.contains(why))
        }
    }

    @Test fun `parses official and community shards, keeping them strictly separated`() {
        val idx = ShardIndex.parse(indexJson(officialEntry(), communityEntry()))
        assertEquals(1, idx.official.size)
        assertEquals("chime", idx.official[0].entry.id)
        assertEquals(HostedCatalog.artworkUrl("chime"), idx.official[0].artworkUrl)
        assertEquals(1, idx.community.size)
        val c = idx.community[0]
        assertEquals("doorbell", c.id)
        assertEquals("doorbell", c.category)
        assertEquals("https://www.glassworks.dev/shards/doorbell.gwp", c.link)
        assertEquals("https://github.com/ada/doorbell-shard", c.source)
    }

    @Test fun `extra unknown fields are ignored for forward compatibility`() {
        val idx = ShardIndex.parse(
            indexJson(
                officialEntry().put("futureField", 42),
                communityEntry().put("futureBadge", "featured").put("category", "future-category"),
            ),
        )
        assertEquals("chime", idx.official.single().entry.id)
        assertEquals("other", idx.community.single().category)
    }

    @Test fun `disallowed artwork URL on official entry is dropped rather than fetched`() {
        val idx = ShardIndex.parse(indexJson(officialEntry(artwork = "https://evil.example/chime.webp")))
        assertNull(idx.official.single().artworkUrl)
    }

    @Test fun `unfamiliar or invalid official entry is skipped without freezing other official or community entries`() {
        val idx = ShardIndex.parse(
            indexJson(
                officialEntry(id = "badkey", key = otherKey),
                officialEntry(id = "badurl", gwpUrl = "https://evil.example/badurl-1.0.0.gwp"),
                officialEntry(id = "futureuses", uses = listOf("network", "nfc")),
                officialEntry(id = "good"),
                communityEntry(id = "doorbell"),
            ),
        )
        assertEquals(listOf("good"), idx.official.map { it.entry.id })
        assertEquals(listOf("doorbell"), idx.community.map { it.id })
    }

    @Test fun `custom catalog mode ignores official entries, drops reserved official ids, and falls back to gwp url`() {
        val idx = ShardIndex.parse(
            indexJson(
                officialEntry(id = "chime"),
                communityEntry(id = "photos"),
                communityEntry(id = "doorbell", link = null),
            ),
            allowOfficial = false,
            allowCommunity = true,
            reservedOfficialIds = setOf("photos"),
        )
        assertTrue(idx.official.isEmpty())
        assertEquals(listOf("doorbell"), idx.community.map { it.id })
        assertEquals(
            "https://github.com/ada/doorbell-shard/releases/download/v1.2.0/doorbell-1.2.0.gwp",
            idx.community.single().link,
        )
    }

    @Test fun `malformed community entries, bad fingerprints, or official key collisions are skipped`() {
        val idx = ShardIndex.parse(
            indexJson(
                officialEntry(id = "chime"),
                communityEntry(id = "chime"), // collides with official id
                communityEntry(id = "spoof", key = officialKey), // uses official key
                communityEntry(id = "badfp", key = "not-a-fingerprint"), // invalid fingerprint shape
                communityEntry(id = "badlink", link = "http://insecure.example/bad.gwp"),
                communityEntry(id = "good"),
            ),
        )
        assertEquals(listOf("chime"), idx.official.map { it.entry.id })
        assertEquals(listOf("good"), idx.community.map { it.id })
    }

    @Test fun `truncates past MAX_ENTRIES and MAX_OFFICIAL instead of failing`() {
        val entries = (1..210).map { i -> communityEntry(id = "c$i") }
        val idx = ShardIndex.parse(indexJson(entries))
        assertEquals(ShardIndex.MAX_ENTRIES, idx.community.size)

        val officialEntries = (1..40).map { i -> officialEntry(id = "o$i") }
        val oIdx = ShardIndex.parse(indexJson(officialEntries))
        assertEquals(ShardIndex.MAX_OFFICIAL, oIdx.official.size)
    }

    @Test fun `wrong format, non-number format, and deeply nested JSON are refused cleanly without leaking payload`() {
        refused(JSONObject().put("format", 2).put("shards", JSONArray()).toString(), "format 2")
        refused(JSONObject().put("format", JSONArray().put("secret-marker")).put("shards", JSONArray()).toString(), "format unknown")
        try {
            ShardIndex.parse("{bad secret-token-payload")
            fail("accepted malformed JSON")
        } catch (e: ShardIndex.Refused) {
            assertEquals("not a JSON object", e.message)
        }
        val nested = "[".repeat(10000) + "]".repeat(10000)
        try {
            ShardIndex.parse(nested)
            fail("accepted deeply nested JSON")
        } catch (_: ShardIndex.Refused) {
            // expected
        }
    }
}

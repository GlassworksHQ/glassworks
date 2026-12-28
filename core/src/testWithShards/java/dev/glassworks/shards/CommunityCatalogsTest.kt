/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.IOException

/** Custom community shard catalogs (#941): validation, official-ID isolation, redaction, concurrency, and caching. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CommunityCatalogsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val officialKey = OfficialShards.keys.first().fingerprint
    private val keyA = "1111 2222 3333 4444 5555 6666 7777 8888"
    private val keyB = "9999 aaaa bbbb cccc dddd eeee ffff 0000"
    private var clock = 50_000_000L

    private fun communityEntry(
        id: String,
        name: String = id.replaceFirstChar(Char::uppercase),
        key: String = keyA,
        official: Boolean = false,
    ): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("description", "$name shard")
        .put("category", "controls")
        .put("version", "1.0.0")
        .put("publisher", "Ada")
        .put("apiVersion", 2)
        .put("minSdk", 26)
        .put("abis", JSONArray())
        .put("uses", JSONArray(listOf("network")))
        .put("requires", JSONArray())
        .put("key", key)
        .put("license", "MIT")
        .put("source", "https://github.com/ada/$id")
        .put("official", official)
        .put(
            "gwp",
            JSONObject()
                .put("url", "https://github.com/ada/$id/releases/download/v1.0.0/$id-1.0.0.gwp")
                .put("sha256", "ab".repeat(32))
                .put("size", 2048),
        )

    private fun catalogJson(vararg entries: JSONObject) =
        JSONObject().put("format", 1).put("shards", JSONArray(entries.toList())).toString()

    @Test fun `adds, lists, blocks official id spoofing, deduplicates, and removes custom catalogs`() {
        val customUrl = "https://shards.example.com/index.json"
        val body = catalogJson(
            communityEntry("alpha", "Alpha"),
            communityEntry("shared", "Custom Shared"),
            communityEntry("photos", "Fake Photos"), // collides with shipped official shard id!
            communityEntry("officialspoof", "Spoof", key = officialKey, official = true),
        )
        val links = ShardLinks { url, _, _ ->
            if (url == customUrl) ShardLinks.Fetched(ByteArrayInputStream(body.toByteArray()), "\"e1\"", null)
            else throw IOException("no route")
        }
        val prefs = app.getSharedPreferences("cc_test_1", Context.MODE_PRIVATE)
        val cc = CommunityCatalogs(links, { prefs }, { it() }, now = { clock }, reservedOfficialIds = { setOf("photos") })

        assertEquals(CommunityCatalogs.AddResult.Added, cc.add(customUrl))
        assertEquals(listOf(customUrl), cc.urls())
        assertEquals(2, cc.sources().single().count) // officialspoof and fake photos both excluded

        val defaultEntry = ShardIndex.parse(catalogJson(communityEntry("shared", "Default Shared", key = keyB))).community
        val merged = cc.entries(defaultEntry, extraOfficialIds = setOf("intercom"))
        assertEquals(listOf("Alpha", "Default Shared"), merged.map { it.entry.name })
        assertEquals(customUrl, merged[0].catalogUrl)
        assertNull(merged[1].catalogUrl)

        assertTrue(cc.remove(customUrl.uppercase()))
        assertTrue(cc.urls().isEmpty())
        assertEquals(listOf("Default Shared"), cc.entries(defaultEntry).map { it.entry.name })
    }

    @Test fun `refuses insecure, duplicate, default, over-limit, unreachable, invalid, and deeply nested catalogs`() {
        val served = HashMap<String, String>()
        for (i in 1..6) served["https://cat$i.example.com/index.json"] = catalogJson(communityEntry("shard$i"))
        served["https://bad.example.com/index.json"] = "{not json"
        served["https://bomb.example.com/index.json"] = "[".repeat(10000) + "]".repeat(10000)

        val links = ShardLinks { url, _, _ ->
            val text = served[url] ?: throw IOException("offline")
            ShardLinks.Fetched(ByteArrayInputStream(text.toByteArray()), null, null)
        }
        val prefs = app.getSharedPreferences("cc_test_2", Context.MODE_PRIVATE)
        val cc = CommunityCatalogs(links, { prefs }, { it() }, now = { clock })

        assertEquals(CommunityCatalogs.AddResult.Kind.HTTPS, (cc.add("http://insecure.example.com/index.json") as CommunityCatalogs.AddResult.Refused).kind)
        assertEquals(CommunityCatalogs.AddResult.Kind.DUPLICATE, (cc.add(HostedCatalog.DEFAULT_URL) as CommunityCatalogs.AddResult.Refused).kind)
        assertEquals(CommunityCatalogs.AddResult.Kind.FETCH, (cc.add("https://missing.example.com/index.json") as CommunityCatalogs.AddResult.Refused).kind)
        assertEquals(CommunityCatalogs.AddResult.Kind.INVALID, (cc.add("https://bad.example.com/index.json") as CommunityCatalogs.AddResult.Refused).kind)
        assertEquals(CommunityCatalogs.AddResult.Kind.INVALID, (cc.add("https://bomb.example.com/index.json") as CommunityCatalogs.AddResult.Refused).kind)

        for (i in 1..CommunityCatalogs.MAX_SOURCES) {
            assertEquals(CommunityCatalogs.AddResult.Added, cc.add("https://cat$i.example.com/index.json"))
        }
        assertEquals(CommunityCatalogs.AddResult.Kind.DUPLICATE, (cc.add("https://cat1.example.com/index.json") as CommunityCatalogs.AddResult.Refused).kind)
        assertEquals(CommunityCatalogs.AddResult.Kind.LIMIT, (cc.add("https://cat6.example.com/index.json") as CommunityCatalogs.AddResult.Refused).kind)
    }

    @Test fun `refreshes conditionally, preserves cache on failure, guards against remove during refresh, and redacts query tokens`() {
        val customUrl = "https://shards.example.com/private/index.json?token=supersecret#frag"
        assertEquals("https://shards.example.com/private/index.json", CommunityCatalogs.redactUrl(customUrl))
        assertEquals("shards.example.com", CommunityCatalogs.hostOf(customUrl))

        var fail = false
        val etags = ArrayList<String?>()
        val held = ArrayList<() -> Unit>()
        var holdBg = false
        val links = ShardLinks { _, etag, _ ->
            etags += etag
            if (fail) throw IOException("timeout")
            if (etag == "\"v1\"") ShardLinks.Fetched(null, etag, null)
            else ShardLinks.Fetched(ByteArrayInputStream(catalogJson(communityEntry("bell")).toByteArray()), "\"v1\"", null)
        }
        val prefs = app.getSharedPreferences("cc_test_3", Context.MODE_PRIVATE)
        val cc = CommunityCatalogs(links, { prefs }, { work -> if (holdBg) held += work else work() }, now = { clock })

        assertEquals(CommunityCatalogs.AddResult.Added, cc.add(customUrl))
        assertFalse(cc.sources().single().failed)

        // Failure keeps cached entry and marks failed
        fail = true
        cc.refresh(force = true)
        assertTrue(cc.sources().single().failed)
        assertEquals(listOf("bell"), cc.entries(emptyList()).map { it.entry.id })

        // Recovery after RETRY_MS with 304 clears failed flag
        fail = false
        clock += CommunityCatalogs.RETRY_MS
        cc.refresh()
        assertFalse(cc.sources().single().failed)
        assertEquals(listOf(null, "\"v1\"", "\"v1\""), etags)

        // Remove while refresh is queued does not write orphaned keys back
        holdBg = true
        cc.refresh(force = true)
        assertTrue(cc.remove(customUrl))
        held.single()()
        assertTrue(cc.urls().isEmpty())
        assertNull(prefs.getString("${CommunityCatalogs.keyFor(customUrl)}.json", null))
    }

    @Test fun `add aborts cleanly across factory reset and handles RuntimeException from fetch`() {
        val customUrl = "https://shards.example.com/private/index.json?token=secret"
        val prefs = app.getSharedPreferences("cc_test_4", Context.MODE_PRIVATE)
        lateinit var cc: CommunityCatalogs
        var clearDuringFetch = true
        val links = ShardLinks { _, _, _ ->
            if (clearDuringFetch) {
                cc.clear()
                ShardLinks.Fetched(ByteArrayInputStream(catalogJson(communityEntry("bell")).toByteArray()), null, null)
            } else {
                throw IllegalStateException("unexpected transport error")
            }
        }
        cc = CommunityCatalogs(links, { prefs }, { it() }, now = { clock })

        assertEquals(
            CommunityCatalogs.AddResult.Kind.FETCH,
            (cc.add(customUrl) as CommunityCatalogs.AddResult.Refused).kind,
        )
        assertTrue(cc.urls().isEmpty())

        clearDuringFetch = false
        assertEquals(
            CommunityCatalogs.AddResult.Kind.FETCH,
            (cc.add(customUrl) as CommunityCatalogs.AddResult.Refused).kind,
        )
        assertTrue(cc.urls().isEmpty())
    }
}

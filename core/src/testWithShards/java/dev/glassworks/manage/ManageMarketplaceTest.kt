/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.app.Application
import android.content.Context
import dev.glassworks.platform.AppBuild
import dev.glassworks.shard.format.ShardManifest
import dev.glassworks.shard.format.ShardPackageWriter
import dev.glassworks.shard.format.ShardSigningKey
import dev.glassworks.shards.CommunityCatalogs
import dev.glassworks.shards.HostedCatalog
import dev.glassworks.shards.ShardHost
import dev.glassworks.shards.ShardLinks
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest

/** Community shard marketplace browsing, filtering, HTML escaping, redaction, compatibility gating, and key/id verification (#941). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ManageMarketplaceTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val work = Files.createTempDirectory("manage-market").toFile()
    private val host by lazy { ShardHost(app, AppBuild("1.3.0", 10300, debug = false)) }
    private val keyA: ShardSigningKey by lazy { ShardSigningKey.generate() }
    private val keyB: ShardSigningKey by lazy { ShardSigningKey.generate() }

    private fun buildGwp(id: String, name: String, version: String, key: ShardSigningKey, uses: List<String> = listOf("network")): ByteArray {
        val dir = File(work, "$id-$version").apply { mkdirs() }
        val dex = File(dir, "classes.dex").apply { writeText("dex\n035\u0000 $id") }
        val manifest = ShardManifest(id, name, version, "Ada", "com.example.Shard", 1, 26, emptyList(), uses)
        return File(work, "$id-$version.gwp").also {
            ShardPackageWriter.write(
                it,
                manifest,
                linkedMapOf(
                    "classes.dex" to dex,
                    "icon.svg" to File(dir, "icon.svg").apply { writeText("<svg/>") },
                    "words/en.json" to File(dir, "words/en.json").apply { parentFile?.mkdirs(); writeText("{}") },
                ),
                key,
            )
        }.readBytes()
    }

    private fun sha256(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun communityJson(
        id: String,
        name: String,
        category: String,
        key: ShardSigningKey,
        gwpBytes: ByteArray,
        description: String = "$name description",
        publisher: String = "Ada",
        uses: List<String> = listOf("network"),
        requires: List<String> = emptyList(),
        apiVersion: Int = 1,
    ): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("description", description)
        .put("category", category)
        .put("version", "1.0.0")
        .put("publisher", publisher)
        .put("apiVersion", apiVersion)
        .put("minSdk", 26)
        .put("abis", JSONArray())
        .put("uses", JSONArray(uses))
        .put("requires", JSONArray(requires))
        .put("key", key.publicKey.fingerprint)
        .put("license", "MIT")
        .put("source", "https://github.com/ada/$id")
        .put("official", false)
        .put("link", "https://www.glassworks.dev/shards/$id.gwp")
        .put(
            "gwp",
            JSONObject()
                .put("url", "https://github.com/ada/$id/releases/download/v1.0.0/$id-1.0.0.gwp")
                .put("sha256", sha256(gwpBytes))
                .put("size", gwpBytes.size),
        )

    @Test fun `renders community shards with metadata, escaping, compatibility checks, search, category filter, and HA admin gating`() {
        val bellBytes = buildGwp("doorbell", "Doorbell", "1.0.0", keyA)
        val camBytes = buildGwp("camwatch", "CamWatch", "1.0.0", keyB, uses = listOf("camera"))
        val index = JSONObject().put(
            "format", 1,
        ).put(
            "shards",
            JSONArray(
                listOf(
                    communityJson(
                        "doorbell",
                        "Doorbell <script>alert(1)</script>",
                        "doorbell",
                        keyA,
                        bellBytes,
                        description = "Doorbell description & \"quotes\"",
                    ),
                    communityJson("camwatch", "CamWatch", "camera", keyB, camBytes, uses = listOf("camera"), requires = listOf("camera")),
                ),
            ),
        ).toString()

        val customUrl = "https://custom.example.com/feed.json?token=secret123"
        val customFeed = JSONObject().put("format", 1).put("shards", JSONArray()).toString()
        var failCustom = false

        val links = ShardLinks { url, _, _ ->
            when (url) {
                HostedCatalog.DEFAULT_URL -> ShardLinks.Fetched(ByteArrayInputStream(index.toByteArray()), null, null)
                customUrl -> if (failCustom) throw IOException("offline") else ShardLinks.Fetched(ByteArrayInputStream(customFeed.toByteArray()), null, null)
                "https://www.glassworks.dev/shards/doorbell.gwp" -> ShardLinks.Fetched(ByteArrayInputStream(bellBytes), null, null)
                else -> throw IOException("no route")
            }
        }
        val hosted = HostedCatalog(links, { app.getSharedPreferences("mkt_h1", Context.MODE_PRIVATE) }, File(work, "art"), { it() })
        hosted.refresh()
        val catalogs = CommunityCatalogs(links, { app.getSharedPreferences("mkt_c1", Context.MODE_PRIVATE) }, { it() })
        assertEquals(CommunityCatalogs.AddResult.Added, catalogs.add(customUrl))
        failCustom = true
        catalogs.refresh(force = true)

        val updates = host.updates(links) { it() }
        val manage = ManageShards(host, links, updates, { 8L shl 30 }, {}, hosted = hosted, catalogs = catalogs, hasHardware = { it != "camera" })

        val adminHtml = manage.cards("csrf-1", homeAssistant = true, waiting = null, problem = null)
        assertTrue(adminHtml.contains("Community shards"))
        assertTrue(adminHtml.contains("Not reviewed by Glassworks."))
        // Hostile script tags are HTML-escaped
        assertFalse(adminHtml.contains("<script>"))
        assertTrue(adminHtml.contains("&lt;script&gt;alert(1)&lt;/script&gt;"))
        assertTrue(adminHtml.contains("expected_key"))
        assertTrue(adminHtml.contains("expected_id"))
        // Failed custom catalog renders real unescaped class="fix" and hides ?token=secret123 from display
        assertTrue(adminHtml.contains("<span class=\"fix\">"))
        assertFalse(adminHtml.contains("secret123"))
        assertTrue(adminHtml.contains("It needs a camera, and this panel has none."))

        // Search filter
        val filtered = manage.cards("csrf-1", homeAssistant = true, waiting = null, problem = null, query = mapOf("q" to "door"))
        assertTrue(filtered.contains("Doorbell description"))
        assertFalse(filtered.contains("CamWatch description"))

        // Category filter
        val byCat = manage.cards("csrf-1", homeAssistant = true, waiting = null, problem = null, query = mapOf("cat" to "camera"))
        assertTrue(byCat.contains("CamWatch description"))
        assertFalse(byCat.contains("Doorbell description"))

        // Non-HA admin gets no Review & install / Refresh / Add controls and sees only host of custom catalog
        val codeOnly = manage.cards("csrf-1", homeAssistant = false, waiting = null, problem = null)
        assertFalse(codeOnly.contains("Review and install"))
        assertFalse(codeOnly.contains(ManageShards.CATALOG_REFRESH))
        assertFalse(codeOnly.contains(ManageShards.CATALOG_ADD))
        assertTrue(codeOnly.contains("custom.example.com"))
        assertFalse(codeOnly.contains("/feed.json"))
    }

    @Test fun `fromLink enforces expected_key and expected_id from marketplace and refuses mismatches`() {
        val bellBytes = buildGwp("doorbell", "Doorbell", "1.0.0", keyA)
        val links = ShardLinks { url, _, _ ->
            if (url == "https://www.glassworks.dev/shards/doorbell.gwp") {
                ShardLinks.Fetched(ByteArrayInputStream(bellBytes), null, null)
            } else throw IOException("no route")
        }
        val manage = ManageShards(host, links, host.updates(links) { it() }, { 8L shl 30 }, {})

        // Wrong expected key -> refused and nothing staged
        val wrongKey = manage.fromLink("https://www.glassworks.dev/shards/doorbell.gwp", "sess-1", expectedKey = keyB.publicKey.fingerprint, expectedId = "doorbell")
        assertTrue(wrongKey is ManageShards.Result.Refused)
        assertTrue((wrongKey as ManageShards.Result.Refused).why.contains("different key"))
        assertEquals(null, manage.waitingFor("sess-1"))

        // Same key but different shard id -> refused and nothing staged
        val wrongId = manage.fromLink("https://www.glassworks.dev/shards/doorbell.gwp", "sess-1", expectedKey = keyA.publicKey.fingerprint, expectedId = "otherid")
        assertTrue(wrongId is ManageShards.Result.Refused)
        assertTrue((wrongId as ManageShards.Result.Refused).why.contains("wasn't the shard"))
        assertEquals(null, manage.waitingFor("sess-1"))

        // Matching key and id -> staged and waiting on install screen (still requires panel code to install)
        val ok = manage.fromLink("https://www.glassworks.dev/shards/doorbell.gwp", "sess-1", expectedKey = keyA.publicKey.fingerprint, expectedId = "doorbell")
        assertTrue(ok is ManageShards.Result.Staged)
        assertEquals("doorbell", (ok as ManageShards.Result.Staged).pending.staged.manifest.id)
    }
}

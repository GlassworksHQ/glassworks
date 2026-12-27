/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

/**
 * The hosted shard catalog fetcher and cache (#941): conditional GETs, fail-closed caching, merging newer or newly
 * published official shards with the shipped catalog, and bounded validated WebP artwork caching.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HostedCatalogTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val officialKey = OfficialShards.keys.first().fingerprint
    private val artDir = Files.createTempDirectory("shard-art").toFile()
    private var clock = 10_000_000L

    private fun validWebp(): ByteArray = byteArrayOf(
        'R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte(),
        4, 0, 0, 0,
        'W'.code.toByte(), 'E'.code.toByte(), 'B'.code.toByte(), 'P'.code.toByte(),
        'V'.code.toByte(), 'P'.code.toByte(), '8'.code.toByte(), ' '.code.toByte(),
    )

    private fun entry(id: String, version: String, released: Boolean = true, artwork: String? = HostedCatalog.artworkUrl(id)): JSONObject =
        JSONObject()
            .put("id", id)
            .put("name", id.replaceFirstChar(Char::uppercase))
            .put("description", "$id description")
            .put("version", version)
            .put("publisher", "Glassworks")
            .put("apiVersion", 2)
            .put("minSdk", 26)
            .put("abis", JSONArray())
            .put("uses", JSONArray(listOf("network")))
            .put("requires", JSONArray())
            .put("key", officialKey)
            .put("license", "MIT")
            .put("source", "https://github.com/GlassworksHQ/glassworks/tree/main/shards/$id")
            .put("official", true)
            .put(
                "gwp",
                if (!released) JSONObject.NULL
                else JSONObject().put("url", OfficialCatalog.url(id, version)).put("sha256", "ab".repeat(32)).put("size", 2048),
            )
            .apply { if (artwork != null) put("artwork", artwork) }

    private fun indexJson(vararg entries: JSONObject) =
        JSONObject().put("format", 1).put("shards", JSONArray(entries.toList())).toString()

    private fun shippedCatalog(vararg entries: JSONObject): OfficialCatalog {
        val cleaned = entries.map { e ->
            JSONObject(e.toString()).apply {
                remove("official")
                remove("artwork")
            }
        }
        return OfficialCatalog.parse(JSONObject().put("format", 1).put("shards", JSONArray(cleaned)).toString())
    }

    @Test fun `discovers newly published official shards and caches their WebP artwork`() {
        val webp = validWebp()
        val fetchedUrls = ArrayList<String>()
        val links = ShardLinks { url, _, _ ->
            fetchedUrls += url
            when (url) {
                HostedCatalog.DEFAULT_URL -> ShardLinks.Fetched(
                    ByteArrayInputStream(indexJson(entry("photos", "1.0.0"), entry("weather", "1.0.0")).toByteArray()),
                    etag = "\"v1\"",
                    lastModified = null,
                )
                HostedCatalog.artworkUrl("weather") -> ShardLinks.Fetched(ByteArrayInputStream(webp), null, null)
                else -> throw IOException("unexpected $url")
            }
        }
        val prefs = app.getSharedPreferences("hosted_test_1", Context.MODE_PRIVATE)
        val hosted = HostedCatalog(links, { prefs }, artDir, { it() }, now = { clock })
        val shipped = shippedCatalog(entry("photos", "1.0.0"))

        hosted.refresh()

        val merged = hosted.official(shipped)
        assertEquals(listOf("photos", "weather"), merged.entries.map { it.id })
        // Bundled photos artwork is not fetched remotely; new shard weather artwork is fetched and cached.
        assertEquals(listOf(HostedCatalog.DEFAULT_URL, HostedCatalog.artworkUrl("weather")), fetchedUrls)
        assertArrayEquals(webp, hosted.artwork("weather")!!.use { it.readBytes() })
    }

    @Test fun `upgrades shipped preview or older version, and never downgrades below shipped`() {
        val hostedJson = indexJson(
            entry("photos", "1.0.0"), // older than shipped 1.1.0 -> must NOT downgrade
            entry("nowplaying", "1.0.0", released = true), // shipped had gwp=null -> upgrades to released
            entry("gestures", "1.2.0", released = true), // newer than shipped 1.0.0 -> upgrades
        )
        val links = ShardLinks { url, _, _ ->
            if (url == HostedCatalog.DEFAULT_URL) ShardLinks.Fetched(ByteArrayInputStream(hostedJson.toByteArray()), null, null)
            else throw IOException("no art")
        }
        val prefs = app.getSharedPreferences("hosted_test_2", Context.MODE_PRIVATE)
        val hosted = HostedCatalog(links, { prefs }, artDir, { it() }, now = { clock })
        val shipped = shippedCatalog(
            entry("photos", "1.1.0", released = true),
            entry("nowplaying", "1.0.0", released = false),
            entry("gestures", "1.0.0", released = true),
        )

        hosted.refresh()
        val merged = hosted.official(shipped)
        assertEquals("1.1.0", merged.entry("photos")!!.version)
        assertTrue(merged.entry("nowplaying")!!.gwp != null)
        assertEquals("1.2.0", merged.entry("gestures")!!.version)
    }

    @Test fun `throttles fetches to INTERVAL_MS, sends ETag on refresh, and keeps cache on error or invalid JSON`() {
        val etagsSeen = ArrayList<String?>()
        var response: () -> ShardLinks.Fetched = {
            ShardLinks.Fetched(ByteArrayInputStream(indexJson(entry("weather", "1.0.0", artwork = null)).toByteArray()), "\"etag-1\"", null)
        }
        val links = ShardLinks { _, etag, _ ->
            etagsSeen += etag
            response()
        }
        val prefs = app.getSharedPreferences("hosted_test_3", Context.MODE_PRIVATE)
        val hosted = HostedCatalog(links, { prefs }, artDir, { it() }, now = { clock })

        hosted.refresh()
        assertEquals(listOf<String?>(null), etagsSeen)
        assertEquals(listOf("weather"), hosted.official(OfficialCatalog(emptyList())).entries.map { it.id })

        // Within INTERVAL_MS: skipped unless forced
        clock += 10_000L
        hosted.refresh()
        assertEquals(1, etagsSeen.size)

        // After INTERVAL_MS: sends ETag and handles 304 Not Modified
        clock += HostedCatalog.INTERVAL_MS
        response = { ShardLinks.Fetched(null, "\"etag-1\"", null) }
        hosted.refresh()
        assertEquals(listOf(null, "\"etag-1\""), etagsSeen)
        assertEquals(listOf("weather"), hosted.official(OfficialCatalog(emptyList())).entries.map { it.id })

        // Corrupt response on forced refresh keeps the last validated cache intact
        response = { ShardLinks.Fetched(ByteArrayInputStream("{not valid".toByteArray()), "\"etag-2\"", null) }
        hosted.refresh(force = true)
        assertEquals(listOf("weather"), hosted.official(OfficialCatalog(emptyList())).entries.map { it.id })

        // Network error keeps cache intact
        response = { throw IOException("offline") }
        hosted.refresh(force = true)
        assertEquals(listOf("weather"), hosted.official(OfficialCatalog(emptyList())).entries.map { it.id })
    }

    @Test fun `rejects non-WebP or oversized artwork without writing cache`() {
        val links = ShardLinks { url, _, _ ->
            when (url) {
                HostedCatalog.DEFAULT_URL -> ShardLinks.Fetched(
                    ByteArrayInputStream(indexJson(entry("weather", "1.0.0"), entry("chime", "1.0.0")).toByteArray()),
                    null, null,
                )
                HostedCatalog.artworkUrl("weather") -> ShardLinks.Fetched(ByteArrayInputStream("not-a-webp-image!".toByteArray()), null, null)
                HostedCatalog.artworkUrl("chime") -> ShardLinks.Fetched(ByteArrayInputStream(ByteArray(HostedCatalog.MAX_ARTWORK_BYTES + 1)), null, null)
                else -> throw IOException("unexpected $url")
            }
        }
        val prefs = app.getSharedPreferences("hosted_test_4", Context.MODE_PRIVATE)
        val hosted = HostedCatalog(links, { prefs }, artDir, { it() }, now = { clock })
        hosted.refresh()

        assertNull(hosted.artwork("weather"))
        assertNull(hosted.artwork("chime"))
        assertTrue(File(artDir, "weather.webp").exists().not())
        assertTrue(File(artDir, "chime.webp").exists().not())
    }
}

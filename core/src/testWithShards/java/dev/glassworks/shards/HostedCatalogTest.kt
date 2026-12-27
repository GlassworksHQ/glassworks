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
 * published official shards with the shipped catalog, bounded WebP dimension validation, and factory reset cleanup.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HostedCatalogTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val officialKey = OfficialShards.keys.first().fingerprint
    private val artDir = Files.createTempDirectory("shard-art").toFile()
    private var clock = 10_000_000L

    /** Builds a minimal valid VP8X WebP header declaring [width]×[height]. */
    private fun vp8xWebp(width: Int, height: Int): ByteArray {
        val b = ByteArray(30)
        "RIFF".toByteArray().copyInto(b, 0)
        b[4] = 22
        "WEBP".toByteArray().copyInto(b, 8)
        "VP8X".toByteArray().copyInto(b, 12)
        b[16] = 10
        val w = width - 1
        val h = height - 1
        b[24] = (w and 0xFF).toByte()
        b[25] = ((w shr 8) and 0xFF).toByte()
        b[26] = ((w shr 16) and 0xFF).toByte()
        b[27] = (h and 0xFF).toByte()
        b[28] = ((h shr 8) and 0xFF).toByte()
        b[29] = ((h shr 16) and 0xFF).toByte()
        return b
    }

    private fun entry(
        id: String,
        version: String,
        released: Boolean = true,
        apiVersion: Int = 2,
        artwork: String? = HostedCatalog.artworkUrl(id),
    ): JSONObject = JSONObject()
        .put("id", id)
        .put("name", id.replaceFirstChar(Char::uppercase))
        .put("description", "$id description")
        .put("version", version)
        .put("publisher", "Glassworks")
        .put("apiVersion", apiVersion)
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
        val webp = vp8xWebp(480, 204)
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
        assertEquals(listOf(HostedCatalog.DEFAULT_URL, HostedCatalog.artworkUrl("weather")), fetchedUrls)
        assertArrayEquals(webp, hosted.artwork("weather")!!.use { it.readBytes() })
    }

    @Test fun `never hides a runnable shipped release behind a preview, downgrade, or incompatible hosted version`() {
        val hostedJson = indexJson(
            entry("photos", "1.0.0"), // older than shipped 1.1.0 -> must NOT downgrade
            entry("nowplaying", "1.0.0", released = true), // shipped had gwp=null -> upgrades to released
            entry("gestures", "1.2.0", released = true), // newer runnable -> upgrades
            entry("intercom", "2.0.0", released = false), // newer preview -> must NOT hide released shipped 1.0.0
            entry("clock", "2.0.0", released = true, apiVersion = 3), // newer but incompatible -> must NOT hide runnable 1.0.0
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
            entry("intercom", "1.0.0", released = true),
            entry("clock", "1.0.0", released = true, apiVersion = 2),
        )

        hosted.refresh()
        val merged = hosted.official(shipped, canRun = { it.apiVersion <= 2 })
        assertEquals("1.1.0", merged.entry("photos")!!.version)
        assertTrue(merged.entry("nowplaying")!!.gwp != null)
        assertEquals("1.2.0", merged.entry("gestures")!!.version)
        assertEquals("1.0.0", merged.entry("intercom")!!.version)
        assertTrue(merged.entry("intercom")!!.gwp != null)
        assertEquals("1.0.0", merged.entry("clock")!!.version)
    }

    @Test fun `throttles fetches, retries failures sooner, handles clock skew, sends ETag, and keeps cache on error`() {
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

        // Backwards clock skew is treated as due
        clock -= 60_000L
        response = { ShardLinks.Fetched(null, "\"etag-1\"", null) }
        hosted.refresh()
        assertEquals(listOf(null, "\"etag-1\""), etagsSeen)

        // Failed refresh keeps cache intact and retries after RETRY_MS (not full hour)
        response = { throw IOException("offline") }
        hosted.refresh(force = true)
        assertEquals(listOf("weather"), hosted.official(OfficialCatalog(emptyList())).entries.map { it.id })
        assertEquals(3, etagsSeen.size)

        clock += HostedCatalog.RETRY_MS - 1_000L
        hosted.refresh()
        assertEquals(3, etagsSeen.size)

        clock += 2_000L
        hosted.refresh()
        assertEquals(4, etagsSeen.size)
    }

    @Test fun `rejects non-WebP, oversized bytes, and WebP dimension bombs without writing cache`() {
        val bomb = vp8xWebp(16383, 16383)
        val links = ShardLinks { url, _, _ ->
            when (url) {
                HostedCatalog.DEFAULT_URL -> ShardLinks.Fetched(
                    ByteArrayInputStream(indexJson(entry("weather", "1.0.0"), entry("chime", "1.0.0"), entry("bomb", "1.0.0")).toByteArray()),
                    null, null,
                )
                HostedCatalog.artworkUrl("weather") -> ShardLinks.Fetched(ByteArrayInputStream("not-a-webp-image!".toByteArray()), null, null)
                HostedCatalog.artworkUrl("chime") -> ShardLinks.Fetched(ByteArrayInputStream(ByteArray(HostedCatalog.MAX_ARTWORK_BYTES + 1)), null, null)
                HostedCatalog.artworkUrl("bomb") -> ShardLinks.Fetched(ByteArrayInputStream(bomb), null, null)
                else -> throw IOException("unexpected $url")
            }
        }
        val prefs = app.getSharedPreferences("hosted_test_4", Context.MODE_PRIVATE)
        val hosted = HostedCatalog(links, { prefs }, artDir, { it() }, now = { clock })
        hosted.refresh()

        assertNull(hosted.artwork("weather"))
        assertNull(hosted.artwork("chime"))
        assertNull(hosted.artwork("bomb"))
        assertTrue(!File(artDir, "bomb.webp").exists())
    }

    @Test fun `clear invalidates in-memory memo, prefs, and cached artwork`() {
        val webp = vp8xWebp(480, 204)
        val links = ShardLinks { url, _, _ ->
            when (url) {
                HostedCatalog.DEFAULT_URL -> ShardLinks.Fetched(ByteArrayInputStream(indexJson(entry("weather", "1.0.0")).toByteArray()), null, null)
                HostedCatalog.artworkUrl("weather") -> ShardLinks.Fetched(ByteArrayInputStream(webp), null, null)
                else -> throw IOException("unexpected $url")
            }
        }
        val prefs = app.getSharedPreferences("hosted_test_5", Context.MODE_PRIVATE)
        val hosted = HostedCatalog(links, { prefs }, artDir, { it() }, now = { clock })
        hosted.refresh()
        assertEquals(listOf("weather"), hosted.official(OfficialCatalog(emptyList())).entries.map { it.id })
        assertTrue(hosted.artwork("weather") != null)

        assertTrue(hosted.clear())
        assertTrue(hosted.official(OfficialCatalog(emptyList())).entries.isEmpty())
        assertNull(hosted.artwork("weather"))
    }
}

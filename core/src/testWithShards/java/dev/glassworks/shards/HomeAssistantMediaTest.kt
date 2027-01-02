/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import dev.glassworks.shard.HomeAssistantImage
import dev.glassworks.shard.HomeAssistantMedia
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

class HomeAssistantMediaTest {
    @Test fun sdkExposesOnlyLabelsHandlesAndTheCallersOutput() {
        assertEquals(setOf("list", "copy"), HomeAssistantMedia::class.java.declaredMethods.map { it.name }.toSet())
        val list = HomeAssistantMedia::class.java.getMethod("list", String::class.java)
        assertEquals(List::class.java, list.returnType)
        assertTrue(list.genericReturnType.typeName.contains(HomeAssistantImage::class.java.name))
        val copy = HomeAssistantMedia::class.java.getMethod("copy", String::class.java, OutputStream::class.java)
        assertEquals(Boolean::class.javaPrimitiveType, copy.returnType)
        assertEquals(mapOf("id" to String::class.java, "title" to String::class.java),
            HomeAssistantImage::class.java.declaredFields.associate { it.name to it.type })
    }

    @Test fun exposesNeitherUrlsNorQueryParametersAndOnlyFetchesDirectChildren() {
        val folder = requireNotNull(HaPhotos.folderId("media-source://media_source/local/Trips"))
        assertEquals(folder, HaPhotos.folderId("Trips"))
        val file = "$folder/Beach.jpg"
        val items = listOf(
            file to "https://example.invalid/image.jpg?signature=redacted",
            "$folder/other.jpg?key=value" to "test",
            "$folder/sub/file.jpg" to "test",
            "https://example.invalid/photo" to "test",
            "$folder/sun.jpg" to "Sunset",
        )
        val (photos, ids) = HaPhotos.handles(folder, items, 1)
        assertEquals(listOf("Beach.jpg", "Sunset"), photos.map { it.title })
        assertEquals(file, ids[photos.first().id])
        assertTrue(photos.all { it.id.matches(Regex("[0-9-]+")) })
        assertNull(HaPhotos.handles(folder, items, 2).second[photos.first().id])
        for (bad in listOf("../other", "foo//bar", "/../other", "%2e%2e", "https://example.invalid")) {
            assertNull(HaPhotos.folderId(bad))
        }
        val base = "http://homeassistant.local:8123"
        assertEquals("$base/media/a", HaPhotos.sameOrigin(base, "/media/a").toString())
        assertNull(HaPhotos.sameOrigin(base, "//example.invalid/photo"))
        assertNull(HaPhotos.sameOrigin(base, "https://example.invalid/photo"))
    }

    @Test fun perShardLimitUsesARollingMinute() {
        var now = 0L
        val rate = PhotoRate { now }
        repeat(12) { assertTrue(rate.admit()) }
        now = 59_999
        assertFalse(rate.admit())
        assertTrue(PhotoRate { now }.admit())
        now++
        assertTrue(rate.admit())
    }

    private class Response(private val status: Int, private var size: Int) :
        HttpURLConnection(URL("http://homeassistant.local/media/test")) {
        var closed = false
        override fun connect() {}
        override fun disconnect() { closed = true }
        override fun usingProxy() = false
        override fun getResponseCode(): Int = if (status < 0) throw IOException() else status
        override fun getContentType() = "image/jpeg"
        override fun getContentLength() = -1
        override fun getInputStream() = object : InputStream() {
            override fun read() = error("buffered reads only")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (size == 0) return -1
                return minOf(size, len).also { size -= it }
            }
        }
    }

    @Test fun refusalOrTransportFailureIsQuietAndEmpty() {
        for (status in listOf(401, 302, 500, -1)) {
            val out = ByteArrayOutputStream()
            val response = Response(status, 42)
            assertFalse(HaPhotos.download(response, out) { true })
            assertEquals(0, out.size())
            assertFalse(response.instanceFollowRedirects)
            assertTrue(response.closed)
        }
    }

    @Test fun evenUnadvertisedLengthCannotExceedTheCap() {
        var written = 0
        val sink = object : OutputStream() {
            override fun write(b: Int) { written++ }
            override fun write(b: ByteArray, off: Int, len: Int) { written += len }
        }
        assertTrue(HaPhotos.download(Response(200, HaPhotos.MAX_BYTES), sink) { true })
        assertEquals(HaPhotos.MAX_BYTES, written)
        written = 0
        assertFalse(HaPhotos.download(Response(200, HaPhotos.MAX_BYTES + 1), sink) { true })
        assertTrue(written <= HaPhotos.MAX_BYTES)
    }
}

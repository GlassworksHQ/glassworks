/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.web.HttpResponse
import dev.glassworks.web.HttpServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.util.zip.GZIPOutputStream

/** Android transparently decodes gzip. The host JDK leaves Content-Length intact. */
class IslandGzipDeviceTest {
    @Test
    fun compressedScriptLoadsWhileAllCameraSlotsAreBusy() {
        val script = "export default 42".toByteArray()
        val compressed = ByteArrayOutputStream().apply { GZIPOutputStream(this).use { it.write(script) } }.toByteArray()
        val ha = HttpServer(0, { req ->
            when (req.path) {
                "/hacsfiles/card.js" -> {
                    if ("gzip" !in req.headers["accept-encoding"].orEmpty()) return@HttpServer HttpResponse.text(400, "expected gzip")
                    HttpResponse(200, mapOf("Content-Type" to "application/javascript", "Content-Encoding" to "gzip"), compressed)
                }
                "/api/camera_proxy_stream/cam" -> HttpResponse(
                    200, mapOf("Content-Type" to "multipart/x-mixed-replace; boundary=f", "Connection" to "close"),
                    ByteArray(0), HttpResponse.Upgrade(0) { input, out ->
                        out.write("--f\r\n\r\nFRAME\r\n".toByteArray())
                        out.flush()
                        while (input.read() >= 0) {}
                    },
                )
                else -> HttpResponse.text(404, "unknown")
            }
        }, bindAddress = InetAddress.getByName("127.0.0.1"), workers = 4, upgradeThreads = 16)
        ha.start()
        val origin = "http://127.0.0.1:${ha.localPort}"
        val server = VitroIslandServer(haBase = { origin }, accessToken = { null })
        val clients = ArrayList<HttpURLConnection>()
        fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
            readTimeout = 5_000
            clients += this
        }
        try {
            val direct = open("$origin/hacsfiles/card.js")
            assertEquals(200, direct.responseCode)
            assertEquals("decoded response has no length", -1, direct.contentLength)
            assertArrayEquals(script, direct.inputStream.use { it.readBytes() })
            val base = server.ensureStarted() + server.capPath
            val cameras = List(VitroIslandServer.MAX_STREAMS) {
                val camera = open("$base/api/camera_proxy_stream/cam")
                assertEquals(200, camera.responseCode)
                assertEquals("--f", camera.inputStream.bufferedReader().readLine())
                camera
            }
            val proxied = open("$base/hacsfiles/card.js")
            assertEquals("gzip script with ${cameras.size} cameras open", 200, proxied.responseCode)
            assertArrayEquals(script, proxied.inputStream.use { it.readBytes() })
            assertEquals(script.size, proxied.contentLength)
        } finally {
            clients.forEach { it.disconnect() }
            server.stop()
            ha.stop()
        }
    }
}

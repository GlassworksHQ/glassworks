/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.app.Application
import android.content.Context
import dev.glassworks.platform.AppBuild
import dev.glassworks.shards.ShardHost
import dev.glassworks.shards.ShardLinks
import dev.glassworks.shards.ShardUpdates
import dev.glassworks.web.HttpResponse
import dev.glassworks.web.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.InetAddress
import javax.net.SocketFactory

/** Uploads over a slow connection, through the real server with its four workers: the panel goes on answering everyone else. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ManageSlowUploadsTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun fixture(): ManageFixture {
        val host = ShardHost(app, AppBuild("1.2.0", 10200, debug = false))
        val links = ShardLinks { _, _, _ -> throw IOException("HTTP 404") }
        lateinit var f: ManageFixture
        val updates = ShardUpdates(host.store, links, { app.getSharedPreferences("u", Context.MODE_PRIVATE) }, background = { it() }, now = { f.now })
        f = ManageFixture(shards = ManageShards(host, links, updates, freeSpace = { 4L shl 30 }, restart = {}, now = { f.now }))
        return f
    }

    /** A browser signed in with the panel's code: it may upload a backup, and no shard. */
    private fun withCode(f: ManageFixture) = f.Browser(remote = "192.0.2.78").also { b ->
        b.get("/")
        b.post("/manage/code", mapOf("next" to "/"))
        b.post("/manage/code", mapOf("next" to "/", "code" to f.shown.last()!!.code))
    }

    /** As many uploads to [path] as the server has workers, each with its first bytes only; what another request gets meanwhile. */
    private fun answerDuring(f: ManageFixture, b: ManageFixture.Browser, path: String): String {
        val server = HttpServer(0, f.server::handle, bindAddress = InetAddress.getLoopbackAddress(), streamed = f.server::streams)
        server.start()
        val at = "127.0.0.1:${server.localPort}"
        val cookie = b.cookies.entries.joinToString("; ") { (k, v) -> "$k=$v" }
        val csrf = HttpServer.enc(b.csrf())
        fun send(text: String) = SocketFactory.getDefault().createSocket("127.0.0.1", server.localPort).also { s -> s.getOutputStream().apply { write(text.toByteArray()); flush() } }
        val slow = List(4) {
            send("POST $path?csrf=$csrf HTTP/1.1\r\nHost: $at\r\nOrigin: http://$at\r\nCookie: $cookie\r\n" +
                "Content-Type: multipart/form-data; boundary=XX\r\nContent-Length: 1000000\r\n\r\n--XX\r\n")
        }
        try {
            return send("GET /manage/js/copy.js HTTP/1.1\r\nHost: $at\r\n\r\n").use { s ->
                s.soTimeout = 10_000
                s.getInputStream().bufferedReader().readLine().orEmpty()
            }
        } finally {
            slow.forEach { it.close() }
            server.stop()
        }
    }

    @Test fun thePanelAnswersDuringSlowUploads() {
        for (path in listOf(ManageShards.UPLOAD, ManageBackup.UPLOAD)) {
            val f = fixture()
            assertEquals(path, "HTTP/1.1 200 OK", answerDuring(f, withCode(f), path))
        }
    }

    /** One backup comes in at a time: another meanwhile is told to try again, and the next one after it is taken. */
    @Test fun aBackupDuringAnotherIsToldToTryAgain() {
        val f = fixture()
        val b = withCode(f)
        val csrf = b.csrf()
        val form = "--XX\r\nContent-Disposition: form-data; name=\"${ManageBackup.FIELD}\"; filename=\"a\"\r\n\r\nnot one\r\n--XX--\r\n".toByteArray()
        fun upload(onRead: () -> Unit = {}) = b.upload(form, "multipart/form-data; boundary=XX", csrf, path = ManageBackup.UPLOAD, onRead = onRead)
        var other: HttpResponse? = null
        val first = upload { if (other == null) other = upload() }
        val meanwhile = b.follow(other!!).text()
        assertTrue("The panel is busy. Try again in a moment." in meanwhile)
        for (r in listOf(first, upload())) assertTrue("read as ever", "That isn't a Glassworks backup file." in b.follow(r).text().replace("&#39;", "'"))
    }
}

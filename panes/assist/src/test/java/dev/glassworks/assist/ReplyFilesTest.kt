/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ReplyFilesTest {
    @Test fun aFolderThatCannotBeMadeIsNoReplyAndNoCrash() {
        val taken = File.createTempFile("taken", null) // a file where the folder should be, as a full disk leaves none
        try {
            assertNull(ReplyDownload("http://127.0.0.1:1/a.mp3", File(taken, "replies")).get())
        } finally {
            taken.delete()
        }
    }

    /**
     * Home Assistant answers and then sends nothing more: closing ends it, and leaves no file. The answer says no length: with one, Java's own
     * client doesn't let go of a connection that is being read, but waits for the read's timeout. Android's does.
     */
    @Test fun closingEndsADownloadThatHangsAndLeavesNoFile() {
        val dir = java.nio.file.Files.createTempDirectory("replies").toFile()
        java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val asked = java.util.concurrent.CountDownLatch(1)
            Thread {
                val s = server.accept()
                s.getInputStream().read()
                s.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\nabc".toByteArray()); flush() }
                asked.countDown()
            }.apply { isDaemon = true }.start()
            val load = ReplyDownload("http://127.0.0.1:${server.localPort}/a.mp3", dir)
            var got: LoadedReply? = LoadedReply(dir, 1)
            val t = Thread { got = load.get() }.apply { start() }
            assertTrue(asked.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val closed = System.nanoTime()
            load.close()
            t.join(5_000)
            assertFalse("it still waits", t.isAlive)
            assertTrue("closing ended it, not the read's timeout", System.nanoTime() - closed < 10_000_000_000)
            assertNull(got)
            assertEquals(emptyList<File>(), dir.listFiles().orEmpty().toList())
        }
        val late = ReplyDownload("http://127.0.0.1:1/a.mp3", dir).apply { close() }
        assertNull("closed before it began", late.get())
        assertEquals(emptyList<File>(), dir.listFiles().orEmpty().toList())
        dir.delete()
    }
}

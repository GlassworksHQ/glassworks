/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.content.ContextWrapper
import dev.glassworks.shard.testing.FakeShardContext
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The owner's ringtone: downloaded once, kept until another one works, and never half a file. */
class OwnSoundTest {
    private val context = FakeShardContext(ContextWrapper(null), "intercom")
    private val prefs = context.prefs
    private var answer: (URL) -> InputStream = { ByteArrayInputStream("one".toByteArray()) }
    private var status = 200
    private val asked = ArrayList<String>()
    private val logged = ArrayList<String>()
    private var playable = true
    private var closing: (URL) -> Unit = {}

    private inner class Connection(url: URL) : HttpURLConnection(url) {
        override fun connect() {}
        override fun disconnect() = closing(url)
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getInputStream() = answer(url)
    }

    private val sound = OwnSound(prefs, context.files, {}, { playable }, { synchronized(logged) { logged += it } }) { u ->
        synchronized(asked) { asked += u.toString() }
        Connection(u)
    }

    private fun line() = sound.line(context.words)
    private fun set(address: String) {
        prefs.values["ringtone_address"] = address
        sound.set()
    }
    private fun settled(): String {
        val until = System.nanoTime() + 5_000_000_000
        while (line() == "intercom.ringtone.downloading" && System.nanoTime() < until) Thread.sleep(5)
        return line()
    }
    private fun onlyFiles(vararg names: String) = assertEquals(names.toList(), context.files.list().orEmpty().sorted())

    @Test fun `an address becomes a sound on the panel, and an empty one forgets it`() {
        assertEquals("intercom.ringtone.none", line())
        set(" http://192.0.2.5/ring.mp3 ")
        assertEquals("intercom.ringtone.ready", settled())
        assertEquals("one", sound.file!!.readText())
        assertEquals(listOf("http://192.0.2.5/ring.mp3"), asked)
        onlyFiles("ringtone")

        set("")
        assertEquals("intercom.ringtone.none", line())
        assertNull(sound.file)
        onlyFiles()
    }

    @Test fun `a try that fails says why and keeps the sound it had`() {
        set("http://192.0.2.5/ring.mp3")
        settled()
        fun fails(why: String, address: String = "https://192.0.2.5/two.mp3?token=secret") {
            set(address)
            assertEquals("intercom.ringtone.failed(why=intercom.ringtone.problem.$why(size=10))", settled())
            assertEquals("one", sound.file!!.readText())
            onlyFiles("ringtone")
        }
        answer = { ByteArrayInputStream("two".toByteArray()) }
        status = 404
        fails("download")
        status = 200
        answer = { throw IOException("reset") }
        fails("download")
        answer = { throw IllegalArgumentException("what Android's client throws") }
        fails("download")
        answer = { Endless() }
        fails("too_large")
        answer = { ByteArrayInputStream("a web page".toByteArray()) }
        playable = false
        fails("not_audio")
        for (bad in listOf("ring.mp3", "file:///sdcard/ring.mp3", "ftp://192.0.2.5/ring.mp3", "http:///ring.mp3", "http://me:secret@192.0.2.5/ring.mp3")) {
            fails("address", bad)
        }
        assertFalse("an address can hold a token", logged.any { "secret" in it || "192.0.2.5" in it })
    }

    @Test fun `a newer address wins over a download still going`() {
        val going = CountDownLatch(1)
        val go = CountDownLatch(1)
        answer = { u ->
            if (u.path == "/slow.mp3") { going.countDown(); go.await(5, TimeUnit.SECONDS); ByteArrayInputStream("slow".toByteArray()) }
            else ByteArrayInputStream("new".toByteArray())
        }
        set("http://192.0.2.5/slow.mp3")
        assertTrue(going.await(5, TimeUnit.SECONDS))
        set("http://192.0.2.5/new.mp3")
        assertEquals("intercom.ringtone.ready", settled())
        go.countDown()
        Thread.sleep(200)
        assertEquals("new", sound.file!!.readText())
        assertEquals("http://192.0.2.5/new.mp3", prefs.values["ringtone_kept"])
        assertEquals("intercom.ringtone.ready", line())
        onlyFiles("ringtone")
    }

    /** The settings are made on the main thread too, and say how the download is going. */
    @Test fun `the settings never wait for a connection that takes its time to close`() {
        val going = CountDownLatch(1)
        val closes = CountDownLatch(1)
        val go = CountDownLatch(1)
        answer = { u -> if (u.path == "/slow.mp3") { going.countDown(); go.await(5, TimeUnit.SECONDS) }; ByteArrayInputStream("x".toByteArray()) }
        closing = { u -> if (u.path == "/slow.mp3" && go.count > 0) { closes.countDown(); go.await(5, TimeUnit.SECONDS) } }
        set("http://192.0.2.5/slow.mp3")
        assertTrue(going.await(5, TimeUnit.SECONDS))
        val stops = Thread { sound.stop() }.apply { start() }
        assertTrue(closes.await(5, TimeUnit.SECONDS))
        val from = System.nanoTime()
        line()
        assertTrue("it waited", System.nanoTime() - from < 1_000_000_000)
        go.countDown()
        stops.join(5_000)
    }

    @Test fun `a start tries again what never finished, and leaves alone what did`() {
        sound.resume()
        assertTrue("no address, nothing asked", asked.isEmpty())
        prefs.values["ringtone_address"] = "http://192.0.2.5/ring.mp3"
        sound.resume()
        assertEquals("intercom.ringtone.ready", settled())
        sound.resume()
        assertEquals("once", 1, asked.size)
        File(context.files, "ringtone").delete()
        assertNull(sound.file)
        // The panel starts before its Wi-Fi, with a piece of a download a power cut left: the network's next change does it.
        File(context.files, "ringtone.1.part").writeText("half")
        answer = { throw IOException("no network") }
        sound.resume()
        assertEquals("intercom.ringtone.failed(why=intercom.ringtone.problem.download(size=10))", settled())
        onlyFiles()
        answer = { ByteArrayInputStream("one".toByteArray()) }
        sound.resume()
        settled()
        assertNotNull(sound.file)
    }

    private class Endless : InputStream() {
        override fun read() = 0
        override fun read(b: ByteArray, off: Int, len: Int) = len
    }
}

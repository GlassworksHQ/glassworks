/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.app.Application
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetSocketAddress
import java.util.Optional
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** A sound of the person's own (#3590), from a real server to the file it is kept in. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CustomSoundTest {
    @get:Rule val tmp = TemporaryFolder()

    private val beep = ChimeSound(16_000, ByteArray(8_000) { (it % 50).toByte() }) // 0.25 s
    private val asked = CountDownLatch(1)
    private val gate = CountDownLatch(1)
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = Executors.newCachedThreadPool()
        fun serve(path: String, body: ByteArray, before: () -> Unit = {}) =
            createContext(path) { ex -> before(); ex.sendResponseHeaders(200, body.size.toLong()); ex.responseBody.use { it.write(body) } }
        serve("/beep.wav", beep.toWav())
        serve("/song.wav", ChimeSound(8_000, ByteArray(11 * 16_000)).toWav())
        serve("/adpcm.wav", beep.toWav().also { it[20] = 2 })
        serve("/slow.wav", ChimeSound(8_000, ByteArray(100)).toWav()) { asked.countDown(); gate.await(10, TimeUnit.SECONDS) }
        start()
    }

    var address = ""
    private val file by lazy { File(tmp.root, "sounds/wake.wav") }
    private fun make() = CustomSound(::address, file, changed = {})
    private fun at(name: String) = "http://127.0.0.1:${server.address.port}/$name"

    @After fun tearDown() { gate.countDown(); server.stop(0) }

    private fun CustomSound.setNow(address: String): String? {
        val answer = LinkedBlockingQueue<Optional<String>>()
        set(address) { answer.add(Optional.ofNullable(it)) }
        return answer.poll(10, TimeUnit.SECONDS)!!.orElse(null)
    }

    @Test fun aSoundIsKeptAcrossARestartAndClearingItBringsTheChimeBack() {
        val s = make()
        assertEquals("The built-in chime.", s.line())
        assertNull(s.setNow(at("beep.wav")))
        assertArrayEquals(beep.pcm, s.sound!!.pcm)
        assertEquals(at("beep.wav"), address)
        assertEquals("Your own sound, 0.3 s long.", s.line())

        // Another start, with the server gone: from the panel's own copy.
        server.stop(0)
        val again = make()
        again.load()
        val until = System.currentTimeMillis() + 10_000
        while (again.sound == null && System.currentTimeMillis() < until) Thread.sleep(10)
        assertEquals(16_000, again.sound!!.rate)
        assertArrayEquals(beep.pcm, again.sound!!.pcm)

        assertNull(again.setNow(""))
        assertNull(again.sound)
        assertEquals("", address)
        assertFalse(file.exists())
    }

    @Test fun aFailedTryKeepsTheSoundItHadAndSaysWhy() {
        val s = make()
        s.setNow(at("beep.wav"))
        assertEquals("The sound is longer than 10 seconds.", s.setNow(at("song.wav")))
        assertEquals("The download isn't a sound the panel can play. Use a WAV, MP3 or FLAC file.", s.setNow(at("adpcm.wav")))
        assertEquals("127.0.0.1 answered HTTP 404.", s.setNow(at("nothing.wav")))
        assertEquals("That isn't an http:// or https:// address.", s.setNow("beep.wav"))
        assertNotNull(s.problem)
        assertEquals("beep.wav", s.url)
        assertArrayEquals(beep.pcm, s.sound!!.pcm)
        assertEquals("the saved address is still the good one's", at("beep.wav"), address)
        assertEquals("no parts left", listOf("wake.wav"), file.parentFile!!.list()!!.toList())
    }

    @Test fun anythingADecoderThrowsEndsTheTryAndNotTheApp() {
        val notASound = "The download isn't a sound the panel can play. Use a WAV, MP3 or FLAC file."
        for (thrown in listOf(OutOfMemoryError("a test's"), RuntimeException("a vendor's"))) {
            val s = CustomSound(::address, file, changed = {}, decode = { throw thrown })
            assertEquals(notASound, s.setNow(at("beep.wav")))
            assertEquals("Not changed. $notASound", s.line())
            assertEquals("", address)
            assertEquals("no parts left", emptyList<String>(), file.parentFile!!.list()!!.toList())
        }
    }

    @Test fun aClosedSoundsDownloadNeverLands() {
        val s = make()
        val answer = LinkedBlockingQueue<Optional<String>>()
        s.set(at("slow.wav")) { answer.add(Optional.ofNullable(it)) }
        assertTrue(asked.await(10, TimeUnit.SECONDS))
        s.close()
        assertFalse("whoever asked isn't left waiting", answer.poll(10, TimeUnit.SECONDS)!!.isPresent)
        gate.countDown()
        Thread.sleep(200)
        assertNull(s.sound)
        assertEquals("", address)
        assertFalse(file.exists())

        // Nor does one asked for later, by a connection that is still open.
        address = "http://homeassistant.local/next.wav"
        for (late in listOf(at("beep.wav"), "")) {
            assertNull(s.setNow(late))
            Thread.sleep(100)
            assertNull(s.sound)
            assertEquals("the next device's", "http://homeassistant.local/next.wav", address)
        }
    }

    @Test fun aRefusedAddressIsNotTheOneInUse() {
        val s = make()
        s.setNow(at("beep.wav"))
        val secret = "http://user:example@127.0.0.1/beep.wav"
        assertNotNull(s.setNow(secret))
        assertEquals("to correct, on the page it was typed on", secret, s.url)
        assertEquals("what Home Assistant reads", at("beep.wav"), s.keptUrl)
    }

    @Test fun aNewerAddressWinsOverOneStillDownloading() {
        val s = make()
        s.set(at("slow.wav"))
        assertTrue(asked.await(10, TimeUnit.SECONDS))
        assertEquals("Downloading the sound…", s.line())
        assertNull(s.setNow(at("beep.wav")))
        gate.countDown()
        Thread.sleep(200)
        assertArrayEquals(beep.pcm, s.sound!!.pcm)
        assertEquals(at("beep.wav"), address)
    }
}

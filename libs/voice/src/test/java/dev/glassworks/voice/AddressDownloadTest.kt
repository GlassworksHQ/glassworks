package dev.glassworks.voice

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URL
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class AddressDownloadTest {
    private val sent = ByteArray(1_000) { it.toByte() }
    private val asked = CountDownLatch(1)
    private val gate = CountDownLatch(1)
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = Executors.newCachedThreadPool()
        // Chunked: no length in the header.
        createContext("/beep") { ex -> ex.sendResponseHeaders(200, 0); ex.responseBody.use { it.write(sent) } }
        createContext("/moved") { ex -> ex.responseHeaders.add("Location", "/beep"); ex.sendResponseHeaders(302, -1); ex.close() }
        createContext("/gone") { ex -> ex.sendResponseHeaders(404, -1); ex.close() }
        createContext("/slow") { ex ->
            ex.sendResponseHeaders(200, 0)
            ex.responseBody.write(1); ex.responseBody.flush()
            asked.countDown()
            gate.await(10, TimeUnit.SECONDS)
            ex.close()
        }
        start()
    }
    private val file = File.createTempFile("address", ".part")

    @After fun tearDown() { gate.countDown(); server.stop(0); file.delete() }

    private fun get(address: String, max: Long = 1_000) = AddressDownload(address, max).to(file)
    private fun at(path: String) = "http://127.0.0.1:${server.address.port}$path"

    @Test fun theWholeFileArrivesAlsoThroughARedirect() {
        for (path in listOf("/beep", "/moved")) {
            assertNull(get(" ${at(path)} "))
            assertArrayEquals(sent, file.readBytes())
        }
    }

    @Test fun whyItFailed() {
        assertEquals(CustomFailure.Download(ModelFailure.Http(404)), get(at("/gone")))
        assertEquals("larger, with no length sent", CustomFailure.Download(ModelFailure.CheckFailed), get(at("/beep"), max = 999))
        assertEquals(CustomFailure.Manifest(ManifestProblem.Address), get("beep.wav"))
        assertEquals(CustomFailure.Manifest(ManifestProblem.Address), get("file:///etc/hosts"))
        assertEquals(CustomFailure.Manifest(ManifestProblem.Credentials), get("http://homeassistant.local/beep.wav?token=x"))
    }

    @Test fun stoppingEndsAReadThatWaits() {
        val d = AddressDownload(at("/slow"), 1_000)
        val ended = Executors.newSingleThreadExecutor().submit<Boolean> {
            try { d.to(file); false } catch (_: CancellationException) { true }
        }
        assertTrue(asked.await(10, TimeUnit.SECONDS))
        d.stop()
        assertTrue(ended.get(5, TimeUnit.SECONDS))
    }

    /** A connection whose answer is still being opened until it is disconnected, and that then fails with [error]. */
    private class Opening(url: URL, private val error: Throwable, private val waits: Boolean = true) : HttpURLConnection(url) {
        val opening = CountDownLatch(1)
        private val closed = CountDownLatch(1)
        override fun getResponseCode() = 200
        override fun getHeaderField(name: String?): String? = null
        override fun getInputStream(): InputStream {
            opening.countDown()
            if (waits) assertTrue("disconnected", closed.await(10, TimeUnit.SECONDS))
            throw error
        }
        override fun disconnect() = closed.countDown()
        override fun usingProxy() = false
        override fun connect() = Unit
    }

    /** What [AddressDownload.to] throws when it is stopped while the answer is being opened, which then fails with [error]. */
    private fun stoppedWhileOpening(error: Throwable): Throwable? {
        lateinit var c: Opening
        val opened = CountDownLatch(1)
        val d = AddressDownload("http://192.0.2.10/beep.wav", 1_000) { url -> Opening(url, error).also { c = it; opened.countDown() } }
        val ended = Executors.newSingleThreadExecutor().submit<Throwable?> { runCatching { d.to(file) }.exceptionOrNull() }
        assertTrue(opened.await(10, TimeUnit.SECONDS) && c.opening.await(10, TimeUnit.SECONDS))
        d.stop()
        return ended.get(5, TimeUnit.SECONDS)
    }

    @Test fun whateverFailsAfterAStopIsTheStop() {
        // The first is Java's own client, disconnected while getInputStream still runs in it (#3979).
        for (e in listOf(RuntimeException(NullPointerException()), IllegalStateException(), IllegalArgumentException(), IOException())) {
            assertTrue("$e", stoppedWhileOpening(e) is CancellationException)
        }
        // Except an error, which says something of the device, not of the download.
        assertTrue(stoppedWhileOpening(OutOfMemoryError()) is OutOfMemoryError)
    }

    @Test fun theSameFailureWithNoStopIsThrown() {
        val real = RuntimeException(NullPointerException())
        val d = AddressDownload("http://192.0.2.10/beep.wav", 1_000) { Opening(it, real, waits = false) }
        assertSame(real, runCatching { d.to(file) }.exceptionOrNull())
    }
}

package dev.glassworks.voice

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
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
}

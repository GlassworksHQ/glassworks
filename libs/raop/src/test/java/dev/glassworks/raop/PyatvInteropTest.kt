package dev.glassworks.raop

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * pyatv (MIT, a Python AirPlay sender) streams a WAV to the receiver, and every sample must come out as
 * sent. It's the receiver's check against a sender we didn't write, the way `sendspin` runs against
 * aiosendspin. Then pyatv pairs with the receiver's AirPlay 2 groundwork the way it pairs with an Apple TV
 * (transient pair-setup) and reads `/info` over the encrypted channel. Skipped unless `RAOP_ATVREMOTE` points
 * at pyatv's `atvremote`, in a virtualenv whose `python` has pyatv too:
 *
 *     uv venv /tmp/pyatv && VIRTUAL_ENV=/tmp/pyatv uv pip install pyatv==0.18.0 srptools==1.0.1
 *     RAOP_ATVREMOTE=/tmp/pyatv/bin/atvremote ./gradlew :raop:testDebugUnitTest --tests '*PyatvInteropTest*'
 */
class PyatvInteropTest {
    private val atvremote = System.getenv("RAOP_ATVREMOTE")
    private val chunks = CopyOnWriteArrayList<Pair<ShortArray, Long>>()
    private val stopped = CountDownLatch(1)
    private val remotes = CopyOnWriteArrayList<DacpRemote>()
    private val receiver = RaopReceiver("Interop", byteArrayOf(0x02, 0x11, 0x22, 0x33, 0x44, 0x55), object : RaopReceiver.Output {
        override fun start(sampleRate: Int, channels: Int) { assertEquals(44100, sampleRate); assertEquals(2, channels) }
        override fun write(pcm: ShortArray, frames: Int, presentAtNanos: Long) { chunks += pcm.copyOf() to presentAtNanos }
        override fun flush() {}
        override fun stop() = stopped.countDown()
    }, object : RaopReceiver.Listener {
        override fun onRemote(remote: DacpRemote) { remotes += remote }
    })

    @After fun stop() = receiver.stop()

    @Test fun pyatvStreamsAWavSampleForSample() {
        assumeTrue("RAOP_ATVREMOTE not set", atvremote != null)
        val source = javaClass.classLoader!!.getResourceAsStream("alac-source-stereo.s16le")!!.readBytes()
        val wav = File.createTempFile("raop", ".wav").apply { deleteOnExit(); writeBytes(wavOf(source)) }
        val port = receiver.start(0, InetAddress.getLoopbackAddress())
        val props = ";" + receiver.txtRecord.entries.joinToString(";") { "${it.key}=${it.value}" }
        val p = ProcessBuilder(
            atvremote, "--storage", "none", "--manual", "--address", "127.0.0.1", "--port", port.toString(),
            "--protocol", "raop", "--id", "021122334455", "--service-properties", props, "stream_file=${wav.path}",
        )
        val (exit, log) = run(p, 60)
        assertEquals("atvremote failed:\n$log", 0, exit)
        assertTrue(stopped.await(10, TimeUnit.SECONDS))

        val want = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().let { b -> ShortArray(b.remaining()).also { b.get(it) } }
        val got = chunks.sortedBy { it.second }.flatMap { it.first.asList() }.toShortArray()
        // pyatv pads the last packet with silence: everything sent is there, in order, then only zeros.
        assertTrue("got ${got.size} samples, sent ${want.size}", got.size >= want.size)
        assertArrayEquals(want, got.copyOf(want.size))
        assertTrue(got.drop(want.size).all { it == 0.toShort() })

        // pyatv names a remote control as iOS does (DACP-ID in hex, Active-Remote a number), though it serves none.
        assertEquals(1, remotes.size)
        val r = remotes.single()
        assertTrue(r.dacpId, Regex("^[0-9A-F]{1,16}$").matches(r.dacpId))
        assertTrue(Regex("^[0-9]{1,10}$").matches(r.activeRemote))
        assertEquals("iTunes_Ctrl_${r.dacpId}", r.serviceName)
        assertEquals("127.0.0.1", r.sender.hostAddress)
    }

    @Test fun pyatvPairsTransientlyAndReadsInfoEncrypted() {
        assumeTrue("RAOP_ATVREMOTE not set", atvremote != null)
        receiver.airPlay2Groundwork = true
        val port = receiver.start(0, InetAddress.getByName("127.0.0.1"))
        // pyatv's own transient pairing (PIN 3939), its check of our M4 proof, then GET /info encrypted.
        // Each client's JSON line goes to the test's output, which is what docs/research/airplay2.md records.
        val ok = transientClient(port).also(::println)
        assertTrue(ok, ok.contains("\"m4\": \"verified\""))
        assertTrue(ok, ok.contains("\"error\": null"))
        assertTrue(ok, ok.contains("\"name\": \"Interop\""))
        assertTrue(ok, ok.contains("\"deviceID\": \"02:11:22:33:44:55\""))
        // The wrong PIN: the receiver refuses M3 with an authentication error, and there's no channel to read /info on.
        // pyatv itself doesn't notice: the refusal is a 200 with an error TLV, so its pairing "succeeds" ("error": null).
        val wrong = transientClient(port, "1234").also(::println)
        assertTrue(wrong, wrong.contains("\"m4\": \"error 2\""))
        assertTrue(wrong, wrong.contains("\"info\": null"))
    }

    /** Runs `hap/pyatv-transient-client.py` with the virtualenv's Python against [port]; its one line of JSON. */
    private fun transientClient(port: Int, pin: String? = null): String {
        val python = File(atvremote!!).resolveSibling("python")
        val script = File.createTempFile("pyatv-transient", ".py").apply {
            deleteOnExit()
            writeBytes(PyatvInteropTest::class.java.classLoader!!.getResourceAsStream("hap/pyatv-transient-client.py")!!.readBytes())
        }
        val (exit, log) = run(ProcessBuilder(listOfNotNull(python.path, "-I", script.path, "127.0.0.1", port.toString(), pin)), 60)
        assertEquals("the client failed:\n$log", 0, exit)
        return log.lines().last { it.startsWith("{") }
    }

    @Test(timeout = 20_000) fun aHungClientTimesOutInsteadOfBlocking() {
        // A child that never exits nor closes its output: run() gives up after the timeout and kills it.
        val started = System.nanoTime()
        try {
            run(ProcessBuilder("sh", "-c", "echo started; exec sleep 600"), 1)
            fail("a hung client passed")
        } catch (e: AssertionError) {
            assertTrue(e.message, e.message!!.contains("timed out") && e.message!!.contains("started"))
        }
        assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(15))
    }

    /**
     * Starts [pb] with its output in a file and waits up to [seconds] for it: its exit code and output. One that
     * runs longer is killed and fails the test, so a hung pyatv can't hold the build; reading a pipe would block
     * until the child closed it, before any timeout ran.
     */
    private fun run(pb: ProcessBuilder, seconds: Long): Pair<Int, String> {
        val out = File.createTempFile("pyatv", ".log").apply { deleteOnExit() }
        val p = pb.redirectErrorStream(true).redirectOutput(out).start()
        if (!p.waitFor(seconds, TimeUnit.SECONDS)) {
            p.destroyForcibly().waitFor(10, TimeUnit.SECONDS)
            fail("${pb.command()[0]} timed out after $seconds s:\n${out.readText()}")
        }
        return p.exitValue() to out.readText()
    }

    private fun wavOf(pcm: ByteArray): ByteArray {
        val b = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(2).putInt(44100).putInt(44100 * 4).putShort(4).putShort(16)
        b.put("data".toByteArray()).putInt(pcm.size).put(pcm)
        return b.array()
    }
}

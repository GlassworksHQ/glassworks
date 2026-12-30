package dev.glassworks.esphome

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Time and datetime entities and the project fields against the real client Home Assistant 2026.11 pins
 * (aioesphomeapi), via ESPHOME_PYTHON as in [EspHomeKeepaliveTest].
 */
class EspHomeTimesTest {
    @Test
    fun homeAssistantsClientReadsAndSetsThem() {
        val python = System.getenv("ESPHOME_PYTHON")
        assumeTrue("set ESPHOME_PYTHON to a python with aioesphomeapi installed", !python.isNullOrBlank())

        val identity = DeviceIdentity(
            name = "test-panel", friendlyName = "Test Panel", macAddress = "02:00:00:00:00:01",
            esphomeVersion = "2026.10.2", compilationTime = "test", manufacturer = "Test", model = "JVM",
            voiceFeatures = 0, projectName = "acme.wall_tablet", projectVersion = "1.4.0",
        )
        var time: TimeData? = null
        var moment: Long? = null
        val server = ApiServer(0, { identity }, listOf(
            TimeEntity("wake_up", "Wake-up time", icon = "mdi:alarm", get = { time }, set = { time = it }),
            DateTimeEntity("next_backup", "Next backup", get = { moment }, set = { moment = it }),
        ), psk = null)
        server.onCommand = { server.publishStates() }
        server.start()
        try {
            val script = File(javaClass.classLoader!!.getResource("esphome_times.py")!!.toURI())
            val out = File.createTempFile("esphome-times", ".log")
            val proc = ProcessBuilder(python, "-I", script.absolutePath, server.localPort.toString())
                .redirectErrorStream(true).redirectOutput(out).start()
            val finished = try { proc.waitFor(60, TimeUnit.SECONDS) } finally { if (proc.isAlive) proc.destroyForcibly() }
            val log = out.readText().also { out.delete() }
            assertTrue("client timed out:\n$log", finished)
            assertEquals("client failed:\n$log", 0, proc.exitValue())
            val r = JSONObject(log.lines().first { it.startsWith("RESULT ") }.removePrefix("RESULT "))
            assertEquals("acme.wall_tablet 1.4.0", r.getString("project"))
            assertEquals("""["DateTimeInfo:next_backup:1","TimeInfo:wake_up:1"]""", r.getJSONArray("entities").toString())
            assertEquals("both unknown at first", "[true,true]", r.getJSONArray("missing").toString())
            assertEquals("""["23:59:58","00:00:00"]""", r.getJSONArray("times").toString())
            assertEquals("[4102444800,0]", r.getJSONArray("moments").toString())
            assertEquals(TimeData(0, 0, 0), time)
            assertEquals(0L, moment)
        } finally {
            server.stop()
        }
    }
}

package dev.glassworks.esphome

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Followed states and an action against the real client Home Assistant 2026.11 pins (aioesphomeapi 46.25.0), via
 * ESPHOME_PYTHON as in [EspHomeKeepaliveTest]. The device asks for a state, an attribute the entity has and one it
 * doesn't, asks again, then runs an action and gets its answer.
 */
class EspHomeHaStatesTest {
    private val identity = DeviceIdentity(
        name = "test-panel", friendlyName = "Test Panel", macAddress = "02:00:00:00:00:01",
        esphomeVersion = "2026.10.2", compilationTime = "test", manufacturer = "Test", model = "JVM",
        voiceFeatures = 0,
    )

    @Test
    fun homeAssistantsClientSendsStatesAndRunsTheAction() {
        val python = System.getenv("ESPHOME_PYTHON")
        assumeTrue("set ESPHOME_PYTHON to a python with aioesphomeapi installed", !python.isNullOrBlank())

        fun id(attribute: String?) = HomeAssistantStateId("media_player.kitchen", attribute)
        val s = ApiServer(0, { identity }, emptyList(), keys = null, bindAddress = InetAddress.getLoopbackAddress())
        val values = LinkedBlockingQueue<String>()
        val results = LinkedBlockingQueue<Boolean>()
        s.onHomeAssistantState = { values += "${it.id.attribute}=${it.value}" }
        s.followHomeAssistantStates(linkedSetOf(id("media_title"), id("media_artist"), id(null)))
        s.start()
        try {
            val script = File(javaClass.classLoader!!.getResource("esphome_ha_states.py")!!.toURI())
            val log = File.createTempFile("esphome_ha_states", ".log").apply { deleteOnExit() }
            val proc = ProcessBuilder(python, "-I", script.absolutePath, s.localPort.toString())
                .redirectErrorStream(true).redirectOutput(log).start()
            try {
                val first = List(2) { values.poll(30, TimeUnit.SECONDS) }
                assertEquals(log.readText(), listOf("media_title=A song", "null=playing"), first)
                assertTrue(s.requestHomeAssistantStates(listOf(id("media_artist"), id("media_title"), id(null))))
                val again = List(2) { values.poll(10, TimeUnit.SECONDS) }
                assertEquals("in order, without the one the entity lacks", listOf("media_title=A song", "null=playing"), again)
                val pause = HomeAssistantAction("media_player.media_pause", mapOf("entity_id" to "media_player.kitchen"))
                assertTrue(s.callHomeAssistant(pause) { results += it.success })
                assertEquals(true, results.poll(10, TimeUnit.SECONDS))
                assertTrue("client timed out:\n${log.readText()}", proc.waitFor(30, TimeUnit.SECONDS))
            } finally {
                if (proc.isAlive) proc.destroyForcibly()
            }
            val out = log.readText()
            assertEquals("client failed:\n$out", 0, proc.exitValue())
            val r = JSONObject(out.lines().first { it.startsWith("RESULT ") }.removePrefix("RESULT "))
            assertEquals(3, r.getJSONArray("subscribed").length())
            assertEquals(3, r.getJSONArray("requested").length())
            assertEquals("media_player.media_pause", r.getString("service"))
            assertFalse(r.getBoolean("is_event"))
            assertEquals("media_player.kitchen", r.getJSONObject("data").getString("entity_id"))
        } finally {
            s.stop()
        }
    }
}

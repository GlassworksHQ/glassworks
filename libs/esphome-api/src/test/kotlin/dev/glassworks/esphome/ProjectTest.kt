package dev.glassworks.esphome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** `project_name` and `project_version` (`DeviceInfoResponse` fields 8 and 9): sent whole, or not at all. */
class ProjectTest {
    private val identity = DeviceIdentity(
        name = "t", friendlyName = "T", macAddress = "02:00:00:00:00:01", esphomeVersion = "2026.10.2",
        compilationTime = "now", manufacturer = "Me", model = "Tablet", voiceFeatures = 0,
    )

    private fun deviceInfo(id: DeviceIdentity): ByteArray {
        val server = ApiServer(0, { id }, emptyList(), psk = null)
        server.start()
        return try {
            PlainClient(server.localPort).use { c ->
                c.send(Msg.DEVICE_INFO_REQUEST)
                generateSequence { c.read() }.first { it.type == Msg.DEVICE_INFO_RESPONSE }.data
            }
        } finally { server.stop() }
    }

    /** From aioesphomeapi 46.25.0's own classes (`src/test/resources/esphome_golden.py`, `device_info_project`). */
    @Test fun theDeviceInfoMatchesTheClient() = assertEquals(
        "1201741a1130323a30303a30303a30303a30303a30312209323032362e31302e322a036e6f7732065461626c6574421061636d652e77616c6c5f7461626c65744a05312e342e3062024d656a0154",
        deviceInfo(identity.copy(projectName = "acme.wall_tablet", projectVersion = "1.4.0")).joinToString("") { "%02x".format(it) },
    )

    @Test fun absentByDefault() {
        val info = ProtoMessage(deviceInfo(identity))
        assertFalse(info.has(8))
        assertFalse(info.has(9))
    }

    /** Home Assistant splits the name at the dot and takes the second part: without one, setting up the device fails. */
    @Test fun aNameHomeAssistantCantReadIsLeftOut() {
        for ((name, version) in listOf("acme" to "1", ".tablet" to "1", "acme." to "1", "acme..tablet" to "1", "acme.tablet" to "", "" to "1",
            "acme." + "t".repeat(123) to "1", "acme.tablet" to "1".repeat(128))) {
            val id = identity.copy(projectName = name, projectVersion = version)
            assertFalse("'$name' '$version'", id.hasProject)
        }
        assertTrue(identity.copy(projectName = "acme." + "t".repeat(122), projectVersion = "1").hasProject)
        val info = ProtoMessage(deviceInfo(identity.copy(projectName = "acme", projectVersion = "1.4.0")))
        assertFalse(info.has(8))
        assertFalse(info.has(9))
        assertEquals("the rest is still there", "Tablet", info.string(6))
    }
}

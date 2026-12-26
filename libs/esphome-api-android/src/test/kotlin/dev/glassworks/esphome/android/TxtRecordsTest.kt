package dev.glassworks.esphome.android

import dev.glassworks.esphome.ApiServer
import dev.glassworks.esphome.DeviceIdentity
import org.junit.Assert.assertEquals
import org.junit.Test

class TxtRecordsTest {
    private val identity = DeviceIdentity("t", "T", "02:00:00:00:00:01", "2026.10.2", "", "Me", "Test", 0)
    private val base = mapOf("friendly_name" to "T", "version" to "2026.10.2", "mac" to "020000000001", "network" to "wifi")

    @Test fun withoutAProjectTheRecordsAreAsBefore() {
        val noise = ApiServer.NOISE_PROTOCOL
        assertEquals(base, txtRecords(identity, board = null, encrypted = false, provisionable = false))
        assertEquals(base + ("board" to "tablet") + ("api_encryption" to noise),
            txtRecords(identity, board = "tablet", encrypted = true, provisionable = true))
        assertEquals(base + ("api_encryption_supported" to noise) + ("api_provisioning" to "zero-psk"),
            txtRecords(identity, board = null, encrypted = false, provisionable = true))
    }

    @Test fun aProjectIsAnnouncedOnlyWhole() {
        fun records(name: String, version: String) =
            txtRecords(identity.copy(projectName = name, projectVersion = version), null, encrypted = false, provisionable = false)
        assertEquals(base + ("project_name" to "acme.wall_tablet") + ("project_version" to "1.4.0"), records("acme.wall_tablet", "1.4.0"))
        assertEquals(base, records("acme.wall_tablet", ""))
        assertEquals(base, records("acme", "1.4.0"))
    }
}

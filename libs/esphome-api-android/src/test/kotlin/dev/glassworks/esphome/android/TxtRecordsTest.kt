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

    @Test fun registrationFailureRetriesWithBackoffAndStopsOnSuccessOrStop() {
        val scheduled = ArrayList<Pair<Long, () -> Unit>>()
        var cancelled = 0
        var attempts = 0
        var unregisters = 0
        lateinit var lastOnRegistered: () -> Unit
        lateinit var lastOnFailed: (Int) -> Unit

        val controller = MdnsRegistrationController(
            register = { _, _, _, _, onRegistered, onFailed ->
                attempts++
                lastOnRegistered = onRegistered
                lastOnFailed = onFailed
                { unregisters++ }
            },
            schedule = { delayMs, action ->
                scheduled += delayMs to action
                { cancelled++ }
            },
        )

        controller.start(identity, 6053, encrypted = false, provisionable = true)
        assertEquals(1, attempts)
        assertEquals(0, scheduled.size)

        // First failure schedules retry after 5 s.
        lastOnFailed(3)
        assertEquals(listOf(5_000L), scheduled.map { it.first })
        scheduled.removeAt(0).second()
        assertEquals(2, attempts)

        // Second failure backs off to 10 s.
        lastOnFailed(3)
        assertEquals(listOf(10_000L), scheduled.map { it.first })
        scheduled.removeAt(0).second()
        assertEquals(3, attempts)

        // Once registered, no further retries are scheduled (no polling).
        lastOnRegistered()
        assertEquals(0, scheduled.size)

        // Stopping unregisters the active registration.
        controller.stop()
        assertEquals(1, unregisters)

        // Stopping while a retry is pending cancels the retry without registering again.
        controller.start(identity, 6053, encrypted = false, provisionable = true)
        assertEquals(4, attempts)
        lastOnFailed(3)
        assertEquals(listOf(5_000L), scheduled.map { it.first })
        controller.stop()
        assertEquals(1, cancelled)
        scheduled.removeAt(0).second()
        assertEquals("stopped retry does not register", 4, attempts)
    }

    @Test fun serverAdvertisementFollowsKeyedState() {
        val lockedStore = object : dev.glassworks.esphome.ReadableNoiseKeyStore {
            override fun load(): ByteArray? = null
            override fun save(key: ByteArray?): Boolean = false
            override fun read() = dev.glassworks.esphome.StoredKey.Unreadable
        }
        val locked = ApiServer(0, { identity }, emptyList(), dev.glassworks.esphome.NoiseKeys(lockedStore))
        assertEquals(true to false, serverAdvertisement(locked))

        val plain = ApiServer(0, { identity }, emptyList(), psk = null)
        assertEquals(false to false, serverAdvertisement(plain))
    }
}

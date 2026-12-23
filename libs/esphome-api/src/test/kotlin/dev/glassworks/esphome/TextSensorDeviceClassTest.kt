package dev.glassworks.esphome

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * `device_class` of a text sensor reaches Home Assistant in `ListEntitiesTextSensorResponse`
 * (api.proto field 8), so `timestamp` and `date` can be read as those values.
 */
class TextSensorDeviceClassTest {
    private fun info(e: ApiEntity) = ProtoMessage(e.info().toByteArray())

    @Test fun deviceClassIsSentAtFieldEight() {
        assertEquals("timestamp", info(TextSensorEntity("a", "A", deviceClass = "timestamp", get = { "2026-12-15T10:00:00+00:00" })).string(8))
        assertEquals("date", info(TextSensorEntity("a", "A", deviceClass = "date", get = { "2026-12-15" })).string(8))
    }

    @Test fun noDeviceClassSendsAnEmptyString() {
        assertEquals("", info(TextSensorEntity("a", "A", get = { "x" })).string(8))
    }
}

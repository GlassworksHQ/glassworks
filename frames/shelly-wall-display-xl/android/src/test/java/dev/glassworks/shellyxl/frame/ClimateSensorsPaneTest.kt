package dev.glassworks.shellyxl.frame

import android.app.Application
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.pane.PaneContext
import dev.glassworks.platform.AppBuild
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ClimateSensorsPaneTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun ctx(onPublish: () -> Unit): PaneContext {
        val app = RuntimeEnvironment.getApplication()
        return PaneContext(
            app,
            { ns -> app.getSharedPreferences(ns, 0) },
            DeviceIdentity(
                name = "shelly-wall-display-xl-010203",
                friendlyName = "Shelly Wall Display XL",
                macAddress = "02:00:00:00:00:01",
                esphomeVersion = "1.0.0",
                compilationTime = "x",
                manufacturer = "Shelly",
                model = "Wall Display XL",
                voiceFeatures = 0,
            ),
            publishStates = onPublish,
            emit = {},
            entitiesChanged = {},
            sendEvent = { _, _ -> },
            build = AppBuild("1.0.0", 10000, debug = true),
        )
    }

    @Test fun readsMilliUnitSysfsAndPublishesOnlyOnMeaningfulChange() {
        val temp = tmp.newFile("temp1_input").apply { writeText("26085\n") }
        val hum = tmp.newFile("humidity1_input").apply { writeText("46509\n") }
        var published = 0
        val pane = ClimateSensorsPane(ctx { published++ }, poll = null, tempFile = temp, humidityFile = hum)

        pane.refresh()
        assertEquals(26.085f, pane.temperatureC!!, 0.001f)
        assertEquals(46.509f, pane.humidityPct!!, 0.001f)
        assertEquals(1, published)

        // Sub-0.1 jitter rounds to the same 0.1 step and should not re-publish.
        temp.writeText("26105\n")
        hum.writeText("46520\n")
        pane.refresh()
        assertEquals(1, published)

        // Crossing a 0.1 step publishes.
        temp.writeText("26210\n")
        pane.refresh()
        assertEquals(26.21f, pane.temperatureC!!, 0.001f)
        assertEquals(2, published)
    }

    @Test fun missingOrOutOfRangeValuesReportUnknown() {
        val missing = File(tmp.root, "does-not-exist")
        val badHum = tmp.newFile("bad_hum").apply { writeText("150000\n") }
        var published = 0
        val pane = ClimateSensorsPane(ctx { published++ }, poll = null, tempFile = missing, humidityFile = badHum)

        pane.refresh()
        assertNull(pane.temperatureC)
        assertNull(pane.humidityPct)
        assertEquals(0, published)
    }

    @Test fun exposesStandardTemperatureAndHumidityEntities() {
        val temp = tmp.newFile("t").apply { writeText("26085\n") }
        val hum = tmp.newFile("h").apply { writeText("46509\n") }
        val pane = ClimateSensorsPane(ctx {}, poll = null, tempFile = temp, humidityFile = hum)
        assertEquals(listOf("temperature", "humidity"), pane.entities().map { it.objectId })
        assertNull(pane.temperatureEntity.shownState())
        assertNull(pane.humidityEntity.shownState())
        pane.refresh()
        assertEquals("26.1 °C", pane.temperatureEntity.shownState())
        assertEquals("46.5 %", pane.humidityEntity.shownState())
    }
}

package dev.glassworks.device

import dev.glassworks.platform.AppBuild
import dev.glassworks.s1.KioskApp
import dev.glassworks.s1.PanePrefs
import dev.glassworks.s1.frame.AqaraS1Plus
import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.s1.base.BaseBackend
import dev.glassworks.s1.base.BaseKind
import dev.glassworks.s1.base.BaseLayout
import dev.glassworks.s1.base.WallBasePane

/** A pane's entitiesChanged makes the shell rebuild the whole list: its own entities and every pane's. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PanelDeviceEntitiesChangedTest {

    @Test fun aNewBaseLayoutAddsItsEntitiesAndKeepsTheRest() {
        val app = RuntimeEnvironment.getApplication()
        PanePrefs(app).wallBase.layout = ""
        PanePrefs(app).wallBase.backend = BaseBackend.LOCALSERVICE.pref
        val runtime = KioskApp.runtime(AqaraS1Plus(), build = AppBuild("1.0.0", 10000, debug = false))
        val device = PanelDevice(app, runtime, runtime::devicePanes)
        try {
            device.initEntities(
                DeviceIdentity(
                    name = "aqara-s1-plus-000001", friendlyName = "Aqara S1 Plus", macAddress = "02:00:00:00:00:01",
                    esphomeVersion = PanelDevice.ESPHOME_VERSION, compilationTime = "test", manufacturer = "Aqara",
                    model = "test", voiceFeatures = PanelDevice.VOICE_FEATURES,
                ),
            )
            val before = device.entityList().map { it.objectId }
            val pane = device.paneList().filterIsInstance<WallBasePane>().single()

            pane.baseListener.onLayout(BaseLayout(BaseKind.SWITCH, listOf(1, 2)))

            val end = System.currentTimeMillis() + 5_000
            while (device.entityList().none { it.objectId == "base_relay_2" } && System.currentTimeMillis() < end) Thread.sleep(10)
            val added = listOf(
                "base_firmware", "base_relay_1", "base_relay_2", "base_power", "base_energy", "base_protection",
                "base_button_1", "base_button_2",
                "base_relay_1_name", "base_relay_2_name",
            )
            assertEquals((before + added).sorted(), device.entityList().map { it.objectId }.sorted())
        } finally {
            device.stop()
        }
    }
}

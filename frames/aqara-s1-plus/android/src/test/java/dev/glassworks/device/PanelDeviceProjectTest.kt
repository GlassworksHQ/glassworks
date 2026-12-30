package dev.glassworks.device

import android.app.Application
import dev.glassworks.platform.AppBuild
import dev.glassworks.s1.KioskApp
import dev.glassworks.s1.frame.AqaraS1Plus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.net.InetAddress

/**
 * A panel announces no ESPHome project. With one, Home Assistant shows the project's two halves on the device page
 * instead of the panel's manufacturer and model, and automations that look for those stop matching.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PanelDeviceProjectTest {
    @Test fun aPanelKeepsItsManufacturerAndModelInHomeAssistant() {
        val mdns = RecordingMdns()
        val frame = AqaraS1Plus()
        val runtime = KioskApp.runtime(frame, build = AppBuild("1.0.0", 10000, debug = false))
        val device = PanelDevice(RuntimeEnvironment.getApplication(), runtime, runtime::devicePanes,
            onApiHello = { _, _ -> }, exec = ManualExecutor(), mdns = mdns, apiPort = 0,
            apiBindAddress = InetAddress.getLoopbackAddress())
        try {
            device.startInternal()
            val identity = mdns.identities.single()
            assertFalse(identity.hasProject)
            assertEquals("" to "", identity.projectName to identity.projectVersion)
            assertEquals(frame.hardware.manufacturer, identity.manufacturer)
            assertEquals("${frame.hardware.model} (${runtime.build.product})", identity.model)
        } finally {
            device.stop()
        }
    }
}

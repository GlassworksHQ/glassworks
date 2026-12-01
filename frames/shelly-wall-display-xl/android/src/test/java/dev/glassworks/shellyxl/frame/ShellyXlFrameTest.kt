package dev.glassworks.shellyxl.frame

import android.app.Application
import dev.glassworks.frame.Capability
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.platform.AppBuild
import dev.glassworks.shellyxl.ShellyXlApp
import dev.glassworks.shellyxl.ShellyXlParts
import dev.glassworks.shellyxl.relay.RelayDefinition
import dev.glassworks.testing.RepoFiles
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShellyXlFrameTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val json by lazy { JSONObject(RepoFiles.file("frames/shelly-wall-display-xl/design/frame.json").readText()) }

    @Test fun itSaysWhatItsFrameJsonSays() {
        val frame = ShellyXlFrame(app)
        assertEquals(json.getString("id"), frame.board)
        assertEquals(json.getString("name"), frame.displayName)
        val provides = json.getJSONArray("provides").let { a -> (0 until a.length()).map(a::getString).toSet() }
        assertEquals(provides, frame.provides.map { it.id }.toSet())
        assertTrue(Capability.RELAY in frame.provides)
        assertEquals("soc-thermal", frame.cpuThermalZone)
    }

    @Test fun onlyTheXlGetsTheXlFrame() {
        assertTrue(ShellyXlApp.frame(app, ShellyXlFrame.DEVICE) is ShellyXlFrame)
        assertTrue(ShellyXlApp.frame(app, "peony") is GenericAndroid)
        assertTrue("no relay on another device", Capability.RELAY !in ShellyXlApp.frame(app, "peony").provides)
    }

    @Test fun theRuntimeHasTheRelayPaneOffAndEveryStandardPane() {
        app.getSharedPreferences("relay", 0).edit().clear().commit()
        val defs = ShellyXlApp.runtime(ShellyXlFrame(app), AppBuild("1.0.0", 10000, debug = false)).paneDefinitions(app)
        assertEquals(listOf("assist", "sendspin", "notifications", "bluetooth-proxy", "relay", "diagnostics"), defs.map { it.id })
        val relay = defs.single { it.id == "relay" } as RelayDefinition
        assertEquals("the relay pane starts off", false, relay.switch.on)
        assertTrue(ShellyXlParts.PANES.containsAll(defs.map { it.id }))
    }

    @Test fun itsReleasesAreItsOwn() {
        assertEquals("shelly-wall-display-xl-v0.2.0", ShellyXlApp.RELEASES.tag("0.2.0"))
        assertEquals(null, ShellyXlApp.RELEASES.tagVersion("generic-android-v0.2.0"))
        assertEquals(null, ShellyXlApp.RELEASES.tagVersion("v0.2.0"))
    }
}

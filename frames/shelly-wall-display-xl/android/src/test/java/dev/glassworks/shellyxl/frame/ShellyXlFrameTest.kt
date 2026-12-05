package dev.glassworks.shellyxl.frame

import android.app.Application
import dev.glassworks.frame.Capability
import dev.glassworks.frame.FrameRelease
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.platform.AppBuild
import dev.glassworks.shellyxl.ShellyXlApp
import dev.glassworks.shellyxl.ShellyXlParts
import dev.glassworks.shellyxl.relay.RelayDefinition
import dev.glassworks.testing.RepoFiles
import dev.glassworks.update.AppVersion
import dev.glassworks.update.FrameUpdateModel
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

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

    @Test fun theRuntimeHasTheRelayPaneOnAndEveryStandardPane() {
        app.getSharedPreferences("relay", 0).edit().clear().commit()
        val defs = ShellyXlApp.runtime(ShellyXlFrame(app), AppBuild("1.0.0", 10000, debug = false)).paneDefinitions(app)
        assertEquals(listOf("assist", "sendspin", "notifications", "video", "bluetooth-proxy", "relay", "diagnostics"), defs.map { it.id })
        val relay = defs.single { it.id == "relay" } as RelayDefinition
        assertEquals("the relay pane starts on", true, relay.switch.on)
        assertTrue(ShellyXlParts.PANES.containsAll(defs.map { it.id }))
    }

    @Test fun itsReleasesAreItsOwn() {
        assertEquals("shelly-wall-display-xl-v0.2.0", ShellyXlApp.RELEASES.tag("0.2.0"))
        assertEquals(null, ShellyXlApp.RELEASES.tagVersion("generic-android-v0.2.0"))
        assertEquals(null, ShellyXlApp.RELEASES.tagVersion("v0.2.0"))
    }

    @Test fun frameReleaseDistinguishesPreVerifierBootImagesFromOtaCapableOnes() {
        val stateDir = File(app.cacheDir, "xl-frame-release-test").apply { mkdirs() }
        val stateFile = File(stateDir, "frame-bundle").apply { writeText("none - 0 -\n") }
        fun frameAt(version: String?): ShellyXlFrame {
            val map = mutableMapOf<String, String>()
            if (version != null) {
                map[FrameRelease.ID_PROP] = ShellyXlFrame.ID
                map[FrameRelease.VERSION_PROP] = version
            }
            val props = object : XlProps {
                override fun get(name: String) = map[name].orEmpty()
                override fun set(name: String, value: String) { map[name] = value }
            }
            val agent = ShellyXlAgent(props = props, bundleState = stateFile, ownerUid = { 0 })
            return ShellyXlFrame(app, agent = agent, prop = props::get)
        }

        // Boot image 0.2.0+ ships glassworks_verify and glassworks_bundle.keys: OTA enabled.
        val ota = frameAt("0.2.0")
        assertEquals(ShellyXlFrame.ID, ota.frameRelease.id)
        assertEquals("0.2.0", ota.frameRelease.stamp)
        assertNull(ota.frameRelease.install)
        assertTrue(FrameUpdateModel.installs(ota.frameRelease, ota.agent))

        // Older 0.1.0 boot image was stamped by the loader before the verifier/keyring shipped: must ask for Kiln.
        val preVerifier = frameAt("0.1.0")
        assertEquals("0.1.0", preVerifier.frameRelease.stamp)
        assertEquals(ShellyXlFrame.NEEDS_KILN, preVerifier.frameRelease.install)
        assertFalse(FrameUpdateModel.installs(preVerifier.frameRelease, preVerifier.agent))

        // Unstamped panel: must ask for Kiln.
        val unstamped = frameAt(null)
        assertNull(unstamped.frameRelease.stamp)
        assertEquals(ShellyXlFrame.NEEDS_KILN, unstamped.frameRelease.install)
        assertFalse(FrameUpdateModel.installs(unstamped.frameRelease, unstamped.agent))

        // Committed boot-image BOOT_FRAME_VERSION matches or exceeds MIN_OTA_FRAME_VERSION.
        val frameSh = RepoFiles.file("frames/shelly-wall-display-xl/tools/root/glassworks_frame.sh").readText()
        val bootVer = Regex("""^BOOT_FRAME_VERSION=(.+)$""", RegexOption.MULTILINE).find(frameSh)?.groupValues?.get(1)?.trim()
        assertTrue("BOOT_FRAME_VERSION ($bootVer) must be >= ${ShellyXlFrame.MIN_OTA_FRAME_VERSION}",
            AppVersion.parse(bootVer)!! >= ShellyXlFrame.MIN_OTA_FRAME_VERSION)
    }
}

package dev.glassworks.shellyxl.frame

import android.app.Application
import dev.glassworks.shellyxl.frame.ShellyXlAgent.Names
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShellyXlAgentTest {
    private val p = HashMap<String, String>()
    private val props = object : XlProps {
        override fun get(name: String) = p[name] ?: ""
        override fun set(name: String, value: String) { p[name] = value }
        override fun sleep(ms: Long) { now += ms }
    }
    private var now = 0L

    @Test fun aBundleStateFileNotOwnedByRootIsNotTrusted() {
        val dir = Files.createTempDirectory("xl-pub").toFile()
        val state = File(dir, "frame-bundle").apply { writeText("ok 0.1.0 1000 -\n") }
        val agent = ShellyXlAgent(props, bundleState = state, ownerUid = { if (it == state) 10123 else 0 })
        p["ro.glassworks.frame.id"] = ShellyXlFrame.ID
        assertNull(agent.bundle.state())
        assertFalse(agent.offers(dev.glassworks.frame.AgentCapability.FRAME_BUNDLE))
    }

    @Test fun anotherFramesLoaderIsNoMarker() {
        val dir = Files.createTempDirectory("xl-pub").toFile()
        val state = File(dir, "frame-bundle").apply { writeText("none - 0 -\n") }
        val agent = ShellyXlAgent(props, bundleState = state, ownerUid = { 0 })
        p["ro.glassworks.frame.id"] = "aqara-s1-plus"
        assertFalse(agent.offers(dev.glassworks.frame.AgentCapability.FRAME_BUNDLE))
    }

    @Test fun theBundleInstallStartsTheLoadersService() {
        val agent = ShellyXlAgent(props)
        agent.bundle.request()
        assertEquals("requested", p[Names.BUNDLE_STATUS])
        assertEquals("glassworks_bundle", p["ctl.start"])
        assertEquals("GLASSWORKS-BUNDLE 1", agent.bundle.format)
        p[Names.BUNDLE_STATE_PROP] = "bad: bad signature"
        assertEquals("bad signature", agent.bundle.rejected())
    }

    @Test fun aRootUpdateFollowsTheServicesStatus() {
        val updates = XlRootUpdates(props, now = { now })
        p[Names.UPDATE_STATUS] = "error: pm install: INSTALL_FAILED_UPDATE_INCOMPATIBLE"
        assertEquals("pm install: INSTALL_FAILED_UPDATE_INCOMPATIBLE", updates.lastFailure())
        // the service never answers: the install gives up after 30 s
        val why = object : XlProps by props {
            override fun get(name: String) = if (name == Names.UPDATE_STATUS) "requested" else props.get(name)
        }.let { XlRootUpdates(it, now = { now }).install("0.2.0", {}, { false }) }
        assertEquals("the root update service did not start (glassworks_update)", why)
        assertEquals("glassworks_update", p["ctl.start"])
    }

    @Test fun aPanelShellyNeverNamedGetsItsNodeNameAsHostName() {
        val frame = ShellyXlFrame(RuntimeEnvironment.getApplication(), ShellyXlAgent(props))
        frame.onNodeName("shelly-wall-display-xl-a1b2c3")
        assertEquals("shelly-wall-display-xl-a1b2c3", p[Names.HOST_NAME])
    }

    @Test fun aHostNameShellyGaveThePanelStays() {
        p[Names.HOST_NAME] = "ShellyWallDisplay-A1B2C3"
        ShellyXlAgent(props).nameHost("shelly-wall-display-xl-a1b2c3")
        assertEquals("ShellyWallDisplay-A1B2C3", p[Names.HOST_NAME])
    }

    @Test fun theTimeZoneIsDesiredState() {
        val agent = ShellyXlAgent(props)
        agent.timeZone.want("Europe/Madrid")
        assertEquals("Europe/Madrid", p[Names.TIME_ZONE])
        assertNull("no agent running, no version", agent.timeZone.version())
        p[Names.SERVICE_STATE] = "running"; p[Names.VERSION] = "1"
        assertEquals(1, agent.timeZone.version())
    }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.generic

import dev.glassworks.frame.AgentCapability
import dev.glassworks.frame.DeviceFrame
import dev.glassworks.frame.FrameRelease
import dev.glassworks.frame.NoAgent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DeviceFrameAgentTest {
    @get:Rule val tmp = TemporaryFolder()

    private class FakeProps(private val map: MutableMap<String, String> = mutableMapOf()) : AgentProps {
        val sets = mutableListOf<Pair<String, String>>()
        override fun get(name: String): String = map[name].orEmpty()
        override fun set(name: String, value: String) {
            sets += name to value
            map[name] = value
        }
        override fun sleep(ms: Long) {}
    }

    @Test fun factoryActivatesOnlyOnRootedDeviceFrames() {
        assertSame(NoAgent, FrameAgentFactory.forFrame(null))
        assertSame(NoAgent, FrameAgentFactory.forFrame(DeviceFrame.LULULEMON_MIRROR))
        val mirror11 = FrameAgentFactory.forFrame(DeviceFrame.LULULEMON_MIRROR_1_1)
        assertTrue(mirror11 is DeviceFrameAgent)
        assertEquals(DeviceFrameAgent.DECLARED, mirror11.declared)

        assertNull(FrameAgentFactory.manageOwn(NoAgent).usb)
        val own = FrameAgentFactory.manageOwn(mirror11)
        assertTrue(own.usb != null)
        val diag = StringBuilder().apply(own.diagnostics).toString()
        assertTrue(diag.contains("Root side:"))
        assertTrue(diag.contains("sys.glassworks.adb.status ="))
        assertTrue(diag.contains("sys.glassworks.adb.network ="))
        assertTrue(diag.contains("ro.adb.secure ="))
    }

    @Test fun reportsCapabilitiesAndTrustsOnlyRootOwnedBundleState() {
        val props = FakeProps(mutableMapOf(
            DeviceFrameAgent.Names.SERVICE_STATE to "running",
            DeviceFrameAgent.Names.VERSION to "1",
            DeviceFrameAgent.Names.UPDATE_VERSION to "1",
            DeviceFrameAgent.Names.PORTAL_STATUS to "off",
            DeviceFrameAgent.Names.HOTSPOT_NAME_STATUS to "glassworks",
            FrameRelease.ID_PROP to "lululemon-mirror-1.1",
        ))
        val pubDir = tmp.newFolder("pub")
        val btFile = File(pubDir, "bluetooth-address").apply { writeText("11:22:33:44:55:66\n") }
        val bundleFile = File(pubDir, "frame-bundle").apply { writeText("ok 0.1.0\n") }

        val agent = DeviceFrameAgent("lululemon-mirror-1.1", props, btFile, bundleFile, ownerUid = { 0 })
        assertEquals(1, agent.version())
        assertTrue(agent.offers(AgentCapability.TIME_ZONE))
        assertTrue(agent.offers(AgentCapability.APP_UPDATES))
        assertTrue(agent.offers(AgentCapability.HOTSPOT_PORTAL))
        assertTrue(agent.offers(AgentCapability.HOTSPOT_NAME))
        assertTrue(agent.offers(AgentCapability.BLUETOOTH_ADDRESS))
        assertTrue(agent.offers(AgentCapability.FRAME_BUNDLE))
        assertFalse(agent.offers(AgentCapability.RADIO_MODE))
        assertEquals("11:22:33:44:55:66\n", agent.bluetoothAddress())

        // Non-root owner must be refused for bundle state
        val untrusted = DeviceFrameAgent("lululemon-mirror-1.1", props, btFile, bundleFile, ownerUid = { 10099 })
        assertNull(untrusted.bundle.state())
        assertFalse(untrusted.offers(AgentCapability.FRAME_BUNDLE))
        // Unreadable root-owned frame-bundle (SELinux Enforcing 0.1.0 boot image) falls back to loader properties
        val unreadable = File(pubDir, "missing-or-unreadable")
        val fallbackProps = FakeProps(mutableMapOf(
            FrameRelease.ID_PROP to "lululemon-mirror-1.1",
            DeviceFrameAgent.Names.BUNDLE_STATE_PROP to "none",
            DeviceFrameAgent.Names.BUNDLE_STAGED_PROP to "1.1.6",
        ))
        val fallbackAgent = DeviceFrameAgent("lululemon-mirror-1.1", fallbackProps, btFile, unreadable, ownerUid = { 0 })
        assertEquals("none - 0 1.1.6\n", fallbackAgent.bundle.state())
        assertTrue(fallbackAgent.offers(AgentCapability.FRAME_BUNDLE))
        // Non-root owner still cannot trigger the fallback
        val untrustedFallback = DeviceFrameAgent("lululemon-mirror-1.1", fallbackProps, btFile, unreadable, ownerUid = { 10099 })
        assertNull(untrustedFallback.bundle.state())
        assertFalse(untrustedFallback.offers(AgentCapability.FRAME_BUNDLE))
        // Stopped or restarting service must not report as available
        for (state in listOf("", "stopped", "restarting")) {
            val down = FakeProps(mutableMapOf(
                DeviceFrameAgent.Names.SERVICE_STATE to state,
                DeviceFrameAgent.Names.VERSION to "1",
            ))
            val downAgent = DeviceFrameAgent("lululemon-mirror-1.1", down, btFile, bundleFile, ownerUid = { 0 })
            assertNull("state=$state must not be treated as running", downAgent.version())
            assertFalse(downAgent.offers(AgentCapability.TIME_ZONE))
        }
    }

    @Test fun appUpdateRequestsServiceAndReturnsOnOk() {
        val props = FakeProps()
        val agent = DeviceFrameAgent("lululemon-mirror-1.1", object : AgentProps {
            override fun get(name: String) = if (name == DeviceFrameAgent.Names.UPDATE_STATUS) "ok" else props.get(name)
            override fun set(name: String, value: String) = props.set(name, value)
            override fun sleep(ms: Long) {}
        }, now = { 0L })
        val steps = mutableListOf<String>()
        val err = agent.appUpdates.install("1.2.0", steps::add) { false }
        assertNull(err)
        assertTrue(props.sets.contains(DeviceFrameAgent.Names.UPDATE_STATUS to "requested"))
        assertTrue(props.sets.contains("ctl.start" to DeviceFrameAgent.Names.UPDATE_SERVICE))
    }

    @Test fun enforcingFileBridgeWritesRequestFilesAndIgnoresStaleStatus() {
        val reqDir = tmp.newFolder("agent-req")
        val props = FakeProps(mutableMapOf(DeviceFrameAgent.Names.UPDATE_STATUS to "ok: previous update"))
        var ticks = 0
        val agent = DeviceFrameAgent("lululemon-mirror-1.1", object : AgentProps {
            override fun get(name: String) = props.get(name)
            override fun set(name: String, value: String) = props.set(name, value)
            override fun sleep(ms: Long) {
                ticks++
                if (ticks == 1) {
                    // The bridge unlinks the request before publishing the new status.
                    assertEquals("requested\n", File(reqDir, "update").readText())
                    assertTrue(File(reqDir, "update").delete())
                } else if (ticks == 2) {
                    props.set(DeviceFrameAgent.Names.UPDATE_STATUS, "running: installing")
                } else if (ticks == 3) {
                    props.set(DeviceFrameAgent.Names.UPDATE_STATUS, "ok: installed 1.2.0")
                }
            }
        }, now = { ticks * 1_000L }, requestDir = reqDir)

        agent.timeZone.want("America/Los_Angeles")
        agent.bundle.request()
        agent.bundle.restart()
        assertNull(agent.appUpdates.install("1.2.0", {}) { false })

        assertEquals(3, ticks)
        assertEquals("America/Los_Angeles\n", File(reqDir, "timezone").readText())
        assertEquals("requested\n", File(reqDir, "bundle").readText())
        assertEquals("glassworks-frame-update\n", File(reqDir, "reboot").readText())
        assertFalse("update request file should be consumed by agent", File(reqDir, "update").exists())
    }

    private fun bridgeResult(consumed: Boolean = true, status: (Long) -> String): Pair<String?, Long> {
        val dir = tmp.newFolder()
        var elapsed = 0L
        val props = object : AgentProps {
            override fun get(name: String) = status(elapsed)
            override fun set(name: String, value: String) = error("unexpected direct property write")
            override fun sleep(ms: Long) {
                if (consumed) File(dir, "update").delete()
                elapsed += ms
            }
        }
        val agent = DeviceFrameAgent("lululemon-mirror-1.1", props, now = { elapsed }, requestDir = dir)
        val error = agent.appUpdates.install("1.2.0", {}) { elapsed > 60_000 }
        return error to elapsed
    }

    @Test fun consumingARequestWithoutChangingAnOldSuccessTimesOut() {
        val (error, elapsed) = bridgeResult { "ok: previous installation" }
        assertTrue(requireNotNull(error).contains("did not start"))
        assertEquals(30_000L, elapsed)
    }

    @Test fun anUnclaimedRequestNeverReusesThePreviousError() {
        val (error, elapsed) = bridgeResult(consumed = false) { "error: missing frame config" }
        assertTrue(requireNotNull(error).contains("did not start"))
        assertEquals(30_000L, elapsed)
    }

    @Test fun consecutiveIdenticalFailuresSurfaceTwoPollsAfterPickup() {
        val (error, elapsed) = bridgeResult { "error: missing frame config" }
        assertEquals("root update service: missing frame config", error)
        assertEquals(3_000L, elapsed)
    }

    @Test fun anOldErrorCanRemainVisibleBetweenPickupAndTheNewStatus() {
        val (error, elapsed) = bridgeResult { if (it < 3_000) "error: old failure" else "ok: installed" }
        assertNull(error)
        assertEquals(3_000L, elapsed)
    }
}

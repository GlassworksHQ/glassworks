/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shellyx1i.frame

import android.os.SystemClock
import android.util.Log
import dev.glassworks.frame.AgentCapability
import dev.glassworks.frame.AgentCapability.APP_UPDATES
import dev.glassworks.frame.AgentCapability.BLUETOOTH_ADDRESS
import dev.glassworks.frame.AgentCapability.FRAME_BUNDLE
import dev.glassworks.frame.AgentCapability.HOTSPOT_NAME
import dev.glassworks.frame.AgentCapability.HOTSPOT_PORTAL
import dev.glassworks.frame.AgentCapability.LOADER_INSTALL
import dev.glassworks.frame.AgentCapability.RADIO_FIREWALL
import dev.glassworks.frame.AgentCapability.RADIO_FIRMWARE
import dev.glassworks.frame.AgentCapability.RADIO_MODE
import dev.glassworks.frame.AgentCapability.TIME_ZONE
import dev.glassworks.frame.BundleAgent
import dev.glassworks.frame.FrameAgent
import dev.glassworks.frame.FrameRelease
import dev.glassworks.frame.RootUpdates
import dev.glassworks.frame.TimeZoneAgent
import dev.glassworks.update.UpdateHelper
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

interface X1iProps {
    fun get(name: String): String
    fun set(name: String, value: String)
    fun sleep(ms: Long) = Thread.sleep(ms)
}

object ShellProps : X1iProps {
    override fun get(name: String): String = try {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, name) as? String ?: ""
    } catch (_: ReflectiveOperationException) {
        run("getprop", name)
    } catch (_: SecurityException) {
        run("getprop", name)
    }

    override fun set(name: String, value: String) { run("setprop", name, value) }

    private fun run(vararg cmd: String): String = try {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText().trim()
        p.waitFor(3, TimeUnit.SECONDS)
        out
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        Log.w(ShellyX1iAgent.TAG, "${cmd.first()} interrupted: ${e.message}")
        ""
    } catch (e: IOException) {
        Log.w(ShellyX1iAgent.TAG, "${cmd.first()} failed: ${e.message}")
        ""
    } catch (e: SecurityException) {
        Log.w(ShellyX1iAgent.TAG, "${cmd.first()} denied: ${e.message}")
        ""
    }
}

/**
 * The Shelly Wall Display X1i's frame agent (frames/shelly-wall-display-x1i/tools/root): time zone, Bluetooth address,
 * setup hotspot portal & name, root app updates, and signed frame bundles.
 */
class ShellyX1iAgent(
    private val props: X1iProps = ShellProps,
    private val bluetoothFile: File = File(Names.BLUETOOTH_FILE),
    bundleState: File = File(Names.BUNDLE_STATE),
    ownerUid: (File) -> Int? = ::lstatUid,
) : FrameAgent {
    override val declared: Set<AgentCapability> = DECLARED

    override val timeZone: TimeZoneAgent = X1iTimeZone(props, ::version)

    override val bundle: BundleAgent = X1iBundle(props, bundleState, ownerUid)

    override val appUpdates: RootUpdates = X1iRootUpdates(props)

    override fun version(): Int? {
        if (props.get(Names.SERVICE_STATE).isEmpty()) return null
        return props.get(Names.VERSION).trim().toIntOrNull() ?: 1
    }

    override fun offers(capability: AgentCapability): Boolean = when (capability) {
        TIME_ZONE -> version() != null
        HOTSPOT_PORTAL -> props.get(Names.PORTAL_STATUS).isNotEmpty()
        HOTSPOT_NAME -> props.get(Names.HOTSPOT_NAME_STATUS).isNotEmpty()
        APP_UPDATES -> props.get(Names.UPDATE_VERSION).trim().toIntOrNull()?.let { it >= 1 } == true
        FRAME_BUNDLE -> props.get(FrameRelease.ID_PROP).trim() == ShellyX1iFrame.ID &&
            bundle.state()?.trim()?.substringBefore(' ') in BUNDLE_STATES
        BLUETOOTH_ADDRESS -> bluetoothAddress() != null
        RADIO_MODE, RADIO_FIREWALL, RADIO_FIRMWARE, LOADER_INSTALL -> false
    }

    override fun bluetoothAddress(): String? = try {
        bluetoothFile.readText().takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }

    /**
     * Gives the panel [name] as its Android host name when Shelly never set one, as on the XL, whose Android the X1i
     * shares (frames/shelly-wall-display-xl/research/hardware.md, "The panel shows as localhost"). Not tried on an X1i.
     */
    fun nameHost(name: String) {
        if (props.get(Names.HOST_NAME).isBlank()) props.set(Names.HOST_NAME, name)
    }

    object Names {
        const val SERVICE = "glassworks_agent"
        const val SERVICE_STATE = "init.svc.$SERVICE"
        const val VERSION = "sys.glassworks.agent.version"
        const val TIME_ZONE = "persist.glassworks.timezone"
        /** Shelly's own (`/system/etc/init/stargate.rc`), not the agent's. */
        const val HOST_NAME = "persist.mdns.hostname"
        const val TIME_ZONE_STATUS = "sys.glassworks.timezone.status"
        const val PORTAL_STATUS = "sys.glassworks.portal.status"
        const val HOTSPOT_NAME = "persist.glassworks.hotspot_name"
        const val HOTSPOT_NAME_STATUS = "sys.glassworks.hotspot_name.status"
        const val PUB_DIR = "/data/glassworks-pub"
        const val BLUETOOTH_FILE = "$PUB_DIR/bluetooth-address"
        const val UPDATE_SERVICE = "glassworks_update"
        const val UPDATE_STATUS = "sys.glassworks.update.status"
        const val UPDATE_VERSION = "sys.glassworks.update.version"
        const val BUNDLE_SERVICE = "glassworks_bundle"
        const val BUNDLE_STATUS = "sys.glassworks.bundle.status"
        const val BUNDLE_STATE_PROP = "sys.glassworks.bundle.state"
        const val BUNDLE_STAGE = "frame/bundle-in"
        const val BUNDLE_STATE = "$PUB_DIR/frame-bundle"
        const val BUNDLE_FORMAT = "GLASSWORKS-BUNDLE 1"
    }

    companion object {
        const val TAG = "Glassworks.Agent"

        val DECLARED: Set<AgentCapability> = setOf(APP_UPDATES, TIME_ZONE, BLUETOOTH_ADDRESS, HOTSPOT_PORTAL, HOTSPOT_NAME, FRAME_BUNDLE)

        private val BUNDLE_STATES = setOf("ok", "bad", "none")

        fun lstatUid(f: File): Int? = try { android.system.Os.lstat(f.path).st_uid } catch (_: Throwable) { null }
    }
}

class X1iTimeZone(private val props: X1iProps, private val agentVersion: () -> Int?) : TimeZoneAgent {
    override fun wanted() = props.get(ShellyX1iAgent.Names.TIME_ZONE).trim()
    override fun want(zone: String) = props.set(ShellyX1iAgent.Names.TIME_ZONE, zone)
    override fun status() = props.get(ShellyX1iAgent.Names.TIME_ZONE_STATUS)
    override fun current() = props.get("persist.sys.timezone")
    override fun version() = agentVersion()
}

class X1iBundle(private val props: X1iProps, private val stateFile: File, private val ownerUid: (File) -> Int?) : BundleAgent {
    override val stageDir = ShellyX1iAgent.Names.BUNDLE_STAGE
    override val format = ShellyX1iAgent.Names.BUNDLE_FORMAT

    override fun state(): String? {
        if (ownerUid(stateFile) != 0 || stateFile.parentFile?.let(ownerUid) != 0) return null
        return runCatching { stateFile.readText() }.getOrNull()
    }

    override fun rejected(): String? = BundleAgent.rejectedWhy(props.get(ShellyX1iAgent.Names.BUNDLE_STATE_PROP))

    override fun request() {
        props.set(ShellyX1iAgent.Names.BUNDLE_STATUS, "requested")
        props.set("ctl.start", ShellyX1iAgent.Names.BUNDLE_SERVICE)
    }

    override fun running() = props.get("init.svc.${ShellyX1iAgent.Names.BUNDLE_SERVICE}") == "running"

    override fun status() = props.get(ShellyX1iAgent.Names.BUNDLE_STATUS)

    override fun restart() = props.set("sys.powerctl", "reboot,glassworks-frame-update")
}

class X1iRootUpdates(private val props: X1iProps, private val now: () -> Long = SystemClock::elapsedRealtime) : RootUpdates {
    override fun lastFailure(): String? {
        val st = UpdateHelper.parseStatus(props.get(ShellyX1iAgent.Names.UPDATE_STATUS)) ?: return null
        return if (st.state == "error") st.detail else null
    }

    override fun install(version: String, installing: (String) -> Unit, over: () -> Boolean): String? {
        props.set(ShellyX1iAgent.Names.UPDATE_STATUS, "requested")
        props.set("ctl.start", ShellyX1iAgent.Names.UPDATE_SERVICE)
        installing("Installing $version (root update service)")
        val started = now()
        while (!over()) {
            val st = UpdateHelper.parseStatus(props.get(ShellyX1iAgent.Names.UPDATE_STATUS))
            when (st?.state) {
                "ok" -> { installing("Installed $version; restarting"); return null }
                "error" -> return "root update service: ${st.detail}"
                "running" -> Unit
                else -> if (now() - started > START_TIMEOUT_MS) return "the root update service did not start (${ShellyX1iAgent.Names.UPDATE_SERVICE})"
            }
            try { props.sleep(1_000) } catch (_: InterruptedException) { return null }
        }
        return null
    }

    private companion object {
        const val START_TIMEOUT_MS = 30_000L
    }
}

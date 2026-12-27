/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.generic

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

/** System-property transport for [DeviceFrameAgent] ([ShellAgentProps] on device, a fake map in tests). */
interface AgentProps {
    fun get(name: String): String
    fun set(name: String, value: String)
    fun sleep(ms: Long) = Thread.sleep(ms)
}

/** Reads properties via `android.os.SystemProperties` and writes via `setprop` (direct builds only; excluded from Play). */
object ShellAgentProps : AgentProps {
    override fun get(name: String): String = try {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, name) as? String ?: ""
    } catch (_: Exception) {
        run("getprop", name)
    }

    override fun set(name: String, value: String) { run("setprop", name, value) }

    private fun run(vararg cmd: String): String = try {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText().trim()
        p.waitFor()
        out
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        Log.w(DeviceFrameAgent.TAG, "${cmd.first()} interrupted: ${e.message}")
        ""
    } catch (e: IOException) {
        Log.w(DeviceFrameAgent.TAG, "${cmd.first()} failed: ${e.message}")
        ""
    } catch (e: SecurityException) {
        Log.w(DeviceFrameAgent.TAG, "${cmd.first()} denied: ${e.message}")
        ""
    }
}

/**
 * Shared [FrameAgent] client for rooted `device` frames running `:generic-android` (e.g. lululemon Studio
 * Mirror 1.1). Talks to the shared `frame-agent/` contract (`docs/frame-agent.md`): `glassworks_agent`,
 * `glassworks_update`, and `glassworks_bundle`. Compiled only into direct builds (`debug`/`release`/`legacy`),
 * never into Google Play (`play`).
 */
class DeviceFrameAgent(
    private val frameId: String,
    private val props: AgentProps = ShellAgentProps,
    private val bluetoothFile: File = File(Names.BLUETOOTH_FILE),
    bundleState: File = File(Names.BUNDLE_STATE),
    ownerUid: (File) -> Int? = ::lstatUid,
    now: () -> Long = SystemClock::elapsedRealtime,
    /** App-owned request dir (`files/agent`) for SELinux Enforcing user builds where unprivileged `setprop` is denied. */
    private val requestDir: File? = null,
) : FrameAgent {
    override val declared: Set<AgentCapability> = DECLARED

    override val timeZone: TimeZoneAgent = DeviceTimeZone(props, ::version, ::writeRequest)

    override val bundle: BundleAgent = DeviceBundle(props, bundleState, ownerUid, ::writeRequest)

    override val appUpdates: RootUpdates = DeviceRootUpdates(props, now, ::writeRequest, ::requestPending)

    private fun requestPending(name: String): Boolean = requestDir?.let { File(it, name).exists() } == true

    private fun writeRequest(name: String, value: String): Boolean {
        val dir = requestDir ?: return false
        return try {
            dir.mkdirs()
            val tmp = File(dir, ".$name.tmp")
            val dst = File(dir, name)
            tmp.writeText("$value\n")
            if (!tmp.renameTo(dst)) dst.writeText("$value\n")
            true
        } catch (e: Exception) {
            Log.w(TAG, "writeRequest($name) failed: ${e.message}")
            false
        }
    }

    override fun version(): Int? {
        if (props.get(Names.SERVICE_STATE).trim() != "running") return null
        return props.get(Names.VERSION).trim().toIntOrNull() ?: 1
    }

    override fun offers(capability: AgentCapability): Boolean = when (capability) {
        TIME_ZONE -> version() != null
        HOTSPOT_PORTAL -> props.get(Names.PORTAL_STATUS).isNotEmpty()
        HOTSPOT_NAME -> props.get(Names.HOTSPOT_NAME_STATUS).isNotEmpty()
        APP_UPDATES -> props.get(Names.UPDATE_VERSION).trim().toIntOrNull()?.let { it >= 1 } == true
        FRAME_BUNDLE -> props.get(FrameRelease.ID_PROP).trim() == frameId &&
            bundle.state()?.trim()?.substringBefore(' ') in BUNDLE_STATES
        BLUETOOTH_ADDRESS -> bluetoothAddress() != null
        RADIO_MODE, RADIO_FIREWALL, RADIO_FIRMWARE, LOADER_INSTALL -> false
    }

    override fun bluetoothAddress(): String? = try {
        bluetoothFile.readText().takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }

    object Names {
        const val SERVICE = "glassworks_agent"
        const val SERVICE_STATE = "init.svc.$SERVICE"
        const val VERSION = "sys.glassworks.agent.version"
        const val TIME_ZONE = "persist.glassworks.timezone"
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
        const val BUNDLE_STAGED_PROP = "sys.glassworks.bundle.staged"
        const val BUNDLE_STAGE = "frame/bundle-in"
        const val BUNDLE_STATE = "$PUB_DIR/frame-bundle"
        const val BUNDLE_FORMAT = "GLASSWORKS-BUNDLE 1"
    }

    companion object {
        const val TAG = "Glassworks.Agent"
        val DECLARED: Set<AgentCapability> = setOf(APP_UPDATES, TIME_ZONE, BLUETOOTH_ADDRESS, HOTSPOT_PORTAL, HOTSPOT_NAME, FRAME_BUNDLE)
        internal val BUNDLE_STATES = setOf("ok", "bad", "none")

        fun lstatUid(f: File): Int? = try { android.system.Os.lstat(f.path).st_uid } catch (_: Throwable) { null }
    }
}

private class DeviceTimeZone(
    private val props: AgentProps,
    private val agentVersion: () -> Int?,
    private val writeRequest: (String, String) -> Boolean,
) : TimeZoneAgent {
    override fun wanted() = props.get(DeviceFrameAgent.Names.TIME_ZONE).trim()
    override fun want(zone: String) {
        if (!writeRequest("timezone", zone)) props.set(DeviceFrameAgent.Names.TIME_ZONE, zone)
    }
    override fun status() = props.get(DeviceFrameAgent.Names.TIME_ZONE_STATUS)
    override fun current() = props.get("persist.sys.timezone")
    override fun version() = agentVersion()
}

private class DeviceBundle(
    private val props: AgentProps,
    private val stateFile: File,
    private val ownerUid: (File) -> Int?,
    private val writeRequest: (String, String) -> Boolean,
) : BundleAgent {
    override val stageDir = DeviceFrameAgent.Names.BUNDLE_STAGE
    override val format = DeviceFrameAgent.Names.BUNDLE_FORMAT

    override fun state(): String? {
        if (ownerUid(stateFile) != 0 || stateFile.parentFile?.let(ownerUid) != 0) return null
        runCatching { stateFile.readText() }.getOrNull()?.let { return it }
        // Fallback for SELinux Enforcing 0.1.0 boot images whose loader wrote /data/glassworks-pub/frame-bundle
        // with system_data_file before frame-agent labeled $PUB_DIR system_file: lstat already confirmed uid 0.
        val rawState = props.get(DeviceFrameAgent.Names.BUNDLE_STATE_PROP).trim().substringBefore(' ')
        if (rawState !in DeviceFrameAgent.BUNDLE_STATES) return null
        val loaded = if (rawState == "ok") props.get(FrameRelease.VERSION_PROP).trim().ifEmpty { "-" } else "-"
        val staged = props.get(DeviceFrameAgent.Names.BUNDLE_STAGED_PROP).trim().ifEmpty { "-" }
        return "$rawState $loaded 0 $staged\n"
    }

    override fun rejected(): String? = BundleAgent.rejectedWhy(props.get(DeviceFrameAgent.Names.BUNDLE_STATE_PROP))

    override fun request() {
        if (!writeRequest("bundle", "requested")) {
            props.set(DeviceFrameAgent.Names.BUNDLE_STATUS, "requested")
            props.set("ctl.start", DeviceFrameAgent.Names.BUNDLE_SERVICE)
        }
    }

    override fun running() = props.get("init.svc.${DeviceFrameAgent.Names.BUNDLE_SERVICE}") == "running"

    override fun status() = props.get(DeviceFrameAgent.Names.BUNDLE_STATUS)

    override fun restart() {
        if (!writeRequest("reboot", "glassworks-frame-update")) {
            props.set("sys.powerctl", "reboot,glassworks-frame-update")
        }
    }
}

private class DeviceRootUpdates(
    private val props: AgentProps,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val writeRequest: (String, String) -> Boolean,
    private val requestPending: (String) -> Boolean = { false },
) : RootUpdates {
    override fun lastFailure(): String? {
        val st = UpdateHelper.parseStatus(props.get(DeviceFrameAgent.Names.UPDATE_STATUS)) ?: return null
        return if (st.state == "error") st.detail else null
    }

    override fun install(version: String, installing: (String) -> Unit, over: () -> Boolean): String? {
        val priorStatus = UpdateHelper.parseStatus(props.get(DeviceFrameAgent.Names.UPDATE_STATUS))
        val usedFileBridge = writeRequest("update", "requested")
        if (!usedFileBridge) {
            props.set(DeviceFrameAgent.Names.UPDATE_STATUS, "requested")
            props.set("ctl.start", DeviceFrameAgent.Names.UPDATE_SERVICE)
        }
        installing("Installing $version (root update service)")
        val started = now()
        var acknowledged = !usedFileBridge
        var repeatedErrorPolls = 0
        while (!over()) {
            val pickedUp = !acknowledged && !requestPending("update")
            val current = UpdateHelper.parseStatus(props.get(DeviceFrameAgent.Names.UPDATE_STATUS))
            if (!acknowledged) {
                when {
                    !pickedUp || current == null -> repeatedErrorPolls = 0
                    current != priorStatus -> acknowledged = true
                    current.state == "error" -> {
                        // The bridge unlinks before publishing "requested". Give it two more polls
                        // in case we caught the old error, but never infer success from an old "ok".
                        repeatedErrorPolls++
                        acknowledged = repeatedErrorPolls >= 3
                    }
                }
            }
            val st = if (acknowledged) current else null
            when (st?.state) {
                "ok" -> { installing("Installed $version; restarting"); return null }
                "error" -> return "root update service: ${st.detail}"
                "running" -> Unit
                else -> if (now() - started >= START_TIMEOUT_MS) {
                    return "the root update service did not start (${DeviceFrameAgent.Names.UPDATE_SERVICE})"
                }
            }
            try {
                props.sleep(1_000)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return null
            }
        }
        return null
    }

    private companion object {
        const val START_TIMEOUT_MS = 30_000L
    }
}

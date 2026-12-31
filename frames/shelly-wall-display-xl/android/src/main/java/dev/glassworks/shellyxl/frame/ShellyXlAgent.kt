package dev.glassworks.shellyxl.frame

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
import java.util.concurrent.TimeUnit

/** Android's system properties, the agent's transport ([ShellProps] on the panel, a map in a test). */
interface XlProps {
    fun get(name: String): String
    fun set(name: String, value: String)
    fun sleep(ms: Long) = Thread.sleep(ms)
}

/**
 * The panel's properties: read through `android.os.SystemProperties` (no process), set with `setprop` as the app's uid.
 * SELinux is permissive on the XL's stock firmware (research/hardware.md), as on the S1, so an app may set them; the
 * agent trusts none of them for anything but low-stakes desired state (docs/frame-agent.md#trust).
 */
object ShellProps : XlProps {
    private val systemPropsGet by lazy {
        runCatching { Class.forName("android.os.SystemProperties").getMethod("get", String::class.java) }.getOrNull()
    }

    override fun get(name: String): String = try {
        val m = systemPropsGet
        if (m != null) m.invoke(null, name) as? String ?: "" else run("getprop", name)
    } catch (_: Exception) {
        run("getprop", name)
    }

    override fun set(name: String, value: String) { run("setprop", name, value) }

    private fun run(vararg cmd: String): String = try {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText().trim()
        p.waitFor(3, TimeUnit.SECONDS)
        out
    } catch (e: Exception) {
        Log.w(ShellyXlAgent.TAG, "${cmd.first()} failed: ${e.message}")
        ""
    }
}

/**
 * The XL's frame agent (docs/frame-agent.md), the root side in the XL's patched boot image
 * (frames/shelly-wall-display-xl/tools/root): `glassworks_agent` (time zone, Bluetooth address, the setup hotspot's
 * portal and name), and the loader's `glassworks_update` and `glassworks_bundle` services. The transport is the S1's
 * frame-loader names ([Names]): properties for small state, files in the app's own dir for anything larger, init
 * services started with `ctl.start`. No radio: the XL has none.
 */
class ShellyXlAgent(
    private val props: XlProps = ShellProps,
    /** The Bluetooth address file, root 0644 ([Names.BLUETOOTH_FILE]). */
    private val bluetoothFile: File = File(Names.BLUETOOTH_FILE),
    /** The installed bundle's state file, root 0644 ([Names.BUNDLE_STATE]). */
    bundleState: File = File(Names.BUNDLE_STATE),
    /** Who owns a file, without following symlinks: only a root-owned state file counts. */
    ownerUid: (File) -> Int? = ::lstatUid,
) : FrameAgent {
    override val declared: Set<AgentCapability> = DECLARED

    override val timeZone: TimeZoneAgent = XlTimeZone(props, ::version)

    override val bundle: BundleAgent = XlBundle(props, bundleState, ownerUid)

    override val appUpdates: RootUpdates = XlRootUpdates(props)

    /** The agent's contract version; null when it doesn't run (a stock boot image, or one without the agent). */
    override fun version(): Int? {
        if (props.get(Names.SERVICE_STATE).isEmpty()) return null
        return props.get(Names.VERSION).trim().toIntOrNull() ?: 1
    }

    override fun offers(capability: AgentCapability): Boolean = when (capability) {
        TIME_ZONE -> version() != null
        HOTSPOT_PORTAL -> props.get(Names.PORTAL_STATUS).isNotEmpty()
        HOTSPOT_NAME -> props.get(Names.HOTSPOT_NAME_STATUS).isNotEmpty()
        APP_UPDATES -> props.get(Names.UPDATE_VERSION).trim().toIntOrNull()?.let { it >= 1 } == true
        // This boot's marker as well as the file: an undo keeps /data, and with it the file (docs/frame-agent.md#discovery).
        FRAME_BUNDLE -> props.get(FrameRelease.ID_PROP).trim() == ShellyXlFrame.ID &&
            bundle.state()?.trim()?.substringBefore(' ') in BUNDLE_STATES
        // The adapter's own address: it stays true without the agent.
        BLUETOOTH_ADDRESS -> bluetoothAddress() != null
        RADIO_MODE, RADIO_FIREWALL, RADIO_FIRMWARE, LOADER_INSTALL -> false
    }

    /** The agent's file, as it wrote it; the Bluetooth proxy checks the format. Never logged. */
    override fun bluetoothAddress(): String? = try {
        bluetoothFile.readText().takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }

    /**
     * Gives the panel [name] as its Android host name when it has none. Stock init sets `localhost`, and only Shelly's
     * launcher, which an install disables, sets [Names.HOST_NAME]; `stargate.rc` applies the property at once and on
     * every boot (research/hardware.md, "The panel shows as localhost"). A name Shelly already gave it stays.
     */
    fun nameHost(name: String) {
        if (props.get(Names.HOST_NAME).isBlank()) props.set(Names.HOST_NAME, name)
    }

    /** The root side's names: the S1 frame loader's (contract 5), which the XL's scripts use as they are. */
    object Names {
        const val SERVICE = "glassworks_agent"
        const val SERVICE_STATE = "init.svc.$SERVICE"
        const val VERSION = "sys.glassworks.agent.version"
        const val TIME_ZONE = "persist.glassworks.timezone"
        const val TIME_ZONE_STATUS = "sys.glassworks.timezone.status"
        /** Shelly's own (`/system/etc/init/stargate.rc`), not the agent's. */
        const val HOST_NAME = "persist.mdns.hostname"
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

        /** frame.json's `agent.capabilities` (the agent contract test checks it). */
        val DECLARED: Set<AgentCapability> = setOf(APP_UPDATES, TIME_ZONE, BLUETOOTH_ADDRESS, HOTSPOT_PORTAL, HOTSPOT_NAME, FRAME_BUNDLE)

        /** The first word of a bundle state file. */
        private val BUNDLE_STATES = setOf("ok", "bad", "none")

        fun lstatUid(f: File): Int? = try { android.system.Os.lstat(f.path).st_uid } catch (_: Throwable) { null }
    }
}

/** `time-zone`: the zone the agent keeps, as the S1's (docs/frame-agent.md#capabilities). */
class XlTimeZone(private val props: XlProps, private val agentVersion: () -> Int?) : TimeZoneAgent {
    override fun wanted() = props.get(ShellyXlAgent.Names.TIME_ZONE).trim()
    override fun want(zone: String) = props.set(ShellyXlAgent.Names.TIME_ZONE, zone)
    override fun status() = props.get(ShellyXlAgent.Names.TIME_ZONE_STATUS)
    override fun current() = props.get("persist.sys.timezone")
    override fun version() = agentVersion()
}

/**
 * `frame-bundle`: the loader's install service. The state comes from the root-owned file only, never from a property
 * any app may set; the property only words why a bundle was rejected.
 */
class XlBundle(private val props: XlProps, private val stateFile: File, private val ownerUid: (File) -> Int?) : BundleAgent {
    override val stageDir = ShellyXlAgent.Names.BUNDLE_STAGE
    override val format = ShellyXlAgent.Names.BUNDLE_FORMAT

    override fun state(): String? {
        if (ownerUid(stateFile) != 0 || stateFile.parentFile?.let(ownerUid) != 0) return null
        return runCatching { stateFile.readText() }.getOrNull()
    }

    override fun rejected(): String? = BundleAgent.rejectedWhy(props.get(ShellyXlAgent.Names.BUNDLE_STATE_PROP))

    override fun request() {
        props.set(ShellyXlAgent.Names.BUNDLE_STATUS, "requested")
        props.set("ctl.start", ShellyXlAgent.Names.BUNDLE_SERVICE)
    }

    override fun running() = props.get("init.svc.${ShellyXlAgent.Names.BUNDLE_SERVICE}") == "running"

    override fun status() = props.get(ShellyXlAgent.Names.BUNDLE_STATUS)

    /** init's reboot, with a reason of its own, as the S1's frame update restarts. */
    override fun restart() = props.set("sys.powerctl", "reboot,glassworks-frame-update")
}

/**
 * `app-updates`: the loader's `glassworks_update`, which installs `files/update/pending.apk` as an update of this app
 * only, without Android's confirmation. As the S1's RootUpdateInstaller, on the XL's names.
 */
class XlRootUpdates(private val props: XlProps, private val now: () -> Long = SystemClock::elapsedRealtime) : RootUpdates {
    override fun lastFailure(): String? {
        val st = UpdateHelper.parseStatus(props.get(ShellyXlAgent.Names.UPDATE_STATUS)) ?: return null
        return if (st.state == "error") st.detail else null
    }

    override fun install(version: String, installing: (String) -> Unit, over: () -> Boolean): String? {
        props.set(ShellyXlAgent.Names.UPDATE_STATUS, "requested")
        props.set("ctl.start", ShellyXlAgent.Names.UPDATE_SERVICE)
        installing("Installing $version (root update service)")
        val started = now()
        while (!over()) {
            val st = UpdateHelper.parseStatus(props.get(ShellyXlAgent.Names.UPDATE_STATUS))
            when (st?.state) {
                "ok" -> { installing("Installed $version; restarting"); return null }
                "error" -> return "root update service: ${st.detail}"
                "running" -> Unit
                else -> if (now() - started > START_TIMEOUT_MS) return "the root update service did not start (${ShellyXlAgent.Names.UPDATE_SERVICE})"
            }
            try { props.sleep(1_000) } catch (_: InterruptedException) { return null }
        }
        return null
    }

    private companion object {
        const val START_TIMEOUT_MS = 30_000L
    }
}

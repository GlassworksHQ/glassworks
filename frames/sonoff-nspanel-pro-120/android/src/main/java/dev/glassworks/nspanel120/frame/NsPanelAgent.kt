package dev.glassworks.nspanel120.frame

import android.os.SystemClock
import dev.glassworks.frame.AgentCapability
import dev.glassworks.frame.AgentCapability.APP_UPDATES
import dev.glassworks.frame.AgentCapability.BLUETOOTH_ADDRESS
import dev.glassworks.frame.AgentCapability.FRAME_BUNDLE
import dev.glassworks.frame.AgentCapability.HOTSPOT_NAME
import dev.glassworks.frame.AgentCapability.HOTSPOT_PORTAL
import dev.glassworks.frame.AgentCapability.RADIO_FIREWALL
import dev.glassworks.frame.AgentCapability.RADIO_MODE
import dev.glassworks.frame.AgentCapability.TIME_ZONE
import dev.glassworks.frame.BundleAgent
import dev.glassworks.frame.DeviceFrame
import dev.glassworks.frame.FrameAgent
import dev.glassworks.frame.FrameRelease
import dev.glassworks.frame.RadioFile
import dev.glassworks.frame.RadioSetting
import dev.glassworks.frame.RadioStatus
import dev.glassworks.frame.RootUpdates
import dev.glassworks.frame.TimeZoneAgent
import dev.glassworks.radio.PropsRadio
import dev.glassworks.radio.RadioNames
import dev.glassworks.radio.SysProps
import dev.glassworks.update.UpdateHelper
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The NSPanel Pro 120's frame agent (docs/frame-agent.md), the root side in its patched boot image and signed frame
 * bundles (frames/sonoff-nspanel-pro-120/tools/root): `glassworks_agent` (time zone, Bluetooth address, the setup
 * hotspot's portal and name, USB & opt-in Network ADB on port 5556 for Manage's Security page over Android 8.1's
 * `UsbDebuggingManager` / `IUsbManager`, and from contract v2 Zigbee coordinator mode over TCP with its firewall),
 * and the loader's `glassworks_update` and `glassworks_bundle` services (frame bundles from frame 0.2.0 on: the boot
 * image's `glassworks_verify` checks them against the project keyring). SELinux is permissive on stock 3.7.0
 * (research/hardware.md), so the app sets the request properties itself; the agent trusts none of them beyond
 * low-stakes desired state.
 *
 * The hotspot name is a framework overlay on /vendor/overlay (Android 8.1's; tools/root/overlays).
 */
class NsPanelAgent(
    private val read: (String) -> String = DeviceFrame::systemProperty,
    private val write: (String, String) -> Unit = ::setProp,
    /** The Bluetooth address file, root 0644 ([BLUETOOTH_FILE]). */
    private val bluetoothFile: File = File(BLUETOOTH_FILE),
    /** The installed bundle's state file, root 0644 ([BUNDLE_STATE]). */
    bundleState: File = File(BUNDLE_STATE),
    /** Who owns a file, without following symlinks: only a root-owned state file counts. */
    ownerUid: (File) -> Int? = ::lstatUid,
    private val writeZone: (String) -> Unit = { write(ZONE, it) },
) : FrameAgent, TimeZoneAgent {
    private val props = object : SysProps {
        override fun get(name: String) = read(name)
        override fun set(name: String, value: String) = write(name, value)
        override fun peek(name: String) = read(name)
    }

    override val declared: Set<AgentCapability> = DECLARED
    override val timeZone: TimeZoneAgent get() = this
    override val appUpdates: RootUpdates = NsPanelRootUpdates(read, write)
    override val bundle: BundleAgent = NsPanelBundle(read, write, bundleState, ownerUid)
    override val radio: PropsRadio = PropsRadio(props, RADIO_NAMES)

    /** The agent's contract version; null when it doesn't run here (a stock boot, or a stale property on /data). */
    override fun version(): Int? {
        if (!ours() || read(SERVICE) != "running") return null
        return read(VERSION).toIntOrNull()?.takeIf { it >= 1 }
    }

    override fun offers(capability: AgentCapability): Boolean = when (capability) {
        TIME_ZONE -> version() != null
        HOTSPOT_PORTAL -> version() != null && read(PORTAL_STATUS).isNotBlank()
        HOTSPOT_NAME -> version() != null && read(HOTSPOT_NAME_STATUS).isNotBlank()
        RADIO_MODE -> (version() ?: 0) >= RADIO_CONTRACT_VERSION
        RADIO_FIREWALL -> (version() ?: 0) >= RADIO_CONTRACT_VERSION
        APP_UPDATES -> ours() && read(UPDATE_VERSION).trim().toIntOrNull()?.let { it >= 1 } == true
        // This boot's frame stamp as well as the file: an undo keeps /data, and with it the file.
        FRAME_BUNDLE -> ours() && bundle.state()?.trim()?.substringBefore(' ') in BUNDLE_STATES
        // The adapter's own address: it stays true without the agent.
        BLUETOOTH_ADDRESS -> bluetoothAddress() != null
        else -> false
    }

    /** The agent's file, only when it holds one well-formed address (upper case, as the agent writes it). Never logged. */
    override fun bluetoothAddress(): String? = try {
        bluetoothFile.readText().trim().uppercase().takeIf { MAC.matches(it) }
    } catch (_: Exception) {
        null
    }

    override fun wanted() = read(ZONE)
    override fun current() = read("persist.sys.timezone")
    override fun status() = if (version() == null) "" else read(STATUS)
    override fun want(zone: String) {
        if (version() != null && zone != wanted()) writeZone(zone)
    }

    private fun ours() = read(FrameRelease.ID_PROP) == NsPanelFrame.ID

    companion object {
        const val SERVICE = "init.svc.glassworks_agent"
        const val VERSION = "sys.glassworks.agent.version"
        const val ZONE = "persist.glassworks.timezone"
        const val STATUS = "sys.glassworks.timezone.status"
        const val PORTAL_STATUS = "sys.glassworks.portal.status"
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
        const val RADIO_CONTRACT_VERSION = 2
        const val RADIO_STATUS = "sys.glassworks.radio.status"
        const val RADIO_ALLOWED = "sys.glassworks.radio.allowed"
        const val RADIO_PEER = "sys.glassworks.radio.peer"
        const val AGENT_SOURCE = "sys.glassworks.agent.source"
        const val ADB_STATUS = "sys.glassworks.adb.status"
        const val ADB_AUTH = "sys.glassworks.adb.auth"
        const val ADB_NETWORK = "sys.glassworks.adb.network"
        const val COMPILE_STATUS = "sys.glassworks.compile.status"
        const val RADIO_MODE_PROP = "persist.glassworks.radio_mode"
        const val RADIO_ALLOW_PROP = "persist.glassworks.radio_allow"

        /** Root-side system properties included in Manage's diagnostics export (matching Shelly XL / S1). */
        val DIAGNOSTICS = listOf(
            FrameRelease.ID_PROP, FrameRelease.VERSION_PROP,
            VERSION, AGENT_SOURCE,
            ADB_STATUS, ADB_AUTH, ADB_NETWORK,
            "ro.adb.secure", "service.adb.tcp.port",
            PORTAL_STATUS, HOTSPOT_NAME_STATUS,
            STATUS, UPDATE_VERSION,
            BUNDLE_STATE_PROP, COMPILE_STATUS,
            RADIO_MODE_PROP, RADIO_STATUS,
        )

        val RADIO_NAMES = RadioNames(
            service = "glassworks_agent",
            version = VERSION,
            status = mapOf(
                RadioStatus.MODE to RADIO_STATUS,
                RadioStatus.ALLOWED to RADIO_ALLOWED,
                RadioStatus.PEER to RADIO_PEER,
                RadioStatus.THREAD_STORED to "sys.glassworks.radio.thread_stored",
                RadioStatus.THREAD_LEAVE to "sys.glassworks.radio.thread_leave",
                RadioStatus.ZIGBEE to "sys.glassworks.radio.zigbee",
                RadioStatus.FIRMWARE to "sys.glassworks.radio.fw",
                RadioStatus.FIRMWARE_TARGETS to "sys.glassworks.radio.fw_targets",
                RadioStatus.SOURCE to AGENT_SOURCE,
                RadioStatus.BUNDLE to BUNDLE_STATE_PROP,
            ),
            settings = mapOf(
                RadioSetting.MODE to RADIO_MODE_PROP,
                RadioSetting.ZIGBEE_STACK to "persist.glassworks.radio_zigbee",
                RadioSetting.ALLOW to RADIO_ALLOW_PROP,
            ),
            files = mapOf(
                RadioFile.THREAD_DATASET to "radio/thread-dataset",
                RadioFile.THREAD_LEAVE to "radio/thread-leave",
                RadioFile.FIRMWARE_REQUEST to "radio/fw-request",
                RadioFile.ZIGBEED to "radio/zigbeed-8.2.2",
                RadioFile.ZIGBEE_BACKUP to "radio/zigbee-backup.json",
            ),
            // SONOFF's Zigbee stack is managed only by glassworks_radio.sh as root (guard_process.sh + zgateway).
            vendorStopOrder = emptyList(),
            vendorWanted = { emptyMap() },
            modeCommandFile = "radio/mode-command",
        )

        private val MAC = Regex("[0-9A-F]{2}(?::[0-9A-F]{2}){5}")

        /** frame.json's `agent.capabilities` (the agent contract test checks it). */
        val DECLARED: Set<AgentCapability> = setOf(
            TIME_ZONE, APP_UPDATES, BLUETOOTH_ADDRESS, HOTSPOT_PORTAL, HOTSPOT_NAME, FRAME_BUNDLE,
            RADIO_MODE, RADIO_FIREWALL,
        )

        /** The first word of a bundle state file. */
        private val BUNDLE_STATES = setOf("ok", "bad", "none")

        fun lstatUid(f: File): Int? = try { android.system.Os.lstat(f.path).st_uid } catch (_: Throwable) { null }

        /** Runs as the application uid. The agent validates every value it reads back. */
        private fun setProp(name: String, value: String) {
            try {
                val process = ProcessBuilder("/system/bin/setprop", name, value).start()
                if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroy()
            } catch (_: java.io.IOException) {
                // A stock device may deny the write. The caller reads the state back.
            }
        }
    }
}

/**
 * `frame-bundle`: the loader's install service. The state comes from the root-owned file only, never from a property
 * any app may set; the property only words why a bundle was rejected. As the Wall Display XL's.
 */
class NsPanelBundle(
    private val read: (String) -> String,
    private val write: (String, String) -> Unit,
    private val stateFile: File,
    private val ownerUid: (File) -> Int?,
) : BundleAgent {
    override val stageDir = NsPanelAgent.BUNDLE_STAGE
    override val format = NsPanelAgent.BUNDLE_FORMAT

    override fun state(): String? {
        if (ownerUid(stateFile) != 0 || stateFile.parentFile?.let(ownerUid) != 0) return null
        return runCatching { stateFile.readText() }.getOrNull()
    }

    override fun rejected(): String? = BundleAgent.rejectedWhy(read(NsPanelAgent.BUNDLE_STATE_PROP))

    override fun request() {
        write(NsPanelAgent.BUNDLE_STATUS, "requested")
        write("ctl.start", NsPanelAgent.BUNDLE_SERVICE)
    }

    override fun running() = read("init.svc.${NsPanelAgent.BUNDLE_SERVICE}") == "running"

    override fun status() = read(NsPanelAgent.BUNDLE_STATUS)

    /** init's reboot, with a reason of its own, as the other frames' frame updates restart. */
    override fun restart() = write("sys.powerctl", "reboot,glassworks-frame-update")
}

/**
 * `app-updates`: the loader's `glassworks_update`, which installs `files/update/pending.apk` as an update of this app
 * only, without Android's confirmation. As the Wall Display XL's.
 */
class NsPanelRootUpdates(
    private val read: (String) -> String,
    private val write: (String, String) -> Unit,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val sleep: (Long) -> Unit = Thread::sleep,
) : RootUpdates {
    override fun lastFailure(): String? {
        val st = UpdateHelper.parseStatus(read(NsPanelAgent.UPDATE_STATUS)) ?: return null
        return if (st.state == "error") st.detail else null
    }

    override fun install(version: String, installing: (String) -> Unit, over: () -> Boolean): String? {
        write(NsPanelAgent.UPDATE_STATUS, "requested")
        write("ctl.start", NsPanelAgent.UPDATE_SERVICE)
        installing("Installing $version (root update service)")
        val started = now()
        while (!over()) {
            val st = UpdateHelper.parseStatus(read(NsPanelAgent.UPDATE_STATUS))
            when (st?.state) {
                "ok" -> { installing("Installed $version; restarting"); return null }
                "error" -> return "root update service: ${st.detail}"
                "running" -> Unit
                else -> if (now() - started > START_TIMEOUT_MS) return "the root update service did not start (${NsPanelAgent.UPDATE_SERVICE})"
            }
            try {
                sleep(1_000)
            } catch (_: InterruptedException) {
                // not an install that succeeded: say so, and keep the interrupt for whoever stopped this thread
                Thread.currentThread().interrupt()
                return "interrupted while the root update service was installing $version"
            }
        }
        return null
    }

    private companion object {
        const val START_TIMEOUT_MS = 30_000L
    }
}

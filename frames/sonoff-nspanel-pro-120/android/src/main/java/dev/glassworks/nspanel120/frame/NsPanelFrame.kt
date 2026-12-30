package dev.glassworks.nspanel120.frame

import android.content.Context
import android.content.Intent
import android.provider.Settings
import dev.glassworks.frame.AgentCapability
import dev.glassworks.frame.BootRest
import dev.glassworks.frame.Capability
import dev.glassworks.frame.DeviceFrame
import dev.glassworks.frame.Frame
import dev.glassworks.frame.FrameRelease
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.frame.Hardware
import dev.glassworks.frame.NamedBy
import dev.glassworks.frame.Orientation
import dev.glassworks.nspanel_pro_120.R
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.SettingsSection
import dev.glassworks.radio.RadioMode
import dev.glassworks.screen.AmbientLight
import dev.glassworks.screen.ProximityPresence
import dev.glassworks.update.AppVersion
import dev.glassworks.update.SilentUpdates
import java.util.concurrent.ScheduledExecutorService

class NsPanelFrame(
    override val bootScaleFloor: Float,
    override val agent: NsPanelAgent = NsPanelAgent(),
    private val prop: (String) -> String = DeviceFrame::systemProperty,
) : Frame {
    override val board = ID
    override val namedBy = NamedBy.FRAME
    override val displayName = "SONOFF NSPanel Pro 120"
    override val hardware = Hardware("SONOFF", "NSPanel Pro 120", "Rockchip RK3326-S")
    /** One until a second is measured on this chip (docs/research/two-wake-words.md). */
    override val maxWakeWords = 1
    // frame.json's `provides`: on-board EFR32MG21 radio, microphones, speaker, BLE.
    override val provides = setOf(Capability.MICROPHONE, Capability.SPEAKER, Capability.BLUETOOTH_LE, Capability.SILABS_RADIO)
    override val orientation = Orientation.PORTRAIT_FIXED
    // Cover the whole screen while the live wordmark settles, including pixels outside the trimmed PNG.
    override val bootRest = BootRest(R.drawable.launch_backdrop, 0, 0, "On $displayName")
    override val mayHaveBattery = false
    override val mayAutoRotate = false
    // STK3A5x on the 120P reports an inverted binary presence flag: 0.0 (far / resting) and 1.0 (near / detected),
    // while Rockchip's HAL declares maximumRange > 1.0 cm (verified on 2026-12-14 panel diagnostics).
    override val presence = ProximityPresence("Glassworks.Screen", nearBelowCm = 0.5f, inverted = true)
    override val light = AmbientLight("Glassworks.Screen")
    override val cpuThermalZone = "soc-thermal"

    /**
     * The frame's version, which the loader in its boot image sets at boot. A panel installed before
     * [MIN_OTA_FRAME_VERSION] (0.1.0, no `glassworks_verify` or `glassworks_bundle.keys`) or without a loader stamp
     * needs one Kiln install first; from [MIN_OTA_FRAME_VERSION] on, frame updates install over the air.
     */
    override val frameRelease: FrameRelease by lazy {
        val stamp = FrameRelease.stamp(board, prop)
        val canOta = stamp?.let(AppVersion::parse)?.let { it >= MIN_OTA_FRAME_VERSION } == true
        FrameRelease(board, stamp, install = if (canOta) null else NEEDS_KILN)
    }

    // Frame-specific panes: RadioPane is built from RadioDefinition in NsPanelParts (so its settings/setup share it).
    override fun panes(ctx: PaneContext, device: ScheduledExecutorService) = emptyList<Pane>()

    override fun systemSettingsIntents() = listOf(Intent(Settings.ACTION_SETTINGS))

    override fun deviceSection(context: Context, running: (String) -> Pane?) =
        SettingsSection(GenericAndroid.DEVICE, displayName, GenericAndroid.deviceItems(context, this) {
            if (agent.offers(AgentCapability.APP_UPDATES)) SilentUpdates.Root.PRESENT else SilentUpdates.Root.MISSING
        })

    companion object {
        const val ID = "sonoff-nspanel-pro-120"

        /** How a panel without the bundle verifier and keyring in its boot image gets a frame update. */
        const val NEEDS_KILN = "To install it: update the panel once with Kiln, at ${FrameRelease.KILN}. Later frame updates install over the air"

        /** First NSPanel boot image carrying `glassworks_verify` and `glassworks_bundle.keys` (glassworks_frame.sh). */
        val MIN_OTA_FRAME_VERSION = AppVersion(0, 2, 0)

        /** Radio modes offered on the NSPanel Pro 120 (one protocol at a time). */
        fun radioModes(contract: Int?): Set<RadioMode> =
            if ((contract ?: 0) >= 3) RadioMode.entries.toSet() else setOf(RadioMode.OFF, RadioMode.ZIGBEE_TCP)

        // Both the square 86 and portrait 120 use the same Rockchip board name.
        private val product = Regex("""NSPanel120P_[0-9]+\.[0-9]+\.[0-9]+""")
        fun matches(device: String, productVersion: String) =
            device == "px30_evb" && product.matches(productVersion)
    }
}

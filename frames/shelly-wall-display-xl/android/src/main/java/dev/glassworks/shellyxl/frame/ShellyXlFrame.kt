package dev.glassworks.shellyxl.frame

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.provider.Settings
import dev.glassworks.PaneFiles
import dev.glassworks.frame.Capability.BLUETOOTH_LE
import dev.glassworks.frame.Capability.MICROPHONE
import dev.glassworks.frame.Capability.RELAY
import dev.glassworks.frame.Capability.SPEAKER
import dev.glassworks.frame.DeviceFrame
import dev.glassworks.frame.Frame
import dev.glassworks.frame.FrameRelease
import dev.glassworks.frame.Hardware
import dev.glassworks.frame.NamedBy
import dev.glassworks.frame.Orientation
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.screen.AmbientLight
import dev.glassworks.shellyxl.relay.RelayDefinition
import java.util.concurrent.ScheduledExecutorService

/**
 * The Shelly Wall Display XL (frames/shelly-wall-display-xl): a 10.1-inch RK3566 panel with a latching mains relay, a
 * wall switch input, four bezel buttons, radar presence and a light sensor. The hardware facts and how sure each is
 * are in research/hardware-interfaces.md.
 *
 * [context] is the application's: the relay pane's settings file is opened from it once per process.
 */
class ShellyXlFrame(
    private val context: Context,
    override val agent: ShellyXlAgent = ShellyXlAgent(),
    private val prop: (String) -> String = DeviceFrame::systemProperty,
) : Frame {
    override val board = ID

    override val namedBy = NamedBy.FRAME

    override val displayName = DISPLAY_NAME

    override val hardware = Hardware("Shelly", "Wall Display XL", "Rockchip RK3566")

    /** frame.json's `provides` (ShellyXlFrameTest checks it). */
    override val provides = setOf(MICROPHONE, SPEAKER, BLUETOOTH_LE, RELAY)

    /** The radar on `gpio_keys` ([RadarPresence]). */
    override val presence = RadarPresence()

    /** The STK3A5x, through Android's standard light sensor (it shows in the sensor service; Shelly's launcher reads it there). */
    override val light = AmbientLight("Glassworks.Screen")

    /** RK3566 SoC thermal zone (`/sys/class/thermal/thermal_zone0/type` = `soc-thermal`, verified live). */
    override val cpuThermalZone = "soc-thermal"

    /** The Wall Display XL runs on mains and has no battery. */
    override val mayHaveBattery = false

    /** Fixed wall panel; its mxc6655xa accelerometer is disabled in DT while the AOSP HAL lists a stub. */
    override val mayAutoRotate = false

    /** A wall panel, held landscape. */
    override val orientation = Orientation.LANDSCAPE

    /**
     * The Shelly XL frame's version, which the loader in its boot image sets at boot. A panel without the loader
     * stamp needs one Kiln boot patch; once stamped with the hybrid verifier and keyring, frame updates come over
     * the air in signed bundles.
     */
    override val frameRelease: FrameRelease by lazy {
        val stamp = FrameRelease.stamp(board, prop)
        FrameRelease(board, stamp, install = if (stamp != null) null else NEEDS_KILN)
    }

    private val relay: RelayDefinition by lazy { RelayDefinition(relayFile(context)) }

    /** The relay pane's on/off and page. One instance per process, shared with [panes]. */
    override fun paneDefinitions(context: Context): List<PaneDefinition> = listOf(relay)

    /** The relay pane and the always-on CHT8305 climate sensors on this run of the device. */
    override fun panes(ctx: PaneContext, device: ScheduledExecutorService): List<Pane> =
        listOf(relay.pane(ctx, device), ClimateSensorsPane(ctx, device))

    override fun systemSettingsIntents() = listOf(Intent(Settings.ACTION_SETTINGS))

    companion object {
        /** frame.json's `id`, and the frame id the root side's loader sets (`ro.glassworks.frame.id`). */
        const val ID = "shelly-wall-display-xl"

        /** frame.json's `name`. */
        const val DISPLAY_NAME = "Shelly Wall Display XL"

        /** How a panel without the frame loader stamp gets a frame update. */
        const val NEEDS_KILN = "To install it: update the panel once with Kiln, at ${FrameRelease.KILN}. Later frame updates install over the air"

        /**
         * `Build.DEVICE` on the XL, codename Blake: its fingerprint is `Shelly/Blake/Blake:11/...` (read live,
         * 2026-11-30, research/hardware-interfaces.md). The frame's only check.
         */
        const val DEVICE = "Blake"

        /** The relay pane's settings: a file of its own ([PaneFiles.openFile]), since no panel has ever kept them anywhere else. */
        fun relayFile(context: Context): SharedPreferences = PaneFiles.openFile(context, "relay")

        /** The XL's frame on the XL ([device] is `Build.DEVICE`), else [generic]. */
        fun orElse(device: String, context: Context, generic: () -> Frame): Frame =
            if (device == DEVICE) ShellyXlFrame(context.applicationContext ?: context) else generic()
    }
}

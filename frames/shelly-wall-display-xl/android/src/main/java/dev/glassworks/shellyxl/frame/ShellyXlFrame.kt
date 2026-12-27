package dev.glassworks.shellyxl.frame

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.provider.Settings
import dev.glassworks.PaneFiles
import dev.glassworks.frame.AgentCapability
import dev.glassworks.frame.Capability.BLUETOOTH_LE
import dev.glassworks.frame.Capability.MICROPHONE
import dev.glassworks.frame.Capability.RELAY
import dev.glassworks.frame.Capability.SPEAKER
import dev.glassworks.frame.DeviceFrame
import dev.glassworks.frame.Frame
import dev.glassworks.frame.FrameRelease
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.frame.Hardware
import dev.glassworks.frame.NamedBy
import dev.glassworks.frame.Orientation
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.pane.SettingsSection
import dev.glassworks.screen.AmbientLight
import dev.glassworks.screen.LightSource
import dev.glassworks.shellyxl.relay.RelayDefinition
import dev.glassworks.update.AppVersion
import dev.glassworks.update.SilentUpdates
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

    override val screenButton = ScreenButton()

    /**
     * The STK3A5x, through Android's standard light sensor, with a one-shot fallback read of
     * `lightsensor-level` (`ABS_MISC`, verified 1:1 lux on XL) if Android stays silent at startup (#4703).
     */
    override val light: LightSource = Stk3a5xLight(AmbientLight("Glassworks.Screen"), logTag = "Glassworks.Screen")

    /** RK3566 SoC thermal zone (`/sys/class/thermal/thermal_zone0/type` = `soc-thermal`, verified live). */
    override val cpuThermalZone = "soc-thermal"

    /** The Wall Display XL runs on mains and has no battery. */
    override val mayHaveBattery = false

    /** Fixed wall panel; its mxc6655xa accelerometer is disabled in DT while the AOSP HAL lists a stub. */
    override val mayAutoRotate = false

    /** A wall panel, held landscape. */
    override val orientation = Orientation.LANDSCAPE

    /**
     * The Shelly XL frame's version, which the loader in its boot image sets at boot. Panels installed before
     * [MIN_OTA_FRAME_VERSION] (0.1.0 boot images, which lacked `glassworks_verify` and `glassworks_bundle.keys`) or
     * without a loader stamp need one Kiln boot patch first; once on [MIN_OTA_FRAME_VERSION] or newer, frame updates
     * install over the air in hybrid-signed bundles.
     */
    override val frameRelease: FrameRelease by lazy {
        val stamp = FrameRelease.stamp(board, prop)
        val canOta = stamp?.let(AppVersion::parse)?.let { it >= MIN_OTA_FRAME_VERSION } == true
        FrameRelease(board, stamp, install = if (canOta) null else NEEDS_KILN)
    }

    private val relay: RelayDefinition by lazy { RelayDefinition(relayFile(context)) }

    /** The relay pane's on/off and page. One instance per process, shared with [panes]. */
    override fun paneDefinitions(context: Context): List<PaneDefinition> = listOf(relay)

    /** The relay pane and the always-on CHT8305 climate sensors on this run of the device. */
    override fun panes(ctx: PaneContext, device: ScheduledExecutorService): List<Pane> =
        listOf(relay.pane(ctx, device), ClimateSensorsPane(ctx, device))

    /** Home Assistant lists a discovered panel by its Android host name, so an XL without one gets its node name. */
    override fun onNodeName(name: String) = agent.nameHost(name)

    override fun systemSettingsIntents() = listOf(Intent(Settings.ACTION_SETTINGS))

    /**
     * The Device page: every frame's standard rows ([GenericAndroid.deviceItems]), so the XL has the update channel,
     * silent updates and the Frame version and Frame update rows like the other frames. Silent updates go through the
     * boot image's root update service when its agent offers [AgentCapability.APP_UPDATES], as the update check reads it.
     */
    override fun deviceSection(context: Context, running: (String) -> Pane?): SettingsSection =
        SettingsSection(GenericAndroid.DEVICE, DISPLAY_NAME, GenericAndroid.deviceItems(context, this) {
            if (agent.offers(AgentCapability.APP_UPDATES)) SilentUpdates.Root.PRESENT else SilentUpdates.Root.MISSING
        })

    companion object {
        /** frame.json's `id`, and the frame id the root side's loader sets (`ro.glassworks.frame.id`). */
        const val ID = "shelly-wall-display-xl"

        /** frame.json's `name`. */
        const val DISPLAY_NAME = "Shelly Wall Display XL"

        /** How a panel without the hybrid verifier and keyring in its boot image gets a frame update. */
        const val NEEDS_KILN = "To install it: update the panel once with Kiln, at ${FrameRelease.KILN}. Later frame updates install over the air"

        /** First XL boot image version carrying `glassworks_verify` and `glassworks_bundle.keys` (#1432). */
        val MIN_OTA_FRAME_VERSION = AppVersion(0, 2, 0)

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

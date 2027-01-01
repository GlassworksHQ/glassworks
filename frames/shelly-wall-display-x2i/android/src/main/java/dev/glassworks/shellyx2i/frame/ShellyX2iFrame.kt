/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shellyx2i.frame

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.provider.Settings
import dev.glassworks.PaneFiles
import dev.glassworks.frame.AgentCapability
import dev.glassworks.frame.BootRest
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
import dev.glassworks.screen.ProximityPresence
import dev.glassworks.shelly_x2i.R
import dev.glassworks.shellyxl.relay.BaseReport
import dev.glassworks.shellyxl.relay.RelayDefinition
import dev.glassworks.shellyxl.relay.SysfsRelayDriver
import dev.glassworks.update.AppVersion
import dev.glassworks.update.SilentUpdates
import java.io.File
import java.util.concurrent.ScheduledExecutorService

/**
 * The Shelly Wall Display X2i (codename Jenna, frames/shelly-wall-display-x2i): a 6.95-inch 1440×720 RK3326-S wide
 * wall panel with 2 GB RAM, a gs_msa311 accelerometer (landscape/portrait auto-rotate), an interchangeable 1- or
 * 2-relay power base, wired wall switch input, STK3A5x light & inverted proximity sensors, and AIC8800 Wi-Fi 6 / BLE 5.0
 * on Android 11.
 */
class ShellyX2iFrame(
    private val context: Context,
    override val bootScaleFloor: Float = 1f,
    override val agent: ShellyX2iAgent = ShellyX2iAgent(),
    private val prop: (String) -> String = DeviceFrame::systemProperty,
) : Frame {
    override val board = ID

    override val namedBy = NamedBy.FRAME

    override val displayName = DISPLAY_NAME

    override val hardware = Hardware("Shelly", "Wall Display X2i", "Rockchip RK3326-S")

    /** One until a second is measured on this chip (docs/research/two-wake-words.md). */
    override val maxWakeWords = 1

    override val provides = setOf(MICROPHONE, SPEAKER, BLUETOOTH_LE, RELAY)

    /** STK3A5x proximity on Jenna reports inverted polarity (Stargate Constants.INVERT_PROXIMITY_VALUE = true). */
    override val presence = ProximityPresence("Glassworks.Screen", nearBelowCm = 0.5f, inverted = true)

    override val light = AmbientLight("Glassworks.Screen")

    override val cpuThermalZone = "soc-thermal"

    override val mayHaveBattery = false

    /** Real gs_msa311 accelerometer populated at 1-0062 (Stargate Constants.HAS_ACCELEROMETER = true). */
    override val mayAutoRotate = true

    override val orientation = Orientation.ANY

    // Cover the whole 1440x720 screen while the live wordmark settles, matching part2/frame_0000.png.
    override val bootRest = BootRest(R.drawable.launch_backdrop, 0, 0, "On $displayName")

    override val frameRelease: FrameRelease by lazy {
        val stamp = FrameRelease.stamp(board, prop)
        val canOta = stamp?.let(AppVersion::parse)?.let { it >= MIN_OTA_FRAME_VERSION } == true
        FrameRelease(board, stamp, install = if (canOta) null else NEEDS_KILN)
    }

    private val relay: RelayDefinition by lazy {
        RelayDefinition(
            relayFile(context),
            relay = SysfsRelayDriver(
                File(SysfsRelayDriver.PATH),
                onValue = SysfsRelayDriver.ACTIVE_HIGH_ON,
                offValue = SysfsRelayDriver.ACTIVE_HIGH_OFF,
            ),
            relay2 = SysfsRelayDriver(
                File(SysfsRelayDriver.PATH_2),
                onValue = SysfsRelayDriver.ACTIVE_HIGH_ON,
                offValue = SysfsRelayDriver.ACTIVE_HIGH_OFF,
            ),
            hasButtons = false,
            baseReport = BaseReport(prop)::read,
        )
    }

    override fun paneDefinitions(context: Context): List<PaneDefinition> = listOf(relay)

    override fun panes(ctx: PaneContext, device: ScheduledExecutorService): List<Pane> =
        listOf(relay.pane(ctx, device))

    /** Home Assistant lists a discovered panel by its Android host name, so an X2i without one gets its node name. */
    override fun onNodeName(name: String) = agent.nameHost(name)

    override fun systemSettingsIntents() = listOf(Intent(Settings.ACTION_SETTINGS))

    override fun deviceSection(context: Context, running: (String) -> Pane?): SettingsSection =
        SettingsSection(GenericAndroid.DEVICE, DISPLAY_NAME, GenericAndroid.deviceItems(context, this) {
            if (agent.offers(AgentCapability.APP_UPDATES)) SilentUpdates.Root.PRESENT else SilentUpdates.Root.MISSING
        })

    companion object {
        const val ID = "shelly-wall-display-x2i"
        const val DISPLAY_NAME = "Shelly Wall Display X2i"
        const val NEEDS_KILN = "To install it: update the panel once with Kiln, at ${FrameRelease.KILN}. Later frame updates install over the air"
        val MIN_OTA_FRAME_VERSION = AppVersion(0, 1, 0)

        /** `Build.DEVICE` on the X2i, codename Jenna (verified live 2026-12-25). */
        const val DEVICE = "Jenna"

        fun relayFile(context: Context): SharedPreferences = PaneFiles.openFile(context, "relay")

        fun orElse(device: String, context: Context, bootScaleFloor: Float = 1f, generic: () -> Frame): Frame =
            if (device == DEVICE) ShellyX2iFrame(context.applicationContext ?: context, bootScaleFloor = bootScaleFloor) else generic()
    }
}

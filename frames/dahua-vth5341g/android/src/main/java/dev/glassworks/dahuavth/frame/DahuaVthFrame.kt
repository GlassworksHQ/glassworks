/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.dahuavth.frame

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.provider.Settings
import dev.glassworks.PaneFiles
import dev.glassworks.dahua_vth5341g.R
import dev.glassworks.dahuavth.io.DahuaVthIoDefinition
import dev.glassworks.frame.AgentCapability
import dev.glassworks.frame.BootRest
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
import dev.glassworks.update.AppVersion
import dev.glassworks.update.SilentUpdates
import java.util.concurrent.ScheduledExecutorService

/**
 * The Dahua VTH5341G-W (frames/dahua-vth5341g): a 10-inch 1024×600 Rockchip PX30 PoE + Wi-Fi wall-mounted intercom
 * panel with 2 GB RAM, 8 GB eMMC, RK809 speaker/microphone, 2 wired digital outputs (GPIO 13 & 17), 8 wired alarm
 * inputs (GPIOs 99–111), and a SARADC CH1 tamper switch on 64-bit Android 8.1.
 */
class DahuaVthFrame(
    private val context: Context,
    override val bootScaleFloor: Float = 1f,
    override val agent: DahuaVthAgent = DahuaVthAgent(),
    private val prop: (String) -> String = DeviceFrame::systemProperty,
) : Frame {
    override val board = ID

    override val namedBy = NamedBy.FRAME

    override val displayName = DISPLAY_NAME

    override val hardware = Hardware("Dahua", "VTH5341G-W", "Rockchip PX30")

    /** One until a second is measured on this chip (docs/research/two-wake-words.md). */
    override val maxWakeWords = 1

    override val provides = setOf(MICROPHONE, SPEAKER, RELAY)

    override val presence = null

    override val light = null

    override val cpuThermalZone = "soc-thermal"

    override val mayHaveBattery = false

    override val mayAutoRotate = false

    override val orientation = Orientation.LANDSCAPE

    // Cover the whole 1024×600 screen while the live wordmark settles, matching part2/frame_0000.png.
    override val bootRest = BootRest(R.drawable.launch_backdrop, 0, 0, "On $displayName")

    override val frameRelease: FrameRelease by lazy {
        val stamp = FrameRelease.stamp(board, prop)
        val canOta = stamp?.let(AppVersion::parse)?.let { it >= MIN_OTA_FRAME_VERSION } == true
        FrameRelease(board, stamp, install = if (canOta) null else NEEDS_KILN)
    }

    private val io: DahuaVthIoDefinition by lazy {
        DahuaVthIoDefinition(relayFile(context))
    }

    override fun paneDefinitions(context: Context): List<PaneDefinition> = listOf(io)

    override fun panes(ctx: PaneContext, device: ScheduledExecutorService): List<Pane> =
        listOf(io.pane(ctx, device))

    override fun systemSettingsIntents() = listOf(Intent(Settings.ACTION_SETTINGS))

    override fun deviceSection(context: Context, running: (String) -> Pane?): SettingsSection =
        SettingsSection(GenericAndroid.DEVICE, DISPLAY_NAME, GenericAndroid.deviceItems(context, this) {
            if (agent.offers(AgentCapability.APP_UPDATES)) SilentUpdates.Root.PRESENT else SilentUpdates.Root.MISSING
        })

    companion object {
        const val ID = "dahua-vth5341g"
        const val DISPLAY_NAME = "Dahua VTH5341G-W"
        const val NEEDS_KILN = "To install it: update the panel once with Kiln, at ${FrameRelease.KILN}. Later frame updates install over the air"
        val MIN_OTA_FRAME_VERSION = AppVersion(0, 1, 0)

        /** Identity system property reported by stock firmware on the DHI-VTH5341G-W (verified live 2026-12-26). */
        const val HWID_PROP = "ro.lamy.hwid"
        const val HWID = "DHI-VTH5341G-W"

        fun relayFile(context: Context): SharedPreferences = PaneFiles.openFile(context, "relay")

        fun matches(prop: (String) -> String): Boolean =
            prop(HWID_PROP).trim() == HWID || prop(FrameRelease.ID_PROP).trim() == ID

        fun orElse(prop: (String) -> String, context: Context, bootScaleFloor: Float = 1f, generic: () -> Frame): Frame =
            if (matches(prop)) DahuaVthFrame(context.applicationContext ?: context, bootScaleFloor = bootScaleFloor, prop = prop) else generic()
    }
}

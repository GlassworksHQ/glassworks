/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.nspanelgen2.frame

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.provider.Settings
import dev.glassworks.PaneFiles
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
import dev.glassworks.nspanel_pro_gen2.R
import dev.glassworks.nspanelgen2.relay.NsPanelGen2RelayDefinition
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.pane.SettingsSection
import dev.glassworks.radio.RadioMode
import dev.glassworks.screen.AmbientLight
import dev.glassworks.screen.ProximityPresence
import dev.glassworks.update.AppVersion
import dev.glassworks.update.SilentUpdates
import java.util.concurrent.ScheduledExecutorService

/**
 * The SONOFF NSPanel Pro (Gen 2) (frames/sonoff-nspanel-pro-gen2): a 4-inch 480×480 Rockchip PX30-S square wall panel
 * with 2 GB RAM, 32 GB eMMC, two built-in mains relays (`/sys/class/st_relay/relay1` and `relay2`), an on-board
 * Silicon Labs EFR32MG24 Zigbee/Thread radio on `/dev/ttyS5`, STK3A5x proximity & ambient light sensors, RK809
 * speaker/microphone, and AIC8800 Wi-Fi 6 / BLE 5.0 on Android 11 (`ns_relay_4.7.0`).
 */
class NsPanelGen2Frame(
    private val context: Context,
    override val bootScaleFloor: Float = 1.1f,
    override val agent: NsPanelGen2Agent = NsPanelGen2Agent(),
    private val prop: (String) -> String = DeviceFrame::systemProperty,
) : Frame {
    override val board = ID
    override val namedBy = NamedBy.FRAME
    override val displayName = DISPLAY_NAME
    override val hardware = Hardware("SONOFF", "NSPanel Pro (Gen 2)", "Rockchip PX30-S")
    /** One until a second is measured on this chip (docs/research/two-wake-words.md). */
    override val maxWakeWords = 1
    // frame.json's `provides`: microphone, speaker, BLE, on-board EFR32MG24 radio, and two built-in mains relays.
    override val provides = setOf(
        Capability.MICROPHONE,
        Capability.SPEAKER,
        Capability.BLUETOOTH_LE,
        Capability.SILABS_RADIO,
        Capability.RELAY,
    )
    override val orientation = Orientation.PORTRAIT_FIXED
    // Cover the whole 480×480 screen while the live wordmark settles, matching part2/frame_0000.png.
    override val bootRest = BootRest(R.drawable.launch_backdrop, 0, 0, "On $displayName")
    override val mayHaveBattery = false
    override val mayAutoRotate = false
    // STK3A5x on Rockchip PX30 panels reports an inverted binary presence flag (0 = far, 1 = near).
    override val presence = ProximityPresence("Glassworks.Screen", nearBelowCm = 0.5f, inverted = true)
    override val light = AmbientLight("Glassworks.Screen")
    override val cpuThermalZone = "soc-thermal"

    override val frameRelease: FrameRelease by lazy {
        val stamp = FrameRelease.stamp(board, prop)
        val canOta = stamp?.let(AppVersion::parse)?.let { it >= MIN_OTA_FRAME_VERSION } == true
        FrameRelease(board, stamp, install = if (canOta) null else NEEDS_KILN)
    }

    private val relay: NsPanelGen2RelayDefinition by lazy {
        NsPanelGen2RelayDefinition(relayFile(context))
    }

    override fun paneDefinitions(context: Context): List<PaneDefinition> = listOf(relay)

    override fun panes(ctx: PaneContext, device: ScheduledExecutorService): List<Pane> =
        listOf(relay.pane(ctx, device))

    override fun systemSettingsIntents() = listOf(Intent(Settings.ACTION_SETTINGS))

    override fun deviceSection(context: Context, running: (String) -> Pane?) =
        SettingsSection(GenericAndroid.DEVICE, displayName, GenericAndroid.deviceItems(context, this) {
            if (agent.offers(AgentCapability.APP_UPDATES)) SilentUpdates.Root.PRESENT else SilentUpdates.Root.MISSING
        })

    companion object {
        const val ID = "sonoff-nspanel-pro-gen2"
        const val DISPLAY_NAME = "SONOFF NSPanel Pro (Gen 2)"
        const val NEEDS_KILN = "To install it: update the panel once with Kiln, at ${FrameRelease.KILN}. Later frame updates install over the air"
        val MIN_OTA_FRAME_VERSION = AppVersion(0, 1, 0)

        /** `Build.DEVICE` on the NSPanel Pro (Gen 2) running stock Android 11 (verified on hardware 2026-12-21). */
        const val DEVICE = "PX30_Android11"
        const val PRODUCT_PREFIX = "ns_relay_"

        /** Radio modes offered on the NSPanel Pro (Gen 2) (one protocol at a time). */
        fun radioModes(contract: Int?): Set<RadioMode> =
            if ((contract ?: 0) >= 3) RadioMode.entries.toSet() else setOf(RadioMode.OFF, RadioMode.ZIGBEE_TCP)

        fun relayFile(context: Context): SharedPreferences = PaneFiles.openFile(context, "relay")

        fun matches(device: String, productVersion: String): Boolean =
            device == DEVICE && productVersion.startsWith(PRODUCT_PREFIX)
    }
}

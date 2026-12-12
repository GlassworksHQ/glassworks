package dev.glassworks.nspanel120.frame

import android.content.Context
import android.content.Intent
import android.provider.Settings
import dev.glassworks.frame.Capability
import dev.glassworks.frame.Frame
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.frame.Hardware
import dev.glassworks.frame.NamedBy
import dev.glassworks.frame.Orientation
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.SettingsSection
import dev.glassworks.screen.AmbientLight
import dev.glassworks.screen.ProximityPresence
import dev.glassworks.update.SilentUpdates
import java.util.concurrent.ScheduledExecutorService

class NsPanelFrame(override val agent: NsPanelAgent = NsPanelAgent()) : Frame {
    override val board = ID
    override val namedBy = NamedBy.FRAME
    override val displayName = "SONOFF NSPanel Pro 120"
    override val hardware = Hardware("SONOFF", "NSPanel Pro 120", "Rockchip RK3326-S")
    // frame.json's `provides`. The EFR32MG21 is on the board, but no silabs-radio until Glassworks drives it.
    override val provides = setOf(Capability.MICROPHONE, Capability.SPEAKER, Capability.BLUETOOTH_LE)
    override val orientation = Orientation.PORTRAIT_FIXED
    override val mayHaveBattery = false
    override val mayAutoRotate = false
    override val presence = ProximityPresence("Glassworks.Screen")
    override val light = AmbientLight("Glassworks.Screen")
    override val cpuThermalZone = "soc-thermal"

    // Radio hardware is present. Keep the stock owner until the 120's protocol is verified.
    override fun panes(ctx: PaneContext, device: ScheduledExecutorService) = emptyList<Pane>()

    override fun systemSettingsIntents() = listOf(Intent(Settings.ACTION_SETTINGS))

    override fun deviceSection(context: Context, running: (String) -> Pane?) =
        SettingsSection(GenericAndroid.DEVICE, displayName, GenericAndroid.deviceItems(context, this) { SilentUpdates.Root.NONE })

    companion object {
        const val ID = "sonoff-nspanel-pro-120"

        // Both the square 86 and portrait 120 use the same Rockchip board name.
        private val product = Regex("""NSPanel120P_[0-9]+\.[0-9]+\.[0-9]+""")
        fun matches(device: String, productVersion: String) =
            device == "px30_evb" && product.matches(productVersion)
    }
}

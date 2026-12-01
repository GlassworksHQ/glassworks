package dev.glassworks.shellyxl.relay

import android.content.SharedPreferences
import dev.glassworks.frame.Capability
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.pane.PaneSwitch
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import java.util.concurrent.ScheduledExecutorService

/**
 * The relay pane ([RelayPane]) for the whole process: its on/off and its page. On by default: starting the pane only
 * reads the latching relay and listens to the wall switch and buttons; it never switches the load on its own.
 */
class RelayDefinition(file: SharedPreferences) : PaneDefinition {
    override val id = "relay"
    override val requires = setOf(Capability.RELAY)

    override val switch = PaneSwitch(
        file, KEY_ENABLED, default = true, title = TITLE, detail = "Mains relay, wall switch and buttons",
        objectId = "relay_pane", entityName = "Relay pane", icon = "mdi:electric-switch", inSetup = true,
        offNote = OFF_NOTE,
    )

    /** The pane on this panel's hardware: the relay node and the two input devices, found by name. */
    fun pane(ctx: PaneContext, device: ScheduledExecutorService): RelayPane = RelayPane(
        ctx, SysfsRelayDriver(),
        wallSwitch = LinuxInputReader("wall-switch", { InputDevices.find(RelayKeys.SWITCH_DEVICE) ?: RelayKeys.SWITCH_NODE }),
        buttons = LinuxInputReader("buttons", { InputDevices.find(RelayKeys.BUTTONS_DEVICE) ?: RelayKeys.BUTTONS_NODE }),
        poll = device,
    )

    /** What the relay, the wall switch and the last button press are now. */
    override fun settings(running: Pane?): List<SettingsSection> {
        val p = running as? RelayPane ?: return emptyList()
        return listOf(
            SettingsSection(
                id, TITLE, listOf(
                    SettingsItem.Info({ "Relay" }, { onOff(p.relayOn, "On", "Off", "Unknown: the relay can't be read") }),
                    SettingsItem.Info({ "Wall switch" }, { onOff(p.switchClosed, "Closed", "Open", "Not changed since the pane started") }),
                    SettingsItem.Info({ "Buttons" }, { p.lastPress ?: "Home Assistant gets each press as an event" }),
                ),
                covers = RelayPane.OBJECT_IDS.toSet(),
            ),
        )
    }

    companion object {
        /** The pane's on/off in its settings file, and the adb extra (`--ez relay_enabled true`). Never rename it. */
        const val KEY_ENABLED = "relay_enabled"
        const val TITLE = "Relay"
        const val OFF_NOTE = "The relay pane is off. The relay stays as it is, and the relay, wall switch and buttons " +
            "are unavailable in Home Assistant until you turn it on."

        private fun onOff(v: Boolean?, on: String, off: String, unknown: String) = when (v) {
            true -> on
            false -> off
            null -> unknown
        }
    }
}

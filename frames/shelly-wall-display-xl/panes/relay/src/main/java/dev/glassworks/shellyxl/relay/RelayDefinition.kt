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
 * The relay pane ([RelayPane]) for the whole process: its on/off, local linking settings, and its page.
 * On by default: starting the pane only reads the latching relay and LEDs and listens to the wall switch and buttons;
 * it never switches the load on its own.
 */
class RelayDefinition(file: SharedPreferences) : PaneDefinition {
    override val id = "relay"
    override val requires = setOf(Capability.RELAY)

    val prefs = RelayPrefs(file)

    override val switch = PaneSwitch(
        file, KEY_ENABLED, default = true, title = TITLE, detail = "Mains relay, wall switch, buttons and LEDs",
        objectId = "relay_pane", entityName = "Relay pane", icon = "mdi:electric-switch", inSetup = true,
        offNote = OFF_NOTE,
    )

    /** The pane on this panel's hardware: the relay node, the four bezel LEDs, and the two input devices. */
    fun pane(ctx: PaneContext, device: ScheduledExecutorService): RelayPane = RelayPane(
        ctx, SysfsRelayDriver(),
        wallSwitch = LinuxInputReader("wall-switch", { InputDevices.find(RelayKeys.SWITCH_DEVICE) ?: RelayKeys.SWITCH_NODE }),
        buttons = LinuxInputReader("buttons", { InputDevices.find(RelayKeys.BUTTONS_DEVICE) ?: RelayKeys.BUTTONS_NODE }),
        poll = device,
        leds = SysfsLedDriver.defaults(),
        config = prefs,
    )

    /** Live status plus local linking settings for the wall switch and each bezel button. */
    override fun settings(running: Pane?): List<SettingsSection> {
        val p = running as? RelayPane ?: return emptyList()
        val buttonChoices = (1..RelayKeys.BUTTONS.size).map { n ->
            SettingsItem.Choice(
                title = "Button $n",
                value = { prefs.buttonMode(n).id },
                options = { ButtonMode.OPTIONS },
                line = { id ->
                    val m = ButtonMode.fromId(id)
                    "${m.label} · ${m.summary}"
                },
                save = { id, done ->
                    p.setButtonMode(n, ButtonMode.fromId(id))
                    done(null)
                },
            )
        }
        return listOf(
            SettingsSection(
                id, TITLE, listOf(
                    SettingsItem.Info({ "Relay" }, { onOff(p.relayOn, "On", "Off", "Unknown: the relay can't be read") }),
                    SettingsItem.Info({ "Wall switch" }, { onOff(p.switchClosed, "Closed", "Open", "Not changed since the pane started") }),
                    SettingsItem.Info({ "Buttons" }, { p.lastPress ?: "Home Assistant gets each press as an event" }),
                    SettingsItem.Switch(
                        title = "Link wall switch to relay",
                        detail = "Flipping the wired wall switch toggles the relay locally, even without Home Assistant",
                        value = { prefs.switchLinked },
                        save = { on, done ->
                            prefs.switchLinked = on
                            p.onConfigChanged()
                            done(null)
                        },
                    ),
                    SettingsItem.Group("Bezel buttons", buttonChoices),
                ),
                covers = RelayPane.OBJECT_IDS.toSet(),
            ),
        )
    }

    companion object {
        /** The pane's on/off in its settings file, and the adb extra (`--ez relay_enabled true`). Never rename it. */
        const val KEY_ENABLED = "relay_enabled"
        const val TITLE = "Relay"
        const val OFF_NOTE = "The relay pane is off. The relay stays as it is, and the relay, wall switch, buttons and " +
            "LEDs are unavailable in Home Assistant until you turn it on."

        private fun onOff(v: Boolean?, on: String, off: String, unknown: String) = when (v) {
            true -> on
            false -> off
            null -> unknown
        }
    }
}

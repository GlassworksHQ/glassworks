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
class RelayDefinition(
    file: SharedPreferences,
    private val relay: RelayDriver = SysfsRelayDriver(),
    private val hasButtons: Boolean = true,
) : PaneDefinition {
    override val id = "relay"
    override val requires = setOf(Capability.RELAY)

    val prefs = RelayPrefs(file)

    override val switch = PaneSwitch(
        file, KEY_ENABLED, default = true, title = TITLE,
        detail = if (hasButtons) "Mains relay, wall switch, buttons and LEDs" else "Mains relay and wired wall switch",
        objectId = "relay_pane", entityName = "Relay pane", icon = "mdi:electric-switch", inSetup = true,
        offNote = if (hasButtons) OFF_NOTE else OFF_NOTE_NO_BUTTONS,
    )

    /** The pane on this panel's hardware: the relay node, optional bezel LEDs, and input devices. */
    fun pane(ctx: PaneContext, device: ScheduledExecutorService): RelayPane = RelayPane(
        ctx, relay,
        wallSwitch = LinuxInputReader("wall-switch", { InputDevices.find(RelayKeys.SWITCH_DEVICE) ?: RelayKeys.SWITCH_NODE }),
        buttons = if (hasButtons) LinuxInputReader("buttons", { InputDevices.find(RelayKeys.BUTTONS_DEVICE) ?: RelayKeys.BUTTONS_NODE }) else null,
        poll = device,
        leds = if (hasButtons) SysfsLedDriver.defaults() else emptyList(),
        config = prefs,
        buttonCount = if (hasButtons) RelayKeys.BUTTONS.size else 0,
    )

    /** Live status plus local linking settings for the wall switch and optional bezel buttons. */
    override fun settings(running: Pane?): List<SettingsSection> {
        val p = running as? RelayPane ?: return emptyList()
        val items = mutableListOf<SettingsItem>(
            SettingsItem.Info({ "Relay" }, { onOff(p.relayOn, "On", "Off", "Unknown: the relay can't be read") }),
            SettingsItem.Info({ "Wall switch" }, { onOff(p.switchClosed, "Closed", "Open", "Not changed since the pane started") }),
        )
        if (hasButtons) {
            items += SettingsItem.Info({ "Buttons" }, { p.lastPress ?: "Home Assistant gets each press as an event" })
        }
        items += SettingsItem.Switch(
            title = "Link wall switch to relay",
            detail = "Flipping the wired wall switch toggles the relay locally, even without Home Assistant",
            value = { prefs.switchLinked },
            save = { on, done ->
                prefs.switchLinked = on
                p.onConfigChanged()
                done(null)
            },
        )
        if (hasButtons) {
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
            items += SettingsItem.Group("Bezel buttons", buttonChoices)
        }
        val covers = if (hasButtons) {
            RelayPane.OBJECT_IDS.toSet()
        } else {
            setOf(RelayPane.RELAY_1, RelayPane.SWITCH_INPUT_1, RelayPane.WALL_SWITCH_LINK)
        }
        return listOf(SettingsSection(id, TITLE, items, covers = covers))
    }

    companion object {
        /** The pane's on/off in its settings file, and the adb extra (`--ez relay_enabled true`). Never rename it. */
        const val KEY_ENABLED = "relay_enabled"
        const val TITLE = "Relay"
        const val OFF_NOTE = "The relay pane is off. The relay stays as it is, and the relay, wall switch, buttons and " +
            "LEDs are unavailable in Home Assistant until you turn it on."
        const val OFF_NOTE_NO_BUTTONS = "The relay pane is off. The relay stays as it is, and the relay and wall switch " +
            "are unavailable in Home Assistant until you turn it on."

        private fun onOff(v: Boolean?, on: String, off: String, unknown: String) = when (v) {
            true -> on
            false -> off
            null -> unknown
        }
    }
}

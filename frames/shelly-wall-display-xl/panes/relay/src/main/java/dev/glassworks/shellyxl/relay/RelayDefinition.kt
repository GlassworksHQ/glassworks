package dev.glassworks.shellyxl.relay

import android.content.SharedPreferences
import dev.glassworks.frame.Capability
import dev.glassworks.i18n.Catalog
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.pane.PaneSwitch
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.pane.keyed
import java.util.concurrent.ScheduledExecutorService

private val T = Catalog("relay")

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
        file, KEY_ENABLED, default = true, title = { TITLE }, detail = { T("relay.detail") },
        objectId = "relay_pane", entityName = "Relay pane", icon = "mdi:electric-switch", inSetup = true,
        offNote = { OFF_NOTE },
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
                title = T("relay.button", "n" to n.toString()),
                value = { prefs.buttonMode(n).id },
                options = { ButtonMode.OPTIONS },
                line = { id ->
                    val m = ButtonMode.fromId(id)
                    T("relay.mode.line", "mode" to m.shown, "summary" to m.shownSummary)
                },
                save = { id, done ->
                    p.setButtonMode(n, ButtonMode.fromId(id))
                    done(null)
                },
            ).keyed("Button $n") // Manage copies it between panels by its English title
        }
        return listOf(
            SettingsSection(
                id, TITLE, listOf(
                    SettingsItem.Info({ T("relay.relay") }, { onOff(p.relayOn, T("relay.on"), T("relay.off"), T("relay.relay.unknown")) }),
                    SettingsItem.Info({ T("relay.wall_switch") }, { onOff(p.switchClosed, T("relay.closed"), T("relay.open"), T("relay.wall_switch.unknown")) }),
                    SettingsItem.Info({ T("relay.buttons") }, { p.lastPress ?: T("relay.buttons.none") }),
                    SettingsItem.Switch(
                        title = T("relay.link"),
                        detail = T("relay.link.detail"),
                        value = { prefs.switchLinked },
                        save = { on, done ->
                            prefs.switchLinked = on
                            p.onConfigChanged()
                            done(null)
                        },
                    ).keyed("Link wall switch to relay"),
                    SettingsItem.Group(T("relay.bezel"), buttonChoices).keyed("Bezel buttons"),
                ),
                covers = RelayPane.OBJECT_IDS.toSet(),
            ),
        )
    }

    companion object {
        /** The pane's on/off in its settings file, and the adb extra (`--ez relay_enabled true`). Never rename it. */
        const val KEY_ENABLED = "relay_enabled"
        val TITLE: String get() = T("relay.title")
        val OFF_NOTE: String get() = T("relay.off_note")

        private fun onOff(v: Boolean?, on: String, off: String, unknown: String) = when (v) {
            true -> on
            false -> off
            null -> unknown
        }
    }
}

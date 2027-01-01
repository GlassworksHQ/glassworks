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
class RelayDefinition(
    file: SharedPreferences,
    private val relay: RelayDriver = SysfsRelayDriver(),
    private val hasButtons: Boolean = true,
    private val relay2: RelayDriver? = null,
    private val baseReport: () -> String? = { "" },
) : PaneDefinition {
    override val id = "relay"
    override val requires = setOf(Capability.RELAY)

    val prefs = RelayPrefs(file)

    override val switch = PaneSwitch(
        file, KEY_ENABLED, default = true, title = { TITLE },
        detail = { if (hasButtons) T("relay.detail") else T("relay.detail.no_buttons") },
        objectId = "relay_pane", entityName = "Relay pane", icon = "mdi:electric-switch", inSetup = true,
        offNote = { if (hasButtons) OFF_NOTE else OFF_NOTE_NO_BUTTONS },
    )

    /** The pane on this panel's hardware: the relay node(s), optional bezel LEDs, and input devices. */
    fun pane(ctx: PaneContext, device: ScheduledExecutorService): RelayPane = RelayPane(
        ctx, relay,
        wallSwitch = LinuxInputReader("wall-switch", { InputDevices.find(RelayKeys.SWITCH_DEVICE) ?: RelayKeys.SWITCH_NODE }),
        buttons = if (hasButtons) LinuxInputReader("buttons", { InputDevices.find(RelayKeys.BUTTONS_DEVICE) ?: RelayKeys.BUTTONS_NODE }) else null,
        poll = device,
        leds = if (hasButtons) SysfsLedDriver.defaults() else emptyList(),
        config = prefs,
        buttonCount = if (hasButtons) RelayKeys.BUTTONS.size else 0,
        relay2 = relay2,
        baseReport = baseReport,
    )

    /** Live status plus local linking settings for the wall switch and optional bezel buttons. */
    override fun settings(running: Pane?): List<SettingsSection> {
        val p = running as? RelayPane ?: return emptyList()
        // A real toggle each: the panel's settings and the Manage page switch the relays without Home Assistant.
        val relays = p.localRelays
        val items = mutableListOf<SettingsItem>()
        if (relay2 != null) items += base(p)
        relays.mapTo(items) { r ->
            r.setting(
                title = if (relay2 == null) T("relay.relay") else T("relay.relay_n", "n" to r.number.toString()),
                detail = if (r.on() == null) T("relay.relay.unknown") else "",
            )
        }
        if (relays.isNotEmpty()) items += p.names.setting(relays)
        items += SettingsItem.Info({ T("relay.wall_switch") }, { onOff(p.switchClosed, T("relay.closed"), T("relay.open"), T("relay.wall_switch.unknown")) })
        if (hasButtons) {
            items += SettingsItem.Info({ T("relay.buttons") }, { p.lastPress ?: T("relay.buttons.none") })
        }
        if (relays.any { it.number == 1 }) items += SettingsItem.Switch(
            title = T("relay.link"),
            detail = T("relay.link.detail"),
            value = { prefs.switchLinked },
            save = { on, done ->
                prefs.switchLinked = on
                p.onConfigChanged()
                done(null)
            },
        ).keyed("Link wall switch to relay")
        if (hasButtons) {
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
            items += SettingsItem.Group(T("relay.bezel"), buttonChoices).keyed("Bezel buttons")
        }
        val covers = p.entities().mapTo(mutableSetOf()) { it.objectId }
        return listOf(SettingsSection(id, TITLE, items, covers = covers))
    }

    companion object {
        /** The pane's on/off in its settings file, and the adb extra (`--ez relay_enabled true`). Never rename it. */
        const val KEY_ENABLED = "relay_enabled"
        val TITLE: String get() = T("relay.title")
        val OFF_NOTE: String get() = T("relay.off_note")
        val OFF_NOTE_NO_BUTTONS: String get() = T("relay.off_note.no_buttons")

        /** The base the panel found, and what follows from it where that isn't plain: both read again on an open page. Nothing to choose. */
        private fun base(p: RelayPane): List<SettingsItem> {
            val row = SettingsItem.Info({ T("relay.base") }, { baseName(p.wallBase) })
            return if (baseNotes(p).isEmpty()) listOf(row) else listOf(row, SettingsItem.Note { baseNotes(p) })
        }

        private fun baseName(base: WallBase?) = when (base) {
            WallBase.ONE -> T("relay.base.one")
            WallBase.TWO -> T("relay.base.two")
            WallBase.DIMMER -> T("relay.base.dimmer")
            WallBase.NONE -> T("relay.base.none")
            null -> T("relay.base.unknown")
        }

        private fun baseNotes(p: RelayPane): String {
            val base = p.wallBase
            return listOfNotNull(
                T("relay.base.dimmer.note").takeIf { base == WallBase.DIMMER },
                T("relay.base.unknown.note").takeIf { base == null },
                T("relay.base.restart").takeIf { base == null || base == WallBase.NONE },
                T("relay.base.held").takeIf { p.holdsControl },
            ).joinToString(" ")
        }

        private fun onOff(v: Boolean?, on: String, off: String, unknown: String) = when (v) {
            true -> on
            false -> off
            null -> unknown
        }
    }
}

package dev.glassworks.s1.base

import dev.glassworks.frame.Capability
import android.content.SharedPreferences
import dev.glassworks.i18n.Catalog
import dev.glassworks.pane.IntentExtra
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.pane.PaneSwitch
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection

private val T = Catalog("wallbase")

/** The wall base ([WallBasePane]) for the whole process: its on/off and adb extras (frames/aqara-s1-plus/research/bases.md). */
class WallBaseDefinition(file: SharedPreferences) : PaneDefinition {
    override val id = "wall-base"
    override val requires = setOf(Capability.S1_WALL_BASE)

    private val prefs = WallBasePrefs(file)

    override val switch = PaneSwitch(
        file, WallBasePrefs.KEY_ENABLED, default = true, title = { T("wallbase.title") }, detail = { T("wallbase.detail") },
        objectId = "wall_base", entityName = "Wall base", icon = "mdi:light-switch", inSetup = true,
        offNote = { T("wallbase.off_note") },
    )

    /**
     * The base the panel has (#212): how it is connected, its readings, and on a switch base its relays
     * and buttons. Without a base: what one adds, and the entities Home Assistant has. The panel draws the
     * relays' cards and the "what a base adds" card itself; their twins give the Manage page the same (#269).
     */
    override fun settings(running: Pane?): List<SettingsSection> {
        val p = running as? WallBasePane ?: return emptyList()
        val layout = p.tracker.current()
        val status = SettingsItem.Status(
            text = { WallBasePage.status(p.tracker.current(), p.backend).first },
            ok = { WallBasePage.status(p.tracker.current(), p.backend).second },
        )
        val items = if (layout == null || !layout.attached) listOfNotNull(
            status,
            SettingsItem.Native("wall-base-none", T("wallbase.none.native"), twin = { WallBasePage.noBase() }) { host -> NoBaseView(host.context) },
        ) else listOfNotNull(
            status,
            SettingsItem.Tiles(4) { p.tracker.current()?.takeIf { it.attached }?.let { l -> WallBasePage.strip(l, p.tracker.firmware(), p.tracker.protection(), p.tracker.power()) }.orEmpty() },
            // A view per base and pane: another base or a new device run makes its own.
            if (layout.kind == BaseKind.SWITCH && layout.channels.isNotEmpty()) {
                SettingsItem.Native("wall-base-relays-${System.identityHashCode(p)}-${layout.channels}", WallBasePage.RELAYS,
                    twin = { WallBasePage.relays(layout.channels, { p.tracker.relay(it) }, p::lastPress, p::relayName, p::setRelay) }) { host -> RelaysView(host.context, p, layout.channels) }
            } else null,
            if (layout.kind == BaseKind.SWITCH && layout.channels.isNotEmpty()) WallBasePage.names(layout.channels, p::relayName, p::nameRelay) else null,
        )
        // A mounted base's tiles and cards cover its entities, energy too: it stays hidden until #216 settles
        // its unit. Aqara's cloud (Block Aqara cloud and the daemon's state) is on the frame's Device page.
        val covers = if (layout == null || !layout.attached) emptySet() else BaseEntities.objectIds(layout).toSet()
        return listOf(SettingsSection(id, T("wallbase.title"), items, covers = covers))
    }

    override val extras = listOf(
        // auto|uart|localservice
        IntentExtra.string("base_backend") { prefs.backend = it },
        // "" (/dev/ttyS3) or tcp:host:port (frames/aqara-s1-plus/tools/bracket/base_emulator.py)
        IntentExtra.string("base_transport") { prefs.transport = it },
    )

    /** Aqara's cloud is on the S1's Device page (#303), with the pane on or off. */
    override val shownElsewhere = CLOUD_ENTITIES

    companion object {
        /** The pane's Aqara cloud entities, shown on the S1's Device page instead of here (same ids in Home Assistant). */
        val CLOUD_ENTITIES = setOf("block_aqara_cloud", "aqara_cloud")
    }
}

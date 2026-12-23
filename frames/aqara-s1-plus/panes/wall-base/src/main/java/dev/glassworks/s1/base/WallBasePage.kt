package dev.glassworks.s1.base

import dev.glassworks.i18n.Catalog
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.keyed
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val T = Catalog("wallbase")

/**
 * The wall base's settings page in words (#212): which base, how it is connected, its strip of readings
 * and each button's last press. Pure, for tests. The strip has no energy tile yet; the *Base energy*
 * entity carries the unit (Wh, #216).
 */
object WallBasePage {
    /** The line under the heading, and whether a base works (its dot). [layout] null: not known yet. */
    fun status(layout: BaseLayout?, backend: BaseBackend): Pair<String, Boolean> {
        val via = when (backend) {
            BaseBackend.UART -> T("wallbase.via.serial")
            BaseBackend.LOCALSERVICE -> T("wallbase.via.service")
        }
        return when {
            layout == null || layout.kind == BaseKind.UNAVAILABLE -> T("wallbase.status.looking", "via" to via) to false
            !layout.attached -> T("wallbase.status.none") to false
            else -> T("wallbase.status.connected", "via" to via) to true
        }
    }

    /** Base, firmware, and on a switch base its protection and power. */
    fun strip(layout: BaseLayout, firmware: String?, protection: Int?, power: Float?): List<SettingsItem.Tile> {
        val base = when (layout.kind) {
            BaseKind.SWITCH -> SettingsItem.Tile(T("wallbase.tile.base"), T("wallbase.kind.switch"), detail = channels(layout.channels.size))
            BaseKind.ETHERNET -> SettingsItem.Tile(T("wallbase.tile.base"), T("wallbase.kind.ethernet"))
            else -> SettingsItem.Tile(T("wallbase.tile.base"), T("wallbase.unknown"), detail = layout.describe())
        }
        val tiles = listOf(base, SettingsItem.Tile(T("wallbase.tile.firmware"), firmware ?: NONE, detail = T("wallbase.tile.firmware.detail")))
        if (layout.kind != BaseKind.SWITCH) return tiles
        val (word, line) = protection(protection)
        return tiles + listOf(
            SettingsItem.Tile(T("wallbase.tile.protection"), word, detail = line),
            SettingsItem.Tile(T("wallbase.tile.power"), power?.let { String.format(Locale.ROOT, "%.1f", it) } ?: NONE, "W"),
        )
    }

    /** The base's protection state ([BaseProtocol.protectionText]) as a word and a line. */
    fun protection(v: Int?): Pair<String, String> = when (v) {
        null -> NONE to ""
        0 -> T("wallbase.protection.normal") to T("wallbase.protection.no_overload")
        1 -> T("wallbase.protection.hot") to T("wallbase.protection.cut")
        2 -> T("wallbase.protection.overload") to T("wallbase.protection.cut")
        3 -> T("wallbase.protection.hot") to T("wallbase.protection.restart")
        4 -> T("wallbase.protection.overload") to T("wallbase.protection.restart")
        5, 6 -> T("wallbase.protection.normal") to T("wallbase.protection.recovered")
        else -> T("wallbase.unknown") to T("wallbase.protection.code", "code" to v.toString())
    }

    /** A button's last press: `Double · 2 min ago`, `Single · 14:02`, or `Not pressed yet`. */
    fun press(last: Pair<String, Long>?, nowMs: Long): String {
        val (type, at) = last ?: return T("wallbase.press.none")
        val ago = (nowMs - at) / 60_000
        val word = when (type) {
            "single" -> T("wallbase.press.single")
            "double" -> T("wallbase.press.double")
            "triple" -> T("wallbase.press.triple")
            "long" -> T("wallbase.press.long")
            "release" -> T("wallbase.press.release")
            else -> type.replaceFirstChar { it.uppercase() }
        }
        val whenText = when {
            ago < 1 -> T("wallbase.press.just_now")
            ago < 60 -> T("wallbase.press.min_ago", "min" to ago.toString())
            else -> SimpleDateFormat("HH:mm", Locale.ROOT).format(Date(at))
        }
        return T("wallbase.press.line", "press" to word, "when" to whenText)
    }

    val RELAYS: String get() = T("wallbase.relays")

    /** Its English title: the same key on every panel. */
    private fun relayKey(ch: Int) = "Relay $ch"
    fun relayTitle(ch: Int) = T("wallbase.relay", "ch" to ch.toString())
    fun buttonTitle(ch: Int) = T("wallbase.button", "ch" to ch.toString())

    /**
     * The relays' cards as typed items (#269), for the Manage page: a switch per relay, which applies as the
     * panel's toggle does ([set]) and then shows what the base reports ([relay]), and each button's last
     * press ([press]). Copying settings leaves the relays out: it would switch what is wired to this panel (#3524).
     */
    fun relays(channels: List<Int>, relay: (Int) -> Boolean?, press: (Int) -> Pair<String, Long>?, name: (Int) -> String? = { null }, set: (Int, Boolean) -> Unit): List<SettingsItem> =
        // Keyed by their English titles: a relay has the same key on every panel, whatever its language.
        listOf(SettingsItem.Group(RELAYS, channels.flatMap { ch ->
            listOf(
                SettingsItem.Switch(relayTitle(ch), name(ch).orEmpty(), { relay(ch) == true }, perPanel = true) { on, done -> set(ch, on); done(null) }.keyed(relayKey(ch)),
                SettingsItem.Info({ buttonTitle(ch) }, { press(press(ch), System.currentTimeMillis()) }),
            )
        }).keyed("Relays and buttons"))

    /**
     * A name per relay, for the panel's own screens. The relay's number stays its title here and on the Manage page:
     * two relays may get the same name, and a switch must never be taken for the other's.
     */
    fun names(channels: List<Int>, name: (Int) -> String?, save: (Int, String) -> Unit): SettingsItem =
        SettingsItem.Group(T("wallbase.names"), channels.map { ch ->
            SettingsItem.Text(relayTitle(ch), T("wallbase.names.hint"), SettingsItem.TextKind.PLAIN, { name(ch).orEmpty() }, perPanel = true) { v, done -> save(ch, v); done(null) }
                .keyed(relayKey(ch))
        }).keyed("relay-names")

    /** "Mount the panel on a wall base" as a typed item (#269). */
    fun noBase(): List<SettingsItem> = listOf(SettingsItem.Info({ NO_BASE_TITLE }, { NO_BASE_TEXT }))

    private fun channels(n: Int) = T("wallbase.channels", "n" to n)

    val NO_BASE_TITLE: String get() = T("wallbase.none.title")
    val NO_BASE_TEXT: String get() = T("wallbase.none.text")
    private const val NONE = "—"
}

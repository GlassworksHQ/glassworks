/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pane

import android.content.SharedPreferences
import dev.glassworks.esphome.SwitchEntity
import dev.glassworks.esphome.TextEntity
import dev.glassworks.i18n.Catalog

private val T = Catalog("pane")

/**
 * What the person calls the relays of a [LocalRelays] pane ("Kitchen"), for the panel's own screens. Kept in the pane's
 * settings file and not in Home Assistant, so an outage doesn't lose them. A pane that wants them:
 *
 * - makes one, `val names = RelayNames(ctx, id)`, and gives each [LocalRelay] its `name = { names[n] }`;
 * - adds [entity] for each relay's switch to its entities, after the ones it has;
 * - adds [setting] to its settings section.
 *
 * The relays' own entities keep their names: Home Assistant makes their unique ids from those.
 */
class RelayNames(
    file: () -> SharedPreferences,
    /** Tells Home Assistant ([PaneContext.publishStates]). */
    private val changed: () -> Unit,
    /** The key of relay 1's name is this and `1`. For a file that several panes share. Never change it. */
    private val key: String = KEY,
) {
    /** In the settings file of the pane [paneId]. */
    constructor(ctx: PaneContext, paneId: String, key: String = KEY) : this({ ctx.prefs(paneId) }, ctx.publishStates, key)

    private val file by lazy(file)

    /** Relay [n]'s name, or null for its number. Any thread. */
    operator fun get(n: Int): String? = file.getString(key + n, null)?.takeIf { it.isNotEmpty() }

    /** One line of at most [MAX] characters; blank goes back to the relay's number. Tells Home Assistant. Any thread. */
    operator fun set(n: Int, name: String) {
        val line = name.map { if (it.isWhitespace() || it.isISOControl()) ' ' else it }.joinToString("")
            .split(' ').filter { it.isNotEmpty() }.joinToString(" ").take(MAX)
            .let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }.trim() // never half an emoji
        file.edit().apply { if (line.isEmpty()) remove(key + n) else putString(key + n, line) }.apply()
        changed()
    }

    /** Relay [n]'s name as Home Assistant sets it, next to its [switch]. Set once, so off there until someone wants it. With the key only (#847): it says which switch is which. */
    fun entity(n: Int, switch: SwitchEntity) = TextEntity(
        entityId(switch.objectId), name = "${switch.name} name", icon = "mdi:rename", disabledByDefault = true, maxLength = MAX,
        get = { get(n).orEmpty() }, set = { set(n, it) },
    ).apply { authOnly = true }

    /**
     * A field for each of [relays]. Their numbers stay their titles: two relays may get the same name, and one must never
     * be taken for the other. Never copied from another panel, which has other things wired to it.
     */
    fun setting(relays: List<LocalRelay>): SettingsItem = SettingsItem.Group(T("pane.relays.names"), relays.map { r ->
        val n = r.number
        val title = if (relays.size == 1) T("pane.relays.one") else T("pane.relays.relay", "n" to n.toString())
        SettingsItem.Text(title, T("pane.relays.names.hint"), SettingsItem.TextKind.PLAIN, { get(n).orEmpty() }, perPanel = true) { v, done -> set(n, v); done(null) }
            .keyed("relay-$n")
    }).keyed("relay-names")

    companion object {
        const val MAX = 32
        private const val KEY = "relay_name_"

        /** The object id of the name of the relay whose switch is [relay]. */
        fun entityId(relay: String) = relay + "_name"
    }
}

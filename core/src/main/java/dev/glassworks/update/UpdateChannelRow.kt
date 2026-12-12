/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.update

import android.content.Context
import dev.glassworks.GlassworksApp
import dev.glassworks.KioskPrefs
import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.Language
import dev.glassworks.pane.SettingsItem
import java.util.concurrent.ConcurrentHashMap

private val T = Catalog("update")

/**
 * Every frame's Device page row *Update channel* (#605), next to Silent updates: Stable, the default, or Beta. The
 * panel and the Manage page draw the same row. Its value stays short, so the row keeps its title on a narrow
 * portrait screen (the Mirror's); what each channel means is asked before a change. A lower version is never offered,
 * so both questions say that going back to Stable keeps the version installed until a newer stable one is out.
 */
object UpdateChannelRow {
    val TITLE: String get() = T("update.channel.title")
    /** The row's value on Beta: the one line that says what it costs. */
    val BETA_LINE: String get() = T("update.channel.beta_line")
    val TO_BETA: SettingsItem.Confirm get() = confirms().first
    val TO_STABLE: SettingsItem.Confirm get() = confirms().second

    /** Both questions in the language in use: one pair per language, so a row asks the same one each time. */
    private val asked = ConcurrentHashMap<String, Pair<SettingsItem.Confirm, SettingsItem.Confirm>>()
    private fun confirms() = asked.getOrPut(Language.current) {
        SettingsItem.Confirm(T("update.channel.to_beta.title"), T("update.channel.to_beta.body"), T("update.channel.to_beta.confirm")) to
            SettingsItem.Confirm(T("update.channel.to_stable.title"), T("update.channel.to_stable.body"), T("update.channel.to_stable.confirm"))
    }

    /** The row on [context]'s app: saved in [KioskPrefs], and the running update check picks again at once. */
    fun item(context: Context): SettingsItem.Choice {
        val app = context.applicationContext
        val prefs by lazy { KioskPrefs(app) }
        return item({ prefs.updateChannel }, { prefs.updateChannel = it }) {
            (app as? GlassworksApp)?.glassworks?.updates?.onChannelChanged()
        }
    }

    /** The row reading [get] and saving with [set], then telling the update check ([changed]). */
    fun item(get: () -> UpdateChannel, set: (UpdateChannel) -> Unit, changed: () -> Unit): SettingsItem.Choice = SettingsItem.Choice(
        TITLE,
        value = { get().id },
        options = { UpdateChannel.entries.map { it.id to it.label } },
        line = { id -> if (UpdateChannel.of(id) == UpdateChannel.BETA) BETA_LINE else UpdateChannel.STABLE.label },
        confirm = { id ->
            when {
                id == get().id -> null
                id == UpdateChannel.BETA.id -> TO_BETA
                id == UpdateChannel.STABLE.id -> TO_STABLE
                else -> null
            }
        },
    ) { id, done ->
        val c = UpdateChannel.entries.firstOrNull { it.id == id } ?: return@Choice done("Not a channel: $id")
        if (c != get()) {
            set(c)
            changed()
        }
        done(null)
    }
}

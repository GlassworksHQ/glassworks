/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import dev.glassworks.KioskPrefs
import dev.glassworks.dashboard.Dashboard
import dev.glassworks.dashboard.DashboardOptions
import dev.glassworks.engine.Drawing
import dev.glassworks.engine.ViewProblem
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.keyed
import dev.glassworks.screen.SaverView

/**
 * The Screen page's rows for the dashboard view over the screensaver ([SaverView], #3923). Only while Vitro draws the
 * dashboard: a browser page can't be see-through over a picture.
 */
internal class SaverViewRows(
    private val prefs: KioskPrefs,
    private val dashboards: () -> List<Dashboard>,
    private val drawing: () -> Drawing?,
) {
    /** One card of their own, under a name that says what the rows are about: "Position" alone wouldn't, between the screen's other rows. */
    fun items(): List<SettingsItem> =
        if (drawing() == null) emptyList() else listOf(group(if (prefs.saverDashboard.isEmpty()) listOf(dashboard()) else rows(prefs.saverViewAt != SaverView.At.FULL)))

    /** All of them, whatever is picked now, for a backup and a copy ([CoreSettings.apiRows]). */
    fun all(): SettingsItem = group(rows(width = true))

    private fun group(rows: List<SettingsItem>) = SettingsItem.Group(settingsText("settings.saverView.title"), rows).keyed("screensaver_view")

    private fun rows(width: Boolean): List<SettingsItem> {
        return listOfNotNull(
            dashboard(), problem(), view(),
            choice("at", settingsText("settings.saverView.at"), { prefs.saverViewAt.id }, SaverView.At.entries.map { it.id to at(it) }) { prefs.saverViewAt = SaverView.At.of(it) },
            if (!width) null
            else choice("width", settingsText("settings.saverView.width"), { prefs.saverViewWidth.id }, SaverView.Width.entries.map { it.id to width(it) }) { prefs.saverViewWidth = SaverView.Width.of(it) },
            SettingsItem.Switch(settingsText("settings.saverView.clear"), settingsText("settings.saverView.clearHint"), { prefs.saverViewClear }) { on, done ->
                prefs.saverViewClear = on
                done(null)
            }.keyed("clear"),
        )
    }

    private fun options(): List<Pair<String, String>> {
        val listed = DashboardOptions.labels(dashboards()).map { (label, d) -> d.urlPath to label }
        val fixed = listOf("" to settingsText("settings.screen.none"), SaverView.DEFAULT_DASHBOARD to settingsText("settings.saverView.default"))
        // One Home Assistant no longer lists stays, by its path, until another is picked.
        val saved = prefs.saverDashboard
        return fixed + listed.filter { it.first != SaverView.DEFAULT_DASHBOARD } +
            if ((fixed + listed).any { it.first == saved }) emptyList() else listOf(saved to saved)
    }

    private fun dashboard() = SettingsItem.Choice(settingsText("settings.saverView.dashboard"), value = { prefs.saverDashboard }, options = ::options) { id, done ->
        if (options().none { it.first == id }) return@Choice done(SettingsChange.PICK)
        if (id != prefs.saverDashboard) prefs.saverView = "" // the other dashboard's
        SaverView.problem = null
        prefs.saverDashboard = id
        done(null)
    }.keyed("dashboard")

    private fun view() = SettingsItem.Text(
        settingsText("settings.saverView.view"), settingsText("settings.saverView.viewHint"), SettingsItem.TextKind.PLAIN, value = { prefs.saverView },
    ) { typed, done ->
        when (val view = SaverView.viewIn(typed, prefs.saverDashboard)) {
            is SaverView.Typed.View -> {
                SaverView.problem = null
                prefs.saverView = view.path
                done(null)
            }
            SaverView.Typed.OtherDashboard -> done(settingsText("settings.saverView.otherDashboard"))
            SaverView.Typed.NoView -> done(settingsText("settings.saverView.noView"))
            SaverView.Typed.Unreadable -> done(settingsText("settings.saverView.viewError"))
        }
    }.keyed("view")

    private fun problem(): SettingsItem? {
        val why = when (SaverView.problem) {
            null -> return null
            ViewProblem.MISSING -> settingsText("settings.saverView.missing")
            ViewProblem.NEEDS_WEB -> settingsText("settings.saverView.web")
            ViewProblem.PICKS_ENTITIES -> settingsText("settings.saverView.picks")
            ViewProblem.GENERATED -> settingsText("settings.saverView.generated")
            ViewProblem.OFFLINE -> settingsText("settings.saverView.offline")
        }
        return SettingsItem.Info(title = { settingsText("settings.saverView.problem") }, detail = { why }, fixable = { true })
    }

    private fun choice(key: String, title: String, value: () -> String, options: List<Pair<String, String>>, save: (String) -> Unit) =
        SettingsItem.Choice(title, value, { options }) { id, done ->
            if (options.none { it.first == id }) return@Choice done(SettingsChange.PICK)
            save(id)
            done(null)
        }.keyed(key)

    private fun at(at: SaverView.At) = when (at) {
        SaverView.At.TOP_LEFT -> settingsText("settings.saverView.topLeft")
        SaverView.At.TOP -> settingsText("settings.saverView.top")
        SaverView.At.TOP_RIGHT -> settingsText("settings.saverView.topRight")
        SaverView.At.BOTTOM_LEFT -> settingsText("settings.saverView.bottomLeft")
        SaverView.At.BOTTOM -> settingsText("settings.saverView.bottom")
        SaverView.At.BOTTOM_RIGHT -> settingsText("settings.saverView.bottomRight")
        SaverView.At.FULL -> settingsText("settings.saverView.full")
    }

    private fun width(width: SaverView.Width) = when (width) {
        SaverView.Width.SMALL -> settingsText("settings.saverView.small")
        SaverView.Width.MEDIUM -> settingsText("settings.saverView.medium")
        SaverView.Width.LARGE -> settingsText("settings.saverView.large")
    }
}

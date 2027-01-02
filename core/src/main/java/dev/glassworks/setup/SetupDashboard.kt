/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import android.content.Intent
import dev.glassworks.i18n.Catalog
import dev.glassworks.Glassworks
import dev.glassworks.InstallerGlue
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.HaAuth
import dev.glassworks.dashboard.Dashboard
import dev.glassworks.dashboard.DashboardCompatibility
import dev.glassworks.dashboard.DashboardCheck
import dev.glassworks.dashboard.DashboardOptions
import dev.glassworks.dashboard.Dashboards

private val T = Catalog("onboarding")

internal class SetupDashboard(
    private val context: Context,
    private val signedIn: () -> Boolean = { HaAuth.signedIn },
    private val compatibility: (List<Dashboard>, Int?) -> Map<String, DashboardCheck> = DashboardCompatibility::results,
) {
    private val prefs = KioskPrefs(context)
    private val setup = SetupPrefs(context)

    private fun dashboards() = Dashboards.latest ?: DashboardOptions.parse(prefs.dashboardsJson).orEmpty()

    fun choices(check: Boolean, firstDashboard: Int? = null): DashboardChoices? {
        if (!signedIn()) return null
        val base = prefs.settingBase ?: return null
        if (Dashboards.latest == null) HaAuth.ensureDashboards()
        val list = dashboards()
        val current = DashboardOptions.currentOption(prefs.urlSetting, base, list)
        val results = if (check) compatibility(list, firstDashboard) else emptyMap()
        return DashboardChoices(
            engine = (if (prefs.vitroEnabled) DisplayEngine.VITRO else DisplayEngine.BROWSER).wire,
            dashboards = DashboardOptions.pickerOptions(list, current),
            dashboard = current,
            compatibility = buildMap { for ((label, result) in results) result.count?.let { put(label, it) } },
            outlines = buildMap { for ((label, result) in results) result.outline?.let { put(label, it) } },
            home = results[DashboardOptions.DEFAULT]?.home,
            sidebar = !prefs.hideSidebar,
        )
    }

    fun step(runtime: Glassworks) = DashboardStep(
        choices = { choices(check = true, firstDashboard = it) },
        answered = { setup.dashboardAnswered },
        markAnswered = { if (!setup.dashboardAnswered) setup.dashboardAnswered = true },
        display = { setup.displayChosen },
        keepDisplay = { setup.displayChosen = it },
        save = { label, mode ->
            val result = save(label, DisplayEngine.entries.single { it.wire == mode })
            // What draws the dashboard is the process's from its start: one restart, at setup's very end.
            if (result.restart) runtime.restartAfterSetup = true
            else result.reload(runtime)
            result.error
        },
    )

    class Result(val error: String? = null, val restart: Boolean = false, private val url: String? = null) {
        fun reload(runtime: Glassworks) {
            if (url != null) InstallerGlue.post { runtime.commandSink?.invoke(Intent().putExtra("url", url)) }
        }
    }

    /** Run on the main thread. A channel defers the restart until the other setup steps have finished. */
    fun save(label: String, engine: DisplayEngine?): Result {
        val base = prefs.settingBase ?: return Result(error = T("onboarding.dashboard.signin_required"))
        if (engine != null && !signedIn()) return Result(error = T("onboarding.dashboard.signin_required"))
        val list = dashboards()
        val current = DashboardOptions.currentOption(prefs.urlSetting, base, list)
        val url = DashboardOptions.urlFor(label, prefs.urlSetting, base, prefs.haUrl, list)
        if (url == null && label != current && !(engine == null && label == DashboardOptions.CUSTOM)) {
            return Result(error = T("onboarding.dashboard.select"))
        }
        if (url != null) prefs.pickDashboard(url)
        val changed = engine != null && (engine == DisplayEngine.VITRO) != prefs.vitroEnabled
        if (changed) prefs.vitroEnabled = engine == DisplayEngine.VITRO
        if (!setup.dashboardAnswered) setup.dashboardAnswered = true
        return Result(restart = changed, url = url.takeUnless { changed })
    }
}

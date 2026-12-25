/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import dev.glassworks.welcome.WelcomeSeen

/** Setup's answers to the device's own steps from #403 on, in a file of their own (`setup`). Nothing secret. */
class SetupPrefs(context: Context) {
    private val sp = file(context)

    /** This device was answered: Continue or Not now, or the device was set up before the step (ThisDeviceStep). */
    var thisDeviceAnswered: Boolean
        get() = sp.getBoolean("this_device_answered", false)
        set(v) = sp.edit().putBoolean("this_device_answered", v).apply()

    /** This device had its once-per-install check (GlassworksRuntime.deviceSetupSteps). */
    var thisDeviceMigrated: Boolean
        get() = sp.getBoolean("this_device_migrated", false)
        set(v) = sp.edit().putBoolean("this_device_migrated", v).apply()

    var dashboardAnswered: Boolean
        get() = sp.getBoolean("dashboard_answered", false)
        set(v) { sp.edit().putBoolean("dashboard_answered", v).commit() }

    val dashboardMigrated: Boolean get() = sp.contains("dashboard_answered")

    /** Where a fresh install stands between Glassworks Pocket and a wall panel (dev.glassworks.pocket.FirstRun); null: nobody has looked yet. */
    var firstRun: String?
        get() = sp.getString("first_run", null)
        set(v) { sp.edit().putString("first_run", v).commit() }

    /** A factory reset (#33): forgets every answer, and keeps only what was settled once per install. False when not written. */
    fun reset(): Boolean = sp.edit().clear()
        .putBoolean("this_device_migrated", thisDeviceMigrated)
        .putBoolean("dashboard_answered", false)
        .putBoolean(WelcomeSeen.KEY, false)
        .putString("first_run", firstRun) // a panel that starts over is still a panel
        .commit()

    companion object {
        /** The file, for the welcome's own two answers ([WelcomeSeen], [dev.glassworks.welcome.GlassTry]). */
        internal fun file(context: Context) = context.getSharedPreferences("setup", Context.MODE_PRIVATE)
    }
}

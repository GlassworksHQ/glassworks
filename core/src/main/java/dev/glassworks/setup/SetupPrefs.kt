/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import dev.glassworks.ui.SetupLight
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

    /** Set-up asked for the panel to be added in Home Assistant, and it hasn't been: a restart goes on with that at once. */
    var addingBegan: Boolean
        get() = sp.getBoolean("adding_began", false)
        set(v) { sp.edit().putBoolean("adding_began", v).commit() }

    var dashboardAnswered: Boolean
        get() = sp.getBoolean("dashboard_answered", false)
        set(v) { sp.edit().putBoolean("dashboard_answered", v).remove("display_chosen").commit() }

    /** What is to draw the dashboard, while setup still asks which one opens ([DisplayEngine.wire]); null before. */
    var displayChosen: String?
        get() = sp.getString("display_chosen", null)
        set(v) { sp.edit().putString("display_chosen", v).commit() }

    /** The official shards were offered: Continue, or Kiln's own shards screen, or the panel was set up before the step. */
    var extrasAnswered: Boolean
        get() = sp.getBoolean("extras_answered", false)
        set(v) { sp.edit().putBoolean("extras_answered", v).commit() }

    /** What became of the shards picked in setup, until it was told ([ShardsInSetup]). */
    var extrasOutcome: String?
        get() = sp.getString("extras_outcome", null)
        set(v) { sp.edit().putString("extras_outcome", v).commit() }

    val extrasMigrated: Boolean get() = sp.contains("extras_answered")

    val dashboardMigrated: Boolean get() = sp.contains("dashboard_answered")

    /** Where a fresh install stands between Glassworks Pocket and a wall panel (dev.glassworks.pocket.FirstRun); null: nobody has looked yet. */
    var firstRun: String?
        get() = sp.getString("first_run", null)
        set(v) { sp.edit().putString("first_run", v).commit() }

    /** Android's permission questions come after setup, with the reason first ([PermissionAsks]). */
    var explainsPermissions: Boolean
        get() = sp.getBoolean("explains_permissions", false)
        set(v) { sp.edit().putBoolean("explains_permissions", v).commit() }

    /** What was put off once, and when ([PermissionAsks.later]). */
    var laterPermissions: Map<String, Long>
        get() = sp.getStringSet("later_permissions", null).orEmpty().mapNotNull { e -> e.substringAfterLast(' ').toLongOrNull()?.let { e.substringBeforeLast(' ') to it } }.toMap()
        set(v) { sp.edit().putStringSet("later_permissions", v.map { "${it.key} ${it.value}" }.toSet()).commit() }

    /** Somebody has signed in here ([dev.glassworks.pocket.FirstRun.mayStartOver]). */
    var signedInOnce: Boolean
        get() = sp.getBoolean("signed_in_once", false)
        set(v) { sp.edit().putBoolean("signed_in_once", v).commit() }

    /** What somebody said no to ([PermissionAsks.refused]). */
    var refusedPermissions: Set<String>
        get() = sp.getStringSet("refused_permissions", null)?.toSet().orEmpty()
        set(v) { sp.edit().putStringSet("refused_permissions", v).commit() }

    /** Where Android's permission question was closed once without an answer ([PermissionAsks.closedBefore]). */
    var closedPermissions: Set<String>
        get() = sp.getStringSet("closed_permissions", null)?.toSet().orEmpty()
        set(v) { sp.edit().putStringSet("closed_permissions", v).commit() }

    /** [PermissionAsks.locationLooked]. */
    var locationLooked: Boolean
        get() = sp.getBoolean("location_looked", false)
        set(v) { sp.edit().putBoolean("location_looked", v).commit() }

    /** Non-secret recovery record for an in-progress wall-panel account creation (never holds passwords or tokens). */
    var panelAccountPending: String?
        get() = sp.getString("panel_account_pending", null)
        set(v) { writePanelAccountPending(v) }

    /** Persists or clears `panel_account_pending`, returning whether `commit()` succeeded. */
    @JvmSynthetic internal fun writePanelAccountPending(v: String?): Boolean {
        val before = sp.getString("panel_account_pending", null)
        val ok = sp.edit().run { if (v == null) remove("panel_account_pending") else putString("panel_account_pending", v) }.commit()
        if (!ok) {
            sp.edit().run { if (before == null) remove("panel_account_pending") else putString("panel_account_pending", before) }.commit()
        }
        return ok
    }

    /** Non-reversible token fingerprint of the sign-in for which the panel-account screen was already answered. */
    var panelAccountAnswered: String?
        get() = sp.getString("panel_account_answered", null)
        set(v) { sp.edit().run { if (v == null) remove("panel_account_answered") else putString("panel_account_answered", v) }.commit() }

    /** `"<tokenMark>|<displayName>"` when the panel is signed in with a panel-created account (for reset/sign-out notes). */
    var panelAccountName: String?
        get() = sp.getString("panel_account_name", null)
        set(v) { sp.edit().run { if (v == null) remove("panel_account_name") else putString("panel_account_name", v) }.commit() }

    /**
     * The app restarts at setup's very end ([dev.glassworks.Glassworks.restartAfterSetup]): the next start goes on with
     * the dashboard opening, in this light and with this many [shards] on the stack, and not with a step. Taken once.
     */
    fun markOpening(light: SetupLight, shards: Int, name: String? = null) {
        val plate = "${light.a} ${light.middle} ${light.b} $shards"
        sp.edit().putString("opening", if (name == null) plate else "$plate $name").commit()
    }

    class Opening(val light: SetupLight, val shards: Int, val name: String? = null)

    fun takeOpening(): Opening? {
        val v = sp.getString("opening", null) ?: return null
        sp.edit().remove("opening").commit()
        // The original four numbers, then the whole label, even if it has spaces or ends in a number.
        val fields = v.split(' ', limit = 5)
        val c = fields.take(4).mapNotNull { it.toIntOrNull() }
        return if (c.size == 4) Opening(SetupLight(c[0], c[1], c[2]), c[3], fields.getOrNull(4)) else Opening(SetupLight.BRAND, 0)
    }

    /** A factory reset (#33): forgets every answer, and keeps only what was settled once per install. False when not written. */
    fun reset(): Boolean = sp.edit().clear()
        .putBoolean("this_device_migrated", thisDeviceMigrated)
        .putBoolean("dashboard_answered", false)
        .putBoolean("extras_answered", false)
        .putBoolean(WelcomeSeen.KEY, false)
        .putString("first_run", firstRun) // a panel that starts over is still a panel
        .commit()

    companion object {
        /** The file, for the welcome's own two answers ([WelcomeSeen], [dev.glassworks.welcome.GlassTry]). */
        internal fun file(context: Context) = context.getSharedPreferences("setup", Context.MODE_PRIVATE)
    }
}

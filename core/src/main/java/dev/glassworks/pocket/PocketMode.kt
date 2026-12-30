/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import dev.glassworks.GlassworksRuntime
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.AuthRead

/**
 * What an app that offers Glassworks Pocket declares for it in its manifest ([dev.glassworks.AppParts.pocket]).
 * The two entries are activity aliases, by name: Android remembers a home-screen icon and the Home app by it.
 */
class PocketParts(
    /** Pocket's activity. Not exported: only [pocketEntry] and the app itself start it. */
    val activity: Class<out Activity>,
    /** The wall panel's way in from the launcher and as the Home app, on until someone picks Pocket. */
    val panelEntry: String,
    /** Pocket's way in from the launcher, off until someone picks it. */
    val pocketEntry: String,
)

/**
 * Glassworks Pocket (#1878, docs/principles.md): the app's other mode, the dashboard in an ordinary app on a phone
 * instead of on a wall panel. In it the app is [PocketActivity] alone. There's no service, nothing starts with the
 * device, and Android's own bars, Back and rotation stay. A panel never enters it by itself, and nothing here touches
 * a panel's launcher entries until someone picks Pocket.
 */
object PocketMode {
    private const val TAG = "Glassworks"

    /**
     * The app runs as Pocket: it was picked ([choose]). Only a setting is read, so asking never makes the runtime with its
     * engine, whose start the crash guard would count ([dev.glassworks.VitroSentinel]).
     */
    fun on(context: Context): Boolean = KioskPrefs(context).pocket

    /** The app is Pocket, or is being set up as it. People send its log with a question: that names no home and no address then. */
    fun keepsQuiet(context: Context): Boolean = on(context) || FirstRun.pocketPicked(context)

    /**
     * Makes the app Pocket, or a wall panel again, from its next start: the caller restarts it, because the engine is
     * picked once per process. False when nothing changed: it already is, this app has no Pocket (the frames' own apps,
     * the legacy build), Home Assistant's address isn't known yet, which Pocket has no screen to ask for, or the sign-in
     * couldn't be saved for the other mode ([HomesMove]).
     */
    fun choose(context: Context, runtime: GlassworksRuntime, pocket: Boolean): Boolean {
        val parts = runtime.app.pocket ?: return false.also { Log.w(TAG, "This app has no Glassworks Pocket") }
        val prefs = KioskPrefs(context)
        if (prefs.pocket == pocket) return false
        if (pocket && prefs.haBase == null) return false.also { Log.w(TAG, "Glassworks Pocket needs Home Assistant's address first") }
        val moved = if (pocket) HomesMove.toPocket(prefs) else synchronized(Homes.lock) {
            // Keep the selected home and its addresses unchanged between the check and the copy.
            val homes = prefs.homes ?: return false
            mayUsePanelAddress(context, homes) && HomesMove.toPanel(prefs)
        }
        if (!moved) return false.also { Log.w(TAG, "The mode stays: Home Assistant's address and sign-in couldn't be saved for the other one") }
        syncEntries(context, parts)
        // Only once it's up: one still on its way ends itself (KioskService.onCreate).
        if (pocket && runtime.device != null) context.stopService(Intent(context, runtime.components.service))
        Log.i(TAG, "Mode: ${if (pocket) "Glassworks Pocket" else "wall panel"}, from the next start")
        return true
    }

    /** A panel uses the original address even while Pocket is using a verified alternative. */
    private fun mayUsePanelAddress(context: Context, homes: Homes): Boolean {
        val home = homes.current ?: return true
        val base = homes.reach(home)
        if (base?.startsWith("https://") == true || homes.signInState(home, base) == AuthRead.Absent) return true
        val net = HomeNetwork.now(context)
        // As in HomeTokens, a signed link alone can't authorize an HTTP refresh.
        return base != null && !(home.byLink && home.sure == net.which) &&
            HomeReach.mayCarry(home, base, HomeReach.seen(home, net), base)
    }

    /** The activity that shows the dashboard in the app's mode. */
    fun activity(context: Context, runtime: GlassworksRuntime): Class<out Activity> =
        runtime.app.pocket?.activity?.takeIf { on(context) } ?: runtime.components.mainActivity

    /** One launcher entry on, the mode's, and the other off. On first: at no moment is the app without a way in. */
    internal fun syncEntries(context: Context, parts: PocketParts) {
        val (enter, leave) = if (on(context)) parts.pocketEntry to parts.panelEntry else parts.panelEntry to parts.pocketEntry
        fun set(name: String, state: Int) =
            context.packageManager.setComponentEnabledSetting(ComponentName(context.packageName, name), state, PackageManager.DONT_KILL_APP)
        set(enter, PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
        set(leave, PackageManager.COMPONENT_ENABLED_STATE_DISABLED)
    }
}

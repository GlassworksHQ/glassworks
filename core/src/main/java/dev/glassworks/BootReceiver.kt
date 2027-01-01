/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dev.glassworks.pocket.FirstRun
import dev.glassworks.pocket.PocketMode

/** Brings the kiosk up after boot / app update (in addition to being the HOME activity). */
open class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Log.i("Glassworks", "BootReceiver: ${intent.action}")
        if (PocketMode.on(context) || FirstRun.open(context)) return // an ordinary app, or maybe one: it starts when it's opened
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val app = context.applicationContext
            // The updater waits a minute before it starts. About can also ask at any time.
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                app.glassworksRuntime.optimization?.start(app)
            }, 120_000L)
        }
        try {
            KioskService.start(context)
        } catch (e: Exception) {
            Log.w("Glassworks", "Could not start KioskService", e)
        }
        try {
            val launch = PanelLaunch.intent(context, context.glassworks.components.mainActivity)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            context.startActivity(launch)
        } catch (e: Exception) {
            // Background activity starts can be blocked on Android 10+ unless the app has
            // SYSTEM_ALERT_WINDOW (appops) or is the default HOME app.
            Log.w("Glassworks", "Could not start kiosk from boot", e)
        }
    }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.glassworks.GlassworksRuntime
import dev.glassworks.update.UpdateHttp
import dev.glassworks.update.UpdateInstallReceiver
import java.util.concurrent.Executors

/** Glassworks Pocket's updates in the GitHub builds, one for the process: a download goes on while the screen turns. */
internal object PocketUpdatingFactory {
    private var updates: PocketUpdates? = null

    /** Null where Google Play installs the updates, should that build ever be made from this code. */
    fun of(context: Context, runtime: GlassworksRuntime): PocketUpdating? {
        if (runtime.releases.playId != null) return null
        return updates ?: run {
            val app = context.applicationContext
            val main = Handler(Looper.getMainLooper())
            val thread = Executors.newSingleThreadExecutor { r -> Thread(r, "glassworks-update").apply { isDaemon = true } }
            PocketUpdates(
                runtime.build.versionName, runtime.releases, PocketUpdateStore(app),
                AndroidUpdateWork(app, UpdateHttp.of(runtime.releases, runtime.build.versionName), runtime.components.updateReceiver),
                background = { thread.execute(it) }, later = { ms, task -> main.postDelayed(task, ms) },
            ).also {
                updates = it
                UpdateInstallReceiver.pocket = it
            }
        }
    }
}

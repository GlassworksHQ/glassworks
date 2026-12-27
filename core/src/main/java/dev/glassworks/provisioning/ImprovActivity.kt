/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.provisioning

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Log
import dev.glassworks.glassworks
import dev.glassworks.improv.*
import dev.glassworks.pocket.FirstRun
import dev.glassworks.pocket.PocketMode
import dev.glassworks.platform.Platform

/**
 * Invisible trampoline for the Improv intent extras (see [ImprovController.handleIntent]):
 *
 *   adb shell am start -n sh.edm.s1kiosk/.improv.ImprovActivity --ez improv true
 *   adb shell am start -n sh.edm.s1kiosk/.improv.ImprovActivity --ez release_device_owner true
 *
 * Forwards the extras to KioskService (which owns ImprovController) and finishes. It is protected by
 * WRITE_SECURE_SETTINGS (held by `adb shell`, not by normal apps), so other apps can't start
 * provisioning mode or strip device owner. Kept out of MainActivity to stay independent of it.
 */
open class ImprovActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Platform.guardAutofill(window)
        val extras = intent?.extras
        Log.i("Glassworks.Improv", "ImprovActivity: ${extras?.keySet()?.joinToString()}")
        if (PocketMode.on(this)) { // no service to set Wi-Fi up with, nor a wall panel to set up
            finish()
            return
        }
        FirstRun.wallPanel(this) // whoever sets Wi-Fi up over adb is setting up a panel
        try {
            // An activity in the foreground may start the (already foreground) service directly.
            startService(Intent(this, glassworks.components.service).apply { extras?.let { putExtras(it) } })
        } catch (e: Exception) {
            Log.w("Glassworks.Improv", "could not reach KioskService", e)
        }
        finish()
    }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import dev.glassworks.platform.PermissionAnswer

/**
 * Permissions somebody tapped for (setup's camera, its Bluetooth), apart from what the panel asks for by itself
 * ([StartupPermissions]): nothing is remembered, as the next tap asks again. One per activity. Main thread.
 */
class PermissionTap(private val activity: Activity, private val requestCode: Int, private val clock: () -> Long = SystemClock::elapsedRealtime) {
    private class Open(val before: Set<String>, val at: Long, val done: (PermissionAnswer?) -> Unit)
    private var open: Open? = null

    /** A second tap while Android's question comes up is the same one: Android would call that one off at once. */
    fun ask(permissions: List<String>, done: (PermissionAnswer?) -> Unit) {
        if (open != null) return
        open = Open(permissions.filter(activity::shouldShowRequestPermissionRationale).toSet(), clock(), done)
        activity.requestPermissions(permissions.toTypedArray(), requestCode)
    }

    /** Android's answer to [requestCode]. An empty one: it called the question off. */
    fun result(permissions: Array<out String>, results: IntArray) {
        val asked = open ?: return
        open = null
        if (permissions.isEmpty()) return
        val took = clock() - asked.at
        val denials = permissions.filterIndexed { i, _ -> results.getOrNull(i) != PackageManager.PERMISSION_GRANTED }
            .map { PermissionAnswer.of(it in asked.before, activity.shouldShowRequestPermissionRationale(it), took) }
        Log.i(TAG, "${permissions.toList()}: ${denials.ifEmpty { "allowed" }} after $took ms")
        asked.done(denials.minOrNull()) // a real no first
    }

    companion object {
        private const val TAG = "Glassworks"
        /** Android's page for the app, the only way left once it asks no more. False where the device has none. */
        fun openAppSettings(activity: Activity): Boolean =
            runCatching { activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null))) }.isSuccess
    }
}

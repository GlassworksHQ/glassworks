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
 *
 * Whether Android showed a question can't be known for sure. While one is up it has the window focus, so with the focus still here
 * ([focused]) there was none. Android often takes the focus for a moment without one too, and then only an answer sooner than most
 * people give ([SOON_MS]) says so. Either guess may be wrong, so neither is the end: somebody very quick with Back gets Android's
 * settings, and the next tap asks again. On a busy panel nothing visible happens once, and the second tap opens the settings
 * ([QUICK_MS]), at the latest the third.
 */
class PermissionTap(
    private val activity: Activity,
    private val requestCode: Int,
    private val focused: () -> Boolean = activity::hasWindowFocus,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private class Open(val permissions: List<String>, val before: Set<String>, val at: Long, val done: (PermissionAnswer?) -> Unit)
    private var open: Open? = null

    /** What was asked for and closed, and how often in a row. */
    private var closed = emptyList<String>()
    private var times = 0

    /** A second tap while Android's question comes up is the same one: Android would call that one off at once. */
    fun ask(permissions: List<String>, done: (PermissionAnswer?) -> Unit) {
        if (open != null) return
        open = Open(permissions, permissions.filter(activity::shouldShowRequestPermissionRationale).toSet(), clock(), done)
        activity.requestPermissions(permissions.toTypedArray(), requestCode)
    }

    /**
     * Android's answer to [requestCode]. An empty one: it called the question off. One nobody here asked for: the activity was
     * made again meanwhile. What's allowed then is, and for anything else the button asks again.
     */
    fun result(permissions: Array<out String>, results: IntArray) {
        val asked = open ?: return
        open = null
        if (permissions.isEmpty()) return
        val took = clock() - asked.at
        val shown = !focused() && took >= SOON_MS
        val denials = permissions.filterIndexed { i, _ -> results.getOrNull(i) != PackageManager.PERMISSION_GRANTED }
            .map { PermissionAnswer.of(it in asked.before, activity.shouldShowRequestPermissionRationale(it), shown) }
        val said = denials.minOrNull() // a real no first
        times = if (said != PermissionAnswer.CLOSED) 0 else if (asked.permissions == closed) times + 1 else 1
        closed = asked.permissions
        val why = if (times > 2 || times == 2 && took < QUICK_MS) PermissionAnswer.NOT_SHOWN else said
        Log.i(TAG, "${permissions.toList()}: ${why ?: "allowed"} after $took ms, question seen: $shown")
        asked.done(why)
    }

    companion object {
        private const val TAG = "Glassworks"

        /** On emulators Android alone mostly took 30 to 400 ms, and Back as soon as there was a question 150 to 600. */
        const val SOON_MS = 500L

        /** Android alone is back sooner than this, also on a busy device (up to 1.2 s on an emulator). */
        const val QUICK_MS = 2_000L

        /** Android's page for the app, the only way left once it asks no more. False where the device has none. */
        fun openAppSettings(activity: Activity): Boolean =
            runCatching { activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null))) }.isSuccess
    }
}

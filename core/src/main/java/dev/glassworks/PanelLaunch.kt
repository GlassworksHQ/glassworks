/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.glassworks.platform.Platform

/** Android can leave the app underneath on screen after a crash if we started our launcher as an ordinary task. */
internal object PanelLaunch {
    private fun home(context: Context, panel: String): Intent? {
        if (!Platform.isHomeApp(context)) return null
        // The S1 has two HOME activities. Both the default and the intent we send must lead to the panel.
        fun resolvesToPanel(intent: Intent): Boolean {
            val info = runCatching {
                context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo
            }.getOrNull() ?: return false
            return info.packageName == context.packageName && (info.targetActivity ?: info.name) == panel
        }
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!resolvesToPanel(home)) return null
        return home.setPackage(context.packageName).takeIf(::resolvesToPanel)
    }

    fun intent(context: Context, activity: Class<out Activity>): Intent =
        intent(context, activity.name, MainActivity::class.java.isAssignableFrom(activity))

    // RestartActivity has just the name and mode from the old process, without starting the runtime.
    fun intent(context: Context, name: String, panel: Boolean): Intent =
        (if (panel) home(context, name) else null) ?: Intent().setClassName(context, name)

    /**
     * Restarts the app. Main thread. Without an activity to do it, it's kept for the one this opens, or for the next one if
     * Android doesn't let this open any. [soon]: [PendingRestart.ask].
     */
    fun restart(context: Context, runtime: Glassworks, soon: Boolean) {
        if (runtime.commandSink == null) runtime.askRestart(soon)
        send(context, runtime, Intent().putExtra("restart", true).apply { if (soon) putExtra(RESTART_SOON, true) })
    }

    /** With `restart`: only what's being written right now holds it back. */
    internal const val RESTART_SOON = "restart_soon"

    /** Main thread. Never hand command extras to the public HOME alias. */
    fun send(context: Context, runtime: Glassworks, command: Intent) {
        check(Looper.myLooper() == Looper.getMainLooper())
        runtime.commandSink?.let { return it(command) }
        val panel = runtime.components.mainActivity
        val home = home(context, panel.name)
        if (home == null) {
            context.startActivity(command.setClass(context, panel).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        // onCreate runs on this same looper. Queue only after startActivity returns so a failed start leaves nothing.
        context.startActivity(home)
        runtime.queuePanelCommand(command)
    }
}

/** Commands waiting for the panel in this process only. The main looper owns the queue. */
internal class PendingPanelCommands {
    private class Entry(val command: Intent, val expires: Long)

    private val waiting = ArrayDeque<Entry>()
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val cleanup = Runnable { expire() }

    fun add(command: Intent) {
        if (waiting.size == 8) waiting.removeFirst()
        waiting.addLast(Entry(Intent(command), SystemClock.elapsedRealtime() + TIMEOUT_MS))
        main.removeCallbacks(cleanup)
        main.postDelayed(cleanup, TIMEOUT_MS)
    }

    private fun expire() {
        val now = SystemClock.elapsedRealtime()
        while (waiting.isNotEmpty() && waiting.first().expires <= now) waiting.removeFirst()
    }

    fun deliver(sink: (Intent) -> Unit) {
        expire() // elapsedRealtime includes sleep. A delayed handler callback can still be waiting after wake.
        while (waiting.isNotEmpty()) sink(waiting.removeFirst().command)
    }

    private companion object {
        const val TIMEOUT_MS = 60_000L
    }
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.app.Activity
import android.app.ActivityOptions
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.widget.ImageView
import dev.glassworks.engine.hideBars
import dev.glassworks.platform.Platform
import java.io.File
import kotlin.system.exitProcess

/**
 * Reopens the app after it restarts itself ([MainActivity]'s `restartProcess`). The activity on screen starts
 * this one as its process ends. This one runs in a process of its own (`:restart`, in the core's manifest), waits
 * for the old process to go and starts the app again. Then it ends its own process.
 *
 * It exists because the start has to come from an activity on screen. Without it, an alarm opened the app again,
 * and from Android 10 an alarm whose app has no process left is a background start. Android allows that only for
 * the Home app or one that may draw over other apps. A generic app installed from the browser is neither until
 * setup's This device step, which comes after the Home Assistant step that restarts it. So the app just closed
 * (#1926). An activity on screen may start the app any time, Home app or not.
 *
 * The app's own `Application` is made in this process too. None of them does anything until the runtime is first
 * used, and this activity never uses it: it gets the app's activity by name ([EXTRA_ACTIVITY]).
 */
open class RestartActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Platform.guardAutofill(window)
        // Keep the frame's orientation through both kinds of restart.
        requestedOrientation = intent.getIntExtra(EXTRA_ORIENTATION, ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
        val activity = intent.getStringExtra(EXTRA_ACTIVITY)
        val pid = intent.getIntExtra(EXTRA_PID, 0)
        if (activity == null || savedInstanceState != null) {
            // Not the restart's start: Android brought this activity back after its process was gone. Nothing to do.
            finishAndExit()
            return
        }
        val since = SystemClock.elapsedRealtime()
        // The old process ends itself after it starts this activity. Waiting for it keeps the new process from starting
        // while the old one is still there. One that hangs gets ended after WAIT_MS, and is waited for again.
        val waitThenReopen = object : Runnable {
            private var killed = false

            override fun run() {
                val waited = SystemClock.elapsedRealtime() - since
                if (!alive(pid)) return reopen(activity)
                if (waited >= WAIT_MS && !killed) {
                    Log.w(TAG, "restart: the old process still runs after $waited ms, ending it")
                    kill(pid)
                    killed = true
                }
                if (waited >= WAIT_MS + KILL_WAIT_MS) {
                    Log.w(TAG, "restart: the old process still shows after it was ended; reopening anyway")
                    return reopen(activity)
                }
                handler.postDelayed(this, POLL_MS)
            }
        }
        handler.post(waitThenReopen)
    }

    private fun reopen(activity: String) {
        try {
            // CLEAR_TASK: this activity is its task's last one, and the app starts there clean, or in the mode's own task.
            val next = PanelLaunch.intent(this, activity, intent.getBooleanExtra(EXTRA_PANEL, false))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            if (this is OpeningActivity) {
                // Android 10 omits the cold starting window for a scene transition. Keep this window
                // until its replacement has drawn. The scene itself has no animation.
                startActivity(next, ActivityOptions.makeSceneTransitionAnimation(this).toBundle())
                launched = true
                return
            }
            startActivity(next)
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "restart: can't start $activity", e)
        }
        finishAndExit()
    }

    private var launched = false

    override fun onStop() {
        super.onStop()
        if (launched) exit()
    }

    @Suppress("DEPRECATION")
    private fun finishAndExit() {
        finish()
        overridePendingTransition(0, 0)
        // Its process has nothing more to do. Android would end an empty process anyway, but later.
        exit()
    }

    companion object {
        private const val TAG = "Glassworks"
        internal const val EXTRA_ACTIVITY = "dev.glassworks.restart.ACTIVITY"
        private const val EXTRA_PANEL = "dev.glassworks.restart.PANEL"
        internal const val EXTRA_PID = "dev.glassworks.restart.PID"
        internal const val EXTRA_ORIENTATION = "dev.glassworks.restart.ORIENTATION"

        /** How long the old process gets to end itself, how long it gets to go once ended, and how often this checks. */
        internal const val WAIT_MS = 3_000L
        internal const val KILL_WAIT_MS = 1_000L
        internal const val POLL_MS = 50L

        /** Ends this process. Tests replace it: their JVM is the process. */
        internal var exit: () -> Unit = { exitProcess(0) }

        /** Whether process [pid] (this app's, same user) still runs. Tests replace it, and [kill]. */
        internal var alive: (Int) -> Boolean = { pid -> pid > 0 && pid != Process.myPid() && File("/proc/$pid").exists() }

        /** Ends process [pid], one of this app's. */
        internal var kill: (Int) -> Unit = Process::killProcess

        /**
         * Starts this activity from [from], which must be on screen, to start [activity] again once this process ends.
         * False when it can't be started, such as in an app whose manifest lacks it.
         *
         * In a task of its own when another activity comes up than the one it left: then the app's mode changed
         * ([dev.glassworks.pocket.PocketMode]), and the launcher entry [from]'s task began at may be off now. Android ends
         * such a task within a second, with everything in it. This activity went with it, and the app just closed (#5530).
         * It has no affinity in the manifest, so the app doesn't come up in that task: Android keeps it out of the recent apps.
         */
        fun start(from: Activity, activity: Class<out Activity>, opening: Boolean = false, plate: ByteArray? = null): Boolean = try {
            val next = intent(from, activity, Process.myPid(), from.requestedOrientation)
            if (opening) next.setClass(from, OpeningActivity::class.java).putExtra(OpeningActivity.PLATE, plate)
            if (activity != from.javaClass) next.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            from.startActivity(next)
            @Suppress("DEPRECATION")
            from.overridePendingTransition(0, 0)
            true
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "restart: no RestartActivity in this app", e)
            false
        }

        internal fun intent(context: Context, activity: Class<out Activity>, pid: Int, orientation: Int): Intent =
            Intent(context, RestartActivity::class.java)
                .putExtra(EXTRA_ACTIVITY, activity.name)
                .putExtra(EXTRA_PANEL, MainActivity::class.java.isAssignableFrom(activity))
                .putExtra(EXTRA_PID, pid)
                .putExtra(EXTRA_ORIENTATION, orientation)
                .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
    }
}

/** Only the handoff from setup. This process never opens the engine or reads the panel's preferences. */
class OpeningActivity : RestartActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isFinishing) return
        val plate = ImageView(this).apply {
            importantForAccessibility = ImageView.IMPORTANT_FOR_ACCESSIBILITY_NO
            scaleType = ImageView.ScaleType.FIT_XY
        }
        setContentView(plate)
        window.hideBars()
        if (!(getSystemService(POWER_SERVICE) as android.os.PowerManager).isInteractive) return
        val bytes = intent.getByteArrayExtra(PLATE) ?: return
        intent.removeExtra(PLATE)
        val picture = try {
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: OutOfMemoryError) {
            null // Leave the night background in place and finish the restart.
        }
        plate.setImageBitmap(picture)
    }

    companion object {
        internal const val PLATE = "dev.glassworks.restart.PLATE"
    }
}

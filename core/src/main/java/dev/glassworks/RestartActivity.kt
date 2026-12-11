package dev.glassworks

import android.app.Activity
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
class RestartActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // It wears the app's theme (Theme.Kiosk), so its launch backdrop is what shows between the two processes, the
        // way the app stood: no turn on a frame held to one orientation (the Mirror's portrait).
        requestedOrientation = intent.getIntExtra(EXTRA_ORIENTATION, ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
        val activity = intent.getStringExtra(EXTRA_ACTIVITY)
        val pid = intent.getIntExtra(EXTRA_PID, 0)
        if (activity == null || savedInstanceState != null) {
            // Not the restart's start: Android brought this activity back after its process was gone. Nothing to do.
            finishAndExit()
            return
        }
        val since = SystemClock.elapsedRealtime()
        // The old process ends itself after it starts this activity; waiting for it keeps the new process from
        // starting while the old one is still there.
        val waitThenReopen = object : Runnable {
            override fun run() {
                val waited = SystemClock.elapsedRealtime() - since
                if (alive(pid) && waited < WAIT_MS) {
                    handler.postDelayed(this, POLL_MS)
                    return
                }
                if (alive(pid)) {
                    Log.w(TAG, "restart: the old process still runs after $waited ms, ending it")
                    Process.killProcess(pid)
                }
                reopen(activity)
            }
        }
        handler.post(waitThenReopen)
    }

    private fun reopen(activity: String) {
        try {
            // CLEAR_TASK: this activity was the app's task's last one, and the app starts there clean.
            startActivity(
                Intent().setClassName(this, activity)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            )
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "restart: can't start $activity", e)
        }
        finishAndExit()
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
        internal const val EXTRA_PID = "dev.glassworks.restart.PID"
        internal const val EXTRA_ORIENTATION = "dev.glassworks.restart.ORIENTATION"

        /** How long the old process gets to end itself, and how often this activity checks. */
        internal const val WAIT_MS = 3_000L
        private const val POLL_MS = 50L

        /** Ends this process. Tests replace it: their JVM is the process. */
        internal var exit: () -> Unit = { exitProcess(0) }

        /** Whether process [pid] (this app's, same user) still runs. */
        private fun alive(pid: Int) = pid > 0 && pid != Process.myPid() && File("/proc/$pid").exists()

        /**
         * Starts this activity from [from], which must be on screen, to start [activity] again once this process ends.
         * False when it can't be started, such as in an app whose manifest lacks it.
         */
        fun start(from: Activity, activity: Class<out Activity>): Boolean = try {
            from.startActivity(intent(from, activity.name, Process.myPid(), from.requestedOrientation))
            @Suppress("DEPRECATION")
            from.overridePendingTransition(0, 0)
            true
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "restart: no RestartActivity in this app", e)
            false
        }

        internal fun intent(context: Context, activity: String, pid: Int, orientation: Int): Intent =
            Intent(context, RestartActivity::class.java)
                .putExtra(EXTRA_ACTIVITY, activity)
                .putExtra(EXTRA_PID, pid)
                .putExtra(EXTRA_ORIENTATION, orientation)
                .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
    }
}

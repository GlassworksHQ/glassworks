/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.generic

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import dev.glassworks.screen.PresenceSource
import java.io.IOException
import java.util.Locale

/**
 * Clean-room [PresenceSource] for Meta Portal smart displays (corded tabletop models and battery-powered
 * Portal Go `terry`, Android 9–10, direct/Kiln build only).
 *
 * Meta's stock Smart Camera service holds exclusive camera access and logs room-presence heartbeats
 * to Android's system log (`PresenceManager` every ~30 s while someone is in front of the display,
 * and `aloha.CameraServiceController` / `aloha.TrackAndHoldAiDirectorDefaultNudgeMovement` when fast
 * tracking starts). Reading those entries requires `android.permission.READ_LOGS`, which Kiln grants
 * over ADB (`pm grant <pkg> android.permission.READ_LOGS`). Without that grant, [available] returns
 * false and no `logcat` subprocess is started.
 *
 * Paired with `SleepMode.BACKLIGHT_OFF`, Android keeps the display awake under a black overlay so
 * Meta's Smart Camera service does not enter standby and can wake the panel on approach.
 */
internal class MetaPortalPresence(
    private val stream: LineStream = LogcatLineStream(),
    private val scheduler: Scheduler = MainScheduler,
    private val hasPermission: (Context) -> Boolean = { context ->
        context.checkSelfPermission(Manifest.permission.READ_LOGS) == PackageManager.PERMISSION_GRANTED
    },
    private val clearAfterMs: Long = CLEAR_AFTER_MS,
) : PresenceSource {

    /** Reads lines asynchronously from a background stream (logcat in production, fake in tests). */
    interface LineStream {
        fun start(onLine: (String) -> Unit)
        fun stop()
    }

    /** Posts callbacks and delayed timers on the main thread (injectable for deterministic unit tests). */
    interface Scheduler {
        fun post(task: Runnable)
        fun postDelayed(task: Runnable, delayMs: Long)
        fun cancel(task: Runnable)
    }

    override val builtIn: Boolean = false
    override val ranged: Boolean = false
    override val seesRoom: Boolean = true

    @Volatile private var session = 0
    private var running = false
    private var present = false
    private var listener: ((Boolean, Float) -> Unit)? = null
    private var clearTask: Runnable? = null

    override fun available(context: Context): Boolean = hasPermission(context)

    override fun start(context: Context, onReading: (near: Boolean, raw: Float) -> Unit) {
        if (!available(context)) return
        if (running) stop(context)
        val token = ++session
        running = true
        present = false
        listener = onReading
        val clear = Runnable {
            if (!running || session != token || !present) return@Runnable
            present = false
            listener?.invoke(false, 0f)
        }
        clearTask = clear
        stream.start { line ->
            if (!classifyLine(line)) return@start
            scheduler.post(Runnable {
                if (!running || session != token) return@Runnable
                present = true
                listener?.invoke(true, 1f)
                scheduler.cancel(clear)
                scheduler.postDelayed(clear, clearAfterMs)
            })
        }
    }

    override fun stop(context: Context) {
        session++
        running = false
        present = false
        clearTask?.let(scheduler::cancel)
        clearTask = null
        listener = null
        stream.stop()
    }

    private object MainScheduler : Scheduler {
        private val handler = Handler(Looper.getMainLooper())
        override fun post(task: Runnable) { handler.post(task) }
        override fun postDelayed(task: Runnable, delayMs: Long) { handler.postDelayed(task, delayMs) }
        override fun cancel(task: Runnable) { handler.removeCallbacks(task) }
    }

    internal class LogcatLineStream(
        private val launch: () -> Process = {
            ProcessBuilder(logcatCommand(System.currentTimeMillis())).redirectErrorStream(true).start()
        },
        private val retryDelayMs: Long = RETRY_DELAY_MS,
    ) : LineStream {
        private var reader: Reader? = null

        @Synchronized override fun start(onLine: (String) -> Unit) {
            reader?.cancel()
            reader = Reader(onLine).also { it.start() }
        }

        @Synchronized override fun stop() {
            reader?.cancel()
            reader = null
        }

        // A previous process can finish starting or reading after a restart. Only its own reader
        // may release it, and cancelling one reader can never reactivate an earlier one.
        private inner class Reader(private val onLine: (String) -> Unit) : Thread("MetaPortalPresence") {
            @Volatile private var cancelled = false
            @Volatile private var process: Process? = null

            init { isDaemon = true }

            fun cancel() {
                cancelled = true
                runCatching { process?.destroy() }
                interrupt()
            }

            override fun run() {
                while (!cancelled) {
                    try {
                        val proc = launch()
                        process = proc
                        if (cancelled) return
                        proc.inputStream.bufferedReader().use { input ->
                            while (!cancelled) {
                                val line = input.readLine() ?: break
                                if (!cancelled) onLine(line)
                            }
                        }
                    } catch (e: IOException) {
                        if (!cancelled) Log.w(TAG, "Portal presence logcat stream stopped", e)
                    } catch (e: SecurityException) {
                        if (!cancelled) Log.w(TAG, "Portal presence logcat access denied", e)
                    } finally {
                        runCatching { process?.destroy() }
                        process = null
                    }
                    if (cancelled) return
                    try {
                        Thread.sleep(retryDelayMs)
                    } catch (_: InterruptedException) {
                        return
                    }
                }
            }
        }
    }

    companion object {
        private const val TAG = "MetaPortalPresence"

        /**
         * Time without a presence log line before clearing back to `near = false`.
         * Meta's `PresenceManager` emits heartbeats roughly every 30 s while someone is present, so 60 s
         * absorbs a missed beat without leaving occupancy stuck indefinitely.
         */
        const val CLEAR_AFTER_MS = 60_000L
        const val RETRY_DELAY_MS = 5_000L

        // A line count can replay a previous detection on every restart. Give logcat the
        // start time in epoch seconds with a literal decimal point, in every locale.
        fun logcatCommand(sinceMs: Long) = listOf(
            "logcat",
            "-T", String.format(Locale.ROOT, "%d.%03d", sinceMs / 1000, sinceMs % 1000),
            "-v", "epoch",
            "-s",
            "PresenceManager:I",
            "aloha.CameraServiceController:I",
            "aloha.TrackAndHoldAiDirectorDefaultNudgeMovement:I",
        )

        private val PRESENCE_LINE = Regex(
            """\bPresenceManager:\s+.*(?:Notify people presence|onNotifyPresence presence updated)\b(?!\s*[:=]\s*false\b)""",
        )
        private val FAST_TRACK_LINE = Regex(
            """\baloha\.(?:CameraServiceController|TrackAndHoldAiDirectorDefaultNudgeMovement):\s+.*Forcing fast track movement""",
        )

        /** True when [line] indicates Meta's Smart Camera service sees someone in front of the Portal. */
        fun classifyLine(line: String): Boolean =
            PRESENCE_LINE.containsMatchIn(line) || FAST_TRACK_LINE.containsMatchIn(line)
    }
}

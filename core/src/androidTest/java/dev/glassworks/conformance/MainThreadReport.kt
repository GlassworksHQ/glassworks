/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.conformance

import android.os.Looper
import android.util.Log
import android.util.LogPrinter
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/**
 * When a conformance test fails, logs what the main thread is doing then: its stack, sampled a few times, and the
 * main looper's queue. Most failures here are a main thread that never goes idle ("Could not launch intent … within
 * 45000 milliseconds"), and the queue shows what keeps it busy. On CI the emulator is gone after the run, so this
 * goes to logcat, which core-emulators.yml keeps as an artifact. Read it with `grep MainThreadReport`.
 */
class MainThreadReport : TestWatcher() {
    override fun failed(e: Throwable, description: Description) {
        val main = Looper.getMainLooper()
        Log.e(TAG, "${description.methodName} failed: ${e.javaClass.simpleName}: ${e.message?.take(300)}")
        repeat(SAMPLES) { i ->
            val stack = main.thread.stackTrace
            Log.e(TAG, "main thread (${main.thread.state}), sample ${i + 1} of $SAMPLES:\n" +
                stack.take(FRAMES).joinToString("\n") { "  at $it" })
            Thread.sleep(SAMPLE_MS)
        }
        // Looper.dump reads the queue under its lock, so it works from this thread while the main thread is busy.
        main.dump(LogPrinter(Log.ERROR, TAG), "")
    }

    private companion object {
        const val TAG = "MainThreadReport"
        const val SAMPLES = 5
        const val SAMPLE_MS = 200L
        const val FRAMES = 40
    }
}

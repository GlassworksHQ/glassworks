/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** One background thread for baking bitmaps (the welcome letters and setup light); results come back on the main thread. */
object Bakery {
    private val main = Handler(Looper.getMainLooper())
    private val exec = Executors.newSingleThreadExecutor { r ->
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "glassworks-bake").apply { isDaemon = true }
    }

    fun <T : Any> bake(what: String, work: () -> T, done: (T) -> Unit) {
        exec.execute {
            val t0 = System.nanoTime()
            val result = try { work() } catch (t: Throwable) { Log.w("Glassworks", "bake $what failed", t); return@execute }
            Log.i("Glassworks", "baked $what in ${(System.nanoTime() - t0) / 1_000_000} ms")
            main.post { done(result) }
        }
    }

    /**
     * Test hook: waits for every bake asked for so far, then drops the results that haven't reached the main thread.
     * This thread is a real one that every test in a JVM shares, so a bake one test starts can finish during a later
     * test and run there on the main looper, against the earlier test's views, among the later test's frames. A test
     * that counts frames calls this first. Public for tests.
     */
    fun forget() {
        val idle = CountDownLatch(1)
        exec.execute { idle.countDown() } // one thread, in order: once this runs, every earlier bake has posted
        check(idle.await(60, TimeUnit.SECONDS)) { "bakes still running after 60 s" }
        main.removeCallbacksAndMessages(null)
    }
}

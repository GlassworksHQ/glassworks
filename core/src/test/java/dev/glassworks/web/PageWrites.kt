/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.web

import java.lang.management.ManagementFactory
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** The same queue for reports and for removing a home's copy. It lives across Robolectric tests. */
internal val pageWriter = HaPageStorage::class.java.getDeclaredField("writes").apply { isAccessible = true }
    .get(null) as ExecutorService

/** Where the writer hung, once nothing could free it: it's the whole process's, so later tests fail at once instead of waiting too. */
@Volatile private var hung: String? = null

/**
 * Finish the edits before Robolectric resets QueuedWork (#5195). Seeing the value in memory isn't enough: in a test apply() waits
 * for Android's disk queue (ShadowSharedPreferences; on a device it never does). A write that a reset between two tests throws
 * away at that moment never ends, and the writer waited for it for the rest of the process. That one is set free here. A writer
 * that hangs on anything else says where, and who has what it waits for.
 */
internal fun finishPageWrites() {
    hung?.let { throw AssertionError("The page storage's writer has hung since an earlier test:\n$it") }
    val done = pageWriter.submit {}
    repeat(SECONDS) { n ->
        try {
            done.get(1, TimeUnit.SECONDS)
            return
        } catch (_: TimeoutException) {
            if (n >= SLOW_SECONDS) freeWriter() // before that the queue may just be slow
        }
    }
    throw AssertionError("The page storage's writer hangs:\n${threads().also { hung = it }}")
}

/** Ends the writer's wait for a write that is gone. Android's own code takes the interrupt as its end. */
private fun freeWriter() = Thread.getAllStackTraces().forEach { (t, frames) ->
    if (t.name == WRITER && frames.any { it.className == "android.app.QueuedWork" && it.methodName.endsWith("waitToFinish") }) t.interrupt()
}

/** The writer first, then every thread that has a lock or is in our code. */
private fun threads(): String = ManagementFactory.getThreadMXBean().dumpAllThreads(true, true)
    .filter { t -> t.threadName == WRITER || t.lockedMonitors.isNotEmpty() || t.stackTrace.any { it.className.startsWith("dev.glassworks") } }
    .sortedByDescending { it.threadName == WRITER }
    .joinToString("\n") { t ->
        "\"${t.threadName}\" ${t.threadState}" + (t.lockName?.let { " on $it" } ?: "") + (t.lockOwnerName?.let { ", which \"$it\" has" } ?: "") +
            t.stackTrace.filter { !it.className.startsWith("java.lang.invoke.") }.take(FRAMES).joinToString("") { "\n    at $it" }
    }

private const val WRITER = "ha-page-storage"
private const val SECONDS = 30
private const val SLOW_SECONDS = 2
private const val FRAMES = 30

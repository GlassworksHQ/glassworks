/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.Process
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The image loader's threads ([VitroCardContext]'s pictures, SVG icons and REST answers): [THREADS] of them, the bound
 * on how many bodies are buffered and decoded at once, spool retries included (#1846: a retry on a thread of its own
 * decoded beside all three, a fourth picture's memory on a 2 GB panel). A spool waiter's retry goes to the front of the
 * queue ([runFirst]): it runs on the next thread that frees, not behind every picture a cold dashboard queued.
 */
internal object ImagePool {
    const val THREADS = 3

    /** How many of them pictures read for a box may take. */
    const val LARGE = THREADS - 1

    private val queue = LinkedBlockingDeque<Runnable>()

    /**
     * Its threads all started up front: a task [runFirst] puts straight on the queue needs a thread already waiting on
     * it (one that dies of an exception is replaced, as the pool replaces any).
     */
    val executor: ExecutorService =
        ThreadPoolExecutor(THREADS, THREADS, 0L, TimeUnit.MILLISECONDS, queue) { worker ->
            Thread({
                // Yield a single nice level to drawing. The first visible pictures share these workers too.
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT + Process.THREAD_PRIORITY_LESS_FAVORABLE)
                } catch (_: SecurityException) {
                    // A restricted process must still be able to load pictures.
                }
                worker.run()
            }, "vitro-img").apply { isDaemon = true }
        }.apply { prestartAllCoreThreads() }

    private val largeWaiting = java.util.ArrayDeque<Runnable>()
    private var largeRunning = 0

    /**
     * Runs [task], which reads a picture for its box, on the pool when fewer than [LARGE] of them do. They're decoded one at a time
     * ([ImageBody]) and wait for each other, and a page of photos would have every thread wait: the last one is for the small pictures.
     */
    fun executeLarge(task: Runnable) {
        synchronized(largeWaiting) {
            if (largeRunning == LARGE) { largeWaiting.add(task); return }
            largeRunning++
        }
        runLarge(task)
    }

    /** [executeLarge] for a picture read for a sized box, else the pool itself. */
    fun forBox(box: PictureBox?): java.util.concurrent.Executor =
        if (box == null || box.width <= 0) executor else java.util.concurrent.Executor(::executeLarge)

    private fun runLarge(task: Runnable): Unit = executor.execute {
        try {
            task.run()
        } finally {
            synchronized(largeWaiting) { largeWaiting.poll().also { if (it == null) largeRunning-- } }?.let(::runLarge)
        }
    }

    /** True only if [task] was removed before any worker took it. Its caller must finish the load. */
    fun remove(task: Runnable): Boolean = queue.remove(task)

    /** Runs [task] on the pool ahead of everything queued: the next thread that frees takes it. */
    fun runFirst(task: Runnable) {
        queue.offerFirst(task)
    }
}

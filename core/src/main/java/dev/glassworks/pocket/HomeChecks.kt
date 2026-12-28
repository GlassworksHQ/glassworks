/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.glassworks.auth.HaAuth
import dev.glassworks.discovery.HaUrls
import dev.glassworks.pocket.HomeReach.Way
import dev.glassworks.pocket.setup.TypedAddress
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Checks the public Home Assistant manifest at already eligible origins, in parallel. An answer
 * is a hint about reachability only. It can never verify a new address, a sign-in or a network.
 *
 * One deadline covers the entire list. The preferred address gets a short head start, so a working
 * local address normally wins but a dead one doesn't make the phone wait for a page load.
 */
internal class HomeChecks(
    private val routes: List<Way.At>,
    private val ordered: Boolean,
    private val check: (Way.At, Int) -> Boolean,
    private val executor: Executor = pool,
    private val done: (Way.At?) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val jobs = mutableListOf<FutureTask<Unit>>()
    private val answers = arrayOfNulls<Boolean>(routes.size)
    private val started = SystemClock.uptimeMillis()
    private var grace = HEAD_START_MS
    @Volatile private var ended = false

    fun start() {
        main.postDelayed(decide, TIMEOUT_MS)
        for ((index, route) in routes.withIndex()) {
            val job = FutureTask<Unit> {
                val left = (TIMEOUT_MS - elapsed()).toInt()
                if (ended || left <= 0) return@FutureTask
                // Reserve time for the checks still queued behind these workers. Fast failures give
                // their unused time back to the next group, always within the original deadline.
                val groupsLeft = (routes.lastIndex / WORKERS) - (index / WORKERS) + 1
                val budget = (left / groupsLeft).coerceAtLeast(1)
                val up = runCatching { check(route, budget) }.getOrDefault(false)
                if (!ended) main.post {
                    if (ended) return@post
                    answers[index] = up
                    if (up && !near(route)) grace = minOf(grace, elapsed() + LOCAL_GRACE_MS)
                    decide.run()
                }
            }
            jobs += job
            executor.execute(job)
        }
    }

    fun cancel() {
        ended = true
        main.removeCallbacks(decide)
        jobs.forEach { it.cancel(true) }
        jobs.clear()
    }

    private fun elapsed() = SystemClock.uptimeMillis() - started

    private val decide = Runnable { decideNow() }

    private fun decideNow() {
        if (ended) return
        val now = elapsed()
        val best = answers.indexOfFirst { it == true }
        if (best < 0) {
            if (now < TIMEOUT_MS && answers.any { it == null }) return
        } else {
            val waiting = (0 until best).filter { answers[it] == null && (ordered || kind(routes[it]) != kind(routes[best])) }
            val until = if (waiting.all { near(routes[it]) }) grace else HEAD_START_MS
            if (waiting.isNotEmpty() && now < until) {
                main.removeCallbacks(decide)
                main.postDelayed(decide, until - now)
                return
            }
        }
        cancel()
        done(routes.getOrNull(best))
    }

    companion object {
        // As in T3 Code, a LAN gets 100 ms after the first remote answer, within a shared 500 ms.
        private const val HEAD_START_MS = 500L
        private const val LOCAL_GRACE_MS = 100L
        private const val TIMEOUT_MS = 2_500L
        private const val WORKERS = 4
        private val pool = ThreadPoolExecutor(WORKERS, WORKERS, 15L, TimeUnit.SECONDS, LinkedBlockingQueue()) { work ->
            Thread(work, "pocket-address").apply { isDaemon = true }
        }.apply { allowCoreThreadTimeOut(true) }

        private fun near(route: Way.At) = route.home && !HomeFacts.tailnet(TypedAddress.shown(route.url))

        private fun kind(route: Way.At) = when {
            near(route) -> 0
            HomeFacts.tailnet(TypedAddress.shown(route.url)) -> 1
            else -> 2
        }

        fun manifest(context: Context, homes: Homes, id: String, net: HomeNetwork, at: Way.At, ms: Int): Boolean {
            val connection = HomeConnection(context, at.url, net, preferred = true) {
                !Thread.currentThread().isInterrupted && homes.current?.let { h ->
                    h.id == id && HomeReach.mayCarry(h, at.url, HomeReach.seen(h, net), homes.reach(h))
                } == true
            }
            connection.check()
            val (status, body) = HaAuth.http.on(connection).getWithin(at.url + "/manifest.json", 32 * 1024, ms)
            return HaUrls.looksLikeHaManifest(status, body)
        }
    }
}

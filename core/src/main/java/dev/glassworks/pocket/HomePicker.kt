/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.content.Context
import android.os.SystemClock
import dev.glassworks.auth.HaAuth
import dev.glassworks.pocket.HomeReach.Way

/**
 * One selection at a time, owned by the open page. A network transition, edit or sign-in can
 * invalidate all the replies. In particular, a result never follows the user to another home.
 */
internal class HomePicker(context: Context) {
    private val app = context.applicationContext
    private var checks: HomeChecks? = null
    private var stopProof: (() -> Unit)? = null
    val busy get() = checks != null || stopProof != null

    fun cancel() {
        checks?.cancel()
        checks = null
        stopProof?.invoke()
        stopProof = null
    }

    /** A single usable address opens immediately. Give a working fallback a head start on a fresh load. */
    fun opening(homes: Homes, home: Home, ready: () -> Unit): Boolean {
        val net = HomeNetwork.now(app)
        if (net.active == null || !net.any) return false
        val options = HomeReach.options(homes, home, net)
        if (options.size < 2) return false
        val last = HomeReach.preferred(homes, home, net)
        val order = if (last == null) options else listOf(last) + (options - last)
        select(homes, home, net, order, ordered = last != null || home.baseIndex != null) { current, best ->
            // A proxy may block the public manifest. In that case the dashboard still gets a try.
            if (best != null) HomeReach.prefer(homes, current, net, best)
            ready()
        }
        return true
    }

    // A public page can answer while the dashboard socket stays down. Don't keep switching
    // between two such addresses. Retry sooner on a new connection or after an edit.
    private data class On(val id: String, val network: HomeNetwork, val routes: List<HomeRoute>)
    private var on: On? = null
    private val lostUntil = mutableMapOf<String, Long>()

    /** Revalidate and switch only when the activity is ready to close the previous page. */
    fun interface Replacement { fun select(): Boolean }

    /**
     * Leave the current page up while another address is checked. If the connection is still live,
     * only a higher priority address with a fresh same-home proof can take its place.
     */
    fun beside(
        homes: Homes, home: Home, url: String, lost: Boolean,
        stillWanted: () -> Boolean, done: (Replacement?) -> Unit,
    ) {
        val net = HomeNetwork.now(app)
        if (!net.any || net.active == null) return
        val all = HomeReach.candidates(home, homes.reach(home), HomeReach.seen(home, net))
        val here = all.firstOrNull { it.url == url } ?: return
        val candidates = if (lost) all - here else all.takeWhile { it != here }
        if (candidates.isEmpty()) return
        val connection = On(home.id, net, home.routes)
        if (connection != on) {
            lostUntil.clear()
            on = connection
        }

        fun valid(): Boolean = stillWanted() && HomeNetwork.now(app) == net &&
            homes.current?.let { it.id == home.id && it.routes == home.routes } == true

        fun tryNext(options: List<Way.At>) {
            if (options.isEmpty()) return done(null)
            select(homes, home, net, options) { _, best ->
                if (best == null || !valid()) return@select done(null)
                fun finish(ok: Boolean) {
                    stopProof = null
                    if (!valid()) return done(null)
                    // A manifest alone can't displace a working dashboard. A lower priority
                    // address may still be better than the one in use.
                    if (!ok) return tryNext(options - best)
                    done(Replacement {
                        val h = homes.current ?: return@Replacement false
                        if (!valid() || !HomeReach.allowed(app, homes, h, best.url)) return@Replacement false
                        // This fresh answer can come from a route that failed before the current page drew.
                        HomeReach.retry()
                        if (lost) {
                            lostUntil[url] = SystemClock.elapsedRealtime() + RECHECK_MS
                            HomeReach.silent(app, homes, h)
                        }
                        HomeReach.prefer(homes, h, net, best)
                        true
                    })
                }
                if (lost) finish(true) else stopProof = HaAuth.checkReplacement(home.id, best, ::finish)
            }
        }
        val now = SystemClock.elapsedRealtime()
        tryNext(candidates.filter { (lostUntil[it.url] ?: 0) <= now })
    }

    companion object {
        const val RECHECK_MS = 60_000L
    }

    private fun select(
        homes: Homes, home: Home, net: HomeNetwork, options: List<Way.At>,
        ordered: Boolean = home.baseIndex != null,
        ready: (Home, Way.At?) -> Unit,
    ) {
        cancel()
        checks = HomeChecks(options, ordered, { at, ms ->
            HomeChecks.manifest(app, homes, home.id, net, at, ms)
        }) { best ->
            checks = null
            val current = homes.current ?: return@HomeChecks
            if (current.id != home.id) return@HomeChecks
            val valid = current.routes == home.routes && HomeNetwork.now(app) == net
            ready(current, best?.takeIf { valid && HomeReach.allowed(app, homes, current, it.url) })
        }.also { it.start() }
    }
}

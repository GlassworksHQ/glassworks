/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.edge

import android.content.Context
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.widget.FrameLayout

/**
 * The one layer that lights the screen's edge for the panes (the edge-light rules, rule 3): the timers' beam and their
 * last 10 s and Done, and the audio halo. Each light is a view of baked strips the pane hands over ([add]); the pane
 * then says what it claims ([claim]), and this layer works out who yields ([EdgeClaims]) and tells each light.
 *
 * It's also where the things at the bottom of the screen meet: the timers publish where their dock sits ([dockBounds]),
 * the voice overlay says when Spark shows ([spark]), and the audio halo listens to both ([addListener]), to keep its
 * tab clear of the timers and to close its sheet on a wake word or a Timer done.
 *
 * At 11 dp: over the video layer (10), under the halo's tab (11.5), the timer pills (12), notifications (14) and voice
 * (16). It takes no touches. Main thread.
 */
class EdgeLights(context: Context) : FrameLayout(context) {

    /** A light this layer hosts: its view, and whether it yields now (it fades out, and back when the stretch is free). */
    interface Light {
        val view: View
        var yielded: Boolean
    }

    private val lights = LinkedHashMap<String, Light>()
    private val claims = LinkedHashMap<String, EdgeClaims.Entry>()
    private val listeners = ArrayList<() -> Unit>()
    private var seq = 0L

    /** Whether Spark, the voice assistant's edge glow (or its orb), shows: every light here yields meanwhile. */
    var sparkShowing = false
        private set

    /** Where the timers sit on the dashboard, in this layer's coordinates (the screen's), or null when none show. */
    var dockBounds: RectF? = null
        set(v) {
            if (v == field) return
            field = v?.let(::RectF)
            changed()
        }

    init {
        elevation = ELEVATION_DP * resources.displayMetrics.density
        clipChildren = false
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        outlineProvider = null // a full-screen layer: no shadow
    }

    /** Told where a control of the panes lies over the page's bottom edge, in the window's px, or null once none does ([cover]). */
    var onCover: (Rect?) -> Unit = {}
    private val covers = LinkedHashMap<String, RectF>()
    private var covered: Rect? = null
    private val uncover = Runnable { report() }

    /**
     * [owner]'s control on the bottom edge (the halo's tab) takes touches at [area], in this layer's coordinates, or null
     * when it has none. The page hears that it's gone [UNCOVER_MS] later: until then a next track may bring it back,
     * and nothing else changes when that is.
     */
    fun cover(owner: String, area: RectF?) {
        if (area == null && owner !in covers) return
        if (area == null) covers.remove(owner) else covers[owner] = RectF(area)
        removeCallbacks(uncover)
        if (covers.isEmpty()) { if (covered != null) postDelayed(uncover, UNCOVER_MS) } else report()
    }

    private fun report() {
        val now = covers.values.lastOrNull()?.let { r ->
            val at = IntArray(2).also(::getLocationInWindow)
            Rect().also(r::roundOut).apply { offset(at[0], at[1]) }
        }
        if (now == covered) return
        covered = now
        onCover(now)
    }

    /** Hosts [light] for [owner] (one each), full screen. */
    fun add(owner: String, light: Light) {
        remove(owner)
        lights[owner] = light
        (light.view.parent as? android.view.ViewGroup)?.removeView(light.view)
        addView(light.view, LayoutParams(-1, -1))
        apply()
    }

    fun remove(owner: String) {
        if (owner in covers) cover(owner, null)
        val l = lights.remove(owner) ?: return
        claims.remove(owner)
        removeView(l.view)
        apply()
        changed()
    }

    /** [owner]'s claim now, or null when its light is out. A tick that keeps the same claim changes nothing. */
    fun claim(owner: String, claim: EdgeClaim?) {
        val before = claims[owner]
        if (claim == null) {
            if (before == null) return
            claims.remove(owner)
        } else {
            if (before?.claim == claim) return
            claims[owner] = EdgeClaims.Entry(owner, claim, ++seq)
        }
        apply()
        changed()
    }

    /** The claim [owner] holds now. */
    fun claimOf(owner: String): EdgeClaim? = claims[owner]?.claim

    /** Spark showed or went. */
    fun spark(showing: Boolean) {
        if (showing == sparkShowing) return
        sparkShowing = showing
        apply()
        changed()
    }

    /** Whether a timer's Done shows, whatever lights the edge (in Orb mode nothing does): set by the timers. */
    private var doneShowing = false

    /** A timer's Done showed or went: the timers say so here even when their light claims nothing (Orb mode). */
    fun done(showing: Boolean) {
        if (showing == doneShowing) return
        doneShowing = showing
        changed()
    }

    /** Whether a timer's Done shows now: the halo hides its tab and closes its sheet. */
    val timerDone: Boolean get() = doneShowing || claims.values.any { it.claim.rank == Rank.TIMER_DONE }

    /** Whether [owner]'s light yields now. */
    fun yields(owner: String): Boolean = owner in lights && (sparkShowing || owner in EdgeClaims.yielding(claims.values, false))

    /** Hears every change here: a claim, Spark, the timers' dock. Main thread. */
    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    private fun apply() {
        val out = EdgeClaims.yielding(claims.values, sparkShowing)
        for ((owner, light) in lights) light.yielded = sparkShowing || owner in out
    }

    private fun changed() {
        for (l in listeners.toList()) l()
    }

    override fun hasOverlappingRendering() = false

    companion object {
        const val ELEVATION_DP = 11f
        const val UNCOVER_MS = 3_000L
    }
}

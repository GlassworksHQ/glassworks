/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.edge

import android.content.Context
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout

/**
 * Shared edge state. Timers publish their dock and Done state, Assist reports when it shows,
 * and audio controls listen so they can move aside or close. The dashboard hears where a
 * control takes touches through [cover]. Audio never claims a light.
 *
 * At 11 dp: over the video layer (10), under the audio controls (11.5), the timer pills (12), notifications (14) and voice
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

    /** Every light here yields while the voice overlay is visible. */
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

    /** Sibling overlay in the same screen coordinates. Its cards can change size after an image arrives. */
    var quietLayer: ViewGroup? = null
    private var occupied = emptyList<Rect>()
    private val layoutChanged = ViewTreeObserver.OnGlobalLayoutListener {
        val layer = quietLayer
        if (layer != null && layer.isShown) {
            val next = ArrayList<Rect>()
            collectCards(layer, next)
            if (next != occupied) { occupied = next; changed() }
        } else if (occupied.isNotEmpty()) {
            occupied = emptyList()
            changed()
        }
    }

    // Ignore empty full-screen hosts. Their bounded children are the controls that need space.
    private fun collectCards(host: ViewGroup, out: MutableList<Rect>) {
        for (i in 0 until host.childCount) {
            val child = host.getChildAt(i)
            if (child.visibility != VISIBLE || child.width <= 0 || child.height <= 0) continue
            if (child is ViewGroup && child.width == width && child.height == height) collectCards(child, out)
            else out += Rect(child.left, child.top, child.right, child.bottom)
        }
    }

    internal fun occupied(left: Int, top: Int, right: Int, bottom: Int): Boolean =
        occupied.any { it.intersects(left, top, right, bottom) }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnGlobalLayoutListener(layoutChanged)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnGlobalLayoutListener(layoutChanged)
        super.onDetachedFromWindow()
    }

    /** Told where a control of the panes lies over the page's bottom edge, in the window's px, or null once none does ([cover]). */
    var onCover: (Rect?) -> Unit = {}
    // Unlike the touch covers, the visible audio surfaces include non-interactive previews on the Mirror.
    internal val audioPanels = ArrayList<View>()

    internal fun aboveAudio(bottom: Int, gap: Int): Int {
        var limit = bottom
        for (i in audioPanels.indices) {
            val panel = audioPanels[i]
            if (panel.isShown) limit = minOf(limit, panel.top - gap)
        }
        return limit
    }

    private val covers = LinkedHashMap<String, RectF>()
    private var covered: Rect? = null
    private val uncover = Runnable { report() }

    /**
     * [owner]'s control on the bottom edge takes touches at [area], in this layer's coordinates, or null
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

    /** Whether a timer's Done shows: set by the timers, yielding every edge light and closing the audio card. */
    private var doneShowing = false

    /** A timer's Done showed or went. */
    fun done(showing: Boolean) {
        if (showing == doneShowing) return
        doneShowing = showing
        apply()
        changed()
    }

    /** Whether a timer's Done shows now: the audio controls step aside. */
    val timerDone: Boolean get() = doneShowing

    /** Whether [owner]'s light yields now. */
    fun yields(owner: String): Boolean = owner in lights && (sparkShowing || doneShowing || owner in EdgeClaims.yielding(claims.values, false))

    /** Hears every change here: a claim, Spark, the timers' dock. Main thread. */
    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    private fun apply() {
        val suppressed = sparkShowing || doneShowing
        val out = EdgeClaims.yielding(claims.values, suppressed)
        for ((owner, light) in lights) light.yielded = suppressed || owner in out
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

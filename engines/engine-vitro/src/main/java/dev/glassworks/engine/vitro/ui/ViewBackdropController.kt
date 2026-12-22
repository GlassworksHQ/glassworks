/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import android.view.ViewGroup
import android.widget.ScrollView
import dev.glassworks.engine.vitro.theme.CssBackground
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeBackground
import dev.glassworks.engine.vitro.theme.ViewImageBackground
import kotlin.math.hypot
import kotlin.math.max

/**
 * Owns the active view's backdrop for [VitroView] (#3360):
 * - Solid colors stay on [VitroView]'s root with [VitroView.backdrop] hidden and unlayered (#1549).
 * - Gradients and `attachment: fixed` image backgrounds paint onto [VitroView.backdrop] with a hardware layer so
 *   scrolling the view's [ScrollView] never redraws the backdrop bitmap.
 * - `attachment: scroll` image backgrounds (HA's default for object-form and CSS `url()` backgrounds) paint onto the
 *   shown view's scrollable content container so the image scrolls with the cards, matching `hui-view-background`.
 * - At most one decoded view background bitmap is kept at a time (for the currently shown view); switching views,
 *   resetting the server, or detaching from the window immediately releases the previous view's drawable and any
 *   entity/connection watchers.
 */
internal class ViewBackdropController(private val host: VitroView) {
    private var generation = 0
    private var activeScrollTarget: View? = null
    private var entityUnsub: (() -> Unit)? = null
    private var connUnsub: (() -> Unit)? = null
    private var lastTheme: ResolvedTheme? = null
    private var releasedOnDetach = false

    /** The last [ViewBackgroundDrawable] currently painted (either fixed or scrolling). Tests. */
    internal var activeImageDrawableForTests: ViewBackgroundDrawable? = null
        private set

    fun clear() {
        lastTheme = null
        releasedOnDetach = false
        releaseResources()
    }

    /** Drops decoded bitmap and watchers when [host] detaches from its window, while remembering [lastTheme] for [reattach]. */
    fun releaseForDetach() {
        releasedOnDetach = lastTheme != null
        releaseResources()
    }

    /** Restores the backdrop if [host] was detached and later reattached to a window. */
    fun reattach() {
        if (!releasedOnDetach) return
        val theme = lastTheme ?: return
        releasedOnDetach = false
        apply(theme, host.viewCache[host.currentViewIndex])
    }

    private fun releaseResources() {
        generation++
        dropWatchers()
        clearScrollTarget()
        activeImageDrawableForTests = null
        host.backdrop.background = null
        host.backdrop.visibility = GONE
        host.backdrop.setLayerType(View.LAYER_TYPE_NONE, null)
    }

    /**
     * Applies [theme]'s backdrop for the shown view [viewRoot] (null during initial state waits or theme-only preview).
     * When [viewRoot] arrives after a theme-only [apply], calling [apply] again binds scroll-attached backgrounds to
     * [viewRoot]'s scrollable content container without re-decoding if the same image is already shown.
     */
    fun apply(theme: ResolvedTheme, viewRoot: View? = null) {
        val gen = ++generation
        lastTheme = theme
        releasedOnDetach = false
        dropWatchers()
        clearScrollTarget()
        activeImageDrawableForTests = null

        fun setFixedPicture(d: Drawable) {
            host.background = null
            host.backdrop.background = d
            host.backdrop.visibility = VISIBLE
            host.backdrop.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }

        fun setFlatColor(c: Int) {
            host.backdrop.background = null
            host.backdrop.visibility = GONE
            host.backdrop.setLayerType(View.LAYER_TYPE_NONE, null)
            host.setBackgroundColor(c)
        }

        when (val bg = theme.background) {
            is ThemeBackground.Solid -> setFlatColor(bg.color)
            is ThemeBackground.LinearGradient -> setFixedPicture(
                CssBackgroundDrawable(
                    CssBackground(listOf(CssBackground.Linear(bg.angleDeg, bg.stops ?: bg.colors.map { CssBackground.Stop(it, null, null) })), null),
                    host.dp,
                ),
            )
            is ThemeBackground.RadialGradient -> setFixedPicture(RadialBackdrop(bg.colors))
            is ThemeBackground.Layers -> setFixedPicture(CssBackgroundDrawable(bg.css, host.dp))
            is ThemeBackground.ImageUrl -> {
                setFlatColor(bg.fallbackColor)
                val style = bg.style
                val scrollTarget = if (style.fixed) null else scrollTargetOf(viewRoot)
                // If a scroll-attached background is requested before the view tree exists, wait until renderView
                // calls apply(theme, viewRoot) with the built view.
                if (!style.fixed && viewRoot != null && scrollTarget == null) return
                val ctx = host.cardContext(theme, viewIndex = -1) ?: return
                loadAndPaint(ctx, style, gen, scrollTarget, ::setFixedPicture)
            }
        }
    }

    private fun loadAndPaint(
        ctx: VitroCardContext,
        style: ViewImageBackground,
        gen: Int,
        scrollTarget: View?,
        setFixedPicture: (Drawable) -> Unit,
    ) {
        val targetDim = targetDecodeDim()
        var loaded = false
        var lastEntityUrl: String? = null

        fun startLoad() {
            if (gen != generation) return
            MediaSourceResolver.loadDirect(ctx, style.image, maxDim = targetDim, fullColor = true) { decoded ->
                if (gen != generation) return@loadDirect
                if (decoded == null) return@loadDirect
                loaded = true
                val drawable = ViewBackgroundDrawable(decoded.bitmap, style, host.dp, decoded.naturalWidth, decoded.naturalHeight)
                activeImageDrawableForTests = drawable
                if (style.fixed || scrollTarget == null) {
                    setFixedPicture(drawable)
                } else {
                    clearScrollTarget()
                    activeScrollTarget = scrollTarget
                    scrollTarget.background = drawable
                }
            }
        }

        // HA's hui-view-background observes `image.*` entity updates for `media-source://image/image.<id>`.
        val eid = MediaSourceResolver.imageEntityId(style.image)
        if (eid != null) {
            lastEntityUrl = MediaSourceResolver.imageEntityUrl(eid, ctx.store[eid])
            entityUnsub = ctx.store.subscribe(eid) { s ->
                ctx.main.post {
                    if (gen != generation) return@post
                    val nextUrl = MediaSourceResolver.imageEntityUrl(eid, s)
                    if (nextUrl != null && nextUrl != lastEntityUrl) {
                        lastEntityUrl = nextUrl
                        startLoad()
                    }
                }
            }
        } else if (MediaSourceResolver.isMediaSource(style.image)) {
            // Re-resolve after a connection drop/reconnect if the image didn't load yet (or signed URL expired).
            var wasDisconnected = !ctx.haConnected()
            connUnsub = ctx.watchConnection { connected ->
                ctx.main.post {
                    if (gen != generation) return@post
                    if (!connected) {
                        wasDisconnected = true
                    } else if (wasDisconnected || !loaded) {
                        wasDisconnected = false
                        MediaSourceResolver.invalidate(ctx, style.image)
                        startLoad()
                    }
                }
            }
        }
        startLoad()
    }

    /** Decode target dimension in device px: screen/view long edge, bounded to [MIN_DECODE_DIM]..[MAX_DECODE_DIM]. */
    internal fun targetDecodeDim(): Int {
        val vw = host.width
        val vh = host.height
        val longest = if (vw > 0 && vh > 0) {
            max(vw, vh)
        } else {
            val dm = host.resources.displayMetrics
            max(dm.widthPixels, dm.heightPixels)
        }
        return longest.coerceIn(MIN_DECODE_DIM, MAX_DECODE_DIM)
    }

    private fun scrollTargetOf(viewRoot: View?): View? = when (viewRoot) {
        null -> null
        is SubviewFrame -> scrollChild(viewRoot.scroll)
        is ScrollView -> scrollChild(viewRoot)
        is ViewGroup -> (viewRoot.getChildAt(1) as? ScrollView)?.let(::scrollChild) ?: viewRoot
        else -> viewRoot
    }

    /**
     * Returns the scrollable content container when [scroll] fills the viewport (so its background covers the full
     * screen and scrolls with content); returns null for non-fill-viewport panel scrollers so [host.backdrop] covers
     * the full viewport instead of stopping under a short panel card.
     */
    private fun scrollChild(scroll: ScrollView): View? =
        if (scroll.isFillViewport) scroll.getChildAt(0) ?: scroll else null

    private fun clearScrollTarget() {
        activeScrollTarget?.background = null
        activeScrollTarget = null
    }

    private fun dropWatchers() {
        entityUnsub?.invoke()
        entityUnsub = null
        connUnsub?.invoke()
        connUnsub = null
    }

    companion object {
        private const val MIN_DECODE_DIM = VitroCardContext.MAX_IMAGE_DIM
        private const val MAX_DECODE_DIM = 2048
    }
}

/** Radial backdrop whose radius follows its bounds, reaching the farthest corner like CSS `radial-gradient`. */
private class RadialBackdrop(colors: IntArray) : GradientDrawable(Orientation.TOP_BOTTOM, colors) {
    init {
        gradientType = RADIAL_GRADIENT
        setGradientCenter(0.5f, 0.5f)
    }

    override fun onBoundsChange(r: Rect) {
        gradientRadius = (hypot(r.width().toFloat(), r.height().toFloat()) / 2f).coerceAtLeast(1f)
        super.onBoundsChange(r)
    }
}

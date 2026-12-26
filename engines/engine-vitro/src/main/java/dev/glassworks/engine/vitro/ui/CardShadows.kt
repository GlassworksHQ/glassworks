/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.IslandSpill
import dev.glassworks.engine.vitro.cards.SwipeCardView
import kotlin.math.ceil
import kotlin.math.round
import kotlin.math.sqrt

/**
 * The shadows of a view's cards, drawn on what the cards stand on instead of by each card ([Ground]): the content that scrolls, or a
 * section with a color of its own. Nothing between a card and its ground cuts its shadow (#4386), and the card is one like any other
 * again, with its layer ([cacheCardAsLayer]): with shadows of their own, a Shelly Wall Display XL drew every card anew in every frame
 * and skipped 30 % of them, against 6 % this way. A scroll draws none of them again, as they're in what scrolls.
 *
 * As in CSS, a card's shadow lies over the cards before it, content and all ([Ground.over]), and under those after it. What's under a
 * card with a theme's glass is left out: there it would be blurred ([CardGlass]).
 *
 * A card keeps its own shadow where it's on another card, in something that scrolls or swipes inside the view, or overlaps a card
 * before it, and where Android has no such shadow ([BoxShadows.shows]). Main thread.
 */
internal class CardShadows(private val host: VitroView) : ViewTreeObserver.OnPreDrawListener, ViewTreeObserver.OnGlobalLayoutListener {
    /** The grounds of each built view, a kept one's too: it's left as it is while another view shows. */
    private val views = HashMap<View, List<Ground>>()
    private var seen = -1
    private var laidOut = true

    fun attach() {
        host.viewTreeObserver.addOnPreDrawListener(this)
        host.viewTreeObserver.addOnGlobalLayoutListener(this)
        laidOut = true
    }

    fun detach() {
        host.viewTreeObserver.removeOnPreDrawListener(this)
        host.viewTreeObserver.removeOnGlobalLayoutListener(this)
    }

    override fun onGlobalLayout() { laidOut = true }

    override fun onPreDraw(): Boolean {
        val content = host.contentHost
        val again = laidOut || seen != IslandSpill.epoch
        if (again) {
            laidOut = false
            seen = IslandSpill.epoch
            views.keys.retainAll { it.parent === content }
        }
        for (i in 0 until content.childCount) {
            val view = content.getChildAt(i)
            if (view.visibility != View.VISIBLE) continue
            if (again || view !in views) find(view)
            views[view]?.forEach { it.follow() }
        }
        return true
    }

    private fun find(view: View) {
        val had = views[view].orEmpty().associateBy { it.view }
        val now = LinkedHashMap<View, ArrayList<CardSurface>>()
        walk(view, view, now)
        val grounds = now.map { (v, cards) -> (had[v] ?: Ground(v)).also { it.hold(cards) } }
        for ((v, ground) in had) if (v !in now) ground.hold(emptyList())
        views[view] = grounds
    }

    private fun walk(v: View, ground: View, into: MutableMap<View, ArrayList<CardSurface>>) {
        if (v is CardSurface && v.background != null) {
            into.getOrPut(ground) { ArrayList() } += v
            return // what's on it keeps its own
        }
        val scrolls = v is ScrollView || v is HorizontalScrollView || v is SwipeCardView
        // Only the view's own scroller: a shadow in another one ends at its edge.
        if (v !is ViewGroup || scrolls && (v !is ScrollView || ground.parent is ScrollView)) return
        val on = if (v !is CardSurface && v.groundBackground.let { it != null && (it as? ColorDrawable)?.color != Color.TRANSPARENT }) v else ground
        for (i in 0 until v.childCount) v.getChildAt(i).let { walk(it, if (v is ScrollView) it else on, into) }
    }

    /** One card on its [Ground], and where it was when the ground was last drawn. */
    private class Piece(val card: CardSurface) {
        /** The surface whose shadow the ground draws, or null: the card draws its own, if any. */
        var surface: HaCardDrawable? = null

        /** Android's own shadow, which an opaque card has otherwise. */
        private var elevation = 0f
        val box = RectF()
        private val before = RectF()

        /** Set while the card, or what holds it, is moved, turned or scaled: [box] is untouched by it. */
        var matrix: Matrix? = null
        var alpha = 1f
        var shown = false
        var glass = false
        private var shadows: BoxShadows? = null

        /** It overlaps a card before it: what of its shadow lies on that one isn't worked out, so it draws its own. */
        var overlaps = false

        /** Drawn by the ground now, and where it would be without a [matrix]. */
        val straight: Boolean get() = surface != null && shown && matrix == null

        /** Where the card is on [ground] and whether its shadow is drawn there. True when that changed. Runs before every frame: it makes nothing. */
        fun follow(ground: View): Boolean {
            before.set(box)
            val hadSurface = surface
            val hadShadows = shadows
            val hadMatrix = matrix
            val hadAlpha = alpha
            val wasShown = shown
            val wasGlass = glass
            val s = card.background as? HaCardDrawable
            val casts = s != null && (s.shadowElsewhere || s.drawsShadow || card.elevation > 0f) && s.canCast
            if (!casts || overlaps) giveBack() else if (surface !== s || !s!!.shadowElsewhere) take(s!!)
            shadows = s?.boxShadows
            place(ground)
            if (s != null) alpha *= s.alpha / 255f
            glass = s?.fillElsewhere == true
            return hadSurface !== surface || hadShadows !== shadows || hadMatrix != matrix || hadAlpha != alpha || wasShown != shown || wasGlass != glass || before != box
        }

        private fun take(s: HaCardDrawable) {
            surface = s
            elevation = card.elevation
            s.shadowElsewhere = true
            card.elevation = 0f
            card.layerHostSpillChanged()
            card.invalidate()
        }

        /** The card's shape in a few rectangles: with its whole [box], a neighbor's shadow would be missing beside its round corners. */
        fun rounded(): List<RectF> {
            val r = minOf((card.background as? HaCardDrawable)?.glassRadius ?: 0f, box.height() / 2f, box.width() / 2f)
            if (r < 1f) return listOf(box)
            val rows = ArrayList<RectF>(2 * STEPS + 1)
            rows += RectF(box.left, box.top + ceil(r), box.right, box.bottom - ceil(r))
            for (i in 0 until STEPS) {
                val (from, to) = round(ceil(r) * i / STEPS) to round(ceil(r) * (i + 1) / STEPS)
                val up = r - (from + to) / 2f
                val inset = round(r - sqrt((r * r - up * up).coerceAtLeast(0f)))
                rows += RectF(box.left + inset, box.top + from, box.right - inset, box.top + to)
                rows += RectF(box.left + inset, box.bottom - to, box.right - inset, box.bottom - from)
            }
            return rows.filterNot { it.isEmpty }
        }

        fun giveBack() {
            val s = surface ?: return
            surface = null
            // Another surface came with a shadow of its own ([castShadow]).
            if (card.background !== s || !s.shadowElsewhere) return
            s.shadowElsewhere = false
            if (!s.drawsShadow) card.elevation = elevation
            card.layerHostSpillChanged()
            card.invalidate()
        }

        private fun place(ground: View) {
            val s = surface
            // The surface's own bounds are set as it's drawn, a frame too late.
            box.set(0f, 0f, card.width.toFloat(), (card.height - (s?.bottomInset ?: 0)).toFloat())
            alpha = 1f
            shown = !box.isEmpty
            matrix = null
            var x = 0f
            var y = 0f
            var v: View = card
            while (v !== ground) {
                if (v.visibility != View.VISIBLE) shown = false
                alpha *= v.alpha
                val parent = v.parent as? ViewGroup ?: run { shown = false; return }
                val dx = (v.left - parent.scrollX).toFloat()
                val dy = (v.top - parent.scrollY).toFloat()
                if (matrix != null || !v.matrix.isIdentity) {
                    matrix = (matrix ?: Matrix().apply { setTranslate(x, y) }).apply { postConcat(v.matrix); postTranslate(dx, dy) }
                }
                x += dx
                y += dy
                v = parent
            }
            if (matrix == null) box.offset(x, y)
            if (alpha == 0f) shown = false
        }
    }

    /** What cards stand on: [view]'s background, then their shadows on it, then the cards, then what of a shadow lies on an earlier card. */
    private class Ground(val view: View) {
        private var pieces: List<Piece> = emptyList()
        private val under = Sheet(::drawUnder)
        private val over = Sheet(::drawOver)

        /** The cards before this one that its shadow reaches, and those after it with glass: by the place of each in [pieces]. */
        private var earlier: Array<List<RectF>> = emptyArray()
        private var leftOut: Array<List<RectF>> = emptyArray()

        fun hold(cards: List<CardSurface>) {
            if (cards.size == pieces.size && cards.indices.all { cards[it] === pieces[it].card }) return
            val had = pieces.associateBy { it.card }
            pieces = cards.map { had[it] ?: Piece(it) }
            val kept = cards.toHashSet()
            for ((card, p) in had) if (card !in kept) p.giveBack()
            order()
        }

        fun follow() {
            var changed = false
            for (p in pieces) if (p.follow(view)) changed = true
            if (changed) order()
        }

        private fun order() {
            val none = emptyList<RectF>()
            earlier = Array(pieces.size) { none }
            leftOut = Array(pieces.size) { none }
            for ((i, p) in pieces.withIndex()) {
                // While one moves, what it laid over before stands.
                if (p.matrix == null) p.overlaps = p.shown && (0 until i).any { pieces[it].let { o -> o.shown && o.matrix == null && RectF.intersects(p.box, o.box) } }
                if (p.overlaps) p.giveBack()
                val shadows = p.surface?.boxShadows ?: continue
                if (!p.straight) continue
                val near = RectF(p.box).apply { inset(-shadows.reach.toFloat(), -shadows.reach.toFloat()) }
                for ((k, o) in pieces.withIndex()) {
                    if (k == i || !o.shown || o.matrix != null || !RectF.intersects(near, o.box)) continue
                    if (k > i && !o.glass || shadows.strength(p.box, o.box) < FAINTEST) continue
                    if (k < i) earlier[i] = earlier[i] + o.box else leftOut[i] = leftOut[i] + o.rounded()
                }
            }
            val any = pieces.any { it.surface != null }
            val now = view.background
            if (any && now !== under) { under.inner = now; view.background = under }
            // A shadow of the last card, or one wider than a section's edge, goes on past what the cards stand on.
            if (any) (view.parent as? ViewGroup)?.let { if (it.clipChildren) it.clipChildren = false }
            if (!any && now === under) view.background = under.inner.also { under.inner = null }
            if (earlier.any { it.isNotEmpty() }) { if (view.foreground == null) view.foreground = over } else if (view.foreground === over) view.foreground = null
            under.invalidateSelf()
            over.invalidateSelf()
        }

        fun drawUnder(canvas: Canvas) {
            for ((i, p) in pieces.withIndex()) {
                val s = p.surface ?: continue
                if (!p.shown) continue
                val saved = if (p.alpha < 1f) canvas.saveLayerAlpha(null, (p.alpha * 255f + 0.5f).toInt()) else canvas.save()
                p.matrix?.let(canvas::concat)
                s.castAt(canvas, p.box, except = earlier[i] + leftOut[i], settle = under::later)
                canvas.restoreToCount(saved)
            }
        }

        fun drawOver(canvas: Canvas) {
            for ((i, p) in pieces.withIndex()) {
                val s = p.surface ?: continue
                for (box in earlier[i]) {
                    val saved = if (p.alpha < 1f) canvas.saveLayerAlpha(box, (p.alpha * 255f + 0.5f).toInt()) else canvas.save()
                    s.castAt(canvas, p.box, only = box, settle = over::later)
                    canvas.restoreToCount(saved)
                }
            }
        }
    }

    /** What [shadows] draws, over [inner]: the view's own background, for the ones under its cards. */
    internal class Sheet(private val shadows: (Canvas) -> Unit) : Drawable(), Drawable.Callback {
        private val again = Runnable { invalidateSelf() }
        var inner: Drawable? = null
            set(value) {
                if (field === value) return
                field?.callback = null
                field = value
                value?.callback = this
                value?.bounds = bounds
                invalidateSelf()
            }

        /** A card is growing: its shadow is drawn once more when that's over ([BoxShadows.draw]). */
        fun later() {
            unscheduleSelf(again)
            scheduleSelf(again, SystemClock.uptimeMillis() + BoxShadows.SETTLED_MS)
        }

        override fun onBoundsChange(bounds: Rect) { inner?.bounds = bounds }

        override fun draw(canvas: Canvas) {
            inner?.draw(canvas)
            shadows(canvas)
        }

        override fun invalidateDrawable(who: Drawable) = invalidateSelf()
        override fun scheduleDrawable(who: Drawable, what: Runnable, at: Long) = scheduleSelf(what, at)
        override fun unscheduleDrawable(who: Drawable, what: Runnable) = unscheduleSelf(what)
        override fun setAlpha(alpha: Int) { inner?.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) { inner?.colorFilter = colorFilter }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private companion object {
        /** A shadow fainter than this on the card before it isn't worth drawing there: 2 of 255. */
        const val FAINTEST = 0.01f

        /** In how many steps [Piece.rounded] follows a corner: with 20 px, at most some 3 px beside it. */
        const val STEPS = 5
    }
}

/** A view's own background, whether or not its cards' shadows are drawn on it ([CardShadows]). */
internal var View.groundBackground: Drawable?
    get() = background.let { if (it is CardShadows.Sheet) it.inner else it }
    set(value) {
        val sheet = background as? CardShadows.Sheet
        if (sheet != null) sheet.inner = value else background = value
    }

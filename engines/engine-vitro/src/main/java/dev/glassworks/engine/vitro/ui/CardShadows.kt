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

/**
 * The shadows of a view's cards, drawn on what the cards stand on instead of by each card ([Ground]): the content that scrolls, or a
 * section with a color of its own. Nothing between a card and its ground cuts its shadow (#4386), and the card is one like any other
 * again, with its layer ([cacheCardAsLayer]): with shadows of their own, a Shelly Wall Display XL drew every card anew in every frame
 * and skipped 30 % of them, against 6 % this way. A scroll draws none of them again, as they're in what scrolls.
 *
 * As in CSS, a card's shadow lies over the cards before it, content and all ([Ground.over]), and under those after it. A card with a
 * theme's glass ([CardGlass]) shows the shadow of the one before it blurred: soft as it is already, it's drawn over the glass as it
 * stands, as much paler as the glass has color.
 *
 * The shadow of a card that moves or fades is drawn apart until it's been still for [STILL_MS] ([Ground.moving]): a blinking button-card
 * would have the whole page's recorded again in every frame. A card keeps its own shadow where it's on another card, in something that
 * scrolls or swipes inside the view, or overlaps a card before it, and where Android has no such shadow ([BoxShadows.shows]).
 *
 * [CardGlass] keeps a list of cards of its own, on purpose. It holds others: also those in something that swipes or scrolls inside the
 * view, past whose edge a shadow would show. It's made at other moments: as cards come and go, this one after each layout, too. And it
 * reckons in the shell's px, where a scroll moves every card, this one in the page's, where it moves none.
 *
 * Main thread.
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
            val grounds = views[view] ?: continue
            grounds.forEach { it.follow() }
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
        // Only the view's own scroller: a shadow in another one ends at its edge. A view's footer is pinned over the cards, shadow and all.
        if (v !is ViewGroup || v is ViewFooterLayout || scrolls && (v !is ScrollView || ground.parent is ScrollView)) return
        val on = if (v !is CardSurface && v.groundBackground.let { it != null && (it as? ColorDrawable)?.color != Color.TRANSPARENT }) v else ground
        for (i in 0 until v.childCount) v.getChildAt(i).let { walk(it, if (v is ScrollView) it else on, into) }
    }

    /** Nothing, a moving card's look, whether one moves or how it stands there faded, or anything its neighbors' shadows go by. */
    internal enum class Change { NONE, MOVE, LOOK, PLACE }

    /** One card on its [Ground], and where it was when the ground was last drawn. */
    internal class Piece(val card: CardSurface) {
        /** The surface whose shadow the ground draws, or null: the card draws its own, if any. */
        var surface: HaCardDrawable? = null

        /** Android's own shadow, which an opaque card has otherwise. */
        private var elevation = 0f
        val box = RectF()
        private val before = RectF()

        /** From the card to its ground, while it or what holds it is moved, turned or scaled: [box] is where it is without that. */
        var matrix: Matrix? = null
        var alpha = 1f
        var shown = false

        /** How much of what's under its glass the card's color hides, 0 to 1: 0 for one without glass, too. */
        var tint = 0f
        private var shadows: BoxShadows? = null

        /** It overlaps a card before it: what of its shadow lies on that one isn't worked out, so it draws its own. */
        var overlaps = false

        /** The card moves or fades, and when it last did. */
        var moves = false
            private set
        private var movedAt = 0L

        /** Drawn by the ground now, and where it would be without a [matrix]. */
        val straight: Boolean get() = surface != null && shown && matrix == null

        /** Where the card is seen: [box], moved as [matrix] says. */
        val seenAt: RectF get() = matrix?.let { m -> RectF(0f, 0f, box.width(), box.height()).also(m::mapRect) } ?: box

        /** Where the card is on [ground] and whether its shadow is drawn there: what of it changed. Runs before every frame: it makes nothing. */
        fun follow(ground: View): Change {
            before.set(box)
            val hadSurface = surface
            val hadShadows = shadows
            val hadMatrix = matrix
            val hadAlpha = alpha
            val wasShown = shown
            val hadTint = tint
            val s = card.background as? HaCardDrawable
            val casts = s != null && (s.shadowElsewhere || s.drawsShadow || card.elevation > 0f) && s.canCast
            val moved = moves
            if (!casts || overlaps) giveBack() else if (surface !== s || !s!!.shadowElsewhere) take(s!!)
            shadows = s?.boxShadows
            place(ground)
            if (s != null) alpha *= s.alpha / 255f
            tint = if (s?.fillElsewhere == true) Color.alpha(s.glassFill ?: 0) / 255f else 0f
            val placed = hadSurface !== surface || hadShadows !== shadows || wasShown != shown || hadTint != tint || before != box
            val now = SystemClock.uptimeMillis()
            val looks = hadMatrix != matrix || hadAlpha != alpha
            if (looks) movedAt = now
            // Not as it's first seen here, or laid out elsewhere.
            moves = if (looks) moves || !placed else moves && now - movedAt < STILL_MS
            return when {
                // As it starts or stops moving, it may come to lie on another card, or leave it.
                placed || moves != moved -> Change.PLACE
                looks && !moves -> Change.LOOK
                looks -> Change.MOVE
                else -> Change.NONE
            }
        }

        private fun take(s: HaCardDrawable) {
            surface = s
            elevation = card.elevation
            s.shadowElsewhere = true
            card.elevation = 0f
            card.layerHostSpillChanged()
            card.invalidate()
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
            box.offset(x, y)
            if (alpha == 0f) shown = false
        }
    }

    /** What cards stand on: [view]'s background, then their shadows on it, then the cards, then what of a shadow lies on an earlier card. */
    internal class Ground(val view: View) {
        private var pieces: List<Piece> = emptyList()
        private val under = Sheet(::drawUnder)
        private val over = Sheet(::drawOver)

        /** The shadows of the cards that move or fade, over all cards: recorded in every frame, and only these. */
        private val moving = Sheet(::drawMoving)

        /** For each piece, those before it that its shadow reaches: their places in [pieces]. */
        private var earlier: Array<IntArray> = emptyArray()

        /** Those after it with a color in their glass that it reaches. */
        private var tinted: Array<IntArray> = emptyArray()

        fun hold(cards: List<CardSurface>) {
            if (cards.size == pieces.size && cards.indices.all { cards[it] === pieces[it].card }) return
            val had = pieces.associateBy { it.card }
            pieces = cards.map { had[it] ?: Piece(it) }
            val kept = cards.toHashSet()
            for ((card, p) in had) if (card !in kept) p.giveBack()
            order()
        }

        fun follow() {
            var most = Change.NONE
            for (p in pieces) most = maxOf(most, p.follow(view))
            if (most == Change.PLACE) order() else if (most == Change.LOOK) draw() else if (most == Change.MOVE) moving.invalidateSelf()
            // One that has stopped is looked at once more, also when nothing else asks for a frame.
            if (pieces.any { it.moves }) { view.removeCallbacks(still); view.postDelayed(still, STILL_MS + 1) }
        }

        private fun order() {
            ordered++
            earlier = Array(pieces.size) { NONE }
            tinted = Array(pieces.size) { NONE }
            for ((i, p) in pieces.withIndex()) {
                // One that's on its way isn't looked at till it stands.
                if (!p.moves) p.overlaps = p.shown && p.seenAt.let { at -> (0 until i).any { k -> pieces[k].shown && RectF.intersects(at, pieces[k].seenAt) } }
                if (p.overlaps) p.giveBack()
                val shadows = p.surface?.boxShadows ?: continue
                if (!p.shown) continue
                fun reached(o: Piece) = o.shown && shadows.strength(p.box, o.box) >= FAINTEST
                earlier[i] = (0 until i).filter { reached(pieces[it]) }.toIntArray()
                tinted[i] = (i + 1 until pieces.size).filter { pieces[it].tint > 0f && reached(pieces[it]) }.toIntArray()
            }
            val any = pieces.any { it.surface != null }
            val now = view.background
            // In this order: a view takes the callback off the background it gives up, which is still to ask for its redraws.
            if (any && now !== under) { view.background = under; under.inner = now }
            // A shadow of the last card, or one wider than a section's edge, goes on past what the cards stand on.
            if (any) (view.parent as? ViewGroup)?.let { if (it.clipChildren) it.clipChildren = false }
            if (!any && now === under) view.background = under.inner.also { under.inner = null }
            if (earlier.any { it.isNotEmpty() }) { if (view.foreground == null) view.foreground = over } else if (view.foreground === over) view.foreground = null
            draw()
        }

        private val again = Runnable(::draw)
        private val still = Runnable { view.postInvalidateOnAnimation() }

        private fun draw() {
            recorded++
            under.invalidateSelf()
            over.invalidateSelf()
            view.overlay.remove(moving)
            if (pieces.any { it.moves }) { moving.setBounds(0, 0, view.width, view.height); view.overlay.add(moving) }
        }

        /** A card is growing: its shadow is drawn once more when that's over ([BoxShadows.draw]). */
        private fun later() {
            view.removeCallbacks(again)
            view.postDelayed(again, BoxShadows.SETTLED_MS)
        }

        /** The cards [p]'s shadow lies on, by [reached]: not while one of the two is moved, nor where something else is the view's foreground. */
        private fun on(p: Piece, reached: IntArray): List<RectF> =
            if (!p.straight || reached.isEmpty() || view.foreground !== over) emptyList() else standing(reached).map { it.box }

        private fun standing(which: IntArray): List<Piece> = which.map { pieces[it] }.filter { it.shown && it.matrix == null }

        fun drawUnder(canvas: Canvas) {
            for ((i, p) in pieces.withIndex()) {
                val s = p.surface ?: continue
                if (!p.shown || p.moves) continue
                val moved = p.matrix
                if (moved == null) {
                    val glass = standing(tinted[i])
                    s.castAt(canvas, p.box, except = on(p, earlier[i]) + glass.map { it.box }, alpha = p.alpha, settle = ::later)
                    for (o in glass) s.castAt(canvas, p.box, only = o.box, alpha = p.alpha * (1f - o.tint), settle = ::later)
                    continue
                }
                val saved = canvas.save()
                canvas.concat(moved)
                s.castAt(canvas, RectF(0f, 0f, p.box.width(), p.box.height()), alpha = p.alpha, settle = ::later)
                canvas.restoreToCount(saved)
            }
        }

        private fun drawOver(canvas: Canvas) {
            for ((i, p) in pieces.withIndex()) if (!p.moves) for (box in on(p, earlier[i])) p.surface?.castAt(canvas, p.box, only = box, alpha = p.alpha, settle = ::later)
        }

        /** They're over all cards, but as in CSS none lies on a card after its own. */
        private fun drawMoving(canvas: Canvas) {
            for ((i, p) in pieces.withIndex()) {
                val s = p.surface ?: continue
                if (!p.moves || !p.shown) continue
                val after = pieces.subList(i + 1, pieces.size).filter { it.shown }.map { it.box }
                val moved = p.matrix
                if (moved == null) {
                    s.castAt(canvas, p.box, except = after, alpha = p.alpha, settle = ::later)
                    continue
                }
                val own = RectF(0f, 0f, p.box.width(), p.box.height())
                val reach = (s.boxShadows?.reach ?: 0).toFloat()
                val all = RectF(own).apply { inset(-reach, -reach); moved.mapRect(this) }
                for (part in BoxShadows.without(all, after)) {
                    val saved = canvas.save()
                    canvas.clipRect(part)
                    canvas.concat(moved)
                    s.castAt(canvas, own, alpha = p.alpha, settle = ::later)
                    canvas.restoreToCount(saved)
                }
            }
        }
    }

    /** What [shadows] draws, over [inner]: the view's own background, for the ones under its cards. */
    internal class Sheet(private val shadows: (Canvas) -> Unit) : Drawable(), Drawable.Callback {
        var inner: Drawable? = null
            set(value) {
                if (field === value) return
                field?.callback = null
                field = value
                value?.callback = this
                value?.bounds = bounds
                invalidateSelf()
            }

        override fun onBoundsChange(bounds: Rect) { inner?.bounds = bounds }

        override fun draw(canvas: Canvas) {
            inner?.draw(canvas)
            shadows(canvas)
        }

        /** The glass or the picture in here changed: the shadows between them are recorded again, too. */
        override fun invalidateDrawable(who: Drawable) {
            recorded++
            invalidateSelf()
        }

        override fun scheduleDrawable(who: Drawable, what: Runnable, at: Long) = scheduleSelf(what, at)
        override fun unscheduleDrawable(who: Drawable, what: Runnable) = unscheduleSelf(what)
        override fun setAlpha(alpha: Int) { inner?.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) { inner?.colorFilter = colorFilter }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    internal companion object {
        /** How often a ground worked out which cards its shadows reach (tests). */
        var ordered = 0
            private set

        /** How often one asked for its shadows to be drawn again (tests). */
        var recorded = 0
            private set

        /** A shadow fainter than this on the card before it isn't worth drawing there: 2 of 255. */
        private const val FAINTEST = 0.01f
        private val NONE = IntArray(0)

        /** How long a card has to be still before its ground draws its shadow again. */
        const val STILL_MS = 500L
    }
}

/** A view's own background, whether or not its cards' shadows are drawn on it ([CardShadows]). */
internal var View.groundBackground: Drawable?
    get() = background.let { if (it is CardShadows.Sheet) it.inner else it }
    set(value) {
        val sheet = background as? CardShadows.Sheet
        if (sheet != null) sheet.inner = value else background = value
    }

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
import kotlin.math.floor

/**
 * The shadows of a view's cards, drawn on what the cards stand on instead of by each card ([Ground]): the content that scrolls, or a
 * section with a color of its own. Nothing between a card and its ground cuts its shadow (#4386), and the card is one like any other
 * again, with its layer ([cacheCardAsLayer]): with shadows of their own, a Shelly Wall Display XL drew every card anew in every frame
 * and skipped 30 % of them, against 6 % this way. A scroll draws none of them again, as they're in what scrolls.
 *
 * As in CSS, a card's shadow lies over the cards before it, content and all ([Ground.over]), and under those after it. The pieces of a
 * theme's glass ([CardGlass]) go over the shadows, whose part under a card would be blurred there: they hide it. Where the glass is
 * behind all that scrolls, so are the shadows ([Behind]).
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
    private var behind: Behind? = null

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
        var glazed: Ground? = null
        for (i in 0 until content.childCount) {
            val view = content.getChildAt(i)
            if (view.visibility != View.VISIBLE) continue
            if (again || view !in views) find(view)
            val grounds = views[view] ?: continue
            grounds.forEach { it.follow() }
            if (glazed == null) glazed = grounds.firstOrNull { it.glazedBehind }
        }
        // Also when no view shows: one that waits for its states hides them all.
        behind(glazed)
        return true
    }

    /** The shadows of [ground]'s cards go behind the shell, where the glass that lies over them is; null: none do. */
    private fun behind(ground: Ground?) {
        val sheet = behind ?: if (ground == null) return else Behind(host).also { behind = it }
        for (all in views.values) for (g in all) g.behind = if (g === ground) sheet else null
        sheet.show(ground)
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
        var glass = false
        private var shadows: BoxShadows? = null

        /** It overlaps a card before it: what of its shadow lies on that one isn't worked out, so it draws its own. */
        var overlaps = false

        /** The card moves or fades, and when it last did. */
        var moves = false
            private set
        private var movedAt = 0L

        /** Drawn by the ground now, and where it would be without a [matrix]. */
        val straight: Boolean get() = surface != null && shown && matrix == null

        /** Where the card is on [ground] and whether its shadow is drawn there: what of it changed. Runs before every frame: it makes nothing. */
        fun follow(ground: View): Change {
            before.set(box)
            val hadSurface = surface
            val hadShadows = shadows
            val hadMatrix = matrix
            val hadAlpha = alpha
            val wasShown = shown
            val wasGlass = glass
            val s = card.background as? HaCardDrawable
            val casts = s != null && (s.shadowElsewhere || s.drawsShadow || card.elevation > 0f) && s.canCast
            val moved = moves
            if (!casts || overlaps) giveBack() else if (surface !== s || !s!!.shadowElsewhere) take(s!!)
            shadows = s?.boxShadows
            place(ground)
            if (s != null) alpha *= s.alpha / 255f
            glass = s?.fillElsewhere == true
            val placed = hadSurface !== surface || hadShadows !== shadows || wasShown != shown || wasGlass != glass || before != box
            val now = SystemClock.uptimeMillis()
            val looks = hadMatrix != matrix || hadAlpha != alpha
            if (looks) movedAt = now
            // Not as it's first seen here, or laid out elsewhere.
            moves = if (looks) moves || !placed else moves && now - movedAt < STILL_MS
            return when {
                placed -> Change.PLACE
                moves != moved || looks && !moves -> Change.LOOK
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
        private val under = Sheet { if (behind == null) drawUnder(it) }
        private val over = Sheet(::drawOver)

        /** The shadows of the cards that move or fade, over all cards: recorded in every frame, and only these. */
        private val moving = Sheet(::drawMoving)

        /** For each piece, those before it that its shadow reaches: their places in [pieces]. */
        private var earlier: Array<IntArray> = emptyArray()

        /** Whether some card's glass is drawn behind this, not on it, and some card, that one or another, has a shadow. */
        val glazedBehind: Boolean get() = under.inner !is Glazed && pieces.any { it.glass } && pieces.any { it.surface != null }

        /** Draws the shadows under the cards in place of [under]. */
        var behind: Behind? = null
            set(value) {
                if (field === value) return
                field = value
                draw()
            }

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
            for ((i, p) in pieces.withIndex()) {
                p.overlaps = p.shown && (0 until i).any { pieces[it].let { o -> o.shown && RectF.intersects(p.box, o.box) } }
                if (p.overlaps) p.giveBack()
                val shadows = p.surface?.boxShadows ?: continue
                if (!p.shown) continue
                earlier[i] = (0 until i).filter { pieces[it].shown && shadows.strength(p.box, pieces[it].box) >= FAINTEST }.toIntArray()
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
            behind?.again()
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
            if (!p.straight || reached.isEmpty() || view.foreground !== over) emptyList() else reached.map { pieces[it] }.filter { it.shown && it.matrix == null }.map { it.box }

        fun drawUnder(canvas: Canvas) {
            for ((i, p) in pieces.withIndex()) {
                val s = p.surface ?: continue
                if (!p.shown || p.moves) continue
                val moved = p.matrix
                if (moved == null) {
                    s.castAt(canvas, p.box, except = on(p, earlier[i]), alpha = p.alpha, settle = ::later)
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

    /**
     * The shadows under the cards of a [Ground] whose cards' glass is in the shell's background ([CardGlass]), behind that: between the
     * page's background and the shell. A scroll only shifts them, while the glass, which slides over its picture, is drawn anew each time.
     */
    internal class Behind(private val host: VitroView) : ViewGroup(host.context) {
        private var ground: Ground? = null
        private val page = object : View(host.context) {
            override fun onDraw(canvas: Canvas) { ground?.drawUnder(canvas) }
        }
        private val seen = Rect()

        init {
            clipChildren = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(page)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = Unit

        fun again() = page.invalidate()

        fun show(to: Ground?) {
            if (ground !== to) { ground = to; page.invalidate() }
            val on = to != null && host.shell.isShown
            if ((visibility == VISIBLE) != on) visibility = if (on) VISIBLE else GONE
            if (to == null || !on) return
            // Right on the page's background, so below any glass.
            if (parent == null) host.addView(this, host.indexOfChild(host.backdrop) + 1, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            val v = to.view
            if (page.width != v.width || page.height != v.height) page.layout(0, 0, v.width, v.height)
            // What scrolls ends at its scroller's edges, and fades with whatever holds it.
            val scroller = v.parent as? View ?: return
            val inX = v.left + v.translationX - scroller.scrollX
            val inY = v.top + v.translationY - scroller.scrollY
            var x = 0f
            var y = 0f
            var faded = v.alpha
            var p: View = scroller
            while (p !== host) {
                val up = p.parent as? View ?: return
                x += p.left + p.translationX - up.scrollX
                y += p.top + p.translationY - up.scrollY
                faded *= p.alpha
                p = up
            }
            // At rest nothing here changes, so nothing asks for another frame.
            page.translationX = x + inX
            page.translationY = y + inY
            if (alpha != faded) alpha = faded
            seen.set(floor(x).toInt(), floor(y).toInt(), ceil(x + scroller.width).toInt(), ceil(y + scroller.height).toInt())
            if (clipBounds != seen) clipBounds = seen
        }
    }

    /** A background made of the page's picture and, over it, pieces of glass: the cards' shadows go between the two. */
    internal interface Glazed {
        fun drawPicture(canvas: Canvas)
        fun drawGlass(canvas: Canvas)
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
            val own = inner
            if (own is Glazed) own.drawPicture(canvas) else own?.draw(canvas)
            shadows(canvas)
            (own as? Glazed)?.drawGlass(canvas)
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

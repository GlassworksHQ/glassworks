/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.Point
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
import dev.glassworks.platform.Platform
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.ceil
import kotlin.math.floor

/**
 * The shadows of a view's cards, drawn on what the cards stand on instead of by each card ([Ground]): the content that scrolls, or a
 * section with a color of its own. Nothing between a card and its ground cuts its shadow (#4386), and the card is one like any other
 * again, with its layer ([cacheCardAsLayer]): with shadows of their own, a Shelly Wall Display XL drew every card anew in every frame
 * and skipped 30 % of them, against 6 % this way. A scroll draws none of them again, as they're in what scrolls.
 *
 * As in CSS, a card's shadow lies over the cards before it, content and all ([Ground.over]), and under those after it. A card with a
 * theme's glass ([CardGlass]) shows the shadow of the one before it blurred: soft as it is already, it's drawn over the glass as it
 * stands, and the card's own color over that ([HaCardDrawable.fillsItself]).
 *
 * The shadow of a card that moves or fades is drawn apart until it's been still for [STILL_MS] ([Ground.moving]): a blinking button-card
 * would have the whole page's recorded again in every frame. For the same reason a see-through card after it doesn't show that shadow till
 * then, though CSS does: under the cards it would be part of the page's.
 *
 * While a page is being built, cards come in batches below what's on the screen. Their shadows aren't recorded till they come near it, or no
 * more have come for [WAIT_MS] ([Ground.waiting]): with all of the page's recorded again after each batch, a heavy page on that XL was
 * complete 0.6 s later.
 *
 * A frame looks only at the cards that changed since the last one, which Android tells a view above them ([changed]): with all 128 of a
 * page looked at before each frame, an NSPanel Pro 120 took 2 to 2.7 ms more for it, in any theme. After a layout it's all of them, as it
 * is in every frame where nothing is told ([told]). A change nobody asks a frame for (`invalidate`) is seen with the next layout.
 *
 * A card keeps its own shadow where it's on another card, in something that scrolls or swipes inside the view, or overlaps a card before
 * it, and where Android has no such shadow ([BoxShadows.shows]).
 *
 * [CardGlass] keeps a list of cards of its own, on purpose. It holds others: also those in something that swipes or scrolls inside the
 * view, past whose edge a shadow would show. It's made at other moments: as cards come and go, this one after each layout, too. And it
 * reckons in the shell's px, where a scroll moves every card, this one in the page's, where it moves none.
 *
 * Main thread.
 */
internal class CardShadows(private val host: VitroView) : ViewTreeObserver.OnPreDrawListener, ViewTreeObserver.OnDrawListener, ViewTreeObserver.OnGlobalLayoutListener {
    /** The grounds of each built view, a kept one's too: it's left as it is while another view shows. */
    private val views = HashMap<View, List<Ground>>()
    private var seen = -1
    private var laidOut = true

    /** The views that changed since the last frame, those that aren't a card's content: cards, what holds them, a scroller. */
    private val changed = views()

    /**
     * Those that were looked at and not drawn since, as something kept the frame back or nobody sees the window. Android tells of a view once,
     * till it's drawn: whatever else it does meanwhile isn't told, so they're looked at again.
     */
    private val undrawn = views()

    /** The same for all of them. */
    private var all = true

    /** The built views that were followed in the last frame. */
    private val followed = HashSet<View>()
    private var attached = false

    /**
     * [view] asked for a redraw. A graph or a text in a card does so for its card, too ([CardSurface.onDescendantInvalidated]). One no card
     * depends on, as the scroller, which does so in every frame of a scroll, isn't kept: then the next look has nothing to do (#4604).
     */
    fun changed(view: View) {
        if (!attached || view !is ViewGroup || views.values.none { grounds -> grounds.any { it.concerns(view) } }) return
        if (!changed.add(view)) return
        noted++
        if (changed.size <= MOST) return
        // Behind another page for days, cards come and go: none is held for that, and all are looked at once it's back.
        changed.clear()
        all = true
    }

    fun attach() {
        attached = true
        host.viewTreeObserver.addOnPreDrawListener(this)
        host.viewTreeObserver.addOnGlobalLayoutListener(this)
        host.viewTreeObserver.addOnDrawListener(this)
        laidOut = true
    }

    fun detach() {
        host.viewTreeObserver.removeOnPreDrawListener(this)
        host.viewTreeObserver.removeOnGlobalLayoutListener(this)
        host.viewTreeObserver.removeOnDrawListener(this)
        attached = false
        changed.clear()
        undrawn.clear()
        followed.clear()
    }

    override fun onGlobalLayout() { laidOut = true }

    /** The frame that was looked at is drawn now, with none to keep it back. */
    override fun onDraw() {
        if (!host.isShown) return
        if (undrawn.isNotEmpty()) undrawn.clear()
        all = false
    }

    override fun onPreDraw(): Boolean {
        // Behind something else nothing in here is drawn, and a card says only once that it changed till it is: that's kept.
        if (!host.isShown) return true
        val content = host.contentHost
        val again = laidOut || seen != IslandSpill.epoch
        if (again) {
            laidOut = false
            all = true
            seen = IslandSpill.epoch
            views.keys.retainAll { it.parent === content }
            followed.retainAll { it.parent === content }
        }
        // What this frame's look changes itself is for the next one.
        if (changed.isNotEmpty()) {
            undrawn += changed
            changed.clear()
        }
        if (undrawn.size > MOST) {
            undrawn.clear()
            all = true
        }
        for (i in 0 until content.childCount) {
            val view = content.getChildAt(i)
            if (view.visibility != View.VISIBLE) {
                followed -= view
                continue
            }
            if (again || view !in views) find(view)
            val grounds = views[view] ?: continue
            if (followed.add(view)) all = true // shown again
            for (ground in grounds) {
                if (all || !told(host)) ground.follow(null) else for (p in ground.follow(undrawn)) undrawn += p.card
            }
        }
        return true
    }

    private fun find(view: View) {
        val had = views[view].orEmpty().associateBy { it.view }
        val now = LinkedHashMap<View, ArrayList<CardSurface>>()
        walk(view, view, now)
        val grounds = now.map { (v, cards) -> (had[v] ?: Ground(v, host)).also { it.hold(cards) } }
        for ((v, ground) in had) if (v !in now) ground.hold(emptyList())
        views[view] = grounds
    }

    private fun walk(v: View, ground: View, into: MutableMap<View, ArrayList<CardSurface>>) {
        if (v is CardSurface && v.background != null) {
            // What's on it keeps its own, and so does a panel view's only card, which is what scrolls itself.
            if (v !== ground) into.getOrPut(ground) { ArrayList() } += v
            return
        }
        val scrolls = v is ScrollView || v is HorizontalScrollView || v is SwipeCardView
        // Only the view's own scroller: a shadow in another one ends at its edge. A view's footer is pinned over the cards, shadow and all.
        if (v !is ViewGroup || v is ViewFooterLayout || scrolls && (v !is ScrollView || ground.parent is ScrollView)) return
        val on = if (v !is CardSurface && v.groundBackground.let { it != null && (it as? ColorDrawable)?.color != Color.TRANSPARENT }) v else ground
        for (i in 0 until v.childCount) v.getChildAt(i).let { walk(it, if (v is ScrollView) it else on, into) }
    }

    /** Nothing, a moving card's look, whether one moves or how it stands there faded, or anything its neighbors' shadows go by. */
    private enum class Change { NONE, MOVE, LOOK, PLACE }

    /** One card on its [Ground], and where it was when the ground was last drawn. */
    private class Piece(val card: CardSurface) {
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

        /** What the card has for a surface, and whether that's one color that lets something through. */
        var back: HaCardDrawable? = null
        var tinted = false
        private var shadows: BoxShadows? = null
        private var shaped = 0

        /** It overlaps a card before it: what of its shadow lies on that one isn't worked out, so it draws its own. */
        var overlaps = false

        /** Also true while an overlap makes the card draw its own shadow. */
        var casts = false
            private set

        /** The card moves or fades, and when it last did. */
        var moves = false
            private set
        private var movedAt = 0L

        /** As they were when the card was last followed: where only what holds it says it changed, they tell whether it did. */
        private var visibility = 0
        private var culled = false
        private var drawn = true

        /** The last look among the changed ones that picked it ([Ground.among]). */
        var look = 0

        /** Whether the card came, went, or is drawn again after it was too far off screen, when nothing it does is told. */
        val cameOrWent: Boolean get() = card.visibility != visibility || card.culled != culled || isDrawn != drawn

        /** The sheets are still without what [follow] found: it was out of sight. */
        var waits = false

        /** Whether what [follow] just found is only that the card came, went or is laid out elsewhere, and doesn't move by itself. */
        fun onlyPlaced(moved: Boolean): Boolean = !moves && !moved && matrix == null

        /** Adds to [all] where the card was before [follow] and where it is now, shadow and all. */
        fun touched(all: RectF) {
            val reach = (shadows?.reach ?: 0).toFloat()
            if (!before.isEmpty) all.union(before.left - reach, before.top - reach, before.right + reach, before.bottom + reach)
            if (!box.isEmpty) all.union(box.left - reach, box.top - reach, box.right + reach, box.bottom + reach)
        }

        /** Where the card is seen: [box], moved as [matrix] says. For one that's turned, the straight box round it. */
        val seenAt: RectF get() = matrix?.let { m -> RectF(0f, 0f, box.width(), box.height()).also(m::mapRect) } ?: box

        /** [seenAt] with its shadow round it, scaled or turned as the card is. */
        fun withShadow(shadows: BoxShadows): RectF {
            val by = shadows.reach.toFloat()
            return matrix?.let { m -> RectF(-by, -by, box.width() + by, box.height() + by).also(m::mapRect) } ?: RectF(box).apply { inset(-by, -by) }
        }

        /** Where the card is on [ground] and whether its shadow is drawn there: what of it changed. Runs before every frame: it makes nothing. */
        fun follow(ground: View, holders: Holders): Change {
            looked++
            visibility = card.visibility
            culled = card.culled
            drawn = isDrawn
            before.set(box)
            val hadSurface = surface
            val hadShadows = shadows
            val hadMatrix = matrix
            val hadAlpha = alpha
            val wasShown = shown
            val hadBack = back
            val wasTinted = tinted
            val wasShaped = shaped
            val s = card.shadowSurface
            val didCast = casts
            casts = s != null && (s.shadowElsewhere || s.drawsShadow || card.elevation > 0f) && s.canCast
            val moved = moves
            if (!casts) overlaps = false
            if (!casts || overlaps) giveBack() else if (surface !== s || !s!!.shadowElsewhere) take(s!!)
            shadows = s?.boxShadows
            place(ground, holders)
            if (s != null) alpha *= s.alpha / 255f
            back = card.background as? HaCardDrawable
            shaped = s?.shaped ?: 0
            tinted = Color.alpha(back?.glassFill ?: 0) > 0
            val placed = didCast != casts || hadSurface !== surface || hadShadows !== shadows || wasShown != shown || hadBack !== back || wasTinted != tinted || wasShaped != shaped || before != box
            val now = SystemClock.uptimeMillis()
            val looks = hadMatrix != matrix || hadAlpha != alpha
            if (looks) movedAt = now
            // Not as it's first seen here, or laid out elsewhere.
            moves = if (looks) moves || !placed else moves && now - movedAt < STILL_MS
            card.movesNow = moves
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
            if (card.shadowSurface !== s || !s.shadowElsewhere) return
            s.shadowElsewhere = false
            if (!s.drawsShadow) card.elevation = elevation
            card.layerHostSpillChanged()
            card.invalidate()
        }

        private fun place(ground: View, holders: Holders) {
            // The surface's own bounds are set as it's drawn, a frame too late.
            box.set(0f, 0f, card.width.toFloat(), (card.height - (surface?.bottomInset ?: 0)).toFloat())
            val parent = card.parent as? ViewGroup ?: run { shown = false; return }
            val on = holders.of(parent)
            if (on.moved || !card.matrix.isIdentity) return placeMoved(ground)
            matrix = null
            alpha = on.alpha * card.alpha
            shown = !box.isEmpty && on.shown && card.visibility == View.VISIBLE && drawn && (alpha != 0f || moves)
            box.offset(on.x + card.left - parent.scrollX, on.y + card.top - parent.scrollY)
        }

        /** False while the card keeps its place but nothing of it is drawn yet: it waits for its state, or for the cards before it. */
        private val isDrawn: Boolean get() = card.loadingSlot?.blank != true && (card.parent as? HaGridLayout)?.isHeldBack(card) != true

        /** The same, one parent after the other, with how each is moved. */
        private fun placeMoved(ground: View) {
            alpha = 1f
            shown = !box.isEmpty && drawn
            matrix = null
            var x = 0f
            var y = 0f
            var v: View = card
            while (v !== ground) {
                Holders.climbed++
                if (v.visibility != View.VISIBLE) shown = false
                alpha *= v.alpha
                val parent = v.parent as? ViewGroup ?: run { shown = false; return }
                if (parent is HaGridLayout && parent.isHeldBack(v)) shown = false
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
            if (alpha == 0f && !moves) shown = false // a blink goes through 0: the page's shadows aren't worked out anew for that
        }
    }

    /** What cards stand on: [view]'s background, then their shadows on it, then the cards, then what of a shadow lies on an earlier card. */
    private class Ground(val view: View, private val host: VitroView) {
        private var pieces: List<Piece> = emptyList()
        private var byCard: Map<View, Piece> = emptyMap()

        /** The cards in each view that holds some, or null: not worked out since the last layout. */
        private var within: Map<View, List<Piece>>? = null
        private val picked = ArrayList<Piece>()
        private var look = 0

        /** Some card moves or fades: each is followed till it's been still ([STILL_MS]). */
        private var move = false
        private val holders = Holders(view)
        private val under = Sheet(::drawUnder)
        private val over = Sheet(::drawOver)

        /** The shadows of the cards that move or fade, over all cards: recorded in every frame, and only these. */
        private val moving = Moving(view.context, ::drawMoving)

        /** For each piece, those before it that its shadow reaches: their places in [pieces]. */
        private var earlier: Array<IntArray> = emptyArray()

        /** Where cards came or went that the sheets are still without, out of sight; empty when they have all. */
        private val waiting = RectF()
        private val came = RectF()
        private val sight = Rect()

        /** The next [follow] works out [earlier] for new [pieces], whatever else it finds. */
        private var fresh = false

        /** The next [follow] looks at every card. */
        private var redo = false

        fun hold(cards: List<CardSurface>) {
            if (cards.size == pieces.size && cards.indices.all { cards[it] === pieces[it].card }) return
            val had = pieces.associateBy { it.card }
            pieces = cards.map { had[it] ?: Piece(it) }
            byCard = pieces.associateBy { it.card }
            within = null
            fresh = true
            val kept = cards.toHashSet()
            val gone = had.values.filter { it.card !in kept }
            // New ones alone are for [follow], which finds out whether they can be seen.
            if (gone.isEmpty() && had.values.toList() == pieces.filter { it.card in had }) return
            gone.forEach { it.giveBack(); it.card.movesNow = false }
            order()
            draw()
            edges()
        }

        /** Those of the cards that [changed] may be about, and those on their way. */
        private fun among(changed: Set<View>): List<Piece> {
            picked.clear()
            look++
            fun pick(p: Piece) { if (p.look != look) { p.look = look; picked += p } }
            for (v in changed) {
                val piece = byCard[v]
                if (piece != null) pick(piece)
                if (piece != null || v === view && v !is HaGridLayout) continue
                // In a software layer nothing below it is told.
                val any = v.layerType == View.LAYER_TYPE_SOFTWARE
                // Most of a column's cards are in the column itself, one after the other.
                var last: Any? = this
                var moved = any
                for (p in (if (v === view) pieces else within()[v]) ?: continue) {
                    val parent = p.card.parent
                    if (parent !== last) moved = any || parent !is ViewGroup || holders.of(parent).changed
                    last = parent
                    if (moved || p.cameOrWent) pick(p)
                }
            }
            if (move) for (p in pieces) if (p.moves) pick(p)
            return picked
        }

        /** Whether a change of [v] may be one of a card's here. A grid that lets go of a card says so only of itself ([HaGridLayout.holdBack]). */
        fun concerns(v: View): Boolean = v in byCard || v === view && v is HaGridLayout || within?.containsKey(v) != false

        private fun within(): Map<View, List<Piece>> = within ?: HashMap<View, ArrayList<Piece>>().also { map ->
            for (p in pieces) {
                var v = p.card.parent as? View
                while (v != null && v !== view) {
                    map.getOrPut(v) { ArrayList() } += p
                    v = v.parent as? View
                }
            }
            within = map
        }

        /** Looks at the cards [changed] may be about, or at all when it's null. Those it looked at. */
        fun follow(changed: Set<View>?): List<Piece> {
            if (changed != null && changed.isEmpty() && !fresh && !redo && !move && waiting.isEmpty) return emptyList()
            holders.next()
            if (changed == null) within = null
            val these = if (changed == null || fresh || redo) pieces else among(changed)
            redo = false
            came.setEmpty()
            var placed = fresh
            var now = false
            var moved = false
            for (p in these) {
                val before = p.moves
                val change = p.follow(view, holders)
                if (change == Change.LOOK) now = true
                if (change == Change.MOVE) moved = true
                if (change != Change.PLACE) continue
                placed = true
                if (p.onlyPlaced(before)) { p.touched(came); p.waits = true } else now = true
            }
            if (placed) order()
            if (earlier.isNotEmpty()) {
                if (now) draw() else if (placed || !waiting.isEmpty) now = defer()
            }
            if (placed || now || view.width != edgesAt.x || view.height != edgesAt.y) edges()
            // Also while others wait out of sight: that can take as long as the page is being built.
            if (moved && !now && earlier.isNotEmpty()) moving.renew(onTheirWay())
            // One that has stopped is looked at once more, also when nothing else asks for a frame.
            if (these.isNotEmpty()) move = pieces.any { it.moves }
            if (move) { view.removeCallbacks(stopped); view.postDelayed(stopped, STILL_MS + 1) }
            return these
        }

        /** The size of [view] as [edges] last looked. */
        private val edgesAt = Point()

        /** Whether a shadow shows past [view]'s edge, where a layer would cut it ([LayerPool.spillsPastCard]). */
        private fun edges() {
            edgesAt.set(view.width, view.height)
            val past = pieces.any { p -> p.shown && p.surface?.boxShadows?.showsPast(p.box, p.matrix, view.width, view.height) == true }
            if (past == under.pastEdge) return
            under.pastEdge = past
            host.cardSpillChanged(view)
        }

        /** Has the sheets drawn again if any of what they're without can be seen (true), else once no more has come for a while. */
        private fun defer(): Boolean {
            waiting.union(came)
            if (waiting.isEmpty) return false
            if (view.getLocalVisibleRect(sight) && waiting.intersects(sight.left.toFloat(), sight.top.toFloat(), sight.right.toFloat(), sight.bottom.toFloat())) return true.also { draw() }
            if (came.isEmpty) return false
            view.removeCallbacks(rested)
            view.postDelayed(rested, WAIT_MS)
            return false
        }

        private fun order() {
            fresh = false
            // Keep following plain cards: one can gain a shadow live, or sit under a neighbor's shadow.
            // When the last shadow goes, detach its sheets and restore the glass fills once.
            val casts = pieces.any { it.casts }
            if (!casts && earlier.isEmpty()) return
            ordered++
            earlier = if (casts) Array(pieces.size) { NONE } else emptyArray()
            val colored = HashSet<Piece>()
            for ((i, p) in pieces.withIndex()) {
                if (!p.casts) continue
                // One that's on its way isn't looked at till it stands.
                val lay = p.overlaps
                if (!p.moves) p.overlaps = p.shown && p.seenAt.let { at -> (0 until i).any { k -> pieces[k].shown && RectF.intersects(at, pieces[k].seenAt) } }
                if (p.overlaps) p.giveBack() else if (lay) {
                    // The ground takes its shadow in the next frame.
                    redo = true
                    view.postInvalidateOnAnimation()
                }
                val shadows = p.surface?.boxShadows ?: continue
                if (!p.shown) continue
                // Most cards are nowhere near: only the few a shadow gets to are worth asking how strong it is there.
                val at = p.seenAt
                // Scaled or turned with the card, where how strong it is isn't worked out.
                val near = p.withShadow(shadows)
                fun reached(o: Piece) = o.shown && o.seenAt.let { RectF.intersects(near, it) && (p.matrix != null || shadows.strength(at, it).also { weighed++ } >= FAINTEST) }
                earlier[i] = (0 until i).filter { reached(pieces[it]) }.toIntArray()
                for (k in i + 1 until pieces.size) if (pieces[k].tinted && reached(pieces[k])) colored += pieces[k]
            }
            for (p in pieces) p.back?.fillsItself = p in colored
            if (!casts) {
                // An off-screen shadow can reattach both sheets before its deferred draw.
                // Neither may replay the last visible shadow in the meantime.
                under.renew()
                over.renew()
                waiting.setEmpty()
                for (p in pieces) p.waits = false
                if (moving.parent != null) (view as? ViewGroup)?.overlay?.remove(moving)
            }
            val any = pieces.any { it.surface != null }
            val now = view.background
            // In this order: a view takes the callback off the background it gives up, which is still to ask for its redraws.
            if (any && now !== under) { view.background = under; under.inner = now }
            // A shadow of the last card, or one wider than a section's edge, goes on past what the cards stand on.
            if (any) (view.parent as? ViewGroup)?.let { if (it.clipChildren) it.clipChildren = false }
            if (!any && now === under) view.background = under.inner.also { under.inner = null }
            if (earlier.any { it.isNotEmpty() }) { if (view.foreground == null) view.foreground = over } else if (view.foreground === over) view.foreground = null
        }

        /** Where the shadows of those that move or fade are now, all together. */
        private fun onTheirWay(): RectF {
            val all = RectF()
            for (p in pieces) if (p.moves && p.shown) p.surface?.boxShadows?.let { all.union(p.withShadow(it)) }
            return all
        }

        private val again = Runnable(::draw)
        private val rested = Runnable { if (!waiting.isEmpty) draw() }
        private val stopped = Runnable { view.postInvalidateOnAnimation() }

        private fun draw() {
            if (earlier.isEmpty()) return
            recorded++
            waiting.setEmpty()
            for (p in pieces) p.waits = false
            under.renew()
            over.renew()
            val overlay = (view as? ViewGroup)?.overlay ?: return
            if (pieces.none { it.moves }) { if (moving.parent != null) overlay.remove(moving); return }
            if (moving.parent == null) overlay.add(moving)
            moving.renew(onTheirWay())
        }

        /** A card is growing: its shadow is drawn once more when that's over ([BoxShadows.draw]). */
        private fun later() {
            view.removeCallbacks(again)
            view.postDelayed(again, BoxShadows.SETTLED_MS)
        }

        /**
         * The cards a shadow lies on, by [reached]. Not one that's on its way somewhere, nor one that's turned, whose box has corners that
         * aren't the card's: there it stays under it. Nor where something else is the view's foreground.
         */
        private fun on(reached: IntArray): List<RectF> =
            if (reached.isEmpty() || view.foreground !== over) emptyList() else reached.map { pieces[it] }
                .filter { o -> o.shown && o.matrix.let { it == null || !o.moves && it.rectStaysRect() } }.map { it.seenAt }

        /** [p]'s shadow with the card moved, turned or scaled as it is: all of it but [except], or [only] in there. */
        private fun castMoved(canvas: Canvas, p: Piece, s: HaCardDrawable, moved: Matrix, only: RectF? = null, except: List<RectF> = emptyList()) {
            val own = RectF(0f, 0f, p.box.width(), p.box.height())
            val reach = (s.boxShadows?.reach ?: 0).toFloat()
            val all = RectF(own).apply { inset(-reach, -reach); moved.mapRect(this) }
            if (only != null && !all.intersect(only)) return
            for (part in BoxShadows.without(all, except)) {
                val saved = canvas.save()
                canvas.clipRect(part)
                canvas.concat(moved)
                s.castAt(canvas, own, alpha = p.alpha, settle = ::later)
                canvas.restoreToCount(saved)
            }
        }

        /** The glass between them can have the sheets drawn at any time: those that wait are left out then, too. */
        private inline fun still(each: (Int, Piece, HaCardDrawable) -> Unit) {
            for ((i, p) in pieces.withIndex()) {
                val s = p.surface ?: continue
                if (!p.shown || p.moves || p.waits) continue
                cast++
                each(i, p, s)
            }
        }

        fun drawUnder(canvas: Canvas) {
            still { i, p, s ->
                val moved = p.matrix
                if (moved != null) castMoved(canvas, p, s, moved, except = on(earlier[i]))
                else s.castAt(canvas, p.box, except = on(earlier[i]), alpha = p.alpha, settle = ::later)
            }
        }

        private fun drawOver(canvas: Canvas) {
            still { i, p, s ->
                val moved = p.matrix
                for (box in on(earlier[i])) if (moved != null) castMoved(canvas, p, s, moved, only = box) else s.castAt(canvas, p.box, only = box, alpha = p.alpha, settle = ::later)
            }
        }

        /** They're over all cards, but as in CSS none lies on a card after its own. */
        private fun drawMoving(canvas: Canvas) {
            for ((i, p) in pieces.withIndex()) {
                val s = p.surface ?: continue
                if (!p.moves || !p.shown) continue
                // Only the few it gets to: this runs in every frame of a blink.
                val near = s.boxShadows?.let(p::withShadow) ?: continue
                val after = ArrayList<RectF>(4)
                for (k in i + 1 until pieces.size) if (pieces[k].shown) pieces[k].seenAt.let { if (RectF.intersects(near, it)) after += it }
                val moved = p.matrix
                if (moved != null) castMoved(canvas, p, s, moved, except = after) else s.castAt(canvas, p.box, except = after, alpha = p.alpha, settle = ::later)
            }
        }
    }

    /**
     * What [shadows] draws, over all cards. A view and not a drawable: one of those in a view's overlay has the view record itself again
     * whenever it changes, and below Android 10 all of the page's shadows with it, in every frame of a blink. It's no larger than what it
     * draws: all of it is painted anew when it changes, and a view as large as the page would be the whole screen.
     */
    private class Moving(context: Context, private val shadows: (Canvas) -> Unit) : View(context) {
        init {
            setWillNotDraw(false)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        /** They're to be drawn again, and are in [area] now. */
        fun renew(area: RectF) {
            renewed++
            layout(floor(area.left).toInt(), floor(area.top).toInt(), ceil(area.right).toInt(), ceil(area.bottom).toInt())
            invalidate()
        }

        override fun hasOverlappingRendering() = false

        override fun onDraw(canvas: Canvas) {
            canvas.translate(-left.toFloat(), -top.toFloat())
            shadows(canvas)
        }
    }

    /**
     * What [shadows] draws, over [inner]: the view's own background, for the ones under its cards. A view that gets another card records
     * all of its background again, and so does a piece of glass that changes. The shadows are in a recording of their own, so that's only
     * put in place then ([Kept]): they're drawn again when they change ([renew]). Below Android 10 they're drawn each time.
     */
    internal class Sheet(private val shadows: (Canvas) -> Unit) : Drawable(), Drawable.Callback {
        /** Some of it shows past the view's edge. */
        var pastEdge = false

        var inner: Drawable? = null
            set(value) {
                if (field === value) return
                field?.callback = null
                field = value
                value?.callback = this
                value?.bounds = bounds
                invalidateSelf()
            }

        /** The shadows' recording, a [Kept], and whether it's out of date. */
        private var kept: Any? = null
        private var stale = true

        /** The shadows changed. Always asks for a redraw, during a resize too. */
        fun renew() {
            renewed++
            stale = true
            super.invalidateSelf()
        }

        /** The view gives new bounds as it draws, so asking for a redraw then would draw the whole page twice (#4784). [inner] asks too. */
        private var resizing = false

        override fun setBounds(left: Int, top: Int, right: Int, bottom: Int) {
            resizing = true
            super.setBounds(left, top, right, bottom)
            resizing = false
        }

        override fun invalidateSelf() {
            if (!resizing) super.invalidateSelf()
        }

        override fun onBoundsChange(bounds: Rect) { inner?.bounds = bounds }

        override fun draw(canvas: Canvas) {
            inner?.draw(canvas)
            if (!Platform.hasRenderNode || !canvas.isHardwareAccelerated || bounds.isEmpty) return shadows(canvas)
            val kept = kept as Kept? ?: Kept().also { kept = it }
            kept.draw(canvas, bounds, stale, shadows)
            stale = false
        }

        /** The glass or the picture in here changed. Below Android 10 the shadows are recorded again with it. */
        override fun invalidateDrawable(who: Drawable) {
            if (resizing) return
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
        /** The most changed views kept for the next frame: a page has fewer cards, and what holds them. */
        internal const val MOST = 300

        /** Whether Android tells [changed] of all that changes in [VitroView]: from Android 8 on, drawn by the graphics chip (or a test's answer). */
        internal var told: (View) -> Boolean = { Platform.hasDescendantInvalidated && it.isHardwareAccelerated }

        /** Changed views kept so far for the next look (tests). */
        var noted = 0
            private set

        /** Cards looked at so far for a change (tests). */
        var looked = 0
            private set

        /** How often a ground worked out which cards its shadows reach (tests). */
        var ordered = 0
            private set

        /** Pairs of cards asked so far how strong a shadow is (tests). */
        var weighed = 0
            private set

        /** How often one asked for its shadows to be drawn again (tests). */
        var recorded = 0
            private set

        /** How often one of a ground's sheets was asked to draw its shadows again (tests). */
        var renewed = 0
            private set

        /** Cards whose shadow a sheet drew so far (tests). */
        var cast = 0
            private set

        /** Views that aren't kept for being in here: a page that's gone may wait long for the next draw. */
        private fun views(): MutableSet<View> = Collections.newSetFromMap(WeakHashMap())

        /** A shadow fainter than this on the card before it isn't worth drawing there: 2 of 255. */
        const val FAINTEST = 0.01f
        private val NONE = IntArray(0)

        /** How long a card has to be still before its ground draws its shadow again. */
        const val STILL_MS = 500L

        /** How long no card has to have come or gone out of sight before the shadows there are drawn. Batches are a few frames apart. */
        const val WAIT_MS = 300L
    }
}

/** A view's own background, whether or not its cards' shadows are drawn on it ([CardShadows]). */
internal var View.groundBackground: Drawable?
    get() = background.let { if (it is CardShadows.Sheet) it.inner else it }
    set(value) {
        val sheet = background as? CardShadows.Sheet
        if (sheet != null) sheet.inner = value else background = value
    }

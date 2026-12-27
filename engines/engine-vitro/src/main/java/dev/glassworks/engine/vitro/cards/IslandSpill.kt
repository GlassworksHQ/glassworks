/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import dev.glassworks.engine.vitro.GuardedHandler
import android.os.SystemClock
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.ViewParent
import dev.glassworks.engine.vitro.VitroFailures
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.SpillsPastEdges
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.paintsPastEdges
import dev.glassworks.engine.vitro.ui.displayHeightPx
import dev.glassworks.engine.vitro.ui.displayWidthPx

/**
 * What a card that runs past its edges paints onto an island, handed to the island's page to paint under its card.
 *
 * Home Assistant paints in DOM order, so a later card's `ha-card` lies over an earlier card's spill, and its content over
 * that: a layout-card's second tile that runs onto the next section (a `1fr` column at its card's min-content) is hidden
 * by an opaque card there, and shows through one whose `ha-card` is transparent (`card_mod: background: none`, Bubble
 * Card's pill, which leaves the rest of its card empty) or translucent (the Glass theme's 4.5% white), under the card's
 * own text and icons. Native cards paint in that order already. An island doesn't: its page is a GeckoView SurfaceView,
 * which punches a hole in the window where it sits, and Gecko paints an opaque canvas in it (the page paints what lies
 * under the card itself, [WebIslandCardView.themeCss]), so whatever an earlier card spilled onto the island is cut away.
 *
 * The page can't be made transparent, so it is given the spill to paint: [render] draws the earlier spilling cards,
 * clipped to the island, into a bitmap the island's size, and the island sends it to its page
 * ([WebIslandCardView.sendSpill]), which lays it over its backdrop and under everything else (`#vitro-spill`). The page's
 * own `ha-card`, with its card_mod, Bubble Card's own styles or the Glass fill, then lies over it, and the card's text
 * and icons over that, as in HA. Drawn over the page instead (an earlier build), a spilling tile's opaque fill hid the
 * island's text and icons where HA shows them over the tile (#1404: `x-sections-island-cardmod-dark` and `-light`), and a
 * Bubble Card's pill lay under the alarm chip next to it, where in HA it lies over it (#1221).
 *
 * What it costs, and what it leaves out:
 *
 * - Only the part of the island the spill can show in is drawn ([crop]): the planned cards' extents, clamped to the
 *   island, and, when the page says its card is opaque ([setCover]), only where that card leaves the island's pixels
 *   open (its rounded corners and anything outside its box). HA paints the island's `ha-card` over the earlier card's
 *   spill, so under an opaque card the spill shows only at those corners; a spill that reaches none of them is never drawn.
 * - One bitmap is painted on the main thread, reused from render to render ([scratch]); it is never one the encoder is
 *   reading. Equal pixels at the same place aren't sent again. A bitmap past [maxSpillPixels] (the screen's pixels, and
 *   at least an S1's), or one the heap can't give, is no spill, reported once.
 * - The PNG, its base64 and the bridge line are made on a background thread ([encoder]), from a bitmap the main thread
 *   doesn't touch until it is done. The bridge keeps only the newest spill line per page ([VitroIslandServer.Line]).
 * - [check] runs before every frame (the island's pre-draw), reads each card's place, size, alpha, shown and culled state,
 *   and what lies between it and the island, and renders again when any of them changed, at most every [MIN_GAP_MS]. A
 *   card that records itself again (its state changed, or a view inside it) says so through [CardSurface.replayWatchers].
 * - A card [CardSurface.culled] by the masonry view's culling, hidden, or too faint to see isn't drawn, and a card whose
 *   extent (its box and every view under it, each as its own transform draws it) doesn't reach the open part of the
 *   island isn't either. An island that isn't shown, a view-sized one, or one whose page isn't connected holds no cards
 *   and watches none.
 * - The cards round the island that don't hold the spilling card lie over it in HA (a stack's card, the island's
 *   section's): their fills are counted ([between]); one that isn't one color hides it.
 * - The cards are found again when a card view attaches or detaches anywhere ([treeChanged]), not on every layout pass; a
 *   layout pass only measures their extents again. The search is one walk down the tree, once per change.
 * - A card with a surface in it (an island, a camera) is never drawn: its surface isn't in its software drawing.
 * - It ignores the clips of the card's ancestors (a rounded card's `clipToOutline`, a swipe-card's off-page clip) and the
 *   card's own outline and elevation shadow: the card is drawn into the island's box as its software drawing is, whole.
 * - A throw, in setup, in a card's draw or in the encode, is reported once ([VitroFailures]) and ends the drawing of that
 *   card for good ([CardSurface.replayFailed]), or of the whole island for one in the setup or the encode; the island
 *   itself isn't failed by it.
 */
internal class IslandSpill(private val island: WebIslandCardView) {
    /** The cards to draw, in draw order, as last found ([rebuild]), and each one's extent in its own coordinates. */
    private var cards = NO_CARDS
    private var extents = NO_EXTENTS
    private var count = 0

    /** A card view attached or detached since [cards] was found ([treeChanged]). */
    private var stale = true

    /** [epoch] when [cards] was found. */
    private var seenEpoch = -1

    /** A layout pass ran since [extents] was measured. */
    private var extentsStale = false

    /** A throw ended the spill for this island. */
    private var off = false

    /** What the last [check] read of the cards and the island: when it differs, the spill is rendered again. */
    private var signature = 0

    private val here = IntArray(2)
    private val there = IntArray(2)

    /** The cards the last render drew (their indexes in [cards]) and where: tests. */
    private var plan = IntArray(0)
    private var planned = 0
    private var drawn = IntArray(0)

    /** Where the last render drew each card, from the island's top left corner. */
    internal fun drawnOffsets(): List<Pair<Int, Int>> = (0 until planned).map { drawn[2 * it] to drawn[2 * it + 1] }

    /** The renders that drew at least one card. */
    internal var recordings = 0
        private set

    /** The bitmaps a render had to allocate (none when it reused [scratch]): tests. */
    internal var allocations = 0
        private set

    /**
     * The island's part the last render drew, from its top left corner (left, top, right, bottom): what the spill's
     * bitmap covers. Main thread.
     */
    internal val crop = Rect()

    /**
     * Where the page's own card is opaque, in device px from the island's corner (left, top, right, bottom, then the
     * top left, top right, bottom right and bottom left corners' radii), or null when it isn't, or the page hasn't said.
     */
    private var cover: IntArray? = null

    /** The spill the page was last given ([WebIslandCardView.sendSpill]), and where; null when it was given none. */
    private var sent: Bitmap? = null
    private var sentX = 0
    private var sentY = 0

    /** The bitmap the next render paints into: never [sent] or [encoding]. */
    private var scratch: Bitmap? = null
    private val canvas = Canvas()

    /** The bitmap the encoder is reading, until its result is back on the main thread ([encoded]). */
    private var encoding: Bitmap? = null

    /** [sent] changed while [encoding] was out: it is encoded once that one is back. */
    private var encodeAgain = false

    /** Counts what the page was told ([sent] or none): an encode that comes back for an older one isn't sent. */
    private var generation = 0

    /** A spill too big to draw was reported. */
    private var tooBigReported = false

    /** The most pixels this island's spill may hold: its screen's ([maxSpillPixels]), read when a render needs it. */
    private val maxPixels: Long
        get() = island.resources.let { maxSpillPixels(it.displayWidthPx, it.displayHeightPx) }

    /** The page was told it has a spill, which a [render] with nothing to draw takes away. */
    private var pageHasSpill = false

    /** A [render] is posted. */
    private var pending = false

    /** When the last [render] ran ([SystemClock.uptimeMillis]). */
    private var lastRender = Long.MIN_VALUE / 2

    private val renderTask = Runnable { pending = false; render() }

    /** A card of the list records itself again: what the page was given of it is old. */
    private val watcher = Runnable { schedule() }

    /** A layout pass ran: the cards' extents are measured again when next needed. */
    fun onLayout() {
        extentsStale = true
    }

    /** The island left the window: it holds none of the cards and no bitmap, and renders nothing until it is back. */
    fun onDetached() {
        drop()
        signature = 0
        if (pending) island.removeCallbacks(renderTask)
        pending = false
        forget()
        release(scratch)
        scratch = null
    }

    /**
     * A page connected: it is given the spill as it is now, if there is one. A page clears its own as its bridge opens
     * (one handed over from an earlier build of the card had that build's), so nothing is sent for none. Until it says
     * how its card is drawn ([setCover]), its card is taken as letting everything through. Main thread.
     */
    fun pageConnected() {
        signature = 0
        forget()
        cover = null
        schedule()
    }

    /**
     * Where the page's card is opaque, CSS px from the page's top left corner ([x], [y], [w], [h], and the corners'
     * radii [radii], top left first, clockwise), or null when it isn't (or the page can't tell). Rounded inwards to
     * device px, so a pixel the card only partly covers counts as open. True when that changed it. Main thread.
     */
    fun setCover(x: Float, y: Float, w: Float, h: Float, radii: FloatArray?, dp: Float): Boolean {
        val before = cover
        cover = if (radii == null || radii.size != 4 || !(w > 0f) || !(h > 0f)) {
            null
        } else {
            val l = Math.ceil(x * dp.toDouble() - EDGE).toInt()
            val t = Math.ceil(y * dp.toDouble() - EDGE).toInt()
            val r = Math.floor((x + w) * dp.toDouble() + EDGE).toInt()
            val b = Math.floor((y + h) * dp.toDouble() + EDGE).toInt()
            if (r <= l || b <= t) null
            else IntArray(8).also { c ->
                c[0] = l; c[1] = t; c[2] = r; c[3] = b
                // A corner's curve is antialiased: one more pixel of it counts as open. A square corner has none.
                for (k in 0 until 4) c[4 + k] = if (radii[k] > 0f) Math.ceil(radii[k] * dp.toDouble()).toInt() + 1 else 0
            }
        }
        return !java.util.Arrays.equals(before, cover)
    }

    /** The page no longer has this island's spill, and no bitmap of it is kept (but [scratch]). Main thread. */
    private fun forget() {
        release(sent)
        sent = null
        pageHasSpill = false
        generation++
    }

    /** [b] recycled, unless the encoder holds it: then [encoded] does when it is back. */
    private fun release(b: Bitmap?) {
        if (b != null && b !== encoding) b.recycle()
    }

    /** Holds no cards and watches none. */
    private fun drop() {
        unwatch()
        cards = NO_CARDS
        extents = NO_EXTENTS
        count = 0
        stale = true
    }

    /** The cards and their extents, up to date, when something may let through. */
    private fun refresh() {
        if (stale || seenEpoch != epoch) rebuild()
        else if (extentsStale) measure()
    }

    /** The native cards that come before the island and paint past their edges, as last found: tests. */
    internal fun cards(): List<CardSurface> {
        refresh()
        return (0 until count).mapNotNull { cards[it] }
    }

    private val open = Rect()

    /**
     * Before a frame ([WebIslandCardView]'s pre-draw): the spill is rendered again when what it would draw changed. Reads
     * each card's place, size, alpha, shown and culled state, what lies between it and the island, the island's size and
     * where its page's card is opaque. Main thread.
     */
    fun check() {
        if (off) return
        try {
            var h = 0
            if (!island.spillWanted() || !island.isShown) {
                // Nothing to give a page: no cards held, none watched.
                if (count != 0 || cards.isNotEmpty()) drop()
            } else {
                refresh()
            }
            // Refresh even an empty list: a newly attached card can spill. Zero clears the last spill once.
            if (count != 0) {
                h = 17 + island.width * 3 + island.height * 5 + (cover?.contentHashCode() ?: 0) * 19
                island.getLocationInWindow(here)
                for (i in 0 until count) {
                    val card = cards[i] ?: continue
                    h *= 31
                    if (!replayable(card)) continue
                    card.getLocationInWindow(there)
                    val dx = there[0] - here[0]
                    val dy = there[1] - here[1]
                    // A card that shows nowhere on the island (under its page's opaque card, say) can move as it likes.
                    if (!opens(i, dx, dy, open)) continue
                    h += 1 + System.identityHashCode(card) + dx * 7 + dy * 13 + card.width * 3 + card.height * 5 + Math.round(card.alpha * 255) * 11 +
                        Math.round(between(card) * 255) * 17 +
                        extents[4 * i] + extents[4 * i + 1] * 3 + extents[4 * i + 2] * 5 + extents[4 * i + 3] * 7
                }
                h = h or 1
            }
            if (h != signature) {
                signature = h
                schedule()
            }
        } catch (e: Exception) {
            fail(e)
        }
    }

    /** A [render] soon: on the next turn of the main thread, and no sooner than [MIN_GAP_MS] after the last one. */
    private fun schedule() {
        if (pending || off) return
        pending = true
        val wait = (lastRender + MIN_GAP_MS - SystemClock.uptimeMillis()).coerceAtLeast(0L)
        island.postDelayed(renderTask, wait)
    }

    /**
     * Draws the spill and gives it to the page: the cards before the island that reach into the part of it the spill can
     * show in, as the fills between them and the island let them through, cropped to that part ([crop]). Nothing to draw
     * takes away what the page was given; the same pixels at the same place as last time aren't sent again. The PNG is
     * made off the main thread ([encode]). Main thread.
     */
    internal fun render() {
        lastRender = SystemClock.uptimeMillis()
        if (off) return
        val bitmap = try {
            if (island.isShown && island.spillWanted()) paint() else {
                // A redraw can clear the spill while pre-draw is asleep. Recheck even unchanged cards on wake.
                signature = 0
                null
            }
        } catch (e: Exception) {
            fail(e)
            null
        } catch (e: OutOfMemoryError) {
            // The heap couldn't give the bitmap: no spill, once reported, rather than the app.
            fail(e)
            null
        }
        if (bitmap == null) {
            // Nothing to show: nothing kept either.
            release(scratch)
            scratch = null
            if (pageHasSpill) {
                forget()
                island.sendSpill(null)
            } else {
                release(sent)
                sent = null
            }
            return
        }
        val last = sent
        if (pageHasSpill && last != null && sentX == crop.left && sentY == crop.top && last.sameAs(bitmap)) return // [scratch] stays
        sent = bitmap
        sentX = crop.left
        sentY = crop.top
        // The bitmap the page had becomes the next render's, unless the encoder is still reading it.
        scratch = last?.takeIf { it !== encoding }
        pageHasSpill = true
        generation++
        encode()
    }

    /** [sent] encoded for the page on [encoder], unless an encode is out: then once it is back. Main thread. */
    private fun encode() {
        if (encoding != null) {
            encodeAgain = true
            return
        }
        val bitmap = sent ?: return
        encoding = bitmap
        val gen = generation
        val x = sentX
        val y = sentY
        val dp = island.pageDp
        encoder.execute {
            var line: VitroIslandServer.Line? = null
            var error: Throwable? = null
            try {
                line = lineOf(bitmap, x, y, dp)
            } catch (e: Throwable) {
                // Any of them (an Error a codec throws, as well as an Exception or a full heap): one that left this thread
                // would end the encoder's thread and the app, and leave [encoding] set for good.
                error = e
            }
            main.post { encoded(bitmap, gen, line, error) }
        }
    }

    /** An encode is back: sent when it is still what the page is to have, and the bitmap is free again. Main thread. */
    private fun encoded(bitmap: Bitmap, gen: Int, line: VitroIslandServer.Line?, error: Throwable?) {
        encoding = null
        if (bitmap !== sent) {
            // Older pixels: kept as the next render's bitmap when it has none (and the island is still shown), else let go.
            if (scratch == null && island.isAttachedToWindow && !off && !bitmap.isRecycled) scratch = bitmap
            else if (bitmap !== scratch) bitmap.recycle()
        }
        if (error != null) {
            fail(error)
            return
        }
        if (line != null && gen == generation && pageHasSpill && !off) island.sendSpill(line)
        if (encodeAgain) {
            encodeAgain = false
            if (pageHasSpill && gen != generation) encode()
        }
    }

    /**
     * The spill as the page is to paint it, in [scratch], over the island's part [crop]; null when no card reaches a part
     * of the island the spill shows in, without allocating anything.
     */
    private fun paint(): Bitmap? {
        planned = 0
        crop.setEmpty()
        val w = island.width
        val h = island.height
        if (w <= 0 || h <= 0 || !island.isAttachedToWindow) return null
        refresh()
        if (count == 0) return null
        island.getLocationInWindow(here)
        if (plan.size < count) {
            plan = IntArray(count)
            drawn = IntArray(2 * count)
            through = FloatArray(count)
        }
        for (i in 0 until count) {
            val card = cards[i] ?: continue
            if (!replayable(card)) continue
            card.getLocationInWindow(there)
            val dx = there[0] - here[0]
            val dy = there[1] - here[1]
            if (!opens(i, dx, dy, open)) continue
            val lets = between(card)
            if (lets < NOTHING) continue
            crop.union(open)
            drawn[2 * planned] = dx
            drawn[2 * planned + 1] = dy
            through[planned] = lets
            plan[planned++] = i
        }
        if (planned == 0) return null
        val cw = crop.width()
        val ch = crop.height()
        if (cw.toLong() * ch > maxPixels) {
            // Past what a spill is worth holding: none, said once.
            if (!tooBigReported) {
                tooBigReported = true
                VitroFailures.report("replay", island.cardType, IllegalStateException("spill of ${cw}x$ch px left out"))
            }
            planned = 0
            return null
        }
        val bitmap = target(cw, ch)
        canvas.setBitmap(bitmap)
        recordings++
        replaying = true
        try {
            for (k in 0 until planned) {
                val i = plan[k]
                val card = cards[i] ?: continue
                // Each card placed from the island's corner, less the crop's, with a save of its own.
                val mark = canvas.save()
                try {
                    canvas.translate((drawn[2 * k] - crop.left).toFloat(), (drawn[2 * k + 1] - crop.top).toFloat())
                    // A card with an alpha of its own, or under a translucent card round the island: a layer as big as
                    // the card's extent.
                    val alpha = Math.round(card.alpha * through[k] * 255)
                    if (alpha < 255) {
                        canvas.saveLayerAlpha(
                            extents[4 * i].toFloat(), extents[4 * i + 1].toFloat(), extents[4 * i + 2].toFloat(), extents[4 * i + 3].toFloat(), alpha,
                        )
                    }
                    card.draw(canvas)
                } catch (e: Exception) {
                    // A card that can't be drawn a second time is left out from now on, once reported.
                    card.replayFailed = true
                    unwatch(card)
                    VitroFailures.report("replay", card.cardType, e)
                } finally {
                    canvas.restoreToCount(mark)
                }
            }
        } finally {
            replaying = false
            canvas.setBitmap(null)
        }
        return bitmap
    }

    /** [scratch], cleared and [w] x [h] px, reused when it can hold that many (an [OutOfMemoryError] when none can be had). */
    private fun target(w: Int, h: Int): Bitmap {
        val old = scratch
        if (old != null && !old.isRecycled) {
            if (old.width == w && old.height == h) {
                old.eraseColor(Color.TRANSPARENT)
                return old
            }
            if (old.allocationByteCount >= w * h * 4 && runCatching { old.reconfigure(w, h, Bitmap.Config.ARGB_8888) }.isSuccess) {
                old.eraseColor(Color.TRANSPARENT)
                return old
            }
        }
        scratch = null
        old?.recycle()
        allocations++
        return allocate(w, h).also { scratch = it }
    }

    /**
     * The part of the island card [i], drawn at ([dx], [dy]) from it, shows in, in [out]: its extent, clamped to the
     * island, and, under an opaque page card ([cover]), only where that card leaves the island open (outside its box, and
     * its rounded corners), as HA paints the island's card over an earlier card's spill. False when that is nothing.
     */
    private fun opens(i: Int, dx: Int, dy: Int, out: Rect): Boolean {
        val iw = island.width
        val ih = island.height
        val l = (dx + extents[4 * i]).coerceAtLeast(0)
        val t = (dy + extents[4 * i + 1]).coerceAtLeast(0)
        val r = (dx + extents[4 * i + 2]).coerceAtMost(iw)
        val b = (dy + extents[4 * i + 3]).coerceAtMost(ih)
        if (l >= r || t >= b) return false
        val c = cover
        if (c == null) {
            out.set(l, t, r, b)
            return true
        }
        out.setEmpty()
        val cl = c[0]
        val ct = c[1]
        val cr = c[2]
        val cb = c[3]
        // Outside the card's box: above, below, left and right of it.
        piece(out, l, t, r, b, 0, 0, iw, ct)
        piece(out, l, t, r, b, 0, cb, iw, ih)
        piece(out, l, t, r, b, 0, ct, cl, cb)
        piece(out, l, t, r, b, cr, ct, iw, cb)
        // Its corners, each a square as big as its radius.
        piece(out, l, t, r, b, cl, ct, cl + c[4], ct + c[4])
        piece(out, l, t, r, b, cr - c[5], ct, cr, ct + c[5])
        piece(out, l, t, r, b, cr - c[6], cb - c[6], cr, cb)
        piece(out, l, t, r, b, cl, cb - c[7], cl + c[7], cb)
        return !out.isEmpty
    }

    /** [out] grown by the overlap of (l, t, r, b) and (pl, pt, pr, pb), when they overlap. */
    private fun piece(out: Rect, l: Int, t: Int, r: Int, b: Int, pl: Int, pt: Int, pr: Int, pb: Int) {
        val ol = maxOf(l, pl)
        val ot = maxOf(t, pt)
        val or = minOf(r, pr)
        val ob = minOf(b, pb)
        if (ol < or && ot < ob) out.union(ol, ot, or, ob)
    }

    /** What each planned card is let through ([between]), by its place in [plan]. */
    private var through = FloatArray(0)

    /**
     * How much of [card] the cards round the island let through, of those that don't hold [card]: HA paints each of them
     * over what an earlier card spilled, and the island's page paints them as its backdrop, under the spill. A card round
     * the island whose fill isn't one color (a gradient) hides it, as it can't be told; the island's own card is the
     * page's to paint, over the spill.
     */
    private fun between(card: View): Float {
        var lets = 1f
        var p = island.parent
        while (p is View && lets >= NOTHING) {
            if (p is CardSurface) {
                if (holds(p, card)) break
                val fill = p.surfaceFill() ?: return 0f
                lets *= 1f - Color.alpha(fill) / 255f * (p.activeCardMod.opacity ?: 1f).coerceIn(0f, 1f)
            }
            p = p.parent
        }
        return lets
    }

    /** Whether [group] holds [v], at any depth. */
    private fun holds(group: View, v: View): Boolean {
        var p = v.parent
        while (p is View) {
            if (p === group) return true
            p = p.parent
        }
        return false
    }

    /** The cards before [island] that paint past their edges: its pre-draw reads them, [render] draws them. */
    private fun rebuild() {
        unwatch()
        stale = false
        seenEpoch = epoch
        val found = ArrayList<CardSurface>(4)
        val root = (generateSequence(island.parent) { it.parent }.firstOrNull { it is VitroView } ?: island.rootView) as? ViewGroup
        if (root != null) {
            val ancestors = HashSet<View>()
            var p: ViewParent? = island.parent
            while (p is View) {
                ancestors += p
                p = p.parent
            }
            walk(root, ancestors, false, found)
        }
        count = found.size
        cards = if (count == 0) NO_CARDS else arrayOfNulls(count)
        extents = if (count == 0) NO_EXTENTS else IntArray(count * 4)
        for (i in 0 until count) {
            cards[i] = found[i]
            watch(found[i])
        }
        measure()
    }

    /** Each card's extent: its box and every view's under it, as each one's own transform draws it. */
    private fun measure() {
        extentsStale = false
        if (count == 0) return
        val box = RectF()
        val m = Matrix()
        for (i in 0 until count) {
            val card = cards[i] ?: continue
            box.set(0f, 0f, card.width.toFloat(), card.height.toFloat())
            m.reset()
            extent(card, m, box)
            extents[4 * i] = Math.floor(box.left.toDouble()).toInt()
            extents[4 * i + 1] = Math.floor(box.top.toDouble()).toInt()
            extents[4 * i + 2] = Math.ceil(box.right.toDouble()).toInt()
            extents[4 * i + 3] = Math.ceil(box.bottom.toDouble()).toInt()
        }
    }

    /** Whether the island was reached: nothing after it comes before it. */
    private fun walk(group: ViewGroup, ancestors: Set<View>, inSpill: Boolean, out: MutableList<CardSurface>): Boolean {
        for (i in 0 until group.childCount) {
            val c = group.getChildAt(i)
            if (c === island) return true
            // Hidden views stay in: [replayable] reads whether one is shown, and showing one needs no new search.
            val spills = inSpill || c is SpillsPastEdges
            if (c in ancestors) {
                // The island is in it: what comes before the island inside it is before it.
                if (walk(c as ViewGroup, ancestors, spills, out)) return true
                continue
            }
            if (c is CardSurface && (spills || c.paintsPastEdges)) {
                if (!hasSurface(c)) out += c
                continue
            }
            if (c is ViewGroup) walk(c, ancestors, spills, out)
        }
        return false
    }

    /** [v] is, or holds, a view that composites on a surface of its own. */
    private fun hasSurface(v: View): Boolean =
        v is WebIslandCardView || v is SurfaceView || v is TextureView ||
            (v is ViewGroup && (0 until v.childCount).any { hasSurface(v.getChildAt(it)) })

    private val corners = RectF()

    /**
     * [box] grown by every view's box under [v], in the coordinates of the card the walk started from: [toCard] takes
     * [v]'s own coordinates there, and each child adds its place (less the group's scroll), its translation, and its
     * scale, rotation and pivot ([View.getMatrix]).
     */
    private fun extent(v: View, toCard: Matrix, box: RectF) {
        if (v !is ViewGroup) return
        for (i in 0 until v.childCount) {
            val c = v.getChildAt(i)
            if (c.visibility == View.GONE) continue
            val m = Matrix(toCard)
            m.preTranslate(c.left - v.scrollX + c.translationX, c.top - v.scrollY + c.translationY)
            m.preConcat(c.matrix)
            corners.set(0f, 0f, c.width.toFloat(), c.height.toFloat())
            m.mapRect(corners)
            box.union(corners)
            extent(c, m, box)
        }
    }

    /** Whether card [i], drawn at ([dx], [dy]) from the island, paints anywhere in it. */
    private fun reaches(i: Int, dx: Int, dy: Int): Boolean =
        dx + extents[4 * i] < island.width && dx + extents[4 * i + 2] > 0 &&
            dy + extents[4 * i + 1] < island.height && dy + extents[4 * i + 3] > 0

    /** Whether [card] is drawn now at all: shown, not culled, not too faint to see, and sized. */
    private fun replayable(card: CardSurface): Boolean =
        card.isShown && !card.culled && !card.replayFailed && card.alpha >= NOTHING && card.width > 0 && card.height > 0

    private fun watch(card: CardSurface) {
        (card.replayWatchers ?: ArrayList<Runnable>(1).also { card.replayWatchers = it }).add(watcher)
    }

    private fun unwatch(card: CardSurface) {
        card.replayWatchers?.let {
            it.remove(watcher)
            if (it.isEmpty()) card.replayWatchers = null
        }
    }

    private fun unwatch() {
        for (i in 0 until count) cards[i]?.let(::unwatch)
    }

    /**
     * Setup or the encode threw, or the heap had no room for the bitmap: reported once, and the island's page is given no
     * spill from now on (and loses the one it has).
     */
    private fun fail(e: Throwable) {
        off = true
        drop()
        VitroFailures.report("replay", island.cardType, e)
        if (pageHasSpill) {
            forget()
            runCatching { island.sendSpill(null) }
        } else {
            release(sent)
            sent = null
        }
        release(scratch)
        scratch = null
    }

    companion object {
        private val NO_CARDS = arrayOfNulls<CardSurface>(0)
        private val NO_EXTENTS = IntArray(0)

        /**
         * Counts the card views that attached to or detached from a window ([treeChanged]): an island finds its cards again
         * when it moved on. Every card view bumps it, which is what any card appearing, going or moving does. Main thread.
         */
        @JvmStatic
        internal var epoch = 0
            private set

        /** A card view attached or detached: every island looks for its cards again before it next draws one. */
        @JvmStatic
        internal fun treeChanged() {
            epoch++
        }

        /** Under this share, what the cards round an island let through isn't worth drawing anything for. */
        const val NOTHING = 0.004f

        /** The shortest time between two renders of one island's spill: a card that animates costs a PNG this often. */
        const val MIN_GAP_MS = 100L

        /**
         * The fewest pixels a spill's bitmap may hold, on any screen: a whole S1 screen (1440 x 720), 4 MB. A crop past
         * the cap ([maxSpillPixels]) is no spill, reported once.
         */
        const val MAX_SPILL_PIXELS = 1440L * 720

        /**
         * The most pixels a spill's bitmap may hold on a screen of [widthPx] x [heightPx]: the whole screen, and never
         * under [MAX_SPILL_PIXELS]. A crop past it (a card spilling over the open part of an island taller than the
         * screen) is no spill; a larger screen than the S1's still gets the spill of a card as large as itself.
         */
        @JvmStatic
        fun maxSpillPixels(widthPx: Int, heightPx: Int): Long =
            maxOf(MAX_SPILL_PIXELS, widthPx.coerceAtLeast(0).toLong() * heightPx.coerceAtLeast(0))

        /** Rounding slack for a page card's edge in device px: an edge within it of a whole pixel is on that pixel. */
        private const val EDGE = 0.01

        /** An encode's answer ([encoded]) runs here: one that throws is logged and dropped ([GuardedHandler]). */
        private val main: Handler = GuardedHandler(Looper.getMainLooper())

        /**
         * Where a spill's PNG, base64 and bridge line are made ([WebIslandCardView.spillLine]): one background thread
         * for every island, at background priority. Tests swap it.
         */
        @JvmStatic
        internal var encoder: java.util.concurrent.Executor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread({
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                r.run()
            }, "vitro-island-spill").apply { isDaemon = true }
        }

        /** A spill's bridge line, made on [encoder] ([WebIslandCardView.spillLine]); tests make it throw. */
        @JvmStatic
        internal var lineOf: (bitmap: Bitmap, x: Int, y: Int, dp: Float) -> VitroIslandServer.Line =
            { bitmap, x, y, dp -> WebIslandCardView.spillLine(bitmap, x, y, dp) }

        /** A spill's bitmap, [w] x [h] px; tests make it fail as a full heap does. */
        @JvmStatic
        internal var allocate: (w: Int, h: Int) -> Bitmap = { w, h -> Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) }

        /** Set while [render] draws: a card drawn there doesn't tell the islands it is drawn again ([CardSurface.draw]). Main thread. */
        @JvmStatic
        internal var replaying = false
    }
}

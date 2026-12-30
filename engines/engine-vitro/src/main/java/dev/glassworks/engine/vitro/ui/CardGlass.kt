/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.IslandSpill
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * A theme's glass, `--ha-card-backdrop-filter` on `ha-card` (#4227): behind each see-through card the page's still background shows
 * blurred. The background is blurred once, small ([GlassPicture]), and all cards' pieces of it are drawn in one place behind them, so a
 * scroll draws none of the cards anew. A piece has the card's own fill in it and the card then draws none: each spot is drawn as often
 * as without glass.
 *
 * - The pieces follow their cards before each frame: scrolled, moved, resized, scaled, faded or hidden.
 * - A card that isn't straight over the background keeps its own fill and has no glass: one on another card or a colored section, or a
 *   pinned one. So has every card until the picture is there, and where there's none (no memory left, or a picture only the GPU draws).
 * - With an image that scrolls with the page, the pieces scroll with it.
 *
 * A theme without the filter has none of this: no view, no listener, no picture. Main thread, but for [worker].
 */
internal class CardGlass(private val host: VitroView) : ViewTreeObserver.OnPreDrawListener {
    /** What a picture is made of: another one for another background, size, blur or card color. */
    private data class Key(val of: Any, val w: Int, val h: Int, val deviation: Float, val fill: Int, val fixedW: Int = 0, val fixedH: Int = 0)

    /** The blurred background, and the same with the theme's card color [fill] on it; optional [fixed] stays viewport-sized. */
    private class Pictures(val plain: GlassPicture, val fill: Int, val filled: Bitmap?, val fixed: GlassPicture? = null)

    private var filter: BackdropFilter? = null
    private var css: String? = null
    private var of: Any? = null
    private var fresh: (() -> Drawable)? = null
    private var fixedFresh: (() -> Drawable)? = null
    private var under = 0
    private var fill = 0
    private var lastFixedX = 0
    private var lastFixedY = 0
    private val fixedPos = IntArray(2)

    /** The view whose background the pieces are drawn in, over [Pane.picture]. */
    private var space: View? = null
    private var listening = false
    private val pane = Pane()

    /** The picture there is, the one being made, and one that couldn't be: it isn't tried again on every frame. */
    private var made: Key? = null
    private var making: Key? = null
    private var failed: Key? = null

    /** The see-through cards in [space], as last found ([IslandSpill.epoch]). */
    private val pieces = ArrayList<Piece>()
    private var seen = -1

    /** What scrolls the cards in [space], found with them. */
    private val scrollers = ArrayList<View>()

    /** Pictures made so far (tests). */
    internal var picturesMade = 0
        private set
    internal val shownPieces: List<RectF> get() = pieces.filter { it.on }.map { it.box }
    internal val picture: GlassPicture? get() = pane.glass?.plain
    internal val fixedPicture: GlassPicture? get() = pane.glass?.fixed

    /**
     * The page's background is now what [fresh] makes, a new one each time and for any thread, over the color [under]. [of] is equal for
     * equal backgrounds. The page draws it itself, or [scrolling] does as [picture], when it scrolls with the cards: true when that one's
     * background is taken care of here, with the glass over it. When a fixed backdrop lies under a scrolling layer, [fixed] draws that
     * viewport-sized backdrop separately so cards blur the true viewport geometry as the page scrolls.
     */
    fun follow(
        theme: ResolvedTheme,
        of: Any,
        under: Int,
        scrolling: View? = null,
        picture: Drawable? = null,
        fixed: (() -> Drawable)? = null,
        fresh: () -> Drawable,
    ): Boolean {
        read.clear()
        val value = value(theme)
        if (value != css) { css = value; filter = BackdropFilter.parse(value); again() }
        if (filter == null) { stop(); return false }
        this.fresh = fresh
        this.fixedFresh = if (scrolling != null) fixed else null
        this.of = of
        this.under = under
        fill = theme.cardBackgroundColor
        val where = scrolling ?: host.shell
        if (space !== where) {
            leave()
            space = where
        }
        pane.picture = picture
        if (where.groundBackground !== pane) where.groundBackground = pane
        if (!listening) { listening = true; host.viewTreeObserver.addOnPreDrawListener(this) }
        return scrolling != null
    }

    /** No glass any more: the cards are themselves again, and the picture's memory goes. */
    fun stop() {
        leave()
        if (listening) host.viewTreeObserver.removeOnPreDrawListener(this)
        listening = false
        fresh = null
        fixedFresh = null
        of = null // a photo's bitmap
        making = null
        failed = null
        waits = false
    }

    /** The picture goes, and another is made for the next frame. */
    private fun again() {
        dropPicture()
        failed = null
    }

    /** Set while a dropped picture waits for somebody to see the page. */
    private var waits = false

    /**
     * Android is low on memory. On a page that shows, the picture stays: it's small, and would be made again for the next frame. One nobody
     * sees gives it back until it shows.
     */
    fun lowMemory() {
        if (host.nativeShown) return
        again()
        making = null
        waits = true
    }

    private fun leave() {
        dropPicture()
        pieces.clear()
        scrollers.clear()
        seen = -1
        space?.let { if (it.groundBackground === pane) it.groundBackground = null }
        space = null
        pane.picture = null
    }

    private fun dropPicture() {
        made = null
        for (p in pieces) p.off()
        pane.set(null)
    }

    override fun onPreDraw(): Boolean {
        val into = space ?: return true
        if (waits && !host.nativeShown) return true
        waits = false
        make(into)
        if (pane.glass == null) return true
        // A fling takes its step as the page is drawn, after this: the pieces would be where the cards were a frame ago, hundreds of px off on
        // a slow panel. Taken now, that one finds nothing left to do: from Android 7.1 on the animation clock stands still during a frame.
        for (s in scrollers) if (s.isShown) s.computeScroll()
        if (seen != IslandSpill.epoch) find(into)
        var changed = false
        if (pane.glass?.fixed != null) {
            fixedOffset(into, fixedPos)
            if (fixedPos[0] != lastFixedX || fixedPos[1] != lastFixedY) {
                lastFixedX = fixedPos[0]
                lastFixedY = fixedPos[1]
                changed = true
            }
        }
        for (p in pieces) if (p.follow(into)) changed = true
        if (changed) pane.invalidateSelf()
        return true
    }

    /** Visual top-left of [into] inside [host.shell] (same bounds as [host.backdrop]): toolbar, sidebar, subview bar, and scroll. */
    private fun fixedOffset(into: View, out: IntArray) {
        var ox = 0
        var oy = 0
        var v: View = into
        while (v !== host.shell) {
            val parent = v.parent as? ViewGroup ?: break
            ox += v.left - parent.scrollX
            oy += v.top - parent.scrollY
            v = parent
        }
        out[0] = ox
        out[1] = oy
    }

    /** What the picture of [into]'s background is made of now, or null without glass. */
    private fun key(into: View): Key? {
        val fw = if (fixedFresh != null) host.shell.width else 0
        val fh = if (fixedFresh != null) host.shell.height else 0
        return Key(of ?: return null, into.width, into.height, (filter ?: return null).blurPx * host.dp, fill, fw, fh)
    }

    /** Whether the page has another size or background than the picture there is, or none yet: the next frames change how it looks (tests). */
    internal val late: Boolean get() = space?.let(::key).let { it != null && it != made && it != failed }

    private fun make(into: View) {
        val make = fresh ?: return
        val makeFixed = fixedFresh
        val filter = filter ?: return
        val key = key(into) ?: return
        if (key.w == 0 || key.h == 0 || key == made || key == failed) return
        if (makeFixed != null && (key.fixedW == 0 || key.fixedH == 0)) return
        // One at a time: a page that's still growing asks again once this one is here.
        if (making.let { it == key || it != null && it.of == key.of }) return
        // Another size of the same background: the picture there is does until the new one is here.
        if (made != null && made?.of != key.of) dropPicture()
        making = key
        val under = under
        worker.execute {
            val both = pictures(make, makeFixed, under, filter, key)
            host.mainHandler.post { arrived(key, both) }
        }
    }

    /** On [worker]. Null when there can't be one: a throw here would end the app, and it's only a blur. */
    @Suppress("TooGenericExceptionCaught") // whatever a drawable throws off the main thread
    private fun pictures(
        make: () -> Drawable,
        makeFixed: (() -> Drawable)?,
        under: Int,
        filter: BackdropFilter,
        key: Key,
    ): Pictures? = try {
        if (makeFixed != null) {
            val fixedNow = makeFixed().apply { setBounds(0, 0, key.fixedW, key.fixedH) }
            val fixedPic = GlassPicture.draw(fixedNow, under, key.deviation)?.let { GlassPicture.blur(it, filter, key.deviation) }
                ?: return null
            val scrollNow = make().apply { setBounds(0, 0, key.w, key.h) }
            val scrollPic = GlassPicture.draw(scrollNow, 0, key.deviation, opaque = false)?.let { GlassPicture.blur(it, filter, key.deviation) }
                ?: return null
            Pictures(scrollPic, key.fill, null, fixedPic)
        } else {
            val now = make().apply { setBounds(0, 0, key.w, key.h) }
            val picture = GlassPicture.draw(now, under, key.deviation)?.let { GlassPicture.blur(it, filter, key.deviation) }
            picture?.let { Pictures(it, key.fill, filled(it.bitmap, key.fill)) }
        }
    } catch (e: RuntimeException) {
        if (!logged) { logged = true; Log.w("VitroGlass", "no blur behind the cards", e) }
        null
    }

    /** [plain] with [fill] over it, or null where that's the same, nothing shows through, or no memory is left: then a filter does it. */
    private fun filled(plain: Bitmap, fill: Int): Bitmap? = if (Color.alpha(fill) !in 1..254) null else try {
        plain.copy(Bitmap.Config.ARGB_8888, true)?.also { Canvas(it).drawColor(fill) }
    } catch (_: OutOfMemoryError) {
        null
    }

    private fun arrived(key: Key, picture: Pictures?) {
        if (making != key) return // another background, size or theme by now, or none
        making = null
        if (picture == null) { failed = key; return }
        made = key
        picturesMade++
        pane.set(picture)
        host.invalidate()
    }

    /**
     * What each theme on the page blurs ([valueOf]), by its variables. A card_mod sheet can be long, and the cards are looked for again
     * after each batch a view adds below its first screen: read for every card, that stopped a Shelly XL for 0.3 s each time.
     */
    private val read = java.util.IdentityHashMap<Map<String, String>, String?>()
    internal var sheetsRead = 0
        private set

    private fun value(theme: ResolvedTheme): String? {
        if (theme.vars !in read) { sheetsRead++; read[theme.vars] = valueOf(theme) }
        return read[theme.vars]
    }

    private fun find(into: View) {
        seen = IslandSpill.epoch
        val had = pieces.associateBy { it.card }
        pieces.clear()
        scrollers.clear()
        fun walk(v: View) {
            if (v is ScrollView || v is HorizontalScrollView) scrollers += v
            if (v is CardSurface) {
                // One without a surface has no piece now, but a template can give it one ([Piece.follow]).
                if (value(v.cardScope.theme) == css) pieces += had[v] ?: Piece(v)
                // What's on a card has no glass of its own.
                if (v.background != null) return
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(into)
        val now = pieces.mapTo(HashSet()) { it.card }
        for ((card, p) in had) if (card !in now) p.off()
    }

    /** Where a card is: on screen, scrolled away or faded out, in something that isn't shown, or not straight over the background. */
    private enum class Place { SEEN, UNSEEN, HIDDEN, ELSEWHERE }

    /** One card's piece of the glass, in [space]'s px. */
    private class Piece(val card: CardSurface) {
        val box = RectF()
        val clip = RectF()
        var radius = 0f
        var corners: SurfaceCorners? = null
        var scale = 1f
        var fill = 0
        var alpha = 1f
        var on = false

        /** The surface that leaves its fill to this piece. */
        private var surface: HaCardDrawable? = null
        private val before = RectF()
        private val clipBefore = RectF()

        fun off(): Boolean {
            surface?.fillElsewhere = false
            surface = null
            return on.also { on = false }
        }

        /**
         * Where the card is now, and how it looks. True when that changed. A card that's scrolled out of sight or hidden leaves its fill
         * here all the same: taking it back would draw the card anew each time it crosses the screen's edge.
         */
        fun follow(space: View): Boolean {
            before.set(box)
            clipBefore.set(clip)
            val wasRadius = radius
            val wasCorners = corners
            val wasScale = scale
            val wasFill = fill
            val wasAlpha = alpha
            val s = card.background as? HaCardDrawable
            val color = s?.glassFill
            val place = if (s == null || color == null) Place.ELSEWHERE else place(s, space)
            if (s == null || color == null || place == Place.ELSEWHERE) return off()
            fill = if (s.fillsItself) Color.TRANSPARENT else color
            if (surface !== s && place != Place.HIDDEN) { surface?.fillElsewhere = false; surface = s; s.fillElsewhere = true }
            if (surface === s) s.fillElsewhere = !s.fillsItself
            val was = on
            on = place == Place.SEEN
            return was != on || on && (before != box || clipBefore != clip || wasRadius != radius || wasCorners !== corners || wasScale != scale || wasFill != fill || wasAlpha != alpha)
        }

        /** Works out [box], [clip], [radius] and [alpha]. */
        private fun place(s: HaCardDrawable, space: View): Place {
            // The surface's own bounds are set as it's drawn, a frame too late.
            val h = card.height - s.bottomInset
            if (card.loadingSlot != null || card.width == 0 || h <= 0) return Place.HIDDEN
            box.set(0f, 0f, card.width.toFloat(), h.toFloat())
            clip.set(-HUGE, -HUGE, HUGE, HUGE)
            alpha = s.alpha / 255f
            var v: View = card
            while (v !== space) {
                if (v.visibility != View.VISIBLE) return Place.HIDDEN
                alpha *= v.alpha
                val parent = v.parent as? ViewGroup ?: return Place.ELSEWHERE
                if (parent is HaGridLayout && parent.isHeldBack(v)) return Place.HIDDEN
                if (parent.clipChildren) clip.meet(0f, 0f, v.width.toFloat(), v.height.toFloat())
                if (!v.matrix.isIdentity) { v.matrix.mapRect(box); v.matrix.mapRect(clip) }
                val x = (v.left - parent.scrollX).toFloat()
                val y = (v.top - parent.scrollY).toFloat()
                box.offset(x, y)
                clip.offset(x, y)
                if (parent is dev.glassworks.engine.vitro.cards.SwipeCardView) clip.meet(0f, 0f, parent.width.toFloat(), parent.height.toFloat())
                // Another card, a section with a color: Home Assistant blurs that too, this picture doesn't have it.
                if (parent !== space && parent.groundBackground.let { it != null && (it as? ColorDrawable)?.color != Color.TRANSPARENT }) return Place.ELSEWHERE
                v = parent
            }
            scale = box.width() / card.width
            radius = s.glassRadius * scale
            corners = s.surfaceCorners
            return if (alpha > 0f && RectF.intersects(box, clip)) Place.SEEN else Place.UNSEEN
        }

        private fun RectF.meet(l: Float, t: Float, r: Float, b: Float) = set(maxOf(left, l), maxOf(top, t), minOf(right, r), minOf(bottom, b))
    }

    /** The cards' pieces, over [picture] where the page's background is drawn with them. */
    private inner class Pane : Drawable() {
        var picture: Drawable? = null
            set(value) {
                field = value
                value?.bounds = bounds
                invalidateSelf()
            }
        var glass: Pictures? = null
            private set
        private val plain = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val filled = Paint(plain)
        private val fixedPaint = Paint(plain)
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val fixedMatrix = Matrix()
        private val drawPos = IntArray(2)
        private var fixedShader: BitmapShader? = null
        private val fills = HashMap<Int, ColorFilter?>()

        fun set(glass: Pictures?) {
            if (this.glass === glass) return
            this.glass = glass
            fun shader(b: Bitmap?, step: Int) = b?.let {
                val s = step.toFloat()
                BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(Matrix().apply { setScale(s, s) }) }
            }
            plain.shader = glass?.let { shader(it.plain.bitmap, it.plain.step) }
            filled.shader = glass?.let { shader(it.filled, it.plain.step) }
            fixedShader = glass?.fixed?.let { shader(it.bitmap, it.step) }
            fixedPaint.shader = fixedShader
            fills.clear()
            invalidateSelf()
        }

        override fun onBoundsChange(bounds: Rect) { picture?.bounds = bounds }

        override fun draw(canvas: Canvas) {
            picture?.draw(canvas)
            val glass = glass ?: return
            val fixed = glass.fixed
            if (fixed != null) {
                val into = space
                if (into != null) fixedOffset(into, drawPos) else { drawPos[0] = 0; drawPos[1] = 0 }
                val step = fixed.step.toFloat()
                fixedMatrix.setScale(step, step)
                fixedMatrix.postTranslate(-drawPos[0].toFloat(), -drawPos[1].toFloat())
                fixedShader?.setLocalMatrix(fixedMatrix)
            }
            for (p in pieces) {
                if (!p.on) continue
                val cut = !p.clip.contains(p.box)
                if (cut) { canvas.save(); canvas.clipRect(p.clip) }
                if (fixed != null) {
                    val alpha = (p.alpha * 255f + 0.5f).toInt()
                    fixedPaint.alpha = alpha
                    plain.colorFilter = null
                    plain.alpha = alpha
                    drawPiece(canvas, p, fixedPaint)
                    drawPiece(canvas, p, plain)
                    if (Color.alpha(p.fill) != 0) {
                        fillPaint.color = p.fill
                        fillPaint.alpha = (Color.alpha(p.fill) * p.alpha + 0.5f).toInt()
                        drawPiece(canvas, p, fillPaint)
                    }
                } else {
                    val paint = if (glass.filled != null && p.fill == glass.fill) filled else plain
                    paint.alpha = (p.alpha * 255f + 0.5f).toInt()
                    if (paint === plain) paint.colorFilter = fills.getOrPut(p.fill) { if (Color.alpha(p.fill) == 0) null else PorterDuffColorFilter(p.fill, PorterDuff.Mode.SRC_ATOP) }
                    drawPiece(canvas, p, paint)
                }
                if (cut) canvas.restore()
            }
        }

        private fun drawPiece(canvas: Canvas, p: Piece, paint: Paint) {
            p.corners?.let { it.css.draw(canvas, p.box, it.dp * p.scale, paint) } ?: canvas.drawRoundRect(p.box, p.radius, p.radius, paint)
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    companion object {
        const val VARIABLE = "ha-card-backdrop-filter"
        private const val HUGE = 1e7f

        /** One line in the log is enough. */
        @Volatile private var logged = false

        private val ANY = Regex("""backdrop-filter\s*:\s*(\w+)""")

        /**
         * What [theme] blurs behind a card, or null. Its card_mod sheet can turn that off for `ha-card`. One that puts it on a layer of
         * its own in the card instead, as Frosted Glass does, looks the same.
         */
        internal fun valueOf(theme: ResolvedTheme): String? {
            val value = theme.vars[VARIABLE] ?: return null
            val own = theme.vars["card-mod-card"]?.let { sheet -> ANY.findAll(sheet).map { it.groupValues[1] }.toList() }.orEmpty()
            return value.takeIf { own.isEmpty() || own.any { it != "none" } }
        }

        /** Draws and blurs, one picture at a time. Tests run it at once. */
        internal var worker: Executor = Executors.newSingleThreadExecutor { r -> Thread(r, "vitro-glass").apply { isDaemon = true; priority = Thread.MIN_PRIORITY + 1 } }
    }
}

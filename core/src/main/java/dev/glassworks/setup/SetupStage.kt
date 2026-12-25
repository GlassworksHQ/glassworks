/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Shader
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import dev.glassworks.ui.Motion
import dev.glassworks.ui.PlateStack
import dev.glassworks.ui.SetupLight
import dev.glassworks.welcome.WelcomeMotion
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/**
 * The stack of plates beside setup's words (#1878): what the panel has so far. The lowest plate lands when Home
 * Assistant is found, the middle one when the panel is signed in, and everything turned on lands on that one as a small
 * tile. The last plate is the dashboard: [unfold] turns it into one.
 *
 * Its own drawing around [PlateStack], which has the plates: one under the tiles with the lower two, one over them with
 * the last. Nothing here loops but the Wi-Fi step's [rings]. Not read out: the words beside it say all of it. Main thread.
 */
class SetupStage(context: Context) : ViewGroup(context) {
    private val lower = PlateStack(context, SIDE, SIDE, CORNER)
    private val upper = PlateStack(context, SIDE, SIDE, CORNER)
    private val marks = Marks(context)
    private val ripples = Ripples(context)
    private val page = PageOnPlate(context)

    /** Where the mark's box of 120 units is, in this view's pixels. */
    private var boxLeft = 0f
    private var boxTop = 0f
    private var unit = 1f

    /** The children have the whole screen, for [unfold]; else only the stack's own corner of it, so a landing redraws little. */
    private var open = false

    /** How many plates there are, from the bottom up. */
    var plates = 0
        private set

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        // Each has three plates of its own, and starts with them as the mark: only the ones it's here for may show.
        for (v in arrayOf(lower, upper)) v.plates.forEach { it.look.set(NOTHING) }
        clipChildren = false
        addView(ripples)
        addView(lower)
        addView(marks)
        addView(page)
        addView(upper)
        page.visibility = GONE
    }

    /** The mark's box: [left] and [top] in pixels, [unit] pixels to a unit. */
    fun place(left: Float, top: Float, unit: Float) {
        if (left == boxLeft && top == boxTop && unit == this.unit) return
        boxLeft = left; boxTop = top; this.unit = unit
        requestLayout()
    }

    /** Where the mark's box is, for what flies here ([WelcomeScene.leave]). */
    val box: PlateStack.Place get() = PlateStack.Place(boxLeft, boxTop, unit)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        fun exact(v: Float) = MeasureSpec.makeMeasureSpec(v.toInt().coerceAtLeast(1), MeasureSpec.EXACTLY)
        // The stack's own corner of the screen: the box, and the room a plate in the air above it needs, as far as there is any.
        corner.set((boxLeft - ROOM_X * unit).toInt(), (boxTop - ROOM_TOP * unit).toInt(), (boxLeft + (BOX + ROOM_X) * unit).toInt(), (boxTop + (BOX + ROOM_TOP) * unit).toInt())
        if (open || !corner.intersect(0, 0, w, h)) corner.set(0, 0, w, h)
        for (v in arrayOf(lower, upper, marks)) v.measure(exact(corner.width().toFloat()), exact(corner.height().toFloat()))
        page.measure(exact(w.toFloat()), exact(h.toFloat()))
        val ring = min(unit, 2f * min(boxLeft + SIDE * unit, w - boxLeft - SIDE * unit) / RINGS_W)
        ripples.measure(exact(RINGS_W * ring), exact(RINGS_H * ring))
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val x = corner.left
        val y = corner.top
        for (v in arrayOf(lower, upper, marks)) v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
        page.layout(0, 0, page.measuredWidth, page.measuredHeight)
        val cx = (boxLeft + SIDE * unit).toInt()
        val cy = (boxTop + RINGS_Y * unit).toInt()
        ripples.layout(cx - ripples.measuredWidth / 2, cy - ripples.measuredHeight / 2, cx + ripples.measuredWidth / 2, cy + ripples.measuredHeight / 2)
        at = PlateStack.Place(boxLeft - x, boxTop - y, unit)
        marks.at(at)
        // Open, the way to the dashboard has them where it wants them ([Unfolding]).
        if (!open) for (i in 0..2) if (!landings[i].isRunning) rest(i)
    }

    private val corner = Rect()

    /** The box as the stack's own views have it. */
    private var at = PlateStack.Place(0f, 0f, 1f)

    // ---- the plates

    /** Plate [i] from the bottom up, in the view that draws it. */
    private fun plate(i: Int) = (if (i == 2) upper else lower).plates[2 - i]
    private fun view(i: Int) = if (i == 2) upper else lower

    /** Plate [i] as it lies there: lit, or not there at all. */
    private fun rest(i: Int) {
        val p = plate(i)
        lower.stacked(2 - i, at, p.pose)
        if (i < plates) glass(p.look, i, 1f, 0f) else p.look.set(NOTHING)
        view(i).invalidate()
    }

    private fun glass(look: PlateStack.Look, i: Int, alpha: Float, flash: Float) {
        look.glass = alpha
        look.lit = LIT[i]
        look.sheen = if (i == 2) 1f else 0.35f
        look.rim = alpha
        look.flash = flash
    }

    private val from = PlateStack.Pose()
    private val landed = PlateStack.Pose()

    /** One plate's landing: it drops into place, a little past it and back, and flashes. */
    private val landings = List(3) { i ->
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = LAND_MS
            interpolator = LinearInterpolator()
            addUpdateListener {
                val ms = it.animatedFraction * LAND_MS
                landing(i, ms)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) { marks.ghost(i, if (i < plates) 0f else 1f); rest(i) }
            })
        }
    }

    private fun landing(i: Int, ms: Float) {
        val p = plate(i)
        lower.stacked(2 - i, at, landed)
        from.set(landed).lift(DROP)
        p.pose.mix(from, landed, PlateStack.SETTLE.getInterpolation((ms / DROP_MS).coerceIn(0f, 1f)))
        val f = ((ms - FLASH_AT) / FLASH_MS).coerceIn(0f, 1f)
        val flash = if (f <= 0f || f >= 1f) 0f else if (f < 0.2f) f / 0.2f * FLASH else (1f - f) / 0.8f * FLASH
        glass(p.look, i, (ms / FADE_MS).coerceIn(0f, 1f), flash)
        marks.ghost(i, 1f - ((ms - 250f) / 400f).coerceIn(0f, 1f))
        view(i).invalidate()
    }

    /** [count] plates are there. The new ones land one after the other when [land], else they're simply there. */
    fun show(count: Int, land: Boolean) {
        val before = plates
        if (count == before) return
        plates = count
        val moves = land && moving()
        for (i in 0..2) {
            landings[i].cancel()
            val new = i in before until count
            if (new && moves) {
                landing(i, 0f)
                landings[i].startDelay = 150L * (i - before)
                landings[i].start()
            } else {
                marks.ghost(i, if (i < count) 0f else 1f)
                rest(i)
            }
        }
    }

    private fun moving() = isAttachedToWindow && isShown && width > 0 && Motion.animatorsOn(context)

    // ---- the tiles on the middle plate

    /** There's room for [count] tiles, each at its own place on the plate. */
    fun tiles(count: Int) = marks.slots(count)

    /** Which tiles are there. New ones drop on one after the other when [land]. */
    fun turnOn(on: BooleanArray, land: Boolean) = marks.turnOn(on, land && moving())

    /** How many tiles lie on the stack. */
    val lit: Int get() = marks.lit

    // ---- the light

    fun turnTo(light: SetupLight) {
        lower.setColors(light.a, light.middle, light.b)
        upper.setColors(light.a, light.middle, light.b)
        marks.turnTo(light)
        ripples.color = light.a
    }

    /** The rings that go out from the stack while the panel looks for a network. */
    var rings: Boolean
        get() = ripples.on
        set(v) { ripples.on = v }

    // ---- the last plate becomes the dashboard

    private var unfolding: ValueAnimator? = null

    /**
     * The last plate lifts off, turns to face you and fills the screen, and as its light fades it is the dashboard:
     * [picture], or with none whatever is under this view. [each] gets how much of the night is left, 1 to 0, and
     * [done] comes once the dashboard fills the screen. The two plates left behind sink away.
     */
    fun unfold(picture: Bitmap?, each: (Float) -> Unit, done: () -> Unit) {
        landings.forEach { it.end() }
        show(3, land = false)
        marks.land()
        if (!moving()) { done(); return }
        openUp(picture)
        val lying = lower.stacked(0, PlateStack.Place(boxLeft, boxTop, unit))
        val path = Unfolding(lying)
        unfolding = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = OPEN_MS
            interpolator = LinearInterpolator()
            addUpdateListener {
                val tint = path.at(it.animatedFraction * OPEN_MS)
                // The night only goes where there's no picture: with one, the plate covers it.
                each(if (picture == null) tint else 1f)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) { unfolding = null; done() }
            })
            start()
        }
    }

    private fun openUp(picture: Bitmap?) {
        open = true
        requestLayout()
        page.picture(picture)
        page.visibility = if (picture == null) GONE else VISIBLE
    }

    /** For the mock-ups: [unfold] stopped at [ms]. */
    fun previewUnfold(picture: Bitmap?, ms: Float) {
        openUp(picture)
        Unfolding(lower.stacked(0, PlateStack.Place(boxLeft, boxTop, unit))).at(ms)
    }

    /** The last plate's way from [lying] on the stack to the whole screen. */
    private inner class Unfolding(private val lying: PlateStack.Pose) {
        private val place = PlateStack.Place(boxLeft, boxTop, unit)
        private val lift = PlateStack.Pose()
        private val high = PlateStack.Pose().set(lying).grow(1.35f).lift(HIGH)
        private val full = PlateStack.Pose().fill(0f, 0f, width.toFloat(), height.toFloat(), 0f, unit)

        /** Puts it where it is [o] ms in, and says how much of its light is left. */
        fun at(o: Float): Float {
            lift.set(lying).lift(-4f * sine((o / 150f).coerceIn(0f, 1f)))
            val p = upper.plates[0]
            val e = ((o - 150f) / 900f).coerceIn(0f, 1f)
            if (e > 0f) p.pose.bend(lift, high, full, PlateStack.IN_OUT.getInterpolation(e)) else p.pose.set(lift)
            val tint = 1f - sine(((o - 520f) / 420f).coerceIn(0f, 1f))
            p.look.glassAt(tint)
            p.look.rim = 1f - ((o - 250f) / 330f).coerceIn(0f, 1f)
            page.pose.set(p.pose)
            page.invalidate()
            upper.invalidate()
            away((o - 150f) / 500f, place)
            return tint
        }
    }

    /** The two plates that stay behind, and their tiles, sink and fade. */
    private fun away(t: Float, at: PlateStack.Place) {
        val k = t.coerceIn(0f, 1f).let { it * it }
        for (i in 0..1) {
            val p = plate(i)
            lower.stacked(2 - i, at, p.pose).lift(-31f * k)
            glass(p.look, i, 1f - k, 0f)
        }
        lower.invalidate()
        marks.away(k)
    }

    /** Back to the stack, with the plates it has: another run of setup may follow. */
    fun fold() {
        unfolding?.cancel()
        unfolding = null
        page.picture(null)
        page.visibility = GONE
        marks.away(0f)
        if (open) { open = false; requestLayout() }
        for (i in 0..2) { landings[i].cancel(); rest(i) }
    }

    override fun onDetachedFromWindow() {
        landings.forEach { it.end() }
        unfolding?.end()
        super.onDetachedFromWindow()
    }

    override fun hasOverlappingRendering() = false

    // ---- what's drawn around the plates

    /** The outlines of the plates that aren't there yet, and the tiles on the middle one. */
    private inner class Marks(context: Context) : View(context) {
        private val outlines = List(3) { Path() }
        private val ghosts = floatArrayOf(1f, 1f, 1f)
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFFF4F4F5.toInt(); strokeCap = Paint.Cap.ROUND }
        private val shade = Paint(Paint.ANTI_ALIAS_FLAG)
        private val white = Paint(Paint.ANTI_ALIAS_FLAG)
        private val tint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var light = SetupLight.BRAND
        private var at = PlateStack.Place(0f, 0f, 1f)
        private var tiles = emptyList<Tile>()
        private var gone = 0f

        private inner class Tile(private val i: Int) {
            val path = Path()
            var on = false
            /** 0 in the air and not there, 1 landed. */
            var t = 0f
            val drop: ValueAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = CHIP_MS
                interpolator = LinearInterpolator()
                addUpdateListener { t = it.animatedFraction; invalidate() }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) { t = if (on) 1f else 0f; invalidate() }
                })
            }

            fun lay(across: Int) {
                val step = (SIDE - 2 * EDGE + GAP) / across
                val side = step - GAP
                val x = EDGE + step * (i % across)
                val y = EDGE + step * (i / across)
                path.rewind()
                val pose = PlateStack.Pose().lean(SIDE + COS30 * (x - y), MIDDLE_TOP - RISE + (x + y) / 2f, side, side, side * 0.23f, at)
                pose.addTo(path)
            }
        }

        fun at(at: PlateStack.Place) {
            this.at = at
            val pose = PlateStack.Pose()
            for (i in 0..2) { outlines[i].rewind(); lower.stacked(2 - i, at, pose).addTo(outlines[i]) }
            // As the welcome leaves them, which they take over from: thin, and solid.
            ink.strokeWidth = 2f * WelcomeMotion.EMPTY_WIDTH * SIDE / 2f * at.unit
            lay()
            shade()
        }

        private fun lay() { val across = if (tiles.size > 9) 4 else 3; tiles.forEach { it.lay(across) } }

        fun ghost(i: Int, k: Float) { if (ghosts[i] != k) { ghosts[i] = k; invalidate() } }

        fun slots(count: Int) {
            val n = min(count, 16)
            if (n == tiles.size) return
            tiles = List(n) { Tile(it) }
            lay()
            invalidate()
        }

        val lit: Int get() = tiles.count { it.on }

        fun turnOn(on: BooleanArray, land: Boolean) {
            var fresh = 0
            tiles.forEachIndexed { i, tile ->
                val now = on.getOrElse(i) { false }
                if (now == tile.on) return@forEachIndexed
                tile.on = now
                if (now && land) {
                    tile.drop.cancel()
                    tile.on = true
                    tile.t = 0f
                    tile.drop.startDelay = 90L * fresh++
                    tile.drop.start()
                } else { tile.drop.cancel(); tile.t = if (now) 1f else 0f }
            }
            invalidate()
        }

        fun land() { tiles.forEach { it.drop.end() } }

        fun away(k: Float) { if (gone != k) { gone = k; invalidate() } }

        fun turnTo(light: SetupLight) { this.light = light; shade(); invalidate() }

        private fun shade() {
            val u = at.unit
            tint.shader = LinearGradient(at.left + 8 * u, at.top + 45 * u, at.left + 112 * u, at.top + 75 * u, intArrayOf(light.a, light.middle, light.b), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        }

        override fun onDraw(canvas: Canvas) {
            val here = 1f - gone
            if (here <= 0f) return
            canvas.save()
            canvas.translate(0f, 31f * at.unit * gone)
            for (i in 0..2) {
                if (i == 2) tiles(canvas, here)
                if (ghosts[i] <= 0f) continue
                ink.alpha = (ghosts[i] * WelcomeMotion.EMPTY * here * 255f).toInt()
                canvas.drawPath(outlines[i], ink)
            }
            canvas.restore()
        }

        private fun tiles(canvas: Canvas, here: Float) {
            for (tile in tiles) {
                val t = tile.t
                if (t <= 0f) continue
                val a = min(1f, t * CHIP_MS / 180f) * here
                val up = (1f - PlateStack.SETTLE.getInterpolation(t)) * 13.5f * at.unit
                canvas.save()
                canvas.translate(0f, -up + 3f * at.unit)
                shade.color = SetupLight.fade(0xFF12131A.toInt(), 0.5f * a)
                canvas.drawPath(tile.path, shade)
                canvas.translate(0f, -3f * at.unit)
                white.color = SetupLight.fade(Color.WHITE, 0.9f * a)
                canvas.drawPath(tile.path, white)
                tint.alpha = (0.35f * a * 255f).toInt()
                canvas.drawPath(tile.path, tint)
                canvas.restore()
            }
        }

        override fun hasOverlappingRendering() = false
    }

    /** Two rings that go out from the foot of the stack, over and over, while [on]. Still, there are none. */
    private class Ripples(context: Context) : View(context) {
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * resources.displayMetrics.density }
        private var t = 0f
        var color = SetupLight.BRAND.a
        private val loop = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2_400L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { t = it.animatedFraction; invalidate() }
        }
        var on = false
            set(v) { if (field != v) { field = v; follow() } }

        private fun follow() {
            val runs = on && isAttachedToWindow && isShown && Motion.animatorsOn(context)
            if (runs) { if (!loop.isStarted) loop.start() } else loop.cancel()
            invalidate()
        }

        override fun onAttachedToWindow() { super.onAttachedToWindow(); follow() }
        override fun onDetachedFromWindow() { loop.cancel(); super.onDetachedFromWindow() }
        override fun onVisibilityAggregated(isVisible: Boolean) { super.onVisibilityAggregated(isVisible); follow() }

        override fun onDraw(canvas: Canvas) {
            if (!loop.isStarted) return
            for (k in 0..1) {
                val p = PlateStack.OUT.getInterpolation((t + k * 0.5f) % 1f)
                val s = (0.8f + 1.8f * p) / 2.6f
                val w = (width - ink.strokeWidth) / 2f * s
                val h = (height - ink.strokeWidth) / 2f * s
                ink.color = SetupLight.fade(color, 0.5f * (1f - p))
                canvas.drawOval(width / 2f - w, height / 2f - h, width / 2f + w, height / 2f + h, ink)
            }
        }

        override fun hasOverlappingRendering() = false
    }

    /** A picture of the dashboard, lying where the last plate does. */
    private class PageOnPlate(context: Context) : View(context) {
        val pose = PlateStack.Pose()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val matrix = Matrix()
        private val scratch = FloatArray(9)
        private var bitmap: Bitmap? = null

        fun picture(b: Bitmap?) {
            bitmap = b
            paint.shader = b?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
        }

        override fun onDraw(canvas: Canvas) {
            val b = bitmap ?: return
            val w = b.width.toFloat()
            val h = b.height.toFloat()
            pose.toMatrix(matrix, w, h, scratch)
            canvas.save()
            canvas.concat(matrix)
            canvas.drawRoundRect(0f, 0f, w, h, pose.v[6] * w, pose.v[7] * h, paint)
            canvas.restore()
        }

        override fun hasOverlappingRendering() = false
    }

    companion object {
        // The mark, in units of its box of 120, as PlateStack has it.
        private const val SIDE = 60f
        private const val CORNER = 9f
        private const val MIDDLE_TOP = 30f

        /** What the stack's views have around the box: for a plate in the air above it. */
        private const val ROOM_X = 6f
        private const val ROOM_TOP = 26f

        private const val RINGS_W = 78f * 2.6f
        private const val RINGS_H = 40f * 2.6f
        private const val RINGS_Y = 76f

        /** A tile's gap to the plate's edge and to the next, and how far over the plate it lies. */
        private const val EDGE = 5f
        private const val GAP = 4f
        private const val RISE = 3.5f
        private val COS30 = cos(PI / 6).toFloat()

        /** How brightly each plate is lit, from the bottom up, against the mark's top one. */
        private val LIT = floatArrayOf(0.44f, 0.65f, 1f)
        private val NOTHING = PlateStack.Look()

        private const val DROP = 24f
        private const val DROP_MS = 620f
        private const val FADE_MS = 220f
        private const val FLASH_AT = 300f
        private const val FLASH_MS = 900f
        private const val FLASH = 0.38f
        const val LAND_MS = 1_200L
        private const val CHIP_MS = 500L

        private const val HIGH = 36f
        const val OPEN_MS = 1_060L

        private fun sine(x: Float) = 0.5f - 0.5f * cos(PI.toFloat() * x)

        /** The box's width and height, for whoever places it: the plates fill it to about 109 units. */
        const val BOX = 120f

        fun fit(width: Float, height: Float) = max(0.1f, min(width, height) / BOX)
    }
}

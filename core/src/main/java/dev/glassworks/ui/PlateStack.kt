/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import android.view.animation.LinearInterpolator
import dev.glassworks.welcome.WelcomeMotion
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * The Glassworks mark's three plates, each free to move (#1878): lying back as the stack, standing front on as a phone or
 * a panel, or filling the screen as the dashboard. A plate is one [Pose] and one [Look], and [Plate.to] takes it from the
 * ones it has to any others, so it stays one plate all the way.
 *
 * [StackView] is the still mark, with the boot animation's geometry. This one is for screens where the plates themselves
 * act. A frame allocates nothing, and there's no blur, no render effect and no layer: it also runs on a slow wall panel.
 * Main thread.
 *
 * @param plateWidth a plate's own size and [corner] in units, 120 to the mark's box: 40 by 60 for a phone, 60 by 60 for the mark.
 */
class PlateStack(
    context: Context,
    private val plateWidth: Float = 40f,
    private val plateHeight: Float = 60f,
    private val corner: Float = 8f,
) : View(context) {

    /** Where the mark's box of 120 units is, in the view's pixels. */
    class Place(val left: Float, val top: Float, val unit: Float)

    /**
     * How a plate lies: where its top left corner is, where its top and its left edge go from there, and its corners. All
     * numbers, so any pose blends into any other. Pixels of the view.
     */
    class Pose {
        // 0,1 the top edge; 2,3 the left edge; 4,5 the corner they start from; 6,7 the corners' radii, as parts of the two
        // edges; 8 the pixels of a unit, for the lines' weight.
        internal val v = FloatArray(9)

        fun set(from: Pose) = apply { from.v.copyInto(v) }

        private fun set(ax: Float, ay: Float, bx: Float, by: Float, x: Float, y: Float, rx: Float, ry: Float, unit: Float) = apply {
            v[0] = ax; v[1] = ay; v[2] = bx; v[3] = by; v[4] = x; v[5] = y; v[6] = rx; v[7] = ry; v[8] = unit
        }

        /** Front on, in units of [at]. */
        fun flat(x: Float, y: Float, w: Float, h: Float, r: Float, at: Place): Pose = at.unit.let { u ->
            set(w * u, 0f, 0f, h * u, at.left + x * u, at.top + y * u, r / w, r / h, u)
        }

        /** Lying back as the stack's plates do, its farthest corner at [cx], [top], in units of [at]. */
        fun lean(cx: Float, top: Float, w: Float, h: Float, r: Float, at: Place): Pose = at.unit.let { u ->
            set(COS30 * w * u, 0.5f * w * u, -COS30 * h * u, 0.5f * h * u, at.left + cx * u, at.top + top * u, r / w, r / h, u)
        }

        /** Front on over these pixels, a whole screen say. [unit]: a unit's pixels, for the weight of the rim. */
        fun fill(left: Float, top: Float, right: Float, bottom: Float, radius: Float, unit: Float): Pose =
            set(right - left, 0f, 0f, bottom - top, left, top, radius / (right - left), radius / (bottom - top), unit)

        /** Moved up by [units]. */
        fun lift(units: Float) = apply { v[5] -= units * v[8] }

        /** Larger by [k] around its own middle. */
        fun grow(k: Float) = apply {
            val cx = v[4] + (v[0] + v[2]) / 2f
            val cy = v[5] + (v[1] + v[3]) / 2f
            for (i in 0..3) v[i] *= k
            v[4] = cx + (v[4] - cx) * k
            v[5] = cy + (v[5] - cy) * k
        }

        /** Between [a] and [b]. */
        fun mix(a: Pose, b: Pose, t: Float) = apply { for (i in v.indices) v[i] = a.v[i] + (b.v[i] - a.v[i]) * t }

        /** On the curve from [a] to [b] that bends towards [via]. */
        fun bend(a: Pose, via: Pose, b: Pose, t: Float) = apply {
            for (i in v.indices) {
                val p = a.v[i] + (via.v[i] - a.v[i]) * t
                val q = via.v[i] + (b.v[i] - via.v[i]) * t
                v[i] = p + (q - p) * t
            }
        }

        /** Takes the plate as it fills the [width] by [height] pixels of the view to where this pose has it. */
        fun toMatrix(out: Matrix, width: Float, height: Float, scratch: FloatArray) {
            scratch[0] = v[0] / width; scratch[1] = v[2] / height; scratch[2] = v[4]
            scratch[3] = v[1] / width; scratch[4] = v[3] / height; scratch[5] = v[5]
            scratch[6] = 0f; scratch[7] = 0f; scratch[8] = 1f
            out.setValues(scratch)
        }

        /** Adds the plate's edge to [path]. */
        fun addTo(path: Path) {
            val rx = v[6]; val ry = v[7]
            val kx = rx * ROUND; val ky = ry * ROUND
            path.moveTo(x(rx, 0f), y(rx, 0f))
            path.lineTo(x(1 - rx, 0f), y(1 - rx, 0f))
            curve(path, 1 - kx, 0f, 1f, ky, 1f, ry)
            path.lineTo(x(1f, 1 - ry), y(1f, 1 - ry))
            curve(path, 1f, 1 - ky, 1 - kx, 1f, 1 - rx, 1f)
            path.lineTo(x(rx, 1f), y(rx, 1f))
            curve(path, kx, 1f, 0f, 1 - ky, 0f, 1 - ry)
            path.lineTo(x(0f, ry), y(0f, ry))
            curve(path, 0f, ky, kx, 0f, rx, 0f)
            path.close()
        }

        private fun curve(path: Path, x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) =
            path.cubicTo(x(x1, y1), y(x1, y1), x(x2, y2), y(x2, y2), x(x3, y3), y(x3, y3))

        private fun x(s: Float, t: Float) = v[4] + s * v[0] + t * v[2]
        private fun y(s: Float, t: Float) = v[5] + s * v[1] + t * v[3]
    }

    /** What a plate is made of, each part 0 (none) to 1. They add up, so a plate can turn from one into another. */
    class Look {
        internal val v = FloatArray(10)

        /** A solid outline in the light ink: a plate of the stack that isn't lit. */
        var line get() = v[0]; set(x) { v[0] = x }

        /** A dashed outline: a plate that isn't there yet. */
        var ghost get() = v[1]; set(x) { v[1] = x }

        /** A dashed outline in rose: something is wrong here. */
        var trouble get() = v[2]; set(x) { v[2] = x }

        /** The plate is glass, which hides what's behind it. */
        var glass get() = v[3]; set(x) { v[3] = x }

        /** How brightly [glass] is lit, sky to violet: 1 is the mark's top plate. */
        var lit get() = v[4]; set(x) { v[4] = x }

        /** The light falling on [glass], from its far left corner. */
        var sheen get() = v[5]; set(x) { v[5] = x }

        /** The bright edge of [glass]. */
        var rim get() = v[6]; set(x) { v[6] = x }

        /** White over [glass]: a flash as a plate lands, or a breath of light. */
        var flash get() = v[7]; set(x) { v[7] = x }

        /** Which way the light crosses [glass]: 0 as on a plate that lies back, 1 as on one that stands front on. */
        var standing get() = v[8]; set(x) { v[8] = x }

        /** A thin solid outline: a plate that isn't there yet, as the welcome leaves it ([WelcomeMotion]). */
        var empty get() = v[9]; set(x) { v[9] = x }

        fun set(from: Look) = apply { from.v.copyInto(v) }
        fun mix(a: Look, b: Look, t: Float) = apply { for (i in v.indices) v[i] = a.v[i] + (b.v[i] - a.v[i]) * t }

        /** All of the glass at once, at [alpha]: it fades in, or out into what's behind it. */
        fun glassAt(alpha: Float) = apply { glass = alpha; lit = 1f; sheen = 1f; rim = alpha }

        companion object {
            /** The mark's top plate. */
            fun lit() = Look().glassAt(1f)
            fun outline(alpha: Float) = Look().apply { line = alpha }
            fun ghost(alpha: Float = 0.3f) = Look().apply { ghost = alpha }
        }
    }

    /** One plate. Set [pose] and [look] and call [invalidate], or let [to] do it. */
    inner class Plate internal constructor() {
        val pose = Pose()
        val look = Look()

        private val fromPose = Pose()
        private val fromLook = Look()
        private val toPose = Pose()
        private val toLook = Look()
        private val via = Pose()
        private var bends = false
        private var end: (() -> Unit)? = null
        private var ease: TimeInterpolator = IN_OUT
        private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            interpolator = LinearInterpolator()
            addUpdateListener { if (moving) at(it.animatedFraction) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = land()
            })
        }

        /** It's on its way ([to]). */
        var moving = false
            private set

        /**
         * On to [pose] and [look] from where it is now, also in the middle of another move, whose [end] then never comes.
         * [via]: the pose the way there bends towards, so that a plate lifts off as it turns. With animations off, or while
         * nobody can see the view, it's there at once.
         */
        fun to(pose: Pose = toPoseNow(), look: Look = toLookNow(), ms: Long, delay: Long = 0, via: Pose? = null, ease: TimeInterpolator = IN_OUT, end: (() -> Unit)? = null) {
            moving = false // the move this one replaces has no end to tell
            animator.cancel()
            fromPose.set(this.pose)
            fromLook.set(this.look)
            toPose.set(pose)
            toLook.set(look)
            bends = via != null
            via?.let(this.via::set)
            this.ease = ease
            this.end = end
            moving = true
            if (ms + delay <= 0 || !isAttachedToWindow || !Motion.animatorsOn(context)) return land()
            animator.duration = ms
            animator.startDelay = delay
            animator.start()
        }

        private fun toPoseNow() = if (moving) toPose else pose
        private fun toLookNow() = if (moving) toLook else look

        private fun at(fraction: Float) {
            val t = ease.getInterpolation(fraction)
            if (bends) pose.bend(fromPose, via, toPose, t) else pose.mix(fromPose, toPose, t)
            look.mix(fromLook, toLook, fraction)
            invalidate()
        }

        /** Where it was going, now. */
        internal fun land() {
            if (!moving) return
            moving = false
            animator.cancel()
            pose.set(toPose)
            look.set(toLook)
            invalidate()
            end?.also { end = null }?.invoke()
        }

        /** Nobody will see the rest of it. */
        internal fun drop() {
            end = null
            land()
        }
    }

    /** From the top down. The lowest is drawn first. */
    val plates = List(3) { Plate() }

    /** The light's two colors and the one between: the brand's, or a dashboard's own. Not for every frame: it makes them anew. */
    fun setColors(sky: Int, middle: Int, violet: Int) {
        // As mixed into the glass, so that a lit plate is one color over another and not two.
        val colors = intArrayOf(over(GLASS, sky), over(GLASS, middle), over(GLASS, violet))
        leaning.shader = gradient(0.287f, 0.713f, -0.287f, colors)
        front.shader = gradient(0f, 0.5f, 0.5f, colors)
        invalidate()
    }

    /**
     * How much light climbs through the plates, 0 to 1: the lower ones brighten one after the other and the top one takes
     * it on. [climb] runs it.
     */
    var climbing = 0f
        set(v) { if (field != v) { field = v; invalidate() } }

    /** Where the climbing light is, in radians. */
    var phase = 0f
        set(v) { if (field != v) { field = v; if (climbing > 0f) invalidate() } }

    private var climber: ValueAnimator? = null
    private var climbs = false

    /** The light climbs as long as the view is on screen, and holds still with animations off ([Motion.animatorsOn]). */
    fun climb(on: Boolean) {
        climbs = on
        climber?.cancel()
        climber = null
        climbing = if (on) 1f else 0f
        if (!on || !isAttachedToWindow || windowVisibility != VISIBLE || !Motion.animatorsOn(context)) return
        climber = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = CLIMB_MS
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { phase = it.animatedFraction * TURN }
            start()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (climbs) climb(true)
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (climbs) climb(true)
    }

    override fun onDetachedFromWindow() {
        climber?.cancel()
        climber = null
        plates.forEach { it.drop() }
        super.onDetachedFromWindow()
    }

    // ---- drawing

    private val leaning = Paint(Paint.ANTI_ALIAS_FLAG).apply { isDither = true }
    private val front = Paint(Paint.ANTI_ALIAS_FLAG).apply { isDither = true }
    private val sheen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(0f, 0f, 1f, withAlpha(Color.WHITE, 0.45f), withAlpha(Color.WHITE, 0f), Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply { setScale(0.6f * plateWidth, 0.6f * plateHeight); postTranslate(0.3f * plateWidth, 0.15f * plateHeight) })
        }
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = RIM
        shader = LinearGradient(0f, 0f, 0f, plateHeight, intArrayOf(Color.WHITE, withAlpha(0xFFE0F2FE.toInt(), 0.35f), withAlpha(0xFFC4B5FD.toInt(), 0.6f)), null, Shader.TileMode.CLAMP)
    }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
    private val edge = Path()
    private val matrix = Matrix()
    private val scratch = FloatArray(9)
    private var dashes: DashPathEffect? = null
    private var dashUnit = 0f

    init {
        setColors(Glass.SKY, Glass.INDIGO, Glass.VIOLET)
        val mark = Place(0f, 0f, 1f)
        plates.forEachIndexed { i, p -> // never nothing at all: the caller lays them out once the view has a size
            stacked(i, mark, p.pose)
            p.look.set(if (i == 0) Look.lit() else Look.outline(if (i == 1) SECOND else THIRD))
        }
    }

    /** Plate [i]'s pose in the stack, 0 the top one, in the mark's box at [at]. */
    fun stacked(i: Int, at: Place, out: Pose = Pose()): Pose {
        val top = TOP + i * GAP + (SIDE - (plateWidth + plateHeight) / 2f) / 2f // where the mark's own plate has its middle
        return out.lean(SIDE + (plateHeight - plateWidth) / 2f, top, plateWidth, plateHeight, corner, at)
    }

    /** The plates lie over each other, but none of them fades with the view: fade them by their [Look]. */
    override fun hasOverlappingRendering() = false

    override fun onDraw(canvas: Canvas) {
        for (i in plates.indices.reversed()) draw(canvas, plates[i], i)
    }

    private fun draw(c: Canvas, plate: Plate, i: Int) {
        val pose = plate.pose
        val look = plate.look
        val k = if (climbing > 0f) climbing * (0.5f + 0.5f * sin(phase - LAG[i])) else 0f
        val line = if (look.line > 0f) look.line + LIGHT[i] * k * min(1f, look.line / REST[i]) else 0f
        if (look.ghost > SEEN || look.trouble > SEEN || look.empty > SEEN || line > SEEN) {
            edge.rewind()
            pose.addTo(edge)
            val u = pose.v[8]
            if (line > SEEN) outline(c, INK, line, LINE * u, null)
            if (look.empty > SEEN) outline(c, INK, look.empty, THIN * u, null)
            if (look.ghost > SEEN) outline(c, INK, look.ghost, DASHED * u, dashes(u))
            if (look.trouble > SEEN) outline(c, Glass.ROSE, look.trouble, DASHED * u, dashes(u))
        }
        val glass = look.glass
        if (glass <= SEEN && look.rim <= SEEN) return
        val rx = pose.v[6] * plateWidth
        val ry = pose.v[7] * plateHeight
        c.save()
        pose.toMatrix(matrix, plateWidth, plateHeight, scratch)
        c.concat(matrix)
        if (glass > SEEN) {
            if (look.lit < 1f) plate(c, fill, GLASS, glass, rx, ry)
            // The one that stands, and the other over it: they add up to a whole one all the way between the two.
            if (look.standing > 0f) plate(c, front, glass * look.lit, rx, ry)
            if (look.standing < 1f) plate(c, leaning, glass * look.lit * (1f - look.standing), rx, ry)
            if (look.sheen > 0f) plate(c, sheen, glass * look.sheen, rx, ry)
            val flash = look.flash + if (i == 0) TOP_LIGHT * k else 0f
            if (flash > SEEN) plate(c, fill, Color.WHITE, glass * flash, rx, ry)
        }
        if (look.rim > SEEN) {
            rim.alpha = alpha(look.rim)
            val h = RIM / 2f
            c.drawRoundRect(h, h, plateWidth - h, plateHeight - h, rx - h, ry - h, rim)
        }
        c.restore()
    }

    private fun plate(c: Canvas, paint: Paint, alpha: Float, rx: Float, ry: Float) {
        paint.alpha = alpha(alpha)
        c.drawRoundRect(0f, 0f, plateWidth, plateHeight, rx, ry, paint)
    }

    private fun plate(c: Canvas, paint: Paint, color: Int, alpha: Float, rx: Float, ry: Float) {
        paint.color = color
        plate(c, paint, alpha, rx, ry)
    }

    private fun outline(c: Canvas, color: Int, alpha: Float, width: Float, dashes: DashPathEffect?) {
        stroke.color = color
        stroke.alpha = alpha(alpha)
        stroke.strokeWidth = width
        stroke.pathEffect = dashes
        c.drawPath(edge, stroke)
    }

    /** Made again only for another size, and a dashed plate keeps its size. */
    private fun dashes(u: Float): DashPathEffect = dashes?.takeIf { dashUnit == u }
        ?: DashPathEffect(floatArrayOf(7f * u, 6f * u), 0f).also { dashes = it; dashUnit = u }

    /** Colors across a plate: how far along they are at its first corner, and what its top and its left edge add. */
    private fun gradient(start: Float, along: Float, down: Float, colors: IntArray): Shader {
        val gx = along / plateWidth
        val gy = down / plateHeight
        val n = gx * gx + gy * gy
        val x = -start * gx / n
        val y = -start * gy / n
        return LinearGradient(x, y, x + gx / n, y + gy / n, colors, floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
    }

    companion object {
        private val COS30 = cos(PI / 6).toFloat()

        /** A quarter circle as one curve: how far its handles are from the corner. */
        private const val ROUND = 0.4477f

        // The mark, in units of its box of 120 (branding/boot/stack.py).
        private const val SIDE = 60f
        private const val TOP = 11f
        const val GAP = 19f
        private const val LINE = 5f
        private const val DASHED = 4f
        private const val THIN = WelcomeMotion.EMPTY_WIDTH * SIDE
        private const val RIM = 1.8f

        /** What's lit is glass of this color underneath. */
        private const val GLASS = 0xFF12131A.toInt()
        private const val INK = 0xFFF4F4F5.toInt()

        /** The lower plates' outlines at rest. */
        const val SECOND = 0.42f
        const val THIRD = 0.2f

        // The climbing light, from the top plate down: what it adds, and how far behind the lowest plate it comes.
        private const val TOP_LIGHT = 0.16f
        private val LIGHT = floatArrayOf(0f, 0.4f, 0.36f)
        private val REST = floatArrayOf(1f, SECOND, THIRD)
        private val LAG = floatArrayOf(2.6f, 1.3f, 0f)
        private const val TURN = (2 * PI).toFloat()

        /** Once through all three. */
        const val CLIMB_MS = 1_795L

        /** Below this nothing shows. */
        private const val SEEN = 0.004f

        val IN_OUT = TimeInterpolator { x -> if (x < 0.5f) 4 * x * x * x else 1 - (-2 * x + 2).pow(3) / 2 }
        val OUT = TimeInterpolator { x -> 1 - (1 - x).pow(3) }

        /** Past its end a little, and back. */
        val SETTLE = TimeInterpolator { x -> 1 + 2.2f * (x - 1).pow(3) + 1.2f * (x - 1).pow(2) }

        private fun alpha(a: Float) = (a.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        private fun withAlpha(color: Int, a: Float) = (color and 0xFFFFFF) or (alpha(a) shl 24)

        /** [color] at 95% over [under]. */
        private fun over(under: Int, color: Int): Int {
            fun part(shift: Int) = ((((color shr shift) and 0xFF) * 0.95f + ((under shr shift) and 0xFF) * 0.05f) + 0.5f).toInt() shl shift
            return (0xFF shl 24) or part(16) or part(8) or part(0)
        }
    }
}

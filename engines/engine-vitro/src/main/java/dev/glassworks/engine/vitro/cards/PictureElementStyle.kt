/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.ui.FlexMinWidth
import dev.glassworks.engine.vitro.ui.inlineLeft
import dev.glassworks.engine.vitro.ui.pageRtl
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Explicit CSS `width` / `height` on a `picture-elements` element (#3468): non-negative CSS `px` or `%` of the
 * floorplan box (`auto` parses to null, leaving the element at its natural size).
 */
internal sealed class ElementSize {
    data class Px(val css: Float) : ElementSize()
    data class Percent(val frac: Float) : ElementSize()

    fun resolvePx(parentPx: Int, dp: Float): Int = when (this) {
        is Px -> (css * dp).roundToInt().coerceAtLeast(0)
        is Percent -> (frac * parentPx).roundToInt().coerceAtLeast(0)
    }
}

private val ELEMENT_SIZE_RE = Regex("""^[\u0020\t\n\r\u000C]*([0-9]{1,6}(?:\.[0-9]+)?|\.[0-9]+)(px|%)[\u0020\t\n\r\u000C]*$""")

internal fun parseElementSize(raw: String?): ElementSize? {
    val s = raw ?: return null
    val m = ELEMENT_SIZE_RE.matchEntire(s) ?: return null
    val n = m.groupValues[1].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
    return if (m.groupValues[2] == "%") ElementSize.Percent(n / 100f) else ElementSize.Px(n)
}

/** Resolved 2D transform about the element's center (`transform-origin: 50% 50%`), ready for Android View layout. */
internal data class ResolvedTransform(
    val dx: Float,
    val dy: Float,
    val rotationDeg: Float,
    val scaleX: Float,
    val scaleY: Float,
)

/**
 * A parsed CSS `transform` list on a `picture-elements` element (#3468): `none` (empty list) or a chain of 2D
 * `translate`/`translateX`/`translateY`, `rotate`, and `scale`/`scaleX`/`scaleY` functions.
 *
 * Composed left-to-right as a 2D affine matrix `M = F_1 * F_2 * ... * F_k` about `transform-origin: 50% 50%` so
 * chains like `rotate(90deg) translate(10px, 0px)` rotate the translation accurately, then decomposed into
 * translation `(dx, dy)` + Android View `rotation`, `scaleX`, `scaleY`.
 */
internal class ElementTransform(private val ops: List<Op>) {
    val none: Boolean get() = ops.isEmpty()

    internal sealed interface Op {
        data class Translate(val x: Float, val xPct: Boolean, val y: Float, val yPct: Boolean) : Op
        data class Rotate(val deg: Float) : Op
        data class Scale(val sx: Float, val sy: Float) : Op
    }

    fun resolve(childW: Int, childH: Int, dp: Float): ResolvedTransform {
        var a = 1.0
        var b = 0.0
        var c = 0.0
        var d = 1.0
        var e = 0.0
        var f = 0.0
        for (op in ops) {
            when (op) {
                is Op.Translate -> {
                    val tx = if (op.xPct) op.x * childW.toDouble() else op.x * dp.toDouble()
                    val ty = if (op.yPct) op.y * childH.toDouble() else op.y * dp.toDouble()
                    e += a * tx + c * ty
                    f += b * tx + d * ty
                }
                is Op.Rotate -> {
                    val rad = Math.toRadians(op.deg.toDouble())
                    val cos = cos(rad)
                    val sin = sin(rad)
                    val na = a * cos + c * sin
                    val nb = b * cos + d * sin
                    val nc = -a * sin + c * cos
                    val nd = -b * sin + d * cos
                    a = na; b = nb; c = nc; d = nd
                }
                is Op.Scale -> {
                    a *= op.sx
                    b *= op.sx
                    c *= op.sy
                    d *= op.sy
                }
            }
        }
        val rot: Float
        val sx: Float
        val sy: Float
        if (abs(b) < 1e-6 && abs(c) < 1e-6) {
            // Pure scale/flip with no rotation keeps rotation at 0 (e.g. `scale(-1, 1)` -> scaleX=-1, rot=0).
            rot = 0f
            sx = a.toFloat()
            sy = d.toFloat()
        } else {
            val r1 = hypot(a, b)
            val r2 = hypot(c, d)
            val det = a * d - b * c
            when {
                r1 > 1e-6 -> {
                    rot = Math.toDegrees(atan2(b, a)).toFloat()
                    sx = r1.toFloat()
                    sy = (if (det < 0.0) -r2 else r2).toFloat()
                }
                r2 > 1e-6 -> {
                    rot = Math.toDegrees(atan2(-c, d)).toFloat()
                    sx = 0f
                    sy = r2.toFloat()
                }
                else -> {
                    rot = 0f
                    sx = 0f
                    sy = 0f
                }
            }
        }
        return ResolvedTransform(e.toFloat(), f.toFloat(), rot, sx, sy)
    }
}

private val WS_RE = Regex("""^[\u0020\t\n\r\u000C]*""")
private val TRANSFORM_FN_RE = Regex("""([a-zA-Z]+)\(([^)]*)\)""")
private val TRANSFORM_LEN_RE = Regex("""^[\u0020\t\n\r\u000C]*(?:(0)|(-?(?:[0-9]{1,6}(?:\.[0-9]+)?|\.[0-9]+))(%|px))[\u0020\t\n\r\u000C]*$""")
private val TRANSFORM_ANG_RE = Regex("""^[\u0020\t\n\r\u000C]*(?:(0)|(-?(?:[0-9]{1,6}(?:\.[0-9]+)?|\.[0-9]+))(deg|rad|turn|grad))[\u0020\t\n\r\u000C]*$""")
private val TRANSFORM_NUM_RE = Regex("""^[\u0020\t\n\r\u000C]*(-?(?:[0-9]{1,6}(?:\.[0-9]+)?|\.[0-9]+))(%?)[\u0020\t\n\r\u000C]*$""")

private fun parseLenArg(arg: String): Pair<Float, Boolean>? {
    val m = TRANSFORM_LEN_RE.matchEntire(arg) ?: return null
    if (m.groupValues[1].isNotEmpty()) return 0f to false
    val n = m.groupValues[2].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
    val pct = m.groupValues[3] == "%"
    return (if (pct) n / 100f else n) to pct
}

private fun parseAngleArg(arg: String): Float? {
    val m = TRANSFORM_ANG_RE.matchEntire(arg) ?: return null
    if (m.groupValues[1].isNotEmpty()) return 0f
    val n = m.groupValues[2].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
    return when (m.groupValues[3]) {
        "deg" -> n
        "rad" -> Math.toDegrees(n.toDouble()).toFloat()
        "turn" -> n * 360f
        "grad" -> n * 0.9f
        else -> null
    }
}

private fun parseScaleArg(arg: String): Float? {
    val m = TRANSFORM_NUM_RE.matchEntire(arg) ?: return null
    val n = m.groupValues[1].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
    return if (m.groupValues[2] == "%") n / 100f else n
}

/**
 * Parses CSS `style.transform` on a `picture-elements` element: returns null when unset or unsupported (caller falls
 * back to HA's default `translate(-50%, -50%)`), an empty [ElementTransform] for `none`, or the parsed 2D ops.
 */
internal fun parseElementTransform(raw: String?): ElementTransform? {
    val trimmed = raw?.trim() ?: return null
    if (trimmed.isEmpty()) return null
    if (trimmed.lowercase(Locale.ROOT) == "none") return ElementTransform(emptyList())
    val ops = ArrayList<ElementTransform.Op>()
    var pos = 0
    while (pos < trimmed.length) {
        val m = TRANSFORM_FN_RE.matchAt(trimmed, pos) ?: return null
        val fn = m.groupValues[1]
        val args = m.groupValues[2].split(',')
        val op: ElementTransform.Op = when (fn) {
            "translate" -> when (args.size) {
                1 -> {
                    val (x, xp) = parseLenArg(args[0]) ?: return null
                    ElementTransform.Op.Translate(x, xp, 0f, false)
                }
                2 -> {
                    val (x, xp) = parseLenArg(args[0]) ?: return null
                    val (y, yp) = parseLenArg(args[1]) ?: return null
                    ElementTransform.Op.Translate(x, xp, y, yp)
                }
                else -> return null
            }
            "translateX" -> {
                if (args.size != 1) return null
                val (x, xp) = parseLenArg(args[0]) ?: return null
                ElementTransform.Op.Translate(x, xp, 0f, false)
            }
            "translateY" -> {
                if (args.size != 1) return null
                val (y, yp) = parseLenArg(args[0]) ?: return null
                ElementTransform.Op.Translate(0f, false, y, yp)
            }
            "rotate" -> {
                if (args.size != 1) return null
                val deg = parseAngleArg(args[0]) ?: return null
                ElementTransform.Op.Rotate(deg)
            }
            "scale" -> when (args.size) {
                1 -> {
                    val s = parseScaleArg(args[0]) ?: return null
                    ElementTransform.Op.Scale(s, s)
                }
                2 -> {
                    val sx = parseScaleArg(args[0]) ?: return null
                    val sy = parseScaleArg(args[1]) ?: return null
                    ElementTransform.Op.Scale(sx, sy)
                }
                else -> return null
            }
            "scaleX" -> {
                if (args.size != 1) return null
                val sx = parseScaleArg(args[0]) ?: return null
                ElementTransform.Op.Scale(sx, 1f)
            }
            "scaleY" -> {
                if (args.size != 1) return null
                val sy = parseScaleArg(args[0]) ?: return null
                ElementTransform.Op.Scale(1f, sy)
            }
            else -> return null
        }
        ops += op
        pos = m.range.last + 1
        pos += WS_RE.find(trimmed.substring(pos))?.value?.length ?: 0
    }
    return ElementTransform(ops)
}

/**
 * Host around a `picture-elements` element with explicit/stretched size or `state-label` box styling (#3468, #3994):
 * sizes the host box under CSS `content-box` (adding border widths to outer dimensions), aligns [content] by
 * `text-align` / `direction`, draws borders + `border-radius` + `box-shadow` via [HaCardDrawable], and clips
 * `overflow: hidden | clip` to the padding box without new `clipPath` calls.
 */
internal class ElementBox(
    context: Context,
    val content: View,
    internal val spillTouch: Boolean = false,
    /** The element's own `direction`; null: the page's. Its content starts at that side. */
    private val rtl: Boolean? = null,
    private val boxStyle: ElementBoxStyle? = null,
) : FrameLayout(context), FlexMinWidth, ContentBoxInsets {
    private val dp = context.resources.displayMetrics.density
    private val clipBox: OverflowClipBox? =
        if (boxStyle != null && boxStyle.clipsOverflow) {
            OverflowClipBox(context, content, boxStyle.corners, boxStyle.borderWidths, dp)
        } else null

    val boxShadowReachPx: Float get() = boxStyle?.boxShadowReachPx ?: 0f

    init {
        clipChildren = false
        clipToPadding = false
        boxStyle?.applySurface(this, dp)
        addView(clipBox ?: content)
    }

    override fun horizontalInsetPx(parentW: Int, dp: Float): Int =
        (boxStyle?.borderWidths?.get(0) ?: 0) + (boxStyle?.borderWidths?.get(2) ?: 0)

    override fun verticalInsetPx(parentW: Int, dp: Float): Int =
        (boxStyle?.borderWidths?.get(1) ?: 0) + (boxStyle?.borderWidths?.get(3) ?: 0)

    override fun minContentWidth(): Int = (content as? FlexMinWidth)?.minContentWidth() ?: content.measuredWidth

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val wExact = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY
        val hExact = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
        val bL = boxStyle?.borderWidths?.get(0) ?: 0
        val bT = boxStyle?.borderWidths?.get(1) ?: 0
        val bR = boxStyle?.borderWidths?.get(2) ?: 0
        val bB = boxStyle?.borderWidths?.get(3) ?: 0
        val insetH = bL + bR
        val insetV = bT + bB
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        if (wExact && content is FlexMinWidth) {
            val contentAvail = (MeasureSpec.getSize(widthMeasureSpec) - insetH).coerceAtLeast(0)
            content.measure(free, free)
            val maxW = content.measuredWidth
            val minW = content.minContentWidth()
            val used = minOf(maxOf(minW, contentAvail), maxW)
            if (used != maxW) content.measure(MeasureSpec.makeMeasureSpec(used, MeasureSpec.EXACTLY), free)
        } else if (clipBox != null) {
            val lp = content.layoutParams
            val cw = if (lp != null && lp.width >= 0) MeasureSpec.makeMeasureSpec(lp.width, MeasureSpec.EXACTLY) else free
            val ch = if (lp != null && lp.height >= 0) MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY) else free
            content.measure(cw, ch)
        } else {
            // measureChild honours content.layoutParams (e.g. state-icon's 40x40 badge box and icon's line box).
            measureChild(content, free, free)
        }
        val w = if (wExact) MeasureSpec.getSize(widthMeasureSpec) else content.measuredWidth + insetH
        val h = if (hExact) MeasureSpec.getSize(heightMeasureSpec) else content.measuredHeight + insetV
        clipBox?.measure(
            MeasureSpec.makeMeasureSpec((w - insetH).coerceAtLeast(0), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec((h - insetV).coerceAtLeast(0), MeasureSpec.EXACTLY),
        )
        setMeasuredDimension(w, h)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        boxStyle?.updateSurfaceCorners(this, w, h, dp)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val bL = boxStyle?.borderWidths?.get(0) ?: 0
        val bT = boxStyle?.borderWidths?.get(1) ?: 0
        val bR = boxStyle?.borderWidths?.get(2) ?: 0
        val bB = boxStyle?.borderWidths?.get(3) ?: 0
        val boxW = right - left
        val boxH = bottom - top
        val contentBoxW = (boxW - bL - bR).coerceAtLeast(0)
        val effectiveRtl = rtl ?: pageRtl(this)
        val xInContent = if (content.measuredWidth >= contentBoxW) {
            inlineLeft(effectiveRtl, contentBoxW, 0, content.measuredWidth)
        } else {
            when (boxStyle?.textAlign) {
                ElementTextAlign.LEFT -> 0
                ElementTextAlign.RIGHT -> contentBoxW - content.measuredWidth
                ElementTextAlign.CENTER -> ((contentBoxW - content.measuredWidth) / 2f).roundToInt()
                ElementTextAlign.END -> inlineLeft(!effectiveRtl, contentBoxW, 0, content.measuredWidth)
                ElementTextAlign.START, null -> inlineLeft(effectiveRtl, contentBoxW, 0, content.measuredWidth)
            }
        }
        if (clipBox != null) {
            clipBox.setOuterSize(boxW, boxH)
            clipBox.setContentOffset(xInContent)
            clipBox.layout(bL, bT, (boxW - bR).coerceAtLeast(bL), (boxH - bB).coerceAtLeast(bT))
        } else {
            content.layout(bL + xInContent, bT, bL + xInContent + content.measuredWidth, bT + content.measuredHeight)
        }
    }
}

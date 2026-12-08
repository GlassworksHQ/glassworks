/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import org.xmlpull.v1.XmlPullParser

/**
 * The static Meteocons (`@meteocons/svg-static`, MIT, Bas Milius) clock-weather-card 3.1.0 shows, drawn as vectors.
 * They're Figma exports, and use only this much SVG, which is all this reads: `svg` (viewBox), `g`, `path`, `rect`,
 * `circle`, `defs`, a `clipPath` of a rect, an alpha `mask` (`style="mask-type:alpha"`, user space), a user-space
 * `linearGradient`, `translate()` transforms, inherited `fill`, `stroke`, `stroke-width`, `stroke-linecap`,
 * `stroke-linejoin`, `stroke-miterlimit` and `fill-rule` / `clip-rule`. An `<img>` gives an SVG no `color`, so
 * `currentColor` (the monochrome set's ink) is CSS's initial color, black.
 */
internal class MeteoconSvg private constructor(private val viewBox: RectF, private val root: Group, private val defs: Map<String, Def>) {
    private sealed class Node(val attrs: Map<String, String>)
    private class Group(attrs: Map<String, String>, val children: List<Node>, val dx: Float, val dy: Float) : Node(attrs)
    private class Shape(attrs: Map<String, String>, val path: Path) : Node(attrs)

    private sealed class Def
    private class ClipDef(val children: List<Node>) : Def()
    private class MaskDef(val children: List<Node>) : Def()
    private class GradientDef(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val stops: List<Pair<Float, Int>>) : Def()

    /** What a shape inherits from its groups. */
    private data class Style(
        val fill: String = "black",
        val stroke: String = "none",
        val strokeWidth: Float = 1f,
        val cap: Paint.Cap = Paint.Cap.BUTT,
        val join: Paint.Join = Paint.Join.MITER,
        val miter: Float = 4f,
        val evenOdd: Boolean = false,
    )

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** The bounds, in the icon's units, of the shape whose `id` contains [id] (tests). */
    internal fun boundsOf(id: String): RectF? {
        fun find(n: Node): Shape? = when (n) {
            is Shape -> n.takeIf { n.attrs["id"]?.contains(id) == true }
            is Group -> n.children.firstNotNullOfOrNull { find(it) }
        }
        return find(root)?.let { sh -> RectF().also { @Suppress("DEPRECATION") sh.path.computeBounds(it, true) } }
    }

    /** Draws the icon into [w] x [h] px at the canvas origin, its viewBox scaled to fit (`xMidYMid meet`). */
    fun draw(canvas: Canvas, w: Float, h: Float) {
        if (viewBox.width() <= 0f || viewBox.height() <= 0f || w <= 0f || h <= 0f) return
        val s = minOf(w / viewBox.width(), h / viewBox.height())
        val saved = canvas.save()
        canvas.translate((w - viewBox.width() * s) / 2f, (h - viewBox.height() * s) / 2f)
        canvas.scale(s, s)
        canvas.translate(-viewBox.left, -viewBox.top)
        canvas.clipRect(viewBox)
        drawNode(canvas, root, Style())
        canvas.restoreToCount(saved)
    }

    private fun inherit(parent: Style, a: Map<String, String>): Style = parent.copy(
        fill = a["fill"] ?: parent.fill,
        stroke = a["stroke"] ?: parent.stroke,
        strokeWidth = a["stroke-width"]?.toFloatOrNull() ?: parent.strokeWidth,
        cap = when (a["stroke-linecap"]) { "round" -> Paint.Cap.ROUND; "square" -> Paint.Cap.SQUARE; "butt" -> Paint.Cap.BUTT; else -> parent.cap },
        join = when (a["stroke-linejoin"]) { "round" -> Paint.Join.ROUND; "bevel" -> Paint.Join.BEVEL; "miter" -> Paint.Join.MITER; else -> parent.join },
        miter = a["stroke-miterlimit"]?.toFloatOrNull() ?: parent.miter,
        evenOdd = a["fill-rule"]?.let { it == "evenodd" } ?: parent.evenOdd,
    )

    private fun drawNode(canvas: Canvas, node: Node, parent: Style) {
        val style = inherit(parent, node.attrs)
        val saved = canvas.save()
        if (node is Group && (node.dx != 0f || node.dy != 0f)) canvas.translate(node.dx, node.dy)
        (ref(node.attrs["clip-path"]) as? ClipDef)?.let { clip ->
            val p = Path()
            clip.children.forEach { c -> collectPath(c, p, Style()) }
            canvas.clipPath(p)
        }
        val mask = ref(node.attrs["mask"]) as? MaskDef
        if (mask != null) canvas.saveLayer(null, null)
        when (node) {
            is Group -> node.children.forEach { drawNode(canvas, it, style) }
            is Shape -> drawShape(canvas, node, style)
        }
        if (mask != null) {
            // An alpha mask: what's drawn keeps the mask's coverage (DST_IN), whatever the mask's colors.
            val maskPaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
            canvas.saveLayer(null, maskPaint)
            mask.children.forEach { drawNode(canvas, it, Style()) }
            canvas.restore()
        }
        canvas.restoreToCount(saved)
    }

    /** A clip path's outline: its shapes' paths, each with its own `clip-rule`. */
    private fun collectPath(node: Node, out: Path, parent: Style) {
        val style = parent.copy(evenOdd = (node.attrs["clip-rule"] ?: node.attrs["fill-rule"])?.let { it == "evenodd" } ?: parent.evenOdd)
        when (node) {
            is Group -> node.children.forEach { c ->
                val sub = Path()
                collectPath(c, sub, style)
                if (node.dx != 0f || node.dy != 0f) sub.offset(node.dx, node.dy)
                out.addPath(sub)
            }
            is Shape -> out.addPath(Path(node.path).apply { fillType = if (style.evenOdd) Path.FillType.EVEN_ODD else Path.FillType.WINDING })
        }
    }

    private fun drawShape(canvas: Canvas, shape: Shape, style: Style) {
        val path = shape.path
        path.fillType = if (style.evenOdd) Path.FillType.EVEN_ODD else Path.FillType.WINDING
        if (paintFor(style.fill)) {
            paint.style = Paint.Style.FILL
            canvas.drawPath(path, paint)
        }
        if (paintFor(style.stroke) && style.strokeWidth > 0f) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = style.strokeWidth
            paint.strokeCap = style.cap
            paint.strokeJoin = style.join
            paint.strokeMiter = style.miter
            canvas.drawPath(path, paint)
        }
    }

    /** Sets [paint] to [value] (a color, `currentColor` or a gradient's `url(#id)`); false for `none`. */
    private fun paintFor(value: String): Boolean {
        paint.shader = null
        val v = value.trim()
        if (v == "none" || v.isEmpty()) return false
        (ref(v) as? GradientDef)?.let { g ->
            paint.color = Color.BLACK
            paint.shader = LinearGradient(g.x1, g.y1, g.x2, g.y2, g.stops.map { it.second }.toIntArray(), g.stops.map { it.first }.toFloatArray(), Shader.TileMode.CLAMP)
            return true
        }
        if (v.startsWith("url(")) return false
        paint.color = if (v == "currentColor") Color.BLACK else MarkdownInline.parseCssColor(v) ?: return false
        return true
    }

    private fun ref(v: String?): Def? {
        val id = v?.trim()?.removePrefix("url(")?.removeSuffix(")")?.trim()?.removePrefix("#")?.takeIf { v.trim().startsWith("url(") } ?: return null
        return defs[id]
    }

    companion object {
        private val cache = HashMap<String, MeteoconSvg?>()

        /**
         * The bundled static icon [name] in [type]'s style (`fill`, `flat`, `line`, `monochrome`), parsed once and kept:
         * 88 icons at most.
         */
        fun icon(type: String, name: String): MeteoconSvg? = synchronized(cache) {
            val key = "$type/$name"
            cache.getOrPut(key) { files()[key]?.let(::parse) }
        }

        /**
         * The 88 icons' files, unmodified, from one resource (`meteocons.txt`: each a `#meteocon type/name` line, then its
         * SVG). One deflated entry is 18 kB where 88 were 77 kB: their shared markup compresses together, and the APK
         * carries one zip entry, not 88 (the arm64 APK's size budget).
         */
        private var pack: Map<String, String>? = null

        private fun files(): Map<String, String> = pack ?: run {
            val text = MeteoconSvg::class.java.getResourceAsStream("/dev/glassworks/engine/vitro/meteocons.txt")
                ?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            text.split("#meteocon ").filter { it.isNotBlank() }.associate { entry ->
                val nl = entry.indexOf('\n')
                entry.substring(0, nl).trim() to entry.substring(nl + 1).trimEnd()
            }.also { pack = it }
        }

        /** Parses one icon's file, or null when it isn't an SVG this reads. */
        fun parse(xml: String): MeteoconSvg? = runCatching { Parser(xml).run() }.getOrNull()

        private class Parser(xml: String) {
            private val p: XmlPullParser = android.util.Xml.newPullParser().apply {
                setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                setInput(java.io.StringReader(xml))
            }
            private val defs = HashMap<String, Def>()
            private var viewBox = RectF()

            fun run(): MeteoconSvg? {
                while (p.next() != XmlPullParser.START_TAG) if (p.eventType == XmlPullParser.END_DOCUMENT) return null
                if (p.name != "svg") return null
                val a = attrs()
                val vb = a["viewBox"]?.trim()?.split(Regex("[\\s,]+"))?.mapNotNull { it.toFloatOrNull() }
                viewBox = if (vb != null && vb.size == 4) RectF(vb[0], vb[1], vb[0] + vb[2], vb[1] + vb[3]) else RectF(0f, 0f, 128f, 128f)
                val root = Group(a, children(), 0f, 0f)
                return MeteoconSvg(viewBox, root, defs)
            }

            private fun attrs(): Map<String, String> {
                val out = HashMap<String, String>(p.attributeCount * 2)
                for (i in 0 until p.attributeCount) out[p.getAttributeName(i)] = p.getAttributeValue(i)
                return out
            }

            /** The children of the element just started, up to its end tag. */
            private fun children(): List<Node> {
                val out = ArrayList<Node>()
                while (true) {
                    when (p.next()) {
                        XmlPullParser.END_TAG, XmlPullParser.END_DOCUMENT -> return out
                        XmlPullParser.START_TAG -> element()?.let { out += it }
                    }
                }
            }

            private fun skip() {
                var depth = 1
                while (depth > 0) when (p.next()) {
                    XmlPullParser.START_TAG -> depth++
                    XmlPullParser.END_TAG -> depth--
                    XmlPullParser.END_DOCUMENT -> return
                }
            }

            /** [path] moved by the element's own `translate(x[, y])`, the only transform the icons use. */
            private fun translated(path: Path, a: Map<String, String>): Path {
                TRANSLATE.find(a["transform"].orEmpty())?.let { m -> path.offset(m.groupValues[1].toFloat(), m.groupValues[2].toFloatOrNull() ?: 0f) }
                return path
            }

            private fun f(a: Map<String, String>, k: String) = a[k]?.trim()?.removeSuffix("px")?.toFloatOrNull() ?: 0f

            private fun element(): Node? {
                val name = p.name
                val a = attrs()
                return when (name) {
                    "g" -> {
                        val t = TRANSLATE.find(a["transform"].orEmpty())
                        Group(a, children(), t?.groupValues?.get(1)?.toFloatOrNull() ?: 0f, t?.groupValues?.get(2)?.toFloatOrNull() ?: 0f)
                    }
                    // A shape's own `transform="translate(…)"`: the raindrops and snowflakes of rain, extreme-rain, hail,
                    // sleet, snow and the thunderstorm-rain icons are placed by it, 8-16 units down.
                    "path" -> { skip(); Shape(a, translated(MdSvg.pathData(a["d"].orEmpty()), a)) }
                    "rect" -> {
                        skip()
                        val x = f(a, "x"); val y = f(a, "y")
                        Shape(a, translated(Path().apply { addRect(x, y, x + f(a, "width"), y + f(a, "height"), Path.Direction.CW) }, a))
                    }
                    "circle" -> { skip(); Shape(a, translated(Path().apply { addCircle(f(a, "cx"), f(a, "cy"), f(a, "r"), Path.Direction.CW) }, a)) }
                    "defs" -> { children(); null }
                    "clipPath" -> { val c = children(); a["id"]?.let { defs[it] = ClipDef(c) }; null }
                    "mask" -> { val c = children(); a["id"]?.let { defs[it] = MaskDef(c) }; null }
                    "linearGradient" -> {
                        val stops = ArrayList<Pair<Float, Int>>()
                        while (true) {
                            val e = p.next()
                            if (e == XmlPullParser.END_TAG && p.name == "linearGradient" || e == XmlPullParser.END_DOCUMENT) break
                            if (e == XmlPullParser.START_TAG && p.name == "stop") {
                                val s = attrs()
                                val offset = s["offset"]?.trim()?.let { o -> if (o.endsWith("%")) o.dropLast(1).toFloatOrNull()?.div(100f) else o.toFloatOrNull() } ?: 0f
                                var color = s["stop-color"]?.let { c -> if (c == "currentColor") Color.BLACK else MarkdownInline.parseCssColor(c) } ?: Color.BLACK
                                s["stop-opacity"]?.toFloatOrNull()?.let { o -> color = Color.argb((Color.alpha(color) * o).toInt(), Color.red(color), Color.green(color), Color.blue(color)) }
                                stops += offset.coerceIn(0f, 1f) to color
                            }
                        }
                        if (stops.isNotEmpty()) a["id"]?.let { defs[it] = GradientDef(f(a, "x1"), f(a, "y1"), f(a, "x2"), f(a, "y2"), stops) }
                        null
                    }
                    else -> { skip(); null }
                }
            }
        }

        private val TRANSLATE = Regex("""translate\(\s*(-?[\d.]+)(?:[\s,]+(-?[\d.]+))?\s*\)""")
    }
}

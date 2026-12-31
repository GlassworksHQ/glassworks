/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.dashboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import dev.glassworks.dashboard.DashboardOutline.About
import dev.glassworks.dashboard.DashboardOutline.Form
import dev.glassworks.dashboard.DashboardOutline.Item
import dev.glassworks.dashboard.DashboardOutline.Kind
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Inter
import dev.glassworks.ui.OverlayLook

/**
 * Draws a [DashboardOutline] as Home Assistant would lay it out on a screen that wide, in the home's own colors, in dp from
 * the top left: one column on a phone, sections side by side on a wall panel. The canvas is scaled by whoever draws it, so
 * the same picture is a small card, a plate of the stack and the whole screen. [sidebar]: Home Assistant's own shows, where
 * the screen has room for it.
 */
internal class OutlineArt(context: Context, private val title: String, private val outline: DashboardOutline, private val look: HomeLook, private val sidebar: Boolean = false) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.8f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val words = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val regular = Inter.typeface(context, Inter.REGULAR, 14f)
    private val medium = Inter.typeface(context, Inter.MEDIUM, 14f)
    private val box = RectF()
    private val path = Path()
    private val soft = Themes.mix(look.card, look.text, if (look.dark) 0.12f else 0.10f)
    private val edge = Themes.mix(look.card, look.text, 0.09f)

    private class Placed(val item: Item, val x: Float, val y: Float, val w: Float, val h: Float, val row: Int)
    private var placed = emptyList<Placed>()
    private var laidOutFor = 0f
    private var laidOutHigh = 0f
    private val round = RectF()

    /** [w] by [h] of it, in dp. [arrive]: from 0, its cards still on their way up, to 1, in place. */
    fun draw(c: Canvas, w: Float, h: Float, arrive: Float = 1f) {
        // Only one card alone is as high as the screen.
        if (laidOutFor != w || outline.form == Form.PANEL && laidOutHigh != h) layOut(w, h)
        fill.color = look.page
        c.drawRect(0f, 0f, w, h, fill)
        for (p in placed) {
            if (p.y > h) continue
            val k = ((arrive * 1.45f) - minOf(p.row, LAST_ROW) * 0.07f).coerceIn(0f, 1f).let { 1f - (1f - it) * (1f - it) * (1f - it) }
            c.save()
            c.translate(p.x, p.y + (1f - k) * 22f)
            draw(c, p)
            c.restore()
        }
        fill.color = look.header
        c.drawRect(0f, 0f, w, HEADER, fill)
        line.color = look.headerText
        for (i in 0..2) c.drawLine(18f, 22f + 6f * i, 34f, 22f + 6f * i, line)
        val beside = docked(w)
        text(c, title, 60f + beside, 34f, 18f, look.headerText, medium, w - 76f - beside)
        if (beside > 0f) sidebar(c, beside, h)
    }

    private fun docked(w: Float) = if (sidebar && w > NARROW) SIDEBAR else 0f

    /** Home Assistant's sidebar: which entries it has isn't known, so they're bars. */
    private fun sidebar(c: Canvas, w: Float, h: Float) {
        fill.color = look.card
        c.drawRect(0f, HEADER, w, h, fill)
        fill.color = edge
        c.drawRect(w - 1f, HEADER, w, h, fill)
        for (i in 0 until ((h - HEADER) / 48f).toInt().coerceAtMost(8)) {
            val y = HEADER + 8f + 48f * i
            if (i == 0) { box.set(8f, y, w - 8f, y + 40f); fill.color = OverlayLook.withAlpha(look.primary, .16f); c.drawRoundRect(box, 8f, 8f, fill) }
            fill.color = if (i == 0) look.primary else soft
            c.drawCircle(32f, y + 20f, 9f, fill)
            bar(c, 60f, y + 15f, 74f + 22f * (i * 5 % 4), 10f, fill.color)
        }
    }

    /** Where each card is, in dp (tests). */
    internal fun places(w: Float, h: Float): List<Pair<Item, RectF>> {
        layOut(w, h)
        return placed.map { it.item to RectF(it.x, it.y, it.x + it.w, it.y + it.h) }
    }

    private fun layOut(w: Float, h: Float) {
        laidOutFor = w
        laidOutHigh = h
        val out = ArrayList<Placed>()
        val left = docked(w)
        val room = w - left
        val groups = outline.groups.filter { it.items.isNotEmpty() }
        when (outline.form) {
            Form.SECTIONS -> sections(groups, left, room, out)
            Form.MASONRY -> masonry(groups, left, room, (MASONRY.count { w >= it } - if (left > 0f) 1 else 0).coerceAtLeast(1), out)
            Form.PANEL -> {
                groups.firstOrNull()?.let { flow(it, left, HEADER, room, out) }
                // One card, as high as the screen.
                if (out.size == 1) out[0] = out[0].run { Placed(item, x, y, this.w, maxOf(this.h, h - y), row) }
            }
            Form.SIDEBAR -> if (room < BESIDE) masonry(groups, left, room, 1, out) else {
                val side = minOf(380f, (room - 3 * GAP) / 3)
                flow(outline.groups[0], left + GAP, HEADER + TOP, room - side - 3 * GAP, out)
                flow(outline.groups[1], left + room - side - GAP, HEADER + TOP, side, out)
            }
        }
        placed = out
    }

    /** hui-sections-view: as many columns of 320 px as fit, none wider than 500, each row of sections as high as its highest. */
    private fun sections(groups: List<DashboardOutline.Group>, left: Float, room: Float, out: MutableList<Placed>) {
        val between = if (room <= 600f) 8f else 32f
        val fit = ((room - between) / (320f + between)).toInt().coerceIn(1, outline.most)
        val used = minOf(fit, groups.sumOf { minOf(it.span, fit) }).coerceAtLeast(1)
        val side = if (room <= 600f) SIDE else between
        val col = minOf((room - 2 * side - (used - 1) * between) / used, WIDEST)
        val x = left + (room - used * col - (used - 1) * between) / 2
        var at = 0
        var y = HEADER + TOP
        var bottom = y
        for (g in groups) {
            val span = minOf(g.span, used)
            if (at + span > used) { at = 0; y = bottom + 2 * GAP }
            bottom = maxOf(bottom, flow(g, x + at * (col + between), y, span * col + (span - 1) * between, out, span))
            at += span
        }
    }

    /** hui-masonry-view: each card goes under the shortest column. */
    private fun masonry(groups: List<DashboardOutline.Group>, left: Float, room: Float, fit: Int, out: MutableList<Placed>) {
        val used = minOf(fit, groups.size).coerceAtLeast(1)
        val col = minOf((room - 2 * SIDE - (used - 1) * GAP) / used, WIDEST)
        val x = left + (room - used * col - (used - 1) * GAP) / 2
        val bottoms = FloatArray(used) { HEADER + TOP }
        for (g in groups) {
            var at = 0
            for (i in bottoms.indices) if (bottoms[i] < bottoms[at]) at = i
            bottoms[at] = flow(g, x + at * (col + GAP), bottoms[at], col, out) + GAP
        }
    }

    /** Puts [g]'s cards beside each other while they fit into [w], of 12 columns for each of [span], and says where they end. */
    private fun flow(g: DashboardOutline.Group, x: Float, top: Float, w: Float, out: MutableList<Placed>, span: Int = 1): Float {
        val columns = DashboardOutline.COLUMNS * span
        val one = (w + GAP) / columns
        var at = 0
        var y = top
        var high = 0f
        for (item in g.items) {
            val takes = minOf(item.columns, columns)
            if (at + takes > columns) { y += high + GAP; at = 0; high = 0f }
            if (item.kind == Kind.HEADING && at == 0 && y > top) y += GAP
            val wide = takes * one - GAP
            val p = Placed(item, x + at * one, y, wide, height(item, wide), out.size)
            out += p
            high = maxOf(high, p.h)
            at += takes
        }
        return y + high
    }

    private fun height(item: Item, w: Float) = when (item.kind) {
        Kind.HEADING -> 28f
        Kind.TILE, Kind.BLANK -> 58f
        Kind.GRAPH -> 112f
        Kind.LIST -> 20f + 34f * item.rows.size + if (item.name.isEmpty()) 0f else 26f
        Kind.PICTURE -> w * 0.56f
        Kind.TEXT -> 78f
        Kind.DIAL -> if (w < 220f) 124f else 190f
        Kind.WEATHER -> 118f
        Kind.MEDIA -> 92f
        Kind.ROOM -> 112f
    }

    private fun draw(c: Canvas, p: Placed) {
        val item = p.item
        if (item.kind == Kind.HEADING) {
            if (item.name.isEmpty()) bar(c, 4f, 9f, 92f, 11f, Themes.mix(look.page, look.text, 0.2f)) else text(c, item.name, 4f, 20f, 16f, look.text, medium, p.w - 8f)
            return
        }
        box.set(0f, 0f, p.w, p.h)
        fill.color = look.card
        c.drawRoundRect(box, 14f, 14f, fill)
        line.color = edge
        line.strokeWidth = 1f
        c.drawRoundRect(box, 14f, 14f, line)
        line.strokeWidth = 1.8f
        when (item.kind) {
            Kind.TILE -> {
                icon(c, item.about, 11f, p.h / 2 - 18f)
                name(c, item.name, 57f, p.h / 2 - 2.5f, p.w - 66f)
                bar(c, 57f, p.h / 2 + 6f, minOf(44f, p.w - 70f), 7f, soft)
            }
            Kind.GRAPH -> {
                name(c, item.name, 14f, 25f, p.w - 28f)
                bar(c, 14f, 34f, minOf(56f, p.w - 28f), 10f, soft)
                val color = color(item.about)
                path.reset()
                val base = p.h - 26f
                path.moveTo(0f, base)
                path.cubicTo(p.w * .13f, base + 5f, p.w * .2f, base + 3f, p.w * .3f, base - 7f)
                path.cubicTo(p.w * .4f, base - 18f, p.w * .5f, base - 27f, p.w * .64f, base - 20f)
                path.cubicTo(p.w * .78f, base - 12f, p.w * .87f, base - 10f, p.w, base - 24f)
                line.color = color
                c.drawPath(path, line)
                closeRound(p)
                fill.color = OverlayLook.withAlpha(color, 0.14f)
                c.drawPath(path, fill)
            }
            Kind.LIST -> {
                var y = 10f
                if (item.name.isNotEmpty()) { text(c, item.name, 14f, 27f, 15f, look.text, medium, p.w - 28f); y += 26f }
                for (row in item.rows) {
                    fill.color = soft
                    c.drawCircle(25f, y + 17f, 9f, fill)
                    name(c, row, 46f, y + 22f, p.w - 108f)
                    bar(c, p.w - 48f, y + 13f, 34f, 8f, soft)
                    y += 34f
                }
            }
            Kind.PICTURE -> {
                path.reset()
                path.moveTo(0f, p.h * .78f); path.lineTo(p.w * .3f, p.h * .45f); path.lineTo(p.w * .52f, p.h * .7f)
                path.lineTo(p.w * .7f, p.h * .52f); path.lineTo(p.w, p.h * .8f)
                closeRound(p)
                fill.color = soft
                c.drawPath(path, fill)
                c.drawCircle(p.w * .78f, p.h * .27f, 11f, fill)
                if (item.name.isNotEmpty()) text(c, item.name, 14f, 25f, 13.5f, look.text, medium, p.w * .6f)
            }
            Kind.DIAL -> {
                val r = minOf(p.h * .33f, p.w / 2 - 10f)
                round.set(p.w / 2 - r, p.h / 2 - r + 4f, p.w / 2 + r, p.h / 2 + r + 4f)
                line.strokeWidth = 9f
                line.color = soft
                c.drawArc(round, 135f, 270f, false, line)
                line.color = color(item.about)
                c.drawArc(round, 135f, 150f, false, line)
                line.strokeWidth = 1.8f
                bar(c, p.w / 2 - 20f, p.h / 2, 40f, 11f, soft)
                if (item.name.isNotEmpty()) name(c, item.name, 14f, 22f, p.w - 28f)
            }
            Kind.WEATHER -> {
                fill.color = 0xFFFBBF24.toInt()
                c.drawCircle(38f, 36f, 15f, fill)
                bar(c, 68f, 24f, minOf(96f, p.w - 82f), 9f, Themes.mix(look.card, look.text, 0.24f))
                bar(c, 68f, 40f, minOf(56f, p.w - 82f), 8f, soft)
                for (i in 0..4) {
                    fill.color = soft
                    c.drawCircle(p.w * (.1f + .2f * i), 78f, 8f, fill)
                    bar(c, p.w * (.1f + .2f * i) - 11f, 95f, 22f, 7f, soft)
                }
            }
            Kind.MEDIA -> {
                box.set(12f, 12f, p.h - 12f, p.h - 12f)
                fill.color = OverlayLook.withAlpha(color(About.MEDIA), 0.3f)
                c.drawRoundRect(box, 9f, 9f, fill)
                name(c, item.name, p.h + 2f, 31f, p.w - p.h - 14f)
                bar(c, p.h + 2f, 41f, (p.w - p.h) * .4f, 8f, soft)
                bar(c, p.h + 2f, p.h - 24f, p.w - p.h - 16f, 5f, soft)
                bar(c, p.h + 2f, p.h - 24f, (p.w - p.h) * .35f, 5f, color(About.MEDIA))
            }
            Kind.ROOM -> {
                val color = color(About.OTHER)
                fill.color = OverlayLook.withAlpha(color, 0.2f)
                c.drawCircle(p.w / 2, 42f, 20f, fill)
                c.save()
                c.translate(p.w / 2 - 12f, 30f)
                line.color = color
                path.reset()
                // A door that's ajar: a room, whatever Home Assistant's own icon for it is.
                path.moveTo(4f, 21f); path.lineTo(20f, 21f)
                path.moveTo(6.5f, 21f); path.lineTo(6.5f, 3f); path.lineTo(17.5f, 3f); path.lineTo(17.5f, 21f)
                path.moveTo(14f, 12f); path.lineTo(14f, 12.6f)
                c.drawPath(path, line)
                c.restore()
                words.textSize = 13.5f
                words.typeface = medium ?: regular
                val shown = TextUtils.ellipsize(item.name, words, p.w - 12f, TextUtils.TruncateAt.END).toString()
                if (shown.isEmpty()) bar(c, p.w / 2 - 30f, 82f, 60f, 9f, soft)
                else text(c, shown, (p.w - words.measureText(shown)) / 2, 91f, 13.5f, look.text, medium, p.w)
            }
            Kind.BLANK -> {
                fill.color = soft
                c.drawCircle(29f, p.h / 2, 16f, fill)
                bar(c, 57f, p.h / 2 - 11f, minOf(92f, p.w - 70f), 9f, soft)
                bar(c, 57f, p.h / 2 + 5f, minOf(52f, p.w - 70f), 7f, soft)
            }
            else -> {
                if (item.name.isNotEmpty()) text(c, item.name, 14f, 25f, 15f, look.text, medium, p.w - 28f) else bar(c, 14f, 16f, p.w * .5f, 9f, soft)
                bar(c, 14f, 38f, p.w - 40f, 8f, soft)
                bar(c, 14f, 54f, p.w * .6f, 8f, soft)
            }
        }
    }

    /** Down the right side of the card and back along its bottom, with its corners. */
    private fun closeRound(p: Placed) = path.run {
        lineTo(p.w, p.h - 14f); quadTo(p.w, p.h, p.w - 14f, p.h); lineTo(14f, p.h); quadTo(0f, p.h, 0f, p.h - 14f); close()
    }

    private fun name(c: Canvas, s: String, x: Float, y: Float, w: Float) =
        if (s.isEmpty()) bar(c, x, y - 9f, minOf(w, 78f), 9f, Themes.mix(look.card, look.text, 0.24f)) else text(c, s, x, y, 13.5f, look.text, medium, w)

    private fun bar(c: Canvas, x: Float, y: Float, w: Float, h: Float, color: Int) {
        if (w <= 0f) return
        box.set(x, y, x + w, y + h)
        fill.color = color
        c.drawRoundRect(box, h / 2, h / 2, fill)
    }

    private fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, face: android.graphics.Typeface?, w: Float) {
        if (w <= 0f) return
        words.textSize = size
        words.color = color
        words.typeface = face ?: regular
        c.drawText(TextUtils.ellipsize(s, words, w, TextUtils.TruncateAt.END).toString(), x, y, words)
    }

    private fun color(about: About) = when (about) {
        About.LIGHT, About.POWER -> 0xFFFBBF24.toInt()
        About.COVER -> 0xFFA78BFA.toInt()
        About.CLIMATE -> CLIMATE
        About.MEDIA, About.WEATHER, About.CAMERA -> 0xFF38BDF8.toInt()
        About.LOCK, About.PERSON -> 0xFF34D399.toInt()
        About.SWITCH, About.OTHER -> if (Themes.contrast(look.primary, look.card) >= 2.0) look.primary else look.accent
    }

    /** 36 dp, a circle with the outline of what it's about, on a 24-unit grid. */
    private fun icon(c: Canvas, about: About, x: Float, y: Float) {
        val color = color(about)
        fill.color = OverlayLook.withAlpha(color, 0.2f)
        c.drawCircle(x + 18f, y + 18f, 18f, fill)
        c.save()
        c.translate(x + 7f, y + 7f)
        c.scale(22f / 24f, 22f / 24f)
        line.color = color
        path.reset()
        fun rect(l: Float, t: Float, r: Float, b: Float, k: Float = 0f) { box.set(l, t, r, b); path.addRoundRect(box, k, k, Path.Direction.CW) }
        fun lines(vararg v: Float) { for (i in v.indices step 4) { path.moveTo(v[i], v[i + 1]); path.lineTo(v[i + 2], v[i + 3]) } }
        when (about) {
            About.LIGHT -> { path.addArc(6f, 3f, 18f, 15f, 125f, 290f); lines(9f, 14.5f, 9.5f, 16f, 15f, 14.5f, 14.5f, 16f, 9f, 18f, 15f, 18f, 10f, 21f, 14f, 21f) }
            About.COVER -> { rect(6f, 4f, 18f, 18f); lines(4f, 4f, 20f, 4f, 6f, 9f, 18f, 9f, 6f, 13f, 18f, 13f, 12f, 18f, 12f, 21f) }
            About.CLIMATE -> { path.moveTo(14f, 14f); path.lineTo(14f, 5f); path.arcTo(10f, 3f, 14f, 7f, 0f, -180f, false); path.lineTo(10f, 14f); path.arcTo(8f, 13.5f, 16f, 21.5f, 240f, -300f, false) }
            About.MEDIA -> { path.moveTo(7f, 5f); path.lineTo(19f, 12f); path.lineTo(7f, 19f); path.close() }
            About.LOCK -> { rect(5f, 11f, 19f, 20f, 2f); path.moveTo(8f, 11f); path.lineTo(8f, 8f); path.arcTo(8f, 4f, 16f, 12f, 180f, 180f, false); path.lineTo(16f, 11f) }
            About.SWITCH -> { rect(3f, 7f, 21f, 17f, 5f); path.addCircle(16f, 12f, 2.2f, Path.Direction.CW) }
            About.POWER -> { path.moveTo(13f, 3f); path.lineTo(5f, 14f); path.lineTo(11f, 14f); path.lineTo(10f, 21f); path.lineTo(18f, 10f); path.lineTo(12f, 10f); path.close() }
            About.CAMERA -> { rect(3f, 7f, 15f, 17f, 2f); path.moveTo(15f, 11f); path.lineTo(21f, 8f); path.lineTo(21f, 16f); path.lineTo(15f, 13f) }
            About.WEATHER -> { path.addCircle(12f, 12f, 4f, Path.Direction.CW); lines(12f, 3f, 12f, 5f, 12f, 19f, 12f, 21f, 3f, 12f, 5f, 12f, 19f, 12f, 21f, 12f) }
            About.PERSON -> { path.addCircle(12f, 8f, 4f, Path.Direction.CW); path.addArc(5f, 14f, 19f, 28f, 180f, 180f) }
            About.OTHER -> { rect(5f, 5f, 19f, 19f, 3f); lines(9f, 12f, 15f, 12f) }
        }
        c.drawPath(path, line)
        c.restore()
    }

    companion object {
        /** Home Assistant's own header. */
        const val HEADER = 56f
        /** The one color of a kind of card that isn't also the brand's: Kiln is told it (DashboardPreviews). */
        const val CLIMATE = 0xFFF59E5B.toInt()
        private const val SIDE = 12f
        private const val GAP = 9f
        private const val TOP = 14f
        /** Home Assistant's narrow layout: up to here its sidebar is behind the menu. */
        private const val NARROW = 870f
        private const val SIDEBAR = 256f
        /** A view with a sidebar of its own has it below the rest up to here. */
        private const val BESIDE = 760f
        /** No column gets wider. */
        private const val WIDEST = 500f
        private val MASONRY = floatArrayOf(300f, 600f, 900f, 1200f)
        /** The cards after this one arrive with it. */
        private const val LAST_ROW = 6
    }
}

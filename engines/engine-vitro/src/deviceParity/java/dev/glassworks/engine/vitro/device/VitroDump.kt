/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.graphics.Paint
import android.graphics.PathMeasure
import android.graphics.Rect
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Space
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CalendarCardView
import dev.glassworks.engine.vitro.cards.CalendarEventDialog
import dev.glassworks.engine.vitro.cards.CalendarListView
import dev.glassworks.engine.vitro.cards.ChartTips
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.DrawnText
import dev.glassworks.engine.vitro.cards.DrawnTextSource
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.InputValueText
import dev.glassworks.engine.vitro.cards.LayoutCardView
import dev.glassworks.engine.vitro.cards.GroupSpeakersDialog
import dev.glassworks.engine.vitro.cards.LogbookDetailDialog
import dev.glassworks.engine.vitro.cards.LogbookRow
import dev.glassworks.engine.vitro.cards.MoreInfoHistoryView
import dev.glassworks.engine.vitro.cards.StatisticsGraphCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.cards.isBidiControl
import dev.glassworks.engine.vitro.fonts.WebFonts
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import dev.glassworks.engine.vitro.model.StrategyPanels
import dev.glassworks.engine.vitro.ui.BadgePill
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.CssLineHeight
import dev.glassworks.engine.vitro.ui.ExactTextClip
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.HoldsStill
import dev.glassworks.engine.vitro.ui.HomeWelcomeBanner
import dev.glassworks.engine.vitro.ui.HorizontalStackRow
import dev.glassworks.engine.vitro.ui.MasonryColumnsLayout
import dev.glassworks.engine.vitro.ui.SidebarColumnsLayout
import dev.glassworks.engine.vitro.ui.SidebarStackLayout
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.borderSurface
import dev.glassworks.engine.vitro.ui.unwrapMarginFrame
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * What Vitro shows, read from its views on the device: the card slots (screen px, with the section each sits in) and
 * every text a slot shows, as it shows it. The same shape as the web side's probe (tools/vitro-parity/lib/devicepage.mjs),
 * so DeviceParityReportTest pairs them up. The slot rules are the host harness's (ParityViews.cardSlots in the unit
 * tests, which an androidTest APK can't import), repeated here; keep the two in step.
 */
object VitroDump {
    val generatedPanels = StrategyPanels.ALL + HomeDashboardStrategy.PANEL

    /** The action dialog has a separate window. Freeze and await the frame on the same live decor. */
    internal fun actionDialogRoot(kind: String?): View? = when (kind) {
        "confirm" -> dev.glassworks.engine.vitro.cards.HaConfirmDialog.lastShown
        "code-number", "code-text" -> dev.glassworks.engine.vitro.cards.HaCodeDialog.lastShown
        "speakers" -> GroupSpeakersDialog.lastShown
        "logbook-detail" -> return LogbookDetailDialog.open?.window?.decorView
        "calendar-event" -> return CalendarEventDialog.open?.window?.decorView
        else -> null
    }?.takeIf { it.isShowing }?.window?.decorView

    /**
     * The view whose window a Vitro capture waits on for a fresh frame: an open action dialog's own window (its decor
     * view) when [dialogKind] names one that is showing, else the page's.
     */
    internal fun captureWindowView(pageView: View, dialogKind: String?): View = actionDialogRoot(dialogKind) ?: pageView

    /**
     * The capture's last resort when no frame came: asks the window its frames are awaited on ([captureWindowView]) to
     * lay out and draw again. Asking the page's window while a dialog's window held a stale frame drew a page frame,
     * which passed for the dialog's (#2806).
     */
    internal fun forceCaptureLayout(pageView: View, dialogKind: String?) {
        val root = captureWindowView(pageView, dialogKind).rootView
        root.requestLayout()
        root.invalidate()
    }

    /** Freeze endless animations on the main thread immediately before each capture (optionally at [marqueeMs], #4025). */
    internal fun holdStill(page: View, dialogKind: String? = null, marqueeMs: Long = 0L) {
        freezeTree(page, marqueeMs)
        actionDialogRoot(dialogKind)?.let { freezeTree(it, marqueeMs) }
    }

    private fun freezeTree(v: View, marqueeMs: Long) {
        if (v is HoldsStill) {
            if (marqueeMs > 0L) v.holdStillAt(marqueeMs) else v.holdStill()
        }
        if (v is EditText) {
            // Redraw without the blinking caret, preserving focus and selection (#2220).
            v.isCursorVisible = false
            v.invalidate()
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) freezeTree(v.getChildAt(i), marqueeMs)
    }

    fun all(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i)))
    }

    fun vitroView(root: View): VitroView? = all(root).filterIsInstance<VitroView>().firstOrNull { it.isShown }

    private fun shown(v: View, stop: View): Boolean {
        var cur: View? = v
        while (cur != null) {
            if (cur.visibility != View.VISIBLE || cur.alpha <= 0f) return false
            if (cur === stop) return true
            cur = cur.parent as? View
        }
        return true
    }

    /** The shown view's own tree, never a hidden cached or prepared sibling in [VitroView.contentHost]. */
    private fun activeTree(viewRoot: View): View? =
        if (viewRoot is VitroView && viewRoot.viewCache.isNotEmpty()) viewRoot.viewCache[viewRoot.currentViewIndex]
        else viewRoot

    /** Each card of a masonry view and the index of its column, as the web probe gives HA's (`column`); empty elsewhere. */
    fun masonryColumns(viewRoot: View): Map<View, Int> {
        val tree = activeTree(viewRoot) ?: return emptyMap()
        val row = all(tree).filterIsInstance<MasonryColumnsLayout>().firstOrNull() ?: return emptyMap()
        val out = HashMap<View, Int>()
        for (c in 0 until row.childCount) {
            val col = row.getChildAt(c) as? ViewGroup ?: continue
            for (k in 0 until col.childCount) out[col.getChildAt(k)] = c
        }
        return out
    }

    /** The shown Sections view header card container (`ViewHeaderLayout` / `hui-view-header` `.heading`), or null (#2259). */
    fun viewHeaderCard(viewRoot: VitroView): View? =
        activeTree(viewRoot)?.let { tree ->
            all(tree).filterIsInstance<dev.glassworks.engine.vitro.ui.SectionsViewLayout>().firstOrNull()
                ?.let { layout -> (layout.header as? dev.glassworks.engine.vitro.ui.ViewHeaderLayout)?.takeIf { it.isShown }?.headerCardSlot }
        }

    /** The shown Sections view footer card (`ViewFooterLayout` / `hui-view-footer` `.container > .card`), or null (#3341). */
    fun viewFooterCard(viewRoot: VitroView): View? =
        activeTree(viewRoot)?.let { tree ->
            all(tree).filterIsInstance<dev.glassworks.engine.vitro.ui.SectionsViewLayout>().firstOrNull()
                ?.footer?.takeIf { it.isShown && it.shown() }
                ?.card?.takeIf { it.isShown && it.width > 0 && it.height > 0 }
        }

    /** A generated single-view panel can finish without any cards, such as Lights in a home without lights. */
    fun emptyStrategyPanel(view: VitroView): Boolean {
        if (view.drawnDashboard() !in StrategyPanels.SINGLE) return false
        val config = view.dashboard?.views?.getOrNull(view.currentViewIndex) ?: return false
        return config.subview && config.cards.isEmpty() && config.sections.all { it.cards.isEmpty() } &&
            config.sidebar?.sections.orEmpty().all { it.cards.isEmpty() }
    }

    /** The top-level card slots, in order, each with the index of its section (-1 outside a Sections view). */
    fun slots(viewRoot: VitroView): List<Pair<View, Int>> = cards(viewRoot) + badges(viewRoot).map { it to -1 }

    /** The view's shown badges ([BadgePill]), in order (#2225): each is compared as a card is, after them all. */
    fun badges(viewRoot: View): List<View> {
        val tree = activeTree(viewRoot) ?: return emptyList()
        return all(tree).filterIsInstance<BadgePill>()
            .filter { pill -> generateSequence<View>(pill) { it.parent as? View }.takeWhile { it !== viewRoot }.all { it.visibility == View.VISIBLE && it.width > 0 && it.height > 0 } }.toList()
    }

    /**
     * The corners [v] is drawn with if it's a badge, as the page says HA's (`cornerOf`, lib/devicepage.mjs): CSS px, from the
     * top left clockwise, cut down to its box. Vitro's four are alike. Null for a card.
     */
    fun badgeCorners(v: View, density: Float): List<Double>? =
        (v as? BadgePill)?.let { pill -> List(4) { minOf(pill.corners, v.width / 2f, v.height / 2f) / density.toDouble() } }

    /** The panel row's direct card surfaces, four horizontal radii each in CSS px, as pageProbe reads them (#4541). */
    private fun panelCorners(view: VitroView, slot: View, density: Float): JSONArray? {
        val page = view.dashboard?.views?.getOrNull(view.currentViewIndex) ?: return null
        if (page.type != "panel" || page.cards.firstOrNull()?.type != "horizontal-stack") return null
        // The slot is the stack's ContainedCard. A title or a margin can also sit above its row.
        val row = all(slot).filterIsInstance<HorizontalStackRow>().firstOrNull() ?: return null
        val corners = JSONArray()
        for (i in 0 until row.childCount) {
            val card = row.getChildAt(i).unwrapMarginFrame() as? CardSurface ?: continue
            if (!shown(card, row) || card.width == 0 || card.height == 0) continue
            val surface = card.borderSurface ?: continue
            val radii = surface.surfaceCorners?.radii(surface.bounds)
            val radius = surface.evenRadius ?: 0f
            repeat(4) { corners.put((radii?.get(2 * it) ?: radius) / density.toDouble()) }
        }
        return corners.takeIf { it.length() > 0 }
    }

    private fun cards(viewRoot: VitroView): List<Pair<View, Int>> {
        val tree = activeTree(viewRoot) ?: return emptyList()
        otherViewSlots(tree)?.let { return it.map { v -> v to -1 } }
        val sectionsGrid = all(tree).filterIsInstance<HaGridLayout>().firstOrNull()
            ?: return panelViewSlots(viewRoot).map { v -> v to -1 }
        // The view's header card (when shown, #2259), then its sections, then its sidebar's while it shows, then its
        // footer card (when shown, #3341), as HA's document has them (the host's ParityRender too).
        val sections = all(tree).filterIsInstance<dev.glassworks.engine.vitro.ui.SectionsViewLayout>().firstOrNull()
            ?.sectionsInDocumentOrder() ?: (0 until sectionsGrid.childCount).map(sectionsGrid::getChildAt)
        val out = ArrayList<Pair<View, Int>>()
        viewHeaderCard(viewRoot)?.let { out += it to -1 }
        for ((i, section) in sections.withIndex()) {
            if (section.visibility != View.VISIBLE) continue
            val grid = all(section).filterIsInstance<HaGridLayout>().firstOrNull() ?: continue
            for (j in 0 until grid.childCount) {
                val c = grid.getChildAt(j)
                if (c.javaClass == View::class.java) continue // a pinned card's placeholder
                if (c.visibility != View.VISIBLE || c.width == 0 || c.height == 0) continue
                if (c is TextView) continue // the section's title
                out += c to i
            }
        }
        viewFooterCard(viewRoot)?.let { out += it to -1 }
        return out
    }

    /**
     * The width of [slot]'s box, device px: its own, or its grid cell's for a card that runs out of it (`ha-card`'s
     * `min-width` in the energy distribution). HA's box is the card's element, as wide as the cell whatever runs out of it,
     * so both sides measure what runs out from the same edge ([CardOverflow]'s, in the report). Up to 2 px is rounding.
     */
    fun slotWidth(slot: View): Int {
        val cell = (slot.layoutParams as? HaGridLayout.LayoutParams)?.exactWidthCss ?: return slot.width
        val px = cell * slot.resources.displayMetrics.density
        return if (slot.width > px + 2f) Math.round(px) else slot.width
    }

    /** The left edge of [slotWidth]'s box, for a [slot] that starts at [left]: its cell's, also where the card runs out of it at the left. */
    fun slotLeft(slot: View, left: Int): Int = left + ((slot as? CardSurface)?.cellShift ?: 0)

    private fun otherViewSlots(viewRoot: View): List<View>? {
        fun kids(g: ViewGroup) = (0 until g.childCount).map { g.getChildAt(it) }
        fun shownSlot(v: View) = v.visibility == View.VISIBLE && v.width > 0 && v.height > 0 && v !is Space
        val views = all(viewRoot).toList()
        views.filterIsInstance<MasonryColumnsLayout>().firstOrNull()?.let { row ->
            return kids(row).flatMap { col -> kids(col as ViewGroup) }.filter(::shownSlot)
        }
        views.filterIsInstance<SidebarColumnsLayout>().firstOrNull()?.let { row ->
            return kids(row).flatMap { col -> kids(col as ViewGroup) }.filter(::shownSlot)
        }
        views.filterIsInstance<SidebarStackLayout>().firstOrNull()?.let { stack ->
            return kids(stack).flatMap { col -> kids(col as ViewGroup) }.filter(::shownSlot)
        }
        views.filterIsInstance<LayoutCardView>().firstOrNull()
            ?.takeIf { it.parent is android.widget.ScrollView }
            ?.let { grid -> return grid.tracks.flatMap { kids(it) }.filter(::shownSlot) }
        return null
    }

    /** A panel view's single card (a FrameLayout or PanelScrollView holding the card, or a panel subview's LinearLayout ending in one). */
    private fun panelViewSlots(viewRoot: VitroView): List<View> {
        // Before the first dashboard arrives the outer FrameLayout holds the status and toast layers.
        // Counting those as cards lets ScreenReadiness capture "Connecting…" before Vitro even routes the view.
        val root = viewRoot.viewCache[viewRoot.currentViewIndex] ?: return emptyList()
        val nonPanelScroll = root is android.widget.ScrollView && root !is dev.glassworks.engine.vitro.ui.PanelScrollView
        if (nonPanelScroll || root is dev.glassworks.engine.vitro.ui.SubviewFrame) return emptyList()
        val frame = (root as? android.widget.FrameLayout)
            ?: ((root as? android.widget.LinearLayout)?.takeIf { it.childCount > 0 }?.let { it.getChildAt(it.childCount - 1) } as? android.widget.FrameLayout)
            ?: return emptyList()
        if (frame is android.widget.ScrollView && frame !is dev.glassworks.engine.vitro.ui.PanelScrollView) return emptyList()
        return (0 until frame.childCount).map { frame.getChildAt(it).let { c -> (c as? dev.glassworks.engine.vitro.ui.PanelWarning)?.card ?: c } }
            .filter { it.visibility == View.VISIBLE && it.width > 0 && it.height > 0 }
    }

    /**
     * A text as a view draws it: its layout at ([originX], [originY]) in the view, clipped to [clip] (view px) as the view
     * clips it when it draws: a TextView to its content box across (TextView.onDraw's clipRect: its padding is never
     * drawn on, so a line laid out wider, a horizontally scrolling one, is cut there), a row's text to its own box.
     */
    private class Drawn(
        val view: View, val text: CharSequence, val layout: Layout?, val originX: Float, val originY: Float, val paint: TextPaint, val clip: Rect,
        val exactRight: Float? = null, val exact: ExactTextClip? = null,
        /** How far below its place in [layout] each line is drawn (a wrapped entities state's 22.4 px lines). */
        val lineShift: (Int) -> Float = { 0f },
    )

    // A text field's value (an input_number box, an input_text row, a date's read-only field) isn't read: HA's is an `<input>`'s value, which holds
    // no text node for the web probe to measure, so reading Vitro's alone would report it as text the web doesn't show.
    private fun drawnTexts(slot: View): List<Drawn> = all(slot)
        .filter { (it is TextView && it !is EditText && it !is InputValueText || it is DrawnTextSource) && it.width > 0 && it.height > 0 && shown(it, slot) }
        .flatMap { v ->
            when (v) {
                // A view that draws its text a fraction of a px off its layout, or clips it at a fractional edge (Bubble's
                // marquee in GeckoView's scroll port): read where it draws (ExactTextClip).
                is TextView -> {
                    val mid = (v as? dev.glassworks.engine.vitro.cards.BubbleTextLine)?.midScrollPieces()
                    if (mid != null) {
                        // Mid-scroll Bubble marquee (#4025): emit each drawn copy and separator at its shifted x.
                        mid.map { piece ->
                            val wide = ceil(piece.paint.measureText(piece.text)).toInt() + 1
                            val layout = StaticLayout.Builder.obtain(piece.text, 0, piece.text.length, piece.paint, wide).setIncludePad(false).build()
                            Drawn(v, piece.text, layout, piece.originX - layout.getLineLeft(0), piece.baseline - layout.getLineBaseline(0),
                                piece.paint, Rect(0, 0, v.width, v.height), v.clipRightPx, null)
                        }
                    } else if (v.text.isBlank()) emptyList()
                    else listOf(Drawn(v, v.layout?.text ?: v.text, v.layout, (v.totalPaddingLeft - v.scrollX).toFloat() + ((v as? ExactTextClip)?.textShiftPx ?: 0f),
                        // A line GeckoCutText draws on its CSS line box, off where TextView would (lineBoxShiftPx).
                        (v.totalPaddingTop - v.scrollY).toFloat() + ((v as? GeckoCutText)?.lineBoxShiftPx ?: 0), v.paint,
                        Rect(v.compoundPaddingLeft, 0, v.width - v.compoundPaddingRight, v.height), (v as? ExactTextClip)?.clipRightPx, v as? ExactTextClip))
                }
                // Views that draw text on their own canvas (EntityRowView, PictureStateBadge, …): shared with host parity (#3441).
                is DrawnTextSource -> v.drawnTexts().filter { it.text.isNotBlank() }
                    // A name cut bare at its box is read at Gecko's advances, to its exact edge (GeckoBareCut).
                    .map { Drawn(v, it.layout.text, it.layout, it.left.toFloat(), it.top.toFloat(), it.paint, Rect(it.clipLeft, it.clipTop, it.clipLeft + it.clipWidth, it.clipTop + it.clipHeight),
                        it.exact?.clipRightPx, it.exact, lineShift = it.lineShift) }
                else -> emptyList()
            }
        }.toList()

    /** Tests: the drawn-text strings [drawnTexts] collects under [slot] (shared with host parity, #3441). */
    internal fun drawnTextStrings(slot: View): List<String> = drawnTexts(slot).map { it.text.toString() }

    private fun screen(v: View): IntArray = IntArray(2).also { v.getLocationOnScreen(it) }

    private fun rect(r: Rect): JSONObject = JSONObject().put("x", r.left).put("y", r.top).put("w", r.width()).put("h", r.height())

    private fun weightOf(p: TextPaint): Int {
        if (Build.VERSION.SDK_INT >= 26) p.fontVariationSettings?.let { s -> Regex("'wght'\\s+([0-9.]+)").find(s)?.let { return it.groupValues[1].toFloat().toInt() } }
        val tf = p.typeface
        if (Build.VERSION.SDK_INT >= 28 && tf != null) return tf.weight + if (p.isFakeBoldText) 300 else 0
        return if (tf?.isBold == true || p.isFakeBoldText) 700 else 400
    }

    /**
     * One text as shown: line by line, each line's characters inside what's drawn of it (the view's visible rect, its
     * ancestors' clips included, and the clip the view draws the text in), with the ellipsis Android draws in place of
     * the characters it cut. A character is shown when its middle is, as the web probe reads GeckoView's
     * (lib/devicepage.mjs): a line cut at its box with no ellipsis (a name too narrow for one letter and the "…",
     * EntityRowView.squeezes) shows its first letters, the last of them clipped, read at Gecko's advances to its exact
     * edge as the probe reads HA's (ShownChars, GeckoBareCut). Whitespace collapses as HTML's does, so both sides'
     * strings compare as they read.
     */
    private fun run(d: Drawn, part: RunColor, slot: View, slotIndex: Int, density: Float, windowClip: Rect? = null): JSONObject? {
        val layout = d.layout ?: return null
        val text = layout.text
        // Up to the card and no further, as the web probe reads it: the window's edge isn't a clip there (SlotClip).
        // Panels whose slot ends at the viewport (Energy) also pass [windowClip] so scrolled-off texts stay out (#4767).
        val clip = SlotClip.visibleRect(d.view, slot) ?: return null
        if (windowClip != null && !clip.intersect(windowClip)) return null
        val at = screen(d.view)
        if (!clip.intersect(at[0] + d.clip.left, at[1] + d.clip.top, at[0] + d.clip.right, at[1] + d.clip.bottom)) return null
        val ox = at[0] + d.originX
        // A fractional edge is where the text is cut, with no slack: the half px allowed for a whole-px clip stands for
        // the fraction it can't hold (Gecko's box ends between pixels), which this one holds (ShownChars).
        // The right clip is the view's own (its exact edge rounded) unless an ancestor cuts further in.
        val edges = ShownChars.Edges(clip.left, clip.right, d.exactRight?.let { at[0] + it }, ownRight = clip.right == at[0] + d.clip.right)
        val oy = at[1] + d.originY
        val rows = ShownChars.Rows(clip.top, clip.bottom)
        val read = Lines()
        val graphemes = ShownChars.Graphemes(text)
        var ellipsized = false
        var box: Rect? = null
        var lineHeight = 0f
        val paint = part.paint
        val fm = paint.fontMetrics
        for (line in 0 until layout.lineCount) {
            // Where the line is drawn: a wrapped state's lines sit 22.4 px apart, not at the layout's own height.
            val shift = d.lineShift(line)
            val top = oy + shift + layout.getLineTop(line)
            val bottom = oy + shift + layout.getLineBottom(line)
            // A line shows when its glyphs' middle is inside the clip, as the web probe reads HA's (ShownChars.Rows).
            val mid = ShownChars.Rows.middle(oy + shift + layout.getLineBaseline(line), -fm.ascent, fm.descent)
            val drawn = rows.shows(mid)
            if (!rows.may(mid)) continue
            val lineStart = layout.getLineStart(line)
            val start = max(lineStart, part.start)
            val end = min(layout.getLineEnd(line), part.end)
            if (start >= end) continue
            val ec = layout.getEllipsisCount(line)
            // Past the edge, a cut line isn't one that may show: its "…" decides ([edgeChars]).
            if (!drawn && ec > 0) continue
            val es = if (ec > 0) lineStart + layout.getEllipsisStart(line) else null
            val sb = StringBuilder()
            val sbIn = StringBuilder()
            val sbOut = StringBuilder()
            // Only the color range containing the ellipsis start owns the mark.
            var o = if (es != null && start > es) max(start, es + ec) else start
            var lineLeft = Float.MAX_VALUE
            var lineRight = -Float.MAX_VALUE
            val bidi = ShownChars.bidi(layout, line)
            while (o < end) {
                if (es != null && o == es) {
                    sb.append('…')
                    ellipsized = true
                    val x = ox + layout.getPrimaryHorizontal(o)
                    val ew = paint.measureText("…")
                    // In an RTL paragraph Android draws the ellipsis to the left of the truncation caret.
                    if (layout.getParagraphDirection(line) == Layout.DIR_RIGHT_TO_LEFT) {
                        lineLeft = min(lineLeft, x - ew); lineRight = max(lineRight, x)
                    } else {
                        lineLeft = min(lineLeft, x); lineRight = max(lineRight, x + ew)
                    }
                    o += max(1, ec)
                    continue
                }
                val ch = text[o]
                val n = graphemes.units(o, if (es != null && es > o) min(end, es) else end)
                val chars = text.subSequence(o, o + n)
                // Where the view draws the char: at Gecko's advances for a view that places its glyphs so (ExactTextClip).
                val (l, r) = ShownChars.span(layout, line, o, ox, at[0].toFloat(), d.exact, bidi, count = n)
                if (drawn && edges.shows(l, r)) {
                    sb.append(chars)
                    if (!ch.isProbeSpace()) { lineLeft = min(lineLeft, l); lineRight = max(lineRight, r) }
                }
                if (rows.sure(mid) && edges.sure(l, r)) sbIn.append(chars)
                if (edges.may(l, r)) sbOut.append(chars)
                o += n
            }
            if (!read.add(sb, sbIn, sbOut)) continue
            if (lineRight > lineLeft) {
                // The box is what Gecko's range rects give (lib/devicepage.mjs): each line's glyph box, the font's ascent
                // and descent each rounded up to a device pixel, around the baseline. Not the line's own height, which
                // holds the leading too (a 22.4 px line of 14 px text is 33.6 device px; its glyph box is 26): a box
                // that tall takes in whatever sits under the text, and the weight gate counts that as ink (#1116).
                val baseline = oy + shift + layout.getLineBaseline(line)
                // The box uses the run metrics, including for a bare marker. Elegant fallback reapplies each
                // glyph’s spans to the view paint once, so relative sizes and baseline shifts are not doubled.
                val r = RunBox.glyphs(lineLeft, lineRight, baseline, fm, d.paint, text, start, end)
                box = box?.apply { union(r) } ?: r
                lineHeight = bottom - top
            }
        }
        // A one-line run on a line well under its glyph box (a clock's digits, seconds and AM/PM) is weighed in its line
        // box, as the web probe weighs it (RunBox): `weighBox`. `box` keeps the glyphs whole, which the ink and shape
        // gates leave out. A view placed by its baseline on a CSS line it doesn't lay out says how tall that line is
        // (CssLineHeight).
        val cssLine = (d.view as? CssLineHeight)?.cssLineHeightPx?.takeIf { it > 0f }
        val lines = read.lines
        val weighBox = box?.takeIf { lines == 1 }?.let { b ->
            RunBox.cut(b.top, b.bottom, cssLine ?: lineHeight, paint.textSize).takeIf { (t, h) -> t != b.top || h != b.height() }
                ?.let { (t, h) -> Rect(b.left, t, b.right, t + h) }
        }
        // TextUtils.ellipsize pads the cut text with U+FEFF (zero width) to keep its length, and a bidi control (a
        // CssBlockText's direction mark, #2679) is zero width too: neither is something anyone reads.
        val shown = readable(read.visible)
        if (shown.isEmpty()) return null
        // Whether something above or below cuts into the one line's glyphs, and by how much (device px, #4675),
        // matching lib/devicepage.mjs (`blank = fontSize / 5`).
        val blank = paint.textSize / 5f
        val cutTop = if (box != null && lines == 1) max(0, clip.top - box.top) else 0
        val cutBottom = if (box != null && lines == 1) max(0, box.bottom - clip.bottom) else 0
        val cut = cutTop > blank || cutBottom > blank
        val full = if (part.start == 0 && part.end == text.length) text else text.subSequence(part.start, part.end)
        return JSONObject()
            .put("slot", slotIndex)
            .put("text", readable(full))
            .put("visible", shown)
            .put("lines", lines)
            .put("ellipsized", ellipsized)
            .put("box", box?.let(::rect) ?: JSONObject.NULL)
            .apply { weighBox?.let { put("weighBox", rect(it)) } }
            .apply { read.edgeChars(shown, ellipsized)?.let { (i, o) -> put("inner", i).put("outer", o) } }
            .apply {
                if (cut) put("cut", true)
                if (cutTop > 0) put("cutTop", cutTop)
                if (cutBottom > 0) put("cutBottom", cutBottom)
            }
            .put("size", (paint.textSize / density).toDouble())
            .put("weight", weightOf(paint))
            .put("color", String.format("#%08x", part.color))
            .put("view", d.view.javaClass.simpleName)
    }

    /** ECMAScript \s in devicepage.mjs includes the zero-width padding left by TextUtils.ellipsize. */
    private fun Char.isProbeSpace(): Boolean = this in '\t'..'\r' || this == '\uFEFF' || Character.isSpaceChar(this)

    /**
     * A run's lines as [run] reads them, line by line: [visible] what shows, and [lines] how many lines show a character;
     * `inner` and `outer` the same lines read with the edges [ShownChars.EDGE] in and out, what shows for sure and what
     * may (#3079, [edgeChars]). Those keep every line, one that shows no character too: its only character may be on the
     * edge, as the web probe reads it (lib/devicepage.mjs `spell`, #3089).
     */
    internal class Lines {
        val visible = StringBuilder()
        private val inner = ArrayList<CharSequence>()
        private val outer = ArrayList<CharSequence>()
        var lines = 0
            private set

        /** One drawn line: what [shown] of it, what [sure], what [may]. Whether a character of it shows. */
        fun add(shown: CharSequence, sure: CharSequence, may: CharSequence): Boolean {
            inner += sure
            outer += may
            // A direction mark before a wrapped link can be the preceding color run's only
            // character on the next line. Like readable(), count only the text it shows.
            if (shown.all { it.isProbeSpace() || it.isBidiControl() }) return false
            lines++
            if (visible.isNotEmpty()) visible.append(' ')
            visible.append(shown)
            return true
        }

        /** The run's `inner` and `outer` ([VitroDump.edgeChars]), [shown] being what [visible] reads. */
        fun edgeChars(shown: String, ellipsized: Boolean): Pair<String, String>? =
            edgeChars(shown, ellipsized, inner.joinToString("\n"), outer.joinToString("\n"))
    }

    /** [text] as a reader reads it: no zero-width U+FEFF or bidi control, each run of white space one space. */
    internal fun readable(text: CharSequence): String =
        text.filterNot { it == '\uFEFF' || it.isBidiControl() }.replace(Regex("[\\s\\u00A0]+"), " ").trim()

    /**
     * A run's `inner` and `outer` (#3079): its characters read [ShownChars.EDGE] inside the clip's edges and outside
     * them, when a character sits that near an edge (either differs from [shown]); null otherwise, and on a line an
     * ellipsis cuts, where the "…" decides what shows. [inner] and [outer] keep their lines apart, a "\n" between each
     * line with a character, so the report counts the lines that may show (ParityGates.edgeLines, #3089).
     */
    internal fun edgeChars(shown: String, ellipsized: Boolean, inner: CharSequence, outer: CharSequence): Pair<String, String>? {
        if (ellipsized) return null
        fun lined(t: CharSequence) = t.split('\n').map(::readable).filter { it.isNotEmpty() }.joinToString("\n")
        val i = lined(inner)
        val o = lined(outer)
        return if (readable(i) == shown && readable(o) == shown) null else i to o
    }

    /**
     * The texts of one slot drawn twice on one spot, the copies underneath: a text goes when another with the same
     * visible text overlaps its box, and that one's view covers its middle and draws above it. The web probe reads HA's
     * page the same way (lib/devicepage.mjs): HA's logbook keeps the first day's header in its list and pins a floating
     * copy over it, and Vitro draws both as HA does (its `.floating-date` label, raised over the list).
     */
    private fun covered(runs: List<Pair<View, JSONObject>>): Set<Int> {
        fun box(o: JSONObject) = o.optJSONObject("box")?.let { Rect(it.getInt("x"), it.getInt("y"), it.getInt("x") + it.getInt("w"), it.getInt("y") + it.getInt("h")) }
        val out = HashSet<Int>()
        for ((i, a) in runs.withIndex()) for ((j, b) in runs.withIndex()) {
            if (i == j || j in out || a.first === b.first || a.second.optString("visible") != b.second.optString("visible")) continue
            val ra = box(a.second) ?: continue
            val rb = box(b.second) ?: continue
            if (!Rect.intersects(ra, rb)) continue
            val at = screen(b.first)
            if (!Rect(at[0], at[1], at[0] + b.first.width, at[1] + b.first.height).contains(ra.centerX(), ra.centerY())) continue
            if (drawsAbove(b.first, a.first)) out += i
        }
        return out
    }

    /** Whether [top] draws above [under]: at their nearest common parent, the child holding [top] has the higher Z, or the same Z and comes later. */
    internal fun drawsAbove(top: View, under: View): Boolean {
        val chain = generateSequence(under) { it.parent as? View }.toList()
        var t = top
        while (true) {
            val p = t.parent as? ViewGroup ?: return false
            val k = chain.indexOf(p)
            if (k == 0) return true
            if (k > 0) {
                val u = chain[k - 1]
                return if (t.z != u.z) t.z > u.z else p.indexOfChild(t) > p.indexOfChild(u)
            }
            t = p
        }
    }

    private fun isDescendantOf(v: View, ancestor: View): Boolean {
        var cur: View? = v
        while (cur != null) {
            if (cur === ancestor) return true
            cur = cur.parent as? View
        }
        return false
    }

    private fun addRegion(out: JSONArray, name: String, r: Rect, color: Boolean = false) {
        if (r.width() <= 0 || r.height() <= 0) return
        out.put(JSONObject().put("name", name).put("box", rect(r)).put("color", color))
    }

    private fun addViewRegion(out: JSONArray, name: String, v: View?, color: Boolean = false) {
        if (v == null || !v.isShown || v.width <= 0 || v.height <= 0) return
        val at = screen(v)
        addRegion(out, name, Rect(at[0], at[1], at[0] + v.width, at[1] + v.height), color)
    }

    private fun emitPickerRowRegions(out: JSONArray, prefix: String, row: ViewGroup) {
        addViewRegion(out, prefix, row, false)
        // TargetPickerView puts the leading icon in a FrameLayout (24x24 or 32x32) or a brand ImageView (32x32) as child 0 when present.
        val first = if (row.childCount >= 2) row.getChildAt(0) else null
        if ((first is android.widget.FrameLayout || first is android.widget.ImageView) && first.isShown && first.width > 0 && first.height > 0) {
            addViewRegion(out, "$prefix-icon", first, false)
        }
        val label = all(row).filterIsInstance<TextView>().firstOrNull { it.isShown && it.width > 0 && it.height > 0 }
        addViewRegion(out, "$prefix-label", label, false)
    }

    private fun emitSurfaceContent(
        surface: View, density: Float, texts: JSONArray, charts: JSONArray, described: JSONArray,
        cover: View? = null, coverRect: Rect? = null, windowClip: Rect? = null,
    ) {
        appendTextsAndDescribed(surface, 0, density, texts, described, cover, coverRect, windowClip)
        all(surface).filter { it is ChartView && it.width > 0 && it.height > 0 && shown(it, surface) }.forEach { c ->
            val ca = screen(c)
            charts.put(JSONObject().put("section", -1).put("x", ca[0]).put("y", ca[1]).put("w", c.width).put("h", c.height).put("texts", chartTexts(c, ca)))
        }
    }

    /** [chart]'s own texts at [at] on the screen, px, next to the web dump's of ECharts' display list (#3528). */
    private fun chartTexts(chart: View, at: IntArray): JSONArray = JSONArray().also { out ->
        (chart as? ChartView)?.labels()?.forEach { l ->
            out.put(JSONObject().put("text", l.text).put("x", (at[0] + l.left).toDouble()).put("w", l.width.toDouble()).put("cy", (at[1] + l.cy).toDouble())
                .put("size", l.size.toDouble()).put("bold", l.bold).put("color", String.format("#%08x", l.color)))
        }
    }

    // #1333: read the scene that was drawn. Rebuilding it here could hide a stale layout. HaLineChart
    // starts its first stroke at grid.left, and only the value ticks are right aligned. Both are CSS px.
    private fun statisticsAxis(chart: ChartView): JSONObject {
        val scene = chart.builtScene
        val ticks = JSONArray()
        scene?.texts?.forEach { if (it.align == Paint.Align.RIGHT) ticks.put(it.x.toDouble()) }
        // blankStatisticsScene draws only a snapped axis line. It has no horizontal split to measure.
        val start = FloatArray(2)
        val grid = scene?.strokes?.firstOrNull()?.path
        val hasGrid = ticks.length() > 0 && grid != null && PathMeasure(grid, false).getPosTan(0f, start, null)
        // The chart draws with the synchronous system face. Also record outstanding page font work.
        return JSONObject().put("gridLeftCss", if (hasGrid) start[0].toDouble() else JSONObject.NULL)
            .put("tickXCss", ticks).put("fontsReady", WebFonts.pending.get() == 0)
    }

    /**
     * The whole dump: {slots: [{x, y, w, h, type, section, island, column?}], texts: [...], regions: [...], px: true},
     * screen px. With [dialog] (a More Info screen once its sheet was asked for, or an action dialog screen with
     * [dialogKind] `"confirm"`, `"code-number"`, `"code-text"`, #2212, `"logbook-detail"`, #3989, `"calendar-event"` or `"speakers"`, #4416), the one slot is the open dialog surface;
     * with [panel] (a native panel screen, #2122), the one slot is the native panel (or the whole VitroView while the
     * Add target picker is open over it). [handedOff]: HA's frontend has the screen ([HandoffScreen]), so none of it is
     * Vitro's, whether or not the native view still covers HA's page: `native` is false, and there are no slots.
     */
    fun dump(
        root: View,
        density: Float,
        dialog: Boolean = false,
        wantHistoryTab: Boolean = false,
        panel: Boolean = false,
        wantPicker: Boolean = false,
        regionSpecs: List<Pair<String, String>> = emptyList(),
        dialogKind: String? = null,
        chrome: Boolean = false,
        wantOverflow: Boolean = false,
        wantSidebar: Boolean = false,
        toast: Boolean = false,
        toastId: String? = null,
        popup: Boolean = false,
        captureStatistics: Boolean = false,
        handedOff: Boolean = false,
    ): JSONObject {
        val vv = if (handedOff) null else vitroView(root)
        val slots = JSONArray()
        val texts = JSONArray()
        val described = JSONArray()
        val charts = JSONArray()
        val calendars = JSONArray()
        val regions = JSONArray()
        val openSheet = if (dialog && dialogKind == null) vv?.openSheet else null
        val sheet = openSheet?.takeIf { !wantHistoryTab || it.isShowingHistory }
            ?.surface?.takeIf { it.isShown && it.width > 0 && it.height > 0 }
        // A sheet still loading what it shows (its spinner, or its entity's state words: DialogPending), as the web
        // probe counts HA's dialog's (lib/devicepage.mjs `dialogPending`): DeviceParityRun waits for none.
        var dialogPending = 0
        var panelPending = 0
        var chromePending = 0
        if (sheet != null) {
            val spinners = all(sheet).count { it.javaClass.simpleName == "HaSpinner" && DialogPending.loading(it) && it.width > 0 && it.height > 0 && it.alpha > 0f && shown(it, sheet) }
            all(sheet).filter { it is ChartView && it.width > 0 && it.height > 0 && shown(it, sheet) }.forEach { c ->
                val ca = screen(c)
                charts.put(JSONObject().put("section", -1).put("x", ca[0]).put("y", ca[1]).put("w", c.width).put("h", c.height).put("texts", chartTexts(c, ca)))
            }
            // A More Info History tab stays pending while "Loading history…" is showing (before ChartView draws or
            // MoreInfoHistoryView settles on an empty-history message, #2226).
            val historyEmpty = wantHistoryTab && charts.length() == 0 && all(sheet).filterIsInstance<MoreInfoHistoryView>().any { it.settledEmpty }
            dialogPending = DialogPending.count(spinners, vv?.openSheet) + if (wantHistoryTab && charts.length() == 0 && !historyEmpty) 1 else 0
            val at = screen(sheet)
            val wide = sheet.layoutParams.let { it != null && it.width != ViewGroup.LayoutParams.MATCH_PARENT }
            slots.put(JSONObject().put("x", at[0]).put("y", at[1]).put("w", sheet.width).put("h", sheet.height)
                .put("type", "MoreInfoSheet").put("mode", if (wide) "dialog" else "bottom-sheet").put("section", -1)
                .apply {
                    if (openSheet.isShowingHistory) put("tab", "history")
                    // An entity's details, and whether as YAML.
                    if (all(sheet).any { it is dev.glassworks.engine.vitro.cards.MoreInfoDetailsView && it.isShown }) {
                        put("tab", if (all(sheet).any { it is dev.glassworks.engine.vitro.cards.YamlView && it.isShown }) "details-yaml" else "details")
                    }
                    if (historyEmpty) put("historyEmpty", true)
                }
                .put("island", false).put("islandIds", JSONArray()))
            if (!wide) {
                val ds = sheet as? dev.glassworks.engine.vitro.cards.DialogSurface
                ds?.handleBounds()?.let { hb ->
                    addRegion(regions, "handle", Rect(at[0] + hb.left, at[1] + hb.top, at[0] + hb.right, at[1] + hb.bottom), color = true)
                }
            }
            addViewRegion(regions, "header", vv?.openSheet?.headerChromeView, false)
            addViewRegion(regions, "footer", vv?.openSheet?.footerChromeView, false)
            appendTextsAndDescribed(sheet, 0, density, texts, described)
        } else if (dialog && dialogKind == "confirm") {
            val confirm = dev.glassworks.engine.vitro.cards.HaConfirmDialog.lastView
                ?.takeIf { dev.glassworks.engine.vitro.cards.HaConfirmDialog.lastShown?.isShowing == true && it.panel.isShown && it.panel.width > 0 && it.panel.height > 0 }
            if (confirm != null) {
                val p = confirm.panel
                val at = screen(p)
                slots.put(JSONObject().put("x", at[0]).put("y", at[1]).put("w", p.width).put("h", p.height)
                    .put("type", "HaConfirmDialog").put("mode", "dialog").put("section", -1)
                    .put("island", false).put("islandIds", JSONArray()))
                addViewRegion(regions, "header", confirm.headerChromeView, false)
                addViewRegion(regions, "footer", confirm.footerChromeView, false)
                emitSurfaceContent(p, density, texts, charts, described)
            }
        } else if (dialog && (dialogKind == "code-number" || dialogKind == "code-text")) {
            val code = dev.glassworks.engine.vitro.cards.HaCodeDialog.lastView
                ?.takeIf { dev.glassworks.engine.vitro.cards.HaCodeDialog.lastShown?.isShowing == true && it.panel.isShown && it.panel.width > 0 && it.panel.height > 0 }
            if (code != null) {
                val p = code.panel
                val at = screen(p)
                slots.put(JSONObject().put("x", at[0]).put("y", at[1]).put("w", p.width).put("h", p.height)
                    .put("type", "HaCodeDialog").put("mode", if (code.wide) "dialog" else "bottom-sheet").put("section", -1)
                    .put("island", false).put("islandIds", JSONArray()))
                if (!code.wide) {
                    code.handleBounds()?.let { hb ->
                        addRegion(regions, "handle", Rect(at[0] + hb.left, at[1] + hb.top, at[0] + hb.right, at[1] + hb.bottom), color = true)
                    }
                }
                addViewRegion(regions, "header", code.headerChromeView, false)
                addViewRegion(regions, "footer", code.footerChromeView, false)
                emitSurfaceContent(p, density, texts, charts, described)
            }
        }
        GroupSpeakersDialog.lastView?.takeIf { dialog && dialogKind == "speakers" && GroupSpeakersDialog.lastShown?.isShowing == true && it.panel.width > 0 }?.let { view ->
            val at = screen(view.panel)
            slots.put(JSONObject().put("x", at[0]).put("y", at[1]).put("w", view.panel.width).put("h", view.panel.height)
                .put("type", "GroupSpeakersDialog").put("mode", "dialog").put("section", -1)
                .put("island", false).put("islandIds", JSONArray()))
            addViewRegion(regions, "header", view.headerChromeView, false)
            addViewRegion(regions, "footer", view.footerChromeView, false)
            emitSurfaceContent(view.panel, density, texts, charts, described)
        }
        LogbookDetailDialog.open?.takeIf { dialog && dialogKind == "logbook-detail" }?.let { detail ->
            val view = detail.view?.takeIf { it.panel.isShown && it.panel.width > 0 && it.panel.height > 0 } ?: return@let
            val at = screen(view.panel)
            slots.put(JSONObject().put("x", at[0]).put("y", at[1]).put("w", view.panel.width).put("h", view.panel.height)
                .put("type", "LogbookDetailDialog").put("mode", if (view.wide) "dialog" else "bottom-sheet").put("section", -1)
                .put("island", false).put("islandIds", JSONArray()))
            view.panel.handleBounds()?.let { hb ->
                addRegion(regions, "handle", Rect(at[0] + hb.left, at[1] + hb.top, at[0] + hb.right, at[1] + hb.bottom), color = true)
            }
            addViewRegion(regions, "header", view.headerChromeView, false)
            emitSurfaceContent(view.panel, density, texts, charts, described)
            if (detail.isReading) dialogPending = 1
        }
        CalendarEventDialog.open?.shown?.takeIf { dialog && dialogKind == "calendar-event" && it.panel.isShown && it.panel.width > 0 }?.let { view ->
            val at = screen(view.panel)
            slots.put(JSONObject().put("x", at[0]).put("y", at[1]).put("w", view.panel.width).put("h", view.panel.height)
                .put("type", "CalendarEventDialog").put("mode", "dialog").put("section", -1)
                .put("island", false).put("islandIds", JSONArray()))
            addViewRegion(regions, "header", view.headerChromeView, false)
            // HA's footer is there with no button in it too. Vitro keeps its room under the body.
            view.footerChromeView?.let { addViewRegion(regions, "footer", it, false) }
                ?: addRegion(regions, "footer", Rect(at[0], at[1] + view.panel.getChildAt(view.panel.childCount - 1).bottom, at[0] + view.panel.width, at[1] + view.panel.height))
            emitSurfaceContent(view.panel, density, texts, charts, described)
        }
        if (panel && !chrome && vv != null && vv.drawnDashboard() in generatedPanels) {
            val subviewBar = all(vv).filterIsInstance<dev.glassworks.engine.vitro.ui.SubviewToolbar>()
                .firstOrNull { it.isShown && it.width > 0 && it.height > 0 }
            if ((!vv.header.isShown && subviewBar == null) || (slots(vv).isEmpty() && !emptyStrategyPanel(vv))) panelPending = 1
            val at = screen(vv)
            val viewport = Rect(at[0], at[1], at[0] + vv.width, at[1] + vv.height)
            slots.put(JSONObject().put("x", at[0]).put("y", at[1]).put("w", vv.width).put("h", vv.height)
                .put("type", "StrategyPanel").put("section", -1).put("island", false).put("islandIds", JSONArray()))
            // Only Energy's texts are read up to the screen's edge and around its date bar, as on the web side (lib/devicepage.mjs, #4767).
            val energy = vv.drawnDashboard() == dev.glassworks.engine.vitro.model.EnergyPanel.PANEL
            val footer = if (energy) viewFooterCard(vv) else null
            addViewRegion(regions, "view-footer", footer, false)
            val footerRect = footer?.let { f -> val fa = screen(f); Rect(fa[0], fa[1], fa[0] + f.width, fa[1] + f.height) }
            emitSurfaceContent(vv, density, texts, charts, described, footer, footerRect, viewport.takeIf { energy })
        } else if (panel && !chrome && vv != null) {
            val nativePanel = (0 until vv.childCount).map { vv.getChildAt(it) }
                .filterIsInstance<dev.glassworks.engine.vitro.panels.NativePanelView>().lastOrNull()
                ?.takeIf { it.isShown && it.width > 0 && it.height > 0 }
            val recorder = nativePanel as? dev.glassworks.engine.vitro.panels.RecorderPanelView
            val picker = recorder?.shownPicker?.takeIf { it.isShown && it.width > 0 && it.height > 0 }
            if (nativePanel == null || nativePanel.isLoading || (wantPicker && picker == null)) panelPending = 1
            if (nativePanel != null) {
                val slotView: View = if (picker != null) vv else nativePanel
                val at = screen(slotView)
                slots.put(JSONObject().put("x", at[0]).put("y", at[1]).put("w", slotView.width).put("h", slotView.height)
                    .put("type", nativePanel.javaClass.simpleName).put("section", -1)
                    .put("island", false).put("islandIds", JSONArray()))
                if (picker != null) {
                    if (picker.isSheet) {
                        addViewRegion(regions, "sheet", picker.sheetSurface, false)
                        addViewRegion(regions, "handle", picker.handleView, true)
                    } else {
                        addViewRegion(regions, "popover", picker.sheetSurface, false)
                    }
                    addViewRegion(regions, "search", picker.searchField, false)
                    addViewRegion(regions, "chips", picker.chipsRow, false)
                    val list = picker.rowList
                    val itemRows = (0 until list.childCount).map { list.getChildAt(it) }
                        .filterIsInstance<ViewGroup>()
                        .filter { it.isShown && it.width > 0 && it.height > 0 && !it.contentDescription.isNullOrBlank() }
                        .sortedBy { screen(it)[1] }
                    itemRows.firstOrNull()?.let { emitPickerRowRegions(regions, "first-row", it) }
                    for ((name, rowLabel) in regionSpecs) {
                        itemRows.firstOrNull { it.contentDescription?.toString() == rowLabel }
                            ?.let { emitPickerRowRegions(regions, name, it) }
                    }
                } else if (recorder != null) {
                    addViewRegion(regions, "toolbar", recorder.toolbarChromeView, false)
                    addViewRegion(regions, "sources-pane", recorder.sourcesPaneView, false)
                }
                val pickerRect = picker?.let { p ->
                    val s = p.sheetSurface
                    if (s.isShown && s.width > 0 && s.height > 0) {
                        val sa = screen(s)
                        Rect(sa[0], sa[1], sa[0] + s.width, sa[1] + s.height)
                    } else null
                }
                appendTextsAndDescribed(slotView, 0, density, texts, described, picker, pickerRect)
                all(slotView).filter { it is ChartView && it.width > 0 && it.height > 0 && shown(it, slotView) }.forEach { c ->
                    val ca = screen(c)
                    charts.put(JSONObject().put("section", -1).put("x", ca[0]).put("y", ca[1]).put("w", c.width).put("h", c.height).put("texts", chartTexts(c, ca)))
                }
            }
        }
        if (chrome && vv != null) {
            val subviewBar = all(vv).filterIsInstance<dev.glassworks.engine.vitro.ui.SubviewToolbar>()
                .firstOrNull { it.isShown && it.width > 0 && it.height > 0 }
            val headerView = vv.header.takeIf { it.isShown && it.width > 0 && it.height > 0 } ?: subviewBar
            val toggleView = vv.header.navigationView?.takeIf { it.isShown && it.width > 0 && it.height > 0 }
                ?: subviewBar?.let { bar ->
                    listOfNotNull(bar.backButton, bar.sidebarToggle)
                        .firstOrNull { it.isShown && it.width > 0 && it.height > 0 }
                }
            val actionsView = (subviewBar?.actionsView ?: vv.header.actionsView)?.takeIf { it.isShown && it.width > 0 && it.height > 0 }
            val menuView = vv.header.menu.takeIf { it.open }?.surfaceView?.takeIf { it.isShown && it.width > 0 && it.height > 0 }
            val sidebarView: View? = when {
                !vv.sidebar.isShown -> null
                vv.sidebar.inset > 0 -> vv.sidebar.takeIf { it.width > 0 && it.height > 0 }
                vv.sidebar.open -> vv.sidebar.panelView?.takeIf { it.isShown && it.width > 0 && it.height > 0 }
                else -> null
            }
            if (headerView == null) chromePending++
            if (panel && vv.drawnDashboard() !in generatedPanels) chromePending++
            // Wait for the underlying dashboard view and cards to lay out so chrome captures never race them (#2211).
            if (slots(vv).isEmpty() && !(panel && emptyStrategyPanel(vv))) chromePending++
            if (wantOverflow && menuView == null) chromePending++
            if (wantSidebar && (sidebarView == null || !vv.sidebar.isReady)) chromePending++
            val at = screen(vv)
            slots.put(JSONObject().put("x", at[0]).put("y", at[1]).put("w", vv.width).put("h", vv.height)
                .put("type", "VitroChrome").put("section", -1).put("island", false).put("islandIds", JSONArray()))
            addViewRegion(regions, "header", headerView, true)
            addViewRegion(regions, "header-toggle", toggleView, false)
            addViewRegion(regions, "header-actions", actionsView, false)
            if (panel && vv.drawnDashboard() == HomeDashboardStrategy.PANEL) {
                all(vv).filterIsInstance<HomeWelcomeBanner>().firstOrNull { it.isShown }?.let { banner ->
                    addViewRegion(regions, "welcome", banner, true)
                    addViewRegion(regions, "welcome-button", banner.button)
                }
            }
            addViewRegion(regions, "overflow-menu", menuView, true)
            addViewRegion(regions, "sidebar", sidebarView, true)
            val overlayHost: View? = when {
                menuView != null -> menuView
                vv.sidebar.open && vv.sidebar.inset == 0 && sidebarView != null -> sidebarView
                else -> null
            }
            val overlayRect = overlayHost?.let { ov ->
                val oa = screen(ov)
                Rect(oa[0], oa[1], oa[0] + ov.width, oa[1] + ov.height)
            }
            appendTextsAndDescribed(vv, 0, density, texts, described, overlayHost, overlayRect)
            all(vv).filter { it is ChartView && it.width > 0 && it.height > 0 && shown(it, vv) }.forEach { c ->
                val ca = screen(c)
                charts.put(JSONObject().put("section", -1).put("x", ca[0]).put("y", ca[1]).put("w", c.width).put("h", c.height).put("texts", chartTexts(c, ca)))
            }
        }
        if (toast && vv != null) {
            val t = activeReadyToast(vv, toastId)
            if (t != null) {
                val at = screen(t)
                slots.put(JSONObject().put("x", at[0]).put("y", at[1]).put("w", t.width).put("h", t.height)
                    .put("type", "HaToast").put("section", -1)
                    .put("island", false).put("islandIds", JSONArray()))
                addViewRegion(regions, "toast", t, true)
                appendTextsAndDescribed(t, 0, density, texts, described)
            }
        }
        if (popup && vv != null) {
            PopUpStep.surface(vv)?.let { p ->
                val at = screen(p)
                slots.put(JSONObject().put("x", at[0]).put("y", at[1]).put("w", p.width).put("h", p.height)
                    .put("type", p.javaClass.simpleName).put("section", -1).put("island", false).put("islandIds", JSONArray()))
                addViewRegion(regions, "popup", p, false)
                emitSurfaceContent(p, density, texts, charts, described)
            }
        }
        if (vv != null && !dialog && !panel && !chrome && !toast && !popup) {
            val columns = masonryColumns(vv)
            viewHeaderCard(vv)?.let { addViewRegion(regions, "view-header", it, color = true) }
            viewFooterCard(vv)?.let { addViewRegion(regions, "view-footer", it, color = true) }
            for ((i, pair) in slots(vv).withIndex()) {
                val (v, section) = pair
                val at = screen(v)
                // A card in an island is drawn by its own web page (GeckoView inside Vitro): its texts aren't views.
                val islands = all(v).filterIsInstance<WebIslandCardView>().toList()
                val island = islands.isNotEmpty()
                // Each island page's slot id, which its report to the run names (DeviceParityRun.waitForIslands). Only
                // islands on screen: one a condition hides has its page hidden on purpose, and the run waits for none.
                val shownIslands = islands.filter { it.isShown }
                val islandIds = JSONArray().also { a -> shownIslands.mapNotNull { it.islandSlotId }.forEach { a.put(it) } }
                // How many of them are on screen: a slot whose islands a condition all hides has none to wait for.
                slots.put(JSONObject().put("x", slotLeft(v, at[0])).put("y", at[1]).put("w", slotWidth(v)).put("h", v.height)
                    .put("type", v.javaClass.simpleName).put("section", section).put("island", island).put("islandIds", islandIds)
                    .put("islandsShown", shownIslands.size)
                    // Each shown island's card type, in the order of [islandIds]: a missed island's report line names it.
                    .put("islandTypes", JSONArray().also { a -> shownIslands.filter { it.islandSlotId != null }.forEach { a.put(it.config.type) } })
                    // Each shown island's views at the capture, device px, in the order of [islandIds] (#1721): the island's
                    // width, its page's view (the widest child: the page reaches past the island by its overflow), and that
                    // reach, to set against the page's own report of its layout (islands.json).
                    .put("islandViews", JSONArray().also { a ->
                        shownIslands.filter { it.islandSlotId != null }.forEach { isl ->
                            val page = (0 until isl.childCount).map(isl::getChildAt).maxByOrNull { it.width }
                            a.put(JSONObject().put("w", isl.width).put("page", page?.width ?: -1).put("reach", isl.overflowEndPx))
                        }
                    })
                    // Each shown island's own rect on the screen, device px, in the order of [islandIds]: the run looks
                    // for an uncomposited island inside a card that holds more than it (#1599).
                    .put("islandRects", JSONArray().also { a ->
                        shownIslands.filter { it.islandSlotId != null }.forEach { isl ->
                            val r = screen(isl)
                            a.put(JSONArray().put(r[0]).put(r[1]).put(isl.width).put(isl.height))
                        }
                    })
                    .apply {
                        columns[v]?.let { put("column", it) }
                        badgeCorners(v, density)?.let { put("badge", true).put("corners", JSONArray(it)) }
                        panelCorners(vv, v, density)?.let { put("corners", it) }
                    })
                appendTextsAndDescribed(v, i, density, texts, described)
                // Each chart's box, next to the web dump's ECharts canvases (#1306).
                all(v).filterIsInstance<ChartView>().filter { it.width > 0 && it.height > 0 && shown(it, v) }.forEach { c ->
                    val ca = screen(c)
                    val box = JSONObject().put("section", section).put("x", ca[0]).put("y", ca[1]).put("w", c.width).put("h", c.height).put("texts", chartTexts(c, ca))
                    if (captureStatistics && v is StatisticsGraphCardView) box.put("axis", statisticsAxis(c))
                    charts.put(box)
                }
                // Each calendar's month grid: the scroll it draws, which of FullCalendar's outcomes that is, the others,
                // and whether the run held it at HA's (#1453, CalendarScrollPick), for the report and whoever reads it.
                all(v).filterIsInstance<CalendarCardView>().forEach { c ->
                    val outcomes = JSONObject().also { o -> c.monthScrollOutcomes.forEach { (k, s) -> o.put(k.name, s.toDouble()) } }
                    calendars.put(JSONObject().put("slot", i).put("section", section).put("scroll", c.monthScrollCss.toDouble())
                        .put("window", c.monthScrollWindow.name).put("outcomes", outcomes).put("held", c.monthScrollHold != null))
                }
            }
        }
        return JSONObject().put("engine", "vitro").put("native", vv != null).put("density", density.toDouble())
            .put("slots", slots).put("texts", texts).put("described", described).put("regions", regions)
            .put("charts", charts).put("calendars", calendars).put("dialogPending", dialogPending).put("dialogPresent", openSheet != null)
            .put("panelPending", panelPending).put("chromePending", chromePending)
    }

    /**
     * Emits visible text runs (dropping texts covered by a sibling/ancestor or hidden beneath an open overlay) and
     * canvas-described accessibility labels under [root] into [texts] and [described] for [slotIndex].
     */
    internal fun appendTextsAndDescribed(
        root: View,
        slotIndex: Int,
        density: Float,
        texts: JSONArray,
        described: JSONArray,
        overlayHost: View? = null,
        overlayRect: Rect? = null,
        windowClip: Rect? = null,
    ) {
        // Behind an open menu, sheet, or sticky footer, as the web probe leaves it out.
        fun behind(view: View, run: JSONObject): Boolean {
            if (overlayHost == null || overlayRect == null || isDescendantOf(view, overlayHost)) return false
            val b = run.optJSONObject("box") ?: return false
            return overlayRect.contains(b.getInt("x") + b.getInt("w") / 2, b.getInt("y") + b.getInt("h") / 2)
        }
        fun clipByOverlay(view: View, run: JSONObject): JSONObject {
            if (overlayHost == null || overlayRect == null || isDescendantOf(view, overlayHost)) return run
            if (run.optInt("lines", 1) != 1) return run
            val b = run.optJSONObject("box") ?: return run
            val left = b.getInt("x"); val top = b.getInt("y"); val right = left + b.getInt("w"); val bottom = top + b.getInt("h")
            if (left < overlayRect.right && right > overlayRect.left && top < overlayRect.top && bottom > overlayRect.top) {
                val cb = max(run.optInt("cutBottom", 0), bottom - overlayRect.top)
                run.put("cutBottom", cb)
                if (cb > run.optDouble("size", 0.0) * density / 5.0) run.put("cut", true)
            }
            return run
        }
        val runs = drawnTexts(root).flatMap { d ->
            RunColor.ranges(d.text, d.paint).map { d to it }
        }.mapNotNull { (d, part) ->
            val r = run(d, part, root, slotIndex, density, windowClip)?.takeUnless { behind(d.view, it) }?.let { clipByOverlay(d.view, it) } ?: return@mapNotNull null
            d.view to r
        }
        val under = covered(runs)
        runs.forEachIndexed { k, (v, r) ->
            if (k in under) return@forEachIndexed
            val b = r.optJSONObject("box")
            if (b != null && HiddenText.under(root, v, Rect(b.getInt("x"), b.getInt("y"), b.getInt("x") + b.getInt("w"), b.getInt("y") + b.getInt("h")))) r.put("covered", true)
            texts.put(r)
        }
        // Text a view draws on its canvas (a thermostat's dial, a gauge, a tapped chart's box, in a window of its own): read
        // as it's drawn (CanvasTexts, #4409). Only a view that draws none is described for screen readers: present, with
        // nothing to measure, as the host harness reads it (ParityViews.describedViews). One that draws text nobody could read
        // isn't, so what the web shows there is missing here and fails. A chart's own texts are in `charts`.
        val drawing = all(root).filter { it !is TextView && it !is ViewGroup && !it.contentDescription.isNullOrBlank() && it.width > 0 && it.height > 0 && shown(it, root) }
        val box = ChartTips.owner?.takeIf { isDescendantOf(it, root) }?.let { ChartTips.placed?.first }?.let { all(it).firstOrNull { v -> v is ChartTips.Box } }
        for (v in drawing + listOfNotNull(box)) {
            val read = if (v is ChartView) null else CanvasTexts.read(v)
            if (read?.draws != true) {
                described.put(JSONObject().put("slot", slotIndex).put("text", readable(v.contentDescription)))
                continue
            }
            canvasRuns(v, read.texts, if (v === box) v else root, slotIndex, density, windowClip).filterNot { behind(v, it) }.map { clipByOverlay(v, it) }.forEach(texts::put)
        }
    }

    /** Each of the texts [view] draws on its canvas, as [run] gives a laid-out one. [slot]: the card it's in, which may cut it. */
    private fun canvasRuns(view: View, drawn: List<CanvasTexts.Drawn>, slot: View, slotIndex: Int, density: Float, windowClip: Rect? = null): List<JSONObject> {
        val at = screen(view)
        val reported = (view as? DrawnTextSource)?.drawnTexts().orEmpty()
        return drawn.mapNotNull { t ->
            if (reported.any { isLineOf(it, t) }) return@mapNotNull null
            val wide = ceil(t.paint.measureText(t.text)).toInt() + 1
            val layout = StaticLayout.Builder.obtain(t.text, 0, t.text.length, t.paint, wide).setIncludePad(false).build()
            val d = Drawn(view, t.text, layout, t.left - layout.getLineLeft(0), t.baseline - layout.getLineBaseline(0), t.paint, t.clip)
            val r = run(d, RunColor(0, t.text.length, t.paint.color, t.paint), slot, slotIndex, density, windowClip) ?: return@mapNotNull null
            if (r.getString("visible") == readable(t.text)) {
                // Its sides to the nearest px, as the report rounds the web's, and no further than the px the next text starts on:
                // a dial's unit starts where its number ends, and that px holds the unit's ink.
                val next = drawn.filter { it !== t && it.left > (t.left + t.right) / 2 && it.baseline > t.baseline - t.paint.textSize && it.baseline <= t.baseline + 1f }.minOfOrNull { it.left }
                val left = (at[0] + t.left).roundToInt()
                val right = min((at[0] + t.right).roundToInt(), next?.let { (at[0] + it).toInt() } ?: Int.MAX_VALUE)
                r.getJSONObject("box").put("x", left).put("w", max(1, right - left))
            }
            r.put("ellipsized", t.text.endsWith('…')).put("canvas", true)
        }
    }

    /** Whether [t] is a line, or part of one, of a text its view reports itself: the same words on the same baseline. */
    private fun isLineOf(reported: DrawnText, t: CanvasTexts.Drawn): Boolean = (0 until reported.layout.lineCount).any { i ->
        val l = reported.layout
        abs(reported.top + reported.lineShift(i) + l.getLineBaseline(i) - t.baseline) <= 2f &&
            readable(t.text) in readable(l.text.subSequence(l.getLineStart(i), l.getLineEnd(i)))
    }

    /** Stable toast id the device parity runner assigns to its configured notification (#2213). */
    const val PARITY_TOAST_ID = "vitro-device-parity-toast"

    /**
     * The active toast view inside [root] (matching [toastId] when specified, else newest) once it is attached,
     * visible, laid out, and settled at full opacity (#2213), or `null` while hidden or mid-fade.
     */
    fun activeReadyToast(root: View, toastId: String? = null): View? {
        val vv = vitroView(root) ?: return null
        return vv.toastsHost.activeToastView(toastId)?.takeIf {
            it.isAttachedToWindow && it.isShown && it.width > 0 && it.height > 0 && it.alpha >= 0.99f
        }
    }

    /**
     * Locates the clickable view inside [card] that triggers an action dialog (`confirm`, `code-number`,
     * `code-text`, #2212, `logbook-detail`, `calendar-event` or `speakers`). For feature-backed code dialogs, returns `null` until the requested feature view is
     * attached and shown rather than falling back to an unrelated clickable control on the card.
     */
    fun findActionDialogTarget(card: View, kind: String): View? = when (kind) {
        // An entities row's own button (#3886), not the row, whose tap opens More Info.
        "confirm" -> all(card).firstOrNull { it.isShown && it.isClickable && (it is TextView || card !is EntitiesCardView) }
        "code-number" -> {
            val feat = all(card).firstOrNull { it.tag == "tile-feature:alarm-modes" && it.isShown } ?: return null
            val armHome = dev.glassworks.engine.vitro.data.HaText.ui("component.alarm_control_panel.entity_component._.state.armed_home")
            all(feat).firstOrNull { it.isShown && it.isClickable && it.contentDescription?.toString() == armHome }
                ?: all(feat).firstOrNull { it.isShown && it.isClickable && !it.isSelected }
        }
        "code-text" -> {
            val feat = all(card).firstOrNull { it.tag == "tile-feature:lock-commands" && it.isShown } ?: return null
            all(feat).firstOrNull { it.isShown && it.isClickable && it.isEnabled }
        }
        // The media card's button with the speakers (#4416).
        "speakers" -> dev.glassworks.engine.vitro.data.HaText.ui("ui.card.media_player.join").let { join -> all(card).firstOrNull { it.isShown && it.hasOnClickListeners() && it.contentDescription?.toString() == join } }
        // The newest entry's row, once the logbook has answered (#3989).
        "logbook-detail" -> all(card).firstOrNull { it is LogbookRow && it.isShown && it.hasOnClickListeners() }
        // The first event of the calendar's list, once every calendar has answered.
        "calendar-event" -> all(card).firstOrNull { it is CalendarListView }?.let { list -> all(list).firstOrNull { it.isShown && it.hasOnClickListeners() } }
        else -> null
    }

    /**
     * Waits for an action dialog trigger to become available and retries clicking it until [isOpen] reports true or
     * [timeoutMs] elapses (#2212). Keeps polling every [pollMs] while [tryTrigger] returns false (delayed feature),
     * and paces repeated clicks by [retryClickMs] once a click succeeds so an opening dialog is not double-clicked.
     */
    fun openActionDialogUntil(
        timeoutMs: Long,
        pollMs: Long = 150L,
        retryClickMs: Long = 1_000L,
        nowMs: () -> Long,
        sleepMs: (Long) -> Unit,
        isOpen: () -> Boolean,
        tryTrigger: () -> Boolean,
    ): Boolean {
        val start = nowMs()
        var lastClickAt = Long.MIN_VALUE
        while (true) {
            if (isOpen()) return true
            val now = nowMs()
            if (now - start >= timeoutMs) return false
            if (lastClickAt == Long.MIN_VALUE || now - lastClickAt >= retryClickMs) {
                if (tryTrigger()) {
                    lastClickAt = nowMs()
                    if (isOpen()) return true
                }
            }
            sleepMs(pollMs)
        }
    }

    /**
     * Keeps an open [HaCodeDialog]'s soft keyboard down for the capture, with no blinking cursor, and leaves the field
     * focused so its focused style stays as HA draws it. HA's page never shows a keyboard, and one in Vitro lifts the
     * centered dialog by half its height (#2806). Returns false when no code dialog is open.
     *
     * Hiding the keyboard once isn't enough. The text dialog's window asks for it (`SOFT_INPUT_STATE_VISIBLE`) when it
     * gains focus, which can come after the dialog is laid out and after the hide. So the hold also turns that request
     * to always-hidden. Its adjust mode stays, so the dialog lays out as it does for a user.
     */
    fun holdCodeDialogKeyboardDown(): Boolean {
        val dialog = dev.glassworks.engine.vitro.cards.HaCodeDialog.lastShown ?: return false
        val view = dev.glassworks.engine.vitro.cards.HaCodeDialog.lastView ?: return false
        if (!dialog.isShowing) return false
        dialog.window?.let { w ->
            val adjust = w.attributes.softInputMode and android.view.WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
            w.setSoftInputMode(adjust or android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        }
        view.codeInput.isCursorVisible = false
        view.codeInput.showSoftInputOnFocus = false
        view.context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(view.windowToken, 0)
        return true
    }

    /** Where the open code dialog is on the screen, px; null without one. */
    fun codeDialogPlace(): Pair<Int, Int>? {
        if (dev.glassworks.engine.vitro.cards.HaCodeDialog.lastShown?.isShowing != true) return null
        val view = dev.glassworks.engine.vitro.cards.HaCodeDialog.lastView?.takeIf { it.isLaidOut } ?: return null
        return IntArray(2).also(view::getLocationOnScreen).let { it[0] to it[1] }
    }

    /**
     * Each calendar's month grid held at the outcome HA's page drew on the same screen, where that's one of
     * FullCalendar's others ([CalendarScrollPick]): [web] is the web dump's scrolls by section, paired with Vitro's
     * calendars in order within each section (a section whose counts differ is left alone). Returns what it held,
     * one line each, for the log.
     */
    fun holdCalendarScrolls(root: View, web: Map<Int, List<Double>>): List<String> {
        val vv = vitroView(root) ?: return emptyList()
        val bySection = LinkedHashMap<Int, MutableList<CalendarCardView>>()
        for ((v, section) in slots(vv)) all(v).filterIsInstance<CalendarCardView>().forEach { bySection.getOrPut(section) { ArrayList() } += it }
        val held = ArrayList<String>()
        for ((section, cards) in bySection) {
            val tops = web[section] ?: continue
            if (tops.size != cards.size) continue
            for ((c, top) in cards.zip(tops)) {
                val outcomes = c.monthScrollOutcomes.mapValues { it.value.toDouble() }
                val pick = CalendarScrollPick.pick(top, c.monthScrollWindow, outcomes) ?: continue
                held += String.format(java.util.Locale.ROOT, "section %d: HA's grid at %.2f px, Vitro's %s %.2f → %s %.2f", section, top, c.monthScrollWindow, c.monthScrollCss, pick, outcomes.getValue(pick))
                c.monthScrollHold = pick
            }
        }
        return held
    }
}

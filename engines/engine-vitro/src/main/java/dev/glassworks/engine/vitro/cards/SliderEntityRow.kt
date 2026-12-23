/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.GeckoWrap
import dev.glassworks.engine.vitro.ui.TimestampText
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.entityNotFoundWarning
import dev.glassworks.engine.vitro.ui.mirrorChildren
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/** A row of the entities card that places its texts itself from the row's unrounded top. */
internal interface SnapsInRow {
    /** The row's top lies [topAu] app units under its whole px, and it is [boxAu] tall. */
    fun snapIn(row: View, topAu: Int, boxAu: Int)
}

/**
 * `custom:slider-entity-row` 17.5.0: an entities row with a slider for its entity, and at its end the state or a toggle.
 * What it slides and sends is [SliderRowModel]'s; its slider is Home Assistant's own ([HaRowSlider]).
 */
internal object SliderEntityRow {
    /** The card's own words for an entity that isn't there. */
    fun notFound(ctx: VitroCardContext, entityId: String): View =
        entityNotFoundWarning(ctx, haUi("ui.panel.lovelace.warning.entity_not_found", "Entity not available: {entity}", "entity" to entityId))

    fun build(ctx: VitroCardContext, row: EntityRowConfig, name: () -> String, rowContentWidth: () -> Int): EntityRowControls.Control {
        val model = SliderRowModel(row.raw ?: JSONObject(), row.entity)
        val view = SliderRowView(ctx, model, row.entity, name, rowContentWidth)
        return EntityRowControls.Control(
            view, hideName = model.fullRow, spills = true, alone = model.fullRow, badge = !model.fullRow || model.showsIcon,
            empty = { s -> model.fullRow && model.hidesWhenOff && s != null && view.read(s).off }, update = view::bind,
        )
    }
}

/**
 * `.wrapper`: the slider and what follows it, at the row's end, 40 px tall. It stands in the slot of
 * `hui-generic-entity-row`, which lets no touch of it through to the row.
 */
@SuppressLint("ViewConstructor")
internal class SliderRowView(
    private val ctx: VitroCardContext, private val model: SliderRowModel, private val entityId: String,
    private val name: () -> String, private val rowContentWidth: () -> Int,
) : ViewGroup(ctx.context), SnapsInRow {
    internal val slider = HaRowSlider(ctx, scrolls = true, stepsFromZero = true) { v -> send(v) }
    internal val text = SliderRowText(ctx)
    private var state: EntityState? = null
    private var off = false

    // ---- `renderToggle`: a switch, a cover's three buttons or a player's mute button

    private val switch = if (model.toggles && entityId.substringBefore('.') !in OWN_TOGGLES) HaSwitchView(ctx) else null
    private val mute = if (model.toggles && entityId.startsWith("media_player.")) MediaPlayerRow.RoundButton(ctx) else null
    private val coverHost = if (model.toggles && entityId.startsWith("cover.")) LinearLayout(ctx.context) else null
    private val cover = coverHost?.let { CoverRowButtons(ctx, entityId, it, text.space, overhang = 0f, tilts = false) }
    internal val end: View? = switch ?: mute ?: coverHost

    init {
        clipChildren = false
        isClickable = true
        VitroAccess.notAControl(this)
        addView(slider)
        addView(text)
        end?.let(::addView)
        slider.gradient = model.gradient
        switch?.apply {
            isClickable = true
            setGuardedClickListener { EntityRowSupport.toggleRowEntity(ctx, entityId, ctx.store[entityId]) }
        }
    }

    private fun degrees() = ctx.haConfig().optJSONObject("unit_system")?.optString("temperature").orEmpty()
    fun read(s: EntityState) = model.read(s, ctx.now(), degrees())

    private fun send(v: Double) {
        val s = state ?: return
        for (c in model.calls(s, v)) ctx.callService(c.domain, c.service, c.data, null)
    }

    private val ticking: (EntityState, Long) -> String? = { s, now -> if (model.ticks(s)) model.read(s, now, degrees()).text else null }

    fun bind(s: EntityState?) {
        refresh(s)
        if (s != null && model.ticks(s) || TimestampText.isTicking(this)) {
            TimestampText.show(this, { text.text }, { refresh(ctx.store[entityId]) }, s, text.text, ctx.now, { ctx.store[it] }, ctx.main, ticking)
        }
    }

    private fun refresh(s: EntityState?) {
        val wasOn = state != null && !off
        state = s
        val r = s?.let(::read)
        off = r?.off != false
        val slides = r != null && r.slides && !(r.off && model.hidesWhenOff)
        // Hidden, or turned off by someone else, it ends the edit in hand: nothing is sent.
        if (!slides) slider.stop() else if (wasOn && off) slider.stopKeys()
        if (r != null && s != null && slides) {
            slider.show(r.min, r.max, r.step, r.value, name()) { v -> model.said(s, v, degrees()) }
        }
        switch?.apply {
            contentDescription = EntityRowSupport.toggleLabel(name())
            setOn(EntityRowSupport.isToggleChecked(s))
            isEnabled = s?.state != "unavailable"
        }
        cover?.update(s)
        mute?.let { m ->
            val muted = s?.attributes?.get("is_volume_muted") == true
            m.show(if (muted) "mdi:volume-off" else "mdi:volume-high", if (muted) "media_volume_unmute" else "media_volume_mute") {
                ctx.callService("media_player", "volume_mute", JSONObject().put("entity_id", entityId).put("is_volume_muted", !muted), null)
            }
        }
        // A new text as wide as the last one only draws (a timer's next second).
        val wider = text.show(if (s == null) "" else r?.text ?: s.formattedState())
        val shows = if (slides) VISIBLE else GONE
        if (slider.visibility != shows) slider.visibility = shows
        if (wider || saysState() != (text.visibility == VISIBLE)) requestLayout()
    }

    private fun widthCss() = rowContentWidth() / ctx.dp
    private fun saysState() = state != null && model.saysState(off, widthCss().roundToInt())

    // ---- layout, CSS px

    /** A part of the row as CSS's flexible lengths see it. It never grows. */
    private class Part(val basis: Float, val min: Float, val max: Float = Float.MAX_VALUE, val margin: Float = 0f) {
        var size = basis.coerceIn(min, max)
    }

    /** `flex-shrink` (css-flexbox-1, 9.7): what the parts are over [room] by, each gives by its width, down to its least. */
    private fun shrink(room: Float, parts: List<Part>) {
        if (parts.map { it.size + it.margin }.sum() <= room) return
        // One its least already made wider than its content keeps that.
        val open = parts.filter { it.basis >= it.size }.toMutableList()
        while (open.isNotEmpty()) {
            val less = parts.map { it.margin + if (it in open) it.basis else it.size }.sum() - room
            val sum = open.map { it.basis }.sum()
            val want = open.associateWith { it.basis - less * it.basis / sum }
            for (p in open) p.size = want.getValue(p).coerceIn(p.min, p.max)
            // Past its least or its most, it stays there and the others share again.
            val past = open.map { it.size - want.getValue(it) }.sum()
            if (abs(past) < 1e-3f) return
            open.removeAll { val gave = it.size - want.getValue(it); if (past > 0f) gave > 0f else gave < 0f }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val slides = slider.visibility == VISIBLE
        val says = saysState()
        text.visibility = if (says) VISIBLE else GONE
        val last = when {
            says -> Part(text.natural / ctx.dp, STATE, max = max(STATE, text.natural / ctx.dp))
            switch != null -> Part(SWITCH, SWITCH, SWITCH, margin = 8f)
            end != null -> endWidth().let { Part(it, it, it) }
            else -> null
        }
        val least = (if (slides) SLIDER else 0f) + (last?.margin ?: 0f) + if (says) max(STATE, text.widestWord / ctx.dp) else last?.min ?: 0f
        val row = widthCss()
        val room = if (model.fullRow) max(least, row - if (model.showsIcon) BADGE else 0f) else {
            // `.info { flex: 1 1 30% }` with its 24 px of padding, and `.wrapper { flex: 7 }`.
            val free = row - BADGE - (0.3f * row + 24f)
            if (free <= least) least else max(least, free * 7f / 8f)
        }
        val track = if (slides) Part(room, SLIDER, if (model.wide) Float.MAX_VALUE else WIDEST) else null
        shrink(room, listOfNotNull(track, last))
        fun exactly(px: Float) = MeasureSpec.makeMeasureSpec(px.roundToInt(), MeasureSpec.EXACTLY)
        endCss = last?.let { it.size + it.margin } ?: 0f
        track?.let { slider.measure(exactly((it.size + 16f) * ctx.dp), exactly(32f * ctx.dp)) }
        if (says) text.lay(last!!.size * ctx.dp, HEIGHT * ctx.dp)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        if (mute != null) mute.measure(exactly(BUTTON * ctx.dp), exactly(BUTTON * ctx.dp)) else end?.measure(free, free)
        // As wide as it needs, past what a row of its own has for it ([EntityRowLayout]).
        val given = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(widthMeasureSpec) else 0
        setMeasuredDimension(max(given, (room * ctx.dp).roundToInt()), (HEIGHT * ctx.dp).roundToInt())
    }

    private var endCss = 0f
    private fun endWidth() = if (mute != null) BUTTON else 3 * BUTTON + 2 * text.space / ctx.dp

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val (w, h) = r - l to b - t
        fun put(v: View, right: Int) = v.layout(right - v.measuredWidth, (h - v.measuredHeight) / 2, right, (h - v.measuredHeight) / 2 + v.measuredHeight)
        if (text.visibility == VISIBLE) put(text, w - text.boxPx + text.measuredWidth)
        // The toggle's 8 px are `margin-left`: outside it on a page that runs from the right.
        end?.let { put(it, if (switch != null && pageRtl(this)) w - ctx.px(8f) else w) }
        // The slider's view reaches 8 px past its track at both ends.
        if (slider.visibility == VISIBLE) put(slider, w - (endCss * ctx.dp).roundToInt() + ctx.px(8f))
        mirrorChildren(this)
    }

    override fun snapIn(row: View, topAu: Int, boxAu: Int) {
        if (text.visibility == VISIBLE) text.snap(topAu, boxAu, GeckoSnap.topIn(text, row))
        switch?.let { it.offsetTopAndBottom(GeckoSnap.centeredTop(topAu, boxAu, it.height, ctx.dp) - GeckoSnap.topIn(it, row)) }
    }

    override fun shouldDelayChildPressedState(): Boolean = false

    private companion object {
        const val HEIGHT = 40f
        const val BADGE = 40f
        const val STATE = 45f
        const val SLIDER = 100f
        const val WIDEST = 200f
        const val SWITCH = 38f
        const val BUTTON = 48f
        val OWN_TOGGLES = setOf("cover", "media_player")
    }
}

/**
 * `.state { min-width: 45px; text-align: end }`: the state's words, broken at spaces when the row leaves less than they
 * need, each line on the row's 1.6 line. A word wider than its box starts with it and runs out of its end.
 */
@SuppressLint("ViewConstructor")
internal class SliderRowText(private val ctx: VitroCardContext) : View(ctx.context), DrawnTextSource {
    private val paint = EntityRowView.paint(ctx)
    private val au = GeckoTextCut.appUnitsPerDevPx(ctx.dp)
    private fun wide(t: CharSequence): Float = if (t.isEmpty()) 0f else GeckoTextCut.advances(t, paint, au).sum() / au.toFloat()

    /** A space of the row's text, px. */
    val space: Float = Layout.getDesiredWidth(" ", paint)
    var text: String = ""
        private set
    /** Its width on one line, px, and its widest word's. */
    var natural = 0f
        private set
    var widestWord = 0f
        private set

    /** Shows [value]. True when it takes another width than the last. */
    fun show(value: String): Boolean {
        if (value == text) return false
        text = value
        contentDescription = value
        val was = natural to widestWord
        natural = wide(value)
        widestWord = value.split(' ').maxOf(::wide)
        lines = emptyList()
        if (width > 0) make()
        invalidate()
        return was != natural to widestWord
    }

    private class Line(val layout: Layout, val wide: Float)
    private var lines: List<Line> = emptyList()
    private var box = 0f
    val boxPx: Int get() = box.roundToInt()
    /** The page ran from the right as the lines were made. */
    private var rtl = false
    private fun direction() = if (rtl) TextDirectionHeuristics.RTL else TextDirectionHeuristics.LTR

    /** Lays it out in a box [width] px wide. */
    fun lay(width: Float, height: Float) {
        if (width != box || lines.isEmpty()) { box = width; make() }
        // From the box's start to the end of the widest line, past the box's end where that's wider.
        val wide = max(boxPx, ceil(lines.maxOfOrNull { it.wide } ?: 0f).toInt())
        measure(MeasureSpec.makeMeasureSpec(wide, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height.roundToInt(), MeasureSpec.EXACTLY))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))

    private fun make() {
        rtl = pageRtl(this)
        val shown = GeckoWrap.collapse(text, preLine = false)
        lines = if (shown.isEmpty()) emptyList() else GeckoWrap.breakLines(shown, GeckoTextCut.advances(shown, paint, au), GeckoTextCut.toAppUnits(box, au), preLine = false, nowrap = false).map { l ->
            val part = shown.substring(l.start, l.end)
            val w = wide(part)
            // As the page's paragraph: "% 65" in a right-to-left one.
            Line(StaticLayout.Builder.obtain(part, 0, part.length, paint, ceil(w).toInt() + 2).setTextDirection(direction()).setIncludePad(false).build(), w)
        }
    }

    private var baselines: IntArray? = null
    private var row: Triple<Int, Int, Int>? = null

    /** Puts its lines on the device px GeckoView draws them at. [top]: its own, in the row. */
    fun snap(rowAu: Int, boxAu: Int, top: Int) {
        row = Triple(rowAu, boxAu, top)
        val line = GeckoSnap.lineAu(paint, ctx.dp)
        val from = rowAu + (boxAu - line * lines.size) / 2
        baselines = IntArray(lines.size) { GeckoSnap.snap(from + it * line + GeckoSnap.baselineInLine(paint, line, ctx.dp), ctx.dp) - top }
        invalidate()
    }

    /** Line [i]'s layout and where it's drawn. */
    private fun place(i: Int): Pair<Float, Float> {
        val l = lines[i]
        val left = if (l.wide <= box) (if (rtl) (width - boxPx).toFloat() else boxPx - l.wide) else if (rtl) width - l.wide else 0f
        if (baselines?.size != lines.size) (row ?: Triple(0, GeckoSnap.au(height.toFloat(), ctx.dp), 0)).let { (at, box, top) -> snap(at, box, top) }
        return left - l.layout.getLineLeft(0) to (baselines!![i] - l.layout.getLineBaseline(0)).toFloat()
    }

    override fun onRtlPropertiesChanged(layoutDirection: Int) {
        super.onRtlPropertiesChanged(layoutDirection)
        lines = emptyList()
        requestLayout()
    }

    override fun onDraw(canvas: Canvas) {
        for (i in lines.indices) {
            val (x, y) = place(i)
            canvas.save()
            canvas.translate(x, y)
            lines[i].layout.draw(canvas)
            canvas.restore()
        }
    }

    /** One text, as a reader takes it, whatever lines it's on. */
    override fun drawnTexts(): List<EntityRowView.DrawnText> {
        if (lines.isEmpty()) return emptyList()
        val (x, y) = place(0)
        val one = lines[0].layout
        if (lines.size == 1) return listOf(EntityRowView.DrawnText(one.text, one, x.roundToInt(), y.roundToInt(), paint, one.width, one.height))
        val joined = lines.joinToString("\n") { it.layout.text }
        val wide = max(boxPx, ceil(lines.maxOf { it.wide }).toInt() + 1)
        val all = StaticLayout.Builder.obtain(joined, 0, joined.length, paint, wide).setTextDirection(direction()).setAlignment(Layout.Alignment.ALIGN_OPPOSITE).setIncludePad(false).build()
        val top = baselines!![0] - all.getLineBaseline(0)
        val shift = { i: Int -> (baselines!![i] - all.getLineBaseline(i) - top).toFloat() }
        return listOf(EntityRowView.DrawnText(joined, all, if (rtl) width - boxPx else boxPx - wide, top, paint, wide, height, shift))
    }
}

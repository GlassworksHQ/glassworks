/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.BoxShadow
import dev.glassworks.engine.vitro.ui.BoxShadows
import dev.glassworks.engine.vitro.ui.ExactTextClip
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GeckoTextCentre
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.platform.Platform
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/** A label of the card's own: [weight] at [font] CSS px (`calc(var(--mmp-unit) * 0.35)`), not at HA's text scale. */
internal fun mmpText(ctx: VitroCardContext, font: Float, weight: Int, view: TextView = TextView(ctx.context)): TextView = view.apply {
    setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, font)
    cssTypeface = VitroFonts.typeface(ctx.context, weight, font)
    includeFontPadding = false
    VitroAccess.notAControl(this)
}

/** groupItem.ts's text: the speaker's [name], then "(Master)" in a heavier weight on the group's [master]. */
internal fun mmpSpeakerName(ctx: VitroCardContext, name: String, master: Boolean, font: Float): CharSequence {
    if (!master) return name
    val out = SpannableStringBuilder(name).append(' ')
    val from = out.length
    out.append('(').append(mmpLabel("master")).append(')')
    val face: Typeface = VitroFonts.typeface(ctx.context, 500, font)
    out.setSpan(MdTypefaceSpan(face), from, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    return out
}

/** A button's words, drawn where the page centers them, to a fraction of a px ([centreOn]). */
internal class MmpWord(context: Context) : GeckoCutText(context), ExactTextClip {
    override var textShiftPx = 0f
        private set(v) { if (field != v) { field = v; invalidate() } }
    override val clipRightPx: Float? get() = null

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.translate(textShiftPx, 0f)
        super.onDraw(canvas)
        canvas.restore()
    }

    /** Once laid out: its lines' middle is [x], px from its left. The widest line says how far Android's own place is off. */
    fun centreOn(x: Float) {
        val l = layout ?: return
        val au = GeckoTextCut.appUnitsPerDevPx(resources.displayMetrics.density)
        val at = (0 until l.lineCount).maxByOrNull { l.getLineMax(it) } ?: return
        val line = l.text.subSequence(l.getLineStart(at), l.getLineVisibleEnd(at))
        val start = x - GeckoTextCut.advances(line, paint, au).sum().toFloat() / au / 2f
        textShiftPx = start - compoundPaddingLeft - GeckoTextCentre.androidCentredLeft(l, l.width, paint, at)
    }
}

/**
 * `mmp-button` (button.ts) with a shortcut's icon, picture and name, or a word: 4 px corners, its content between 8 px
 * margins, and, [raised], a fill and a shadow. [unit] is the card's `--mmp-unit`, [font] its text size, both CSS px.
 */
@SuppressLint("ViewConstructor")
internal class MmpButton(private val ctx: VitroCardContext, private val unit: Float, private val font: Float, private val raised: Boolean) : ViewGroup(ctx.context) {
    val label: TextView = mmpText(ctx, font, 500, MmpWord(ctx.context).apply { pageParagraph = true })
    private var icon: MdiIconView? = null
    private var image: Bitmap? = null
    private var hasImage = false
    private var cover: Bitmap? = null
    private var align = "center"
    private var wraps = false

    /** Words and nothing else, never cut with a "…": the group's buttons and Send ([MmpWord.centreOn]). */
    private var words = false

    /** From its edge to its content, CSS px: the slot's 8 px margin, and Send's own `padding: 0 .4em`. */
    private val side = 8f + if (raised) 0f else 0.4f * font
    private var fill = Color.TRANSPARENT
    // Android 8.1 and older keep these blurred shadows off on hardware canvases (#4418).
    private val shadow = if (raised) BoxShadows(ELEVATION, ctx.dp, if (Platform.hasHardwareShapeShadows) RADIUS * ctx.dp else Float.POSITIVE_INFINITY) else null
    private val settleShadow = Runnable { invalidate() }
    private val settle: () -> Unit = {
        removeCallbacks(settleShadow)
        postDelayed(settleShadow, BoxShadows.SETTLED_MS)
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val box = RectF()
    private val picturePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val matrix = Matrix()
    private val radii = FloatArray(8) { RADIUS * ctx.dp }
    private val imageBox = RectF()
    private var coverUrl: String? = null

    /** Its exact width, CSS px, where the layout knows it better than whole px. */
    var cssWidth = 0f

    /** Where its exact middle is, device px from its top. */
    var centreY = Float.NaN
        set(v) { if (field != v) { field = v; forceLayout() } }

    /** Where its words' exact middle is ([contentMiddle]), device px from its left. */
    var centreX = Float.NaN
        set(v) { if (field != v) { field = v; forceLayout() } }

    /** What its content is centered on in [box], CSS px: the page keeps both margins, so in a narrower button it's a margin in from the start. */
    fun contentMiddle(box: MmpBox, rtl: Boolean): Float = max(box.w / 2f, side).let { if (rtl) box.right - it else box.x + it }

    /** What's in it (`.container`), cut at its edges (`overflow: hidden`); the shadow is outside them. */
    private val content = object : ViewGroup(ctx.context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
        // Its children's places are the button's to give ([place]).
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = Unit
    }

    init {
        setWillNotDraw(false)
        isClickable = true
        addView(content)
        content.addView(label)
        applyHaRipple(this, RADIUS * ctx.dp, ctx.theme.dark)
    }

    /** A word alone: it wraps in a narrow button ([wraps]) where it has no `ellipsis`. */
    fun show(text: String, wraps: Boolean) {
        this.wraps = wraps
        words = true
        label.text = text
        label.gravity = Gravity.CENTER
        if (!wraps) label.maxLines = 1 else lineBox(ctx, label, font / ctx.theme.fontScale, 1.6f, cumulative = true, gecko = true)
        VitroAccess.role(this, A11yRole.BUTTON, text)
    }

    /** One of [of]'s buttons (shortcuts.js:55-69). */
    fun show(item: MmpShortcut, of: MmpShortcuts) {
        align = of.align
        label.maxLines = 1
        label.ellipsize = TextUtils.TruncateAt.END
        label.text = item.name.orEmpty()
        label.visibility = if (item.name == null) GONE else VISIBLE
        if (align == "center" && item.icon == null && item.image == null) {
            label.gravity = Gravity.CENTER
            (label as GeckoCutText).centreExactly = true
        }
        item.icon?.let { name -> icon = MdiIconView(ctx.context).also { it.setIcon(name); it.glyphPx = unit * 0.6f * ctx.dp; content.addView(it, 0) } }
        item.image?.let { url -> hasImage = true; ctx.loadImage(url, this, fullColor = true) { image = it; requestLayout(); invalidate() } }
        coverUrl = item.cover
        VitroAccess.role(this, A11yRole.BUTTON, item.name ?: item.icon?.let(VitroAccess::iconWords) ?: item.id.toString())
    }

    /** [active]: `?color`, the shortcut the player is on now. */
    fun colors(c: MmpColors, active: Boolean) {
        label.setTextColor(c.text)
        icon?.let { it.setIcon(it.icon, c.text) }
        val now = if (!raised) Color.TRANSPARENT else if (active) c.active else c.button
        if (now != fill) { fill = now; invalidate() }
    }

    /** `.mmp-shortcuts__button > div`: the tallest of its parts and `padding: .2em 0`, CSS px. */
    fun contentHeight(): Float = max(if (label.visibility != GONE || icon != null) unit * 0.6f else 0f, if (hasImage) IMAGE_H else 0f) + 0.4f * font

    fun textWidth(): Float = label.paint.measureText(label.text.toString()) / ctx.dp

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val glyph = MeasureSpec.makeMeasureSpec(px(unit * 0.6f), MeasureSpec.EXACTLY)
        icon?.measure(glyph, glyph)
        // The label's exact room: a name is cut where the page cuts it, not at a whole px.
        val beside = (if (icon != null) unit * 0.6f + GAP else 0f) + (image?.let { IMAGE_H * it.width / it.height + GAP } ?: 0f)
        val room = (((if (cssWidth > 0f) cssWidth else w / ctx.dp) - 16f - beside) * ctx.dp).coerceAtLeast(0f)
        if (!wraps && raised) (label as GeckoCutText).exactBox = room
        val wide = label.paint.measureText(label.text.toString())
        val inner = w - 2 * px(side)
        // A label alone fills the button and is centered in it to a fraction of a px, as the page centers it.
        val filled = icon == null && !hasImage && align == "center" && ceil(wide) <= inner
        if (filled) label.measure(MeasureSpec.makeMeasureSpec(inner, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        else {
            // A word wider than a narrow button runs on past it, cut at its edges; Send never breaks.
            val word = if (wraps) label.text.split(' ').maxOf { label.paint.measureText(it) } else if (raised) 0f else wide
            label.measure(MeasureSpec.makeMeasureSpec(ceil(max(room, word)).toInt(), MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED)
        }
        val h = MeasureSpec.getSize(heightMeasureSpec)
        content.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        setMeasuredDimension(w, h)
    }

    private fun imageWidth(): Int = image?.let { px(IMAGE_H * it.width / it.height) } ?: 0

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        content.layout(0, 0, r - l, b - t)
        place(r - l, b - t)
    }

    private fun place(w: Int, h: Int) {
        val rtl = pageRtl(this)
        val middle = if (centreY.isNaN()) h / 2f else centreY
        // Its parts in the page's order, each from its width; the second has `margin-left: 4px`, on its left on every page.
        val iw = imageWidth()
        val widths = listOfNotNull(icon?.measuredWidth, iw.takeIf { hasImage }, label.measuredWidth.takeIf { label.visibility != GONE })
        val total = widths.sum() + if (widths.size > 1) px(GAP) else 0
        val atLeft = if (align == "left") !rtl else if (align == "right") rtl else null
        // Content wider than its box is centered on it: 8 px margins in from the page's start, however little is between them.
        val inner = (w - 2 * px(side)).coerceAtLeast(0)
        var x = when (atLeft) { true -> px(8f); false -> w - px(8f) - total; null -> (if (rtl) w - px(side) - inner else px(side)) + ((inner - total) / 2f).roundToInt() }
        if (rtl) x += total
        var n = 0
        fun place(width: Int): Int {
            val second = n++ == 1
            if (!rtl) { if (second) x += px(GAP); return x.also { x += width } }
            x -= width
            return x.also { if (second) x -= px(GAP) }
        }
        icon?.let { i -> i.layoutGlyph(place(i.measuredWidth) + i.measuredWidth / 2f, middle) }
        if (hasImage) { val at = place(iw); val y = (middle - IMAGE_H / 2f * ctx.dp).roundToInt(); imageBox.set(at.toFloat(), y.toFloat(), (at + iw).toFloat(), (y + px(IMAGE_H)).toFloat()) }
        if (label.visibility == GONE) return
        val y = (middle - labelHeight() / 2f).roundToInt()
        val centre = if (centreX.isNaN()) w / 2f else centreX
        val at = if (words) (centre - label.measuredWidth / 2f).roundToInt() else place(label.measuredWidth)
        label.layout(at, y, at + label.measuredWidth, y + label.measuredHeight)
        if (words) (label as MmpWord).centreOn(centre - at)
    }

    /** Its lines' exact height where they're line boxes, else the text's own. */
    private fun labelHeight(): Float = if (wraps) label.lineCount * 1.6f * font * ctx.dp else label.measuredHeight.toFloat()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        box.set(0f, 0f, w.toFloat(), h.toFloat())
        val url = coverUrl ?: return
        if (w <= 0 || h <= 0) return
        coverUrl = null
        // Sharp at the button's size, as the card's `background` is.
        loadCover(ctx, this, url) { cover = it; invalidate() }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(settleShadow)
        super.onDetachedFromWindow()
    }

    override fun draw(canvas: Canvas) {
        // `box-shadow` is outside the box, over the card.
        shadow?.draw(canvas, box, radii, settle = settle)
        super.draw(canvas)
    }

    override fun onDraw(canvas: Canvas) {
        val r = RADIUS * ctx.dp
        if (Color.alpha(fill) > 0) { paint.color = fill; canvas.drawRoundRect(box, r, r, paint) }
        paint.color = Color.BLACK
        cover?.takeIf { !it.isRecycled }?.let { b ->
            // `background-size: cover; background-position: center`.
            val s = max(box.width() / b.width, box.height() / b.height)
            matrix.setScale(s, s)
            matrix.postTranslate((box.width() - b.width * s) / 2f, (box.height() - b.height * s) / 2f)
            canvas.drawPicture(b, matrix, box, r, picturePaint)
        }
        image?.takeIf { !it.isRecycled }?.let {
            canvas.save()
            canvas.clipRect(box)
            canvas.drawBitmap(it, null, imageBox, paint)
            canvas.restore()
        }
    }

    private fun px(css: Float) = (css * ctx.dp).roundToInt()

    private companion object {
        const val RADIUS = 4f
        const val GAP = 4f
        const val IMAGE_H = 24f
        /** button.ts's `box-shadow` (Material's elevation 2). */
        val ELEVATION = listOf(
            BoxShadow(0f, 3f, 1f, -2f, Color.argb(51, 0, 0, 0)), BoxShadow(0f, 2f, 2f, 0f, Color.argb(36, 0, 0, 0)), BoxShadow(0f, 1f, 5f, 0f, Color.argb(31, 0, 0, 0)),
        )
    }
}

/**
 * dropdown.js's button, for the sources and the shortcuts' list: the name cut from the slot's 8 px margin on, and the
 * chevron, 0.6 [unit], against the other one. Without a name, the chevron alone in the middle.
 */
@SuppressLint("ViewConstructor")
internal class MmpDropdownButton(private val ctx: VitroCardContext, private val unit: Float, font: Float) : ViewGroup(ctx.context) {
    // `mmp-button { font-weight: 500 }` (button.ts).
    val label: TextView = mmpText(ctx, font, 500, GeckoCutText(ctx.context).apply { pageParagraph = true }).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL or if (pageRtl(this@MmpDropdownButton)) Gravity.RIGHT else Gravity.START
    }
    private val chevron = MdiIconView(ctx.context).apply { glyphPx = unit * 0.6f * ctx.dp }

    /** Where its exact middle is, device px from its top; NaN: in the middle of its whole px. */
    var centreY = Float.NaN
        set(v) { if (field != v) { field = v; forceLayout() } }

    init {
        isClickable = true
        addView(label)
        addView(chevron)
    }

    /** [name] null: the chevron alone. */
    fun show(name: String?, color: Int) {
        label.visibility = if (name == null) GONE else VISIBLE
        if (name != null) label.setTextIfChanged(name)
        label.setTextColor(color)
        chevron.setIcon("mdi:chevron-down", color)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val icon = px(unit * 0.6f)
        chevron.measure(MeasureSpec.makeMeasureSpec(icon, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(icon, MeasureSpec.EXACTLY))
        label.measure(MeasureSpec.makeMeasureSpec((w - icon - px(16f)).coerceAtLeast(0), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.AT_MOST))
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val h = b - t
        val icon = chevron.measuredWidth
        val rtl = pageRtl(this)
        val ix = if (label.visibility == GONE) (w - icon) / 2 else if (rtl) px(8f) else w - px(8f) - icon
        val middle = if (centreY.isNaN()) h / 2f else centreY
        chevron.layoutGlyph(ix + icon / 2f, middle)
        val lx = if (rtl) w - px(8f) - label.measuredWidth else px(8f)
        val ly = (middle - label.measuredHeight / 2f).roundToInt()
        label.layout(lx, ly, lx + label.measuredWidth, ly + label.measuredHeight)
    }

    private fun px(css: Float) = (css * ctx.dp).roundToInt()
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.BigPictures
import dev.glassworks.engine.vitro.ui.CardSpill
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ErrorCardRow
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GeckoWrap
import dev.glassworks.engine.vitro.ui.HaErrorSeverity
import dev.glassworks.engine.vitro.ui.errorCardContent
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.PhotoView
import dev.glassworks.engine.vitro.ui.PictureBox
import dev.glassworks.engine.vitro.ui.SizedPicture
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.displayHeightPx
import dev.glassworks.engine.vitro.ui.displayWidthPx
import dev.glassworks.engine.vitro.ui.endOnDrop
import dev.glassworks.engine.vitro.ui.mirrorChildren
import dev.glassworks.engine.vitro.ui.pageStates
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * HA's `plant-status` card (`hui-plant-status-card`): the plant's name over its readings (moisture, temperature,
 * brightness, conductivity, battery: the ones its attributes have), each an icon over the value and its unit. The
 * value is the sensor's state when the plant names one, else the attribute; a reading in the plant's `problem` is in
 * `--error-color`, bold. With a picture the name sits on it, in white over a dark band. Each reading opens its
 * sensor's more-info.
 */
class PlantStatusCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx), ExactHeight {
    private val entityId = config.entity.orEmpty()
    private val root = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
    private var builtFor: String? = null
    private val values = ArrayList<Triple<String, MdiIconView, TextView>>()

    /** The sensors followed now, with their handles: dropped on detach, made again for the current ones on attach. */
    private val sensorHandles = HashMap<String, () -> Unit>()
    private var pictureSized: SizedPicture? = null

    /** Currently shown banner bitmap (tests). */
    internal var shownPictureForTests: android.graphics.Bitmap? = null
        private set

    /**
     * HA's hui-warning, drawn in place of the whole card while its plant is missing. Declared before [init]: the first
     * [render] runs inside it, and a later initializer would forget the warning it added.
     */
    private var missingWarning: ErrorCardRow? = null

    /** The name's lines and the readings' before rounding (#3469, #3470), and a picture's 30 % of the cell's exact width. */
    override val exactHeightPx: Float
        get() = missingWarning?.exactHeightPx ?: ExactOrigin.exactWidthOf(this)?.let(::exactPx) ?: Float.NaN

    private fun exactPx(width: Float): Float = paddingTop + paddingBottom +
        root.exactColumnPx { c -> (c as? PlantReadingsRow)?.exactHeightPx ?: bannerPx?.invoke(width - paddingLeft - paddingRight) }

    /** The banner's height before rounding in a card that wide inside, device px. */
    private var bannerPx: ((Float) -> Float)? = null

    init {
        addView(root, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // The sensors are followed from the build: a view dropped without ever being attached ends them then.
        endOnDrop(::dropSensors)
        ctx.onColors(this) { ctx.store[entityId]?.let(::fillValues) }
        observe(entityId, ::render)
    }

    /** A rebuild key: what decides the card's layout (readings, picture, name, problems), not the values. */
    private fun key(s: EntityState?): String = if (s == null) "missing" else listOf(
        ATTRIBUTES.filter { it in s.attributes }.joinToString(","), s.entityPicture.orEmpty(), config.name(s) ?: s.displayName,
        s.attributes["problem"]?.toString().orEmpty(), s.attributes["unit_of_measurement_dict"]?.toString().orEmpty(),
    ).joinToString("|")

    /**
     * Follows every sensor the plant names now (one it swaps in included), keeping the handles it has; a sensor it
     * no longer names is dropped. The entity subscription names only the plant (its config does), so each sensor joins
     * it too ([VitroCardContext.watchEntity]), as HA's card reads them from `hass.states`.
     */
    private fun followSensors(s: EntityState) {
        val ids = (s.attributes["sensors"] as? Map<*, *>)?.values?.mapNotNull { it as? String }?.toSet().orEmpty()
        (sensorHandles.keys - ids).forEach { sensorHandles.remove(it)?.invoke() }
        for (id in ids) {
            if (id in sensorHandles) continue
            sensorHandles[id] = pageStates(ctx).follow(id) { ctx.store[entityId]?.let(::fillValues) }
            ctx.watchEntity(id)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (failure != null) return
        // Back from a move: follow the plant's sensors again, and show what they read meanwhile.
        ctx.store[entityId]?.let { followSensors(it); fillValues(it) }
    }

    override fun onDetachedFromWindow() {
        dropSensors()
        super.onDetachedFromWindow()
    }

    /** HA's error card is in: the sensors are followed no more. */
    override fun onCardFailed() {
        pictureSized?.clear()
        pictureSized = null
        dropSensors()
    }

    private fun dropSensors() {
        sensorHandles.values.forEach { it() }
        sensorHandles.clear()
    }

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Over the card's padding (its border, a card_mod padding set since): the warning is in place of all of it.
        (missingWarning?.layoutParams as? MarginLayoutParams)?.let { lp ->
            if (lp.leftMargin != -paddingLeft || lp.topMargin != -paddingTop || lp.rightMargin != -paddingRight || lp.bottomMargin != -paddingBottom) {
                lp.setMargins(-paddingLeft, -paddingTop, -paddingRight, -paddingBottom)
            }
        }
        super.measureCard(widthMeasureSpec, heightMeasureSpec)
        // Its lines rounded once for the card, not once for the name and once for the readings (#3470).
        if (missingWarning == null && builtFor != null && MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            setMeasuredDimension(measuredWidth, Math.round(exactPx(measuredWidth.toFloat())))
        }
    }

    private fun render(s: EntityState?) {
        val k = key(s)
        if (k == builtFor) { if (s != null) { followSensors(s); fillValues(s) }; return }
        builtFor = k
        pictureSized?.clear()
        pictureSized = null
        shownPictureForTests = null
        root.removeAllViews()
        values.clear()
        missingWarning?.let { removeView(it) }
        missingWarning = null
        clipToPadding = s != null
        if (s == null) {
            // HA's hui-warning in place of the card: "Entity not found" for an administrator, the icon for anyone else.
            // It covers the card's border too (its margins undo the card's padding): hui-error-card has none.
            val warning = errorCardContent(ctx, HaErrorSeverity.WARNING, HaText.ui("ui.card.common.entity_not_found"),
                over = ctx.theme.cardBackgroundColor)
            addView(warning, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                setMargins(-paddingLeft, -paddingTop, -paddingRight, -paddingBottom)
            })
            missingWarning = warning
            return
        }
        val hasPicture = s.entityPicture != null
        val banner = FrameLayout(ctx.context)
        // `.header` holds the name alone, and wraps (no `white-space` rule): each line a `--ha-line-height-normal`
        // (1.6) box at 24 px, or 16 px lines on a picture. An empty one (`name: ""`, `" "`) leaves no line box, only the
        // header's padding.
        val name = (config.name(s) ?: s.displayName).orNoLine()
        val headerSize = ctx.pageSize(if (hasPicture) PageSize.L else PageSize.XXL)
        // lineBox applies the font scale. The picture's 16 CSS px stay fixed even when the name wraps.
        val headerLine = if (hasPicture) 16f / ctx.theme.fontScale else 1.6f * headerSize
        // Its words stay whole: one wider than the card runs past it, as the card clips nothing (#4123).
        val header = cssBlockText(ctx, headerSize, if (hasPicture) Color.WHITE else ctx.cardInk,
            if (hasPicture) ctx.pageWeight(PageWeight.MEDIUM) else Inter.REGULAR).apply {
            if (!hasPicture) ctx.onColors(this) { setTextColor(ctx.cardInk) }
            text = name
            lineBox(ctx, this, headerLine, 1f, cumulative = true)
            gravity = Gravity.CENTER_VERTICAL
            if (hasPicture) {
                val p = ctx.px(16f)
                setPadding(p, p, p, p)
            } else {
                setPadding(ctx.px(16f), ctx.px(8f), ctx.px(16f), ctx.px(8f))
            }
        }
        if (hasPicture) {
            // The header's own box, as wide as the card however long its words are.
            val strip = FrameLayout(ctx.context).apply {
                setBackgroundColor(Color.argb((0.54f * 255).roundToInt(), 0, 0, 0))
                addView(header, LayoutParams(MATCH_PARENT, if (name.isEmpty()) ctx.px(32f) else WRAP_CONTENT))
            }
            // `.has-plant-image .banner { padding-top: 30% }`: a picture band 30% of the card's width tall, then the name.
            val band = object : FrameLayout(ctx.context) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val w = MeasureSpec.getSize(widthMeasureSpec)
                    strip.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                    val h = (w * 0.3f).roundToInt() + strip.measuredHeight
                    super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
                }
            }
            // A new picture view per build: the last one stays in the band that was just dropped.
            val picture = PhotoView(ctx.context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            band.addView(picture, LayoutParams(MATCH_PARENT, MATCH_PARENT))
            band.addView(strip, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
            banner.addView(band, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            // A CSS background in HA's card: fetched with no bearer, sized to the banner within BigPictures (#4153).
            val sized = SizedPicture(ctx, picture, public = true) {
                if (picture.width <= 0 || picture.height <= 0) null
                else PictureBox(picture.width, picture.height, fills = true, most = max(resources.displayWidthPx, resources.displayHeightPx), maxPixels = BigPictures.MAX_CARD_PIXELS)
            }
            pictureSized = sized
            sized.load(s.entityPicture!!) { bmp ->
                if (bmp != null && !bmp.isRecycled) {
                    shownPictureForTests = bmp
                    picture.setImageBitmap(bmp)
                }
            }
        } else {
            banner.setPadding(0, ctx.px(12f), 0, 0)
            banner.addView(header, LayoutParams(MATCH_PARENT, if (name.isEmpty()) ctx.px(16f) else WRAP_CONTENT))
        }
        bannerPx = { inside ->
            val text = if (name.isEmpty()) (header.paddingTop + header.paddingBottom).toFloat() else header.exactTextPx(headerLine * ctx.dp * ctx.theme.fontScale)
            banner.paddingTop + text + if (hasPicture) 0.3f * inside else 0f
        }
        root.addView(banner, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val content = PlantReadingsRow(ctx.context, 1.6f * ctx.pageSize(PageSize.M) * ctx.dp * ctx.theme.fontScale, ctx.px(8f)).apply {
            setPadding(ctx.px(32f), ctx.px(16f), ctx.px(32f), ctx.px(if (hasPicture) 16f else 24f))
        }
        val shown = ATTRIBUTES.filter { it in s.attributes }
        val problems = s.attributes["problem"]?.toString().orEmpty()
        shown.forEach { item ->
            val cell = LinearLayout(ctx.context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                isClickable = true
                applyHaRipple(this, 999f, ctx.theme.dark)
                VitroAccess.role(this, A11yRole.BUTTON)
                setGuardedClickListener {
                    val sensor = sensorOf(ctx.store[entityId], item)
                    if (sensor != null) ctx.openMoreInfo(sensor)
                }
            }
            val icon = MdiIconView(ctx.context)
            cell.addView(icon, LinearLayout.LayoutParams(ctx.px(24f), ctx.px(24f)).apply { bottomMargin = ctx.px(8f) })
            val problem = problems.contains(item)
            // `.attributes div { text-align: center }`: the value and the unit wrap where CSS breaks a line, each line
            // centered in the reading's column.
            val value = smallText(ctx, ctx.pageSize(PageSize.M), if (problem) errorColor() else ctx.cardInk, if (problem) ctx.pageWeight(PageWeight.BOLD) else Inter.REGULAR).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                wraps()
            }
            ctx.onColors(value) { value.setTextColor(if (problem) errorColor() else ctx.cardInk) }
            cell.addView(value, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            val uom = smallText(ctx, ctx.pageSize(PageSize.M), ctx.secondaryInk).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                wraps()
                (this as? GeckoCutText)?.pageParagraph = true
                text = ((s.attributes["unit_of_measurement_dict"] as? Map<*, *>)?.get(item) as? String).orEmpty()
                // An empty `.uom` is a block with no line.
                if (text.isEmpty()) visibility = View.GONE
                lineBox(ctx, this, ctx.pageSize(PageSize.M), 1.6f, cumulative = true)
            }
            ctx.onColors(uom) { uom.setTextColor(ctx.secondaryInk) }
            cell.addView(uom, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            values += Triple(item, icon, value)
            content.addView(cell, ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            content.texts += listOf(value, uom)
        }
        root.addView(content, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        fillValues(s)
        // The sensors' states feed the values.
        followSensors(s)
    }

    private fun errorColor(): Int = ctx.componentInk("error-color") ?: ctx.theme.color("error-color")

    private fun sensorOf(s: EntityState?, item: String): String? = (s?.attributes?.get("sensors") as? Map<*, *>)?.get(item) as? String

    private fun fillValues(s: EntityState) {
        for ((item, icon, value) in values) {
            if (item == "battery") {
                val level = s.attributes["battery"]
                val color = level?.toString()?.toDoubleOrNull()?.let { v ->
                    HaStateColor.property(ctx, when { v >= 70 -> "state-sensor-battery-high-color"; v >= 30 -> "state-sensor-battery-medium-color"; else -> "state-sensor-battery-low-color" })
                }
                icon.setIcon(batteryLevelIcon(level), color ?: ctx.iconInk)
            } else {
                icon.setIcon(ICONS.getValue(item), ctx.iconInk)
            }
            val sensor = sensorOf(s, item)?.let { ctx.store[it] }
            val text = if (sensor != null) EntityCardView.valueAndUnit(JSONObject(), sensor).first
                else s.attributes[item]?.let { HaDisplayValue.plain(it) }.orEmpty()
            value.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
            if (value.text.toString() != text) {
                value.text = text
                lineBox(ctx, value, ctx.pageSize(PageSize.M), 1.6f, cumulative = true)
            }
        }
    }

    companion object {
        private val ATTRIBUTES = listOf("moisture", "temperature", "brightness", "conductivity", "battery")
        private val ICONS = mapOf(
            "moisture" to "mdi:water-percent", "temperature" to "mdi:thermometer",
            "brightness" to "mdi:white-balance-sunny", "conductivity" to "mdi:sprout",
        )
    }
}

/** A text that wraps as CSS's `white-space: normal` does: every line, greedy breaks, no hyphens. */
private fun TextView.wraps() {
    maxLines = Int.MAX_VALUE
    ellipsize = null
    cssWrap()
}

/**
 * hui-plant-status-card's `.content`: a flex row with `justify-content: space-between`. Each reading is a flex item
 * with CSS's defaults (`flex: 0 1 auto`, `min-width: auto`): it starts at its max-content width and shrinks, in
 * proportion to that width, no further than its min-content width, the widest piece of it a line can't break (the
 * icon, the value, a word of the unit). Space left over goes between the readings. When even the min-content widths
 * don't fit (four readings in a 150 px card), the readings sit side by side from the start and the last runs into
 * the row's padding: ha-card doesn't clip, so GeckoView draws it there, and the unit that no longer fits its column
 * wraps ("µS/" over "cm").
 */
internal class PlantReadingsRow(context: android.content.Context, private val linePx: Float, private val iconGap: Int) : ViewGroup(context) {
    /** Each reading's wrapping texts, in order, two per reading: they set its min-content width. */
    val texts = ArrayList<TextView>()
    private var widths = FloatArray(0)

    /** Readings too wide for the card run past it: neither `.content` nor the card clips them (#4123). */
    private val spill = CardSpill(this)
    private var overflows = false

    init {
        clipToPadding = false
    }

    private fun updateSpill() = if (overflows) spill.spill() else spill.unspill()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val avail = (width - paddingLeft - paddingRight).toFloat()
        val n = childCount
        val basis = FloatArray(n)
        val min = FloatArray(n)
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        for (i in 0 until n) {
            // Measured from the texts: a vertical LinearLayout with no width to fill leaves its MATCH_PARENT texts
            // out of its own width.
            val icon = (getChildAt(i) as? ViewGroup)?.getChildAt(0)?.layoutParams?.width?.toFloat() ?: 0f
            val a = texts.getOrNull(2 * i)
            val b = texts.getOrNull(2 * i + 1)
            basis[i] = maxOf(icon, maxContent(a), maxContent(b))
            min[i] = maxOf(icon, minContent(a), minContent(b)).coerceAtMost(basis[i])
        }
        widths = flexShrink(basis, min, avail)
        var height = 0
        for (i in 0 until n) {
            val child = getChildAt(i)
            placeIcon(i)
            child.measure(MeasureSpec.makeMeasureSpec(Math.round(widths[i]), MeasureSpec.EXACTLY), unspecified)
            // The reading's own lines rounded once, not each: 48.25 + 33.6 + 33.6 is 115 px, where its views add up to 116.
            height = max(height, Math.round(readingPx(i)))
        }
        overflows = paddingLeft + widths.sum() > width
        updateSpill()
        setMeasuredDimension(width, resolveSize(height + paddingTop + paddingBottom, heightMeasureSpec))
    }

    /** Reading [i]'s icon on its line, which a text larger than the icon makes taller: the texts start under the line and its 8 px. */
    private fun placeIcon(i: Int) {
        val icon = (getChildAt(i) as ViewGroup).getChildAt(0)
        val unit = texts[2 * i + 1]
        val lp = icon.layoutParams as MarginLayoutParams
        lp.topMargin = 0
        lp.bottomMargin = iconGap
        if (linePx <= lp.height) return // 14 px text's line fits in the icon's
        val fm = unit.paint.fontMetrics
        val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, unit.textSize, linePx)
        lp.topMargin = Math.round(max(0f, above - (lp.height + xHeightPx(unit)) / 2f))
        lp.bottomMargin = Math.round(iconLinePx(unit, linePx, lp.height.toFloat()) + iconGap) - lp.topMargin - lp.height
    }

    /** Reading [i] before rounding: its icon in a line of the card's text and 8 px, then its value's lines and its unit's. */
    private fun readingPx(i: Int): Float {
        val icon = (getChildAt(i) as ViewGroup).getChildAt(0)
        val lp = icon.layoutParams as MarginLayoutParams
        val (value, unit) = texts[2 * i] to texts[2 * i + 1]
        return iconLinePx(unit, linePx, lp.height.toFloat()) + iconGap + value.exactTextPx(linePx) + unit.exactTextPx(linePx)
    }

    /** The row before rounding, as the last measure broke its lines. */
    val exactHeightPx: Float get() = paddingTop + paddingBottom + (0 until childCount).maxOfOrNull(::readingPx).let { it ?: 0f }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val n = childCount
        val free = (r - l - paddingLeft - paddingRight) - widths.sum()
        val gap = if (n > 1 && free > 0f) free / (n - 1) else 0f
        var x = paddingLeft.toFloat()
        for (i in 0 until n) {
            val child = getChildAt(i)
            val left = Math.round(x)
            child.layout(left, paddingTop, left + child.measuredWidth, paddingTop + child.measuredHeight)
            x += widths[i] + gap
        }
        mirrorChildren(this)
    }

    companion object {
        /** A text's max-content width: all of it on one line, as many whole px as it covers. */
        fun maxContent(tv: TextView?): Float {
            val text = tv?.text ?: return 0f
            return if (text.isEmpty()) 0f else kotlin.math.ceil(android.text.Layout.getDesiredWidth(text, tv.paint))
        }

        /** A text's min-content width: its widest run between two line-break opportunities, trailing spaces left out. */
        fun minContent(tv: TextView?): Float {
            val text = tv?.text?.toString().orEmpty()
            if (text.isEmpty()) return 0f
            var widest = 0f
            val ends = GeckoWrap.lineBreaks(text)
            var start = 0
            for (end in ends) {
                widest = max(widest, tv!!.paint.measureText(text.substring(start, end).trimEnd()))
                start = end
            }
            return kotlin.math.ceil(widest)
        }

        /**
         * CSS's flexible lengths (css-flexbox §9.7) for items that only shrink (`flex-grow: 0; flex-shrink: 1`): when
         * the [basis] widths overflow [avail], each unfrozen item gives up the overflow in proportion to its basis; an
         * item that would go under its [min] is frozen there, and the rest share what's left, until none would.
         */
        fun flexShrink(basis: FloatArray, min: FloatArray, avail: Float): FloatArray {
            val out = basis.copyOf()
            if (basis.sum() <= avail) return out
            val frozen = BooleanArray(basis.size)
            while (true) {
                val used = basis.indices.sumOf { (if (frozen[it]) out[it] else basis[it]).toDouble() }.toFloat()
                val overflow = used - avail
                val scaled = basis.indices.filter { !frozen[it] }.sumOf { basis[it].toDouble() }.toFloat()
                if (overflow <= 0f || scaled <= 0f) break
                var violated = false
                for (i in basis.indices) {
                    if (frozen[i]) continue
                    val target = basis[i] - overflow * basis[i] / scaled
                    if (target < min[i]) { out[i] = min[i]; frozen[i] = true; violated = true } else out[i] = target
                }
                if (!violated) break
            }
            return out
        }
    }
}

/** An attribute as JavaScript writes it into a template (`${value}`): a whole number without `.0`. */
internal object HaDisplayValue {
    fun plain(v: Any): String = when (v) {
        is Double -> if (v % 1.0 == 0.0 && kotlin.math.abs(v) < 1e15) v.toLong().toString() else v.toString()
        is Float -> plain(v.toDouble())
        else -> v.toString()
    }
}

internal object PlantStatusCardSpec : CardSpec(
    type = "plant-status",
    configError = { if (entity?.substringBefore('.') == "plant") null else "Specify an entity from within the plant domain" },
    build = { PlantStatusCardView(ctx, card) },
    masonry = MasonrySize.Static { 3 },
    fullHeight = true,
)

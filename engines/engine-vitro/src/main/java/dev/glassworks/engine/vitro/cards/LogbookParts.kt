/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableString
import android.text.Spanned
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MeasuresFromOriginY
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.ui.Inter
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.mirrorChildren

/**
 * The users `ha-logbook` names a row's cause from (`_updateUsers`, ha-logbook.ts 530-560, frontend 20261125.1): every
 * person's user, named as the person, then for an administrator `config/auth/list` for the rest and the system users.
 * The logbook card and the More Info dialog's Activity section both read them; [onChange] runs on the main thread when
 * who's who changed.
 *
 * `_getLogBookData` names an entry's user from every person in `hass.states`, which HA's frontend always holds; the
 * dashboard's store has only the entities it follows (a non-admin has no `config/auth/list` to fall back on). So every
 * person HA's entity registry lists is followed while the logbook shows, as an island's runtime read is
 * ([VitroCardContext.watchEntity]).
 */
internal class LogbookUsersFeed(private val ctx: VitroCardContext, private val onChange: () -> Unit) {
    var users: HaLogbook.Users = HaLogbook.Users.NONE
        private set
    private var authList: JSONArray? = null
    private var generation = 0
    private val watchedPersons = HashSet<String>()
    private val personWatches = ArrayList<() -> Unit>()

    fun start(onDisplay: (() -> Unit)? = null) {
        val gen = ++generation
        refresh()
        watchPersons(gen)
        // HA's registry can land after the logbook opened: the persons it lists are followed then.
        personWatches += ctx.store.subscribe(EntityStore.DISPLAY_KEY) {
            ctx.main.post {
                if (gen != generation) return@post
                watchPersons(gen)
                // A newly listed person may already be in the store. Subscribing only reports future changes.
                if (refresh()) onChange() else onDisplay?.invoke()
            }
        }
        if (ctx.haUser().optBoolean("is_admin", false)) {
            ctx.callWs(JSONObject().put("type", "config/auth/list")) { ok, result, _ ->
                ctx.main.post {
                    if (gen != generation) return@post
                    if (ok) authList = result as? JSONArray
                    refresh()
                    onChange()
                }
            }
        }
    }

    fun stop() {
        generation++
        personWatches.forEach { it() }
        personWatches.clear()
        watchedPersons.clear()
    }

    /** Names the users again from the persons in the store; true when that changed who's who. */
    fun refresh(): Boolean {
        val next = HaLogbook.Users.of(ctx.store.all().values, authList)
        val changed = next.names != users.names || next.persons != users.persons || next.system != users.system
        // An in-flight cause filter keeps this snapshot until onChange requests a replacement.
        if (changed) users = next
        return changed
    }

    private fun watchPersons(gen: Int) {
        for (id in HaDisplay.registry.keys) {
            if (!id.startsWith("person.") || !watchedPersons.add(id)) continue
            personWatches += ctx.store.subscribe(id) { _ ->
                ctx.main.post { if (gen == generation && refresh()) onChange() }
            }
            // Asked for even with a state: a dialog may have brought it, and takes it along when it closes.
            ctx.watchEntity(id)
        }
    }
}

/**
 * `renderLogbookCauseIcon` at 20 px (`--cause-icon-size`, logbook-entry-templates.ts 33-48): the cause's icon in the
 * secondary text color, or a user's `ha-user-badge`: the person's picture, else their initials on
 * `--light-primary-color`. [fallbackIcon] stands in for an icon [HaLogbook.causeIcon] can't name (an integration's
 * brand image), for a view that draws the row anyway.
 */
internal fun logbookCauseBadge(ctx: VitroCardContext, c: HaLogbook.Cause, users: HaLogbook.Users, fallbackIcon: String? = null): View {
    val theme = ctx.theme
    val icon = HaLogbook.causeIcon(c).let { if (it == HaLogbook.UNSUPPORTED && fallbackIcon != null) fallbackIcon else it }
    if (icon != null) {
        return MdiIconView(ctx.context).apply {
            setIcon(icon, theme.secondaryTextColor)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }
    val picture = c.userId?.let { HaLogbook.userPicture(it, users) { id -> ctx.store[id] } }
    return logbookUserBadge(ctx, c.name, picture, 9f)
}

/** ha-user-badge: the cause chip and Activity's filter use different inherited font sizes. */
internal fun logbookUserBadge(ctx: VitroCardContext, name: String, picture: String?, fontSize: Float): View {
    val theme = ctx.theme
    val radius = USER_BADGE_RADIUS * ctx.dp
    if (picture != null) {
        val image = ImageView(ctx.context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            background = GradientDrawable().apply { cornerRadius = radius; setColor(Color.TRANSPARENT) }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        ctx.loadImage(picture, image) { bmp -> if (bmp != null) image.setImageBitmap(bmp) }
        return image
    }
    val initials = HaLogbook.initials(name)
    return TextView(ctx.context).apply {
        text = initials
        gravity = Gravity.CENTER
        includeFontPadding = false
        maxLines = 1
        // .initials (9 px at the cause's size; `.long`, three letters, `--ha-font-size-s`).
        val size = if (initials.length > 2) 12f else fontSize
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, size * theme.fontScale)
        cssTypeface = dev.glassworks.engine.vitro.ui.VitroFonts.typeface(ctx.context, Inter.REGULAR, size)
        setTextColor(theme.color("text-light-primary-color"))
        background = GradientDrawable().apply {
            cornerRadius = radius
            setColor(theme.color("light-primary-color"))
        }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
}

/** `--ha-picture-border-radius` (`--ha-border-radius-lg`). */
private const val USER_BADGE_RADIUS = 12f

/** GeckoView's app units to a CSS px, at any density. */
private const val AU_PER_CSS = 60

/**
 * An inline `ha-logbook-entry`'s body (`layout-inline`, ha-logbook-entry.ts 382-760): `.content` (`flex: 1;
 * min-width: 0`) holding `.primary`, then the chevron 8 px after it. `.primary` is a centered flex row: the value
 * (`flex: 1; min-width: 0; overflow-wrap: anywhere`), 8 px, and `.trailing` (`flex-shrink: 0`: the cause badge, 8 px,
 * the time chip). So the value takes what the trailing block leaves, down to nothing: on a narrow card it wraps a
 * letter a line, and the trailing block runs on past the content, over the chevron and on to the card's edge, which
 * clips it. The row is as tall as the value's lines, at least 40 px ([MIN_HEIGHT], `grid-auto-rows: minmax(40px,
 * auto)`).
 *
 * Children, in order: the value, the cause badge (optional), the time chip and the chevron; the view leaves them
 * unclipped, so a parent that doesn't clip lets the trailing block run on as HA's does.
 */
internal class LogbookInlineLine(
    context: Context,
    private val dp: Float,
    private val value: LogbookValueText,
    private val badge: View?,
    private val time: TextView,
    private val chevron: View,
    /** One of the value's lines, unrounded (22.4 CSS px, `--ha-line-height-normal`), in px. */
    private val valueLinePx: Float = 22.4f * dp,
    /** `.body`'s `border-bottom` the row's track holds under its content, in px: 0 on a day's last row. */
    private val borderPx: Int = 0,
) : ViewGroup(context), FractionalHeight {
    init {
        addView(value)
        badge?.let { addView(it) }
        addView(time)
        addView(chevron)
        clipChildren = false
        clipToPadding = false
    }

    private fun px(css: Float) = (css * dp).roundToInt()

    /** The value's flex width (what the trailing block leaves it, down to nothing), as the last measure found. */
    private var valueFlex = 0

    /** The time chip's Gecko line ([timeLine] tall, its baseline [timeAbove] down) for [timeSize] and [timeFace], as [placeAt] last found it. */
    private val timeMetrics = Paint.FontMetrics()
    private var timeSize = -1f
    private var timeFace: Typeface? = null
    private var timeLine = 0f
    private var timeAbove = 0f

    /** `.content`'s width: the body less the chevron and its 8 px. */
    private fun contentWidth(w: Int) = w - px(8f) - px(24f)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        badge?.measure(MeasureSpec.makeMeasureSpec(px(20f), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(px(20f), MeasureSpec.EXACTLY))
        time.measure(unspecified, unspecified)
        chevron.measure(MeasureSpec.makeMeasureSpec(px(24f), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(px(24f), MeasureSpec.EXACTLY))
        val trailing = (if (badge != null) px(20f) + px(8f) else 0) + time.measuredWidth
        valueFlex = max(0, contentWidth(w) - px(8f) - trailing)
        // Its lines break at its flex width; a flex item shrunk to nothing still sets one letter a line, overflowing
        // its box ([LogbookValueText] keeps a box its lines fit in).
        value.measure(MeasureSpec.makeMeasureSpec(max(1, valueFlex), MeasureSpec.EXACTLY), unspecified)
        val h = max(max(px(MIN_HEIGHT), value.measuredHeight + borderPx), max(time.measuredHeight, badge?.measuredHeight ?: 0))
        val mode = MeasureSpec.getMode(heightMeasureSpec)
        setMeasuredDimension(w, if (mode == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else h)
    }

    /**
     * The row's track as Gecko lays it out, unrounded (`grid-auto-rows: minmax(40px, auto)`): the value's lines at their
     * 22.4 CSS px and `.body`'s border under them, at least 40 CSS px. [LogbookList] rounds the running total.
     */
    override fun fractionalHeight(): Float =
        max(max(px(MIN_HEIGHT).toFloat(), value.lineCount * valueLinePx + borderPx), max(time.measuredHeight, badge?.measuredHeight ?: 0).toFloat())

    /**
     * Where Gecko puts the cause badge and the time chip, which [onLayout]'s whole-px centering misses by a px. Each is a
     * flex item centered in `.body`'s content box ([fractionalHeight] less the border), at a fractional offset from the
     * row's exact top ([exactTop], in the list's px), and Gecko snaps it where it falls: a box to the nearest device
     * px, a text's baseline down to one (the two measured in the device run's w150 logbook, 2026-12-02). Centering
     * inside the row's rounded top and height instead put the badges of the first three rows a px high and the time of
     * the fourth a px low (w150), and the time of two rows a px low at 324. [top] is the row's top in the list, in px.
     */
    override fun placeAt(exactTop: Float, top: Int) {
        if (height == 0) return
        val content = fractionalHeight() - borderPx
        fun round(v: Float) = kotlin.math.floor(v + 0.5f + SNAP_EPSILON).toInt()
        badge?.let { b ->
            b.offsetTopAndBottom(round(exactTop + (content - b.measuredHeight) / 2f) - top - b.top)
        }
        val face = time.paint.typeface
        if (time.textSize != timeSize || face !== timeFace) {
            // Gecko's normal line for the chip's font: made once per text size, not for every row on every layout.
            time.paint.getFontMetrics(timeMetrics)
            val line = CssLineBoxSpan.normalLine(-timeMetrics.ascent, timeMetrics.descent, time.textSize)
            timeSize = time.textSize
            timeFace = face
            timeLine = line[0]
            timeAbove = line[1]
        }
        val baseline = kotlin.math.floor(exactTop + (content - timeLine) / 2f + timeAbove + SNAP_EPSILON).toInt()
        time.offsetTopAndBottom(baseline - time.baseline - top - time.top)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        // `.content` is centered in `.body`'s content box: above its border.
        val h = b - t - borderPx
        val w = r - l
        val rtl = pageRtl(this)
        fun place(v: View, x: Int) {
            val left = if (rtl) w - x - v.measuredWidth else x
            val top = (h - v.measuredHeight) / 2
            v.layout(left, top, left + v.measuredWidth, top + v.measuredHeight)
        }
        place(value, 0)
        var x = valueFlex + px(8f)
        badge?.let { place(it, x); x += it.measuredWidth + px(8f) }
        place(time, x)
        place(chevron, contentWidth(w) + px(8f))
    }

    companion object {
        const val MIN_HEIGHT = 40f

        /** Layout arithmetic in floats lands a hair under a whole px that Gecko's app units hit exactly. */
        private const val SNAP_EPSILON = 1e-3f
    }
}

/**
 * An inline logbook row's value (`.primary-text`): its lines broken at the width the flex row leaves it, which can be
 * nothing (a letter a line, `overflow-wrap: anywhere`), in a box as wide as its widest line. The browser lets such a
 * line overflow its box; a TextView clips its text to its own, so the box takes the line in.
 */
internal class LogbookValueText(context: Context) : TextView(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val l = layout ?: return
        val widest = (0 until l.lineCount).maxOfOrNull { kotlin.math.ceil(l.getLineWidth(it).toDouble()).toInt() } ?: 0
        val w = widest + totalPaddingLeft + totalPaddingRight
        if (w > measuredWidth) setMeasuredDimension(w, measuredHeight)
    }
}

/**
 * A day header (`.date`): its text on 22.4 CSS px lines ([lineBox] with `cumulative`) under its padding. Its height is
 * the padding and the lines unrounded, as [LogbookList] needs it: its own padding, not TextView's total padding, which
 * counts the room under the text once the header is given a height ([LogbookList] keeps the one it gave).
 */
internal class LogbookDate(context: Context, private val linePx: Float) : TextView(context), FractionalHeight {
    override fun fractionalHeight(): Float = compoundPaddingTop + compoundPaddingBottom + lineCount * linePx

    /**
     * A one-line header's baseline where GeckoView draws it: under its padding (`.date`'s 8 px margin and 8 px padding,
     * whole CSS px) from its exact top, its line's leading split in app units, on the nearest device px. Its whole-px
     * line put it a px low when the header starts 0.4 px over its px: the wide Activity panel's second day, whose item
     * lit-virtualizer stacks at 273.6 px (HA 489, Vitro 490 at 1.5 in the device run's GeckoView dump, #3039).
     */
    override fun placeAt(exactTop: Float, top: Int) {
        val dp = resources.displayMetrics.density
        val padAu = Math.round(paddingTop / dp) * AU_PER_CSS
        baselineAt(GeckoSnap.snap(GeckoSnap.au(exactTop, dp) + padAu + GeckoSnap.baselineInLine(paint, GeckoSnap.au(linePx, dp), dp), dp))
    }
}

/**
 * A narrow list row's lines (`_renderList`, `.entry.layout-list`) as GeckoView stacks them from the row's exact top:
 * `.content`'s 8 px padding, `.primary` (the [subject] and the [value], baseline-aligned, 22.4 px a line), 4 px,
 * `.secondary` (the [context] line, 19.2 px, if it has any text, and `.trailing`: the cause [badge], 20 px, and the
 * [time] chip, `line-height: 1`, both centered in it), 4 px and the [cause] line (19.2 px) when it has its own, and 8
 * px. The track is that and `.body`'s border ([border]: not on a day's last row), at least 60 px (`grid-auto-rows:
 * minmax(60px, auto)`); the [chevron] is centered in `.body` above the border. Gecko draws the border a whole device px
 * (1 at 1.5, where the dump's Kitchen row is 78.27 CSS px: 77.6 and 0.67) and each text's baseline on the device px
 * nearest it. Whole-px rows put the second day's rows of the narrow panel a px low, and stacked from them its chevrons
 * a px high (#3038).
 */
internal class LogbookListLines(
    private val subject: TextView,
    private val value: TextView,
    private val context: TextView,
    private val badge: View?,
    private val time: TextView,
    private val cause: TextView?,
    private val chevron: View,
    private val border: Boolean,
    /**
     * The theme's font scale: each line is the one [lineBox] draws, 1.6 times its CSS size (14 px, 12 px) in dp at
     * this scale, whatever size the paint is at (an sp size follows Android's own font scale, #3114 review).
     */
    private val fontScale: Float,
) {
    /** What [trackAu] last found, app units: each part's height, and the tops of `.secondary` and the cause's line from the row's top. */
    private var secondaryTopAu = 0
    private var secondaryAu = 0
    private var contextAu = 0
    private var trailingAu = 0
    private var chipAu = 0
    private var causeTopAu = 0

    /** A line of [sizeCss] text at [lineHeight] times its size, as [lineBox] draws it, app units. */
    private fun lineAu(sizeCss: Float, lineHeight: Float, dp: Float) = GeckoSnap.au(lineHeight * sizeCss * fontScale * dp, dp)

    /** The row's track, app units: its lines, padding and border, at least 60 CSS px. */
    fun trackAu(dp: Float): Int {
        val lines = if (value.text.isEmpty()) 1 else maxOf(1, value.layout?.lineCount ?: 1)
        contextAu = if (context.text.isEmpty()) 0 else lineAu(SECONDARY_CSS, LINE_HEIGHT, dp)
        // `.time-chip { line-height: 1 }`: a line as tall as its font size.
        chipAu = lineAu(SECONDARY_CSS, 1f, dp)
        trailingAu = maxOf(chipAu, if (badge != null) BADGE_CSS * AU_PER_CSS else 0)
        secondaryAu = maxOf(contextAu, trailingAu)
        secondaryTopAu = PAD_AU + lines * lineAu(PRIMARY_CSS, LINE_HEIGHT, dp) + GAP_AU
        causeTopAu = secondaryTopAu + secondaryAu + GAP_AU
        val end = (if (cause != null) causeTopAu + lineAu(SECONDARY_CSS, LINE_HEIGHT, dp) else secondaryTopAu + secondaryAu) + PAD_AU
        return maxOf(MIN_CSS * AU_PER_CSS, end + borderAu(dp))
    }

    /** `.body`'s 1 px border as Gecko draws it: whole device px, at least one. */
    private fun borderAu(dp: Float) = if (border) GeckoSnap.perPx(dp) * maxOf(1, dp.toInt()) else 0

    private var wrappedBaselineAu: Int? = null

    /**
     * Moving the whole value to the first baseline can put the next one a pixel low. In w150
     * logbook-list-devices the two lines of “Locked” land 33 px apart even though each is 33.6 px
     * tall. Keep the first baseline's fraction when the span stacks the remaining lines.
     */
    private fun snapWrappedValue(firstAu: Int, lineAu: Int, dp: Float) {
        if (value.lineCount <= 1 || wrappedBaselineAu == firstAu) return
        wrappedBaselineAu = firstAu
        val per = GeckoSnap.perPx(dp).toFloat()
        val above = firstAu / per
        val run = CssLineBoxSpan.Run(0, 0, above, lineAu / per - above)
        val span = CssLineBoxSpan(emptyList(), run, cumulative = true, baselineAbove = above)
        value.text = SpannableString(value.text.toString()).apply {
            setSpan(span, 0, length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        }
        // setText can clear a wrap-content layout. The column reads the line count again in
        // this pass, so rebuild the layout at the same width before it measures the next row.
        fun fixed(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
        value.measure(fixed(value.width), fixed(value.height))
    }

    /** Each line on Gecko's baseline and the chevron on Gecko's px, in [row] whose exact top is [topAu] under its px. */
    fun place(row: View, topAu: Int, dp: Float) {
        val track = trackAu(dp)
        // Each glyph sits in its line by the font it's drawn in (its paint), the line being the one drawn.
        val line = lineAu(PRIMARY_CSS, LINE_HEIGHT, dp)
        val first = topAu + GeckoSnap.baselineInLine(subject.paint, line, dp)
        snapWrappedValue(first, line, dp)
        val primary = GeckoSnap.snap(PAD_AU + first, dp)
        subject.baselineIn(row, primary)
        value.baselineIn(row, primary)
        val secondaryTop = topAu + secondaryTopAu
        if (contextAu > 0) {
            context.baselineIn(row, GeckoSnap.snap(secondaryTop + (secondaryAu - contextAu) / 2 + GeckoSnap.baselineInLine(context.paint, contextAu, dp), dp))
        }
        val trailingTop = secondaryTop + (secondaryAu - trailingAu) / 2
        time.baselineIn(row, GeckoSnap.snap(trailingTop + (trailingAu - chipAu) / 2 + GeckoSnap.baselineInLine(time.paint, chipAu, dp), dp))
        badge?.let { b -> b.offsetTopAndBottom(GeckoSnap.centeredTop(trailingTop, trailingAu, b.height, dp) - GeckoSnap.topIn(b, row)) }
        cause?.let { c -> c.baselineIn(row, GeckoSnap.snap(topAu + causeTopAu + GeckoSnap.baselineInLine(c.paint, lineAu(SECONDARY_CSS, LINE_HEIGHT, dp), dp), dp)) }
        chevron.offsetTopAndBottom(GeckoSnap.centeredTop(topAu, track - borderAu(dp), chevron.height, dp) - GeckoSnap.topIn(chevron, row))
    }

    private companion object {
        const val PAD_AU = 8 * AU_PER_CSS
        const val GAP_AU = 4 * AU_PER_CSS
        const val BADGE_CSS = 20
        const val MIN_CSS = 60

        /** `.primary`'s 14 px and `.secondary`'s 12 px, on `--ha-line-height-normal`. */
        const val PRIMARY_CSS = 14f
        const val SECONDARY_CSS = 12f
        const val LINE_HEIGHT = 1.6f

        /** Moves [this] so its (first) baseline is [baseline] px under [row]'s top, whatever lies between them. */
        fun View.baselineIn(row: View, baseline: Int) {
            val b = this.baseline
            if (b < 0) return
            val by = baseline - GeckoSnap.topIn(this, row) - b
            if (by != 0) offsetTopAndBottom(by)
        }
    }
}

/**
 * The logbook's rows and day headers, one under another as HA's flex column stacks them ([FractionalColumn]): a
 * three-line value is 101.8 device px with its border, and rows of 102 or 100.8 each added a pixel when they were whole,
 * so three rows put the next day's header 3 px low. Its [originOffset] is the card's title lines' remainder: the header
 * is whole px of lines (43 for a 43.2 px title line), where Gecko's stack of them is not, so a card with a two-line title
 * starts its list 0.4 px lower than the px it sits on (`s-logbook-title-living-room`). A listed row includes the border in its
 * height but centers the chevron above it (#3122).
 */
internal class LogbookList(context: Context) : FractionalColumn(context), MeasuresFromOriginY {
    /** The title over it is measured by now, and the card's fraction known: its rows are as tall as from there in this pass. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        settleOrigin()
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

/**
 * One `ha-logbook-entry`'s row takes its unrounded height from [LogbookInlineLine] or [LogbookListLines].
 * A flex row: the glyph on the right in a right-to-left page ([MirrorLinearLayout], #3104).
 */
internal class LogbookRow(context: Context, private val fontScale: Float) : MirrorLinearLayout(context), FractionalHeight {
    var line: FractionalHeight? = null

    /**
     * A one-line text the row centers as a flex column does (`.time`: `justify-content: center`), on the baseline
     * GeckoView gives it ([GeckoSnap.centeredBaseline]: halved in app units, drawn on the nearest device px), not on
     * Android's floored center, a device px higher at 1.5 (#2285).
     */
    var centered: android.widget.TextView? = null

    /**
     * The wide timeline's `.content` stack, centered in `.body` less its bottom border ([bodyBorderCss], 0 on a day's
     * last row) with each single-line child snapped to GeckoView's baseline from the row's exact top (#3024).
     */
    var bodyContent: android.widget.LinearLayout? = null
    var bodyBorderCss: Float = 0f

    /** A card or narrow panel list row places its lines from its exact top (#3038, #3122). */
    var listLines: LogbookListLines? = null

    // Reused across layout passes to collect visible TextView children and their line counts once.
    private val contentTexts = ArrayList<android.widget.TextView>(3)
    private var contentLines = IntArray(3)

    /**
     * How far below its whole px the row's exact top lies, px: where its column stacked it ([placeAt], a list item at a
     * fraction under a 57.6 px day header), 0 until then. GeckoView snaps [centered]'s baseline from there.
     */
    private var topFraction = 0f

    override fun fractionalHeight(): Float {
        line?.let { return it.fractionalHeight() }
        val lines = listLines ?: return measuredHeight.toFloat()
        val dp = resources.displayMetrics.density
        return lines.trackAu(dp) / GeckoSnap.perPx(dp).toFloat()
    }

    override fun placeAt(exactTop: Float, top: Int) {
        line?.placeAt(exactTop, top)
        val f = exactTop - top
        if (f == topFraction) return
        topFraction = f
        center()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        center()
    }

    /** The timeline's primary line is 14 CSS px, its time, context and cause 12 px, all on 1.6 lines. */
    private fun timelineLineAu(text: TextView, dp: Float): Int {
        val css = if (text is LogbookValueText) 14f else 12f
        return GeckoSnap.au(1.6f * css * dp * fontScale, dp)
    }

    /** [centered], [listLines] and [bodyContent]'s single-line texts on Gecko's baselines from the row's exact top. */
    private fun center() {
        val dp = resources.displayMetrics.density
        val topAu = GeckoSnap.au(topFraction, dp)
        listLines?.place(this, topAu, dp)
        centered?.let { text ->
            val paint = text.paint
            text.baselineAt(GeckoSnap.centeredBaseline(topAu, GeckoSnap.au(height.toFloat(), dp), timelineLineAu(text, dp), paint, dp))
        }
        val content = bodyContent ?: return
        val borderAu = Math.round(bodyBorderCss * AU_PER_CSS)
        val padAu = 8 * AU_PER_CSS
        val gapAu = 2 * AU_PER_CSS
        var contentAu = 2 * padAu
        contentTexts.clear()
        if (contentLines.size < content.childCount) contentLines = IntArray(content.childCount)
        for (i in 0 until content.childCount) {
            val child = content.getChildAt(i)
            if (child.visibility == GONE || child !is android.widget.TextView) continue
            val lines = child.layout?.lineCount ?: return
            val idx = contentTexts.size
            contentTexts += child
            contentLines[idx] = lines
            if (idx > 0) contentAu += gapAu
            contentAu += lines * timelineLineAu(child, dp)
        }
        // HA's layout-timeline row is minmax(72px, auto); the 36 px glyph and 19.2 px time are shorter unless scaled.
        val boxAu = maxOf(72 * AU_PER_CSS, contentAu + borderAu)
        val contentTopAu = topAu + maxOf(0, (boxAu - borderAu - contentAu) / 2)
        val contentTop = GeckoSnap.topIn(content, this)
        var yAu = contentTopAu + padAu
        for (idx in contentTexts.indices) {
            val child = contentTexts[idx]
            val lines = contentLines[idx]
            if (idx > 0) yAu += gapAu
            val lineAu = timelineLineAu(child, dp)
            if (lines == 1) {
                child.baselineAt(GeckoSnap.snap(yAu + GeckoSnap.baselineInLine(child.paint, lineAu, dp), dp) - contentTop)
            }
            yAu += lines * lineAu
        }
    }
}

/**
 * One item of the Activity panel's list: a day's header, when the item starts the day, over its row. HA's
 * lit-virtualizer puts each item at the sum of the measured heights above it, unrounded, and GeckoView snaps what's in
 * it from there. A ListView puts it at whole px, so each 57.6 px header put the items under it 0.4 px lower, and the
 * second day's a whole px low (logbook-panel-light, wide). [fraction] is how far below that whole px the item's exact
 * top lies; the list carries it down from the item above ([nextFraction]), and the column stacks from it (#2285).
 */
internal class LogbookItem(context: Context) : FractionalColumn(context) {
    /** The adapter position this item shows, so the list can tell it's the one above another. */
    var position = -1

    /** How far below its whole px the item's exact top lies, px (-0.5 to 0.5). Set before the list measures it. */
    var fraction = 0f
        set(v) {
            if (field == v) return
            field = v
            settleOrigin()
            forceLayout()
        }

    init { originOffset = { fraction } }

    /** Where the next item's exact top lies past its whole px, once this one is measured. */
    val nextFraction: Float get() = fraction + exactHeight - measuredHeight
}

/**
 * A list row's first line (`.primary`, a flex row 8 px apart, baselines aligned): the [subject] takes what [value]
 * leaves (`flex: 1 1 auto`, cut short), and the value its own width, at most 60 % (`flex: 0 0 auto; max-width: 60%`).
 */
internal class LogbookListPrimary(context: Context, private val subject: ClippedNameText, private val value: TextView, private val gap: Int) : ViewGroup(context) {
    init {
        addView(subject)
        addView(value)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val hasValue = value.text.isNotEmpty()
        val limit = w * 0.6f
        val valueW = if (hasValue) {
            value.measure(MeasureSpec.makeMeasureSpec(limit.roundToInt(), MeasureSpec.AT_MOST), unspecified)
            value.measuredWidth
        } else 0
        // Keep the fractional flex allocation when the value reaches its 60% limit.
        val used = if (hasValue && valueW == limit.roundToInt()) limit else valueW.toFloat()
        val subjectPx = (w - used - if (hasValue) gap else 0).coerceAtLeast(0f)
        subject.fitName(subjectPx / resources.displayMetrics.density)
        val subjectW = subjectPx.roundToInt()
        subject.measure(MeasureSpec.makeMeasureSpec(subjectW, MeasureSpec.EXACTLY), unspecified)
        if (!hasValue) value.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY), unspecified)
        setMeasuredDimension(w, maxOf(subject.measuredHeight, value.measuredHeight))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        // `align-items: baseline`: both on the first line's baseline.
        val base = maxOf(subject.baseline, value.baseline)
        val sTop = base - subject.baseline
        subject.layout(0, sTop, subject.measuredWidth, sTop + subject.measuredHeight)
        val vTop = base - value.baseline
        value.layout(r - l - value.measuredWidth, vTop, r - l, vTop + value.measuredHeight)
        // A flex row: the subject on the right in a right-to-left page (#3104).
        mirrorChildren(this)
    }
}

/** `.arrow`: its text in [color], [padPx] either side (`padding: 0 2px`). */
internal class PaddedSpan(private val padPx: Int, private val color: Int) : android.text.style.ReplacementSpan() {
    override fun getSize(paint: android.graphics.Paint, text: CharSequence, start: Int, end: Int, fm: android.graphics.Paint.FontMetricsInt?): Int {
        fm?.let { paint.getFontMetricsInt(it) }
        return (paint.measureText(text, start, end) + 2 * padPx).toInt()
    }

    override fun draw(canvas: android.graphics.Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: android.graphics.Paint) {
        val was = paint.color
        paint.color = color
        canvas.drawText(text, start, end, x + padPx, y.toFloat(), paint)
        paint.color = was
    }
}

/**
 * The timeline's node (`.node` with `.node-glyph`): the 2 px rail above and below, 22 px clear of the middle (trimmed at
 * the day's first and last rows), and the 36 px glyph in the middle: the card's color, [color] at 18 % over it, round
 * or a 12 px squircle ([squircle]), with an orange 9 px badge in its corner when the entity was unavailable. Its icon
 * is a child, centered.
 */
internal class LogbookGlyphNode(
    context: Context,
    internal val color: Int,
    private val base: Int,
    private val rail: Int,
    private val badge: Int,
    private val squircle: Boolean,
    private val unavailable: Boolean,
    private val trimTop: Boolean,
    private val trimBottom: Boolean,
) : android.widget.FrameLayout(context) {
    private val dp = resources.displayMetrics.density
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)

    init {
        setWillNotDraw(false)
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        paint.style = android.graphics.Paint.Style.FILL
        paint.color = rail
        if (!trimTop) canvas.drawRect(cx - dp, 0f, cx + dp, cy - 22f * dp, paint)
        if (!trimBottom) canvas.drawRect(cx - dp, cy + 22f * dp, cx + dp, height.toFloat(), paint)
        val r = 18f * dp
        val box = android.graphics.RectF(cx - r, cy - r, cx + r, cy + r)
        val radius = if (squircle) 12f * dp else r
        paint.color = base
        canvas.drawRoundRect(box, radius, radius, paint)
        paint.color = (color and 0x00FFFFFF) or (((android.graphics.Color.alpha(color) * 0.18f).toInt() and 0xFF) shl 24)
        canvas.drawRoundRect(box, radius, radius, paint)
    }

    override fun dispatchDraw(canvas: android.graphics.Canvas) {
        super.dispatchDraw(canvas)
        if (!unavailable) return
        // `.node-badge`: 9 px, 1 px out of the glyph's top end corner, in a 1.5 px ring of the card's color.
        val r = 18f * dp
        val bx = if (pageRtl(this)) width / 2f - r - dp + 4.5f * dp else width / 2f + r + dp - 4.5f * dp
        val by = height / 2f - r - dp + 4.5f * dp
        paint.style = android.graphics.Paint.Style.FILL
        paint.color = base
        canvas.drawCircle(bx, by, 4.5f * dp, paint)
        paint.color = badge
        canvas.drawCircle(bx, by, 3f * dp, paint)
    }
}

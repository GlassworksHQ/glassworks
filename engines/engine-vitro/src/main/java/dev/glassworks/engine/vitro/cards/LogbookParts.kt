/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.ui.Inter
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.roundToInt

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

    fun start() {
        val gen = ++generation
        refresh()
        watchPersons(gen)
        // HA's registry can land after the logbook opened: the persons it lists are followed then.
        personWatches += ctx.store.subscribe(EntityStore.DISPLAY_KEY) { ctx.main.post { if (gen == generation) watchPersons(gen) } }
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
        users = next
        return changed
    }

    private fun watchPersons(gen: Int) {
        for (id in HaDisplay.registry.keys) {
            if (!id.startsWith("person.") || !watchedPersons.add(id)) continue
            personWatches += ctx.store.subscribe(id) { _ ->
                ctx.main.post { if (gen == generation && refresh()) onChange() }
            }
            if (ctx.store[id] == null) ctx.watchEntity(id)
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
    val radius = USER_BADGE_RADIUS * ctx.dp
    val picture = c.userId?.let { HaLogbook.userPicture(it, users) { id -> ctx.store[id] } }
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
    val initials = HaLogbook.initials(c.name)
    return TextView(ctx.context).apply {
        text = initials
        gravity = Gravity.CENTER
        includeFontPadding = false
        maxLines = 1
        // .initials (9 px at the cause's size; `.long`, three letters, `--ha-font-size-s`).
        val size = if (initials.length > 2) 12f else 9f
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, size * theme.fontScale)
        cssTypeface = dev.glassworks.engine.vitro.ui.VitroFonts.typeface(ctx.context, Inter.REGULAR, size)
        setTextColor(ThemeResolver.parseColor(theme.vars["text-light-primary-color"]) ?: TEXT_LIGHT_PRIMARY)
        background = GradientDrawable().apply {
            cornerRadius = radius
            setColor(ThemeResolver.parseColor(theme.vars["light-primary-color"]) ?: LIGHT_PRIMARY)
        }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
}

/** `--ha-picture-border-radius` (`--ha-border-radius-lg`). */
private const val USER_BADGE_RADIUS = 12f
private const val LIGHT_PRIMARY = 0xFFB3E5FC.toInt()
private const val TEXT_LIGHT_PRIMARY = 0xFF212121.toInt()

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
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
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

/** A view whose height HA's layout leaves unrounded, which [LogbookList] places to the device px the running total rounds to. */
internal interface FractionalHeight {
    fun fractionalHeight(): Float

    /**
     * The view has been laid out at [top] px in the list, where Gecko's top is the unrounded [exactTop]: what is placed
     * inside it by its own fractional offsets settles here.
     */
    fun placeAt(exactTop: Float, top: Int) {}
}

/**
 * A day header (`.date`): its text on 22.4 CSS px lines ([lineBox] with `cumulative`) under its padding. Its height is
 * the padding and the lines unrounded, as [LogbookList] needs it: its own padding, not TextView's total padding, which
 * counts the room under the text once the header is given a height ([LogbookList] keeps the one it gave).
 */
internal class LogbookDate(context: Context, private val linePx: Float) : TextView(context), FractionalHeight {
    override fun fractionalHeight(): Float = compoundPaddingTop + compoundPaddingBottom + lineCount * linePx
}

/**
 * The logbook's rows and day headers, one under another as HA's flex column stacks them: Gecko keeps each block's height
 * unrounded (a three-line value is 101.8 device px with its border) and snaps every edge to a device px where it falls,
 * so an edge is off by half a px at most however many rows lie above it. A [LinearLayout] gives each child a whole number
 * of px, and rows of 102 or 100.8 each added a pixel: three rows put the next day's header 3 px low. Each
 * [FractionalHeight] child is given the difference between the running total rounded now and one child before.
 */
internal class LogbookList(context: Context) : android.widget.LinearLayout(context) {
    init { orientation = VERTICAL }

    /** How many times the last measure measured the rows (tests): twice only when a child's height changed. */
    internal var lastPasses = 0
        private set

    /**
     * How far the list's own top lies below the whole px Vitro placed it at, in px (-0.5 to 0.5 or more): the card's
     * header is whole px of lines (43 for a 43.2 px title line), where Gecko's stack of them is not, so a card with a
     * two-line title starts its list 0.4 px lower than the px it sits on. Gecko snaps an edge where its unrounded
     * position falls, so every row's rounding starts from that offset: in the device run's titled w150 logbook all of the
     * rows lay a px high without it (`s-logbook-title-living-room`).
     */
    var originOffset: () -> Float = { 0f }

    /**
     * [originOffset] as the last layout read it. The card measures its header more than once a pass, and the list can be
     * measured between those (one line of a title that has two, a 0.2 px offset for 0.4), so a measure takes the answer a
     * layout found, once the header was settled; a layout that finds another asks for one more pass.
     */
    private var offset = 0f

    /** The child [FractionalHeight] places by its running total; a listed row's fixed height and anything else is its own. */
    private fun exact(c: View): FractionalHeight? = (c as? FractionalHeight)?.takeUnless { it is LogbookRow && it.line == null }

    /**
     * A child's unrounded height comes from its lines at its width, never from the height it's given, so the rows are
     * measured at the heights the last measure gave them, and again only where the running total now gives one another:
     * a second measure at the same width measures each row once.
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        lastPasses = 1
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        var total = offset
        var prev = 0
        var changed = false
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            val lp = c.layoutParams as LayoutParams
            val exact = exact(c)
            if (exact == null) {
                total += c.measuredHeight + lp.topMargin + lp.bottomMargin
                prev = Math.round(total)
                continue
            }
            total += exact.fractionalHeight()
            val end = Math.round(total)
            val h = (end - prev).coerceAtLeast(0)
            prev = end
            if (h != c.measuredHeight) { lp.height = h; changed = true }
        }
        if (changed) {
            lastPasses = 2
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val settled = originOffset()
        if (kotlin.math.abs(settled - offset) > 0.01f) {
            offset = settled
            // Intended: a request from onLayout runs one more pass. The card lays its header out before this list, so the
            // offset it reports is settled by now and the second pass finds it unchanged: it converges in one extra pass.
            requestLayout()
        }
        // The rows' own contents settle where Gecko's fractional offsets put them, now the rows have their tops.
        var total = offset
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            val lp = c.layoutParams as LayoutParams
            val exact = exact(c)
            if (exact == null) {
                total += c.height + lp.topMargin + lp.bottomMargin
                continue
            }
            exact.placeAt(total, c.top)
            total += exact.fractionalHeight()
        }
    }
}

/** One `ha-logbook-entry`'s row: its height is its inline line's ([LogbookInlineLine]), unrounded; a listed row's is fixed. */
internal class LogbookRow(context: Context) : android.widget.LinearLayout(context), FractionalHeight {
    var line: FractionalHeight? = null
    override fun fractionalHeight(): Float = line?.fractionalHeight() ?: measuredHeight.toFloat()
    override fun placeAt(exactTop: Float, top: Int) { line?.placeAt(exactTop, top) }
}

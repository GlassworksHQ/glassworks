/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.PausableTimer
import dev.glassworks.engine.vitro.ui.holds
import dev.glassworks.engine.vitro.ui.inlineLeft
import dev.glassworks.engine.vitro.ui.mirrorChildren
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.runGuarded
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.model.visibilityOf
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import org.json.JSONArray
import org.json.JSONObject
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaEntityName
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.model.actionOf
import dev.glassworks.engine.vitro.model.defaultOn
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.TimestampText
import dev.glassworks.engine.vitro.ui.showRelativeOr
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.endOnDrop
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.bindDoubleTapAction
import dev.glassworks.ui.Inter
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.VitroAccess
import kotlin.math.abs
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.FollowsViewport
import dev.glassworks.engine.vitro.ui.styleVars

/**
 * hui-heading-card's `.container` (frontend 20261125.1): a flex row, `justify-content: space-between`, 8 px gaps,
 * items centered. [content] is `.content` (the icon, the title, the chevron); the badges sit in `.badges`, which
 * scrolls sideways (`overflow: auto`, its scrollbar hidden) and so clips them.
 *
 * Alone, `.content` is `flex: 0 1 max-content`: as wide as it needs, shrinking (the title cut with an ellipsis) when
 * the row is narrower. Beside badges it is `flex: 1 0 150px; max-width: max-content`: it starts at 150 px, or at its
 * own width when that is less, grows to its own width and never shrinks, while `.badges` (`flex: 0 1 auto;
 * min-width: 0`) gives way. So a narrow heading keeps its title and cuts its badges at the end, and with room to
 * spare the badges sit at the row's end.
 */
internal class HeadingRow(ctx: VitroCardContext) : ViewGroup(ctx.context) {
    /** Rounded width of a full, actionable title. Its TextView can be a pixel wider. */
    var chevronAdvance: Int? = null

    /** `.content`, its items centered in the row's own line box ([centerIn]). */
    val content: LinearLayout = object : LinearLayout(ctx.context) {
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                val y = centerIn(c.measuredHeight) - top
                c.layout(c.left, y, c.right, y + c.measuredHeight)
            }
            // Only the trailing chevron follows the fractional title. A clipped title
            // uses the space LinearLayout actually gave it, including the ellipsis.
            val advance = chevronAdvance
            val extra = if (advance == null) 0 else getChildAt(childCount - 2).width - advance
            if (extra > 0) {
                getChildAt(childCount - 1).offsetLeftAndRight(if (layoutDirection == LAYOUT_DIRECTION_RTL) extra else -extra)
            }
            // `.content` is a flex row: from the right in a right-to-left page.
            mirrorChildren(this)
        }
    }.apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val badgesRow = MirrorLinearLayout(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    /** `.badges`: its row laid out whole from the start, cut at its own bounds. */
    private val badges = object : ViewGroup(ctx.context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            badgesRow.measure(unspecified, unspecified)
            val w = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) badgesRow.measuredWidth
            else MeasureSpec.getSize(widthMeasureSpec)
            setMeasuredDimension(w, badgesRow.measuredHeight)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            // `.badges-row` starts at the inline start: the right in a right-to-left page, cut on its left.
            val x = inlineLeft(pageRtl(this), r - l, 0, badgesRow.measuredWidth)
            badgesRow.layout(x, 0, x + badgesRow.measuredWidth, badgesRow.measuredHeight)
        }

        /**
         * `.scroll-fade-end` (`scrollFadeStyles`, hui-heading-card.ts:144-145): while the row holds more than the box
         * shows (`scrollWidth - clientWidth - scrollLeft > 1`), `mask-image: linear-gradient(to right, transparent 0%,
         * black 0px, black calc(100% - 16px), transparent 100%)` fades the last 16 CSS px to nothing, so a badge the
         * card's edge cuts melts away ("On" of "On · 5%" at 150 px) instead of ending in a hard edge.
         */
        override fun dispatchDraw(canvas: Canvas) {
            val w = width
            if (w <= 0 || badgesRow.measuredWidth - w <= ctx.dp) return super.dispatchDraw(canvas)
            val fade = minOf(w, ctx.px(16f)).toFloat()
            val layer = canvas.saveLayer(0f, 0f, w.toFloat(), height.toFloat(), null)
            super.dispatchDraw(canvas)
            // `.scroll-fade-end:dir(rtl)`: `--scroll-fade-direction: to left`, so a right-to-left row fades on the left,
            // where it's cut (scroll-fade-controller.ts). The gradient follows the width: made once per width and side.
            val rtl = pageRtl(this)
            if (fadeShader == null || fadeShaderWidth != w || fadeShaderRtl != rtl) {
                fadeShader = if (rtl) LinearGradient(fade, 0f, 0f, 0f, Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP)
                else LinearGradient(w - fade, 0f, w.toFloat(), 0f, Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP)
                fadeShaderWidth = w
                fadeShaderRtl = rtl
            }
            fadePaint.shader = fadeShader
            if (rtl) canvas.drawRect(0f, 0f, fade, height.toFloat(), fadePaint)
            else canvas.drawRect(w - fade, 0f, w.toFloat(), height.toFloat(), fadePaint)
            canvas.restoreToCount(layer)
        }

        /** The mask: only the faded stretch is drawn, keeping the layer's pixels in proportion to the gradient's alpha. */
        private val fadePaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
        private var fadeShader: LinearGradient? = null
        private var fadeShaderWidth = -1
        private var fadeShaderRtl = false
    }.apply {
        clipChildren = true
        addView(badgesRow)
    }
    private val dp = ctx.dp
    private val gap = ctx.px(8f)
    private val basis = ctx.px(150f)
    private var badgesLeft = 0

    /** Whether the badges are at the row's end, with room to spare; else [badgesStart] is where they start, unrounded. */
    private var badgesAtEnd = false
    private var badgesStart = 0f

    /**
     * The row's CSS height in device px, unrounded (25.6 CSS px is 38.4 at 1.5x). GeckoView centers the items in it
     * and draws them at the fraction, so an 18 px icon lands 5.7 px down (6 px), not the 5 a 38 px row gives.
     */
    var lineBox = 0f

    /** Where an item [size] px tall starts so it's centered in the row (`align-items: center`), from the row's top. */
    private fun centerIn(size: Int): Int {
        val h = height
        val box = if (lineBox > 0f && kotlin.math.abs(h - lineBox) < 1f) lineBox else h.toFloat()
        return ((box - size) / 2f).roundToInt()
    }

    val hasBadges: Boolean get() = badgesRow.childCount > 0

    init {
        clipChildren = false
        addView(content)
    }

    /** One badge, [gap] after the one before it (`.badges-row { gap: 8px }`). */
    fun addBadge(v: View) {
        if (!hasBadges) addView(badges)
        // A badge of a set height (the button badge's 26 px pill) keeps it.
        val lp = LinearLayout.LayoutParams(WRAP_CONTENT, v.layoutParams?.height ?: WRAP_CONTENT)
        if (hasBadges) lp.marginStart = gap
        badgesRow.addView(v, lp)
    }

    /**
     * The badges' gaps again after one was hidden or shown ([View.GONE]: HA's `display: none` takes it out of the flex
     * row, gap and all): [gap] before each shown badge but the first shown.
     */
    fun restackBadges() {
        var first = true
        for (i in 0 until badgesRow.childCount) {
            val v = badgesRow.getChildAt(i)
            if (v.visibility == GONE) continue
            val lp = v.layoutParams as LinearLayout.LayoutParams
            val margin = if (first) 0 else gap
            if (lp.marginStart != margin) { lp.marginStart = margin; v.layoutParams = lp }
            first = false
        }
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        content.measure(unspecified, unspecified)
        val maxContent = content.measuredWidth
        val slack = slack(content)
        if (hasBadges) badges.measure(unspecified, unspecified)
        // The sidebar asks how wide the heading wants to be (AT_MOST) before sharing the free space.
        // Resolve that width before placing the badges at the far edge of the row (#3263).
        val desired = paddingLeft + maxContent + paddingRight + if (hasBadges) gap + badges.measuredWidth else 0
        val w = resolveSize(desired, widthMeasureSpec)
        val inner = w - paddingLeft - paddingRight
        val contentW: Int
        if (!hasBadges) {
            contentW = minOf(maxContent, inner.coerceAtLeast(0))
        } else {
            val wanted = badges.measuredWidth
            val hypothetical = minOf(basis, maxContent)
            val free = inner - hypothetical - gap - wanted
            contentW = if (free >= 0) minOf(maxContent, hypothetical + free) else hypothetical
            val badgesW = if (free >= 0) wanted else (inner - contentW - gap).coerceAtLeast(0)
            badges.measure(MeasureSpec.makeMeasureSpec(badgesW, MeasureSpec.EXACTLY), unspecified)
            // space-between: what's left over goes between the two, the badges at the end.
            badgesAtEnd = free > 0
            badgesStart = paddingLeft + contentW - (if (contentW == maxContent) slack else 0f) + 8f * dp
            badgesLeft = if (badgesAtEnd) paddingLeft + inner - badgesW else badgesStart.roundToInt()
        }
        content.measure(MeasureSpec.makeMeasureSpec(contentW, MeasureSpec.EXACTLY), unspecified)
        val h = maxOf(content.measuredHeight, if (hasBadges) badges.measuredHeight else 0) + paddingTop + paddingBottom
        setMeasuredDimension(w, maxOf(h, suggestedMinimumHeight))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        fun place(v: View, x: Int) {
            val y = centerIn(v.measuredHeight)
            v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
        }
        // `.container`'s flex row: the content at the inline start and the badges at the end, mirrored in a
        // right-to-left page.
        val rtl = pageRtl(this)
        place(content, inlineLeft(rtl, r - l, paddingLeft, content.measuredWidth))
        if (hasBadges) {
            place(badges, inlineLeft(rtl, r - l, badgesLeft, badges.measuredWidth))
            settleBadges(rtl)
        }
    }

    /**
     * [tv]'s width before its view rounded it up. Not its layout's `getLineMax`: a plain left-to-right line's (BoringLayout)
     * is rounded up already, which put each badge a px further right than the one before it. And not its layout's text, which
     * can start with a direction mark, no wider than its letter spacing. A text its view cut is as wide as the view.
     */
    private fun exactWidth(tv: TextView): Float =
        (android.text.Layout.getDesiredWidth(tv.text, tv.paint) + tv.paddingLeft + tv.paddingRight).coerceAtMost(tv.measuredWidth.toFloat())

    /** What whole px add to the widths of the texts right in [group]. */
    private fun slack(group: ViewGroup): Float =
        (0 until group.childCount).map(group::getChildAt).filterIsInstance<TextView>().filter { it.visibility != GONE }.sumOf { (it.measuredWidth - exactWidth(it)).toDouble() }.toFloat()

    /**
     * The badges where GeckoView draws them. The browser keeps every width's fraction along the row, a text's and the 3 px
     * between an icon and its state, and draws an icon at the nearest px and a text at its fraction: a Hebrew heading
     * 324 px wide has its badges' icons at 441.68, 288.85 and 145.42, where whole px put the first two on 441 and 288.
     */
    private fun settleBadges(rtl: Boolean) {
        val space = 3f * dp
        fun shown(group: ViewGroup) = (0 until group.childCount).map(group::getChildAt).filter { it.visibility != GONE }
        fun widthOf(v: View): Float = when {
            v is TextView -> exactWidth(v)
            // A button badge is one box, its text centered in it.
            v !is ViewGroup -> v.measuredWidth.toFloat()
            v.background != null && v.minimumWidth > 0 -> v.measuredWidth - slack(v)
            else -> shown(v).let { all -> all.sumOf { widthOf(it).toDouble() }.toFloat() + space * (all.size - 1).coerceAtLeast(0) }
        }
        val badgeViews = shown(badgesRow)
        val exactRow = ExactOrigin.exactWidthOf(this) ?: width.toFloat()
        // How far the next one starts from the row's inline start.
        var at = if (badgesAtEnd) exactRow - paddingRight - badgeViews.sumOf { widthOf(it).toDouble() }.toFloat() - 8f * dp * (badgeViews.size - 1) else badgesStart
        /** [v], now at [x] in this row, to where it starts: an icon and a box on a whole px. */
        fun settle(v: View, x: Int) {
            val shift = if (rtl) exactRow - at - (x + v.measuredWidth) else at - x
            v.translationX = if (v is TextView) shift else shift.roundToInt().toFloat()
        }
        for (badge in badgeViews) {
            val x = badges.left + badgesRow.left + badge.left
            val pill = badge !is ViewGroup || badge.background != null && badge.minimumWidth > 0
            if (pill) settle(badge, x) else {
                val start = at
                for (v in shown(badge as ViewGroup)) {
                    settle(v, x + v.left)
                    at += widthOf(v) + space
                }
                at = start
            }
            at += widthOf(badge) + 8f * dp
        }
    }
}

/** Native HA `heading` card (`custom:mushroom-title-card` is [MushroomTitleCardView]). */
class HeadingCardView(private val ctx: VitroCardContext, config: CardConfig) : LinearLayout(ctx.context), ExactHeight, FollowsViewport {
    private val unsubs = ArrayList<() -> Unit>()

    private var rowCss = 0f
    private var minCss = 24f
    private var rowView: View? = null

    /** ha-heading-badge's text, and an icon with no color of its own: `var(--ha-heading-badge-text-color, var(--secondary-text-color))`, as this card has them (#4408). */
    private var badgeColor: Int

    /**
     * The card's exact height, device px: the taller of its row (25.6 CSS px with a title) and its minimum (24), 38.4 px
     * at 1.5x where the view is 38 (#3005).
     */
    override val exactHeightPx: Float
        get() = maxOf(minCss, if (rowView?.parent === this) rowCss else 0f) * ctx.dp

    /** Every subscription as a way to make it again: a view that is detached and attached again listens again. */
    private val binders = ArrayList<() -> (() -> Unit)>()

    /** Each badge drawn again from the store, which also starts its ticker (a timer, a relative time) once attached. */
    private val refreshers = ArrayList<() -> Unit>()

    private fun bind(binder: () -> (() -> Unit)) {
        binders += binder
        unsubs += binder()
    }

    /** Shows and hides the badges again, when one's conditions read the clock or the user; null when none's do. */
    private var checkTimed: (() -> Unit)? = null
    private var timedConditions: List<VisibilityCondition> = emptyList()

    /** Runs [checkTimed] as a `time` condition's bound passes, and now and then; it waits while the card isn't shown. */
    private val timedTick: PausableTimer = PausableTimer(ctx.main) { runTimed() }

    private fun runTimed() {
        val check = checkTimed ?: return
        if (!runGuarded("tick") { check() }) return
        timedTick.schedule(minOf(TIMED_CHECK_MS, VisibilityCondition.msUntilNextTimeBound(timedConditions, ctx.now()) ?: TIMED_CHECK_MS))
    }

    init {
        if (ctx.scope.ownColors) ctx.scope.colors?.hasHaCard = true
        // Bound from the build: a view dropped without ever being attached (never detached) ends them then.
        endOnDrop {
            unsubs.forEach { runCatching { it() } }
            unsubs.clear()
        }
        orientation = VERTICAL
        gravity = Gravity.BOTTOM
        // hui-heading-card's `ha-card { min-height: 24px; justify-content: flex-end }`: with no heading, icon or
        // badges it still takes its row; a literal card_mod `height:` on `ha-card` grows the card and keeps the row
        // at the bottom (inheriting any custom properties set on an enclosing mod-card). Non-literal expressions like
        // `calc(...)` or `%` are rejected rather than taking the first numeric substring.
        val vars = ctx.styleVars()
        val modHeight = ThemeResolver.cardStyleForLayout(config.raw, vars, ctx.theme)
            .fixedHeight?.let(::parseLiteralHeightDp)
        val cardMinHeight = maxOf(24f, modHeight ?: 0f)
        minimumHeight = (cardMinHeight * ctx.dp).roundToInt()
        val heading = (if (config.raw.has("heading")) config.raw.text("heading") else config.raw.text("title")) ?: config.name(null).orEmpty()
        val isSubtitle = config.raw.text("heading_style") == "subtitle"
        // hui-heading-card: `0 4px` around a row with 8 px gaps and an 18 px icon; the title is 16 px / 400 on a
        // 25.6 px line, the subtitle 14 px / 500 on a 16.8 px one, 20 px badges beside them. The card is at least 24 px
        // tall with the row at its bottom (`min-height: 24px; justify-content: flex-end`), so a short row sits lower.
        val badgeConfigs = headingBadges(config.raw)
        // Each badge's `visibility` (HA's hui-heading-badge hides one whose conditions fail, `display: none`), and
        // whether it's a button badge: what the row's height reads, from the badges that show.
        val badgeConditions = (0 until badgeConfigs.length()).map { visibilityOf(badgeConfigs.optJSONObject(it)) }
        val badgeIsButton = (0 until badgeConfigs.length()).map { badgeConfigs.optJSONObject(it)?.optString("type") == "button" }
        fun badgeShown(i: Int) = ctx.holds(badgeConditions[i])
        // `.title` and its icon read `--primary-text-color`, a subtitle `--secondary-text-color`: a card_mod's on this
        // ha-card, else an enclosing card's, else the theme's (#3100: mod-card-panel-shape's headings are #6f7b90).
        val textVar = if (isSubtitle) "secondary-text-color" else "primary-text-color"
        val own = if (isSubtitle) "ha-heading-card-subtitle" else "ha-heading-card-title"
        fun colorVar(name: String): Int? = if (ctx.scope.colors != null) ctx.componentInk(name) else (cardModVar(config.raw, vars, name) ?: vars[name])
            ?.let { ThemeResolver.parseColor(ThemeResolver.resolveValue(it, vars, 0)) }
            ?: ctx.cssVarColor(name)
        val textColor = ctx.componentInk("$own-color") ?: colorVar(textVar)
            ?: if (isSubtitle) ctx.theme.secondaryTextColor else ctx.theme.primaryTextColor
        badgeColor = colorVar("ha-heading-badge-text-color") ?: colorVar("secondary-text-color") ?: ctx.theme.secondaryTextColor

        // `--ha-heading-card-title-font-size` takes the line with it: 1.6 times the size, a subtitle's 1.2, unless a theme
        // sets the line too.
        val sizeCss = ctx.cssVarFontSize("$own-font-size") ?: if (isSubtitle) 14f else ctx.pageSize(PageSize.L)
        val lineRatio = if (isSubtitle) 1.2f else 1.6f
        val lineCss = ctx.cssVarLine("$own-line-height", sizeCss)
        val weight = ctx.cssVar("$own-font-weight")?.let(ThemeResolver::parseFontWeight) ?: if (isSubtitle) ctx.pageWeight(PageWeight.MEDIUM) else Inter.REGULAR

        // HA's `hui-heading-card`: [icon] heading ........ [entity badges]
        val row = HeadingRow(ctx)
        // ha-heading-badge inherits its own line height. Only hui-button-heading-badge uses the button size.
        val badgeFont = if (badgeConfigs.length() > 0) ctx.cssVarFontSize("ha-heading-badge-font-size") else null
        val entityFont = badgeFont ?: ctx.pageSize(PageSize.M)
        val entityLine = ctx.cssVarLine("ha-heading-badge-line-height", entityFont)?.let(ctx::scaledSp) ?: 20f
        val buttonSize = if (true in badgeIsButton) ctx.cssVarSize("ha-heading-badge-size") ?: 26f else 0f
        fun rowHeightFor(shown: List<Int>): Float {
            val badgeHeight = shown.maxOfOrNull { i ->
                if (badgeIsButton[i]) buttonSize else {
                    val badge = badgeConfigs.optJSONObject(i)
                    maxOf(if (badge?.defaultOn("show_icon") != false) 16f else 0f,
                        if (badge?.defaultOn("show_state") != false) entityLine else 0f)
                }
            } ?: 0f
            // The heading's icon and a tap_action's chevron (`ha-icon-next`) are 18 px flex items of the row (`--mdc-icon-size`).
            val icons = !config.icon.isNullOrBlank() || ActionConfig.parse(config.raw.actionOf("tap_action"), "none").action != "none"
            return maxOf(ctx.scaledSp(lineCss ?: (lineRatio * sizeCss)), if (icons) 18f else 0f, badgeHeight)
        }
        var rowHeight = 0f
        minCss = cardMinHeight
        rowView = row
        fun applyRowHeight(height: Float) {
            rowHeight = height
            rowCss = height
            row.minimumHeight = (height * ctx.dp).roundToInt()
            row.lineBox = height * ctx.dp
            setPadding(ctx.px(4f), ((cardMinHeight - height).coerceAtLeast(0f) * ctx.dp).roundToInt(), ctx.px(4f), 0)
        }
        applyRowHeight(rowHeightFor(badgeConfigs.indices().filter { badgeShown(it) }))
        val content = row.content
        config.icon?.takeIf { it.isNotBlank() }?.let { iconName ->
            content.addView(MdiIconView(ctx.context).apply { setIcon(iconName, textColor) },
                LayoutParams(ctx.px(18f), ctx.px(18f)).apply { marginEnd = ctx.px(8f) })
        }
        // `.content .heading`: `white-space: nowrap; overflow: hidden; text-overflow: ellipsis` (hui-heading-card.ts:238-249).
        val hView = cutTextView(ctx, sizeCss, textColor, weight).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setCssLetterSpacing(ctx.spacingEm(0.1f, sizeCss))
        }
        // `.content`'s line-height (`--ha-line-height-normal`, 1.6, or the subtitle's condensed 1.2), with the title's
        // baseline where GeckoView puts it in that line box. The line is centered in the row (a subtitle's 16.8 px line
        // in a 20 px row of badges), so the title's box is the row's, and only the baseline is rounded, once: 2.4 + 19.6
        // px is 22, where rounding each would give 23.
        val titleLine = if (lineCss != null) ctx.scaledSp(lineCss) * ctx.dp else hView.textSize * lineRatio
        val headingAction = ActionConfig.parse(config.raw.actionOf("tap_action"), "none")
        // hui-heading-card inserts the heading as literal text, including braces in a section title.
        if (heading.isNotEmpty() && headingAction.action != "none") {
            val au = GeckoSnap.perPx(ctx.dp)
            row.chevronAdvance = GeckoSnap.snap(GeckoTextCut.cachedAdvances(heading, hView.paint, au).sum(), ctx.dp)
        }
        fun applyTitleLineBox() {
            val titleBox = maxOf(rowHeight * ctx.dp, titleLine)
            val fm = hView.paint.fontMetrics
            val above = (titleBox - titleLine) / 2f + CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, hView.textSize, titleLine)
            hView.text = android.text.SpannableStringBuilder(heading).apply {
                setSpan(CssLineBoxSpan(emptyList(), CssLineBoxSpan.Run(0, 0, above, titleBox - above)), 0, length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            }
        }
        applyTitleLineBox()
        // `.content .heading { flex-shrink: 1; min-width: 0 }`: the title is what gives way, with an ellipsis.
        content.addView(hView, LayoutParams(0, WRAP_CONTENT, 1f))
        // HA's heading tap_action: `.content` (the icon, the heading and an ha-icon-next chevron after it) is one
        // button, as wide as what it holds; the badges stay at the end.
        if (headingAction.action != "none") {
            // ha-icon-next: a left chevron in a right-to-left page.
            content.addView(MdiIconView(ctx.context).apply { setIcon(if (pageRtl(this)) "mdi:chevron-left" else "mdi:chevron-right", textColor) },
                LayoutParams(ctx.px(18f), ctx.px(18f)).apply { marginStart = ctx.px(8f) })
            content.isClickable = true
            content.isFocusable = true
            content.contentDescription = heading
            VitroAccess.role(content, A11yRole.BUTTON)
            content.setGuardedClickListener { ctx.performAction(headingAction, null) }
        }
        ctx.onColors(content) {
            val ink = ctx.componentInk("$own-color") ?: if (isSubtitle) ctx.secondaryInk else ctx.primaryInk
            hView.setTextColor(ink)
            for (i in 0 until content.childCount) (content.getChildAt(i) as? MdiIconView)?.tintColor = ink
            badgeColor = ctx.componentInk("ha-heading-badge-text-color") ?: ctx.secondaryInk
        }
        val conditional = ArrayList<Pair<Int, View>>()
        for (i in 0 until badgeConfigs.length()) {
            // A bare entity id is an entity badge of that entity, with the defaults.
            val badge = badgeConfigs.optJSONObject(i)
                ?: badgeConfigs.opt(i)?.let { it as? String }?.let { JSONObject().put("type", "entity").put("entity", it) }
            val view = when {
                badge?.optString("type") == "button" -> buildButtonBadge(badge, buttonSize, badgeFont ?: ctx.pageSize(PageSize.S))
                else -> badge?.takeIf { it.optString("entity", "").contains('.') }?.let { buildBadge(it, entityFont, entityLine) }
            } ?: continue
            row.addBadge(view)
            if (badgeConditions[i].isNotEmpty()) conditional += i to view
        }
        if (conditional.isNotEmpty()) {
            // Checked again on every change of an entity the conditions read, and as the card is shown again.
            val checkBadges = {
                conditional.forEach { (i, v) -> v.visibility = if (badgeShown(i)) VISIBLE else GONE }
                row.restackBadges()
                val height = rowHeightFor(badgeConfigs.indices().filter { badgeShown(it) })
                if (height != rowHeight) { applyRowHeight(height); applyTitleLineBox() }
            }
            checkBadges()
            refreshers += checkBadges
            timedConditions = conditional.flatMap { (i, _) -> badgeConditions[i] }.filter { it.dependsOnTime() || it.dependsOnUser() }
            if (timedConditions.isNotEmpty()) checkTimed = checkBadges
            val ids = LinkedHashSet<String>()
            conditional.forEach { (i, _) -> badgeConditions[i].forEach { it.referencedEntities(ids) } }
            ids.forEach { id -> bind { ctx.store.subscribe(id) { ctx.main.post { checkBadges() } } } }
        }
        if (heading.isNotEmpty() || content.childCount > 1 || row.hasBadges) addView(row, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    /**
     * One right-side heading badge, HA's `hui-entity-heading-badge` (frontend 20261125.1): the entity's 16 px icon
     * (`show_icon`), 3 px, then its `<state-display dash-unavailable>` (`show_state`, `state_content`), 14 px / 400 in
     * [badgeColor] with 0.1 px letter spacing on a 20 px row, badges 8 px apart. The icon takes `color`
     * (`state`: the state color, a light's own; a theme or CSS color while active; none by default). It acts only on
     * its own `tap_action` and `hold_action` (none by default). An entity HA doesn't have is a red alert icon and "-".
     */
    private fun buildBadge(cfg: JSONObject, fontSize: Float, line: Float): View {
        val eid = cfg.optString("entity")
        val explicitIcon = cfg.text("icon")
        // `{...DEFAULT_CONFIG, ...config}`, then `config.show_icon ?`: missing is the default (shown), a null hides it.
        val showIcon = cfg.defaultOn("show_icon")
        val showState = cfg.defaultOn("show_state")
        val colorSpec = cfg.text("color")
        val content = HaStateDisplay.contentOf(cfg.opt("state_content"))
        // `formatEntityName(stateObj, config.name)`: text, or the name picker's parts, read as it draws.
        fun nameOf(s: EntityState) = HaEntityName.format(cfg.opt("name"), eid, s.friendlyName) ?: s.displayName
        val tap = ActionConfig.parse(cfg.actionOf("tap_action"), "none")
        val hold = ActionConfig.parse(cfg.actionOf("hold_action"), "none")
        val doubleTap = ActionConfig.doubleTap(cfg)
        val icon = MdiIconView(ctx.context)
        // HA's badge sets no `direction`: its state takes the page's, "C° 21.4" on a Hebrew page (#3027).
        val state = textView(ctx, fontSize, badgeColor).apply {
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            if (fontSize > 0f) setCssLetterSpacing(ctx.spacingEm(0.1f, fontSize))
            transformationMethod = dev.glassworks.engine.vitro.ui.PageParagraph
        }
        // A flex row: from the right in a right-to-left page (#3027).
        val item = dev.glassworks.engine.vitro.ui.MirrorLinearLayout(ctx.context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(icon, LayoutParams(ctx.px(16f), ctx.px(16f)))
            addView(state, LayoutParams(WRAP_CONTENT, (line * ctx.dp).roundToInt()))
        }
        // ha-heading-badge's type: a button only with an action.
        if (tap.action != "none" || hold.action != "none" || doubleTap != null) {
            item.isClickable = true
            if (tap.action != "none") item.setGuardedClickListener { ctx.performAction(tap, eid) }
            if (hold.action != "none") item.bindHoldAction(ctx, hold, eid)
            item.bindDoubleTapAction(ctx, doubleTap, eid)
        }
        fun iconColor(s: EntityState): Int? = when {
            colorSpec == null || colorSpec == "none" -> null
            colorSpec == "state" -> {
                val rgb = (s.attributes["rgb_color"] as? List<*>)?.mapNotNull { (it as? Number)?.toDouble() }
                if (s.domain == "light" && rgb != null && rgb.size >= 3) HaStateColor.contrastLightColor(rgb[0], rgb[1], rgb[2])
                else HaStateColor.of(ctx, s, inactiveDefault = false)
            }
            HaStateActive.of(s) -> HaStateColor.cssColor(ctx, colorSpec)
            else -> null
        }
        // The state-display text when it changes on its own (a relative time, a running timer), for TimestampText to
        // draw again each second while on screen; null when it doesn't, or the state is hidden.
        val ticking: (EntityState, Long) -> String? = { s, now ->
            if (!showState) null
            else HaStateDisplay.of(s, content, now, ctx.haConfig(), dashUnavailable = true, name = nameOf(s))
                .takeIf { it.tickMs != null }?.text
        }
        fun missingTint() = HaStateColor.property(ctx, "red-color") ?: ctx.theme.color("red-color")
        fun render(s: EntityState?) {
            if (s == null && ctx.store.isMissing(eid)) {
                icon.visibility = VISIBLE
                state.visibility = VISIBLE
                state.layoutParams = (state.layoutParams as LayoutParams).apply { marginStart = ctx.px(3f) }
                icon.setIcon("mdi:alert-circle", missingTint())
                ctx.showRelativeOr(state, null, "-", ticking)
                return
            }
            icon.visibility = if (showIcon) VISIBLE else GONE
            state.visibility = if (showState) VISIBLE else GONE
            // flex `gap: 3px` between the two, only when both show. Set through setLayoutParams, which resolves a start
            // margin into the left one: changed in place, an update (the entity found again) would keep the old gap.
            state.layoutParams = (state.layoutParams as LayoutParams).apply { marginStart = if (showIcon && showState) ctx.px(3f) else 0 }
            icon.setIcon(MdiIcons.resolveIconName(explicitIcon, s), s?.let(::iconColor) ?: badgeColor)
            if (s == null) { ctx.showRelativeOr(state, null, "…", ticking); return }
            val name = nameOf(s)
            item.contentDescription = name
            ctx.showRelativeOr(state, s, HaStateDisplay.of(s, content, ctx.now(), ctx.haConfig(), dashUnavailable = true, name = name).text, ticking)
        }
        ctx.onColors(state) {
            state.setTextColor(badgeColor)
            val s = ctx.store[eid]
            icon.tintColor = if (s == null && ctx.store.isMissing(eid)) missingTint() else s?.let(::iconColor) ?: badgeColor
        }
        render(ctx.store[eid])
        bind { ctx.store.subscribe(eid) { ctx.main.post { render(ctx.store[eid]) } } }
        refreshers += { render(ctx.store[eid]) }
        return item
    }

    /**
     * HA's `hui-button-heading-badge` (frontend 20261125.1): an `ha-control-button` pill `--ha-heading-badge-size` (26 px)
     * tall and at least as wide, its `icon` at 16 px and its `text` (12 px, 500, `0 4px`) in a row, padded `0 8px` with
     * text, rounded by `--ha-heading-badge-border-radius` (else the pill's). Its fill is the control button's at 20%:
     * `color`'s, which colors the icon and the text too (`.colored`'s `--control-button-icon-color`, the button's
     * `color`), else `--disabled-color` under `--primary-text-color` content. The text is on a `line-height: 1` line. It
     * acts only on its own actions (none by default), and is named by `label`, else its text.
     */
    private fun buildButtonBadge(cfg: JSONObject, buttonSize: Float, fontSize: Float): View {
        // `config.color ? computeCssColor(…)`, `config.text ?`, `config.icon ?`: truthy, a JSON null none.
        val colorSpec = cfg.truthyText("color")
        val color = HaStateColor.cssColor(ctx, colorSpec)
        val ink = color ?: ctx.primaryInk
        val text = cfg.truthyText("text")
        val iconName = cfg.truthyText("icon")
        // `--disabled-color`: #464646 in HA's dark theme, #bdbdbd in its light one (color.globals.ts).
        fun fill(tint: Int?): Int {
            val base = tint ?: ctx.colorOverride("disabled-color") ?: disabledColor(ctx)
            return inkOpacity(base, 0.2f)
        }
        val size = ctx.px(buttonSize)
        val radius = (ctx.theme.vars["ha-heading-badge-border-radius"] ?: ctx.theme.vars["ha-border-radius-pill"])
            .let { dev.glassworks.engine.vitro.theme.ThemeResolver.parseDimensionDp(it, 9999f) * ctx.dp }
        val surface = GradientDrawable().apply {
            cornerRadius = radius
            setColor(fill(color))
        }
        // A flex row: from the right in a right-to-left page (#3027).
        val item = dev.glassworks.engine.vitro.ui.MirrorLinearLayout(ctx.context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            minimumWidth = size
            layoutParams = LayoutParams(WRAP_CONTENT, size)
            if (text != null) setPadding(ctx.px(8f), 0, ctx.px(8f), 0)
            clipChildren = false
            background = surface
        }
        val glyph = iconName?.let { MdiIconView(ctx.context).apply { setIcon(it, ink) } }
        if (glyph != null) {
            val iconPx = ctx.px(ctx.cssVarSize("ha-heading-badge-icon-size") ?: 16f)
            item.addView(glyph, LayoutParams(iconPx, iconPx))
        }
        val label = text?.let {
            cssText(ctx, fontSize, ink, ctx.pageWeight(PageWeight.MEDIUM)).apply {
                // The button badge's text takes the page's direction too (#3027).
                (this as? dev.glassworks.engine.vitro.ui.GeckoCutText)?.pageParagraph = true
                this.text = it
                maxLines = 1
                setPadding(ctx.px(4f), 0, ctx.px(4f), 0)
                openLineBox(ctx, this, fontSize, 1f)
            }
        }
        if (label != null) item.addView(label, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        ctx.onColors(item) {
            val tint = HaStateColor.cssColor(ctx, colorSpec)
            val next = tint ?: ctx.primaryInk
            label?.setTextColor(next)
            glyph?.tintColor = next
            surface.setColor(fill(tint))
        }
        val tap = ActionConfig.parse(cfg.actionOf("tap_action"), "none")
        val hold = ActionConfig.parse(cfg.actionOf("hold_action"), "none")
        val doubleTap = ActionConfig.doubleTap(cfg)
        if (tap.action != "none" || hold.action != "none" || doubleTap != null) {
            item.isClickable = true
            if (tap.action != "none") item.setGuardedClickListener { ctx.performAction(tap, null) }
            if (hold.action != "none") item.bindHoldAction(ctx, hold, null)
            item.bindDoubleTapAction(ctx, doubleTap, null)
            applyCardRipple(item, radius, ctx.theme.dark) { cardRipple(HaStateColor.cssColor(ctx, colorSpec) ?: ctx.secondaryInk) }
            VitroAccess.role(item, A11yRole.BUTTON)
        }
        // `.label=${config.label ?? config.text}`: a label of "" is no name, not the text.
        item.contentDescription = cfg.nullishText("label") ?: text
        return item
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (unsubs.isEmpty()) binders.forEach { unsubs += it() }
        // Subscriptions don't replay changes to badge values or visibility while the card was detached.
        refreshers.forEach { it() }
        if (checkTimed != null) {
            timedTick.setPaused(!isShown)
            runTimed()
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isAttachedToWindow && checkTimed != null) timedTick.setPaused(!isShown)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        timedTick.cancel()
        unsubs.forEach { runCatching { it() } }
        unsubs.clear()
    }

    /** A resize the activity isn't recreated for (a split screen): a badge's `screen` condition reads the new width. */
    override fun viewportChanged() = refreshers.forEach { it() }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration?) {
        super.onConfigurationChanged(newConfig)
        viewportChanged()
    }

    companion object {
        /** How often a badge's `user` condition is looked at again, and a `time` one at least. */
        private const val TIMED_CHECK_MS = 15_000L

        private fun JSONArray.indices(): List<Int> = (0 until length()).toList()

        /**
         * A heading's badges: `badges`, then the deprecated `entities` HA's `migrateHeadingCardConfig` appends to them
         * (hui-heading-card.ts, 2026.12).
         */
        fun headingBadges(raw: JSONObject): JSONArray {
            val out = JSONArray()
            for (key in listOf("badges", "entities")) {
                val arr = raw.optJSONArray(key) ?: continue
                for (i in 0 until arr.length()) out.put(arr.opt(i))
            }
            return out
        }

        /** A heading's `badges`: `{type: entity, entity, icon}` objects or bare entity ids, as `(entity, icon)`. */
        fun parseBadges(arr: JSONArray?): List<Pair<String, String?>> {
            if (arr == null) return emptyList()
            return (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i)
                val eid = o?.optString("entity", "") ?: arr.optString(i, "")
                if (eid.isEmpty() || '.' !in eid) null
                else eid to o?.text("icon")
            }
        }
    }
}

private val LITERAL_HEIGHT_DP = Regex("""^\s*(\d+(?:\.\d+)?)\s*(px|dp|rem|em)?\s*$""", RegexOption.IGNORE_CASE)

/** Parses a complete positive literal CSS length (`36px`, `2.5rem`, `40`) in dp, rejecting `calc(...)`, `%`, etc. */
private fun parseLiteralHeightDp(raw: String): Float? {
    val m = LITERAL_HEIGHT_DP.matchEntire(raw) ?: return null
    val value = m.groupValues[1].toFloatOrNull()?.takeIf { it.isFinite() && it > 0f } ?: return null
    return when (m.groupValues[2].lowercase()) {
        "rem", "em" -> value * 16f
        else -> value
    }
}

internal object HeadingCardSpec : CardSpec(
    type = "heading",
    build = { HeadingCardView(ctx, card) },
    masonry = MasonrySize.Static { 1 },
    gridDefaults = { HaGridSize(null, null) },
    gridMinimums = { HaGridSize(3, null) },
    fullHeight = true,
)

/**
 * The custom property [name] a card_mod sets on the card's own `ha-card`, else on its `:host`, as the CSS cascade picks
 * it (#3231 review): of one element's declarations `!important` beats normal, then the later one wins. A `:host` value
 * only reaches `ha-card` by inheritance, so any `ha-card` declaration of its own beats it, whatever its importance. The
 * winner's `!important` is dropped; null when neither sets it.
 */
internal fun cardModVar(raw: org.json.JSONObject, vars: Map<String, String>, name: String): String? {
    val css = ThemeResolver.cardStyle(raw, vars) ?: return null
    // Per element (0: ha-card, 1: :host): the winning value so far and whether it was !important.
    val value = arrayOfNulls<String>(2)
    val important = BooleanArray(2)
    val bang = Regex("!\\s*important\\s*$", RegexOption.IGNORE_CASE)
    ThemeResolver.forEachRule(css) { selector, text, from, until ->
        val selectors = ThemeResolver.selectorList(selector).map { it.trim() }
        val element = when {
            "ha-card" in selectors -> 0
            ":host" in selectors -> 1
            else -> return@forEachRule
        }
        for (d in ThemeResolver.splitDeclarations(text.substring(from, until))) {
            val colon = d.indexOf(':')
            if (colon <= 0 || d.substring(0, colon).trim() != "--$name") continue
            val declared = d.substring(colon + 1).trim()
            val isImportant = bang.containsMatchIn(declared)
            if (important[element] && !isImportant) continue
            value[element] = bang.replace(declared, "").trim()
            important[element] = isImportant
        }
    }
    return (value[0] ?: value[1])?.takeIf { it.isNotEmpty() }
}

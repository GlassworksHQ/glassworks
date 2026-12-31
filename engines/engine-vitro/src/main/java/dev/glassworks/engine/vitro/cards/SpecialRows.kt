/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.Layout
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaEntityName
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.model.truthy
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.NativeCut
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.GeckoUnderlineText
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.PageParagraph
import dev.glassworks.engine.vitro.ui.span
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.bindHaActions
import dev.glassworks.engine.vitro.ui.bindDoubleTapAction
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.i18n.Catalog
import dev.glassworks.ui.Inter
import org.json.JSONObject
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.FollowsViewport
import dev.glassworks.engine.vitro.ui.viewport
import dev.glassworks.engine.vitro.ui.mirrorChildren
import dev.glassworks.engine.vitro.ui.rtlByHand

private val T = Catalog("vitro")

/**
 * HA's special `entities` rows that carry no state of their own (`special-rows/hui-*-row.ts`, frontend 20261028.8):
 * `button` (and `call-service` / `perform-action`, the same row), `text`, `weblink`, `cast` and `buttons`. The entities card
 * places them like its entity rows ([EntitiesCardView]): a 40 px row, 16 px in from the card's sides, 8 px apart; a
 * `conditional` row is one of these (or an entity row) shown while its conditions hold.
 *
 * [observe] is the card's own subscription ([dev.glassworks.engine.vitro.ui.CardSurface]'s), so a row follows its
 * entity as long as the card does.
 */
internal object SpecialRows {
    /** The row view for [row], or null for a type this file doesn't draw (entity rows, dividers, sections). */
    fun build(
        ctx: VitroCardContext,
        row: EntityRowConfig,
        observe: (String, (EntityState?) -> Unit) -> Unit,
    ): View? = when (row.rowType) {
        "button" -> buttonRow(ctx, row, observe)
        "text" -> textRow(ctx, row)
        "weblink" -> weblinkRow(ctx, row)
        "cast" -> castRow(ctx, row)
        "buttons" -> buttonsRow(ctx, row, observe)
        EntityRowConfig.ERROR_ROW -> errorRow(ctx, row)
        else -> null
    }

    /**
     * A row HA can't make: `createRowElement` puts `hui-error-card` in its place, a card of its own within the
     * entities card's 16 px sides (its title for an administrator alone, as on any error card).
     */
    private fun errorRow(ctx: VitroCardContext, row: EntityRowConfig): View = FrameLayout(ctx.context).apply {
        setPadding(ctx.px(16f), 0, ctx.px(16f), 0)
        addView(HaErrorCardView(ctx, row.name.orEmpty()), FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun text(
        ctx: VitroCardContext,
        cssPx: Float,
        color: Int,
        weight: Int = Inter.REGULAR,
        view: TextView = TextView(ctx.context),
    ): TextView =
        view.apply {
            val sp = ctx.scaledSp(cssPx)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, sp)
            setTextColor(color)
            cssTypeface = VitroFonts.typeface(ctx.context, weight, sp)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

    /**
     * A row as the entities card holds it, 16 px in from the card: 40 px tall with an icon (its 8 px padding round 24),
     * else as tall as the rest of it ([showIcon]).
     */
    private fun rowLayout(ctx: VitroCardContext): IconRowLayout = IconRowLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = ctx.px(40f)
        setPadding(ctx.span(0f, 16f), 0, ctx.span(0f, 16f), 0)
    }

    /**
     * A special row whose `ha-icon` (or `ha-state-icon`) makes it as tall as it is: the icon's 8 px padding round its
     * line box ([haIconLinePx]), unrounded. Gecko stacks these rows at 40.17 px (60.25 device px at 1.5, in Roboto) or
     * 40.39 (60.58, in the glass theme's Inter), where a whole 40 put each one under the first a quarter of a px higher:
     * the device run's `entities-special-rows` had its fifth row 1.2 px high and its buttons 1.7, at every width.
     */
    internal class IconRowLayout(private val ctx: VitroCardContext) : LinearLayout(ctx.context), FractionalHeight {
        /** Whether the icon shows ([showIcon]): without one the row is as tall as the rest of it, in whole px. */
        var iconShown = true

        /** A text of the row in its font, whose metrics the icon's line box takes (`ha-icon` inherits the row's font). */
        var strut: TextView? = null

        /** The row's icon ([addIcon]), placed in its line box where Gecko puts it ([placeAt]). */
        var icon: View? = null

        /**
         * Texts that share what's left of the row equally (`hui-text-row`'s two `div { flex: 1 }`): each is cut at its
         * exact share ([GeckoCutText.exactBox]), where LinearLayout's whole px gave one of them half a px more (at 150 px
         * in the glass theme, a 46 px box kept "Ga…" where Gecko's 45.5 keeps "G…").
         */
        var halves: List<GeckoCutText> = emptyList()

        /** The cast row's last text, after the [strut]: on a narrow row the two give up room in proportion ([shareRoom]). */
        var end: TextView? = null

        /**
         * `.flex { flex: 1; justify-content: space-between }` round two items that shrink: each loses its part of what's
         * missing by its own width, the text down to its longest word, and it wraps. The box itself is never narrower than
         * the whole name and that word (its automatic minimum), so on a very narrow row both run past its end, cut there.
         */
        private fun shareRoom(free: Int, name: TextView, text: TextView) {
            fun width(v: TextView, s: CharSequence = v.text) = Layout.getDesiredWidth(s, v.paint)
            val named = width(name)
            val wide = width(text)
            val longest = text.text.split(' ').maxOf { width(text, it) }
            val room = kotlin.math.max(free.toFloat(), named + longest)
            val missing = named + wide - room
            val share = if (missing <= 0f) wide else (wide - missing * wide / (named + wide)).coerceAtLeast(longest)
            text.layoutParams.width = kotlin.math.ceil(share).toInt()
            name.layoutParams.width = kotlin.math.max(0, room.roundToInt() - text.layoutParams.width)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val name = strut
            val last = end
            if (name != null && last != null && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
                val lp = icon?.layoutParams as? LayoutParams
                val before = if (lp == null) 0 else lp.leftMargin + lp.rightMargin + lp.width
                shareRoom(MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight - before, name, last)
            }
            if (halves.isNotEmpty() && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
                var rest = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).toFloat()
                for (i in 0 until childCount) {
                    val c = getChildAt(i)
                    if (c.visibility == GONE || c in halves) continue
                    val lp = c.layoutParams as LayoutParams
                    rest -= lp.leftMargin + lp.rightMargin + kotlin.math.max(0, lp.width)
                }
                val share = (rest / halves.size).coerceAtLeast(0f)
                for (h in halves) h.exactBox = (share - h.compoundPaddingLeft - h.compoundPaddingRight).coerceAtLeast(0f)
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            mirrorChildren(this)
        }

        override fun fractionalHeight(): Float {
            val exact = exactHeight() ?: return measuredHeight.toFloat()
            return if (kotlin.math.abs(exact - measuredHeight) < 1f) exact else measuredHeight.toFloat()
        }

        private fun exactHeight(): Float? = exactHeightAu()?.let { it.toFloat() / GeckoSnap.perPx(ctx.dp) }

        /** The icon's box in app units: its 8 px padding round its line box ([haIconLineAu]). */
        private fun iconAu(paint: android.graphics.Paint): Int = GeckoSnap.au(16f * ctx.dp, ctx.dp) + lineAuOf(parts(paint))

        /** The row's height in app units: its icon's box, or the lines of its [end] where those are taller. */
        private fun exactHeightAu(): Int? {
            val paint = strut?.paint ?: return null
            val lines = end?.let { GeckoSnap.lineAu(it.paint, ctx.dp) * it.lineCount.coerceAtLeast(1) }
            return if (iconShown) kotlin.math.max(iconAu(paint), lines ?: 0) else lines
        }

        /** [haIconParts] for the strut's font as it was last read: the column reads it several times a pass. */
        private var partsKey: Triple<android.graphics.Typeface?, Float, Float>? = null
        private var partsCache: IntArray? = null

        /** How many times the row worked out [haIconParts] (tests): once for each font, size and density it met. */
        internal var partsComputed = 0
            private set

        private fun parts(paint: android.graphics.Paint): IntArray {
            val key = Triple(paint.typeface, paint.textSize, ctx.dp)
            partsCache?.let { if (key == partsKey) return it }
            partsComputed++
            return haIconParts(paint, ctx.dp).also { partsKey = key; partsCache = it }
        }

        /**
         * What's in the row, where Gecko puts it from the row's unrounded top ([exactTop], in the column's px; [top] is
         * where the row was laid out), in app units ([GeckoSnap]). The row is a flex row whose items are centered: a text
         * on the card's 1.6 line, centered, its baseline snapped to the nearest device px (37.775 px into an Inter row,
         * 37.0 into a Roboto one); a button box and the icon's 8 px padding box snap to the nearest px, and a button's
         * label lies on the name's baseline (the device run's `entities-special-rows-theme-primary`: "Run" and "Hall
         * Lamp" both 115.975 px down, their baselines on one px, where the label Android centers in its pill was a px
         * higher). Centering in the rounded row put the text of the second row and the next a px high (the device run's
         * `entities-special-rows`, its glyphs' ink 192 against 193 px; the glass theme's in four rows of five).
         */
        override fun placeAt(exactTop: Float, top: Int) {
            val h = exactHeightAu() ?: return
            if (fractionalHeight() != exactHeight()) return
            val dp = ctx.dp
            val rowAu = GeckoSnap.au(exactTop, dp)
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                if (c.visibility == GONE || c.height == 0) continue
                if (c is TextView && c.lineCount <= 1) {
                    val baseline = GeckoSnap.centeredBaseline(rowAu, h, GeckoSnap.lineAu(c.paint, dp), c.paint, dp) - top
                    if (c.background != null) {
                        c.offsetTopAndBottom(GeckoSnap.snap(rowAu + (h - GeckoSnap.au(c.height.toFloat(), dp)) / 2, dp) - top - c.top)
                    }
                    c.baselineAt(baseline)
                    continue
                }
                val want = if (c === icon) {
                    val paint = strut?.paint ?: continue
                    GeckoSnap.snap(rowAu + (h - iconAu(paint)) / 2 + GeckoSnap.au(8f * dp, dp) + offsetAuOf(parts(paint)), dp) - top
                } else {
                    GeckoSnap.snap(rowAu + (h - GeckoSnap.au(c.height.toFloat(), dp)) / 2, dp) - top
                }
                c.offsetTopAndBottom(want - c.top)
            }
        }
    }

    /**
     * Gecko's strut and icon, as [haIconLineAu] lays them out: how far each reaches above and below the baseline, app
     * units. `vertical-align: middle` puts the icon's top `(xHeight + height) / 2` over the baseline (`nsLineLayout`,
     * integer division), the x-height rounded to app units as `nsFontMetrics` rounds it.
     */
    private fun haIconParts(paint: android.graphics.Paint, dp: Float, line: Int = GeckoSnap.lineAu(paint, dp), iconCss: Float = 24f): IntArray {
        val strutAbove = GeckoSnap.baselineInLine(paint, line, dp)
        val x = android.graphics.Path().also { paint.getTextPath("x", 0, 1, 0f, 0f, it) }
        val bounds = android.graphics.RectF().also { x.computeBounds(it, true) }
        val xHeight = GeckoSnap.au(bounds.height(), dp)
        val icon = GeckoSnap.au(iconCss * dp, dp)
        val iconAbove = (xHeight + icon) / 2
        return intArrayOf(strutAbove, line - strutAbove, iconAbove, icon - iconAbove)
    }

    /**
     * The height of `ha-icon`'s line box in app units, as GeckoView lays it out: `ha-icon` is a block (a flex item of
     * the row) whose one line holds `ha-svg-icon`, a 24 px `inline-flex` box with `vertical-align: middle`, on the strut
     * of the row's font at HA's 1.6 line height. Middle puts the icon's center half the font's x-height above the
     * baseline; the strut reaches its ascent and half its leading above it, with the ascent and descent in whole device
     * px as Gecko rounds a font's metrics ([GeckoSnap.baselineInLine]). The line box is what reaches furthest each way:
     * in Roboto 14 px at 1.5 the strut's top (952 app units, 23.8 px, above the baseline) and the icon's bottom (498,
     * 12.45 px, below), 36.25 px; in Inter 972 and 491, 36.575 px. Both are what the device run measured (rows 40.17 and
     * 40.3833 CSS px apart).
     */
    internal fun haIconLineAu(paint: android.graphics.Paint, dp: Float): Int = lineAuOf(haIconParts(paint, dp))

    /** [haIconLineAu] from [haIconParts]' answer. */
    private fun lineAuOf(parts: IntArray): Int {
        val (strutAbove, strutBelow, iconAbove, iconBelow) = parts
        return kotlin.math.max(strutAbove, iconAbove) + kotlin.math.max(strutBelow, iconBelow)
    }

    /** [haIconLineAu] in device px. */
    internal fun haIconLinePx(paint: android.graphics.Paint, dp: Float): Float = haIconLineAu(paint, dp).toFloat() / GeckoSnap.perPx(dp)

    /**
     * state-badge.ts centers ha-state-icon's line inside 40 CSS px. Its inline SVG sits a little below the
     * line's top (ha-svg-icon.ts, vertical-align: middle). Keep both steps in app units until the row places it.
     */
    internal fun badgeIconInsetAu(paint: android.graphics.Paint, dp: Float): Int = iconInsetAu(paint, dp, 40f)

    /**
     * How far the svg of an `ha-icon` as tall as its box ([iconCss]) sits under the box's top, app units: the icon's line, on
     * a strut line of [line] app units, starts there and overflows the box at its bottom.
     */
    internal fun iconOverflowAu(paint: android.graphics.Paint, dp: Float, line: Int, iconCss: Float): Int =
        offsetAuOf(haIconParts(paint, dp, line, iconCss))

    /**
     * How far the svg of an `ha-icon` centred in a box [boxCss] CSS px tall sits under the box's top, app units: the
     * box centres the icon's line ([haIconLineAu]), the svg sits where the line's strut puts it ([offsetAuOf]), both
     * halved and summed in integer app units as Gecko lays them out. [line] is the strut's line height, app units,
     * and [iconCss] the svg's size.
     */
    internal fun iconInsetAu(paint: android.graphics.Paint, dp: Float, boxCss: Float, line: Int = GeckoSnap.lineAu(paint, dp), iconCss: Float = 24f): Int {
        val parts = haIconParts(paint, dp, line, iconCss)
        return (GeckoSnap.au(boxCss * dp, dp) - lineAuOf(parts)) / 2 + offsetAuOf(parts)
    }

    /** Device pixel offset of the inline SVG when its parent specifies a CSS line height. */
    internal fun inlineIconTop(paint: android.graphics.Paint, dp: Float, lineCss: Float): Int {
        val line = GeckoSnap.au(lineCss * dp, dp)
        return GeckoSnap.snap(offsetAuOf(haIconParts(paint, dp, line)), dp)
    }

    /** How far below the top of `ha-icon`'s line box ([haIconLineAu]) the icon starts, app units. */
    private fun offsetAuOf(parts: IntArray): Int {
        val (strutAbove, _, iconAbove, _) = parts
        return kotlin.math.max(strutAbove, iconAbove) - iconAbove
    }

    /** `ha-icon { padding: 8px; color: var(--state-icon-color) }` and the 16 px margin of what follows it. */
    private fun addIcon(ctx: VitroCardContext, parent: LinearLayout): MdiIconView {
        val icon = MdiIconView(ctx.context)
        ctx.onColors(icon) { icon.tintColor = ctx.iconInk }
        parent.addView(icon, LinearLayout.LayoutParams(ctx.span(24f, 48f), ctx.span(24f, 48f)).apply {
            marginStart = ctx.span(16f, 24f); marginEnd = ctx.span(48f, 72f)
        })
        (parent as? IconRowLayout)?.icon = icon
        return icon
    }

    /**
     * Shows the row's icon, or leaves what HA leaves without one. `ha-icon` (and `ha-state-icon`) with no icon draws
     * nothing, so all that's left of it is its 8 px padding: a 16 px box, the name 32 px in instead of 56, and the row
     * only as tall as [bareHeight], its text's line box or its button (parity cases s-row-text-*,
     * s-row-call-service-*, #1041).
     */
    private fun showIcon(ctx: VitroCardContext, row: LinearLayout, icon: View, shown: Boolean, bareHeight: Int) {
        val side = if (shown) ctx.span(24f, 48f) else 0
        val lp = icon.layoutParams as LinearLayout.LayoutParams
        if (lp.width != side || lp.height != side) {
            lp.width = side
            lp.height = side
            // The gap starts where the icon ends: at 48 px, or at 24 without one.
            lp.marginEnd = if (shown) ctx.span(48f, 72f) else ctx.span(24f, 48f)
            icon.layoutParams = lp
        }
        icon.visibility = if (shown) View.VISIBLE else View.INVISIBLE
        row.minimumHeight = if (shown) ctx.px(40f) else bareHeight
        (row as? IconRowLayout)?.iconShown = shown
    }

    /**
     * `hui-button-row`: the entity's icon (or the row's), the name, and at the end HA's small filled button
     * (`ha-button size="s"`: 32 px, 12 px in a 1 px border, a 14 px medium label) with `action_name`, else "Run". Only the button
     * acts: its tap runs `tap_action` (toggle for HA's toggle domains, else more-info), a hold `hold_action`, a double
     * tap `double_tap_action`.
     */
    private fun buttonRow(ctx: VitroCardContext, row: EntityRowConfig, observe: (String, (EntityState?) -> Unit) -> Unit): View {
        val layout = rowLayout(ctx)
        val icon = addIcon(ctx, layout)
        // `.flex div`: cut at its own box, without a lone ellipsis, as GeckoView draws it ([CutNameText]). `.flex`
        // spaces the name and the button with `justify-content: space-between` and no margin, so the name's box
        // runs to the button's edge.
        val body = ctx.pageSize(PageSize.M)
        val name = text(ctx, body, ctx.cardInk, view = CutNameText(ctx.context).apply { pageParagraph = true })
        ctx.onColors(name) { name.setTextColor(ctx.cardInk) }
        layout.addView(name, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        layout.strut = name
        // `action_name ? action_name : localize(…run)`: a truthy check, so a key left empty (JSON null) is "Run" too.
        val label = row.raw?.truthyText("action_name") ?: haUi("ui.card.service.run", "Run")
        val button = text(ctx, body, onPrimary(ctx), ctx.pageWeight(PageWeight.MEDIUM)).apply {
            text = label
            gravity = Gravity.CENTER
            // Web Awesome's `.button` (frontend 20261125.1, hui-button-row.ts:77-90, ha-button.ts:98-105): 12 px in
            // (`size="s"`) inside a transparent border of `--wa-form-control-border-width` (wa.globals.ts:46, 24;
            // core.globals.ts:6: 1 px), its fill painted under the border, so the pill is the label + 26 px wide.
            // GeckoView lays the border out in whole device px ([CardSurface.borderPx]): 1 px a side at 1.5, where
            // the 12 px alone drew every pill 1 px narrower than HA's (parity cases s-row-button-*,
            // s-row-call-service-*, s-row-perform-action-*, at every width).
            val p = ctx.px(12f) + CardSurface.borderPx(1f, ctx.dp)
            setPadding(p, 0, p, 0)
            background = GradientDrawable().apply {
                cornerRadius = 999f * ctx.dp
                setColor(fillPrimary(ctx))
            }
            isClickable = true
            applyHaRipple(this, 999f, ctx.theme.dark)
            VitroAccess.role(this, A11yRole.BUTTON)
        }
        ctx.onColors(button) {
            button.setTextColor(onPrimary(ctx))
            (button.background as GradientDrawable).setColor(fillPrimary(ctx))
        }
        layout.addView(button, LinearLayout.LayoutParams(WRAP_CONTENT, ctx.px(32f)))
        val entity = row.entity.ifEmpty { null }
        val tap = row.tapAction ?: ActionConfig("more-info")
        button.setGuardedClickListener { ctx.performAction(tap, entity) }
        button.bindHoldAction(ctx, row.holdAction ?: ActionConfig("more-info"), entity)
        button.bindDoubleTapAction(ctx, row.doubleTapAction, entity)
        var iconBox: Boolean? = null
        var drawn = false
        fun render(s: EntityState?) {
            // hui-button-row's `hass` isn't reactive, so once HA has rendered the row, nothing makes it render again:
            // an entity that goes after that leaves the row as it was drawn, icon and name included (parity case
            // t-row-button-added-to-removed). Until the store has answered the row is still being drawn ([answered]).
            if (drawn && s == null && entity != null && ctx.store.isMissing(entity)) return
            // hui-button-row names an entity-less row by its `name`; with an entity, HA's entity name.
            name.text = row.nameFor(s) ?: s?.displayName ?: entity.orEmpty()
            // ha-state-icon: the row's icon, else its entity's; with neither (no entity, or one HA doesn't have), none.
            // hui-button-row's `hass` isn't a reactive property, so HA lays the row out once, from the state at its
            // first render: an entity that appears later doesn't grow it (parity case t-row-button-removed-to-added).
            // That first render is one with HA's states: until the store has answered for the entity (its state, or
            // HA saying it has none), the row is laid out as it stands but not locked, so a snapshot that lands after
            // the build's wait still gives an existing entity its icon (HeyDeer on #1105).
            val iconName = row.icon ?: s?.let { MdiIcons.resolveIconName(null, it) }
            val answered = row.icon != null || entity == null || s != null || ctx.store.isMissing(entity)
            val boxed = iconBox ?: (iconName != null).also {
                if (answered) iconBox = it
                showIcon(ctx, layout, icon, it, ctx.px(32f))
            }
            icon.visibility = if (boxed && iconName != null) View.VISIBLE else View.INVISIBLE
            if (boxed) iconName?.let { icon.setIcon(it, ctx.iconInk) }
            button.contentDescription = "$label ${name.text}".trim()
            if (answered) drawn = true
        }
        if (entity != null) observe(entity, ::render) else render(null)
        return layout
    }

    /** `text-align: end` on one line: only for a text that fits. One that's cut begins where its box does (#4482). */
    @SuppressLint("ViewConstructor")
    private class EndText(ctx: VitroCardContext) : GeckoCutText(ctx.context) {
        private var cut = false

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // As the text itself is cut: at its exact share of the row, half a px less than its view can have.
            val box = exactBox ?: (MeasureSpec.getSize(widthMeasureSpec) - compoundPaddingLeft - compoundPaddingRight).toFloat()
            val now = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED && NativeCut.keep(text, paint, box) != GeckoTextCut.WHOLE
            if (now != cut) {
                cut = now
                gravity = if (now) Gravity.START else Gravity.END
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    /** `hui-text-row`: the icon, then the name and the text sharing the rest equally, the text at the end. */
    private fun textRow(ctx: VitroCardContext, row: EntityRowConfig): View {
        val layout = rowLayout(ctx)
        val icon = addIcon(ctx, layout)
        row.icon?.let { icon.setIcon(it, ctx.iconInk) }
        val body = ctx.pageSize(PageSize.M)
        // Without an icon the row is the text's line box: --ha-font-size-m on HA's 1.6 line height.
        showIcon(ctx, layout, icon, row.icon != null, (ctx.pageCssPx(PageSize.M) * 1.6f * ctx.dp).roundToInt())
        // Both are `div { flex: 1; white-space: nowrap; overflow: hidden; text-overflow: ellipsis }`, cut by Android's
        // own ellipsis ([GeckoCutText]): Gecko's advances for "Bins go out tonight" overrun the text's 176 px box at
        // 324 px by a fraction where Android's fit it, so HA shows "Bins go out tonig…" and Vitro the whole sentence
        // (s-row-text-icon-mdi-lamp), within the device gate's slack.
        val name = GeckoCutText(ctx.context)
        text(ctx, body, ctx.cardInk, view = name).text = row.name
        ctx.onColors(name) { name.setTextColor(ctx.cardInk) }
        layout.addView(name, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        layout.strut = name
        val value = EndText(ctx)
        text(ctx, body, ctx.cardInk, view = value).apply {
            text = row.raw?.optString("text", "").orEmpty()
            gravity = Gravity.END
        }
        ctx.onColors(value) { value.setTextColor(ctx.cardInk) }
        layout.addView(value, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        layout.halves = listOf(name, value)
        for (half in layout.halves) half.pageParagraph = true
        return layout
    }

    /**
     * `hui-weblink-row`: a link (its `name`, else the URL, in `--primary-color` and underlined, as a link's text is)
     * after its icon (`mdi:link` by default). The panel handles even `new_tab` via its usual URL policy.
     * Downloads use the camera snapshot notice because saved files would outlive an HA logout.
     */
    private fun weblinkRow(ctx: VitroCardContext, row: EntityRowConfig): View {
        val layout = rowLayout(ctx).apply {
            isClickable = true
            applyHaRipple(this, 4f * ctx.dp, ctx.theme.dark)
        }
        val icon = addIcon(ctx, layout)
        // No icon only for a key left empty (`icon:`), which replaces HA's default ([EntityRowConfig]'s weblink): an
        // empty ha-icon, and the row as tall as its text's line box, as hui-text-row's (s-row-weblink-icon-null).
        row.icon?.let { icon.setIcon(it, ctx.iconInk) }
        showIcon(ctx, layout, icon, row.icon != null, (ctx.pageCssPx(PageSize.M) * 1.6f * ctx.dp).roundToInt())
        // A link's underline as GeckoView draws it: a crisp pixel that skips the descenders ([GeckoUnderline]).
        fun linkInk() = ctx.colorOverride("primary-color") ?: ctx.theme.primaryColor
        val name = text(ctx, ctx.pageSize(PageSize.M), linkInk(), view = GeckoUnderlineText(ctx.context).apply { underlineAll = true; transformationMethod = PageParagraph }).apply {
            text = row.name
        }
        layout.addView(name, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        layout.strut = name
        ctx.onColors(name) { name.setTextColor(linkInk()) }
        val url = row.raw?.optString("url", "").orEmpty()
        val download = row.raw?.opt("download") == true
        layout.setGuardedClickListener {
            if (download) ctx.showToast(HaToast.unsupported())
            else ctx.performAction(ActionConfig("url", urlPath = url), null)
        }
        // An empty name (`name: ""`) draws no text; the link is still named, by its address.
        VitroAccess.role(layout, A11yRole.BUTTON, label = row.name?.ifEmpty { null } ?: url)
        return layout
    }

    /**
     * `hui-cast-row`: sends a dashboard to a Google Cast device from a browser that can. The panel's own (GeckoView) can't,
     * and Google's script tells HA's page so ("No cast extension found"), so all the row ever shows there is its icon, its
     * name and why, in HA's own English (HA doesn't translate this row, so neither does the catalog). A page over plain http says so first.
     * `hide_if_unavailable` hides the row, whose box stays in the card's column: no height, and its 8 px gap.
     */
    private fun castRow(ctx: VitroCardContext, row: EntityRowConfig): View {
        if (truthy(row.raw?.opt("hide_if_unavailable"))) return FrameLayout(ctx.context)
        val layout = rowLayout(ctx)
        val icon = addIcon(ctx, layout)
        row.icon?.let { icon.setIcon(it, ctx.iconInk) }
        val body = ctx.pageSize(PageSize.M)
        val line = ctx.pageCssPx(PageSize.M) * 1.6f * ctx.dp
        showIcon(ctx, layout, icon, row.icon != null, line.roundToInt())
        val name = GeckoCutText(ctx.context).apply { pageParagraph = true }
        text(ctx, body, ctx.cardInk, view = name).text = row.name
        ctx.onColors(name) { name.setTextColor(ctx.cardInk) }
        layout.addView(name, LinearLayout.LayoutParams(0, WRAP_CONTENT))
        layout.strut = name
        val why = text(ctx, body, ctx.cardInk).apply {
            maxLines = Int.MAX_VALUE
            ellipsize = null
            gravity = if (rtlByHand(layout)) Gravity.RIGHT else Gravity.LEFT
            // Two lines where the row is narrow, 1.6 em apart as the card's text is.
            val above = paint.fontMetrics.let { CssLineBoxSpan.geckoAbove(-it.ascent, it.descent, textSize, line) }
            text = android.text.SpannableString(castMessage(ctx.haBase)).apply {
                setSpan(CssLineBoxSpan(emptyList(), CssLineBoxSpan.Run(0, 0, above, line - above), cumulative = true, snapsBaselines = true), 0, length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            }
        }
        ctx.onColors(why) { why.setTextColor(ctx.cardInk) }
        layout.addView(why, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        layout.end = why
        return layout
    }

    /** `location.protocol === "http:" && location.hostname !== "localhost"`, of the page HA's own frontend would be at. */
    internal fun castMessage(haBase: String): String {
        val page = android.net.Uri.parse(haBase)
        val plain = page.scheme.equals("http", ignoreCase = true) && !page.host.equals("localhost", ignoreCase = true)
        return if (plain) T("vitro.cast.requires_https") else T("vitro.cast.unavailable")
    }

    /**
     * `hui-buttons-row` (`hui-buttons-base`): one filled assist chip per entity (32 px, 16 px radius, 15% of the text
     * color), its 18 px state badge in the state color (else `--secondary-text-color`) and its 12.25 px name, 8 px apart in a
     * box 12 px in and 8 px from the row's edges. They wrap, except on a panel at most 450 px wide or 500 px tall,
     * where they scroll sideways in one line. Each chip runs its own actions: a tap toggles HA's toggle domains (else
     * more-info), a hold opens more-info.
     */
    private fun buttonsRow(ctx: VitroCardContext, row: EntityRowConfig, observe: (String, (EntityState?) -> Unit) -> Unit): View =
        // 16 px of the card's content padding, then the chip set's 12 px; 8 px above and below.
        buttonsBase(ctx, row.buttons, observe, side = 16f + 12f, top = 8f, bottom = 8f)

    /** `hui-buttons-base`: [buttons]' chips, [side] px in from the edges, [top] and [bottom] px from the ends. */
    internal fun buttonsBase(
        ctx: VitroCardContext,
        buttons: List<JSONObject>,
        observe: (String, (EntityState?) -> Unit) -> Unit,
        side: Float,
        top: Float,
        bottom: Float,
    ): View = ChipsRow(ctx, buttons.map { chip(ctx, it, observe) }, side, top, bottom)

    /**
     * The buttons row in the card's column ([FractionalColumn]): its top is where the rows above it leave it, unrounded,
     * and so is its height. A line that scrolls has its paddings, [top] and [bottom] CSS px, round the scroller. Each
     * chip's label is centered on its 1.25rem line in the 32 px chip, its baseline snapped from there ([GeckoSnap]): the
     * device run's `entities-special-rows-theme-primary` has the row 460.5 px down, its labels' baselines at 503.5, drawn
     * at 504, where Android's centering in the chip put them on 503.
     */
    private class ChipsRow(
        private val ctx: VitroCardContext, private val chips: List<ButtonChip>, private val side: Float,
        private val top: Float, private val bottom: Float,
    ) : FrameLayout(ctx.context), FractionalHeight, FollowsViewport {
        private val lines = ChipLines(ctx, chips, !ctx.viewport.phoneSized, side, top, bottom)

        init {
            mount()
        }

        override fun viewportChanged() {
            val wrap = !ctx.viewport.phoneSized
            if (wrap == lines.wraps) return
            (lines.parent as ViewGroup).removeView(lines)
            removeAllViews()
            lines.wraps = wrap
            mount()
        }

        private fun mount() {
            val box = if (lines.wraps) {
                setPadding(0, 0, 0, 0)
                lines
            } else {
                setPadding(ctx.px(side), ctx.px(top), ctx.px(side), ctx.px(bottom))
                scroller()
            }
            addView(box, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }

        private fun scroller() =
            HorizontalScrollView(ctx.context).apply {
                isHorizontalScrollBarEnabled = false
                // It starts at its right end in a right-to-left page.
                if (rtlByHand(this)) {
                    isFillViewport = true
                    addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                        override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                            if (lines.width == 0) return
                            removeOnLayoutChangeListener(this)
                            scrollTo(lines.width, 0)
                        }
                    })
                }
                addView(lines, ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            }

        private val insetTop get() = if (lines.wraps) 0f else top

        override fun fractionalHeight(): Float =
            (lines.exactHeightPx + if (lines.wraps) 0f else (top + bottom) * ctx.dp).toFloat()

        // As tall as its rows, whatever the card has room for.
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))

        override fun placeAt(exactTop: Float, top: Int) {
            val dp = ctx.dp
            for (chip in chips) {
                val label = chip.label
                if (label.visibility != VISIBLE || chip.height == 0) continue
                // `.label`'s line: 1.25rem for its 0.875rem text.
                val line = Math.round(label.paint.textSize * (17.5f / 12.25f) * GeckoSnap.perPx(dp))
                val chipTop = exactTop + insetTop * dp + chip.exactTopPx.toFloat()
                val baseline = GeckoSnap.centeredBaseline(GeckoSnap.au(chipTop, dp), GeckoSnap.au(32f * dp, dp), line, label.paint, dp)
                label.baselineAt(baseline - top - GeckoSnap.topIn(chip, this))
            }
        }
    }

    private fun chip(ctx: VitroCardContext, conf: JSONObject, observe: (String, (EntityState?) -> Unit) -> Unit): ButtonChip {
        val entity = conf.optString("entity", "").ifEmpty { null }
        val showIcon = conf.opt("show_icon") != false
        val icon = MdiIconView(ctx.context)
        // `.label`: 0.875rem (ha-chip-base.ts:408; fixed rem, ignores --ha-font-size-m / -scale) on a 1.25rem line.
        val modern = HaRelease.has(HaChange.ASSIST_CHIP_LABEL_COLOR, ctx.haConfig())
        fun labelInk() = if (modern) ctx.componentInk("ha-assist-chip-label-text-color") ?: ctx.primaryInk
            else ctx.componentInk("md-assist-chip-label-text-color") ?: ctx.componentInk("md-sys-color-on-surface") ?: ctx.primaryInk
        fun fill() = ctx.componentInk("ha-assist-chip-filled-container-color") ?: ctx.theme.primaryTextColor.let {
            // The default fill is computed at the root from --rgb-primary-text-color.
            Color.argb((0.15f * 255).roundToInt(), Color.red(it), Color.green(it), Color.blue(it))
        }
        val label = text(ctx, ctx.fixedTextSize(12.25f), labelInk(), view = GeckoCutText(ctx.context).apply { pageParagraph = true }).apply { setLineSpacing(0f, 1f) }
        val surface = GradientDrawable().apply { cornerRadius = 16f * ctx.dp; setColor(fill()) }
        val chip = ButtonChip(ctx, icon.takeIf { showIcon }, label).apply {
            background = surface
            isClickable = true
            applyHaRipple(this, 16f * ctx.dp, ctx.theme.dark)
        }
        chip.bindHaActions(ctx, conf, entity, defaultTap = ActionConfig.defaultTap(entity), defaultHold = "more-info")
        VitroAccess.role(chip, A11yRole.BUTTON)
        val overrideIcon = (conf.opt("icon") as? String)?.ifEmpty { null }
        val overrideImage = (conf.opt("image") as? String)?.ifEmpty { null }
        val nameSpec = conf.opt("name")
        val showName = conf.opt("show_name")
        fun drawIcon(s: EntityState?) {
            // state-badge with neither a state nor an override icon or image: `.missing`, `mdi:alert` in #fce588.
            if (showIcon && s == null && entity != null && ctx.store.isMissing(entity) && overrideIcon == null && overrideImage == null) {
                icon.setIcon("mdi:alert", MISSING_BADGE)
                return
            }
            if (showIcon) {
                // state-badge with `stateColor`: `stateColorCss`, then `rgb_color`, then the climate's `hvac_action`,
                // under the brightness filter (a dimmed light's icon is darker); where the state gives no color
                // (`--state-inactive-color: initial`), the `--secondary-text-color` hui-buttons-base sets on the badge.
                val color = stateColorBrightness(s, HaStateColor.icon(ctx, s, hvacOverRgb = true, iconColor = ctx.secondaryInk))
                icon.setIcon(MdiIcons.resolveIconName(overrideIcon, s), color)
            }
        }
        fun render(s: EntityState?) {
            val structured = HaEntityName.isStructured(nameSpec)
            val explicitEmpty = nameSpec is String && nameSpec.isEmpty() && HaRelease.has(HaChange.DEFAULT_NAME_FROM_REGISTRY, ctx.haConfig())
            val configName = when {
                structured -> HaEntityName.format(nameSpec, entity, s?.friendlyName)
                explicitEmpty -> ""
                else -> conf.optString("name", "").ifEmpty { null }
            }
            // `(show_name && stateObj) || (name && show_name !== false)`: HA's entity name, else the configured name.
            // In JS `""` is falsy in the condition, while `formatEntityName(stateObj, "")` returns `""` from 2026.11.
            val named = (showName == true && s != null) || (!configName.isNullOrEmpty() && showName != false)
            val text = if (!named) "" else s?.let { configName ?: it.displayName } ?: configName.orEmpty()
            // The label's span is there with no text too: the chip's 8 px icon-label gap stays (an icon-only chip is
            // 8 + 18 + 8 + 16 px wide, parity cases s-row-buttons-*, #1051).
            label.text = text
            chip.contentDescription = text.ifEmpty { s?.displayName ?: entity }
            if (showIcon && entity != null) {
                // state-badge.ts needs a state even for an explicit image. An empty image suppresses the portrait.
                val picture = when {
                    s == null -> null
                    conf.has("image") -> overrideImage
                    overrideIcon != null -> null
                    else -> StateBadgeImage.badgePictureUrl(s)
                }
                chip.setPicture(picture, entity)
            }
            drawIcon(s)
        }
        ctx.onColors(chip) {
            label.setTextColor(labelInk())
            surface.setColor(fill())
            drawIcon(entity?.let { ctx.store[it] })
        }
        if (entity != null) observe(entity, ::render) else render(null)
        return chip
    }

    /** state-badge's `.missing` color. */
    const val MISSING_BADGE = 0xFFFCE588.toInt()

    /** `--ha-color-fill-primary-normal-resting`: a filled button's background. */
    private fun fillPrimary(ctx: VitroCardContext): Int =
        ctx.livePaint("ha-color-fill-primary-normal-resting")

    /** `--ha-color-on-primary-normal`: a filled button's label. */
    private fun onPrimary(ctx: VitroCardContext): Int =
        ctx.colorOverride("ha-color-on-primary-normal") ?: ctx.theme.color("ha-color-on-primary-normal")
}

/**
 * A row's one-line name that GeckoView cuts at its own box (`overflow: hidden; text-overflow: ellipsis`), where
 * GeckoView cuts it ([GeckoCutText]): drawn without the ellipsis, cut, when the box is too narrow for its first letter
 * and the ellipsis, as GeckoView drops a marker that would leave no character before it.
 */
internal class CutNameText(context: android.content.Context) : GeckoCutText(context) {
    // A card's line: in a right-to-left page its paragraph reads from the right, whatever its first letter.
    init { pageParagraph = true }

    /** How often it measured, for tests. */
    var measures = 0
        private set

    /** Its column measures it again: a new text or box can change the cut without asking for a layout ([LinesRound]). */
    private fun touch() { (parent as? TileLabelColumn)?.untouched = false }

    override fun requestLayout() { touch(); super.requestLayout() }
    override fun forceLayout() { touch(); super.forceLayout() }
    override fun placeExactBox(box: Float) { if (box != exactBox) touch(); super.placeExactBox(box) }
    override fun onTextChanged(text: CharSequence?, start: Int, lengthBefore: Int, lengthAfter: Int) {
        touch()
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
    }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        touch()
        measures++
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

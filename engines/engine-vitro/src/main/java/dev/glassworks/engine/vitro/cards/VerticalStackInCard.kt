/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactStackColumn
import dev.glassworks.engine.vitro.ui.ExactTextBlock
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.SpillTouch
import dev.glassworks.engine.vitro.ui.SpillsPastEdges
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.styleVars

/**
 * Native `custom:vertical-stack-in-card`, after vertical-stack-in-card 1.1.4 (`vertical-stack-in-card.js` at v1.1.4,
 * cited by line below). Unlike stack-in-card ([StackInCardView]) it keeps each card's own fill and rounding, and only
 * takes off their shadow and border, with no gap between the cards:
 *
 * - One `ha-card` (`overflow: visible`) whose `header` is the `title` (ha-card's `h1.card-header`), holding a flex
 *   `div` of the cards with no gap (l. 152-167).
 * - Vertical (the default): a column, each card at its own height (`flex: 0 0 auto`, l. 177-184). A card's
 *   `grid_options.rows` makes it `flex: rows rows 0` instead, which in a column of auto height still comes out at the
 *   card's own height (every item's size is at least its content, and the column is exactly the sum of those), so
 *   it's drawn the same.
 * - `horizontal: true`: a row, each card's width in proportion to its `grid_options.columns` (1 without one,
 *   `flex: cols cols 0; min-width: 0`, l. 169-176), stretched to the tallest card's height (the row's
 *   `align-items: stretch` and the cards' own `height: 100%`).
 * - Each card's `ha-card` gets `box-shadow: none; border: none` inline (`_styleCard`, l. 229-278): the card keeps its
 *   fill and corners. HA's own stacks and grid inside it keep their cards as they are, borders and gap ([styleCard]).
 *
 * The cards are built without HA's `hui-card` (`helpers.createCardElement`, l. 199-218), so a card's `visibility` isn't
 * read; native-options.json sends such a config, and the cards Vitro builds a different way, to the fallback.
 *
 * Vertical, it reports its exact height ([ExactHeight], #2475): its title's line box and its cards' exact heights. The
 * nested parity case is 397.2 px at 1.5x in GeckoView, where whole px give 397.
 */
class VerticalStackInCardView(
    ctx: VitroCardContext,
    private val config: CardConfig,
    build: CardBuilder,
) : CardSurface(ctx), ExactHeight {
    private val horizontal = config.raw.optBoolean("horizontal", false)

    /** The built child cards, in order. */
    val children: List<View>

    // `card.style.overflow = 'visible'` (l. 155): a child that paints past its slot isn't clipped by the stack.
    private val column = ExactStackColumn(ctx.context).apply { clipChildren = false; clipToPadding = false }
    private val content: LinearLayout = (if (horizontal) ExactRow(ctx.context) else ExactStackColumn(ctx.context)).apply {
        clipChildren = false
        clipToPadding = false
    }
    private val spillTouch = SpillTouch(content)
    private var selfSpills = false
    private var slotSpills = false

    /** The card's exact height: its column's ([ExactStackColumn]) and the card's own insets around it. */
    override val exactHeightPx: Float
        get() = (ExactHeight.of(column, column.measuredHeight) + measuredHeight - column.measuredHeight).toFloat()

    override val mainHeightPx: Int
        get() = ExactHeight.mainOf(column, column.measuredHeight).let { if (it == column.measuredHeight) -1 else it + measuredHeight - column.measuredHeight }

    init {
        // `card.style.overflow = 'visible'` (vertical-stack-in-card.js:155): children taller than a fixed slot spill
        // past the card's border rather than being clipped by the surface or a hardware layer.
        contentSpills = true
        config.title?.takeIf { it.isNotEmpty() }?.let { title ->
            // `card.header = config.title` (l. 154): ha-card's `h1.card-header` (frontend 20261125.1's ha-card.ts),
            // 24 px on `--ha-line-height-condensed` (1.2), -0.012em, `padding: var(--ha-space-5) var(--ha-space-4)
            // var(--ha-space-6)`, as the Markdown card's title.
            val header = cssBlockText(ctx, 24f, ctx.theme.primaryTextColor).apply {
                text = title
                setCssLetterSpacing(-0.012f)
                setPadding(ctx.px(16f), ctx.px(20f), ctx.px(16f), ctx.px(24f))
                lineBox(ctx, this, 24f, 1.2f, gecko = true)
            }
            column.addView(ExactTextBlock(ctx.context, header, 20f + 24f, 1.2f * header.textSize), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        // A row of one card wraps it (as HA's horizontal stack does here): MATCH_PARENT alone in a WRAP_CONTENT row.
        val childHeight = if (horizontal && config.childCards.size >= 2) MATCH_PARENT else WRAP_CONTENT
        children = config.childCards.map { child ->
            val v = if (child.type == CardRouter.DIVIDER_ROW) dividerView(ctx, horizontal) else build(child)
            findAutoEntities(v)?.collapseWhenEmpty = !horizontal
            if (child.type != CardRouter.DIVIDER_ROW && child.type !in UNSTYLED_CHILDREN) styleCard(v)
            val lp = if (horizontal) LinearLayout.LayoutParams(0, childHeight, columnsOf(child)) else LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            content.addView(v, lp)
            v
        }
        val contentHeight = if (horizontal) MATCH_PARENT else WRAP_CONTENT
        column.addView(content, LinearLayout.LayoutParams(MATCH_PARENT, contentHeight))
        addView(column, LayoutParams(MATCH_PARENT, contentHeight))
    }

    // card-mod padding on the outer ha-card adds to the content's, as in the browser.
    override fun clearDefaultInnerPadding() = Unit

    internal fun setSlotSpills(spills: Boolean) {
        slotSpills = spills
        updateSpillTouch()
    }

    private fun updateSpillTouch() {
        if (selfSpills || slotSpills) spillTouch.start() else spillTouch.stop()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        spillTouch.stop()
        updateSpillTouch()
    }

    override fun onDetachedFromWindow() {
        spillTouch.stop()
        super.onDetachedFromWindow()
    }

    /**
     * In vertical mode, upstream's `#root` is an auto-height flex column (`flex: 0 0 auto` items) even when
     * `card_mod` gives `ha-card` a fixed height (`height: 100%`): measure [column] UNSPECIFIED so later children
     * never shrink to 0, while the card surface keeps the fixed slot height.
     */
    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (!horizontal && MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            val innerW = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
            column.measure(
                MeasureSpec.makeMeasureSpec(innerW, MeasureSpec.getMode(widthMeasureSpec)),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            )
            val h = MeasureSpec.getSize(heightMeasureSpec)
            setMeasuredDimension(
                resolveSize(column.measuredWidth + paddingLeft + paddingRight, widthMeasureSpec),
                h,
            )
            selfSpills = column.measuredHeight > h - paddingTop - paddingBottom
            updateSpillTouch()
            return
        }
        super.measureCard(widthMeasureSpec, heightMeasureSpec)
        selfSpills = if (horizontal) {
            (content as ExactRow).overflows
        } else {
            column.measuredHeight > measuredHeight - paddingTop - paddingBottom
        }
        updateSpillTouch()
    }

    /**
     * The cards of `horizontal: true` side by side (`#root { display: flex }`), the row as tall as its tallest card and
     * each card stretched to it (`align-items: stretch`). Its exact height is the tallest card's own ([ExactHeight.of],
     * #3305), read at each card's own height before the stretch: a 38.4 px heading beside an 84 px tile reports 38.4,
     * not the 84 it's stretched to. NaN when a card reports none. The stretch measures only the cards shorter than the
     * row again, as LinearLayout's uniform height would.
     */
    private class ExactRow(context: android.content.Context) : LinearLayout(context), ExactHeight {
        init { orientation = HORIZONTAL }

        override var exactHeightPx = Float.NaN
            private set

        var overflows = false
            private set

        /** The cards the row stretches to its height, and whether each originally asked for MATCH_PARENT. */
        private val stretched = ArrayList<View>()
        private val restoreMatchParent = ArrayList<View>()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val fixedHeight = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
            stretched.clear()
            restoreMatchParent.clear()
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                val lp = c.layoutParams
                if (lp.height == MATCH_PARENT) {
                    stretched += c
                    restoreMatchParent += c
                    lp.height = WRAP_CONTENT
                } else if (fixedHeight) {
                    stretched += c
                }
            }
            // Measure every child at its natural height (UNSPECIFIED), never constrained by a fixed slot's height
            // (which would shrink children inside a nested vertical-stack to 0).
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            var tallest = Double.NaN
            var exact = true
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                if (c.visibility == GONE) continue
                val e = ExactHeight.of(c, c.measuredHeight)
                if (e.isNaN()) exact = false else if (tallest.isNaN() || e > tallest) tallest = e
            }
            exactHeightPx = if (!exact || tallest.isNaN()) Float.NaN else (tallest + paddingTop + paddingBottom).toFloat()
            if (fixedHeight) setMeasuredDimension(measuredWidth, MeasureSpec.getSize(heightMeasureSpec))
            val inner = measuredHeight - paddingTop - paddingBottom
            for (c in restoreMatchParent) c.layoutParams.height = MATCH_PARENT
            for (c in stretched) {
                if (c.visibility != GONE && c.measuredHeight < inner) {
                    c.measure(MeasureSpec.makeMeasureSpec(c.measuredWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(inner, MeasureSpec.EXACTLY))
                }
            }
            overflows = (0 until childCount).any { i ->
                val c = getChildAt(i)
                c.visibility != GONE && c.measuredHeight > inner
            }
        }
    }

    private companion object {
        /**
         * `config.cards[i]?.grid_options?.columns ?? 1` (l. 173): the card's share of the row, 0 included (`flex: 0 0 0`
         * leaves it no width). native-options.json sends any value that isn't a number of 0 or more to the fallback.
         */
        fun columnsOf(child: CardConfig): Float =
            child.raw.optJSONObject("grid_options")?.opt("columns")?.toString()?.trim()?.toFloatOrNull()?.takeIf { it >= 0f } ?: 1f

        /**
         * Children whose inner cards `_styleCard` (vertical-stack-in-card.js:229-278) leaves with their own borders
         * and shadows on HA's page:
         * - HA's stacks and grid: `_styleCard` runs once the stack renders, before its `hui-card`s build their cards
         *   (parity case `vertical-stack-in-card-nested`).
         * - `conditional` and `entity-filter`: both are in HA's `LAZY_LOAD_TYPES` (`create-card-element.ts`), so on a
         *   fresh page load `_styleCard` runs on the un-upgraded element before its chunk loads (`ll-upgrade` doesn't
         *   re-run `_styleCard`), and dynamic changes after first draw never re-run `_styleCard` either.
         * - `custom:auto-entities`: builds its inner card asynchronously after its first `updateComplete`, so
         *   `_styleCard` sees only empty comment nodes and never styles its initial or rebuilt inner cards.
         * - `custom:layout-card`: its shadow root holds `<grid-layout>` / `<masonry-layout>` (no `ha-card`, `#root`,
         *   or `#card`), so `_styleCard` returns without touching any child card.
         */
        val UNSTYLED_CHILDREN = setOf(
            "vertical-stack", "horizontal-stack", "grid",
            "conditional", "entity-filter",
            "custom:auto-entities", "custom:layout-card",
        )

        /**
         * `vertical-stack-in-card.js:201-204`: `type: divider` is built with `helpers.createRowElement(cardConfig)`
         * (`<hui-divider-row>`: a 1 px line in `var(--entities-divider-color, var(--divider-color))`). In a vertical
         * stack it is 1 CSS px tall; in a horizontal row its host stretches to the row height with the 1 px bar at top.
         */
        fun dividerView(ctx: VitroCardContext, horizontal: Boolean): View {
            val vars = ctx.styleVars()
            val color = (vars["entities-divider-color"] ?: vars["divider-color"])
                ?.let { ThemeResolver.parseColor(ThemeResolver.resolveValue(it, vars, 0)) }
                ?: ctx.theme.dividerColor
            val linePx = ctx.px(1f).coerceAtLeast(1)
            val bar = object : View(ctx.context), ExactHeight {
                override val exactHeightPx: Float get() = ctx.dp
                init { setBackgroundColor(color) }
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    setMeasuredDimension(getDefaultSize(0, widthMeasureSpec), linePx)
                }
            }
            if (!horizontal) return bar
            return object : FrameLayout(ctx.context), ExactHeight {
                override val exactHeightPx: Float get() = ctx.dp
            }.apply {
                addView(bar, FrameLayout.LayoutParams(MATCH_PARENT, linePx, Gravity.TOP))
            }
        }

        /**
         * `_styleCard` (l. 229-278): a card whose shadow root holds an `ha-card` loses its shadow and border there.
         * Children in [UNSTYLED_CHILDREN] are left alone. In Vitro, a card that draws an `ha-card` is a [CardSurface],
         * reached through any one-child wrapper around it.
         */
        fun styleCard(v: View) {
            when {
                v is CardSurface -> v.makeBorderless()
                v is ViewGroup && v.childCount == 1 -> styleCard(v.getChildAt(0))
            }
        }

        /** Reaches an [AutoEntitiesCardView] through any one-child wrapper ([ContainedCard], [MarginCardFrame]). */
        fun findAutoEntities(v: View): AutoEntitiesCardView? = when {
            v is AutoEntitiesCardView -> v
            v is ViewGroup && v.childCount == 1 -> findAutoEntities(v.getChildAt(0))
            else -> null
        }
    }
}

/**
 * `<vertical-stack-in-card>`'s host box when vertical (`horizontal: false`) in a fixed-row sections cell:
 * vertical-stack-in-card 1.1.4 (vertical-stack-in-card.js:158-166) omits `height: 100%` on `<ha-card>` for vertical
 * stacks so the card stays content-driven (`auto`) while the grid cell keeps the fixed row height, spilling past a
 * shorter slot (`SpillsPastEdges`) unless `card_mod` explicitly sets `height: 100%`.
 */
internal class VerticalStackSlot(ctx: VitroCardContext, val card: VerticalStackInCardView) :
    FrameLayout(ctx.context), SpillsPastEdges {
    init {
        clipChildren = false
        clipToPadding = false
        addView(card, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val exactSlot = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
        val fillSlot = exactSlot && card.activeCardMod.fixedHeight?.trim()?.equals("100%", ignoreCase = true) == true
        val innerW = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
        val cardHeightSpec = if (fillSlot) {
            MeasureSpec.makeMeasureSpec((MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom).coerceAtLeast(0), MeasureSpec.EXACTLY)
        } else {
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        }
        card.measure(MeasureSpec.makeMeasureSpec(innerW, MeasureSpec.getMode(widthMeasureSpec)), cardHeightSpec)
        val h = if (exactSlot) MeasureSpec.getSize(heightMeasureSpec) else card.measuredHeight + paddingTop + paddingBottom
        setMeasuredDimension(resolveSize(card.measuredWidth + paddingLeft + paddingRight, widthMeasureSpec), h)
        card.setSlotSpills(card.measuredHeight > h - paddingTop - paddingBottom)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        card.layout(paddingLeft, paddingTop, paddingLeft + card.measuredWidth, paddingTop + card.measuredHeight)
    }
}

internal object VerticalStackInCardSpec : CardSpec(
    type = "custom:vertical-stack-in-card",
    build = {
        val view = VerticalStackInCardView(ctx, card, childBuilder)
        if (card.raw.optBoolean("horizontal", false) || HaGridSize.of(card).rows == null) {
            view
        } else {
            view.cardType = card.type
            view.applyCardMod(card)
            if (view.failure != null) view else VerticalStackSlot(ctx, view)
        }
    },
    // vertical-stack-in-card 1.1.4's getCardSize (l. 293-299): the sum of its cards' sizes, horizontal or not.
    masonry = MasonrySize.Live { card.childCards.sumOf { of(it) } },
    // getGridOptions (l. 301-307): `columns: 12, rows: 'auto', min_columns: 3`.
    gridMinimums = { HaGridSize(3, null) },
    // setConfig (l. 127-129).
    configError = { if (raw.optJSONArray("cards") == null) "Card config incorrect" else null },
)

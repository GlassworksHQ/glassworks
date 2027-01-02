/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.actionOf
import dev.glassworks.engine.vitro.model.truthy
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.CssColumn
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.span
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter
import dev.glassworks.engine.vitro.ui.FollowsViewport
import dev.glassworks.engine.vitro.ui.viewport
import dev.glassworks.engine.vitro.ui.cssRow
import dev.glassworks.engine.vitro.ui.withNoSurfaceCss

/**
 * HA 2026's `empty-state` card (`hui-empty-state-card.ts`), what HA's Home dashboard shows a home with nothing set up
 * yet: in a column centered in the card (`padding: 32px 16px`, 16 px apart, at most 640 px wide), the `icon` at 64 px in
 * `icon_color` (else `--secondary-text-color`), the `title` (`--ha-font-size-xl`, 20 px, 500), the `content` in `--secondary-text-color` (both on the page's
 * 1.6 lines, `--ha-line-height-normal`), and
 * the `buttons` (`ha-button`, filled or plain, each running its `tap_action`) wrapped and centered 8 px apart. With
 * `content_only` the card has no background, border or shadow. A button's `icon` leads its label (`<ha-icon
 * slot="start">`).
 */
class EmptyStateCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx), ExactHeight {
    private val raw = config.raw
    private val column: CssColumn

    /** The title's and the content's lines are 1.6 of their size, unrounded (#3469): 22.4 CSS px for the content. */
    override val exactHeightPx: Float
        get() = paddingTop + paddingBottom + column.exactColumnPx { (it as? TextView)?.let { tv -> tv.exactTextPx(LINE * tv.textSize) } }

    private val placeholder = truthy(config.source.opt("placeholder")) && HaRelease.has(HaChange.EMPTY_STATE_PLACEHOLDER, ctx.haConfig())
    private val contentOnly = raw.optBoolean("content_only", false)

    // hui-empty-state-card.ts:156: `.content-only` beats plain `ha-card`, yields to `ha-card.content-only` and `!important`.
    override fun withOwnCss(style: String?): String? = if (contentOnly && !placeholder) withNoSurfaceCss(style) else style

    init {
        // The pinned December ha-reads.json strips January's new key from raw. Read the original until the pin moves.
        if (placeholder || contentOnly) {
            dropSurface()
            elevation = 0f
        }
        // .placeholder comes after .content-only in hui-empty-state-card.ts, so its dashed border wins.
        if (placeholder) {
            val width = borderPx(2f, ctx.dp)
            setPadding(width, width, width, width)
            val outline = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = ctx.theme.cardBorderRadiusDp * ctx.dp
            }
            fun stroke() {
                val color = ctx.shortBorderColor("divider-color")
                outline.setStroke(width, color, 3f * width, 3f * width)
            }
            stroke()
            ctx.onColors(this) { stroke() }
            background = outline
        }
        // `.container { max-width: 640px; margin: 0 auto }`: as wide as the card up to 640 px, centered in it.
        val maxWidth = ctx.px(640f)
        column = object : CssColumn(ctx.context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val w = MeasureSpec.getSize(widthMeasureSpec)
                val capped = if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED && w > maxWidth) {
                    MeasureSpec.makeMeasureSpec(maxWidth, MeasureSpec.EXACTLY)
                } else {
                    widthMeasureSpec
                }
                super.onMeasure(capped, heightMeasureSpec)
            }

            override fun exactOf(c: View): Double = if (c is TextView) c.exactTextPx(LINE * c.textSize).toDouble() else super.exactOf(c)
        }.apply {
            gravity = Gravity.CENTER
            val vertical = if (placeholder) 24f else 32f
            cssPadding(ctx, ctx.px(16f), vertical, ctx.px(16f), vertical)
            clipChildren = false
            clipToPadding = false
        }
        fun gapBefore() = if (column.childCount > 0) 16f else 0f
        raw.truthyText("icon")?.let { icon ->
            val color = HaStateColor.cssColor(ctx, raw.truthyText("icon_color")) ?: ctx.theme.secondaryTextColor
            column.addView(MdiIconView(ctx.context).apply { setIcon(icon, color) },
                ctx.cssRow(ctx.px(64f), 64f, top = gapBefore()))
        }
        raw.truthyText("title")?.let { title ->
            // `font-size: var(--ha-font-size-xl)`: 20 px in HA's theme.
            val xl = ctx.pageSize(PageSize.XL)
            column.addView(cssText(ctx, xl, ctx.theme.primaryTextColor, Inter.MEDIUM).apply {
                text = title
                gravity = Gravity.CENTER
                cssWrap()
                // No `line-height` of its own: the page's `--ha-line-height-normal`, 1.6.
                lineBox(ctx, this, xl, LINE, cumulative = true)
            }, ctx.cssRow(WRAP_CONTENT, top = gapBefore()))
        }
        raw.truthyText("content")?.let { content ->
            column.addView(cssText(ctx, ctx.pageSize(PageSize.M), ctx.theme.secondaryTextColor).apply {
                text = content
                gravity = Gravity.CENTER
                cssWrap()
                lineBox(ctx, this, ctx.pageSize(PageSize.M), LINE, cumulative = true)
            }, ctx.cssRow(WRAP_CONTENT, top = gapBefore()))
        }
        val buttons = raw.optJSONArray("buttons")
        if (buttons != null && buttons.length() > 0) {
            // `.buttons { display: flex; flex-wrap: wrap; justify-content: center; gap: var(--ha-space-2) }`: the buttons
            // that don't fit go on to the next row, each row centered.
            val row = dev.glassworks.engine.vitro.ui.BadgeWrapRow(ctx.context, ctx.px(8f), Gravity.CENTER_HORIZONTAL, boundChildren = true)
                // A button's wrapped lines spill out of its 40 px pill unclipped (CSS's `overflow: visible`).
                .apply { clipChildren = false; clipToPadding = false }
            for (i in 0 until buttons.length()) {
                val b = buttons.optJSONObject(i) ?: continue
                val tap = ActionConfig.parse(b.actionOf("tap_action"), "none")
                // `appearance=${ifDefined(button.appearance)}`: none is webawesome's default, `accent` (the loud fill);
                // `filled` is the tinted one, `outlined` a 1 px border on nothing, `plain` a label alone (ha-button.ts).
                val appearance = b.truthyText("appearance") ?: "accent"
                val variant = when (b.truthyText("variant")) {
                    "neutral" -> HaButton.Variant.NEUTRAL
                    "success" -> HaButton.Variant.SUCCESS
                    "warning" -> HaButton.Variant.WARNING
                    "danger" -> HaButton.Variant.DANGER
                    else -> HaButton.Variant.BRAND
                }
                val button = HaButton(
                    ctx,
                    accent = appearance == "accent",
                    filled = appearance == "filled",
                    wraps = true,
                    outlined = appearance == "outlined",
                    variant = variant,
                ).apply {
                    // `${button.text}`: Lit draws a missing or null text as nothing.
                    setLabel(b.nullishText("text").orEmpty())
                    // `button.icon ? html`<ha-icon slot="start" .icon=${button.icon}>``: an empty icon is none.
                    b.truthyText("icon")?.let(::setStartIcon)
                    setGuardedClickListener { ctx.performAction(tap, null) }
                }
                button.minimumHeight = ctx.px(40f)
                row.addView(button)
            }
            // Buttons on one line are 40 px.
            column.addView(row, ctx.cssRow(MATCH_PARENT, 40f, top = gapBefore(), least = true))
        }
        addView(column, LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
    }

    private companion object {
        /** `--ha-line-height-normal`. */
        const val LINE = 1.6f
    }
}

internal object EmptyStateCardSpec : CardSpec(
    type = "empty-state",
    build = { EmptyStateCardView(ctx, card) },
    // `getCardSize`: 2.
    masonry = MasonrySize.Static { 2 },
    // hui-empty-state-card: `ha-card { height: 100% }`, which a card pinned with card-mod's `position: fixed` resolves
    // against the viewport (a grid cell already stretches every card).
    fullHeight = true,
)

/**
 * HA 2026's `starting` card (`hui-starting-card.ts`), what HA's dashboards show while Home Assistant is starting: HA's
 * spinner (shown after half a second, `ha-fade-in .delay=500`) over "Home Assistant is starting…", centered in the
 * screen's height less the header's (`calc(100vh - var(--header-height))`). HA generates its view again once Home
 * Assistant has started (the card's `config-refresh`): that's the generating dashboard's to do, not the card's.
 */
class StartingCardView(ctx: VitroCardContext, @Suppress("unused") private val config: CardConfig) : CardSurface(ctx), FollowsViewport {
    override fun viewportChanged() = requestLayout()

    init {
        dropSurface()
        elevation = 0f
        val column = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val spinner = HaSpinner(ctx, 48f).apply { alpha = 0f; animate().alpha(1f).setStartDelay(500L).setDuration(150L).start() }
        column.addView(spinner, LinearLayout.LayoutParams(ctx.px(48f), ctx.px(48f)).apply { bottomMargin = ctx.px(20f) })
        column.addView(cssText(ctx, ctx.pageSize(PageSize.M), ctx.theme.primaryTextColor).apply {
            text = HaText.ui("ui.panel.lovelace.cards.starting.description")
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        addView(column, LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
    }

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // `height: calc(100vh - var(--header-height))`.
        val header = dev.glassworks.engine.vitro.theme.ThemeResolver.parseDimensionDp(ctx.theme.vars["header-height"], 56f)
        val h = (ctx.viewport.heightPx - ctx.span(0f, header)).coerceAtLeast(0)
        super.measureCard(widthMeasureSpec, MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
    }
}

internal object StartingCardSpec : CardSpec(
    type = "starting",
    build = { StartingCardView(ctx, card) },
    masonry = MasonrySize.Static { 2 },
)

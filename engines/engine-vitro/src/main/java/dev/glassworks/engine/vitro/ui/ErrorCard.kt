/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.PageSize
import dev.glassworks.engine.vitro.cards.PageWeight
import dev.glassworks.engine.vitro.cards.iconLinePx
import dev.glassworks.engine.vitro.cards.pageSize
import dev.glassworks.engine.vitro.cards.pageWeight
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.CardConfig
import kotlin.math.roundToInt

/**
 * HA's error card (hui-error-card) for a card it can't make: one whose build threw, or whose config HA's own card
 * rejects in `setConfig` ([message], such as "Entity must be specified"). HA shows the same card for both: titled
 * `ui.errors.config.configuration_error`, the message only in the dashboard editor's preview, which Vitro has none of.
 * A card that fails later, once built, turns into the same card ([CardSurface.showErrorTile]).
 */
open class ErrorCardView(ctx: VitroCardContext, val config: CardConfig?, val message: String? = null) : CardSurface(ctx) {
    init {
        cardType = config?.type ?: TYPE
        showErrorTile()
    }

    companion object {
        /**
         * The type [HaGridSize] sizes it as in a sections grid: hui-error-card's `getGridOptions()`, 6 columns by 1
         * row, under the card's own `grid_options` (hui-card merges the two, the config's winning).
         */
        const val TYPE = "error"

        /** English fallback for hui-error-card's title (`ui.errors.config.configuration_error`) before HA's strings load. */
        const val TITLE = "Configuration error"

        /** English fallback for hui-error-card's warning title (`ui.errors.config.configuration_warning`) before HA's strings load. */
        const val WARNING_TITLE = "Configuration warning"

        /** hui-error-card's localized title for [severity], falling back to English if HA's strings have not arrived yet. */
        internal fun localizedTitle(severity: HaErrorSeverity): String = when (severity) {
            HaErrorSeverity.WARNING -> HaText.ui("ui.errors.config.configuration_warning").ifEmpty { WARNING_TITLE }
            HaErrorSeverity.ERROR -> HaText.ui("ui.errors.config.configuration_error").ifEmpty { TITLE }
        }
    }
}

/**
 * hui-error-card's `severity`: `error` (a card HA can't make) or `warning` (hui-warning, a card whose entity is
 * missing). Each has its icon (`ERROR_ICONS`) and its color, the icon's and the 12% wash's.
 */
enum class HaErrorSeverity(internal val icon: String, internal val colorVar: String) {
    ERROR("mdi:alert-circle-outline", "error-color"),
    WARNING("mdi:alert-outline", "warning-color"),
}

/**
 * Whether HA's frontend shows the signed-in user an error card's title: hui-error-card's `showTitle`, true only for an
 * administrator (`hass.user.is_admin`, from `auth/current_user`). Anyone else, a user HA hasn't named yet included,
 * sees the icon alone. Its other cases, no Home Assistant config and the editor's preview, never happen in Vitro.
 */
internal fun showsErrorTitle(ctx: VitroCardContext): Boolean =
    runCatching { ctx.haUser().optBoolean("is_admin", false) }.getOrDefault(false)

/**
 * hui-error-card's `.header` with its exact height (#3496): its paddings and the taller of the title's line and the
 * icon's, which is a line too. `.icon` is a block, and the `ha-svg-icon` in it is inline and `vertical-align: middle`, so
 * the 24 px icon makes a 24.17 px line of the card's 14 px text, as on a mini-graph's header: 84.25 device px at 1.5x,
 * where a view is 84. In a sections grid it fills its one row instead (84).
 */
internal class ErrorCardRow(private val ctx: VitroCardContext) : LinearLayout(ctx.context), ExactHeight {
    override val exactHeightPx: Float = 32f * ctx.dp + TextView(ctx.context).run {
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, ctx.scaledSp(FONT))
        cssTypeface = VitroFonts.typeface(ctx.context, 400, ctx.scaledSp(FONT))
        iconLinePx(this, LINE * textSize, 24f * ctx.dp)
    }

    private var refreshDisplay: (() -> Unit)? = null
    private var unsubscribeDisplay: (() -> Unit)? = null
    private var boundTextVersion: Long = HaText.version

    /** Optional outer host ([filledErrorCard]'s) that owns TalkBack's `contentDescription`. */
    internal var descriptionHost: android.view.View? = null

    internal fun watchDisplayStrings(onRefresh: () -> Unit) {
        refreshDisplay = onRefresh
        boundTextVersion = HaText.version
        if (isAttachedToWindow) subscribeDisplay()
    }

    private fun refreshIfChanged() {
        val current = HaText.version
        if (current == boundTextVersion) return
        boundTextVersion = current
        refreshDisplay?.invoke()
    }

    private fun subscribeDisplay() {
        if (unsubscribeDisplay != null || refreshDisplay == null) return
        unsubscribeDisplay = ctx.store.subscribe(EntityStore.DISPLAY_KEY) {
            ctx.main.post { if (isAttachedToWindow) refreshIfChanged() }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        refreshIfChanged()
        subscribeDisplay()
    }

    override fun onDetachedFromWindow() {
        unsubscribeDisplay?.invoke()
        unsubscribeDisplay = null
        super.onDetachedFromWindow()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        mirrorChildren(this)
    }

    private companion object {
        /** HA's `--ha-font-size-m` and `--ha-line-height-normal`. */
        const val FONT = 14f
        const val LINE = 1.6f
    }
}

/**
 * The inside of hui-error-card: a 16 px padded row (a flex box, its items centered vertically, 8 px apart) with the icon
 * (24 px, in the [severity]'s color) and the bold one-line [title], all washed with that color at 12%. The wash is
 * `ha-card::after`, a positioned box over the card's content, so it tints the title and the icon too: the title is HA's
 * text color 12% of the way to the color, as GeckoView draws it, not the text color over a tinted card.
 * The title shows only to an administrator ([showsErrorTitle]); anyone else sees the icon alone, where it is for an
 * administrator: the card's `no-title` class sets `justify-content: center` on ha-card, a block box, so it moves
 * nothing.
 *
 * Laid over a card that stays in place (a tile whose entity is missing: HA draws hui-warning instead of the card),
 * [over] is that card's background: the warning fills with it, covering the card's border as hui-error-card has
 * `border-width: 0`, and the wash lies over it.
 */
internal fun errorCardContent(
    ctx: VitroCardContext,
    severity: HaErrorSeverity = HaErrorSeverity.ERROR,
    title: String? = null,
    over: Int? = null,
): ErrorCardRow = ErrorCardRow(ctx).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    val pad = ctx.px(16f)
    setPadding(pad, pad, pad, pad)
    // `.header` sets no `overflow`: in a box narrower than its padding and the icon (a 150 px grid's tile cell, 44 px
    // wide), the 24 px icon (`min-width: auto`, so it doesn't shrink) runs into the right padding, drawn whole. A
    // LinearLayout clips its children at its padding by default, which cut the icon in half (t-grid-added-to-removed).
    clipToPadding = false
    minimumHeight = maxOf(ctx.px(CardSurface.ERROR_CARD_MIN_DP), exactHeightPx.roundToInt())
    val color = ctx.theme.color(severity.colorVar)
    val radius = ctx.theme.cardBorderRadiusDp * ctx.dp
    if (over != null) background = GradientDrawable().apply { cornerRadius = radius; setColor(over) }
    foreground = GradientDrawable().apply { cornerRadius = radius; setColor(CardSurface.withAlpha(color, 0.12f)) }
    val showTitle = showsErrorTitle(ctx)
    addView(MdiIconView(ctx.context).apply { setIcon(severity.icon, color) },
        LinearLayout.LayoutParams(ctx.px(24f), ctx.px(24f)).apply { if (showTitle) marginEnd = ctx.px(8f) })
    // Each block slotted into hui-warning has its own non-wrapping line (mini-graph-card's
    // heading and one block per missing series). Ordinary titles still have just one line.
    fun titleLine() = GeckoCutText(ctx.context).apply {
        val size = ctx.scaledSp(ctx.pageSize(PageSize.M))
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, size)
        setTextColor(ctx.theme.primaryTextColor)
        cssTypeface = VitroFonts.typeface(ctx.context, ctx.pageWeight(PageWeight.BOLD), size)
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        pageParagraph = true
    }
    val titleView = when {
        !showTitle -> null
        title != null && '\n' in title -> {
            val lines = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
            val height = ctx.scaledSp(ctx.pageSize(PageSize.M)) * ctx.dp * 1.6f
            title.lines().forEachIndexed { i, line ->
                val row = titleLine().apply { text = line; gravity = Gravity.CENTER_VERTICAL }
                lines.addView(row, MATCH_PARENT, ((i + 1) * height).roundToInt() - (i * height).roundToInt())
            }
            addView(lines, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            null
        }
        else -> titleLine().also { addView(it, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)) }
    }
    fun applyLocalizedTitle() {
        val resolved = title ?: ErrorCardView.localizedTitle(severity)
        // TalkBack reads what HA shows: the title to an administrator, the card's generic name to anyone else.
        (descriptionHost ?: this).contentDescription = if (showTitle) resolved else ErrorCardView.localizedTitle(severity)
        titleView?.text = resolved
    }
    applyLocalizedTitle()
    if (title == null || !showTitle) watchDisplayStrings(::applyLocalizedTitle)
}

/**
 * Outer fill for [filledErrorCard] that carries its header's exact CSS height so `hui-card-features` can give an
 * error feature its natural height (~56 CSS px) instead of capping it at `--feature-height` (42 px).
 */
internal class ErrorCardFill(ctx: VitroCardContext, private val header: ErrorCardRow) : FrameLayout(ctx.context), ExactHeight {
    override val exactHeightPx: Float get() = header.exactHeightPx
}

/**
 * hui-error-card as tall as its slot (`:host, ha-card { height: 100% }`): its header ([errorCardContent]) at the top, as
 * ha-card is a block box, and its fill and wash (`ha-card::after`, `inset: 0`) over the whole slot. A slot in a sections
 * grid may be taller than the header: a card with `rows: 3`, a tile with features.
 */
internal fun filledErrorCard(
    ctx: VitroCardContext,
    severity: HaErrorSeverity = HaErrorSeverity.ERROR,
    title: String? = null,
    over: Int? = null,
): ErrorCardFill {
    val header = errorCardContent(ctx, severity, title, over)
    return ErrorCardFill(ctx, header).apply {
        background = header.background
        header.background = null
        foreground = header.foreground
        header.foreground = null
        // TalkBack reads the card once: the title to an administrator, the generic name to anyone else.
        contentDescription = header.contentDescription
        header.contentDescription = null
        header.descriptionHost = this
        addView(header, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
    }
}

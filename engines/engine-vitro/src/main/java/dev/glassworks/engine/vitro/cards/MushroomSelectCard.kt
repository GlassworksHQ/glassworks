/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.PopupMenu
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.mirrorChildren
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.rtlByHand
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.setGuardedClickListener

/** Mushroom's color names (`utils/colors.ts` COLORS) and their `--default-<name>` (`--rgb-<name>` unless a theme sets `--mush-rgb-<name>`). */
private val MUSHROOM_RGB_DEFAULTS = mapOf(
    "red" to Color.rgb(244, 67, 54), "pink" to Color.rgb(233, 30, 99), "purple" to Color.rgb(146, 107, 199),
    "deep-purple" to Color.rgb(110, 65, 171), "indigo" to Color.rgb(63, 81, 181), "blue" to Color.rgb(33, 150, 243),
    "light-blue" to Color.rgb(3, 169, 244), "cyan" to Color.rgb(0, 188, 212), "teal" to Color.rgb(0, 150, 136),
    "green" to Color.rgb(76, 175, 80), "light-green" to Color.rgb(139, 195, 74), "lime" to Color.rgb(205, 220, 57),
    "yellow" to Color.rgb(255, 235, 59), "amber" to Color.rgb(255, 193, 7), "orange" to Color.rgb(255, 152, 0),
    "deep-orange" to Color.rgb(255, 111, 34), "brown" to Color.rgb(121, 85, 72), "light-grey" to Color.rgb(189, 189, 189),
    "grey" to Color.rgb(158, 158, 158), "dark-grey" to Color.rgb(96, 96, 96), "blue-grey" to Color.rgb(96, 125, 139),
    "black" to Color.rgb(0, 0, 0), "white" to Color.rgb(255, 255, 255),
)

/**
 * The color Mushroom's `computeRgbColor` (`utils/colors.ts`) gives [value], as `rgb(<it>)`: `primary` and `accent` the
 * theme's, one of its names `--rgb-<name>` (a theme's `--mush-rgb-<name>` first), a `#hex` its channels, and three
 * channels (`255, 0, 0`) as they are. Anything else makes `rgb(...)` invalid CSS, which the browser drops: null, and
 * the caller draws what an invalid custom property leaves (the inherited text color, no fill).
 */
internal fun mushroomRgbColor(ctx: VitroCardContext, value: String): Int? {
    val v = value.trim()
    when (v) {
        "primary" -> return ctx.theme.primaryColor
        "accent" -> return ctx.theme.accentColor
        "disabled" -> return mushroomDisabledColor(ctx)
    }
    MUSHROOM_RGB_DEFAULTS[v]?.let { return mushroomRgbVar(ctx, "mush-rgb-$v", it) }
    if (v.startsWith("#")) {
        val hex = v.substring(1)
        if (!hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
        val full = when (hex.length) {
            3, 4 -> hex.take(3).map { "$it$it" }.joinToString("")
            6, 8 -> hex.take(6)
            else -> return null
        }
        return (0xFF000000.toInt() or full.toInt(16))
    }
    val parts = v.split(',').map { it.trim().toIntOrNull() }
    if (parts.size == 3 && parts.all { it != null && it in 0..255 }) return Color.rgb(parts[0]!!, parts[1]!!, parts[2]!!)
    return null
}

/** `--mush-rgb-<name>` from the card scope or the theme when it's three channels, else [default]. */
private fun mushroomRgbVar(ctx: VitroCardContext, name: String, default: Int): Int {
    for (raw in listOf(ctx.cardVars[name], ctx.theme.vars[name])) {
        val parts = raw?.split(',')?.map { it.trim().toIntOrNull() }
        if (parts != null && parts.size == 3 && parts.all { it != null && it in 0..255 }) return Color.rgb(parts[0]!!, parts[1]!!, parts[2]!!)
    }
    return default
}

/**
 * Native `custom:mushroom-select-card` for `select` and `input_select`, after Mushroom 5.3.0's `select-card.ts`: the
 * current option in a dropdown pill (`ha-control-select-menu`); picking another calls `select_option` on the entity's
 * own domain. Every option the card reads is drawn: the layouts (default, `horizontal` with the dropdown taking the
 * row's other half, `vertical`), the infos and the icon type ([MushroomAppearance]), `icon_color` (the shape, as
 * `computeRgbColor` gives it) and `fill_container`, which only fills a slot taller than the card, as Vitro's cards do.
 */
class MushroomSelectCardView(ctx: VitroCardContext, config: CardConfig) : MushroomShellCardView(ctx, config) {
    /**
     * `icon_color`, when it's set (`if (iconColor)`): its `computeRgbColor`, or null for a value `rgb(...)` can't
     * read, which leaves the icon the card's text color on no fill (an invalid custom property).
     */
    private val iconColorSet = config.raw.opt("icon_color").let { it is String && it.isNotEmpty() }
    private val iconColor: Int? = if (iconColorSet) mushroomRgbColor(ctx, config.raw.optString("icon_color")) else null
    // ha-control-select-menu: --control-select-menu-background-color (the disabled color) at 20%, the value 14 px
    // regular 20 px in, a 20 px arrow 10 px from the end, both in the text color.
    // The fill draws over the value, as HA's `.select-anchor:before` does, and the arrow over the fill ([HaSelectMenuBox]).
    // ha-control-select-menu's value (`overflow: hidden; text-overflow: ellipsis`): in a narrow horizontal card, where no
    // letter fits before the ellipsis, GeckoView cuts the first letters at the box ("Ec"), not a lone "…" ([CutNameText]).
    private val current = mushroomLabel(ctx, 14f, ctx.theme.primaryTextColor, cut = true).apply {
        setCssLetterSpacing(HaSelectMenuBox.VALUE_LETTER_SPACING_EM)
        // `.select-anchor { text-align: left }` is physical: the value stays on the left next to the arrow in RTL.
        if (rtlByHand(this)) gravity = Gravity.LEFT or Gravity.CENTER_VERTICAL
    }
    private val arrow = MdiIconView(ctx.context).apply { setIcon("mdi:menu-down", ctx.theme.primaryTextColor) }
    private val dropdown = object : HaSelectMenuBox(ctx.context, GradientDrawable().apply {
        cornerRadius = ctx.px(12f).toFloat()
        val menuColor = ctx.theme.color("disabled-color")
        setColor(CardSurface.withAlpha(menuColor, 0.2f))
    }) {
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            mirrorChildren(this)
        }
    }.apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        contentDescription = "Choose option"
        setPadding(ctx.px(VALUE_INSET_DP), 0, ctx.px(10f), 0)
    }

    init {
        dropdown.addView(current, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = ctx.px(10f) })
        dropdown.addView(arrow, LinearLayout.LayoutParams(ctx.px(20f), ctx.px(20f)))
        dropdown.setGuardedClickListener { showMenu() }
        // mushroom-select-option-control is `flex: 1`: beside the info (horizontal) it takes the row, not a button's square.
        addCell(controlRow(), dropdown, fill = true)
        start()
    }

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.layoutCard(changed, left, top, right, bottom)
        if (pageRtl(dropdown)) return
        // The host extends 0.5 px past the card at hdpi. At 497.8 CSS px its end is
        // 746.7 + 0.5, which snaps to 747, one short of rounding the track first.
        val track = (layoutParams as? HaGridLayout.LayoutParams)?.exactWidthCss?.times(ctx.dp)
        val fraction = if (track != null && track.isFinite() && Math.round(track) == width) track - width else 0f
        val overhang = ctx.theme.cardBorderWidthDp * ctx.dp - drawnBorderPx
        val shift = Math.round(fraction + overhang) - Math.round(overhang)
        // The dropdown fills to the host's end, so its box (and the fill, and its touch target) ends there too
        // (#2786: [18, 729) in GeckoView at 497.8 CSS px, not 730). From its measured width, so a card laid out again
        // without its rows doesn't shorten it twice; laid out again, its arrow sits at its new end.
        val end = dropdown.left + dropdown.measuredWidth + shift
        if (dropdown.right != end) dropdown.layout(dropdown.left, dropdown.top, end, dropdown.bottom)
        arrow.offsetLeftAndRight(dropdown.width - dropdown.paddingRight - arrow.right)

        // GeckoView starts the value at 47.5 px at hdpi. Resolve a half-pixel tie toward
        // the start so the first ink of "Eco" lands at x=49. Only move the label's box.
        val actions = actionsExactBox() ?: return
        val start = actions[0] + VALUE_INSET_DP * ctx.dp
        current.offsetLeftAndRight(kotlin.math.ceil(start - 0.5).toInt() - current.left)
    }

    /** `formatEntityState(entity, option)`: the option's label as HA translates it, else the option itself. */
    private fun optionLabel(s: EntityState, option: String): String =
        HaDisplay.stateLabel(s.copy(state = option)) ?: option

    /** The entity's `options`. */
    fun options(): List<String> =
        (eid?.let { ctx.store[it] }?.attributes?.get("options") as? List<*>)?.mapNotNull { it?.toString() }.orEmpty()

    /**
     * Picks [option] as the dropdown does: select-option-control.ts `_selectChanged` sends only another option. From
     * HA 2026.3 its `ha-control-select-menu` shows the entity's state and keeps no pick of its own, so the dropdown
     * waits for HA's state.
     */
    fun choose(option: String) {
        val id = eid ?: return
        if (option == ctx.store[id]?.state) return
        val domain = if (id.substringBefore('.') == "input_select") "input_select" else "select"
        call(domain, "select_option") { it.put("option", option) }
    }

    private fun showMenu() {
        val opts = options()
        if (opts.isEmpty()) return
        val s = eid?.let { ctx.store[it] }
        runCatching {
            PopupMenu(ctx.context, dropdown).apply {
                opts.forEachIndexed { i, o -> menu.add(0, i, i, s?.let { optionLabel(it, o) } ?: o) }
                setOnMenuItemClickListener { item -> choose(opts[item.itemId]); true }
            }.show()
        }
    }

    override fun render(s: EntityState?) {
        // `--rgb-state-entity`: Mushroom's blue. The state shows under the name as well as in the dropdown.
        val icon = MdiIcons.resolveIconName(null, s).takeIf { s != null } ?: "mdi:format-list-bulleted"
        // select-card.ts `renderIcon`: `.disabled=${!isActive(stateObj)}` (unavailable, unknown or off).
        val active = s != null && !s.isUnavailable && s.state != "off"
        setShape(icon, BLUE, active)
        // `icon_color` styles mushroom-shape-icon inline (`--icon-color`, `--shape-color`): the icon in the color, its
        // disc at 20 %. A color `rgb(...)` can't read drops both: the icon inherits the text color, and the disc is
        // clear. `.shape.disabled` reads `--icon-color-disabled` and `--shape-color-disabled`, which it doesn't set.
        if (iconColorSet && active) setShapeColor(iconColor)
        // `icon_type: entity-picture`: the entity's picture (`entity_picture_local`, else `entity_picture`) in a
        // mushroom-shape-avatar instead of the icon, when it has one.
        if (appearance.iconType == "entity-picture") {
            setShapePicture(s?.let { (it.attributes["entity_picture_local"] as? String)?.ifEmpty { null } ?: (it.attributes["entity_picture"] as? String)?.ifEmpty { null } })
        }
        // renderStateInfo: HA's formatEntityState ("Unavailable", an option's label).
        setSecondary(s?.formattedState() ?: "…")
        // mushroom-select-option-control is always drawn (hasControls is true); an option that isn't in the list
        // (unavailable, unknown) leaves the box empty.
        current.text = s?.state?.takeIf { st -> (s.attributes["options"] as? List<*>)?.any { it?.toString() == st } == true }
            ?.let { optionLabel(s, it) }.orEmpty()
        controls.visibility = if (s == null) GONE else VISIBLE
    }

    private companion object {
        const val VALUE_INSET_DP = 20f
        val BLUE = 0xFF2196F3.toInt()
    }
}

// ---------------------------------------------------------------------------------------------------------------
// custom:mini-media-player
// ---------------------------------------------------------------------------------------------------------------

internal object MushroomSelectCardSpec : CardSpec(
    type = "custom:mushroom-select-card",
    build = { MushroomSelectCardView(ctx, card) },
    masonry = MushroomBaseSizes.MASONRY,
    gridMinimums = MushroomBaseSizes.GRID_MINIMUMS,
    gridDefaults = MushroomBaseSizes.GRID_DEFAULTS,
    emptyWithoutEntity = true,
)

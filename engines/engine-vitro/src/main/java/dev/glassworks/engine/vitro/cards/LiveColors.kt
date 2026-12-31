/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.R
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.CardModUnset
import dev.glassworks.engine.vitro.theme.CssColors
import dev.glassworks.engine.vitro.theme.CssVariables
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardShape
import dev.glassworks.engine.vitro.ui.CardModSizes
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ContainedCard
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.endOnDrop
import dev.glassworks.engine.vitro.ui.styleVars

/**
 * A card-mod template and the declarations between it and a reader. Only a subtree with a template
 * needs this. A child made after an answer starts with the same colors as one already on screen.
 * The views own their updates so removing a child leaves no references on the parent.
 */
internal class LiveColors(
    private val parent: LiveColors?,
    private var own: Map<String, String>,
    // Only a named theme layer has a parent but no base of its own.
    private val theme: ResolvedTheme? = null,
    private var hostOwn: Map<String, String> = emptyMap(),
) {
    private var inherited: Map<String, String>? = null
    private lateinit var resolved: CssVariables
    internal var subscribed = false
    internal var hasHaCard = false

    /** The text sizes of the card's own template. */
    internal var sizes: CardModSizes.Card? = null
    private var followStop: (() -> Unit)? = null

    /** Claims the card's template subscription for its own surface, ending any wrapper fallback subscription. */
    fun claimSubscription() {
        subscribed = true
        followStop?.invoke()
        followStop = null
    }

    internal fun attachFollow(stop: () -> Unit) {
        followStop?.invoke()
        followStop = stop
    }

    private fun values(): CssVariables {
        val outer = parent?.values() ?: theme?.elementInputs.orEmpty()
        if (inherited !== outer) {
            inherited = outer
            val base = if (hostOwn.isEmpty()) outer else CssVariables(outer, CssVariables.cascade(outer, hostOwn, theme = theme == null))
            resolved = CssVariables(base, CssVariables.cascade(base, own, theme = theme == null))
        }
        return resolved
    }

    // Repeated children commonly use the same theme. Only this read-only layer is shared.
    // The templates on the children still own separate answers.
    private val themes by lazy(LazyThreadSafetyMode.NONE) { java.util.IdentityHashMap<Map<String, String>, LiveColors>() }
    fun themed(rules: Map<String, String>): LiveColors {
        themes[rules]?.let { return it }
        if (themes.size >= 8) themes.clear()
        return LiveColors(this, rules).also { themes[rules] = it }
    }

    operator fun get(name: String): String? = values().local(name)

    // A new answer replaces this card's old declarations. Only the surrounding ones still apply.
    fun surrounding() = parent?.values()

    /** The current resolved variables of this layer, including any template answer already received. */
    fun current(): CssVariables = values()

    /** A child built after an answer starts with that same radius. Withdrawal restores the built surface. */
    fun refreshSurface(view: CardSurface) {
        val css = view.activeCardCss.orEmpty()
        val mod = view.activeCardMod
        val live = if (view.cardScope.ownColors) surrounding() ?: values() else values()
        val applied = view.cardTheme.cardShape
        val base = view.cardScope.theme
        val changed = mod.inputs.any { (key, before) -> live[key] != before }
        val ownShape = mod.declarations
        val sheetChanged = base.sheet?.resolve(ownShape, view.cardScope.cardVars, live)?.let { it.cardMod != view.cardTheme.cardMod } == true
        val inkChanged = view.cardTheme.cardBorderUsesInk &&
            CardShape.borderInk(view.cardScope, ownShape, live, view.cardTheme) != view.cardTheme.cardBorderColor
        if (changed || sheetChanged || inkChanged || CardShape.NAMES.any { applied[it] != (ownShape[it] ?: live.shape(it, base) ?: base.cardShape[it]) }) {
            view.applyStyleCss(css, live)
        }
    }

    fun answer(view: View, vars: Map<String, String>, inkChanged: Boolean = false, hostVars: Map<String, String> = emptyMap()) {
        // A web card takes its template itself.
        if (view !is WebIslandCardView) sizes?.answered(if (hostVars.isEmpty()) vars else hostVars + vars)
        if (own == vars && hostOwn == hostVars && !inkChanged) return
        own = vars
        hostOwn = hostVars
        inherited = null
        fun visit(v: View) {
            if (v is CardSurface && v !== view) v.cardScope.colors?.refreshSurface(v)
            (v.getTag(R.id.vitro_colors) as? Runnable)?.run()
            if (v is ViewGroup) for (i in 0 until v.childCount) visit(v.getChildAt(i))
        }
        visit(view)
    }
}

/** CSS opacity scales a translucent color's own alpha. CardSurface.withAlpha replaces it. */
internal fun inkOpacity(color: Int, opacity: Float): Int =
    CardSurface.withAlpha(color, opacity * Color.alpha(color) / 255f)

/** A live layer replaces what was known at build time, including when a template withdraws a value. */
private fun VitroCardContext.localColor(name: String): String? =
    if (scope.colors == null) cardVars[name] else scope.colors?.get(name)

/**
 * Resolves a card-local custom property [value] for a non-inherited paint property (`background-color:`,
 * SVG `stroke:`, shorthand `border:`):
 * - Parseable CSS color -> that ARGB.
 * - `currentcolor` -> [cardInk] (valid CSS color).
 * - Browser-valid color Vitro's parser cannot evaluate (system colors, unsupported `color-mix()` / color-4 /
 *   relative functions) -> [primaryInk] (keeps what main draws; only browser-invalid values turn transparent, #5642).
 * - Browser-invalid, `initial`, or empty -> null (caller uses its CSS fallback or [Color.TRANSPARENT]).
 */
private fun VitroCardContext.resolvedPaintColor(name: String, value: String): Int? {
    cssVarColor(name, value)?.let { return it }
    val computed = cssVar(name, value) ?: return null
    if (computed.equals("currentcolor", ignoreCase = true)) return cardInk
    if (CardModUnset.isBrowserReadableColor(computed)) return primaryInk
    return null
}

/** A background with an invalid color becomes transparent. `currentcolor` and browser-readable colors stay visible. */
internal fun VitroCardContext.localFill(name: String, default: Int): Int {
    val value = localColor(name) ?: return default
    return resolvedPaintColor(name, value) ?: Color.TRANSPARENT
}

/** ha-chart-base.ts uses the surface first for the halo around text, unlike a tooltip. */
internal fun VitroCardContext.chartTextBorder(surface: Int): Int {
    val name = "ha-card-background"
    val own = localColor(name)
    if (own != null) cssVar(name, own)?.let { return CssColors.parse(it) ?: Color.TRANSPARENT }
    else if (name in theme.themeDeclared && name in theme.vars) return surface
    return localFill("card-background-color", surface)
}

internal fun VitroCardContext.colorOverride(name: String): Int? {
    val value = localColor(name) ?: return null
    return cssVarColor(name, value) ?: if (name == "primary-text-color") scope.hostInk?.invoke() ?: theme.hostText else primaryInk
}

/** Missing component colors take the component's fallback. An invalid color inherits the surrounding text. */
internal fun VitroCardContext.componentInk(name: String): Int? {
    val value = localColor(name) ?: theme.vars[name] ?: return null
    val computed = cssVar(name, value) ?: return null
    return CssColors.parse(computed) ?: primaryInk
}

private fun VitroCardContext.themeColor(name: String): Int = theme.color(name)

/** Non-inherited paint override (`background-color:`, SVG `stroke:`): browser-invalid, empty or `initial` draws nothing (#5642). */
internal fun VitroCardContext.paintOverride(name: String): Int? {
    val value = localColor(name) ?: return null
    return resolvedPaintColor(name, value) ?: Color.TRANSPARENT
}

/**
 * Non-inherited paint (`background-color:`, SVG `stroke:`): card-local value or the theme default.
 * Browser-invalid, empty or `initial` draws [Color.TRANSPARENT]; `currentcolor` and browser-readable colors stay visible.
 * Pass a literal name so ThemeDefaultsTest checks both modes.
 */
internal fun VitroCardContext.livePaint(name: String): Int = paintOverride(name) ?: themeColor(name)

/**
 * CSS `border` shorthand color (`border-top: 1px solid var(--<name>[, <fallback>])`):
 * - `currentcolor` -> [cardInk]; browser-readable unreadable color -> [primaryInk].
 * - `initial` or unresolvable `var(--missing)`: [fallback] (`Color.TRANSPARENT` when the rule has none; `#e8e8e8` for `ha-card`'s `.card-actions`).
 * - empty (`--x: ;`): valid shorthand without a color (`1px solid `), so it uses `currentcolor` ([cardInk]).
 * - browser-invalid token (`banana`): shorthand is IACVT (`0px none`), so [Color.TRANSPARENT].
 */
internal fun VitroCardContext.shortBorderColor(name: String, fallback: Int = Color.TRANSPARENT): Int {
    val value = localColor(name) ?: return themeColor(name)
    resolvedPaintColor(name, value)?.let { return it }
    return when {
        value.isEmpty() -> cardInk
        value.equals("initial", ignoreCase = true) -> fallback
        else -> Color.TRANSPARENT
    }
}

/**
 * Non-inherited paint with an explicit CSS `var(--<name>, <fallback>)` default (e.g. `ha-label-badge`'s
 * `background-color: var(--label-badge-background-color, white)`): `initial`/missing uses [fallback],
 * `currentcolor`/browser-readable stays visible, while empty or a browser-invalid token is IACVT ([Color.TRANSPARENT]).
 */
internal fun VitroCardContext.livePaintOr(name: String, fallback: Int): Int {
    val value = localColor(name) ?: return themeColor(name)
    resolvedPaintColor(name, value)?.let { return it }
    return if (value.equals("initial", ignoreCase = true)) fallback else Color.TRANSPARENT
}

/** Component paint variable (`background-color: var(--<name>, ...)`): missing/`initial` falls through (null), empty/browser-invalid is transparent. */
internal fun VitroCardContext.componentPaint(name: String): Int? {
    val value = localColor(name) ?: theme.vars[name] ?: return null
    if (value.isEmpty()) return Color.TRANSPARENT
    val computed = cssVar(name, value) ?: return null
    CssColors.parse(computed)?.let { return it }
    if (computed.equals("currentcolor", ignoreCase = true)) return cardInk
    if (CardModUnset.isBrowserReadableColor(computed)) return primaryInk
    return Color.TRANSPARENT
}

/** `border-color: color-mix(in srgb, var(--<name>) 30%, transparent)`: 30% of valid color, else `currentcolor` ([cardInk]) on IACVT. */
internal fun VitroCardContext.mixOutline(name: String, fill: Int): Int {
    val local = localColor(name) ?: return inkOpacity(fill, 0.3f)
    return if (resolvedPaintColor(name, local) == null) cardInk else inkOpacity(fill, 0.3f)
}

/** Card-local value or the theme default. Pass a literal name so ThemeDefaultsTest checks both modes. */
internal fun VitroCardContext.liveColor(name: String): Int = colorOverride(name) ?: themeColor(name)

internal val VitroCardContext.primaryInk: Int get() = colorOverride("primary-text-color")
    ?: if (scope.hostInk != null && "primary-text-color" in theme.themeDeclared && CssColors.parse(theme.vars["primary-text-color"].orEmpty()) == null) {
        scope.hostInk?.invoke() ?: theme.hostText
    } else theme.primaryTextColor

/** Computed CSS `color` of this card's own `ha-card` (`color:` from card_mod, else `--primary-text-color`). */
internal val VitroCardContext.cardInk: Int get() = scope.surfaceColor ?: primaryInk
internal val VitroCardContext.secondaryInk: Int get() = colorOverride("secondary-text-color") ?: theme.secondaryTextColor
internal val VitroCardContext.iconInk: Int get() = colorOverride("state-icon-color") ?: theme.stateIconColor

internal inline fun VitroCardContext.onColors(view: View, crossinline update: () -> Unit) {
    if (scope.colors != null) view.setTag(R.id.vitro_colors, Runnable { update() })
}

internal fun VitroCardContext.followTitle(root: View) {
    fun visit(v: View) {
        if (v.tag === CARD_TITLE || v.tag === CARD_TITLE_IN_ITS_FONT) {
            when (v) {
                is TextView -> onColors(v) { v.setTextColor(titleColor()) }
                is MdiIconView -> onColors(v) { v.tintColor = titleColor() }
            }
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) {
            val child = v.getChildAt(i)
            if (child !is CardSurface && child !is ContainedCard) visit(child)
        }
    }
    visit(root)
}

/** A stack has no CardSurface to subscribe for it. Its own shadow root has no ha-card either. */
internal fun VitroCardContext.followStack(root: View, card: CardConfig, template: String) {
    val colors = scope.colors ?: return
    if (colors.subscribed) return
    colors.subscribed = true
    fun subscribe() = subscribeCardModTemplate(template, card.source) { css ->
        val mod = ThemeResolver.cardStyleForLayout(card.raw, colors.surrounding() ?: styleVars(), theme, css, hasHaCard = colors.hasHaCard)
        colors.answer(root, mod.rawCardCustomProperties, hostVars = mod.rawHostCustomProperties)
    }
    var end: (() -> Unit)? = subscribe()
    var active = true
    fun stop() {
        end?.invoke()
        end = null
    }
    fun release() {
        active = false
        stop()
    }
    colors.attachFollow(::release)
    root.endOnDrop(::release)
    root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { if (active && end == null) end = subscribe() }
        override fun onViewDetachedFromWindow(v: View) = stop()
    })
}

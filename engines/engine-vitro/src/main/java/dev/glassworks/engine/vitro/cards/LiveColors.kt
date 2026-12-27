/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.R
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.CssColors
import dev.glassworks.engine.vitro.theme.ElementThemes
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardShape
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
    private val theme: ResolvedTheme? = null,
) {
    private var inherited: Map<String, String>? = null
    private var resolved: Map<String, String> = emptyMap()

    // Compute each alias where it is declared. A child's --brand cannot change the meaning of an
    // inherited --ink: var(--brand). Children share this snapshot until a declaration above changes.
    private fun values(): Map<String, String> {
        val outer = parent?.values() ?: emptyMap()
        if (inherited === outer) return resolved
        inherited = outer
        resolved = when {
            own.isEmpty() -> outer
            own.values.none { "var(" in it } -> outer + own
            else -> {
                val source = theme?.elementInputs.orEmpty().toMutableMap()
                for ((key, value) in outer) {
                    if (value.equals("initial", true)) source.remove(key) else source[key] = value
                }
                val invalid = ElementThemes.invalid(own, source.keys)
                val scope = (source + own) - invalid
                outer + own.mapValues { (name, raw) ->
                    if (name in invalid) "initial" else ThemeResolver.resolveValue(raw, scope, 0)
                }
            }
        }
        return resolved
    }

    operator fun get(name: String): String? = values()[name]

    // A new answer replaces this card's old declarations. Only the surrounding ones still apply.
    fun surrounding() = parent?.values()

    /** A child built after an answer starts with that same radius. Withdrawal restores the built surface. */
    fun refreshSurface(view: CardSurface) {
        val css = view.activeCardCss.orEmpty()
        val live = values()
        val applied = view.cardTheme.cardShape
        val base = view.cardScope.theme.cardShape
        if ("var(" in css || CardShape.NAMES.any { applied[it] != (live[it] ?: base[it]) }) {
            view.applyStyleCss(css, live)
        }
    }

    fun answer(view: View, vars: Map<String, String>) {
        if (own == vars) return
        own = vars
        inherited = null
        fun visit(v: View) {
            if (v is CardSurface && v !== view) v.cardScope.colors?.refreshSurface(v)
            (v.getTag(R.id.vitro_colors) as? Runnable)?.run()
            if (v is ViewGroup) for (i in 0 until v.childCount) visit(v.getChildAt(i))
        }
        visit(view)
    }
}

/** Keep the common case on the theme's already parsed colors. */
internal fun VitroCardContext.colorOverride(name: String): Int? {
    val live = scope.colors
    val value = (if (live == null) cardVars[name] else live[name]) ?: return null
    val computed = cssVar(name, value) ?: return null
    // var() only tries another variable for a missing value. A set value such as "banana"
    // stops that chain and invalidates color, which inherits the surrounding text color.
    return CssColors.parse(computed) ?: if (name == "primary-text-color") null else primaryInk
}

/** A component's own color variable comes before its fallback to the surrounding text. */
internal fun VitroCardContext.componentInk(name: String): Int? =
    colorOverride(name) ?: theme.vars[name]?.let { cssVarColor(name, it) }

internal val VitroCardContext.primaryInk: Int get() = colorOverride("primary-text-color") ?: theme.primaryTextColor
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
    fun subscribe() = subscribeCardModTemplate(template, card.source) { css ->
        colors.answer(root, ThemeResolver.cardStyleForLayout(card.raw, styleVars(), theme, css).rawCustomProperties)
    }
    var end: (() -> Unit)? = subscribe()
    fun stop() {
        end?.invoke()
        end = null
    }
    root.endOnDrop(::stop)
    root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { if (end == null) end = subscribe() }
        override fun onViewDetachedFromWindow(v: View) = stop()
    })
}

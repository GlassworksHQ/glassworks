/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.GridTemplateAreas
import dev.glassworks.engine.vitro.model.LayoutGrids
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.CssLength
import dev.glassworks.engine.vitro.theme.CssVarCalls
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.holds
import dev.glassworks.engine.vitro.ui.releaseBuildListeners
import dev.glassworks.engine.vitro.ui.releaseIslandsIn
import org.json.JSONObject

/**
 * `_createCard`: a layout-card in a view makes its cards without Home Assistant's hui-card, which is what reads a card's
 * `visibility`. As a view's own layout it's given the view's cards, each in its hui-card, so there it's read.
 */
internal fun layoutCardConfig(card: CardConfig): CardConfig = card.copy(childCards = card.childCards.map { it.copy(visibility = emptyList()) })

/** A grid's [layout] in the page's window now ([LayoutGrids.now]). */
internal fun layoutCardGridNow(ctx: VitroCardContext, layout: JSONObject): JSONObject =
    LayoutGrids.now(layout) { ctx.holds(listOf(VisibilityCondition.Screen(it))) }

/**
 * `_shouldShow` (base-layout.ts, then grid.ts and base-column-layout.ts): `view_layout.show` is `always`, `never`, or
 * says beside which sidebar and at which screen width the card shows. An `always_hidden` sidebar is neither.
 */
internal fun layoutCardShows(ctx: VitroCardContext, child: CardConfig): Boolean {
    val show = child.raw.optJSONObject("view_layout")?.opt("show")
    if (show !is JSONObject) return show != "never"
    val dock = ctx.scope.sidebar.dock()
    if (show.opt("sidebar") == "shown" && dock == "auto" || show.opt("sidebar") == "hidden" && dock == "docked") return false
    val query = (show.opt("mediaquery") as? String)?.takeIf { it.isNotEmpty() } ?: return true
    return ctx.holds(listOf(VisibilityCondition.Screen(query)))
}

/** [card] is hidden now. It's built again when it comes back: a web card's page closes once it leaves the screen. */
internal fun MutableMap<CardConfig, View>.dropHidden(card: CardConfig) {
    val view = remove(card) ?: return
    (view.parent as? ViewGroup)?.removeView(view)
    releaseIslandsIn(view)
    releaseBuildListeners(view)
}

internal fun JSONObject.cssBoxText(key: String): String? = when (val v = opt(key)) {
    is String -> v.ifEmpty { null }
    is Number -> v.toString()
    else -> null
}

/** The gap [layout] sets, the variables in force for it ([vars]) in it; a variable that isn't there leaves none, as in the browser. Null: none is set. */
internal fun gapText(layout: JSONObject, vars: Map<String, String>): String? {
    val raw = layout.cssBoxText("grid-gap") ?: layout.text("gap") ?: layout.text("grid-column-gap") ?: return null
    return if (CssVarCalls.contains(raw)) MdCascade.resolveVars(raw, emptyMap(), vars) ?: "0" else raw
}

/** The rows' gap of [gap] ([gapText]): its first value. Null when Vitro can't read it. */
internal fun rowGap(gap: String?, emFontDp: Float = 14f): Float? =
    gap?.let(GridTemplateAreas::splitTopLevel)?.firstOrNull()?.let { parseGapToken(it, emFontDp) }

/** The columns' gap of a two-value `grid-gap` (`8px 16px`: the rows' first, then the columns'); null for one value. */
internal fun columnGap(gap: String?, emFontDp: Float = 14f): Float? =
    gap?.let(GridTemplateAreas::splitTopLevel)?.takeIf { it.size == 2 }?.get(1)?.let { parseGapToken(it, emFontDp) }

/** Whether Vitro can read each value of [gap] ([gapText]). */
internal fun readsGap(gap: String): Boolean =
    GridTemplateAreas.splitTopLevel(gap).let { v -> v.size in 1..2 && v.all { parseGapToken(it, 14f) != null } }

/** A `calc()` of numbers and lengths Vitro reads. [MdCascade.length] leaves out a unit it doesn't know: `2vw + 8px` would be 10. */
private val READ_CALC = Regex("""(?:calc(?=\()|[()*/+\-\s]|(?:\d+\.?\d*|\.\d+)(?:px|em|rem|pt)?(?![\w.%]))+""")

private fun parseGapToken(tok: String, emFontDp: Float): Float? {
    val s = tok.lowercase(java.util.Locale.ROOT)
    return when {
        s == "0" || s == "0px" || s == "0em" -> 0f
        // Not a percentage: it would be of the grid's own size.
        s.startsWith("calc(") -> if (READ_CALC.matches(s)) MdCascade.length(s, emFontDp, 0f)?.coerceAtLeast(0f) else null
        s.endsWith("rem") -> CssLength.parse(s, allowPercent = false)?.toDp()
        s.endsWith("px") -> s.removeSuffix("px").toFloatOrNull()
        s.endsWith("em") -> s.removeSuffix("em").toFloatOrNull()?.let { it * emFontDp }
        else -> null
    }
}

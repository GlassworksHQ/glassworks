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

/** The keys of a grid's `layout` that set its gaps: the script reads no other ([LayoutGrids.now]), so a `gap` or `row-gap` sets none. */
internal val GRID_GAPS = listOf("grid-gap", "grid-row-gap", "grid-column-gap")

/** The keys that say what [layout]'s row gap and column gap are: the last to set each, as the script sets one after another. */
internal fun gridGapKeys(layout: JSONObject): Set<String> {
    val keys = layout.keys().asSequence().filter { it in GRID_GAPS }.toList()
    return setOfNotNull(keys.lastOrNull { it != "grid-column-gap" }, keys.lastOrNull { it != "grid-row-gap" })
}

/** A grid's gaps as its CSS writes them; null: none. [read]: Vitro can read every value set, one that another goes over as well. */
internal class GridGaps(val rows: String?, val columns: String?, val read: Boolean)

/** The gaps [layout] sets, key by key as the script does: a later one goes over an earlier one. A variable that isn't there leaves none, as in the browser. */
internal fun gridGaps(layout: JSONObject, vars: Map<String, String>): GridGaps {
    var rows: String? = null
    var columns: String? = null
    var read = true
    for (key in layout.keys()) {
        if (key !in GRID_GAPS) continue
        val raw = layout.cssBoxText(key)
        val values = raw?.let { if (CssVarCalls.contains(it)) MdCascade.resolveVars(it, emptyMap(), vars) ?: "0" else it }?.let(GridTemplateAreas::splitTopLevel)
        if (values != null && (values.size !in 1..(if (key == "grid-gap") 2 else 1) || values.any { gapDp(it) == null })) read = false
        if (key != "grid-column-gap") rows = values?.firstOrNull()
        if (key != "grid-row-gap") columns = values?.lastOrNull()
    }
    return GridGaps(rows, columns, read)
}

/** [gap] in dp; null when there's none or Vitro can't read it. */
internal fun gapDp(gap: String?, emFontDp: Float = 14f): Float? = gap?.let { parseGapToken(it, emFontDp) }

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

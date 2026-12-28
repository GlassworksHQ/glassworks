/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.EmptyCardView
import dev.glassworks.engine.vitro.ui.VitroCardContext

/**
 * Native `custom:mod-card`, ported from `thomasloven/lovelace-card-mod` v4.2.1 (`src/mod-card.ts` l. 4–85;
 * `src/patch/hui-card.ts` l. 16–32; `src/patch/ha-card.ts` l. 15–39).
 *
 * - Renders `<ha-card modcard> ${this.card} </ha-card>` (l. 72–74) with [NO_STYLE] (`background: none; box-shadow:
 *   none; border: none; transition: none;`, l. 4–10) prepended to `card_mod.style` (l. 23–31), so the wrapper is
 *   transparent, borderless and shadowless by default while any `card_mod` declaration on the `mod-card` overrides it
 *   and CSS custom properties / `font-family` inherit to the child card.
 * - The child card is built via `helpers.createCardElement(config.card)` (l. 41–48), keeping its own `card_mod`
 *   independently on its own surface (`src/patch/ha-card.ts`). Because `mod-card` skips `hui-card`, HA ignores
 *   `visibility` on the inner card (`native-options.json` `@modCardChild` sends such configs to fallback).
 * - `getCardSize()` (l. 76–84) returns `report_size` when truthy; otherwise `shadowRoot.querySelector("ha-card card-maker")`
 *   never matches in v4.2.1 (no `<card-maker>` is rendered), so it returns `1`.
 */
class ModCardView(
    ctx: VitroCardContext,
    private val config: CardConfig,
    build: CardBuilder,
) : CardSurface(ctx) {
    /** The wrapped child card view, or an empty view when `card` is missing (HA renders an empty transparent `<ha-card modcard>`). */
    val child: View

    /** Its own comes first: the same `<style>` holds both. */
    override fun withOwnCss(style: String?): String = if (style == null) NO_STYLE else "$NO_STYLE\n$style"

    init {
        // HA's ha-card has no `overflow: hidden`; children painting past their slot aren't clipped by the wrapper.
        clipChildren = false
        clipToPadding = false
        // Without `card:`, mod-card calls createCardElement(undefined), which throws before assigning `this.card`,
        // leaving an empty transparent `<ha-card modcard>` that draws nothing.
        child = config.childCards.firstOrNull()?.let(build) ?: EmptyCardView(ctx.context)
        // Build the child while it can still inherit the wrapper's color. The base style clears it
        // until the builder applies the full card_mod (or its template resolves).
        applyStyleCss(NO_STYLE)
        addView(child, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    // card-mod padding on mod-card's ha-card pads around the child without clearing the child's own padding.
    override fun clearDefaultInnerPadding() = Unit

    companion object {
        /** `src/mod-card.ts` lines 4–10 (lovelace-card-mod v4.2.1). */
        const val NO_STYLE = """ha-card {
  background: none;
  box-shadow: none;
  border: none;
  transition: none;
}"""
    }
}

internal object ModCardSpec : CardSpec(
    type = "custom:mod-card",
    build = { ModCardView(ctx, card, childBuilder) },
    // lovelace-card-mod v4.2.1 `src/mod-card.ts` lines 76–84: `if (this._config.report_size) return this._config.report_size;`
    // else `shadowRoot.querySelector("ha-card card-maker")` is null (render() outputs `<ha-card modcard>${this.card}</ha-card>`), returning 1.
    // Note: HA's masonry `computeCardSize` adds string `report_size` values via JS `+` (concatenating `"05"`), whereas
    // Vitro coerces numeric strings accepted by native-options.json's `range` schema to numbers.
    masonry = MasonrySize.Live {
        val parsed = when (val v = raw.opt("report_size")) {
            is Number -> v.toDouble()
            is String -> v.trim().toDoubleOrNull()
            else -> null
        }
        parsed?.takeIf { it.isFinite() && it != 0.0 } ?: 1.0
    },
)

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.HaConfigErrors
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject

/** An entities card's `header` and `footer` (#861): HA's buttons, graph and picture header and footer, drawn natively. */
internal object EntitiesHeaderFooter {
    /**
     * [raw]'s `header` and `footer` as drawn, made before the rows: a drawn header puts its `.header-footer` before
     * `#states`, so a leading section row keeps its divider and label margin (`#states:first-child` no more).
     */
    fun parts(ctx: VitroCardContext, raw: JSONObject, observe: (String, (EntityState?) -> Unit) -> Unit): Parts = Parts(
        ctx,
        raw.optJSONObject("header")?.let { headerFooter(ctx, it, footer = false, observe) },
        raw.optJSONObject("footer")?.let { headerFooter(ctx, it, footer = true, observe) },
    )

    /**
     * An entity card's [footer] of buttons, a graph or a picture. hui-entity-card.ts doesn't tell it that it's a footer (an
     * entities card sets its `type`), so its buttons have no divider and their own 8 px over and under them.
     */
    fun entityFooter(ctx: VitroCardContext, footer: JSONObject, observe: (String, (EntityState?) -> Unit) -> Unit): View? =
        if (footer.text("type") == "buttons") buttons(footer)?.let { SpecialRows.buttonsBase(ctx, it, observe, side = 12f, top = 8f, bottom = 8f) }
        else headerFooter(ctx, footer, footer = true, observe)

    /** An entities card's drawn [header] and [footer] (either may be null). */
    class Parts(private val ctx: VitroCardContext, val header: View?, private val footer: View?) {
        /** The graphs, whose redraw waits with the card. */
        private val graphs = listOfNotNull(header, footer).filterIsInstance<GraphFooterView>()

        fun setPaused(paused: Boolean) = graphs.forEach { it.setPaused(paused) }

        /** Neither a header nor a footer: the card is its column ([around]). */
        val none: Boolean get() = header == null && footer == null

        /**
         * [col], the card's title and `#states`, with the header above it and the footer below, and the height the
         * card gives it: `ha-card` is a column whose `#states` takes the height left (`flex: 1`), so a card stretched
         * taller keeps its footer at the bottom. Without either, [col] itself, as tall as its content.
         */
        fun around(col: View): Pair<View, Int> {
            if (header == null && footer == null) return col to WRAP_CONTENT
            val card = Stack(ctx, col, footer)
            // `.header:not(:has(> hui-buttons-header-footer)) { margin-bottom: 16px }`: a graph's or picture's; the
            // buttons' divider has it.
            header?.let { h ->
                card.addView(h, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    if (h is GraphFooterView || h is PictureHeaderFooterView) bottomMargin = ctx.px(16f)
                })
            }
            card.addView(col, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            // `.footer { margin-top: -16px }`: over `#states`' bottom padding (the buttons' divider margin stands in for it).
            footer?.let { card.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = -ctx.px(FOOTER_OVERLAP) }) }
            return card to MATCH_PARENT
        }
    }

    /** `.footer`'s `margin-top: -16px`, in CSS px. */
    private const val FOOTER_OVERLAP = 16f

    /**
     * ha-card's column. Android's LinearLayout counts a child's height and margins only when they lengthen the column
     * (`max(total, total + child)`), so a footer shorter than its -16 px margin (a wide picture on a narrow card) would
     * leave the card ending at `#states`' padding. HA's flex column ends at the footer, `#states`' empty padding under
     * it: the column is that much shorter, unless its height was given.
     */
    private class Stack(private val ctx: VitroCardContext, private val col: View, private val footer: View?) : LinearLayout(ctx.context) {
        init { orientation = VERTICAL }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            val f = footer?.takeIf { it.visibility != GONE } ?: return
            val short = ctx.px(FOOTER_OVERLAP) - f.measuredHeight
            if (short <= 0) return
            if (MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.EXACTLY) {
                setMeasuredDimension(measuredWidthAndState, (measuredHeight - short).coerceAtLeast(0))
            } else {
                // A card given its height (a sections grid's rows): `#states { flex: 1 }` takes what's left, which ends
                // the footer at the bottom; `#states`' empty padding reaches past it, clipped.
                col.measure(MeasureSpec.makeMeasureSpec(col.measuredWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(col.measuredHeight + short, MeasureSpec.EXACTLY))
            }
        }
    }

    /**
     * The header or footer [config] asks for: HA's buttons ([buttonsHeaderFooter]); `hui-graph-header-footer`, the
     * entity's history sparkline ([GraphFooterView]) across the card, a fifth of its width tall, with no divider (its
     * setConfig throws for an entity outside `counter`, `input_number`, `number` and `sensor`); or
     * `hui-picture-header-footer`, the image ([PictureHeaderFooterView]; its setConfig throws without one).
     * native-options.json sends what HA refuses, and any other type, to HA's frontend.
     */
    private fun headerFooter(ctx: VitroCardContext, config: JSONObject, footer: Boolean, observe: (String, (EntityState?) -> Unit) -> Unit): View? =
        when (config.optString("type")) {
            "graph" -> config.optString("entity").takeIf { it.isNotBlank() }?.let { GraphFooterView(ctx, config) }
            "picture" -> config.optString("image").takeIf { it.isNotBlank() }?.let { PictureHeaderFooterView(ctx, config) }
            else -> buttonsHeaderFooter(ctx, config, footer, observe)
        }

    /**
     * `hui-buttons-header-footer` (frontend 20261125.1), an entities card's `header` or `footer` of `type: buttons`:
     * `hui-buttons-base` across the whole card (12 px in), 16 px from the card's edge and 8 px from the divider that
     * parts it from the rows: a 1 px `--divider-color` line, 16 px from the rows (`margin: 16px 0`, the header's
     * `margin-top: 0`). Its setConfig gives each entity a tap that toggles (a scene's calls `scene.turn_on`, over a
     * configured one too) and a hold that opens more-info. Null for anything else: those cards stay in HA's.
     */
    fun buttonsHeaderFooter(
        ctx: VitroCardContext,
        config: JSONObject,
        footer: Boolean,
        observe: (String, (EntityState?) -> Unit) -> Unit,
    ): View? {
        if (config.optString("type") != "buttons") return null
        val buttons = buttons(config) ?: return null
        val chips = SpecialRows.buttonsBase(ctx, buttons, observe, side = 12f, top = if (footer) 8f else 16f, bottom = if (footer) 16f else 8f)
        val divider = View(ctx.context).apply { setBackgroundColor(ctx.theme.dividerColor) }
        return FractionalColumn(ctx.context).apply {
            if (footer) {
                addView(divider, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(1f)).apply { topMargin = ctx.px(16f); bottomMargin = ctx.px(16f) })
                addView(chips, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            } else {
                addView(chips, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(divider, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(1f)).apply { bottomMargin = ctx.px(16f) })
            }
        }
    }

    /** A buttons header's or footer's entities as its setConfig reads them, each with its actions; null for a list HA refuses. */
    private fun buttons(config: JSONObject): List<JSONObject>? {
        val arr = config.opt("entities") as? JSONArray ?: return null
        if (HaConfigErrors.processConfigEntities(arr) != null) return null
        val buttons = ArrayList<JSONObject>(arr.length())
        for (i in 0 until arr.length()) {
            val given = when (val e = arr.opt(i)) {
                is String -> JSONObject().put("entity", e)
                is JSONObject -> e
                else -> return null
            }
            val entity = given.optString("entity", "")
            val conf = JSONObject()
                .put("tap_action", JSONObject().put("action", "toggle"))
                .put("hold_action", JSONObject().put("action", "more-info"))
            given.keys().forEach { k -> conf.put(k, given.get(k)) }
            // An action given as null replaces the default, and handleAction opens More Info for no action.
            for (k in listOf("tap_action", "hold_action")) if (given.has(k) && given.isNull(k)) conf.put(k, JSONObject().put("action", "more-info"))
            if (entity.substringBefore('.', "") == "scene") {
                conf.put("tap_action", JSONObject().put("action", "call-service").put("service", "scene.turn_on")
                    .put("target", JSONObject().put("entity_id", entity)))
            }
            buttons += conf
        }
        return buttons
    }
}

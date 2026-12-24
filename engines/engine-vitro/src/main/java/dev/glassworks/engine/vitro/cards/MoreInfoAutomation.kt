/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MirrorFrameLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.hebrewLine
import kotlin.math.roundToInt
import org.json.JSONObject

/** An automation's More Info: HA's state row (its toggle) and `more-info-automation` ([MoreInfoAutomationView]). */
internal object MoreInfoAutomationPresenter : MoreInfoPresenter {
    override val domains = setOf("automation")
    override val padding = MoreInfoPadding.CONTENT

    override fun handOff(entityId: String, state: EntityState?): String? =
        MoreInfoRoute.entityGap(state)

    override fun mount(host: MoreInfoHost, entityId: String, initial: EntityState?): MoreInfoBinding {
        val view = MoreInfoAutomationView(host.ctx, entityId)
        host.body.addView(view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        return MoreInfoBinding(view::update)
    }
}

/**
 * An automation's dialog (HA 20261125.1), inside HA's 24 px `.content`: `state-card-content` (`state-card-toggle`:
 * `state-info` and `ha-entity-toggle`, [MoreInfoStateCard]), 16 px, then `more-info-automation`: a divider 16 px
 * above and below, "Last triggered:" with its `ha-relative-time` (capitalized; "Never" without one) at the row's end,
 * and Run actions (`ha-button` plain, small; disabled while unavailable), 8 px above and below, which runs the actions
 * and skips the conditions (`triggerAutomationActions`).
 */
internal class MoreInfoAutomationView(private val ctx: VitroCardContext, private val entityId: String) : LinearLayout(ctx.context) {
    private val stateCard = MoreInfoStateCard(ctx, entityId)
    private val lastLabel = cssText(ctx, 14f, ctx.theme.primaryTextColor).apply {
        text = "${HaText.ui("ui.card.automation.last_triggered")}:"
        maxLines = 1
    }
    private val lastValue = cssText(ctx, 14f, ctx.theme.primaryTextColor).apply {
        maxLines = 1
        gravity = Gravity.END
    }
    private val run = HaButton(ctx, accent = false, small = true).apply {
        setLabel(HaText.ui("ui.card.automation.trigger"))
        setOnGuardedClick {
            ctx.callService("automation", "trigger", JSONObject().put("entity_id", entityId).put("skip_condition", true), null)
        }
    }

    init {
        orientation = VERTICAL
        // state-card-content's 16 px under it.
        addView(stateCard, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = ctx.px(16f) })
        // hr: a 1 px line in the divider color, 16 px above and below.
        addView(View(ctx.context).apply { setBackgroundColor(ctx.theme.dividerColor) },
            LayoutParams(MATCH_PARENT, ctx.px(1f).coerceAtLeast(1)).apply { topMargin = ctx.px(16f); bottomMargin = ctx.px(16f) })
        val flex = MirrorFrameLayout(ctx.context).apply {
            addView(lastLabel, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL))
            addView(lastValue, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL))
        }
        addView(flex, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        listOf(lastLabel, lastValue).forEach(::styleLine)
        // .actions: 8 px above and below, centred.
        addView(run, LayoutParams(WRAP_CONTENT, ctx.px(32f)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = ctx.px(8f)
            bottomMargin = ctx.px(8f)
        })
    }

    /**
     * Both ends inherit the page direction and sit on GeckoView’s normal line box, its baseline too (#4007): a taller one (#4103)
     * with Hebrew or Thai in it, as `line-height: normal` counts every font it draws with ([hebrewLine]).
     */
    private fun styleLine(tv: android.widget.TextView) {
        val fm = tv.paint.fontMetrics
        val (own, ownAbove) = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, tv.textSize)
        val fonts = listOfNotNull(hebrewLine(tv.text, tv.textSize), HaControlSelectMenu.fallbackLine(tv.paint, tv.text))
        val above = fonts.maxOf { it[0].toFloat() }.coerceAtLeast(ownAbove)
        val line = (above + fonts.maxOf { it[1].toFloat() }.coerceAtLeast(own - ownAbove)).roundToInt()
        if (tv.minHeight != line) tv.minHeight = line
        // A TextView given only an end keeps itself at the top, and TOP or CENTER_VERTICAL is TOP.
        tv.gravity = (tv.gravity and Gravity.VERTICAL_GRAVITY_MASK.inv()) or Gravity.CENTER_VERTICAL
        if (tv !is GeckoCutText) return
        tv.pageParagraph = true
        tv.setNormalLineBox(line, above.roundToInt())
    }

    fun update(s: EntityState?) {
        stateCard.bind(s)
        run.setState(enabled = s != null && s.state != "unavailable", loading = false)
        bindTime(s)
    }

    /** `ha-relative-time` updates itself every minute; the sheet binds every 30 s ([MoreInfoSheet.TIME_REFRESH_MS]). */
    private fun bindTime(s: EntityState?) {
        val at = (s?.attributes?.get("last_triggered") as? String)?.let { EntityStore.parseIsoEpochSeconds(it) }
        lastValue.text = if (at == null) HaText.ui("ui.components.relative_time.never")
        else HaFormat.capitalize(HaFormat.relativeTime((at * 1000).toLong(), ctx.now()))
        styleLine(lastValue)
    }

    internal val runButton: HaButton get() = run
    internal val lastTriggered: String get() = lastValue.text.toString()
}

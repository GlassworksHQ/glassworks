/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.i18n.Catalog
import dev.glassworks.ui.Inter
import org.json.JSONObject

/** HA 20261125.1, more-info-script.ts. HA keeps the service form and Markdown. */
internal object MoreInfoScriptPresenter : MoreInfoPresenter {
    override val domains = setOf("script")
    override val padding = MoreInfoPadding.CONTENT

    private val T = Catalog("vitro")
    fun fieldsReason(): String = T("vitro.handoff.script_fields")

    fun handOffReason(service: JSONObject?): String? = when {
        service == null -> "Script action unavailable"
        ScriptServices.hasFields(service) -> fieldsReason()
        service.text("description") != null -> "Script with a Markdown description"
        else -> null
    }

    private fun current(s: EntityState?) = (s?.attributes?.get("current") as? Number)?.toInt() ?: 0

    // _canRun accepts a script without required fields even at its run limit.
    private fun canRun(s: EntityState?) = s != null && s.state != "unavailable"

    override fun mount(host: MoreInfoHost, entityId: String, initial: EntityState?): MoreInfoBinding {
        val ctx = host.ctx
        val header = MoreInfoStateHeader(ctx, centerRuns = true)
        host.body.addView(header, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val queue = cssLine(ctx, ctx.pageSize(PageSize.M), ctx.theme.secondaryTextColor)
        // .queue reserves 21 CSS px, but its normal line starts at the top of that slot.
        queue.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val fm = queue.paint.fontMetrics
            val above = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, queue.textSize)[1]
            queue.baselineAt(queue.top + Math.round(above))
            queue.centerRunAt(queue.left + queue.width / 2f)
        }
        host.body.addView(queue, LayoutParams(MATCH_PARENT, Math.round(21f * ctx.dp)).apply { bottomMargin = ctx.px(16f) })

        val cancel = ScriptButton(ctx, "mdi:stop")
        val run = ScriptButton(ctx, "mdi:play")
        val group = MirrorLinearLayout(ctx.context)
        group.addView(cancel, LayoutParams(0, MATCH_PARENT, 1f).apply { marginEnd = ctx.px(12f) })
        group.addView(run, LayoutParams(0, MATCH_PARENT, 1f))
        host.body.addView(group, LayoutParams(MATCH_PARENT, ctx.px(40f)))
        // Lookups complete on main. Cancel invalidates all earlier taps, but independent Run taps may queue together.
        var runEpoch = 0
        cancel.setOnGuardedClick {
            runEpoch++
            if (current(ctx.store[entityId]) > 0) {
                ctx.callService("script", "turn_off", JSONObject().put("entity_id", entityId), null)
            }
        }
        run.setOnGuardedClick {
            if (!canRun(ctx.store[entityId])) return@setOnGuardedClick
            // A reload may have added a form since the dialog opened.
            val epoch = runEpoch
            ScriptServices.of(ctx, entityId) { name, service ->
                if (epoch != runEpoch || host.isDismissed || !canRun(ctx.store[entityId])) return@of
                val reason = handOffReason(service)
                if (reason != null) host.inFrontend(entityId, "info", reason)
                else ctx.callService("script", name, null, null)
            }
        }

        return object : MoreInfoBinding {
            override fun release() {
                runEpoch++
            }

            override fun bind(state: EntityState?) {
                val count = current(state)
                val mode = state?.attributes?.get("mode")
                val parallel = mode == "parallel" && count > 1
                val queued = mode == "queued" && count > 1
                val label = when {
                    parallel -> HaText.ui("ui.card.script.running_parallel", "active" to count)
                    count > 0 -> HaText.ui("ui.card.script.running_single")
                    else -> HaText.ui("ui.card.script.idle")
                }
                val at = (state?.attributes?.get("last_triggered") as? String)?.let { EntityStore.parseIsoEpochSeconds(it) }
                header.bind(state, label, changedOverrideMs = at?.let { (it * 1000).toLong() } ?: 0L)
                val waiting = if (queued) HaText.ui("ui.card.script.running_queued", "queued" to count - 1) else ""
                if (queue.text.toString() != waiting) {
                    queue.text = waiting
                    queue.requestLayout()
                }
                cancel.bind(if (queued || parallel) HaText.ui("ui.card.script.cancel_all") else HaText.ui("ui.card.script.cancel"), count > 0)
                run.bind(HaText.ui("ui.card.script.run"), canRun(state))
            }
        }
    }
}

/** ha-control-button with a visible label. Its ::before fill paints over both the text and the slotted icon. */
private class ScriptButton(private val ctx: VitroCardContext, name: String) : LinearLayout(ctx.context) {
    private val side = ctx.px(20f)
    private val stop = if (name == "mdi:stop") ColorDrawable() else null
    private val icon = if (stop != null) {
        // mdiStop is a square from 6 to 18 of 24. Snap its two edges inside the SVG viewport:
        // translating the alpha layer by half a pixel would filter the edges a second time.
        val start = Math.round(side / 4f)
        val end = side - Math.round(3 * side / 4f)
        View(ctx.context).apply { background = InsetDrawable(stop, start, start, end, end) }
    } else MdiIconView(ctx.context).apply { setIcon(name, ctx.theme.primaryTextColor) }
    private val label = cssLine(ctx, ctx.pageSize(PageSize.M), ctx.theme.primaryTextColor, Inter.MEDIUM)
    private val fill = GradientDrawable().apply {
        cornerRadius = ctx.px(8f).toFloat()
        setColor(CardSurface.withAlpha(disabledColor(ctx), 0.2f))
    }

    init {
        gravity = Gravity.CENTER
        VitroAccess.role(this, A11yRole.BUTTON)
        label.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        label.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        icon.alpha = 0.95f
        addView(icon, LayoutParams(side, side).apply { marginEnd = ctx.px(4f) })
        addView(label, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        applyHaRipple(this, ctx.px(8f).toFloat(), ctx.theme.dark)
    }

    fun bind(text: String, enabled: Boolean) {
        contentDescription = text
        label.text = text
        isEnabled = enabled
        val color = if (enabled) ctx.theme.primaryTextColor else ctx.theme.disabledTextColor
        label.setTextColor(color)
        if (icon is MdiIconView) icon.tintColor = color else stop?.color = color
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // ha-control-button centers the icon, gap and unrounded label advance as one flex group.
        val rtl = pageRtl(this)
        val gap = (icon.layoutParams as LayoutParams).marginEnd
        val slot = icon.width + gap
        val advance = label.centerRunAt((width + if (rtl) -slot else slot) / 2f)
        val start = (width - slot - advance) / 2f
        // Its `margin-right: 4px` is on that side in both, so in RTL it's beyond the icon, and the label is right beside it.
        val x = if (rtl) width - start - slot else start
        icon.offsetLeftAndRight(Math.round(x) - icon.left)
        // A label Android's ellipsis cuts fills the room beside the icon's slot, where the row put it (centerRunAt leaves
        // it there): right of the slot. In RTL the icon is at the right end, so the label moves left by the slot.
        val l = label.layout
        if (rtl && (l == null || l.lineCount != 1 || l.getEllipsisCount(0) != 0)) label.translationX = -slot.toFloat()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        fill.setBounds(0, 0, width, height)
        fill.draw(canvas)
    }
}

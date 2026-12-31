/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.TileCardView.Companion.featureFill
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaIntl
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.i18n.Catalog
import org.json.JSONObject
import java.util.TimeZone

private val T = Catalog("vitro")

internal fun TileCardView.buildTimeSet(cfg: JSONObject, entityId: String): View =
    TileTimeSet(cardContext, entityId, cfg.text("time_format")).also { row ->
        featureBinders += row::bind
        featurePausers += { if (it) HaSelectMenuBox.closeOptionsUnder(row) }
    }

/** hui-time-set-card-feature. The row always reads hour first, even when the page is RTL. */
internal class TileTimeSet(
    private val ctx: VitroCardContext,
    private val entityId: String,
    private val format: String?,
) : LinearLayout(ctx.context) {
    private val model = TimeSetModel()
    private val gap = (4 * ctx.dp + .5f).toInt()
    private var twelve = false
    private val hour = Menu { value, old ->
        val h = value.toInt()
        old.copy(hour = if (twelve) h % 12 + (if (old.hour >= 12) 12 else 0) else h)
    }
    private val minute = Menu { value, old -> old.copy(minute = value.toInt()) }
    private val period = Menu { value, old -> old.copy(hour = old.hour % 12 + (if (value == "PM") 12 else 0)) }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutDirection = LAYOUT_DIRECTION_LTR
        addView(hour, LayoutParams(0, MATCH_PARENT, 1f))
        addView(textView(ctx, ctx.pageSize(PageSize.L), ctx.secondaryInk, ctx.pageWeight(PageWeight.NORMAL)).apply {
            text = ":"
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = gap; rightMargin = gap })
        addView(minute, LayoutParams(0, MATCH_PARENT, 1f))
        addView(period, LayoutParams(0, MATCH_PARENT, 1f).apply { leftMargin = gap })
    }

    fun bind(state: EntityState?) {
        val current = state?.takeIf(TimeSetModel::supports)
        model.report(current)
        visibility = if (current == null) GONE else VISIBLE
        if (current == null) {
            HaSelectMenuBox.closeOptionsUnder(this)
            return
        }
        val locale = HaLocale.current
        twelve = HaFormat.useAmPm(if (format == null) locale else locale.copy(timeFormat = format))
        val enabled = !TimeSetModel.disabled(current)
        val time = model.time
        val h = time?.hour?.let { if (twelve) (it + 11) % 12 + 1 else it }
        hour.show(enabled, label("hour", T("vitro.time.hour")), if (twelve) HOURS_12 else HOURS_24, h?.toString())
        minute.show(enabled, label("minute", T("vitro.time.minute")), MINUTES, time?.minute?.toString())
        period.visibility = if (twelve) VISIBLE else GONE
        if (twelve) {
            val value = time?.let { if (it.hour >= 12) "PM" else "AM" }
            period.show(enabled, label("period", T("vitro.time.period")), periods(locale.language), value)
        } else period.closeOptions()
    }

    override fun onDetachedFromWindow() {
        model.report(null)
        super.onDetachedFromWindow()
    }

    private inner class Menu(private val edit: (String, TimeSetModel.Time) -> TimeSetModel.Time) :
        HaSelectMenuBox(ctx.context, featureFill(ctx)) {
        private val value = cutTextView(ctx, ctx.pageSize(PageSize.M), ctx.primaryInk, ctx.pageWeight(PageWeight.NORMAL)).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setCssLetterSpacing(VALUE_LETTER_SPACING_EM)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private var options = emptyList<Pair<String, String>>()
        private var selected: String? = null

        init {
            gravity = Gravity.CENTER_VERTICAL
            // ha-control-select-menu keeps its empty icon box, and the 10 px beside it, before the text.
            setPadding((14 * ctx.dp + .5f).toInt(), 0, gap, 0)
            addView(value, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            featureRipple(ctx)
            VitroAccess.role(this, A11yRole.BUTTON)
            setGuardedClickListener {
                if (isEnabled) showOptions(ctx.theme, options, selected, ::choose)
            }
        }

        fun show(enabled: Boolean, label: String, items: List<Pair<String, String>>, key: String?) {
            if (!enabled || options != items) closeOptions()
            options = items
            selected = key
            isEnabled = enabled
            val display = items.firstOrNull { it.first == key }?.second
            value.text = if (key == null) label else display.orEmpty()
            value.setTextColor(if (enabled) ctx.primaryInk else ctx.theme.color("disabled-color"))
            contentDescription = if (display == null) label else "$label, $display"
        }

        private fun choose(key: String) {
            if (!isEnabled || !isShown) return
            val current = ctx.store[entityId] ?: return
            val write = model.change(current) { edit(key, it) } ?: return
            bind(current)
            ctx.callServiceThen(current.domain, write.service, write.data, null) { ok ->
                if (!ok) {
                    model.fail(write)
                    if (isAttachedToWindow) bind(ctx.store[entityId])
                }
            }
        }
    }

    private companion object {
        val MINUTES = (0..59).map { it.toString() to it.toString().padStart(2, '0') }
        val HOURS_24 = MINUTES.take(24)
        val HOURS_12 = (listOf(12) + (1..11)).map { it.toString() to it.toString() }

        // The three time labels first shipped after the pinned 2026.12 test translations.
        fun label(part: String, fallback: String) = HaText.installed()["ui.card.time.$part"] ?: fallback

        fun periods(language: String): List<Pair<String, String>> {
            val template = HaIntl.of(language).dateFormat("time.h12")
            val utc = TimeZone.getTimeZone("UTC")
            return listOf("AM", "PM").mapIndexed { i, key ->
                key to (template?.field("a", i * 43_200_000L, utc)?.ifEmpty { null } ?: key)
            }
        }
    }
}

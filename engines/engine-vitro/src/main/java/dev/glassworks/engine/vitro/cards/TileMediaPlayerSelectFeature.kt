/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.TileCardView.Companion.featureFill
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.ActionGestures
import dev.glassworks.engine.vitro.ui.CssColumn
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.mirrorChildren
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.rtlByHand
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter
import org.json.JSONObject

internal const val MEDIA_SELECT_SOURCE = 2048
internal const val MEDIA_SELECT_SOUND_MODE = 65536

/**
 * HA's `hui-media-player-source-card-feature` (identical across HA 2026.10, 2026.11, and 2026.12):
 * `HuiModeSelectCardFeatureBase` with `_allowIconsStyle = false`, `_hideLabel = false`,
 * `_showDropdownOptionIcons = false`, `SELECT_SOURCE` bit (does not hide on empty `source_list`),
 * optional `sources` filter, calling `media_player.select_source`.
 */
internal fun TileCardView.buildMediaPlayerSourceFeature(cfg: JSONObject?, entityId: String): View =
    buildMediaPlayerDropdownFeature(
        entityId = entityId,
        bit = MEDIA_SELECT_SOURCE,
        requireNonEmptyModes = false,
        attribute = "source",
        modesAttribute = "source_list",
        configured = cfg?.optJSONArray("sources")?.let { a ->
            (0 until a.length()).mapNotNull { i -> a.opt(i)?.takeIf { it != JSONObject.NULL }?.toString() }
        }?.takeIf { it.isNotEmpty() },
        service = "select_source",
        labelKey = "ui.card.media_player.source",
    )

/**
 * HA's `hui-media-player-sound-mode-card-feature` (identical across HA 2026.10, 2026.11, and 2026.12):
 * `HuiModeSelectCardFeatureBase` with `_allowIconsStyle = false`, `_hideLabel = false`,
 * `_showDropdownOptionIcons = false`, `SELECT_SOUND_MODE` bit AND non-empty `sound_mode_list`,
 * optional `sound_modes` filter, calling `media_player.select_sound_mode`.
 */
internal fun TileCardView.buildMediaPlayerSoundModeFeature(cfg: JSONObject?, entityId: String): View =
    buildMediaPlayerDropdownFeature(
        entityId = entityId,
        bit = MEDIA_SELECT_SOUND_MODE,
        requireNonEmptyModes = true,
        attribute = "sound_mode",
        modesAttribute = "sound_mode_list",
        configured = cfg?.optJSONArray("sound_modes")?.let { a ->
            (0 until a.length()).mapNotNull { i -> a.opt(i)?.takeIf { it != JSONObject.NULL }?.toString() }
        }?.takeIf { it.isNotEmpty() },
        service = "select_sound_mode",
        labelKey = "ui.card.media_player.sound_mode",
    )

/** A dropdown's own options (value to label) and what a pick of one does, for one that doesn't set an attribute. */
internal class DropdownOptions(val list: () -> List<Pair<String, String>>, val pick: (String) -> Unit)

/**
 * `HuiModeSelectCardFeatureBase`'s dropdown with its label shown over the value (`_hideLabel = false`), for an entity of
 * [domain]. [slotIcon] is the icon slot's (`_dropdownIconPath`), shown while the entity has no value; with one, the value
 * and each option show their attribute icon too. With [own] options it never has a value: a pick is something it does.
 */
internal fun TileCardView.buildMediaPlayerDropdownFeature(
    entityId: String,
    bit: Int,
    requireNonEmptyModes: Boolean,
    attribute: String,
    modesAttribute: String,
    configured: List<String>?,
    service: String,
    labelKey: String?,
    domain: String = "media_player",
    slotIcon: String? = null,
    own: DropdownOptions? = null,
): View {
    val ctx = cardContext
    val popup = HaDropdownPopup()
    var currentOptions: List<Pair<String, String>> = emptyList()
    var currentValue: String? = null

    fun rawModes(s: EntityState): List<String> =
        (s.attributes[modesAttribute] as? List<*>)?.mapNotNull { it?.toString() }.orEmpty()

    fun supported(s: EntityState?): Boolean =
        s != null && s.domain == domain &&
            if (own != null) own.list().isNotEmpty() else supports(s, bit) && (!requireNonEmptyModes || rawModes(s).isNotEmpty())

    fun modeLabel(s: EntityState, mode: String): String =
        HaDisplay.attributeLabel(s, attribute, mode, HaRelease.has(HaChange.GROUP_ATTRIBUTE_VALUES, ctx.haConfig())) ?: mode

    fun pick(value: String) {
        if (own != null) return own.pick(value)
        val cur = ctx.store[entityId] ?: return
        if (cur.state == "unavailable" || !supported(cur) || value !in filterModes(rawModes(cur), configured)) return
        val old = cur.attributes[attribute]?.toString()
        if (value == old || value.isEmpty()) return
        ctx.callOptimistic(
            cur.copy(attributes = cur.attributes + (attribute to value)),
            domain,
            service,
            JSONObject().put("entity_id", entityId).put(attribute, value),
        )
    }

    val labelView = cutTextView(ctx, 12f, ctx.theme.primaryTextColor, Inter.REGULAR).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setCssLetterSpacing(0.4f / 12f)
        gravity = (if (rtlByHand(this)) Gravity.LEFT else Gravity.START) or Gravity.CENTER_VERTICAL
    }
    val valueView = cutTextView(ctx, 14f, ctx.theme.primaryTextColor, Inter.REGULAR).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f * ctx.theme.fontScale)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setCssLetterSpacing(HaSelectMenuBox.VALUE_LETTER_SPACING_EM)
        gravity = (if (rtlByHand(this)) Gravity.LEFT else Gravity.START) or Gravity.CENTER_VERTICAL
    }
    val content = LinearLayout(ctx.context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        // ha-control-select-menu's texts sit in a <button>: its host's `line-height: 1.4` doesn't reach them.
        addView(labelView, LinearLayout.LayoutParams(MATCH_PARENT, buttonLinePx(labelView)))
        addView(valueView, LinearLayout.LayoutParams(MATCH_PARENT, buttonLinePx(valueView)))
    }
    val arrow = MdiIconView(ctx.context).apply { setIcon("mdi:menu-down", ctx.theme.primaryTextColor) }
    val leading = slotIcon?.let { MdiIconView(ctx.context) }
    fun iconOf(mode: String): String? =
        if (slotIcon == null || own != null) null
        else ctx.store[entityId]?.let { HaDisplay.attributeIcon(it, attribute, mode, HaRelease.has(HaChange.GROUP_ATTRIBUTE_VALUES, ctx.haConfig())) }
    val box = object : HaSelectMenuBox(ctx.context, featureFill(ctx)), ReadsTileOriginY {
        private val insets = FeatureIconInsets(ctx)
        override fun readOriginY(card: View) {
            insets.place(arrow, card, this)
            placeButtonLines(card, this, listOf(labelView, valueView))
            leading?.let { insets.place(it, card, this) }
        }
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            mirrorChildren(this)
        }
    }.apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        // ha-control-select-menu without leading icon: 20px start, 10px end; zero top/bottom padding so its two lines (about 34px)
        // center inside the 42px tile feature row without clamping at 30px.
        setPaddingRelative(ctx.px(20f), 0, ctx.px(10f), 0)
        featureRipple(ctx)
        isClickable = true
        isFocusable = true
        leading?.let { addView(it, LinearLayout.LayoutParams(ctx.px(20f), ctx.px(20f)).apply { marginEnd = ctx.px(10f) }) }
        addView(content, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(arrow, LinearLayout.LayoutParams(ctx.px(20f), ctx.px(20f)).apply { marginStart = ctx.px(10f) })
        setGuardedClickListener {
            if (!isEnabled || currentOptions.isEmpty()) return@setGuardedClickListener
            popup.options(this, ctx.theme, currentOptions, currentValue, icon = ::iconOf) { v -> pick(v) }
        }
        ActionGestures.guardTap(this)
    }

    renewingSubscription {
        { popup.dismiss() }
    }

    featureBinders += { s ->
        val show = supported(s)
        box.visibility = if (show) VISIBLE else GONE
        if (s != null && show) {
            val unavailable = s.state == "unavailable"
            val labelText = labelKey?.let { HaText.ui(it) } ?: HaDisplay.attributeName(s, attribute)
            val options = own?.list?.invoke() ?: filterModes(rawModes(s), configured).map { it to modeLabel(s, it) }
            val rawCurrent = if (own != null) null else s.attributes[attribute]?.toString()
            val selectedLabel = options.firstOrNull { it.first == rawCurrent }?.second
            currentOptions = options
            currentValue = rawCurrent

            val fg = if (unavailable) disabledColor(ctx) else ctx.theme.primaryTextColor
            val hasValue = selectedLabel != null
            labelView.setTextIfChanged(labelText)
            labelView.setTextColor(fg)
            // .select-no-value .label inherits <button class="select-anchor">'s UA font-size (13.3333px = 40/3 px)
            // and 0.25px letter-spacing when no matching option is selected.
            val labelSizeCss = if (hasValue) 12f else 40f / 3f
            labelView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, labelSizeCss * ctx.theme.fontScale)
            labelView.setCssLetterSpacing(if (hasValue) 0.4f / 12f else 0.25f / labelSizeCss)
            takeButtonLine(labelView)
            (labelView as? GeckoCutText)?.rtlEllipsis = pageRtl(box)
            (valueView as? GeckoCutText)?.rtlEllipsis = pageRtl(box)
            valueView.setTextIfChanged(selectedLabel.orEmpty())
            takeButtonLine(valueView)
            valueView.setTextColor(fg)
            valueView.visibility = if (hasValue) VISIBLE else GONE
            arrow.setIcon("mdi:menu-down", fg)
            if (leading != null) {
                // A value without an icon of its own leaves the icon's box empty, with the 10 px after it.
                val glyph = if (rawCurrent.isNullOrEmpty()) slotIcon else iconOf(rawCurrent)
                leading.visibility = if (glyph != null) VISIBLE else GONE
                glyph?.let { leading.setIcon(it, fg) }
                box.setPaddingRelative(ctx.px(if (glyph != null) 10f else 20f), box.paddingTop, ctx.px(10f), box.paddingBottom)
            }
            box.contentDescription = labelText
            box.isEnabled = !unavailable
            box.isClickable = true
        } else {
            popup.dismiss()
        }
    }
    return box
}

/** [tv]'s line in a `<button>`, px, and how much of it is over the baseline: taller where another font draws the text too, as with Hebrew. */
private fun buttonLine(tv: TextView): Pair<Int, Float> = normalLineOf(tv).let { (line, above) -> maxOf(buttonLinePx(tv), line) to above }

/** Makes [tv] as high as its line ([buttonLine]); [placeButtonLines] puts it in place. */
private fun takeButtonLine(tv: TextView) {
    val line = buttonLine(tv).first
    val lp = tv.layoutParams
    if (lp.height == line) return
    lp.height = line
    tv.layoutParams = lp
}

/**
 * Puts the shown ones of [lines], a label over its value in [box], on GeckoView's baselines: the lines stand in the middle of the feature's
 * row, which starts at a part of a px at some densities (half a one at 1.5x, [CssColumn]), and each baseline is rounded once from [card]'s
 * exact top. Centered in whole px, they were a px apart or low.
 */
internal fun placeButtonLines(card: View, box: View, lines: List<TextView>) {
    val row = box.layoutParams as? CssColumn.RowParams
    val shown = lines.filter { it.visibility != View.GONE }
    val each = shown.map(::buttonLine)
    var y = (row?.startsPx ?: 0f) + ((row?.heightPx?.takeUnless(Float::isNaN) ?: box.height.toFloat()) - each.sumOf { it.first }) / 2.0
    var v: View = box
    while (v !== card) { y += v.top; v = v.parent as? View ?: return }
    val f = ExactOrigin.ofY(card)
    for ((i, tv) in shown.withIndex()) {
        val (line, above) = each[i]
        val now = GeckoSnap.topIn(tv, card) + tv.drawnBaseline
        tv.offsetTopAndBottom(ExactOrigin.snap(f, y + above) - now)
        y += line
    }
}

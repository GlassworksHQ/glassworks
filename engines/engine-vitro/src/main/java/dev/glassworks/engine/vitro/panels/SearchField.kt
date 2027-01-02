/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.annotation.SuppressLint
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.inputmethod.EditorInfo
import dev.glassworks.engine.vitro.cards.PageSize
import dev.glassworks.engine.vitro.cards.PageWeight
import dev.glassworks.engine.TypingField
import dev.glassworks.engine.vitro.cards.borderNeutralQuiet
import dev.glassworks.engine.vitro.cards.pageCssPx
import dev.glassworks.engine.vitro.cards.pageFont
import dev.glassworks.engine.vitro.cards.pageWeight
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.plainCardColor
import dev.glassworks.engine.vitro.ui.rtlByHand
import dev.glassworks.engine.vitro.ui.typesIn

/**
 * `ha-input-search` (outlined, 40 px): a magnifier, the text, and a clear button while there is any. [leftToRight]: in any
 * language, as everything in Home Assistant's media browser but its rows.
 */
@SuppressLint("ViewConstructor")
internal class SearchField(
    private val ctx: VitroCardContext, hint: String, initial: String = "", private val leftToRight: Boolean = false, private val typed: (Editable) -> Unit,
) : MirrorLinearLayout(ctx.context) {
    private val theme = ctx.theme
    override val mirrors get() = !leftToRight
    val input = TypingField(context)

    init {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.px(9f), 0, ctx.px(9f), 0)
        val outline = GradientDrawable().apply {
            cornerRadius = ctx.dp * 8
            setColor(theme.plainCardColor)
            setStroke(ctx.px(1f).coerceAtLeast(1), borderNeutralQuiet(ctx))
        }
        background = outline
        // ha-input-search centers 18px icons in the 40px field. Gecko rounds a half-pixel
        // inset right/down. LinearLayout and MdiIconView both floor it, so lead with the odd pixel.
        val fieldHeight = ctx.px(HEIGHT)
        val iconSize = ctx.px(18f)
        val clearWidth = ctx.px(24f)
        addView(MdiIconView(context).apply { setIcon("mdi:magnify", theme.primaryTextColor) }, LayoutParams(iconSize, iconSize).apply {
            topMargin = (fieldHeight - iconSize) % 2
            marginEnd = ctx.px(4f)
        })
        // ha-input gives its clear button the semantic text token, distinct from secondary-text-color.
        val clear = MdiIconView(context).apply {
            setIcon("mdi:close", theme.color("ha-color-text-secondary"))
            contentDescription = HaText.ui("ui.common.clear")
            glyphPx = 18f * ctx.dp
            // The clear glyph keeps its fractional size. Round the inset, not the glyph.
            fun remainder(slot: Int) = (slot - glyphPx).toInt() % 2
            setPadding(remainder(clearWidth), remainder(fieldHeight), 0, 0)
            visibility = if (initial.isEmpty()) GONE else VISIBLE
            setOnClickListener {
                input.text.clear()
                input.requestFocus()
            }
        }
        input.apply {
            background = null
            setPadding(0, 0, 0, 0)
            isSingleLine = true
            // Align the hint and typed value without adding direction marks to the query.
            if (!leftToRight && rtlByHand(this)) gravity = Gravity.RIGHT or Gravity.CENTER_VERTICAL
            // Center the input line and its placeholder without Android's outer font padding.
            includeFontPadding = false
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, ctx.pageCssPx(PageSize.M))
            pageFont(ctx, ctx.pageWeight(PageWeight.NORMAL))
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setOnFocusChangeListener { _, focused ->
                outline.setStroke(ctx.px(1f).coerceAtLeast(1), if (focused) theme.primaryColor else borderNeutralQuiet(ctx))
            }
            setHintTextColor(theme.color("ha-color-neutral-60"))
            setTextColor(theme.primaryTextColor)
            this.hint = if (leftToRight && pageRtl(this)) "\u200E$hint" else hint
            setText(initial)
            setSelection(length())
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (s == null) return
                    clear.visibility = if (s.isEmpty()) GONE else VISIBLE
                    typed(s)
                }
            })
        }
        addView(input, LayoutParams(0, MATCH_PARENT, 1f))
        typesIn(input)
        addView(clear, LayoutParams(clearWidth, MATCH_PARENT))
    }

    companion object {
        const val HEIGHT = 40f
    }
}

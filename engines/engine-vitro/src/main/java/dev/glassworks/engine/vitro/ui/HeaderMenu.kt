/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.applyHaRipple
import dev.glassworks.engine.vitro.theme.ResolvedTheme

/** The dashboard's ha-dropdown. The scrim takes outside taps and leaves the cards mounted underneath. */
internal class HeaderMenu(private val owner: VitroView) {
    private var overlay: View? = null
    private var trigger: View? = null
    internal var surfaceView: View? = null
        private set
    val open get() = overlay != null

    fun close(): Boolean {
        val layer = overlay ?: return false
        overlay = null
        surfaceView = null
        owner.removeView(layer)
        owner.blockDashboardFocus(owner.moreInfoOpen)
        trigger?.takeIf { it.isShown && !it.isInTouchMode }?.requestFocus()
        trigger = null
        return true
    }

    fun show(anchor: View, entries: List<HeaderAction>, theme: ResolvedTheme) = with(owner) {
        close()
        val layer = FrameLayout(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setOnClickListener { close() }
        }
        val rows = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = px(5f)
            setPadding(pad, pad, pad, pad)
        }
        for (entry in entries) {
            val item = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(14f), 0, px(14f), 0)
                isFocusable = true
                applyHaRipple(this, 4f * dp, theme.dark)
                setOnClickListener {
                    close()
                    header.invokeAction(entry)
                }
            }
            item.addView(MdiIconView(context).apply { setIcon("mdi:" + entry.icon, theme.primaryTextColor) },
                LinearLayout.LayoutParams(px(24f), px(24f)))
            item.addView(TextView(context).apply {
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                text = entry.label
                textSize = theme.headerSize(false)
                cssTypeface = VitroFonts.typeface(context, 400, textSize / dp, fontFamily = VitroFonts.familyFor(theme))
                setTextColor(theme.primaryTextColor)
            })
            rows.addView(item, LinearLayout.LayoutParams(MATCH_PARENT, px(40f)))
        }
        val list = ScrollView(context).apply {
            background = GradientDrawable().apply {
                setColor(theme.cardBackgroundColor)
                cornerRadius = 12f * dp
                setStroke(px(1f), theme.cardBorderColor)
            }
            elevation = 4f * dp
            addView(rows, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        fun location(view: View) = IntArray(2).also { view.getLocationInWindow(it) }
        val origin = location(owner)
        val at = location(anchor)
        val inset = px(10f)
        val end = if (layoutDirection == View.LAYOUT_DIRECTION_RTL) at[0] - origin[0]
            else width - (at[0] - origin[0] + anchor.width)
        layer.addView(list, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.END or Gravity.TOP).apply {
            marginStart = inset
            marginEnd = end.coerceAtLeast(inset)
            topMargin = at[1] - origin[1] + anchor.height
            bottomMargin = inset
        })
        trigger = anchor
        surfaceView = list
        this@HeaderMenu.overlay = layer
        blockDashboardFocus(true)
        addView(layer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        if (!isInTouchMode) rows.getChildAt(0)?.requestFocus()
    }
}

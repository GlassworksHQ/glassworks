/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.DialogShadow
import dev.glassworks.engine.vitro.cards.applyHaRipple
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeResolver
import kotlin.math.roundToInt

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
        trigger?.isSelected = false
        trigger?.background = null
        trigger?.takeIf { it.isShown && !it.isInTouchMode }?.requestFocus()
        trigger = null
        return true
    }

    fun show(anchor: View, entries: List<HeaderAction>, theme: ResolvedTheme) = with(owner) {
        close()
        fun color(key: String, light: Int, dark: Int) =
            ThemeResolver.parseColor(theme.vars[key]) ?: if (theme.dark) dark else light
        val radius = ThemeResolver.parseDimensionDp(theme.vars["ha-border-radius-md"], 8f) * dp
        val iconColor = color("ha-color-on-neutral-normal", 0xff5e5e5e.toInt(), 0xff989898.toInt())
        val size = theme.headerSize(false)
        val layer = object : FrameLayout(context) {
            private val shadow = DialogShadow(theme.dark, dp, radius, theme.cardBackgroundColor, medium = true)
            override fun dispatchDraw(canvas: Canvas) {
                shadow.draw(canvas, getChildAt(0))
                super.dispatchDraw(canvas)
            }
        }.apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setOnClickListener { close() }
        }
        val rows = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            val pad = px(5f)
            setPadding(pad, pad, pad, pad)
        }
        for (entry in entries) {
            val item = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(size), 0, px(size), 0)
                isFocusable = true
                applyHaRipple(this, 4f * dp, theme.dark)
                // ha-dropdown-item :focus-visible paints the outline outside the row.
                onFocusChangeListener = View.OnFocusChangeListener { row, focused ->
                    if (focused) {
                        row.foreground = null
                        val ring = px(2f)
                        row.background = InsetDrawable(GradientDrawable().apply {
                            cornerRadius = 4f * dp + ring
                            setColor(color("ha-color-fill-neutral-normal-resting", 0xffe6e6e6.toInt(), 0xff202020.toInt()))
                            setStroke(ring, ThemeResolver.parseColor(theme.vars["ha-color-focus"]) ?: 0xff989898.toInt())
                        }, -ring)
                    } else {
                        row.isFocusableInTouchMode = false
                        row.background = null
                        applyHaRipple(row, 4f * dp, theme.dark)
                    }
                    // InsetDrawable reports the outline as negative padding. Keep the 1em item inset.
                    row.setPadding(px(size), 0, px(size), 0)
                }
                setOnClickListener {
                    close()
                    header.invokeAction(entry)
                }
            }
            // #icon ::slotted(*) has margin-inline-end: .75em. HA 20261125.1 leaves
            // --wa-font-size-smaller unset, so the slotted SVG inherits the item size.
            item.addView(MdiIconView(context).apply { setIcon("mdi:" + entry.icon, iconColor) },
                LinearLayout.LayoutParams(px(24f), px(24f)).apply { marginEnd = px(size * .75f) })
            item.addView(TextView(context).apply {
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                text = entry.label
                textSize = size
                cssTypeface = VitroFonts.typeface(context, 400, textSize / dp, fontFamily = VitroFonts.familyFor(theme))
                setTextColor(theme.primaryTextColor)
                // Gecko centers the CSS line box before snapping the baseline.
                addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                    val fm = paint.fontMetrics
                    val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, textSize, item.height.toFloat())
                    translationY = (above.roundToInt() - baseline - top).toFloat()
                }
            })
            rows.addView(item, LinearLayout.LayoutParams(MATCH_PARENT, px(40f)))
        }
        val list = ScrollView(context).apply {
            background = GradientDrawable().apply {
                setColor(theme.cardBackgroundColor)
                cornerRadius = radius
                setStroke(px(1f), color("ha-color-border-neutral-quiet", 0xffe6e6e6.toInt(), 0xff5e5e5e.toInt()))
            }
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
        // ha-dropdown.showMenu selects its trigger. ha-icon-button uses currentColor at 10%.
        anchor.isSelected = true
        anchor.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(theme.headerText())
            alpha = 26
        }
        trigger = anchor
        surfaceView = list
        this@HeaderMenu.overlay = layer
        blockDashboardFocus(true)
        addView(layer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        // Focus only the initial row in touch mode. Other rows must act on the first tap.
        rows.getChildAt(0)?.apply {
            isFocusableInTouchMode = true
            requestFocus()
        }
    }
}

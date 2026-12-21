/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout
import android.widget.PopupWindow
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.ui.HaDropdown
import dev.glassworks.engine.vitro.ui.MdiIconView

/**
 * `ha-control-select-menu`'s trigger (the select feature, Mushroom's select card, and More Info's
 * [HaControlSelectMenu] and select row): a row whose fill is `.select-anchor:before`,
 * `--control-select-menu-background-color` (the disabled color) at 20%. That's a positioned pseudo-element, and the
 * value isn't positioned, so HA paints the fill over it, not under: the value reads dimmer than its
 * `--primary-text-color` (225 to 194 on HA's dark theme). The icon and the arrow are `ha-svg-icon`s (an `ha-icon`
 * holds one), whose `:host` is `position: relative` (`src/components/ha-svg-icon.ts`): positioned too and later in tree
 * order, they paint over the fill at full color (device parity run: HA's arrow at 225, Vitro's at 194 under the fill).
 * [fill] draws the same way here: over the children, then the icons ([MdiIconView]) over it; the ripple (the
 * foreground) still draws over all of them. A tap lists the options in HA's `ha-dropdown` ([showOptions]).
 */
internal open class HaSelectMenuBox(context: Context, private val fill: Drawable) : LinearLayout(context) {
    /** True while [dispatchDraw] draws the children under the fill, which leaves the icons for after it. */
    private var underFill = false
    private var openMenu: PopupWindow? = null

    /**
     * `ha-control-select-menu`'s `ha-dropdown` (20261125.5): [options] (value, label) in a menu centred under the box,
     * at least as wide as it ([HaDropdown] with `placement="bottom"`). The menu takes the page's direction, and the
     * [selected] option is highlighted. A tap closes the menu and hands the option's value to [pick]. Android's
     * PopupMenu can't run right to left in an app without `supportsRtl` (#3276).
     */
    protected fun showOptions(theme: ResolvedTheme, options: List<Pair<String, String>>, selected: String?, pick: (String) -> Unit) {
        if (openMenu != null || options.isEmpty() || !isAttachedToWindow) return
        lateinit var window: PopupWindow
        val menu = HaDropdown(this, theme, centred = true) { window.dismiss() }
        for ((value, label) in options) {
            menu.addOption(label, value == selected).setOnClickListener {
                // A list already closed (its sheet closing, say) picks nothing.
                if (!window.isShowing) return@setOnClickListener
                window.dismiss()
                pick(value)
            }
        }
        window = PopupWindow(menu, MATCH_PARENT, MATCH_PARENT, true).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setOnDismissListener {
                openMenu = null
                menu.restoreTrigger()
            }
        }
        openMenu = window
        window.showAtLocation(this, Gravity.NO_GRAVITY, 0, 0)
        // wa-dropdown's showMenu focuses the first item from script. After a tap that focus isn't `:focus-visible`, so
        // HA draws no ring and only the selected item's tint shows. Opened from a key, the ring shows and the keys move it.
        if (!isInTouchMode) menu.focusFirstRow()
    }

    /** Closes the open option list, if any: its window stays up until this box leaves its own, or something closes it. */
    fun closeOptions() {
        openMenu?.dismiss()
    }

    override fun onDetachedFromWindow() {
        closeOptions()
        super.onDetachedFromWindow()
    }

    // The list was placed and sized for the old screen; a rotation (or any change the activity handles itself) closes it.
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration?) {
        super.onConfigurationChanged(newConfig)
        closeOptions()
    }

    override fun dispatchDraw(canvas: Canvas) {
        underFill = true
        try {
            super.dispatchDraw(canvas)
        } finally {
            underFill = false
        }
        fill.setBounds(0, 0, width, height)
        fill.draw(canvas)
        val time = drawingTime
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child is MdiIconView && (child.visibility == VISIBLE || child.animation != null)) drawChild(canvas, child, time)
        }
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean =
        if (underFill && child is MdiIconView) false else super.drawChild(canvas, child, drawingTime)

    companion object {
        /**
         * Closes every option list opened under [root]: a More Info sheet that starts closing takes its lists with it, as
         * it does the camera's menu, instead of leaving them over its exit animation, where a tap would still pick.
         */
        fun closeOptionsUnder(root: View) {
            if (root is HaSelectMenuBox) root.closeOptions()
            if (root is android.view.ViewGroup) for (i in 0 until root.childCount) closeOptionsUnder(root.getChildAt(i))
        }

        /** The value's `letter-spacing`: `.select-anchor`'s 0.25px, which `.value` inherits, on its 14 px. */
        const val VALUE_LETTER_SPACING_EM = 0.25f / 14f
    }
}

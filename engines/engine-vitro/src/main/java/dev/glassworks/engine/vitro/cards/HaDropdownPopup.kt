/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.PopupWindow
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.ui.HaDropdown
import dev.glassworks.engine.vitro.ui.HaDropdown.Placement

/** A card or sheet owns the popup. Its trigger can go away before the card does. */
internal class HaDropdownPopup : View.OnAttachStateChangeListener {
    private var open: PopupWindow? = null

    fun dismiss() {
        open?.dismiss()
    }

    override fun onViewAttachedToWindow(v: View) = Unit
    override fun onViewDetachedFromWindow(v: View) = dismiss()

    /** Keep the service value separate from the displayed label, including a mini-media-player null source. */
    fun <T> options(
        anchor: View, theme: ResolvedTheme, options: List<Pair<T, String>>, selected: T?,
        placement: Placement = Placement.Select, pick: (T) -> Unit,
    ) = show(anchor, theme, placement) { menu, window ->
        for ((value, label) in options) {
            menu.addOption(label, value == selected).onPick(window, anchor) { pick(value) }
        }
    }

    fun dangerAction(anchor: View, theme: ResolvedTheme, icon: String, label: String, action: () -> Unit) =
        show(anchor, theme, Placement.End) { menu, window ->
            menu.addItem(icon, label, danger = true).onPick(window, anchor, action)
        }

    private fun View.onPick(window: PopupWindow, anchor: View, action: () -> Unit) = setOnClickListener {
        // A stale click from a dismissed sheet must never act on a newly opened list.
        if (!window.isShowing) return@setOnClickListener
        window.dismiss()
        // The popup is in a different window from the card or sheet that owns this callback.
        anchor.sheetGuarded("menu") { action() }
    }

    private fun show(
        anchor: View, theme: ResolvedTheme, placement: Placement,
        populate: (HaDropdown, PopupWindow) -> Unit,
    ) {
        if (open != null || !anchor.isAttachedToWindow) return
        val window = PopupWindow(anchor.context)
        val menu = HaDropdown(anchor, theme, placement = placement) { window.dismiss() }
        populate(menu, window)
        window.contentView = menu
        window.width = MATCH_PARENT
        window.height = MATCH_PARENT
        window.isFocusable = true
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.setOnDismissListener {
            anchor.removeOnAttachStateChangeListener(this)
            open = null
            menu.restoreTrigger()
        }
        window.showAtLocation(anchor, Gravity.NO_GRAVITY, 0, 0)
        open = window
        anchor.addOnAttachStateChangeListener(this)
        // ha-dropdown selects only ha-icon-button triggers, in the button's current color.
        when (placement) {
            Placement.Start -> menu.selectTrigger(theme.secondaryTextColor) // Media source and sound mode
            Placement.End -> menu.selectTrigger(theme.primaryTextColor) // Completed items
            else -> Unit
        }
        // A tap isn't :focus-visible. Keyboard navigation starts at the first enabled item.
        if (!anchor.isInTouchMode) menu.focusFirstRow()
    }
}

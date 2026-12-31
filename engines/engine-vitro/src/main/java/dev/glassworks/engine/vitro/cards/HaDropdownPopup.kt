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
import dev.glassworks.engine.showForPanel
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.ui.HaDropdown
import dev.glassworks.engine.vitro.ui.HaDropdown.Placement
import dev.glassworks.engine.vitro.ui.OpenWindows

/** A card or sheet owns the popup. Its trigger can go away before the card does, and out of sight before that ([OpenWindows]). */
internal class HaDropdownPopup : View.OnAttachStateChangeListener {
    private var open: PopupWindow? = null

    val isOpen: Boolean get() = open != null

    fun dismiss() {
        open?.dismiss()
    }

    /** Replace the list in place. Null returns to the same choices. */
    fun replaceOptions(content: View?) {
        (open?.contentView as? HaDropdown)?.replaceOptions(content)
    }

    /** Marks option [index] of the open list as the selected one. */
    fun mark(index: Int) {
        (open?.contentView as? HaDropdown)?.mark(index)
    }

    override fun onViewAttachedToWindow(v: View) = Unit
    override fun onViewDetachedFromWindow(v: View) = dismiss()

    /** Keep the service value separate from the displayed label, including a mini-media-player null source. */
    fun <T> options(
        anchor: View, theme: ResolvedTheme, options: List<Pair<T, String>>, selected: T?,
        placement: Placement = Placement.Select, icon: ((T) -> String?)? = null, closed: () -> Unit = {}, keepOpen: Boolean = false, pick: (T) -> Unit,
    ) = show(anchor, theme, placement, closed) { menu, window ->
        for ((value, label) in options) {
            menu.addOption(label, value == selected, icon?.invoke(value)).onPick(window, anchor, { pick(value) }, keepOpen)
        }
    }

    fun action(anchor: View, theme: ResolvedTheme, icon: String, label: String, action: () -> Unit) =
        show(anchor, theme, Placement.End) { menu, window ->
            menu.addItem(icon, label, danger = false).onPick(window, anchor, action)
        }

    /** A multi-select menu stays up while the user checks several rows. */
    fun checks(anchor: View, theme: ResolvedTheme, rows: List<View>, footer: Action?) =
        show(anchor, theme, Placement.Select) { menu, window ->
            rows.forEach(menu::addCheck)
            if (footer != null) {
                menu.addDivider()
                menu.addItem(footer.icon, footer.label).onPick(window, anchor, footer.run)
            }
        }

    fun dangerAction(anchor: View, theme: ResolvedTheme, icon: String, label: String, action: () -> Unit) =
        show(anchor, theme, Placement.End) { menu, window ->
            menu.addItem(icon, label, danger = true).onPick(window, anchor, action)
        }

    /** One `ha-dropdown-item` of an `ha-icon-button`'s menu; a disabled one is drawn faded and takes no tap, a selected one in the primary color. */
    class Action(val icon: String, val label: String, val enabled: Boolean = true, val selected: Boolean = false, val run: () -> Unit)

    /** An `ha-dropdown` under an icon button, its default `bottom-start`. */
    fun actions(anchor: View, theme: ResolvedTheme, actions: List<Action>) = show(anchor, theme, Placement.Start) { menu, window ->
        for (a in actions) {
            val item = menu.addItem(a.icon, a.label)
            if (a.selected) menu.markItem(item)
            if (a.enabled) item.onPick(window, anchor, a.run) else {
                item.isEnabled = false
                item.alpha = DISABLED_OPACITY
            }
        }
        // `ha-dropdown` marks its icon button in the button's own color.
        menu.selectTrigger(theme.primaryTextColor)
    }

    private fun View.onPick(window: PopupWindow, anchor: View, action: () -> Unit, keepOpen: Boolean = false) = setOnClickListener {
        // A stale click from a dismissed sheet must never act on a newly opened list.
        if (!window.isShowing) return@setOnClickListener
        if (!keepOpen) window.dismiss()
        // The popup is in a different window from the card or sheet that owns this callback.
        anchor.sheetGuarded("menu") { action() }
    }

    private fun show(
        anchor: View, theme: ResolvedTheme, placement: Placement, closed: () -> Unit = {},
        populate: (HaDropdown, PopupWindow) -> Unit,
    ) {
        if (open != null || !OpenWindows.canOpen(anchor.context, anchor)) return
        val window = PopupWindow(anchor.context)
        val menu = HaDropdown(anchor, theme, placement = placement) { window.dismiss() }
        populate(menu, window)
        window.contentView = menu
        window.asksForInput(anchor.context)
        window.width = MATCH_PARENT
        window.height = MATCH_PARENT
        window.isFocusable = true
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.setOnDismissListener {
            anchor.removeOnAttachStateChangeListener(this)
            open = null
            menu.restoreTrigger()
            closed()
        }
        window.showForPanel(anchor.context) { showAtLocation(anchor, Gravity.NO_GRAVITY, 0, 0) }
        open = window
        OpenWindows.add(OpenWindows.Window(anchor.context, anchor, menu = true, showing = { open === window }, close = ::dismiss))
        anchor.addOnAttachStateChangeListener(this)
        // ha-dropdown selects only ha-icon-button triggers, in the button's current color.
        if (!menu.triggerSelected) when (placement) {
            Placement.Start -> menu.selectTrigger(theme.secondaryTextColor) // Media source and sound mode
            Placement.End, Placement.Above -> menu.selectTrigger(theme.primaryTextColor) // Completed items
            else -> Unit
        }
        menu.focusFirstRow()
    }

    private companion object {
        /** `ha-dropdown-item`'s own (Web Awesome's dropdown-item.styles). */
        const val DISABLED_OPACITY = 0.5f
    }
}

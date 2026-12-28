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
import dev.glassworks.engine.vitro.ui.HaDropdown
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroCardContext

/** The \u22ee menu of More Info's header (`ha-dropdown`, bottom-end): its rows in groups a line parts. */
internal class MoreInfoMenu(private val ctx: VitroCardContext) {
    /** One row. [run]s after the menu has closed. */
    class Item(val row: MoreInfoRows.Row, val icon: String, val label: String, val run: () -> Unit)

    private var popup: PopupWindow? = null
    private val views = HashMap<MoreInfoRows.Row, View>()
    private var disabled = emptySet<MoreInfoRows.Row>()

    fun close() {
        popup?.dismiss()
    }

    /** The rows that take no tap now, in an open menu too. */
    fun disable(rows: Set<MoreInfoRows.Row>) {
        disabled = rows
        for ((row, view) in views) {
            view.isEnabled = row !in rows
            view.alpha = if (view.isEnabled) 1f else .5f
        }
    }

    fun show(anchor: View, groups: List<List<Item>>) {
        if (popup != null || !OpenWindows.canOpen(ctx.context, anchor)) return
        val theme = ctx.theme
        val layer = HaDropdown(anchor, theme) { close() }
        for ((i, group) in groups.withIndex()) {
            if (i > 0) layer.addDivider()
            for (item in group) views[item.row] = layer.addItem(item.icon, item.label).apply {
                setOnGuardedClick {
                    if (item.row in disabled || popup?.isShowing != true) return@setOnGuardedClick
                    close()
                    item.run()
                }
            }
        }
        val window = PopupWindow(layer, MATCH_PARENT, MATCH_PARENT, true).apply {
            asksForInput(ctx.context)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setOnDismissListener {
                popup = null
                views.clear()
                layer.restoreTrigger()
            }
        }
        popup = window
        disable(disabled)
        window.showForPanel(ctx.context) { showAtLocation(anchor, Gravity.NO_GRAVITY, 0, 0) }
        OpenWindows.add(OpenWindows.Window(ctx.context, anchor, menu = true, showing = window::isShowing, close = window::dismiss))
        layer.focusFirst(theme.primaryTextColor)
    }
}

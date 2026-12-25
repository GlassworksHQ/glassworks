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
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.HaDropdown
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroCardContext

/** ha-more-info-dialog.ts (20261125.1), downloadSnapshotMenuItem. Available to members too.
 * The kiosk never requests or saves a snapshot. Only show the Glassworks notice. */
internal class CameraSnapshotMenu(private val ctx: VitroCardContext, private val entityId: String) {
    private var popup: PopupWindow? = null
    private var download: View? = null

    fun close() {
        popup?.dismiss()
    }

    fun update(state: EntityState?) {
        download?.apply {
            isEnabled = state?.state != "unavailable"
            alpha = if (isEnabled) 1f else .5f
        }
    }

    fun show(anchor: View) {
        if (popup != null || !OpenWindows.canOpen(ctx.context, anchor)) return
        val theme = ctx.theme
        val label = HaText.ui("ui.dialogs.more_info_control.camera.download_snapshot")
        val layer = HaDropdown(anchor, theme) { close() }
        download = layer.addItem("download", label).apply {
            setOnGuardedClick {
                if (ctx.store[entityId]?.state == "unavailable") return@setOnGuardedClick
                close()
                ctx.showToast(HaToast.unsupported())
            }
        }
        val window = PopupWindow(layer, MATCH_PARENT, MATCH_PARENT, true).apply {
            asksForInput(ctx.context)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setOnDismissListener {
                popup = null
                download = null
                layer.restoreTrigger()
            }
        }
        popup = window
        update(ctx.store[entityId])
        window.showAtLocation(anchor, Gravity.NO_GRAVITY, 0, 0)
        OpenWindows.add(OpenWindows.Window(ctx.context, anchor, showing = window::isShowing, close = window::dismiss))
        layer.focusFirst(theme.primaryTextColor)
    }
}

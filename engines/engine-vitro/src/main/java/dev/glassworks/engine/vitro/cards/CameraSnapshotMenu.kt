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
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.HaDropdown
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject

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
        if (popup != null) return
        val theme = ctx.theme
        val label = HaText.ui("ui.dialogs.more_info_control.camera.download_snapshot")
        val layer = HaDropdown(anchor.rootView, anchor, theme) { close() }
        download = layer.addItem("download", label).apply {
            setOnGuardedClick {
                if (ctx.store[entityId]?.state == "unavailable") return@setOnGuardedClick
                close()
                ctx.showToast(HaToast(unsupported(HaLocale.current.language)))
            }
        }
        val window = PopupWindow(layer, MATCH_PARENT, MATCH_PARENT, true).apply {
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
        layer.focusFirst(theme.primaryTextColor)
    }

    companion object {
        // App copy follows the HA profile language. HA's own catalogs supply the menu label.
        private val notices by lazy {
            val path = "/dev/glassworks/engine/vitro/strings/not-supported.json"
            CameraSnapshotMenu::class.java.getResourceAsStream(path)?.bufferedReader()?.use { JSONObject(it.readText()) }
                ?: JSONObject()
        }

        fun unsupported(language: String): String = notices.text(language)
            ?: notices.text(language.substringBefore('-'))
            ?: notices.text("en")
            ?: "Not supported on Glassworks"
    }
}

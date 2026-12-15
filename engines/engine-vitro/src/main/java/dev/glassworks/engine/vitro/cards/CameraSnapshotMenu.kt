/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject

/** ha-more-info-dialog.ts (20261125.1), downloadSnapshotMenuItem. Available to members too.
 * The kiosk never requests or saves a snapshot. Only show the Glassworks notice. */
internal class CameraSnapshotMenu(private val ctx: VitroCardContext, private val entityId: String) {
    private var popup: PopupWindow? = null

    fun close() {
        popup?.dismiss()
    }

    fun update(state: EntityState?) {
        popup?.contentView?.let { (it as FrameLayout).getChildAt(0) }?.apply {
            isEnabled = state?.state != "unavailable"
            alpha = if (isEnabled) 1f else .5f
        }
    }

    fun show(anchor: View) {
        if (popup != null) return
        val theme = ctx.theme
        val label = HaText.ui("ui.dialogs.more_info_control.camera.download_snapshot")
        val item = LinearLayout(ctx.context).apply {
            gravity = Gravity.CENTER_VERTICAL
            val em = ctx.px(14f * theme.fontScale)
            setPadding(em, 0, em, 0)
            isFocusable = true
            contentDescription = label
            applyHaRipple(this, ctx.px(4f).toFloat(), theme.dark)
            addView(MdiIconView(context).apply { setIcon("mdi:download", theme.secondaryTextColor) },
                LinearLayout.LayoutParams(ctx.px(24f), ctx.px(24f)).apply { marginEnd = em * 3 / 4 })
            addView(cssText(ctx, 14f, theme.primaryTextColor).apply {
                text = label
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            setOnGuardedClick {
                if (ctx.store[entityId]?.state == "unavailable") return@setOnGuardedClick
                close()
                ctx.showToast(HaToast(unsupported(HaLocale.current.language)))
            }
        }
        val list = FrameLayout(ctx.context).apply {
            val pad = ctx.px(5f)
            setPadding(pad, pad, pad, pad)
            addView(item, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            item.minimumHeight = ctx.px(40f)
        }
        val window = PopupWindow(list, WRAP_CONTENT, WRAP_CONTENT, true).apply {
            isOutsideTouchable = true
            elevation = ctx.px(6f).toFloat()
            setBackgroundDrawable(GradientDrawable().apply {
                cornerRadius = ctx.px(8f).toFloat()
                setColor(theme.cardBackgroundColor)
            })
            setOnDismissListener { popup = null }
        }
        popup = window
        update(ctx.store[entityId])
        window.showAsDropDown(anchor, 0, 0, Gravity.END)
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

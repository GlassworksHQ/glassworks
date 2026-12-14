/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.camera.CameraStreamKind.HLS
import dev.glassworks.engine.vitro.camera.CameraStreamKind.MJPEG
import dev.glassworks.engine.vitro.camera.CameraStreamKind.WEB_RTC
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.ui.Inter
import org.json.JSONObject

/** dialog-camera-stream-info.ts (20261125.1) snapshots the player status at the tap. The player stays mounted. */
internal class CameraStreamInfo(
    private val ctx: VitroCardContext,
    private val status: CameraStatus,
    private val supported: List<CameraStreamKind>?,
) {
    private val theme = ctx.theme
    private val context = ctx.context
    private val cloud = tag(HaText.ui("ui.dialogs.camera_stream_info.enhanced_by_cloud"), theme.primaryColor)
        .apply { visibility = View.GONE }

    fun show(): Dialog {
        val dialog = Dialog(context, android.R.style.Theme_Translucent_NoTitleBar)
        val config = context.resources.configuration
        val wide = config.screenWidthDp > 870 && config.screenHeightDp > 500
        val root = FrameLayout(context).apply {
            setBackgroundColor(0x40000000)
            setOnClickListener { dialog.dismiss() }
            VitroAccess.notAControl(this)
        }
        val surface = DialogSurface(context, wide, ctx.dp, wrapSheet = true) { false }.apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            VitroAccess.notAControl(this)
            background = GradientDrawable().apply {
                setColor(dialogSurface(theme))
                val r = ctx.px(20f).toFloat()
                if (wide) cornerRadius = ctx.px(24f).toFloat()
                else cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            if (!wide) handle = GradientDrawable().apply { cornerRadius = ctx.px(8f).toFloat(); setColor(theme.dividerColor) }
        }
        val close = icon("mdi:close").apply {
            contentDescription = HaText.ui("ui.common.close")
            setOnClickListener { dialog.dismiss() }
            isFocusable = true
        }
        val header = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(close, LayoutParams(ctx.px(48f), ctx.px(48f)).apply { marginStart = ctx.px(8f) })
            addView(text(HaText.ui("ui.dialogs.camera_stream_info.title"), 20f, true))
        }
        surface.addView(header, LayoutParams(MATCH_PARENT, ctx.px(68f)))
        surface.addView(ScrollView(context).apply { addView(content()) }, LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
        val gravity = if (wide) Gravity.TOP or Gravity.CENTER_HORIZONTAL else Gravity.BOTTOM
        root.addView(surface, FrameLayout.LayoutParams(if (wide) ctx.px(580f) else MATCH_PARENT, WRAP_CONTENT, gravity)
            .apply { if (wide) topMargin = ctx.px(40f) })
        dialog.setContentView(root)
        dialog.window?.apply {
            // Opening connection details must preserve the panel's immersive window.
            decorView.systemUiVisibility = (ctx.context as? android.app.Activity)?.window?.decorView?.systemUiVisibility ?: 0
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setLayout(MATCH_PARENT, MATCH_PARENT)
        }
        dialog.show()
        val components = ctx.haConfig().optJSONArray("components")
        if (components != null && (0 until components.length()).any { components.opt(it) == "cloud" }) {
            ctx.callWs(JSONObject().put("type", "cloud/status")) { ok, result, _ ->
                if (ok && result is JSONObject && result.optBoolean("logged_in") && result.optBoolean("active_subscription") &&
                    result.optJSONObject("prefs")?.optBoolean("cloud_ice_servers_enabled") == true
                ) ctx.main.post { if (dialog.isShowing) cloud.visibility = View.VISIBLE }
            }
        }
        return dialog
    }

    private fun content() = column().apply {
        val side = ctx.px(24f)
        setPadding(side, 0, side, side)
        val still = supported?.isEmpty() == true
        addView(text(if (still) HaText.ui("ui.dialogs.camera_stream_info.still_images_only")
            else HaText.ui("ui.dialogs.camera_stream_info.intro")))
        if (status.type == MJPEG && !still) {
            addView(HaAlert(ctx, "info").apply { bind(HaText.ui("ui.dialogs.camera_stream_info.fallback_in_use")) }, full(16f))
        }
        val video = if (still) emptyList() else listOf(WEB_RTC, HLS)
        val (available, other) = video.partition { supported == null || it in supported }
        if (status.type == MJPEG) addView(protocolRow(MJPEG), full(8f))
        for (kind in available) addView(protocolRow(kind), full(8f))
        if (other.isNotEmpty()) addView(expansion(other), full(24f))
    }

    private fun expansion(other: List<CameraStreamKind>) = column().apply {
        background = GradientDrawable().apply {
            cornerRadius = ctx.px(12f).toFloat()
            setStroke(ctx.px(1f), theme.dividerColor)
        }
        setPaddingRelative(ctx.px(16f), 0, ctx.px(16f), 0)
        val list = column().apply {
            visibility = View.GONE
            for (kind in other) addView(protocolRow(kind), full(8f))
        }
        val arrow = icon("mdi:chevron-down")
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ctx.px(48f)
            isFocusable = true
            addView(text(HaText.ui("ui.dialogs.camera_stream_info.not_supported_count", "count" to other.size), 14f, true),
                LayoutParams(0, WRAP_CONTENT, 1f))
            addView(arrow, ctx.px(24f), ctx.px(24f))
            setOnClickListener {
                val expand = list.visibility != View.VISIBLE
                list.visibility = if (expand) View.VISIBLE else View.GONE
                arrow.rotation = if (expand) 180f else 0f
            }
        })
        addView(list)
    }

    private fun protocolRow(kind: CameraStreamKind) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        val (glyph, description) = when (kind) {
            WEB_RTC -> "mdi:lightning-bolt" to HaText.ui("ui.dialogs.camera_stream_info.description.web_rtc")
            HLS -> "mdi:filmstrip" to HaText.ui("ui.dialogs.camera_stream_info.description.hls")
            MJPEG -> "mdi:image-multiple-outline" to HaText.ui("ui.dialogs.camera_stream_info.description.mjpeg")
        }
        addView(icon(glyph).apply { background = pill(theme.secondaryBackgroundColor) },
            LayoutParams(ctx.px(40f), ctx.px(40f)).apply { marginEnd = ctx.px(12f) })
        addView(column().apply {
            addView(text(kind.protocol, 14f, true))
            if (kind == WEB_RTC) addView(cloud)
            addView(text(description))
        }, LayoutParams(0, WRAP_CONTENT, 1f))
        val active = !status.connecting && status.type == kind
        if (active || status.upgrading == kind) {
            val end = if (active) tag(HaText.ui("ui.dialogs.camera_stream_info.in_use"),
                if (theme.dark) 0xff78dc95.toInt() else 0xff006d32.toInt())
                else tag(HaText.ui("ui.dialogs.camera_stream_info.connecting"), theme.secondaryTextColor)
            addView(end, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = ctx.px(12f) })
        }
    }

    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun full(top: Float) = LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(top) }
    private fun icon(name: String) = MdiIconView(context).apply {
        glyphPx = ctx.px(24f).toFloat()
        setIcon(name, theme.primaryTextColor)
    }
    private fun pill(color: Int) = GradientDrawable().apply { cornerRadius = 999f; setColor(color) }
    private fun tag(value: String, color: Int) = text(value, 10f, true).apply {
        setTextColor(color)
        background = pill((color and 0xffffff) or 0x20000000)
        setPadding(ctx.px(8f), ctx.px(2f), ctx.px(8f), ctx.px(2f))
    }
    private fun text(value: String, size: Float = 14f, strong: Boolean = false) = TextView(context).apply {
        text = value
        includeFontPadding = false
        setTextColor(if (strong) theme.primaryTextColor else theme.secondaryTextColor)
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, size * theme.fontScale)
        cssTypeface = VitroFonts.typeface(context, if (strong) Inter.MEDIUM else Inter.REGULAR, size)
    }
}

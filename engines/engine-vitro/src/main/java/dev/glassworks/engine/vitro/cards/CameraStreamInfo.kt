/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.camera.CameraStreamKind.HLS
import dev.glassworks.engine.vitro.camera.CameraStreamKind.MJPEG
import dev.glassworks.engine.vitro.camera.CameraStreamKind.WEB_RTC
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.followPageParagraph
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.inlineLeft
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.displayHeightDp
import dev.glassworks.engine.vitro.ui.displayWidthDp
import dev.glassworks.ui.Inter
import org.json.JSONObject
import kotlin.math.roundToInt

/** dialog-camera-stream-info.ts (20261125.1) snapshots the player status at the tap. The player stays mounted. */
internal class CameraStreamInfo(
    ctx: VitroCardContext,
    private val status: CameraStatus,
    private val supported: List<CameraStreamKind>?,
) {
    private val ctx = ctx.forDialog()
    private val theme = this.ctx.theme
    private val context = this.ctx.context
    /**
     * [name] as the theme resolves it ([dev.glassworks.engine.vitro.theme.ResolvedTheme.color]): its own value, the
     * palette HA 2026.12 derives from its `primary-color`, else HA's. Read only where the theme set the name itself, the
     * cloud tag kept HA's default blue under a custom primary color (#3092).
     */
    private fun color(name: String): Int = theme.color(name)

    private val primary = color("primary-text-color")
    private val secondary = color("secondary-text-color")
    private val neutral = color("ha-color-fill-neutral-quiet-resting")
    private val cloud = tag(HaText.ui("ui.dialogs.camera_stream_info.enhanced_by_cloud"),
        color("ha-color-on-primary-quiet"),
        color("ha-color-fill-primary-quiet-resting"))
        .apply { visibility = View.GONE }

    internal var exitMotion: ValueAnimator? = null
        private set

    fun show(): Dialog {
        val screen = context.resources
        val wide = screen.displayWidthDp > 870 && screen.displayHeightDp > 500
        val surface = DialogSurface(context, wide, ctx.dp, wrapSheet = true) { false }.apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            VitroAccess.notAControl(this)
            background = GradientDrawable().apply {
                setColor(dialogSurface(theme, wide))
                val r = ctx.px(DialogCorners.sheet(theme)).toFloat()
                if (wide) cornerRadius = ctx.px(DialogCorners.dialog(theme)).toFloat()
                else cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            if (!wide) handle = GradientDrawable().apply { cornerRadius = ctx.px(8f).toFloat(); setColor(theme.dividerColor) }
        }
        val dialog = object : Dialog(context, android.R.style.Theme_Translucent_NoTitleBar) {
            // User exits animate from the current drag position. Player teardown calls dismiss() directly.
            override fun cancel() {
                if (exitMotion != null) return
                val root = surface.parent as? View ?: return super.cancel()
                if (!surface.isLaidOut || !AnimatorScale.animating(context)) return super.cancel()
                surface.animate().cancel()
                val from = surface.translationY
                val end = surface.height.toFloat().coerceAtLeast(from)
                ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 180L
                    interpolator = HaMotion.accelerate()
                    addUpdateListener {
                        val t = it.animatedFraction
                        root.alpha = 1f - t
                        if (wide) {
                            surface.scaleX = 1f - 0.06f * t
                            surface.scaleY = surface.scaleX
                        } else {
                            surface.translationY = HaMotion.lerp(from, end, t)
                        }
                    }
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) = finishExit()
                    })
                    exitMotion = this
                    start()
                }
            }

            private fun finishExit() {
                if (isShowing) super.cancel()
            }
        }
        val root = object : FrameLayout(context) {
            private val drag = SheetDrag(this, surface, ctx.dp, dialog::cancel)

            override fun onInterceptTouchEvent(ev: MotionEvent) =
                exitMotion != null || (!wide && drag.trackSwipe(ev)) || super.onInterceptTouchEvent(ev)

            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (exitMotion != null) return true
                if (!drag.swipeDragging) return super.onTouchEvent(event)
                drag.trackSwipe(event)
                return true
            }
        }.apply {
            // ha-bottom-sheet's drawer backdrop over the playing camera (32% black at the pin).
            val scrim = if (wide) null else ThemeResolver.parseColor(theme.vars["ha-bottom-sheet-scrim-color"])
            setBackgroundColor(scrim ?: ThemeResolver.parseColor(theme.vars["mdc-dialog-scrim-color"]) ?: 0x52000000)
            setOnClickListener { dialog.cancel() }
            VitroAccess.notAControl(this)
        }
        val close = icon("mdi:close").apply {
            contentDescription = HaText.ui("ui.common.close")
            setOnClickListener { dialog.cancel() }
            isFocusable = true
        }
        val header = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            val inset = if (screen.displayWidthDp >= 450 && screen.displayHeightDp >= 500) 8f else 4f
            addView(close, LayoutParams(ctx.px(48f), ctx.px(48f)).apply { marginStart = ctx.px(inset); marginEnd = ctx.px(4f) })
            addView(text(HaText.ui("ui.dialogs.camera_stream_info.title"), ctx.pageSize(PageSize.XL), primary, Inter.MEDIUM, 1.2f))
        }
        surface.addView(header, LayoutParams(MATCH_PARENT, ctx.px(68f)))
        surface.addView(DialogBodyScroll(ctx).apply { addView(content()) }, LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
        val gravity = if (wide) Gravity.TOP or Gravity.CENTER_HORIZONTAL else Gravity.BOTTOM
        root.addView(surface, FrameLayout.LayoutParams(if (wide) ctx.px(580f) else MATCH_PARENT, WRAP_CONTENT, gravity)
            .apply { if (wide) topMargin = ctx.px(40f) })
        dialog.setOnKeyListener { _, code, event ->
            if (code != KeyEvent.KEYCODE_ESCAPE) return@setOnKeyListener false
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) dialog.cancel()
            true
        }
        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setLayout(MATCH_PARENT, MATCH_PARENT)
        }
        dialog.showPanelDialog(ctx.context)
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
        // 20261125.5 (#56270): why nothing streams. An older Home Assistant has no such alerts.
        if (HaRelease.has(HaChange.CAMERA_STREAM_STATE, ctx.haConfig())) when (status.disconnected) {
            "home_assistant" -> HaText.ui("ui.dialogs.camera_stream_info.disconnected.home_assistant")
            "stream_failed" -> HaText.ui("ui.dialogs.camera_stream_info.disconnected.stream_failed")
            else -> null
        }?.let { addView(HaAlert(ctx, "error").apply { bind(it) }, full(16f)) }
        if (status.unavailable && HaRelease.has(HaChange.CAMERA_STREAM_STATE, ctx.haConfig())) {
            addView(HaAlert(ctx, "warning").apply { bind(HaText.ui("ui.dialogs.camera_stream_info.unavailable")) }, full(16f))
        }
        if (status.type == MJPEG && !still) {
            addView(HaAlert(ctx, "info").apply { bind(HaText.ui("ui.dialogs.camera_stream_info.fallback_in_use")) }, full(16f))
        }
        val video = if (still) emptyList() else listOf(WEB_RTC, HLS)
        val (available, other) = video.partition { supported == null || it in supported }
        val rows = if (status.type == MJPEG) listOf(MJPEG) + available else available
        addProtocols(rows)
        if (other.isNotEmpty()) addView(expansion(other), full(24f))
    }

    // ha-list-base has one top margin, with no gaps between its padded items.
    private fun LinearLayout.addProtocols(rows: List<CameraStreamKind>) {
        rows.forEachIndexed { i, kind -> addView(protocolRow(kind), full(if (i == 0) 8f else 0f)) }
    }

    private fun expansion(other: List<CameraStreamKind>) = column().apply {
        // Gecko snaps the CSS border down to a whole device pixel before laying out the summary.
        val border = ctx.dp.toInt().coerceAtLeast(1)
        background = GradientDrawable().apply {
            cornerRadius = ctx.px(12f).toFloat()
            setStroke(border, ThemeResolver.parseColor(theme.vars["outline-color"]) ?: theme.dividerColor)
        }
        setPaddingRelative(ctx.px(16f) + border, border, ctx.px(16f) + border, border)
        val list = column().apply {
            visibility = View.GONE
            addProtocols(other)
        }
        val arrow = icon("mdi:chevron-down")
        addView(MirrorLinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ctx.px(48f)
            isFocusable = true
            addView(text(HaText.ui("ui.dialogs.camera_stream_info.not_supported_count", "count" to other.size), ctx.pageSize(PageSize.M), primary, Inter.MEDIUM),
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

    private fun protocolRow(kind: CameraStreamKind) = MirrorLinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, ctx.px(12f), 0, ctx.px(12f))
        val (glyph, description) = when (kind) {
            WEB_RTC -> "mdi:lightning-bolt" to HaText.ui("ui.dialogs.camera_stream_info.description.web_rtc")
            HLS -> "mdi:filmstrip" to HaText.ui("ui.dialogs.camera_stream_info.description.hls")
            MJPEG -> "mdi:image-multiple-outline" to HaText.ui("ui.dialogs.camera_stream_info.description.mjpeg")
        }
        addView(icon(glyph).apply { background = pill(neutral) },
            LayoutParams(ctx.px(40f), ctx.px(40f)).apply { marginEnd = ctx.px(16f) })
        addView(FractionalColumn(context).apply {
            // ha-row-item stacks both line boxes before rounding. A wrapped cloud tag can
            // make the headline taller, in which case FractionalColumn keeps its measured height.
            val line = 1.6f
            val title = text(kind.protocol, ctx.pageSize(PageSize.M), primary, line = line)
            val heading = if (kind == WEB_RTC) cloudHeadline(title) else title
            val supporting = text(description, ctx.pageSize(PageSize.S), line = line)
            addView(heading)
            addView(supporting)
            exactHeight(heading) { title.textSize * line * title.lineCount }
            exactHeight(supporting) { supporting.textSize * line * supporting.lineCount }
        }, LayoutParams(0, WRAP_CONTENT, 1f))
        val active = !status.connecting && status.type == kind
        if (active || status.upgrading == kind) {
            val end = if (active) tag(HaText.ui("ui.dialogs.camera_stream_info.in_use"),
                color("ha-color-on-success-quiet"),
                color("ha-color-fill-success-quiet-resting"))
                else tag(HaText.ui("ui.dialogs.camera_stream_info.connecting"), secondary, neutral)
            // The row fixes the end edge. Gecko snaps the other edge to the nearest pixel,
            // while TextView rounds the run up. Let that last fraction use the end padding
            // so the normal text layout can still fit the whole label on one line.
            val au = GeckoTextCut.appUnitsPerDevPx(ctx.dp)
            val run = GeckoTextCut.cachedAdvances(end.text, end.paint, au).sum() / au.toFloat()
            val snapped = run.roundToInt()
            end.width = end.paddingStart + snapped + end.paddingEnd
            if (snapped < run) end.setPaddingRelative(end.paddingStart, end.paddingTop, end.paddingEnd - 1, end.paddingBottom)
            addView(end, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = ctx.px(16f) })
        }
    }

    /** The cloud tag shares the WebRTC headline until the two no longer fit (HA's flex-wrap). */
    private fun cloudHeadline(title: View): View {
        return object : ViewGroup(context) {
            val gap = ctx.px(8f)
            var wrap = false

            init {
                addView(title, WRAP_CONTENT, WRAP_CONTENT)
                addView(cloud, WRAP_CONTENT, WRAP_CONTENT)
            }

            override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                measureChildren(widthSpec, heightSpec)
                val width = MeasureSpec.getSize(widthSpec)
                val shown = cloud.visibility == VISIBLE
                wrap = shown && title.measuredWidth + gap + cloud.measuredWidth > width
                val height = when {
                    wrap -> title.measuredHeight + gap + cloud.measuredHeight
                    shown -> maxOf(title.measuredHeight, cloud.measuredHeight)
                    else -> title.measuredHeight
                }
                setMeasuredDimension(width, height)
            }

            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                fun place(v: View, start: Int, top: Int) {
                    val x = inlineLeft(pageRtl(this), width, start, v.measuredWidth)
                    v.layout(x, top, x + v.measuredWidth, top + v.measuredHeight)
                }
                place(title, 0, if (wrap) 0 else (height - title.measuredHeight) / 2)
                if (cloud.visibility == VISIBLE) {
                    if (wrap) place(cloud, 0, title.height + gap)
                    else place(cloud, title.width + gap, (height - cloud.measuredHeight) / 2)
                }
            }
        }
    }

    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun full(top: Float) = LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(top) }
    private fun icon(name: String) = MdiIconView(context).apply {
        glyphPx = ctx.px(24f).toFloat()
        setIcon(name, primary)
    }
    private fun pill(color: Int) = GradientDrawable().apply { cornerRadius = 999f; setColor(color) }
    private fun tag(value: String, color: Int, fill: Int) = text(value, ctx.pageSize(PageSize.XS), color, Inter.MEDIUM, 1.6f).apply {
        background = pill(fill)
        setPadding(ctx.px(8f), ctx.px(2f), ctx.px(8f), ctx.px(2f))
    }

    private fun text(
        value: String, size: Float = ctx.pageSize(PageSize.M), color: Int = secondary, weight: Int = Inter.REGULAR, line: Float? = null,
    ) = cssText(ctx, size, color, weight).apply {
        followPageParagraph()
        text = value
        cssWrap()
        val fm = paint.fontMetrics
        val height = line ?: (CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, textSize)[0] / textSize)
        lineBox(ctx, this, size, height, gecko = true)
    }
}
